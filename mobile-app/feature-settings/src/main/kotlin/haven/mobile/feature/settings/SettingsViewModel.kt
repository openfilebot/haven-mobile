package haven.mobile.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.cache.AUTOMATIC_QUOTA
import haven.mobile.core.cache.DEFAULT_SPOOL_BUDGET_BYTES
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.MIN_SPOOL_BUDGET_BYTES
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.mirror.DEFAULT_SHOUTBOX_ROOM_URL
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.cache.mirror.BlockedOwnersStore
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaKind
import cloud.filecoin.foc.cache.FocChain
import haven.mobile.core.security.SecurityCleanup
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CacheUsage(
    val usedBytes: Long,
    val quotaBytes: Long,
    val itemCount: Int,
)

/**
 * Which Filecoin Onchain Cloud network to fetch pieces from.
 * [AUTOMATIC] keeps the per-record inference (gate chain, then the Arkiv endpoint);
 * [CALIBRATION] is the default a reader who never chooses gets (mirrored from Songbook).
 */
enum class FocNetworkChoice { AUTOMATIC, CALIBRATION, MAINNET }

data class SettingsUiState(
    val walletAddress: String?,
    val quotaBytes: Long,
    val ttlDays: Int,
    val clearOnDisconnect: Boolean,
    /** Gated content is stored decrypted on this device. On by default. */
    val keepUnlocked: Boolean = true,
    /** The feed hides locked items; only what this wallet holds is shown. */
    val onlyHeldInFeed: Boolean = false,
    /** The feed hides items already opened and not hearted. Off by default. */
    val hideSeenInFeed: Boolean = false,
    /** Media kinds the feed shows; every kind by default. */
    val feedMediaKinds: Set<MediaKind> = MediaKind.entries.toSet(),
    /** The XMTP shoutbox room URL; the public room by default. */
    val shoutboxRoomUrl: String = DEFAULT_SHOUTBOX_ROOM_URL,
    /** Which of Haven-AOL's chains are checked for access. Sepolia only until changed. */
    val enabledChains: Set<HavenChain>,
    /** Application-wide Filecoin network for piece retrieval. Calibration until changed. */
    val focNetwork: FocNetworkChoice = FocNetworkChoice.CALIBRATION,
    /** Room for staged plaintext copies the player reads. 8 GiB until changed. */
    val spoolBudgetBytes: Long = DEFAULT_SPOOL_BUDGET_BYTES,
    val usage: CacheUsage?,
    val recentEvents: List<String>,
    val isWorking: Boolean = false,
    val message: String? = null,
)

