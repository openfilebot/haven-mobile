package haven.mobile.feature.watch

import android.content.ContentResolver
import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cloud.filecoin.foc.cache.PieceUnavailableException
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.attestation.AttestationVerifier
import haven.mobile.core.cache.mirror.BoardComment
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.collections.GateAccessChecker
import haven.mobile.core.collections.gateKeyOrNull
import haven.mobile.core.crypto.AesKeyCache
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.cache.stagingPayload
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.KeyGateVerdict
import haven.mobile.core.domain.gateKeyAcquisition
import haven.mobile.core.haven.aol.hasSessionKey
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.design.component.AttestationState
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/** What the pipeline is doing, so the UI can say something better than "loading". */
enum class UnlockStage(val label: String) {
    /** "Gate" is Haven's word, not a reader's — they are waiting on an access check. */
    UNLOCKING("Checking your access\u2026"),
    STREAMING("Decrypting\u2026"),
    /** Fetching bytes with nothing to decrypt — ungated items must never claim otherwise. */
    LOADING("Loading\u2026"),
}

/** Content lifecycle for the open item. */
sealed interface ContentState {
    data object Idle : ContentState

    /**
     * The item is gated and no session key exists, so opening it needs a wallet
     * signature. Shown *before* any signing prompt: a cold wallet popup with no
     * explanation is how readers learn to blind-sign. Explicit [unlock] proceeds.
     *
     * [gateHeld] is the read-only balance verdict gathered before this state
     * was published: `true` only when the check proved the connected wallet
     * holds the gate token, `false` only when the check read the gate and
     * proved it does not (signing then cannot open the item, and [unlock]
     * refuses), null when it could not tell — an unreadable gate is not a
     * failed gate, and the signed unlock remains the authority.
     */
    data class NeedsSignature(val gateHeld: Boolean? = null) : ContentState

    /** [progress] is 0f..1f when the size is known, null when it is not. */
    data class Working(val stage: UnlockStage, val progress: Float? = null) : ContentState

    /**
     * Staged, decrypted file in app-private storage. Viewers open it by path, so peak memory is a
     * decoder's own buffers rather than the whole payload. [presentationKind] is the kind the
     * viewer should dispatch on: the catalogue kind, or the kind sniffed from the decrypted
     * plaintext head when the catalogue could only say FILE (see MimeSniffer).
     */
    data class Ready(val file: File, val presentationKind: MediaKind? = null) : ContentState

    /**
     * Seekable FEE streaming in progress: the player range-decrypts chunks from a foc
     * seekable piece (Songbook gold design) instead of waiting for a whole staged file.
     * [uri] is a `havenfee://stream/<session>` handle the playback service resolves
     * through [FeeStreamRegistry]. Video and audio: audio plays as a single stream
     * while its chapters/artwork materialize in the background once the piece verifies.
     */
    data class Streaming(val uri: Uri, val pieceCid: String) : ContentState

    data class Failed(val code: String, val message: String) : ContentState

    /**
     * gate_type 4 premiere stage whose market-cap target isn't reached yet (whole reserve units).
     * Not a failure the reader can fix with a wallet: the screen shows the premiere sheet, and
     * "check again" re-runs [WatchViewModel.retry].
     */
    data class LockedPremiere(
        val required: java.math.BigInteger,
        val actual: java.math.BigInteger,
    ) : ContentState
}

sealed interface WatchUiState {
    data object Loading : WatchUiState
    data object NotFound : WatchUiState

    /**
     * [comments] are the read-only board comments under this item from the last refresh's
     * snapshot, oldest first. Empty when nobody has commented — the screen then shows no
     * comments section at all.
     */
    data class Ready(
        val item: MediaItem,
        val content: ContentState,
        val comments: List<BoardComment> = emptyList(),
        /** Canister-attestation verdict for [item]; null until verification lands. */
        val attestation: AttestationState? = null,
    ) : WatchUiState
}

