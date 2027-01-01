package haven.mobile.feature.watch

import android.net.Uri
import cloud.filecoin.foc.cache.PieceRef
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.SpoolPins
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.crypto.AesKeyCache
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.cache.stagingPayload
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.haven.aol.walletPieceKey
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Per-item preparation state for feed warm-ahead, keyed by media id. */
sealed interface FeedPrepState {
    data object Working : FeedPrepState

    /** Encrypted and no key cached yet: warming stops here — it never signs. */
    data object NeedsSignature : FeedPrepState

    data class Ready(val prepared: FeedPrepared) : FeedPrepState
    data class Failed(val message: String) : FeedPrepState
}

/**
 * Warm-ahead failures must not publish spool/cache/socket text as the item's failure
 * message. Map to a sentence + the retry the settled page already offers; the raw
 * cause stays in logs/diagnostics. Pure so the copy is unit-tested.
 */
internal fun friendlyFeedPrepError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "timeout" in haystack || "timed out" in haystack || "unable to resolve" in haystack ||
            "unknownhost" in haystack || "socket" in haystack || "network" in haystack ||
            "offline" in haystack || "unreachable" in haystack || "no connection" in haystack ->
            "Couldn't load this item - check your connection and tap Try again."
        "quota" in haystack || "no space" in haystack ->
            "Not enough storage for this item. Free up space in Settings, then tap Try again."
        else -> "This item couldn't be prepared. Tap Try again."
    }
}

/** A warmed, playable preparation for one item: a staged file or a live stream session. */
sealed interface FeedPrepared {
    data class FileReady(val file: File) : FeedPrepared
    data class StreamReady(val uri: Uri, val pieceCid: String) : FeedPrepared
}

/**
 * Feed warm-ahead preparation (the tailored counterpart to Songbook's MediaStager):
 * while the settled page plays, the *next* page's stream or staged file is prepared
 * in the background, so swiping up lands on a transfer that is already running.
 *
 * Songbook's manager is queue-shaped — ExoPlayer opens the next album track a little
 * before the current ends and MediaStager makes that open cheap and deduped. The feed
 * is swipe-shaped instead, so this manager is window-shaped (`current ± 1` page,
 * see [feedWindowIds]): it prepares nothing on its own initiative beyond what
 * [launchPrepare] is asked for, and [retainWindow] drops everything outside the
 * window as the reader moves on.
 *
 * Rules that differ from the settled pipeline, by design:
 *  - **Never signs.** An encrypted item is warmed only when its key is already held
 *    (session cache or the durable per-(gate, epoch) unlock — one signature per epoch
 *    bucket serves every sibling, including after restart). Otherwise preparation
 *    stops at [FeedPrepState.NeedsSignature]; sign-to-open stays a settled-page act.
 *  - **Never publishes.** A finished warm changes no global state: no seen marking,
 *    no now-playing, no chapters. Only [WatchViewModel.prepare] publishing a
 *    [preparationFor] result for the opened item does that, exactly as staging did.
 *  - **Never touches locked or pump pages.** [shouldPrepare] refuses feed-locked items
 *    (type-only — there is nothing to warm) and legacy premiere gates that cannot unlock
 *    in-app. Only VIDEO/AUDIO warm; other kinds settle-prepare as before.
 *  - **Pins what it retains.** Pieces for items still in the window are published to
 *    [SpoolPins] (Songbook pins its queue lookahead the same way), so a spool trim
 *    over budget never evicts the warm-ahead files this manager just staged.
 *
 * Preparation reuses the settled pipeline's own stages, minus publishing: spool /
 * unlocked-store hits first, then a seekable FEE session when the piece is uncached
 * (the transfer keeps running in foc after the reader swipes on), else one live
 * `streamLive` pass into the spool. The stores rename into place only on completion,
 * so a cancelled warm never leaves a half-file looking ready.
 */