/**
 * Settings.
 *
 * Preferences are read as flows rather than sampled once with `first()`, so a value written here
 * (or by the eviction job) is reflected without a manual reload — the previous implementation
 * called `loadSettings()` after every setter, which meant three DataStore reads and a `space()`
 * disk walk per slider frame.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val havenCache: HavenCache,
    private val unlockedStore: UnlockedStore,
    private val securityCleanup: SecurityCleanup,
    private val walletSession: WalletSession,
    private val blockedOwnersStore: BlockedOwnersStore,
) : ViewModel() {

    fun blockedUploaders(wallet: String) = blockedOwnersStore.forWallet(wallet)

    suspend fun changeBlock(wallet: String, owner: String, blocked: Boolean) {
        blockedOwnersStore.setBlocked(owner, blocked, expectedWallet = wallet)
    }

    /** True when the active identity is this device's own key (haven-wear style). */
    val isDeviceIdentity: StateFlow<Boolean> = walletSession.activeIdentity
        .map { it?.connector == haven.mobile.core.wallet.WalletSessionImpl.DEVICE_CONNECTOR }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Recovery words while the export dialog is open; null otherwise, never persisted. */
    private val _recoveryWords = MutableStateFlow<List<String>?>(null)
    val recoveryWords: StateFlow<List<String>?> = _recoveryWords

    /** Load the device identity's recovery words (screen lock already confirmed by UI). */
    fun revealRecoveryWords() {
        viewModelScope.launch {
            walletSession.deviceRecoveryWords()
                .onSuccess { _recoveryWords.value = it }
                .onFailure { message.value = it.message ?: "Couldn't export the recovery phrase." }
        }
    }

    /** Drop the words from memory as soon as the export surface closes. */
    fun clearRecoveryWords() {
        _recoveryWords.value = null
    }

    /** True once this device identity's phrase was confirmed written down. */
    val deviceBackupConfirmed: StateFlow<Boolean> = walletSession.deviceBackupConfirmed

    /** Records the backup confirmation and closes the export dialog. */
    fun confirmBackupDone() {
        viewModelScope.launch {
            walletSession.markDeviceBackupConfirmed()
            clearRecoveryWords()
        }
    }

    private val usage = MutableStateFlow<CacheUsage?>(null)
    private val working = MutableStateFlow(false)
    private val message = MutableStateFlow<String?>(null)

    /**
     * FR-OBS-2: last 100 events, in memory only. Deliberately not persisted — the log can name
     * gates and CIDs, and none of that should outlive the process, let alone a disconnect.
     */
    private val events = MutableStateFlow<List<String>>(emptyList())

    private val preferences = combine(
        settingsRepository.cacheQuotaBytes,
        settingsRepository.cacheTtlDays,
        settingsRepository.clearOnDisconnect,
        settingsRepository.enabledChains,
        settingsRepository.keepUnlocked,
    ) { quota, ttl, clearOnDisconnect, chains, keepUnlocked ->
        Preferences(quota, ttl, clearOnDisconnect, chains, keepUnlocked)
    }

    private val transient = combine(usage, working, message, events) { u, isWorking, msg, log ->
        TransientState(u, isWorking, msg, log)
    }

    private val withFocNetwork = combine(
        preferences,
        settingsRepository.focNetwork,
        settingsRepository.onlyHeldInFeed,
        settingsRepository.feedMediaKinds,
        settingsRepository.hideSeenInFeed,
    ) { prefs, foc, onlyHeld, kinds, hideSeen ->
        FeedPreferences(prefs, foc, onlyHeld, kinds, hideSeen)
    }

    val uiState: StateFlow<SettingsUiState> =
        combine(withFocNetwork, walletSession.address, transient, settingsRepository.shoutboxRoomUrl, settingsRepository.spoolBudgetBytes) { (prefs, foc, onlyHeld, kinds, hideSeen), address, t, roomUrl, spoolBytes ->
            SettingsUiState(
                walletAddress = address,
                quotaBytes = prefs.quotaBytes,
                ttlDays = prefs.ttlDays,
                clearOnDisconnect = prefs.clearOnDisconnect,
                keepUnlocked = prefs.keepUnlocked,
                onlyHeldInFeed = onlyHeld,
                hideSeenInFeed = hideSeen,
                feedMediaKinds = kinds,
                shoutboxRoomUrl = roomUrl,
                enabledChains = prefs.chains,
                focNetwork = when (foc) {
                    FocChain.CALIBRATION -> FocNetworkChoice.CALIBRATION
                    FocChain.MAINNET -> FocNetworkChoice.MAINNET
                    null -> FocNetworkChoice.AUTOMATIC
                },
                spoolBudgetBytes = spoolBytes,
                usage = t.usage,
                recentEvents = t.events,
                isWorking = t.working,
                message = t.message,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            SettingsUiState(
                walletAddress = null,
                quotaBytes = DEFAULT_QUOTA_BYTES,
                ttlDays = DEFAULT_TTL_DAYS,
                clearOnDisconnect = false,
                enabledChains = setOf(HavenChain.ETH_SEPOLIA),
                focNetwork = FocNetworkChoice.CALIBRATION,
                usage = null,
                recentEvents = emptyList(),
            ),
        )

    init {
        refreshUsage()
    }

    fun refreshUsage() {
        viewModelScope.launch {
            val space = runCatching { havenCache.space() }.getOrNull() ?: return@launch
            val unlockedBytes = runCatching { unlockedStore.usedBytes() }.getOrDefault(0L)
            usage.value = CacheUsage(
                usedBytes = space.usedBytes + unlockedBytes,
                quotaBytes = space.quotaBytes,
                itemCount = space.itemCount,
            )
        }
    }

    fun setQuotaBytes(bytes: Long) {
        viewModelScope.launch {
            settingsRepository.setCacheQuotaBytes(bytes)
            record("cache.quota_bytes = $bytes")
            refreshUsage()
        }
    }

    fun setSpoolBudgetBytes(bytes: Long) {
        val coerced = bytes.coerceAtLeast(MIN_SPOOL_BUDGET_BYTES)
        viewModelScope.launch {
            settingsRepository.setSpoolBudgetBytes(coerced)
            record("cache.spool_budget_bytes = $coerced")
        }
    }

    /** Automatic sizing on, or back to a fixed limit ([MANUAL_DEFAULT_BYTES] to start). */
    fun setAutomaticQuota(enabled: Boolean) {
        setQuotaBytes(if (enabled) AUTOMATIC_QUOTA else MANUAL_DEFAULT_BYTES)
    }

    /**
     * Switching storage mode swaps the cache directory (see HavenCacheImpl): the old mode's content
     * is deleted right away, so turning this off leaves no decrypted file behind, and gated items
     * re-download on next open either way. `refreshUsage` forces that rebuild now rather than on the
     * next open.
     */
    fun setKeepUnlocked(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setKeepUnlocked(enabled)
            record("cache.keep_unlocked = $enabled")
            // Track the wipe honestly (cf. clearCache): the confirmation dialog
            // promised deletion, so a failed clear must say so, not claim removal.
            val removed = if (enabled) {
                true
            } else {
                walletSession.address.value?.let { address ->
                    runCatching { unlockedStore.clearFor(address) }.isSuccess &&
                        runCatching { havenCache.clearUnlockedFor(address) }.isSuccess
                } ?: true
            }
            if (!removed) record("KEEP_UNLOCKED_CLEAR_FAILED")
            refreshUsage()
            message.value = when {
                enabled -> "Unlocked content will be kept on this device"
                removed -> "Unlocked content removed from this device"
                else -> "Couldn't remove all unlocked content. Try turning it off again."
            }
        }
    }

    fun setOnlyHeldInFeed(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setOnlyHeldInFeed(enabled)
            record("feed.only_held = $enabled")
        }
    }

    fun setHideSeenInFeed(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setHideSeenInFeed(enabled)
            record("feed.hide_seen = $enabled")
        }
    }

    /**
     * Turn a media kind on or off in the feed. Refuses to leave the set empty for
     * the same reason [toggleChain] does: an empty feed with no explanation is a
     * mis-tap, not a preference.
     */
    fun toggleFeedMediaKind(kind: MediaKind) {
        viewModelScope.launch {
            val current = uiState.value.feedMediaKinds
            val next = if (kind in current) current - kind else current + kind
            if (next.isEmpty()) {
                message.value = "At least one media type has to stay on"
                return@launch
            }
            settingsRepository.setFeedMediaKinds(next)
            record("feed.media_kinds = ${next.joinToString(",") { it.name }}")
        }
    }

    /** Back to the default: every media kind in the feed. */
    fun showAllFeedMediaKinds() {
        viewModelScope.launch {
            settingsRepository.setFeedMediaKinds(MediaKind.entries.toSet())
            record("feed.media_kinds = ALL")
        }
    }

    /** Stores the shoutbox room URL verbatim; normalization happens at use. Blank stores the default. */
    fun setShoutboxRoomUrl(url: String) {
        val trimmed = url.trim()
        viewModelScope.launch {
            if (trimmed.isNotEmpty() && !isUsableRoomUrl(trimmed)) {
                // Unparseable/hostless input silently falls back to the public
                // room at join time (ShoutboxProtocol.normalizeRoomUrl) - refuse
                // it here instead of stranding the reader in the wrong room
                // while reporting a successful save.
                message.value =
                    "That doesn't look like a room URL - nothing was changed. " +
                        "Use the full address, like $DEFAULT_SHOUTBOX_ROOM_URL."
                return@launch
            }
            settingsRepository.setShoutboxRoomUrl(url)
            record("xmtp.room_url = ${trimmed.ifEmpty { DEFAULT_SHOUTBOX_ROOM_URL }}")
            message.value = if (trimmed.isEmpty()) {
                "Shoutbox room reset to the public default"
            } else {
                "Shoutbox room saved"
            }
        }
    }

    /** Back to the public default room. */
    fun resetShoutboxRoomUrl() = setShoutboxRoomUrl("")

    fun setTtlDays(days: Int) {
        viewModelScope.launch {
            settingsRepository.setCacheTtlDays(days)
            record("cache.ttl_days = $days")
        }
    }

    fun setFocNetwork(choice: FocNetworkChoice) {
        viewModelScope.launch {
            settingsRepository.setFocNetwork(
                when (choice) {
                    FocNetworkChoice.AUTOMATIC -> null
                    FocNetworkChoice.CALIBRATION -> FocChain.CALIBRATION
                    FocNetworkChoice.MAINNET -> FocChain.MAINNET
                },
            )
            record("foc.network = ${choice.name.lowercase()}")
        }
    }

    fun setClearOnDisconnect(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setClearOnDisconnect(enabled)
            record("cache.clear_on_disconnect = $enabled")
        }
    }

    /**
     * Turn a chain on or off for access checks.
     *
     * Refuses to leave the set empty: with nothing checked, every gate reads as unavailable and the
     * library empties out with no explanation the reader could act on. Turning the last one off is
     * almost certainly a mis-tap.
     */
    fun toggleChain(chain: HavenChain) {
        viewModelScope.launch {
            val current = uiState.value.enabledChains
            val next = if (chain in current) current - chain else current + chain
            if (next.isEmpty()) {
                message.value = "At least one network has to stay on"
                return@launch
            }
            settingsRepository.setEnabledChains(next)
            record("access.enabled_chains = ${next.joinToString(",") { it.aolVariant }}")
        }
    }

    private data class FeedPreferences(
        val prefs: Preferences,
        val focNetwork: FocChain?,
        val onlyHeldInFeed: Boolean,
        val feedMediaKinds: Set<MediaKind>,
        val hideSeenInFeed: Boolean,
    )

    private data class Preferences(
        val quotaBytes: Long,
        val ttlDays: Int,
        val clearOnDisconnect: Boolean,
        val chains: Set<HavenChain>,
        val keepUnlocked: Boolean,
    )

    fun clearCache() {
        val address = walletSession.address.value ?: return
        viewModelScope.launch {
            working.value = true
            val cleared = runCatching {
                havenCache.clearFor(address)
                unlockedStore.clearFor(address)
            }.isSuccess
            if (!cleared) record("CLEAR_CACHE_FAILED")
            working.value = false
            refreshUsage()
            // Never claim success on failure: the reader must know the cache is still there.
            message.value = if (cleared) "Cached content cleared" else "Couldn't clear cached content. Try again."
            if (cleared) record("cache cleared for wallet")
        }
    }

    /**
     * Disconnect runs the security cleanup fan-out first and reports which steps failed. A
     * partially failed wipe is exactly the case a user must be told about, so the per-step
     * outcome is written to the event log instead of being swallowed.
     */
    fun disconnect() {
        val address = walletSession.address.value
        viewModelScope.launch {
            working.value = true
            if (address != null) {
                val report = runCatching { securityCleanup.runDisconnect(address) }.getOrNull()
                if (report == null) {
                    record("DISCONNECT_CLEANUP_THREW")
                } else {
                    report.steps.filter { !it.ok }.forEach { step ->
                        record("DISCONNECT_STEP_FAILED ${step.name} ${step.errorCode ?: ""}")
                    }
                    message.value = if (report.overallOk) {
                        "Disconnected and wiped local data"
                    } else {
                        "Disconnected, but some local data could not be removed"
                    }
                }
            }
            walletSession.disconnect()
            working.value = false
            usage.value = null
        }
    }

    fun consumeMessage() {
        message.value = null
    }

    fun clearEvents() {
        events.value = emptyList()
    }

    private fun record(entry: String) {
        events.value = (listOf(entry) + events.value).take(MAX_EVENTS)
    }

    private data class TransientState(
        val usage: CacheUsage?,
        val working: Boolean,
        val message: String?,
        val events: List<String>,
    )

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
        const val MAX_EVENTS = 100
        const val DEFAULT_QUOTA_BYTES = AUTOMATIC_QUOTA
        const val MANUAL_DEFAULT_BYTES = 2L * 1024 * 1024 * 1024
        const val DEFAULT_TTL_DAYS = 30
    }
}

/**
 * The accept rule of core-xmtp's ShoutboxProtocol.normalizeRoomUrl (scheme +
 * host required, else the public default): input failing it would silently
 * join the public room instead of the room the reader typed. Pure/tested.
 */
internal fun isUsableRoomUrl(raw: String): Boolean {
    val uri = runCatching { java.net.URI(raw.trim()) }.getOrNull() ?: return false
    return !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()
}

/**
 * The diagnostics log as a shareable plain-text block (FR-OBS-2's optional
 * export): version header + every recorded event, newest first as stored.
 * No wallet address or keys ever enter [events] - they are action records.
 * Pure so the export shape is unit-tested.
 */
internal fun diagnosticsShareText(versionLabel: String, events: List<String>): String =
    buildString {
        append("OpenFileBot diagnostics (")
        append(versionLabel)
        appendLine(")")
        appendLine()
        if (events.isEmpty()) {
            appendLine("No events recorded this session.")
        } else {
            events.forEach { appendLine(it) }
        }
    }