/**
 * The unlock pipeline.
 *
 * ```
 * AesKeyCache ─┐
 *              ├─ key ─┐
 * HavenAol ────┘       │
 *                      ▼
 * HavenCache.stream ──▶ HavenCipher.decryptStream ──▶ PlaintextSpool ──▶ File ──▶ viewer / export
 *   (ciphertext chunks)   (plaintext chunks)            (disk)
 * ```
 *
 * Everything is a flow from end to end: cache chunks in, plaintext chunks out, straight to a staging
 * file. Peak memory is one chunk, so a 2GB video works on a device that could never hold it — the
 * previous whole-file approach needed the ciphertext *and* the plaintext resident at once and had to
 * refuse anything over 192MB.
 *
 * Re-opening an item is free: the staged file is reused, so there is no second unlock, no second
 * fetch and no second decrypt.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class WatchViewModel @Inject constructor(
    private val havenAol: HavenAol,
    private val havenCache: HavenCache,
    private val unlockedStore: UnlockedStore,
    private val havenCipher: HavenCipher,
    private val plaintextSpool: PlaintextSpool,
    private val aesKeyCache: AesKeyCache,
    private val mediaRepository: MediaRepository,
    private val favouritesStore: FavouritesStore,
    private val followStore: FollowStore,
    private val attestationVerifier: AttestationVerifier,
    private val seenStore: SeenStore,
    private val gateAccessChecker: GateAccessChecker,
    private val settingsRepository: SettingsRepository,
    private val nowPlaying: NowPlayingRepository,
    private val playbackSession: PlaybackSession,
    private val feedPreparationManager: FeedPreparationManager,
    /** Exposed so the premiere sheet can offer in-app trading when a wallet is connected. */
    val walletSession: WalletSession,
    @ApplicationContext private val appContext: Context,
) : ViewModel() {

    /** Networks the user picked in Settings; trading chain resolution follows these (Arbitrum default). */
    val enabledChains: StateFlow<Set<HavenChain>> = settingsRepository.tradeEnabledChains
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** True when the active identity is this device's own (empty, silent-signing) key. */
    val isDeviceIdentity: StateFlow<Boolean> = walletSession.activeIdentity
        .map { it?.connector == haven.mobile.core.wallet.WalletSessionImpl.DEVICE_CONNECTOR }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val itemId = MutableStateFlow<String?>(null)
    private val content = MutableStateFlow<ContentState>(ContentState.Idle)

    /**
     * Cue points of the staged audio: one entry per track of a merged single-file album,
     * parsed from the file's own ID3 chapters at staging. Empty for video (which has no
     * chapter track in this sense) and for audio without embedded chapters — the viewer
     * simply shows no track list. Published alongside [ContentState.Ready].
     */
    private val _chapters = MutableStateFlow<List<AudioChapter>>(emptyList())
    val chapters: StateFlow<List<AudioChapter>> = _chapters

    enum class ShuffleMode { OFF, ALBUM, GLOBAL }

    private val _shuffleMode = MutableStateFlow(ShuffleMode.OFF)
    val shuffleMode: StateFlow<ShuffleMode> = _shuffleMode

    private val _playQueue = MutableStateFlow<List<QueueTrack>>(emptyList())
    val playQueue: StateFlow<List<QueueTrack>> = _playQueue

    @Volatile private var currentMedia: MediaItem? = null
    @Volatile private var currentFile: File? = null

    /** Items the reader explicitly re-checked after buying the gate token: the
     *  premiere sheet must not keep intercepting them on the stale feedLocked verdict. */
    private val _premiereBypassIds = MutableStateFlow<Set<String>>(emptySet())
    val premiereBypassIds: StateFlow<Set<String>> = _premiereBypassIds

    /**
     * The in-flight [stage] run started by [prepare]/[unlock], if any. [open] cancels it:
     * the full-screen feed opens a new item on every page settle, and a superseded item's
     * staging must not keep racing the newly settled page to a stop — still less publish
     * its file/state over the new page (see the item guards in `markReady` and the
     * streaming branch, which cover the launches this job does not own, such as the
     * background audio materialization and SAF export).
     */
    private var stageJob: Job? = null

    /**
     * Verified-completion callback the feed preparation manager invokes for streams
     * it warmed: residency refresh, plus audio chapters/artwork materialization
     * (which publishes only if that item is the one now open).
     */
    private val streamVerifiedHandler: (MediaItem, cloud.filecoin.foc.cache.PieceRef) -> Unit =
        { media, piece ->
            viewModelScope.launch {
                runCatching { mediaRepository.noteAccessed(media.id) }
                if (media.kind == MediaKind.AUDIO) {
                    runCatching { materializeStreamAudioExtras(media, piece) }
                }
            }
        }

    init {
        feedPreparationManager.onStreamVerified = streamVerifiedHandler
        // Wallet connect/reconnect/expiry while the viewer is open: resume or
        // reset instead of leaving a Failed(WALLET_NOT_CONNECTED) screen whose
        // Retry is doomed until the reader leaves and reconnects elsewhere.
        viewModelScope.launch {
            var lastAddress: String? = null
            var lastLive = false
            var seenFirst = false
            walletSession.address.collect { address ->
                val live = walletSession.isLive.value
                if (!seenFirst) { seenFirst = true; lastAddress = address; lastLive = live }
                else if (address != lastAddress || live != lastLive) {
                    val identityChanged = address != lastAddress
                    lastAddress = address; lastLive = live
                    onWalletSessionChanged(identityChanged)
                }
            }
        }
        viewModelScope.launch {
            walletSession.isLive.collect { live ->
                if (live && (content.value as? ContentState.Failed)?.code == "WALLET_NOT_CONNECTED") {
                    currentMedia?.let { media -> content.value = ContentState.Idle; prepare(media) }
                }
            }
        }
        // Player errors (dead havenfee session, corrupt chunk, unsupported
        // container) arrive here from the controller listener: fail the open
        // item into the retryable Failed state instead of a silent black screen.
        viewModelScope.launch {
            PlaybackErrorBus.error.collect { message ->
                if (message != null && (content.value is ContentState.Streaming || content.value is ContentState.Ready)) {
                    logStage("player error: $message")
                    content.value = ContentState.Failed(code = "PLAYER_ERROR", message = message)
                    PlaybackErrorBus.clear()
                }
            }
        }
    }

    private fun onWalletSessionChanged(identityChanged: Boolean) {
        val media = currentMedia ?: return
        when {
            // Identity switch closes every streaming session (FeedPreparationManager
            // forgetAll): the queued havenfee:// URI is dead, so reset and re-prepare.
            identityChanged && (content.value is ContentState.Streaming || content.value is ContentState.Working) -> {
                stageJob?.cancel()
                content.value = ContentState.Idle
                prepare(media)
            }
            (content.value as? ContentState.Failed)?.code == "WALLET_NOT_CONNECTED" -> {
                content.value = ContentState.Idle
                prepare(media)
            }
            content.value is ContentState.NeedsSignature -> {
                // Re-run so gateHeld / "signing as" reflect the new wallet.
                content.value = ContentState.Idle
                prepare(media)
            }
        }
    }

    /** Reconnect (or first-connect) the wallet, then resume the open item. */
    fun reconnectWallet(media: MediaItem) {
        viewModelScope.launch {
            val result = if (walletSession.address.value != null) walletSession.reconnect() else walletSession.connect()
            result.onSuccess {
                _premiereBypassIds.value = _premiereBypassIds.value - media.id
                content.value = ContentState.Idle
                prepare(media)
            }.onFailure {
                content.value = ContentState.Failed(
                    code = "WALLET_NOT_CONNECTED",
                    message = "Couldn't reconnect the wallet. Open Identity to check the connection, then try again.",
                )
            }
        }
    }

    /** After a successful gate-token buy: bypass the stale feedLocked sheet and
     *  re-run the signed unlock (the authority), which auto-plays on success. */
    fun onPremiereTraded(media: MediaItem) {
        _premiereBypassIds.value = _premiereBypassIds.value + media.id
        content.value = ContentState.Idle
        prepare(media)
    }

    /** "Check again" on a feed-locked premiere sheet: re-evaluate holdings via
     *  a refresh and the signed unlock instead of spinning back to the sheet. */
    fun recheckPremiere(media: MediaItem) {
        _premiereBypassIds.value = _premiereBypassIds.value + media.id
        viewModelScope.launch { runCatching { mediaRepository.refreshItem(media.id) } }
        content.value = ContentState.Idle
        prepare(media)
    }

    override fun onCleared() {
        if (feedPreparationManager.onStreamVerified === streamVerifiedHandler) {
            feedPreparationManager.onStreamVerified = null
        }
    }

    /**
     * In-app diagnostics trail: every pipeline transition, newest last, capped.
     * Rendered under the failure screen so a report needs no adb — logcat
     * gets the same lines via [logStage].
     */
    private val _diagnostics = MutableStateFlow<List<String>>(emptyList())
    val diagnostics: StateFlow<List<String>> = _diagnostics

    private val item: StateFlow<MediaItem?> = itemId
        .flatMapLatest { id ->
            if (id == null) flowOf(null) else mediaRepository.observeItem(id).catch { emit(null) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), null)

    /**
     * The item [open] is currently refreshing from Arkiv, if any. An item that
     * is not in the mirror yet (a deep link cold-open, a catalogue entry this
     * wallet has never paged) reads as `null` from [item] until that refresh
     * lands — without this marker, [uiStateBase] would call that "not found"
     * while the fetch that settles the question is still in flight.
     */
    private val refreshingItemId = MutableStateFlow<String?>(null)

    /** Local hearts for the connected wallet; stamped onto the item below. */
    private val favouriteIds: StateFlow<Set<String>> = favouritesStore.favouriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Read-only board comments under the open item, from the last refresh's snapshot. */
    private val comments: StateFlow<List<BoardComment>> = itemId
        .flatMapLatest { id ->
            if (id == null) {
                flowOf(emptyList())
            } else {
                mediaRepository.observeComments(id).catch { emit(emptyList()) }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    /** Publishers this wallet follows (local bookmarks; drive the Following filter). */
    val followedOwners: StateFlow<Set<String>> = followStore.followedOwners
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /**
     * Attestation verdict for the open item. Verified here (settled item only)
     * rather than for a whole list — the retired Feed tab verified its list;
     * in the feed the verdict decorates the meta line and the details sheet
     * for the item actually playing. Cached per id: heart stamps re-emit the
     * item and must not re-verify. No attestation on the entity reads
     * [AttestationState.UNVERIFIED], matching the old feed's vocabulary.
     */
    private val attestationCache = mutableMapOf<String, AttestationState>()
    private val attestation = MutableStateFlow<AttestationState?>(null)

    init {
        viewModelScope.launch {
            item.collect { media ->
                if (media == null) {
                    attestation.value = null
                    return@collect
                }
                attestationCache[media.id]?.let { cached ->
                    if (itemId.value == media.id) attestation.value = cached
                    return@collect
                }
                val verdict = media.attestation?.let { att ->
                    attestationVerifier.verify(att, media).toAttestationState()
                } ?: AttestationState.UNVERIFIED
                attestationCache[media.id] = verdict
                if (itemId.value == media.id) attestation.value = verdict
            }
        }
    }

    private val uiStateBase: StateFlow<WatchUiState> = combine(itemId, item, content, favouriteIds, comments) { id, media, contentState, favourites, commentsList ->
        when {
            id == null -> WatchUiState.Loading
            // feedLocked no longer maps to NotFound (see [watchBlocked]): it is
            // a holdings heuristic, and blocking here starved misclassified
            // items of any playback path. The signed unlock decides access.
            media == null || media.watchBlocked() -> WatchUiState.NotFound
            else -> WatchUiState.Ready(
                item = media.copy(isFavourite = media.id in favourites),
                content = contentState,
                comments = commentsList,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), WatchUiState.Loading)

    /**
     * [uiStateBase] with the in-flight refresh folded in: while [open]'s
     * single-item refresh has not settled, a missing mirror row is "opening",
     * not "not found" (see [refreshingItemId]). Six flows exceed the typed
     * `combine` overloads, hence the outer combine over the settled base.
     */
    private val uiStateWithRefresh: StateFlow<WatchUiState> =
        combine(uiStateBase, refreshingItemId) { state, refreshing ->
            if (state is WatchUiState.NotFound && refreshing != null && refreshing == itemId.value) {
                WatchUiState.Loading
            } else {
                state
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), WatchUiState.Loading)

    val uiState: StateFlow<WatchUiState> =
        combine(uiStateWithRefresh, attestation) { state, verdict ->
            if (state is WatchUiState.Ready) state.copy(attestation = verdict) else state
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), WatchUiState.Loading)

    /** Heart or un-heart [media] on this device only. Locked items never reach a viewer. */
    fun toggleFavourite(media: MediaItem) {
        if (media.feedLocked) return
        viewModelScope.launch {
            favouritesStore.setFavourite(media.id, !media.isFavourite)
        }
    }

    /** Follow or unfollow a publisher on this device only; never grants access by itself. */
    fun toggleFollow(owner: String) {
        val target = owner.trim().lowercase().takeIf { it.isNotEmpty() } ?: return
        viewModelScope.launch {
            followStore.setFollowed(target, target !in followedOwners.value)
        }
    }

    private fun Result<Unit>.toAttestationState(): AttestationState =
        if (isSuccess) AttestationState.VERIFIED else AttestationState.FAILED

    /** Called once per screen entry; also refreshes the entity from Arkiv in the background. */
    fun open(id: String) {
        if (itemId.value == id) return
        stageJob?.cancel()
        stageJob = null
        itemId.value = id
        content.value = ContentState.Idle
        _chapters.value = emptyList()
        currentMedia = null
        currentFile = null
        // The nav entry (and this ViewModel) is rebuilt on a mini-bar re-expand, but the listening
        // session is not. Restore the queue/shuffle that belongs to this item so the viewer reconnects
        // to the exact queue already loaded in the service player instead of rebuilding a fresh,
        // unshuffled one from track one. Opening a different item starts a clean session.
        val restored = playbackSession.stateFor(id)
        _shuffleMode.value = restored.shuffleMode
        _playQueue.value = restored.playQueue
        playbackSession.attach(id, restored.shuffleMode, restored.playQueue)
        refreshingItemId.value = id
        viewModelScope.launch {
            try {
                mediaRepository.refreshItem(id)
            } finally {
                // Only the refresh that still owns the open item clears the marker:
                // a rapid A→B re-open has superseded an earlier refresh.
                if (refreshingItemId.value == id) refreshingItemId.value = null
            }
        }
    }

    /**
     * Re-run [open] for the item already open — the not-found screen's "Try
     * again". [open]'s same-id guard would swallow the retry, so the id is
     * cleared first; the refresh then runs again and, if the item reaches the
     * mirror this time, the viewer replaces the error state.
     */
    fun reopen() {
        val id = itemId.value ?: return
        itemId.value = null
        open(id)
    }

    /** Publish a queue/shuffle change to both the UI state flows and the session singleton. */
    /**
     * One-line feedback for a shuffle tap that could not start (e.g. global
     * shuffle with nothing saved on-device). Without it the tap appears dead:
     * the button label only changes on success. Cleared on the next queue publish.
     */
    private val _shuffleNotice = MutableStateFlow<String?>(null)
    val shuffleNotice: StateFlow<String?> = _shuffleNotice

    fun consumeShuffleNotice() {
        _shuffleNotice.value = null
    }

    /** Sleep-timer deadline owned by the session (survives leaving the viewer). */
    val sleepDeadlineMs: StateFlow<Long?> = playbackSession.sleepDeadlineMs

    /** Playback speed multiplier owned by the session (applied by every controller surface). */
    val playbackSpeed: StateFlow<Float> = playbackSession.playbackSpeed

    fun onPlaybackSpeed(speed: Float) {
        playbackSession.setPlaybackSpeed(speed)
        viewModelScope.launch { settingsRepository.setPlaybackSpeed(speed) }
    }

    init {
        // Restore the persisted speed (snapped to a preset) into the session,
        // so every surface applies the reader's usual rate from first play.
        viewModelScope.launch {
            settingsRepository.playbackSpeed.collect { stored ->
                playbackSession.setPlaybackSpeed(snapPlaybackSpeed(stored))
            }
        }
    }

    /** Sets (or clears, at 0) the sleep timer [minutes] from now. */
    fun onSleepTimerMinutes(minutes: Int) {
        playbackSession.setSleepDeadline(
            if (minutes <= 0) null else System.currentTimeMillis() + minutes * 60_000L,
        )
    }

    private fun publishQueue(mode: ShuffleMode, queue: List<QueueTrack>) {
        _shuffleNotice.value = null
        _shuffleMode.value = mode
        _playQueue.value = queue
        playbackSession.update(mode, queue)
    }

    /**
     * Idempotent, so it is safe to drive from a `LaunchedEffect`.
     *
     * Never pops the wallet: when the item is encrypted and no unlock key is
     * cached, the premiere precheck, availability probe, and read-only balance
     * check run and the item stops at [ContentState.NeedsSignature] so the
     * reader sees the disclosure before signing. Explicit [unlock] is the only
     * path that may trigger a wallet signature. Cached keys and ungated inline
     * items still stage and play immediately.
     */
    fun prepare(media: MediaItem) {
        // Time-to-first-video clock for this open (see logStage's ttfv= markers).
        if (content.value !is ContentState.Working && content.value !is ContentState.Ready &&
            content.value !is ContentState.Streaming
        ) {
            markOpenStarted()
        }
        currentMedia = media
        val current = content.value
        // Streaming belongs here too: it is a live, playing stage, not a state to
        // restart from. Omitting it meant any stray re-call (e.g. the feed's settled
        // effect re-firing on a heart-toggle snapshot swap) tore down a playing
        // stream and re-staged it from zero. retry() resets to Idle first, so genuine
        // recovery after a stream failure is unaffected.
        if (current is ContentState.Working || current is ContentState.Ready ||
            current is ContentState.Streaming || current is ContentState.NeedsSignature
        ) {
            return
        }
        stageJob = viewModelScope.launch {
            // Publish the access check up front: the precheck/probe phase below
            // is network-bound and used to leave the poster silently Idle, so a
            // tap on it (video taps are the stage's) did literally nothing.
            if (media.isEncrypted && itemId.value == media.id) {
                content.value = ContentState.Working(UnlockStage.UNLOCKING)
            }
            // feedLocked is only the refresh-time, read-only holdings verdict: a
            // balance read that failed, a chain the user has not enabled, or a
            // gate this wallet does not hold all look identical there. It must
            // never hard-refuse an open — the signed Haven-AOL unlock below is
            // the authority and refuses for itself when the wallet truly does
            // not qualify, surfacing that refusal as the Failed state. Treating
            // the heuristic as final stranded every misclassified item on its
            // poster with no way to even attempt the signature.
            // Warmed by the feed preparation manager while the previous page played:
            // publish that preparation instead of opening anything new. Publishing
            // still happens only here, for the opened item, so a warm-ahead can
            // never mark the wrong item seen or steal the settled page's state.
            feedPreparationManager.preparationFor(media)?.let { prepared ->
                publishPrepared(media, prepared)
                return@launch
            }
            if (media.isEncrypted && !hasUnlockKey(media)) {
                // No wallet, no signature to ask for: say so now instead of
                // letting the reader tap "Sign to open" into a failure.
                if (walletSession.address.value == null) {
                    if (itemId.value == media.id) {
                        content.value = ContentState.Failed(
                            code = "WALLET_NOT_CONNECTED",
                            message = "Connect a wallet to open this item.",
                        )
                    }
                    logStage("failed code=WALLET_NOT_CONNECTED id=${media.id}")
                    return@launch
                }
                // A locked premiere stage would only ever refuse the signature — say why first.
                (havenAol.precheck(media) as? HavenError.MarketCapNotReached)?.let { locked ->
                    if (itemId.value == media.id) {
                        content.value = ContentState.LockedPremiere(locked.required, locked.actual)
                    }
                    return@launch
                }
                // Value before signature, part one: never ask for a signature
                // for content no provider can serve. Running it now means the
                // disclosure only appears when signing can actually open
                // something. The read-only balance check (part two, below) is
                // independent of this probe, so both run concurrently instead
                // of serially on the time-to-first-video path.
                val (verdict, gateHeld) = coroutineScope {
                    val verdictDeferred = async {
                        gateKeyAcquisition(
                            items = listOf(media),
                            isKeyCached = { havenAol.hasSessionKey(it, aesKeyCache, walletSession.address.value) },
                            isAvailable = havenCache::isAvailable,
                        ).single().second
                    }
                    val heldDeferred = async {
                        if (media.kind == MediaKind.FILE) null else readGateHeld(media)
                    }
                    verdictDeferred.await() to heldDeferred.await()
                }
                logStage("pre-disclosure gate id=${media.id} verdict=$verdict")
                if (verdict == KeyGateVerdict.UNKNOWN) {
                    // Probe couldn't run (offline/airplane): transient, retryable,
                    // and crucially NOT "gone from every provider" — no auto-eject.
                    if (itemId.value == media.id) {
                        content.value = ContentState.Failed(
                            code = "PROVIDER_UNREACHABLE",
                            message = "Couldn't reach any provider to check this item. Check your connection and try again.",
                        )
                    }
                    logStage("failed code=PROVIDER_UNREACHABLE id=${media.id}")
                    return@launch
                }
                if (verdict == KeyGateVerdict.UNAVAILABLE) {
                    val failure = HavenError.PieceUnavailable(
                        "This item's content is no longer available from any provider, so it can't be unlocked right now.",
                    )
                    logStage("failed code=${failure.code} msg=${failure.message}")
                    if (itemId.value == media.id) content.value = failure.toFailure("")
                    return@launch
                }
                // Value before signature, part two: a read-only balance check
                // (no signature, nothing stored) that can tell the reader
                // "this wallet already qualifies" before they are asked for
                // anything. Only a proven hold is claimed; see NeedsSignature.
                //
                if (media.kind == MediaKind.FILE) {
                    // Files keep the explicit disclosure: staging decrypts a file
                    // nobody asked to export yet, so the save button stays behind
                    // the consent step (see the FILE branch below).
                    if (itemId.value == media.id) {
                        content.value = ContentState.NeedsSignature(gateHeld = null)
                    }
                    viewModelScope.launch {
                        val held = readGateHeld(media)
                        val current = content.value
                        if (current is ContentState.NeedsSignature && current.gateHeld == null &&
                            itemId.value == media.id
                        ) {
                            content.value = current.copy(gateHeld = held)
                        }
                    }
                } else {
                    // Never auto-sign on prepare (including feed swipes): stop at
                    // the disclosure so explicit unlock() is the only path that
                    // may reconnect or pop the wallet. Cached keys bypass this
                    // entire branch above and still play immediately.
                    if (itemId.value == media.id) {
                        content.value = ContentState.NeedsSignature(gateHeld = gateHeld)
                    }
                }
            } else if (media.kind == MediaKind.FILE) {
                // The file viewer owns its explicit save action; staging here
                // would decrypt a file nobody asked to export yet. Stay Idle —
                // but note the encrypted branch above still ran, so a gated
                // file reaches its save button only via the disclosure.
            } else {
                stage(media, allowStreaming = true)
            }
        }
    }

    /**
     * Read-only gate verdict: `true`/`false` only when the balance check actually
     * read this gate (proven held / proven not held); null when it could not tell.
     *
     * A proven `false` is what lets prepare() tell the reader "signing won't open
     * this" *before* any wallet prompt. An unreadable gate collapses to null, so a
     * flaky RPC on a testnet never strands a reader who actually holds the token —
     * the signed unlock (or the disclosure's Sign button) remains the authority.
     */
    private suspend fun readGateHeld(media: MediaItem): Boolean? {
        val gate = media.gate ?: return null
        val address = walletSession.address.value ?: return null
        val key = gate.gateKeyOrNull() ?: return null
        val verdicts = runCatching {
            gateAccessChecker.verdicts(address, listOf(gate), HavenChain.entries.toSet())
        }.getOrDefault(emptyMap())
        val held = verdicts[key]
        logStage("pre-disclosure balance id=${media.id} held=$held")
        return held
    }

    /** Explicit consent from the disclosure — the only path that may pop the wallet. */
    fun unlock(media: MediaItem) {
        val state = content.value as? ContentState.NeedsSignature ?: return
        // Proven not-held: signing cannot open this item, so never pop the wallet.
        if (state.gateHeld == false) return
        stageJob = viewModelScope.launch { stage(media, allowStreaming = true) }
    }

    /** Feed bookkeeping: retain warm-ahead preparations only around the settled page. */
    fun prepareFeedWindow(items: List<MediaItem>, settledIndex: Int) {
        feedPreparationManager.retainWindow(feedWindowIds(items.map { it.id }, settledIndex))
    }

    /** Feed warm-ahead: prepare the page after the settled one, in the background. */
    fun warmNextFeedItem(items: List<MediaItem>, settledIndex: Int) {
        items.getOrNull(settledIndex + 1)?.let { feedPreparationManager.launchPrepare(it) }
    }

    /** Publishes a feed warm-ahead preparation as the opened item's content. */
    private suspend fun publishPrepared(media: MediaItem, prepared: FeedPrepared) {
        when (prepared) {
            is FeedPrepared.FileReady -> {
                markReady(media, prepared.file)
                runCatching { mediaRepository.noteAccessed(media.id) }
            }
            is FeedPrepared.StreamReady -> publishStreaming(media, prepared.uri, prepared.pieceCid)
        }
    }

    /**
     * Publishes a live stream as the open item's content: seen now (playback is
     * starting), now-playing track opened, no staged file behind it (queue/shuffle
     * tools no-op on a null file; chapters/artwork arrive later from the verified
     * piece). Shared by the settled streaming stage and warm-ahead publishes.
     */
    private fun publishStreaming(media: MediaItem, uri: Uri, pieceCid: String) {
        // A superseded open publishes nothing (see stage's Stage 1.5 guard).
        if (itemId.value != media.id) return
        currentMedia = media
        currentFile = null
        _chapters.value = emptyList()
        viewModelScope.launch { runCatching { seenStore.markSeen(media.id) } }
        content.value = ContentState.Streaming(uri, pieceCid)
        val cachedArtwork = artworkFileFor(appContext.cacheDir, media.id)
            .takeIf { it.exists() && it.length() > 0L }
        nowPlaying.open(
            NowPlayingTrack(
                itemId = media.id,
                title = media.title,
                kind = media.kind,
                artworkPath = cachedArtwork?.absolutePath,
                walletAddress = walletSession.address.value,
            ),
        )
        logStage("streaming id=${media.id} uri=$uri")
        if (media.kind == MediaKind.AUDIO || media.kind == MediaKind.FILE) {
            // Chapters only if the piece already materialized (a warm-ahead that
            // verified before this settle); the verified-complete callback covers
            // the still-downloading case.
            val piece = media.pieceRef ?: return
            viewModelScope.launch {
                runCatching { materializeStreamAudioExtras(media, piece, onlyIfMaterialized = true) }
            }
        }
    }

    /** Staged file, unlocked store, or session gate key — any hit means no signature needed. */
    private suspend fun hasUnlockKey(media: MediaItem): Boolean {
        val cid = media.pieceRef?.pieceCid ?: return false
        if (havenCache.storesUnlocked() && unlockedStore.exists(cid)) return true
        if (plaintextSpool.find(cid) != null) return true
        if (aesKeyCache.getSuspend(haven.mobile.core.haven.aol.walletPieceKey(walletSession.address.value, cid)) != null) return true
        return havenAol.hasCachedKey(media)
    }

    fun retry(media: MediaItem) {
        PlaybackErrorBus.clear()
        content.value = ContentState.Idle
        prepare(media)
    }

    /**
     * Runs the pipeline and returns the staged file, publishing each stage as it goes. Both the
     * viewer and SAF export await this same call rather than starting parallel copies of the work.
     */
    private suspend fun stage(
        media: MediaItem,
        allowStreaming: Boolean = false,
        // True when prepare() already probed availability for this same open:
        // re-probing would repeat a network round trip on the first-video path.
        availabilityAlreadyProbed: Boolean = false,
    ): Result<File> {
        // No feedLocked refusal here either: see prepare(). The signed unlock
        // (Stage 1) is the authority on access; this pipeline must be allowed
        // to reach it so a misclassified item can still open and a genuinely
        // unqualified wallet gets the canister's real refusal.
        (content.value as? ContentState.Ready)?.let { return Result.success(it.file) }
        logStage("start id=${media.id} encrypted=${media.isEncrypted}")

        val piece = media.pieceRef
            ?: return fail("NO_PIECE_REF", "This item has no stored content reference.")

        val openingWallet = walletSession.address.value
        val keepUnlocked = havenCache.storesUnlocked()

        // Stage 0: Already materialized as playable plaintext on disk? Checked
        // BEFORE any wallet requirement: a clear or previously-decrypted item
        // must play offline/disconnected — the bytes are already here.
        if (keepUnlocked) {
            unlockedStore.find(piece.pieceCid)?.let { return markReady(media, it) }
        }
        plaintextSpool.find(piece.pieceCid)?.let { staged ->
            return markReady(media, staged)
        }

        if (media.isEncrypted && walletSession.address.value == null) {
            return fail("WALLET_NOT_CONNECTED", "Connect a wallet to open this item.")
        }

        // Stage 1: Acquire key first (when gated), so a signature rejection or canister failure
        // fails fast before spending bandwidth, while skipping the remote availability probe when
        // the raw piece is already cached on disk.
        var key: ByteArray? = null
        if (media.isEncrypted) {
            if (!availabilityAlreadyProbed && !havenCache.exists(piece.pieceCid)) {
                val verdict = gateKeyAcquisition(
                    items = listOf(media),
                    isKeyCached = { havenAol.hasSessionKey(it, aesKeyCache, walletSession.address.value) },
                    isAvailable = havenCache::isAvailable,
                ).single().second
                logStage("gate id=${media.id} verdict=$verdict")
                if (verdict == KeyGateVerdict.UNKNOWN) {
                    if (itemId.value == media.id) {
                        content.value = ContentState.Failed(
                            code = "PROVIDER_UNREACHABLE",
                            message = "Couldn't reach any provider to check this item. Check your connection and try again.",
                        )
                    }
                    return Result.failure(HavenError.Internal("PROVIDER_UNREACHABLE"))
                }
                if (verdict == KeyGateVerdict.UNAVAILABLE) {
                    val failure = HavenError.PieceUnavailable(
                        "This item's content is no longer available from any provider, so it can't be unlocked right now.",
                    )
                    logStage("failed code=${failure.code} msg=${failure.message}")
                    if (itemId.value == media.id) content.value = failure.toFailure("")
                    return Result.failure(failure)
                }
            }
            key = acquireKey(media, piece).getOrElse { return Result.failure(it) }
        }

        val expectedBytes = media.sizeBytes
            ?: piece.size.takeIf { it > 0 }
            ?: havenCache.declaredContentBytes(piece)
        val contentKey = key

        // Stage 1.5: seekable FEE streaming for video and audio (Songbook gold design;
        // Songbook's prepareStreaming has no kind gate either). For uncached legacy
        // pieces, foc's demand-prioritized seekable transfer serves the head, trailing
        // container index, and playhead on demand (cached legacy single-piece files
        // return null from openSeekablePiece and stage below). For FBL multi-part files,
        // openSeekablePiece returns an FblPieceByteSource whether uncached, partial, or
        // 100% cached locally — so second-play local/offline playback range-decrypts
        // immediately from cached leaf pieces without stalling on a multi-GB full-file
        // decrypt pass. Export never streams (allowStreaming is false there).
        if (allowStreaming && contentKey != null &&
            (media.kind == MediaKind.VIDEO || media.kind == MediaKind.AUDIO)
        ) {
            val stream = try {
                tryFeeStream(media, piece, contentKey, openingWallet)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (itemId.value != media.id) return Result.failure(HavenError.Internal("Playback superseded"))
                return fail("PLAYBACK_READ_FAILED", "Could not read this item. Try opening it again.")
            }
            stream?.let { uri ->
                // The reader may have swiped on while the envelope opened (feed paging
                // opens a new item per settle): the stream is registered and stays
                // playable by URI, but nothing about it may publish over the page that
                // is now settled.
                if (itemId.value != media.id) return Result.success(STREAMING_PLACEHOLDER_FILE)
                publishStreaming(media, uri, piece.pieceCid)
                return Result.success(STREAMING_PLACEHOLDER_FILE)
            }
            if (!havenCache.exists(piece.pieceCid)) {
                logStage("fee streaming unavailable id=${media.id}, staging instead")
            }
        }

        // Stage 2: Materialize playable plaintext in a single live pass: foc-cache's
        // fanout emits the piece's contiguous prefix while the transfer runs
        // (streamLive), decryption and the spool write consume it as it arrives, and
        // foc still verifies/installs the whole piece before reporting completion —
        // no fetch-then-stream two-pass, and a later failure never discards the
        // downloaded bytes foc has already installed.
        val fetchStage = if (contentKey != null) UnlockStage.STREAMING else UnlockStage.LOADING
        if (!havenCache.exists(piece.pieceCid) && itemId.value == media.id) {
            content.value = fetchStartedState()
        }
        var cipherBytes = 0L
        var plainBytes = 0L
        val ciphertext = havenCache.stagingPayload(piece).onEach { cipherBytes += it.size }
        val plaintext = if (contentKey == null) {
            ciphertext
        } else {
            havenCipher.decryptStream(contentKey, ciphertext, null)
        }

        val onProgress: (Long) -> Unit = { written ->
            plainBytes = written
            // A superseded open publishes nothing (see Stage 1.5's guard): late
            // progress from the spool must not overwrite the settled page's state.
            if (itemId.value == media.id) {
                content.value = streamingState(fetchStage, expectedBytes, written)
            }
        }
        val staged = if (keepUnlocked) {
            unlockedStore.write(piece.pieceCid, plaintext, onProgress)
        } else {
            plaintextSpool.write(piece.pieceCid, plaintext, onProgress)
        }

        staged.exceptionOrNull()?.let { throwable ->
            val mapped = throwable.toStageFailure("This item could not be decrypted.")
            // When the device itself has no internet connectivity (airplane mode / offline),
            // a failed fetch of uncached or partial content is a local connectivity miss —
            // never "gone from every provider", which would auto-eject and hide the item.
            val failure = if (mapped.code == "PIECE_UNAVAILABLE" && isDeviceOffline(appContext)) {
                ContentState.Failed(
                    code = "PROVIDER_UNREACHABLE",
                    message = "Couldn't reach any provider to check this item. Check your connection and try again.",
                )
            } else {
                mapped
            }
            // TEMP-DIAG (mp3 bad_decrypt): a silent-wrong unwrapped key reads identical to a
            // fetch problem without the key/derivation facts. CLI-side repro unwraps key
            // sha256 27baa5f2… under derivation 6ab58693… — compare on the next bad_decrypt.
            val unlockDiag = (media.encryptionMetadata as? haven.mobile.core.domain.GateMetadata.Sealed)?.let { sealed ->
                val variant = haven.mobile.core.domain.HavenChain.parse(sealed.chain)?.aolVariant ?: sealed.chain
                val thr = sealed.threshold.trim().toLongOrNull()?.coerceAtLeast(1L)?.toString() ?: "1"
                val deriv = java.security.MessageDigest.getInstance("SHA-256")
                    .digest("accessol:$variant:${sealed.tokenAddress}:$thr:${sealed.cid}".toByteArray(Charsets.UTF_8))
                    .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
                val keySha = key?.let {
                    java.security.MessageDigest.getInstance("SHA-256").digest(it)
                        .joinToString("") { b -> "%02x".format(b.toInt() and 0xFF) }
                } ?: "none"
                " keySha=${keySha.take(16)} deriv=${deriv.take(16)} f=$variant|${sealed.tokenAddress}|$thr|${sealed.cid}"
            } ?: ""
            logStage(
                "fetch failed id=${media.id} code=${failure.code} " +
                    "msg=${failure.message} ctBytes=$cipherBytes ptBytes=$plainBytes$unlockDiag",
            )
            if (itemId.value == media.id) content.value = failure
            return Result.failure(throwable)
        }
        val file = staged.getOrNull()
            ?: return fail("CACHE_WRITE_FAILED", "Decrypted content could not be staged.")

        logStage("ready id=${media.id} bytes=${file.length()} ctBytes=$cipherBytes")
        markReady(media, file)
        // Playing is caching: the stream just filled the piece cache, so touch
        // the mirror row and every residency label (here, library, community)
        // recomputes live instead of going stale until the next refresh.
        runCatching { mediaRepository.noteAccessed(media.id) }
        return Result.success(file)
    }

    /**
     * The content key for a gated item: session cache first, else the canister (one silent or
     * disclosed signature). Publishes UNLOCKING, and on failure the specific failure state (dry
     * canister, premiere below target, anything else), so callers only need to propagate the error.
     */
    private suspend fun acquireKey(media: MediaItem, piece: cloud.filecoin.foc.cache.PieceRef): Result<ByteArray> {
        var key: ByteArray?
        if (itemId.value == media.id) {
            content.value = ContentState.Working(UnlockStage.UNLOCKING)
        }
        key = aesKeyCache.getSuspend(haven.mobile.core.haven.aol.walletPieceKey(walletSession.address.value, piece.pieceCid))
        logStage("key id=${media.id} cached=${key != null}")
        if (key == null && walletSession.address.value != null && !walletSession.isLive.value) {
            // Stored identity, dead WalletConnect session: reconnect instead of
            // failing the signature with an opaque NotLive deep in the unlock.
            logStage("key id=${media.id} reconnecting dead wallet session")
            walletSession.reconnect().onFailure {
                val failure = ContentState.Failed(
                    code = "WALLET_NOT_CONNECTED",
                    message = "This identity is not connected right now. Reconnect it to sign and open this item.",
                )
                if (itemId.value == media.id) content.value = failure
                return Result.failure(it)
            }
        }
        if (key == null) {
            val unlocked = havenAol.decrypt(media, walletSession)
            unlocked.exceptionOrNull()?.let { throwable ->
                if (throwable.isOutOfCycles()) {
                    // The community's key service is dry — not a wallet problem.
                    // Say who can fix it (anyone holding ICP) and where it goes.
                    val canister = havenAol.canisterId.ifBlank { "the key-service canister" }
                    val failure = ContentState.Failed(
                        code = "CANISTER_OUT_OF_CYCLES",
                        message = "This community's key service is out of cycles, so it " +
                            "can't unlock anything right now. Topping up $canister keeps " +
                            "this archive readable for everyone.",
                    )
                    logStage("unlock failed id=${media.id} code=${failure.code} (canister dry)")
                    if (itemId.value == media.id) content.value = failure
                    return Result.failure(throwable)
                }
                if (throwable is HavenError.MarketCapNotReached) {
                    // The cap moved back under the target between pre-check and unlock,
                    // or the pre-check couldn't reach the canister.
                    if (itemId.value == media.id) {
                        content.value = ContentState.LockedPremiere(throwable.required, throwable.actual)
                    }
                    return Result.failure(throwable)
                }
                val failure = if (throwable.message?.lowercase()?.let {
                        "insufficient" in it || "not hold" in it || "doesn't hold" in it ||
                            "balance" in it || "threshold" in it || "not eligible" in it
                    } == true && media.gate?.tokenAddress?.startsWith("0x") == true
                ) {
                    ContentState.Failed(
                        code = "INSUFFICIENT_GATE_BALANCE",
                        message = "This wallet doesn't hold enough of the gate token to open this. Buy some below, then it will unlock.",
                    )
                } else throwable.toFailure("Could not unlock this item.")
                logStage("unlock failed id=${media.id} code=${failure.code} msg=${failure.message}")
                if (itemId.value == media.id) content.value = failure
                return Result.failure(throwable)
            }
            key = unlocked.getOrNull()
                ?: return fail("NO_KEY_AVAILABLE", "The gate returned no key material.").map { ByteArray(0) }
            aesKeyCache.putSuspend(haven.mobile.core.haven.aol.walletPieceKey(walletSession.address.value, piece.pieceCid), key)
        }
        return Result.success(checkNotNull(key))
    }

    /**
     * Terminal staging step, shared by the cache-hit and freshly-decrypted paths. Audio/video
     * also publishes here, so the mini bar appears the moment something is playable rather than
     * only after the viewer has drawn it.
     */
    /** Cached chapters if the piece fingerprint still matches, else parse and write through. */
    private suspend fun resolveChapters(media: MediaItem, file: File): List<AudioChapter> {
        mediaRepository.cachedChapters(media, file.length())?.let { cached ->
            return cached.map {
                AudioChapter(
                    startMs = it.startMs,
                    title = it.title,
                    endMs = it.endMs,
                    artist = it.artist,
                    album = it.album,
                    trackNumber = it.trackNumber,
                )
            }
        }
        val parsed = withContext(Dispatchers.IO) { readId3Chapters(file) }
        mediaRepository.cacheChapters(
            media, file.length(),
            parsed.map {
                haven.mobile.core.cache.mirror.CachedChapter(
                    startMs = it.startMs,
                    title = it.title,
                    endMs = it.endMs,
                    artist = it.artist,
                    album = it.album,
                    trackNumber = it.trackNumber,
                )
            },
        )
        return parsed
    }

    /** Sniffed effective kind when catalogue kind is FILE; otherwise the catalogue kind. */
    private fun effectiveKindFor(media: MediaItem, file: File): MediaKind {
        if (media.kind != MediaKind.FILE) return media.kind
        val head = runCatching {
            file.inputStream().use { input ->
                val buffer = ByteArray(haven.mobile.core.domain.MimeSniffer.HEAD_BYTES)
                var offset = 0
                while (offset < buffer.size) {
                    val read = input.read(buffer, offset, buffer.size - offset)
                    if (read < 0) break
                    offset += read
                }
                if (offset == buffer.size) buffer else buffer.copyOf(offset)
            }
        }.getOrDefault(ByteArray(0))
        return haven.mobile.core.domain.MimeSniffer.presentationKind(media.kind, head)
    }

    /** Total duration in ms: catalogue `dur_s` when positive, else MediaMetadataRetriever. */
    private fun resolveDurationMs(media: MediaItem, file: File): Long? {
        media.durationSeconds?.takeIf { it > 0L }?.let { return it * 1_000L }
        val retriever = MediaMetadataRetriever()
        return try {
            runCatching {
                retriever.setDataSource(file.absolutePath)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.takeIf { it > 0L }
            }.getOrNull()
        } finally {
            runCatching { retriever.release() }
        }
    }

    fun toggleAlbumShuffle() {
        val media = currentMedia ?: return
        val file = currentFile ?: return
        val durationMs = media.durationSeconds?.takeIf { it > 0L }?.let { it * 1_000L }
        if (_shuffleMode.value == ShuffleMode.ALBUM) {
            publishQueue(
                ShuffleMode.OFF,
                buildAlbumQueue(albumTracks(media, file, _chapters.value), shuffled = false, durationMs = durationMs),
            )
        } else {
            publishQueue(
                ShuffleMode.ALBUM,
                buildAlbumQueue(albumTracks(media, file, _chapters.value), shuffled = true, durationMs = durationMs),
            )
        }
    }

    /** Global shuffle over albums already staged or unlocked on this device (their tags can be read locally). */
    fun startGlobalShuffle() {
        viewModelScope.launch {
            val keepUnlocked = havenCache.storesUnlocked()
            val albums = mutableListOf<AlbumTracks>()
            val durationsMs = mutableMapOf<String, Long?>()
            for (item in mediaRepository.observeAccessible().first()) {
                if (item.kind != MediaKind.AUDIO && item.kind != MediaKind.FILE) continue
                val cid = item.pieceRef?.pieceCid ?: continue
                val file = (if (keepUnlocked) unlockedStore.find(cid) else null) ?: plaintextSpool.find(cid) ?: continue
                val effective = withContext(Dispatchers.IO) { effectiveKindFor(item, file) }
                if (effective != MediaKind.AUDIO) continue
                albums += albumTracks(item, file, resolveChapters(item, file))
                durationsMs[item.id] = withContext(Dispatchers.IO) { resolveDurationMs(item, file) }
            }
            if (albums.isEmpty()) {
                _shuffleNotice.value =
                    "No albums are saved on this device yet. Open an album once — or save some " +
                        "offline from the shelf — then Shuffle all plays everything here."
                return@launch
            }
            publishQueue(ShuffleMode.GLOBAL, buildGlobalQueue(albums, durationsMs = durationsMs))
            logStage("global shuffle albums=${albums.size} tracks=${_playQueue.value.size}")
        }
    }

    private fun albumTracks(media: MediaItem, file: File, chapters: List<AudioChapter>) =
        AlbumTracks(media.id, media.title, file.absolutePath, chapters)

    private suspend fun markReady(media: MediaItem, file: File): Result<File> {
        // A superseded open (feed paging settled elsewhere, background audio
        // materialization finishing after a swipe): the file is staged and cached for
        // the next visit, but chapters/queue/now-playing/seen and the Ready state all
        // belong to the item the reader is actually on now.
        if (itemId.value != media.id) return Result.success(file)
        currentMedia = media
        currentFile = file
        // Presentation kind: the catalogue kind wins whenever it identified the item.
        // Only a FILE catalogue kind (mime and extension both failed — the `*.mp3.enc`
        // case) falls back to sniffing the decrypted plaintext head we just staged.
        // The bytes are downstream of GCM authentication, never ciphertext.
        val effectiveKind = if (media.kind == MediaKind.FILE) {
            val head = runCatching {
                file.inputStream().use { input ->
                    val buffer = ByteArray(haven.mobile.core.domain.MimeSniffer.HEAD_BYTES)
                    var offset = 0
                    while (offset < buffer.size) {
                        val read = input.read(buffer, offset, buffer.size - offset)
                        if (read < 0) break
                        offset += read
                    }
                    if (offset == buffer.size) buffer else buffer.copyOf(offset)
                }
            }.getOrDefault(ByteArray(0))
            haven.mobile.core.domain.MimeSniffer.presentationKind(media.kind, head).also { sniffed ->
                if (sniffed != MediaKind.FILE) {
                    logStage("sniff id=${media.id} FILE->$sniffed mime=${haven.mobile.core.domain.MimeSniffer.sniffMime(head)}")
                }
            }
        } else {
            media.kind
        }
        // Cue points ride out of staging with the file, same moment as the cover art: the
        // read is bounded to the ID3 tag region, so it costs one small sequential read even
        // on a full-album file. Parsed once per item — a new open resets [chapters] first.
        _chapters.value = if (effectiveKind == MediaKind.AUDIO) {
            resolveChapters(media, file).also { chapters ->
                logStage("chapters id=${media.id} n=${chapters.size}")
            }
        } else {
            emptyList()
        }
        if (effectiveKind == MediaKind.AUDIO && _shuffleMode.value == ShuffleMode.OFF) {
            // A cold open builds the album's natural queue. Publish it so a later collapse/expand
            // reconnects to this exact queue rather than rebuilding (and re-applying) it.
            val durationMs = withContext(Dispatchers.IO) { resolveDurationMs(media, file) }
            publishQueue(
                ShuffleMode.OFF,
                buildAlbumQueue(albumTracks(media, file, _chapters.value), shuffled = false, durationMs = durationMs),
            )
        }
        if (effectiveKind == MediaKind.VIDEO || effectiveKind == MediaKind.AUDIO) {
            // Cover art comes out of the media itself: an MP3 with an embedded picture
            // (ID3 APIC) publishes its cache path with the track, and the bar renders it.
            // Extracted once per item — the file is skipped when a previous open left it.
            // Video has no embedded still in this sense, so it keeps the glyph.
            val artwork = if (effectiveKind == MediaKind.AUDIO) {
                extractEmbeddedArtwork(file, artworkFileFor(appContext.cacheDir, media.id))
            } else {
                null
            }
            nowPlaying.open(
                NowPlayingTrack(
                    itemId = media.id,
                    title = media.title,
                    kind = effectiveKind,
                    artworkPath = artwork?.absolutePath,
                    walletAddress = walletSession.address.value,
                ),
            )
        }
        content.value = ContentState.Ready(file, effectiveKind)
        // Seen once the item actually opened: the feed drops it unless hearted.
        viewModelScope.launch { runCatching { seenStore.markSeen(media.id) } }
        return Result.success(file)
    }

    /**
     * Pulls the embedded picture (ID3 APIC / MP4 covr) out of staged plaintext and files it
     * under [target] for the bar to render. Returns null — not failure — when the media
     * carries no picture: most tracks simply have none, and that must not break playback.
     * Runs on the caller's thread; the caller stages off-main already.
     */
    private fun extractEmbeddedArtwork(source: File, target: File): File? {
        // The bar shows a glyph when this returns null, so every outcome is trailed —
        // a silent null here is exactly how "no artwork" reports get stuck.
        if (target.exists()) {
            logStage("artwork hit id=${target.nameWithoutExtension} bytes=${target.length()}")
            return target
        }
        // release() in a finally, not use{}: retriever only grew AutoCloseable on API 29
        // and this module still supports 26.
        val retriever = MediaMetadataRetriever()
        val bytes = try {
            runCatching {
                retriever.setDataSource(source.absolutePath)
                retriever.embeddedPicture
            }.getOrNull()
        } finally {
            runCatching { retriever.release() }
        }
        if (bytes == null) {
            logStage("artwork none id=${target.nameWithoutExtension} staged=${source.length()}")
            return null
        }
        return runCatching {
            target.parentFile?.mkdirs()
            // Atomic like the spool: a half-written cover must never look complete.
            val part = File(target.parentFile, "${target.name}.part")
            part.writeBytes(bytes)
            if (!part.renameTo(target)) {
                part.delete()
                error("artwork rename failed for ${target.name}")
            }
            target
        }.getOrNull()?.also {
            logStage("artwork wrote id=${target.nameWithoutExtension} bytes=${it.length()}")
        } ?: run {
            logStage("artwork write-failed id=${target.nameWithoutExtension}")
            null
        }
    }

    /**
     * FR-FILE-1/2: copy the staged file to a user-chosen SAF location.
     *
     * Copied stream-to-stream rather than read-then-write: a 2GB export must not become a 2GB
     * allocation, which is exactly what the previous `write(bytes)` did.
     */
    fun exportTo(
        media: MediaItem,
        uri: Uri,
        contentResolver: ContentResolver,
        onResult: (Result<Unit>) -> Unit,
    ) {
        if (!media.isExportable()) {
            onResult(
                Result.failure(
                    HavenError.AttestationFailed("Export blocked: this item failed verification"),
                ),
            )
            return
        }
        viewModelScope.launch {
            val prepared = stage(media)
            val file = prepared.getOrNull()
            if (file == null) {
                onResult(
                    Result.failure(prepared.exceptionOrNull() ?: HavenError.Internal("No content")),
                )
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    contentResolver.openOutputStream(uri)?.use { sink ->
                        file.inputStream().buffered(COPY_BUFFER_BYTES).use { source ->
                            source.copyTo(sink, COPY_BUFFER_BYTES)
                        }
                        sink.flush()
                    } ?: error("Could not open $uri for writing")
                }
            }
            onResult(result.map { })
        }
    }

    /**
     * Opens [media] for seekable FEE streaming playback (video, Scheme 2 blobs only):
     * foc's demand-prioritized seekable piece in, [ProgressiveCarFeeRangeSource] over it,
     * the FEE envelope parsed and the CEK unwrapped exactly once into a shared
     * [StreamingSession] the playback service borrows per open. Returns the
     * `havenfee://` URI to play, or null when streaming cannot open (not seekable, no
     * declared plaintext length, piece already cached whole) so the caller falls back
     * to the staged-file path. Mirrors Songbook's `sessionPreparation`.
     */
    private suspend fun tryFeeStream(
        media: MediaItem,
        piece: cloud.filecoin.foc.cache.PieceRef,
        contentKey: ByteArray,
        openingWallet: String?,
    ): Uri? = withContext(Dispatchers.IO) {
        havenCache.openAuthenticated(piece, contentKey)?.let { player ->
            val session = StreamingSession(
                recordKey = media.id,
                pieceCid = piece.pieceCid,
                source = AuthenticatedSource(player),
                envelope = null,
                cek = null,
                lengthBytes = player.length,
            )
            try {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive ||
                    itemId.value != media.id || openingWallet != walletSession.address.value
                ) throw kotlinx.coroutines.CancellationException("Playback request expired")
                return@withContext FeeStreamRegistry.register(session)
            } catch (failure: Throwable) {
                session.close()
                throw failure
            }
        }
        val device = when (val opened = havenCache.openDeviceStream(piece, encrypted = true)) {
            DeviceOpen.Stage -> return@withContext null
            is DeviceOpen.Stream -> opened.source
            null -> null
        }
        runCatching {
            val byteSource = if (device == null) havenCache.openSeekablePiece(piece) ?: return@runCatching null else null
            val source = device ?: ProgressiveCarFeeRangeSource(requireNotNull(byteSource))
            var pending: StreamingSession? = null
            try {
                val env = device?.envelope ?: dev.ic.kotlin.crypto.fee.Fee.readEnvelope(source)
                val plaintextLength = env.plaintextLengthLong
                    ?: throw IllegalStateException("FEE envelope declares no plaintext length")
                require(env.alg == dev.ic.kotlin.crypto.fee.Fee.ALG_STREAM) {
                    "not a seekable Scheme 2 blob"
                }
                // Tag 96 wraps the CEK with the KEK; tag 16 uses the key directly as CEK.
                val cek = if (env.tag == FEE_TAG_ENCRYPT) env.unwrapCek(contentKey) else contentKey.copyOf()
                val onVerified: () -> Unit = {
                    // The seekable transfer verified and installed the whole piece in
                    // the background: refresh residency like the staged path does.
                    // Audio also materializes its chapters/artwork from the verified
                    // piece now (Songbook does the same after streaming starts), so
                    // the track list appears without swapping the playing stream.
                    viewModelScope.launch {
                        runCatching { mediaRepository.noteAccessed(media.id) }
                        if (media.kind == MediaKind.AUDIO || media.kind == MediaKind.FILE) {
                            runCatching { materializeStreamAudioExtras(media, piece) }
                        }
                    }
                }
                val session = StreamingSession(
                    recordKey = media.id,
                    pieceCid = piece.pieceCid,
                    source = source,
                    envelope = env,
                    cek = cek,
                    lengthBytes = plaintextLength,
                    pieceSource = byteSource,
                    onVerifiedComplete = onVerified,
                )
                pending = session
                if (!kotlinx.coroutines.currentCoroutineContext().isActive ||
                    itemId.value != media.id || openingWallet != walletSession.address.value
                ) {
                    throw kotlinx.coroutines.CancellationException("Playback request expired")
                }
                FeeStreamRegistry.register(session).also {
                    if (device != null) onVerified()
                }
            } catch (e: Throwable) {
                runCatching { (pending ?: (source as java.io.Closeable)).close() }
                throw e
            }
        }.onFailure {
            if (device != null || it is kotlinx.coroutines.CancellationException ||
                it is java.io.InterruptedIOException || it !is Exception
            ) throw it
        }.onFailure { throwable ->
            logStage("fee stream open failed id=${media.id}: ${throwable.message}")
        }.getOrNull()
    }

    /**
     * Background materialization for a streaming audio item whose piece just verified:
     * writes the plaintext file quietly (no [ContentState] churn — the stream keeps
     * playing), then publishes chapters and cover art from it. The key comes from the
     * session cache only: if it is gone, chapters simply never appear this open.
     * Mirrors Songbook's post-stream `stage(request)` for chapters/artwork.
     */
    private suspend fun materializeStreamAudioExtras(
        media: MediaItem,
        piece: cloud.filecoin.foc.cache.PieceRef,
        onlyIfMaterialized: Boolean = false,
    ) {
        val keepUnlocked = havenCache.storesUnlocked()
        val existing = (if (keepUnlocked) unlockedStore.find(piece.pieceCid) else null)
            ?: plaintextSpool.find(piece.pieceCid)
        // Warm-ahead publish probe: chapters from an already-materialized file only;
        // never start a second decrypt pass alongside the playing stream.
        if (existing == null && onlyIfMaterialized) return
        val file = existing ?: withContext(Dispatchers.IO) {
            val key = aesKeyCache.getSuspend(
                haven.mobile.core.haven.aol.walletPieceKey(walletSession.address.value, piece.pieceCid),
            ) ?: return@withContext null
            val plaintext = havenCipher.decryptStream(
                key,
                havenCache.stagingPayload(piece),
                null,
            )
            (if (keepUnlocked) unlockedStore.write(piece.pieceCid, plaintext)
            else plaintextSpool.write(piece.pieceCid, plaintext)).getOrNull()
        } ?: return
        val effectiveKind = withContext(Dispatchers.IO) { effectiveKindFor(media, file) }
        if (effectiveKind != MediaKind.AUDIO) return
        // The reader swiped on while the verified piece materialized: the file is
        // cached for the next visit, but its chapters/artwork must not publish over
        // the settled page (same guard as `markReady`).
        if (itemId.value != media.id) return
        val resolvedChapters = resolveChapters(media, file)
        _chapters.value = resolvedChapters
        if (_shuffleMode.value == ShuffleMode.OFF) {
            val durationMs = withContext(Dispatchers.IO) { resolveDurationMs(media, file) }
            publishQueue(
                ShuffleMode.OFF,
                buildAlbumQueue(albumTracks(media, file, resolvedChapters), shuffled = false, durationMs = durationMs),
            )
        }
        val artwork = extractEmbeddedArtwork(file, artworkFileFor(appContext.cacheDir, media.id))
        nowPlaying.open(
            NowPlayingTrack(
                itemId = media.id,
                title = media.title,
                kind = MediaKind.AUDIO,
                artworkPath = artwork?.absolutePath,
                walletAddress = walletSession.address.value,
            ),
        )
        logStage("stream chapters id=${media.id} n=${resolvedChapters.size}")
    }

    /** Publish a terminal failure and hand the same reason back to the caller. */
    private fun fail(code: String, message: String): Result<File> {
        logStage("failed code=$code msg=$message")
        content.value = ContentState.Failed(code = code, message = message)
        return Result.failure(HavenError.Internal("$code: $message"))
    }

    private companion object {
        /** FEE envelope tag whose CEK is wrapped with the key (KEK); other tags use the key as CEK. */
        const val FEE_TAG_ENCRYPT = 96L

        /**
         * Returned by [stage] when seekable streaming started instead of a staged file:
         * the real playable handle is the `havenfee://` URI in [ContentState.Streaming],
         * never this path. Playback callers (`prepare`/`unlock`) ignore the result;
         * export passes `allowStreaming = false` and always gets a real file.
         */
        val STREAMING_PLACEHOLDER_FILE = File("")

        const val STOP_TIMEOUT_MS = 5_000L
        const val COPY_BUFFER_BYTES = 64 * 1024
        /** How many pipeline lines the failure screen can show. */
        const val DIAGNOSTICS_CAP = 12
        const val DIAG_PERSIST_CAP_BYTES = 256_000L
        const val DIAG_PERSIST_KEEP_LINES = 300
    }

    /**
     * One line per pipeline transition, to logcat (`adb logcat -s HavenWatch`),
     * to the in-app [diagnostics] trail, and to a capped file so a repro
     * survives process restart. Timber is a no-op on the JVM
     * without a planted tree, so unit tests stay green.
     */
    /** Monotonic start of the current open, for time-to-first-video markers. */
    @Volatile private var openStartedAtMs: Long = 0L

    internal fun markOpenStarted(nowMs: Long = System.currentTimeMillis()) {
        openStartedAtMs = nowMs
    }

    private fun logStage(msg: String) {
        // Prefix elapsed time since this open started, so a diagnostics trail
        // reads as a time-to-first-video waterfall (ttfv=+1234ms ...) without
        // any new plumbing at the call sites.
        val started = openStartedAtMs
        val line = if (started > 0L) "ttfv=+${System.currentTimeMillis() - started}ms $msg" else msg
        timber.log.Timber.tag("HavenWatch").i(line)
        _diagnostics.value = (_diagnostics.value + line).takeLast(DIAGNOSTICS_CAP)
        // In-memory only strands the reporter when the process dies before they open
        // the failure: persist the same lines so the next wipe is diagnosable after restart.
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val base = appContext.noBackupFilesDir ?: appContext.filesDir
                base.mkdirs()
                val file = File(base, "haven-watch.log")
                file.appendText(line + "\n")
                if (file.length() > DIAG_PERSIST_CAP_BYTES) {
                    val keep = file.readLines().takeLast(DIAG_PERSIST_KEEP_LINES)
                    file.writeText(keep.joinToString("\n") + "\n")
                }
            }
        }
    }
}