@Singleton
class FeedPreparationManager @Inject constructor(
    private val havenAol: HavenAol,
    private val havenCache: HavenCache,
    private val unlockedStore: UnlockedStore,
    private val havenCipher: HavenCipher,
    private val plaintextSpool: PlaintextSpool,
    private val spoolPins: SpoolPins,
    private val aesKeyCache: AesKeyCache,
    private val mediaRepository: MediaRepository,
    private val walletSession: WalletSession,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _states = MutableStateFlow<Map<String, FeedPrepState>>(emptyMap())

    /** Warm-ahead state per media id; absent means never asked (or already evicted). */
    val states: StateFlow<Map<String, FeedPrepState>> = _states

    private class Warm(val media: MediaItem, val wallet: String) {
        lateinit var job: Deferred<FeedPrepared?>
        var uri: Uri? = null

        fun matches(item: MediaItem, address: String?) = wallet == address &&
            media.pieceRef == item.pieceRef && media.gate == item.gate &&
            media.isEncrypted == item.isEncrypted && media.encryptionMetadata == item.encryptionMetadata
    }

    /** A task owns its pin, published state and exact stream handle. Guarded by tasks. */
    private val tasks = mutableMapOf<String, Warm>()

    /**
     * Verified-completion hook for sessions this manager opened, set by the live
     * WatchViewModel (audio chapters materialize there). Null when no viewer is alive;
     * residency is still noted here regardless.
     */
    @Volatile
    var onStreamVerified: ((MediaItem, PieceRef) -> Unit)? = null

    init {
        // An identity change strands every warmed session (keys are wallet-scoped):
        // forget all, mirroring Songbook's MediaStager.forgetAll on identity leave.
        scope.launch {
            var last: String? = null
            var seenFirst = false
            walletSession.address.collect { address ->
                if (!seenFirst) {
                    seenFirst = true
                    last = address
                } else if (address != last) {
                    last = address
                    forgetAll()
                }
            }
        }
    }

    /** A changed wallet, piece or gate cannot inherit a previous ready result. */
    fun preparationFor(media: MediaItem): FeedPrepared? = synchronized(tasks) {
        val warm = tasks[media.id] ?: return null
        if (!shouldPrepare(media) || !warm.matches(media, walletSession.address.value)) return null
        val prepared = (_states.value[media.id] as? FeedPrepState.Ready)?.prepared ?: return null
        when (prepared) {
            is FeedPrepared.StreamReady -> prepared.takeIf { FeeStreamRegistry.sessionFor(it.uri) != null }
            is FeedPrepared.FileReady -> prepared.takeIf { it.file.isFile && it.file.length() > 0 }
        }
    }

    fun launchPrepare(media: MediaItem) {
        if (shouldPrepare(media) && preparationFor(media) == null) taskFor(media)?.job?.start()
    }

    suspend fun prepare(media: MediaItem): FeedPrepared? {
        if (!shouldPrepare(media)) return null
        preparationFor(media)?.let { return it }
        val warm = taskFor(media) ?: return null
        warm.job.await()
        return preparationFor(media)
    }

    private fun taskFor(media: MediaItem): Warm? = synchronized(tasks) {
        val address = walletSession.address.value ?: return null
        val previous = tasks[media.id]
        if (previous != null && previous.matches(media, address) &&
            (!previous.job.isCompleted || preparationFor(media) != null)
        ) return previous
        removeLocked(media.id)
        val warm = Warm(media, address)
        warm.job = scope.async(start = kotlinx.coroutines.CoroutineStart.LAZY) { execute(warm) }
        tasks[media.id] = warm
        publishSpoolPins()
        _states.update { it + (media.id to FeedPrepState.Working) }
        warm
    }

    fun retainWindow(keepIds: Set<String>) = synchronized(tasks) {
        tasks.keys.filterNot(keepIds::contains).forEach(::removeLocked)
    }

    fun forget(id: String) = synchronized(tasks) { removeLocked(id) }

    private fun removeLocked(id: String) {
        val warm = tasks.remove(id) ?: return
        warm.job.cancel()
        warm.uri?.let(FeeStreamRegistry::forget)
        _states.update { it - id }
        publishSpoolPins()
    }

    fun forgetAll() = synchronized(tasks) {
        tasks.keys.toList().forEach(::removeLocked)
        FeeStreamRegistry.forgetAll()
    }

    private fun publishSpoolPins() {
        spoolPins.set(tasks.values.mapNotNull { it.media.pieceRef?.pieceCid })
    }

    private fun retained(warm: Warm) = tasks[warm.media.id] === warm &&
        warm.wallet == walletSession.address.value && warm.job.isActive

    private fun shouldPrepare(media: MediaItem): Boolean {
        if (media.feedLocked) return false
        if (media.kind != MediaKind.VIDEO && media.kind != MediaKind.AUDIO) return false
        if (media.pieceRef == null) return false
        if (walletSession.address.value == null) return false
        // Legacy premiere gates never unlock in-app (the premiere sheet is the whole
        // experience); sealed premieres fall to the key check below instead.
        if (media.premiereGate()?.let { !it.unlockable } == true) return false
        return true
    }

    private suspend fun execute(warm: Warm): FeedPrepared? {
        val prepared = try {
            prepareInternal(warm, requireNotNull(warm.media.pieceRef))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            publish(warm, FeedPrepState.Failed(friendlyFeedPrepError(e)))
            return null
        }
        currentCoroutineContext().ensureActive()
        if (prepared != null) publish(warm, FeedPrepState.Ready(prepared))
        return prepared
    }

    private suspend fun prepareInternal(warm: Warm, piece: PieceRef): FeedPrepared? {
        val media = warm.media
        val keepUnlocked = havenCache.storesUnlocked()

        // Stage 0 mirror: already-playable plaintext on disk.
        (if (keepUnlocked) unlockedStore.find(piece.pieceCid) else null)
            ?.let { return FeedPrepared.FileReady(it) }
        plaintextSpool.find(piece.pieceCid)?.let { return FeedPrepared.FileReady(it) }

        val contentKey: ByteArray? = if (media.isEncrypted) {
            cachedContentKey(media, piece.pieceCid) ?: run {
                publish(warm, FeedPrepState.NeedsSignature)
                return null
            }
        } else {
            null
        }

        // Progressive first for gated A/V: open the seekable session now, while the
        // previous page plays, so the swipe lands on a running transfer (or, for a
        // locally cached FBL multi-part file, an instant range-decrypting session over
        // its cached leaves). Cached legacy single-piece files return null from
        // openSeekablePiece and fall through to staged warming below.
        if (contentKey != null) {
            tryWarmFeeStream(warm, piece, contentKey)?.let { uri ->
                return FeedPrepared.StreamReady(uri, piece.pieceCid)
            }
        }

        // Staged-file warming (Scheme-1 blobs, already-cached pieces, clear media):
        // one live pass into the spool/unlocked store.
        val ciphertext = havenCache.stagingPayload(piece)
        val plaintext = if (contentKey == null) {
            ciphertext
        } else {
            havenCipher.decryptStream(contentKey, ciphertext, null)
        }
        val staged = if (keepUnlocked) {
            unlockedStore.write(piece.pieceCid, plaintext)
        } else {
            plaintextSpool.write(piece.pieceCid, plaintext)
        }
        val file = staged.getOrElse { error -> throw error }
        return FeedPrepared.FileReady(file)
    }

    /**
     * The already-held content key for [media], or null when warming must stop at
     * the signature boundary. Session-cache hit first; then the durable
     * gate/epoch unlock — [HavenAol.decrypt] resolves from that cache with no
     * signature and no canister call, which is exactly the one-sign-per-epoch
     * behaviour the feed relies on. It is never called speculatively: when
     * [HavenAol.hasCachedKey] is false the next step may prompt, so we stop.
     */
    private suspend fun cachedContentKey(media: MediaItem, pieceCid: String): ByteArray? {
        aesKeyCache.getSuspend(walletPieceKey(walletSession.address.value, pieceCid))
            ?.let { return it }
        if (!havenAol.hasCachedKey(media)) return null
        return havenAol.decrypt(media, walletSession).getOrNull()
    }

    /**
     * Opens [media]'s seekable FEE session for warm-ahead playback and registers it
     * in [FeeStreamRegistry] (the `havenfee://` URI the settled player will dial).
     * Mirrors `WatchViewModel.tryFeeStream`; returns null so the caller falls back
     * to staged warming when the blob cannot stream seekably.
     */
    private suspend fun tryWarmFeeStream(
        warm: Warm,
        piece: PieceRef,
        contentKey: ByteArray,
    ): Uri? = withContext(Dispatchers.IO) {
        val media = warm.media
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
                return@withContext synchronized(tasks) {
                    if (!retained(warm)) throw CancellationException("Feed item no longer retained")
                    FeeStreamRegistry.register(session, warm = true).also { warm.uri = it }
                }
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
                // Tag 96 wraps the CEK with the key (KEK); tag 16 uses the key directly as CEK.
                val cek = if (env.tag == FEE_TAG_ENCRYPT) env.unwrapCek(contentKey) else contentKey.copyOf()
                val onVerified: () -> Unit = {
                    scope.launch {
                        if (!synchronized(tasks) { tasks[media.id] === warm && warm.wallet == walletSession.address.value }) return@launch
                        runCatching { mediaRepository.noteAccessed(media.id) }
                        onStreamVerified?.invoke(media, piece)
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
                synchronized(tasks) {
                    if (!retained(warm)) {
                        throw CancellationException("Feed item no longer retained")
                    }
                    FeeStreamRegistry.register(session, warm = true).also { warm.uri = it }
                }.also {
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
        }.getOrNull()
    }

    private fun publish(warm: Warm, state: FeedPrepState) = synchronized(tasks) {
        if (retained(warm)) _states.update { it + (warm.media.id to state) }
    }

    private companion object {
        /** FEE envelope tag whose CEK is wrapped with the key (KEK); other tags use the key as CEK. */
        const val FEE_TAG_ENCRYPT = 96L
    }
}

/**
 * The feed retention window around the settled page: the settled id plus [radius]
 * neighbours on each side (default ±1 page). Pure, so the window rule is unit-testable
 * without a player, a wallet, or a network.
 */
internal fun feedWindowIds(ids: List<String>, settledIndex: Int, radius: Int = 1): Set<String> {
    if (ids.isEmpty() || settledIndex !in ids.indices) return emptySet()
    val from = (settledIndex - radius).coerceAtLeast(0)
    val to = (settledIndex + radius).coerceAtMost(ids.lastIndex)
    return ids.subList(from, to + 1).toSet()
}