/**
 * True when the key service itself is dry (out of cycles) rather than the
 * wallet or gate being at fault — the cue for the donation wording instead
 * of the signing wording.
 */
internal fun Throwable.isOutOfCycles(): Boolean {
    val haystack = ((message ?: "") + " " + (cause?.message ?: "")).lowercase()
    return "out of cycles" in haystack ||
        "out-of-cycles" in haystack ||
        "insufficient cycles" in haystack ||
        "could not perform remote call" in haystack ||
        "ic0504" in haystack ||
        "ic0207" in haystack
}

/** Map a pipeline throwable onto a stable code the Settings event log can also show. */
internal fun Throwable.toFailure(fallbackMessage: String): ContentState.Failed = when (this) {
    is HavenError -> ContentState.Failed(
        code = code,
        message = message.ifBlank { fallbackMessage }
            .ifBlank { "This item couldn't be opened. Please try again." },
    )
    // Unknown throwables deliberately do not leak their raw message (paths,
    // URLs, library internals) onto the reader's error screen; the raw cause
    // is already in the diagnostics log via logStage at the call sites.
    else -> ContentState.Failed(
        code = "INTERNAL",
        message = fallbackMessage.ifBlank { "This item couldn't be opened. Please try again." },
    )
}

/**
 * Map a staging/fetch throwable, preserving a provider-side unavailable cause
 * through cache and spool wrappers. Point-in-time fetch failures and pre-stage
 * availability probes therefore reach the same automatic-return branch.
 */
internal fun Throwable.toStageFailure(fallbackMessage: String): ContentState.Failed {
    val unavailable = generateSequence(this) { it.cause }
        .any { it is PieceUnavailableException }
    return if (unavailable) {
        ContentState.Failed(
            code = "PIECE_UNAVAILABLE",
            message = "No provider could serve this item just now. It may have been removed, or the providers may be unreachable — try again before giving up on it.",
        )
    } else {
        toFailure(fallbackMessage)
    }
}

/**
 * FR-FILE-4. `EXPIRED` is the mirror's marker for a piece whose freshness or integrity check did not
 * hold, so it is not exportable. A function rather than an inline expression because the ViewModel
 * re-checks it after the button has already been enabled.
 */
internal fun MediaItem.isExportable(): Boolean =
    contentCacheStatus != ContentCacheStatus.EXPIRED

/** Only `FILE` needs the save/open-with path; every other kind renders inline. */
internal fun MediaKind.rendersInline(): Boolean = this != MediaKind.FILE

/**
 * Whether the viewer must refuse this item outright. Nothing is refused on
 * [MediaItem.feedLocked] anymore: that flag is a refresh-time, read-only
 * holdings heuristic (failed balance reads and unenabled chains masquerade as
 * "not held"), and the signed Haven-AOL unlock in staging is the authority on
 * access — it refuses for itself, as a Failed state, when the wallet truly
 * does not qualify. Blocking here also starved the feed of its Ready state,
 * so misclassified items could never publish Working/Ready/Streaming at all.
 * Premieres keep their existing public-sheet treatment via [premiereGate].
 */
internal fun MediaItem.watchBlocked(): Boolean = false

/**
 * Only a confirmed unavailable piece may leave the viewer automatically.
 * Every other failure keeps the explicit error screen, retry control, and
 * reader-owned navigation.
 */
internal fun shouldAutoReturnUnavailable(content: ContentState): Boolean =
    content is ContentState.Failed && content.code == "PIECE_UNAVAILABLE"

/**
 * True when the Android device currently has no internet-capable active network
 * (e.g. airplane mode). Returns false on the host JVM (unit tests) or if the
 * connectivity state cannot be read, so real provider unavailability still surfaces.
 */
@android.annotation.SuppressLint("MissingPermission")
internal fun isDeviceOffline(context: Context): Boolean = runCatching {
    if (android.os.Build.FINGERPRINT == null) return false
    val cm = context.getSystemService(android.net.ConnectivityManager::class.java) ?: return false
    val network = cm.activeNetwork ?: return true
    val caps = cm.getNetworkCapabilities(network) ?: return true
    !caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
}.getOrDefault(false)
