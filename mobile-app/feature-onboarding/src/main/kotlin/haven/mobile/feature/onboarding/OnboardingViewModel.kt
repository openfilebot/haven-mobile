package haven.mobile.feature.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.wallet.WalletConfig
import haven.mobile.core.wallet.WalletSession
import haven.mobile.core.xmtp.ShoutboxRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

sealed interface OnboardingUiState {
    data object Idle : OnboardingUiState
    data object Connecting : OnboardingUiState
    data class Connected(val address: String) : OnboardingUiState
    data class Error(val message: String) : OnboardingUiState
}

sealed interface XmtpStepState {
    data object Unknown : XmtpStepState
    data object NeedsJoin : XmtpStepState
    data object Joining : XmtpStepState
    data object Ready : XmtpStepState
    data object Skipped : XmtpStepState
    data class Error(val message: String) : XmtpStepState
}

/**
 * The library-unlock step: after connecting, the holdings check runs
 * read-only; if this wallet already holds a gate token (the common v3
 * per-epoch case), one explained signature unlocks that whole epoch bucket
 * before Library ever opens — Library then auto-plays with no poster tap.
 * [None] is settled-and-nothing-to-do (no held gate, or the check failed:
 * Library's own settle-time auto-sign remains the fallback).
 */
sealed interface UnlockStepState {
    data object Unknown : UnlockStepState
    data object Checking : UnlockStepState
    data class NeedsUnlock(val itemCount: Int) : UnlockStepState
    data object Unlocking : UnlockStepState
    data class Error(val message: String) : UnlockStepState
    data object Ready : UnlockStepState
    data object Skipped : UnlockStepState
    data object None : UnlockStepState

    val settled: Boolean get() = this is Ready || this is Skipped || this is None
}

/**
 * Cap on the post-connect holdings check. Library re-runs the same refresh on
 * entry and signs at settle time, so this check is purely an optimisation to
 * make the first video play without a prompt — it must never be able to
 * strand a just-connected user on the gate behind a slow network.
 */
internal const val UNLOCK_CHECK_TIMEOUT_MS: Long = 20_000L

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val walletSession: WalletSession,
    private val walletConfig: WalletConfig,
    private val shoutboxRepository: ShoutboxRepository,
    private val mediaRepository: MediaRepository,
    private val havenAol: HavenAol,
) : ViewModel() {
    val isWalletConfigured: Boolean = walletConfig.projectId.isNotBlank() && !walletConfig.projectId.startsWith("dummy-")

    private val _uiState = MutableStateFlow<OnboardingUiState>(OnboardingUiState.Idle)
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    val diagnostics: StateFlow<List<String>> = walletSession.diagnostics

    val pairingUri: StateFlow<String?> = walletSession.pairingUri

    /**
     * The one explained XMTP signature: creates/restores this wallet's inbox
     * so the agent can judge replies by holdings and seat the user in the
     * room group. Ready when an inbox already exists (returning users skip
     * the step entirely); NeedsJoin otherwise — the screen offers it with a
     * "skip for now" exit, never auto-fired behind the connect tap.
     */
    private val _xmtpStep = MutableStateFlow<XmtpStepState>(XmtpStepState.Unknown)
    val xmtpStep: StateFlow<XmtpStepState> = _xmtpStep.asStateFlow()

    private val _unlockStep = MutableStateFlow<UnlockStepState>(UnlockStepState.Unknown)
    val unlockStep: StateFlow<UnlockStepState> = _unlockStep.asStateFlow()

    /** In-flight wallet connect, so the waiting screen can cancel the 120s approval poll. */
    private var connectJob: Job? = null

    /** The newest held-epoch bucket awaiting its one signature; set by the check. */
    private var pendingUnlockItems: List<haven.mobile.core.domain.MediaItem> = emptyList()
    private var unlockCheckedFor: String? = null

    /** Address of a device wallet created by this session's connect tap, if any. */
    private var justCreatedDeviceAddress: String? = null

    /** Holdings are proven: now the holdings-judged XMTP room is worth offering. */
    private fun offerXmtpJoin() {
        if (_xmtpStep.value is XmtpStepState.Ready || _xmtpStep.value is XmtpStepState.Skipped ||
            _xmtpStep.value is XmtpStepState.NeedsJoin || _xmtpStep.value is XmtpStepState.Joining
        ) return
        _xmtpStep.value = when {
            shoutboxRepository.hasSkippedIdentity() -> XmtpStepState.Skipped
            else -> XmtpStepState.NeedsJoin
        }
    }

    init {
        viewModelScope.launch {
            walletSession.address.collect { address ->
                // One collector owns every address-driven transition (UI state,
                // XMTP step, unlock check) so the three can never disagree
                // about which wallet this screen is showing.
                _uiState.update {
                    if (address != null) OnboardingUiState.Connected(address)
                    else OnboardingUiState.Idle
                }
                if (address == null) {
                    _xmtpStep.value = XmtpStepState.Unknown
                    _unlockStep.value = UnlockStepState.Unknown
                    unlockCheckedFor = null
                    pendingUnlockItems = emptyList()
                } else if (_xmtpStep.value != XmtpStepState.Ready &&
                    _xmtpStep.value != XmtpStepState.Skipped
                ) {
                    // Deferred until holdings are proven (see offerXmtpJoin):
                    // an empty wallet — above all a just-created device key —
                    // is not asked to join a holdings-judged room on first open.
                    _xmtpStep.value = when {
                        shoutboxRepository.hasStoredIdentity() -> XmtpStepState.Ready
                        // A previous skip sticks: settled immediately, so a
                        // returning user who never wants XMTP lands in Library
                        // on this very pass instead of being re-offered the step.
                        shoutboxRepository.hasSkippedIdentity() -> XmtpStepState.Skipped
                        else -> XmtpStepState.Unknown
                    }
                }
                if (address != null && unlockCheckedFor != address.lowercase()) {
                    unlockCheckedFor = address.lowercase()
                    if (justCreatedDeviceAddress == address.lowercase()) {
                        // Created this tap: empty by construction, so the
                        // holdings check can only time out. Library's
                        // settle-time sign stays the fallback.
                        _unlockStep.value = UnlockStepState.None
                    } else {
                        checkLibraryUnlock(address)
                    }
                }
            }
        }
    }

    fun skipXmtp() {
        if (_xmtpStep.value !is XmtpStepState.Ready) {
            // Persisted, not just in-memory: without this the step came back
            // on every launch for users who had already declined it.
            shoutboxRepository.markIdentitySkipped()
            _xmtpStep.value = XmtpStepState.Skipped
        }
    }

    /** In-flight epoch unlock, so skipping it stops the wait instead of stranding the reader. */
    private var unlockJob: Job? = null

    fun skipUnlock() {
        // Cancel the wait too: skipping the screen while the job runs on would
        // leave the wallet prompt to ambush the reader later in Library.
        unlockJob?.cancel()
        unlockJob = null
        if (!_unlockStep.value.settled) _unlockStep.value = UnlockStepState.Skipped
    }

    /**
     * Read-only holdings detection, then — only when this wallet provably
     * holds a v3 gate whose epoch key is not yet on device — offer the one
     * explained signature that unlocks the bucket. Never auto-fires the
     * wallet prompt: the button on the card is the act of consent, same
     * rule as the XMTP join above it.
     */
    private fun checkLibraryUnlock(address: String) {
        viewModelScope.launch {
            _unlockStep.value = UnlockStepState.Checking
            // Fast path (the returning-user case): onboarding's whole job is
            // getting the reader decrypt-ready, and that state persists on
            // device. If the local mirror already shows accessible items and
            // every sealed bucket already has its epoch key cached, the reader
            // can decrypt today — settle None immediately and auto-advance to
            // Library instead of holding them on the gate behind a network
            // refresh. Only a genuinely uncached bucket (or an empty mirror,
            // e.g. first connect) falls through to the refresh below.
            val local = runCatching { mediaRepository.observeAccessible().first() }
                .getOrDefault(emptyList())
            if (local.isNotEmpty()) {
                val localCandidates = local.filter { item ->
                    (item.kind == MediaKind.VIDEO || item.kind == MediaKind.AUDIO) &&
                        item.isEncrypted && !item.feedLocked && epochBucketKey(item) != null
                }
                if (localCandidates.all { havenAol.hasCachedKey(it) }) {
                    offerXmtpJoin()
                    if (_unlockStep.value is UnlockStepState.Checking) {
                        _unlockStep.value = UnlockStepState.None
                    }
                    return@launch
                }
            }
            // Refresh first so the verdict is this connect's balances, not a
            // stale mirror from a previous session. A failed refresh leaves
            // Library's settle-time auto-sign as the fallback: None, not blocked.
            val refreshed = withTimeoutOrNull(UNLOCK_CHECK_TIMEOUT_MS) {
                mediaRepository.refreshAccessible()
            }
            if (refreshed == null) {
                // Too slow: settle unblocked (Library's settle-time sign is the
                // fallback) instead of holding the user on the gate. Only
                // overwrite a still-Checking state — a user who tapped
                // "Continue to Library" has already settled as Skipped.
                if (_unlockStep.value is UnlockStepState.Checking) {
                    _unlockStep.value = UnlockStepState.None
                }
                return@launch
            }
            val accessible = runCatching { mediaRepository.observeAccessible().first() }
                .getOrDefault(emptyList())
            val candidates = accessible.filter { item ->
                (item.kind == MediaKind.VIDEO || item.kind == MediaKind.AUDIO) &&
                    item.isEncrypted && !item.feedLocked && epochBucketKey(item) != null
            }
            val uncached = candidates.filter { !havenAol.hasCachedKey(it) }
            if (uncached.isEmpty()) {
                _unlockStep.value = UnlockStepState.None
                return@launch
            }
            // One bucket only — the newest candidate's epoch. decryptAll turns
            // a bucket into exactly one signature; other epochs sign later at
            // Library settle, one prompt each, as today.
            if (_unlockStep.value is UnlockStepState.Skipped) return@launch
            val newest = uncached.first()
            pendingUnlockItems = uncached.filter { epochBucketKey(it) == epochBucketKey(newest) }
            offerXmtpJoin()
            _unlockStep.value = UnlockStepState.NeedsUnlock(pendingUnlockItems.size)
        }
    }

    /** The explained one-signature unlock for the detected epoch bucket. */
    fun unlockLibrary() {
        val items = pendingUnlockItems
        if (items.isEmpty() || _unlockStep.value is UnlockStepState.Unlocking) return
        unlockJob = viewModelScope.launch {
            _unlockStep.value = UnlockStepState.Unlocking
            val results = havenAol.decryptAll(items, walletSession)
            _unlockStep.value = if (results.any { it.isSuccess }) {
                UnlockStepState.Ready
            } else {
                UnlockStepState.Error(
                    "That signature didn't unlock the epoch. You can retry, or skip \u2014 " +
                        "Library will ask again when the first video opens.",
                )
            }
        }
    }

    fun joinAgentRoom() {
        if (_xmtpStep.value is XmtpStepState.Joining || _xmtpStep.value is XmtpStepState.Ready) return
        viewModelScope.launch {
            _xmtpStep.value = XmtpStepState.Joining
            _xmtpStep.value = if (shoutboxRepository.ensureIdentity()) {
                shoutboxRepository.clearIdentitySkipped()
                XmtpStepState.Ready
            } else {
                // Surface the repository's actual failure (wallet rejection,
                // dead session, network) instead of guessing "signature":
                // ensureIdentity records it in the shoutbox state before
                // returning false.
                val cause = (shoutboxRepository.state.value.status as? haven.mobile.core.xmtp.ShoutboxStatus.Error)?.message
                XmtpStepState.Error(
                    if (cause != null) {
                        "Couldn't join the agent room yet: $cause " +
                            "You can skip this and join later from the Agent tab."
                    } else {
                        "The room signature didn't complete. You can skip this and join later from the Agent tab."
                    },
                )
            }
        }
    }

    /** Device identity (haven-wear style): no wallet app, silent signing. */
    fun connectDevice() {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            _uiState.value = OnboardingUiState.Connecting
            val existed = walletSession.hasDeviceIdentity()
            val result = walletSession.connectDeviceIdentity()
            val address = result.getOrNull()
            if (!existed && address != null) justCreatedDeviceAddress = address.lowercase()
            if (result.isSuccess && address != null) {
                _uiState.value = OnboardingUiState.Connected(address)
            } else {
                _uiState.value = OnboardingUiState.Error(
                    result.exceptionOrNull()?.message ?: "Couldn't create a device identity"
                )
            }
        }
    }

    fun connect() {
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            _uiState.value = OnboardingUiState.Connecting
            val result = walletSession.connect()
            val address = result.getOrNull()
            if (result.isSuccess && address != null) {
                _uiState.value = OnboardingUiState.Connected(address)
            } else {
                _uiState.value = OnboardingUiState.Error(
                    result.exceptionOrNull()?.message ?: "Unknown error"
                )
            }
        }
    }

    /**
     * Abandons an in-flight connect (the approval poll runs up to 120s). The session
     * poll is delay-based, so cancelling the job stops it promptly; the screen
     * returns to Idle instead of stranding a reader who closed the wallet prompt.
     * A connect that already landed is untouched — the address collector owns that.
     */
    fun cancelConnect() {
        connectJob?.cancel()
        connectJob = null
        if (_uiState.value is OnboardingUiState.Connecting) {
            _uiState.value = OnboardingUiState.Idle
        }
    }

    fun disconnect() {
        connectJob?.cancel()
        connectJob = null
        viewModelScope.launch {
            walletSession.disconnect()
            _uiState.value = OnboardingUiState.Idle
        }
    }
}
/**
 * Bucket identity for a sealed v3 (per-epoch) item, or null when the item is
 * not one this onboarding signature can unlock: same gate + epoch + threshold
 * share one key-service signature. v4 premieres are excluded — their unlock
 * is market-cap-gated, not holdings-gated, and Library/precheck handles them.
 */
internal fun epochBucketKey(item: haven.mobile.core.domain.MediaItem): String? {
    val sealed = item.encryptionMetadata as? GateMetadata.Sealed ?: return null
    if (sealed.version != 3L || sealed.gateTypeConflict) return null
    val gate = item.gate ?: return null
    return listOf(
        gate.chain.lowercase(),
        gate.tokenAddress.lowercase(),
        sealed.epoch?.toString() ?: "none",
        sealed.threshold.trim(),
    ).joinToString(":")
}
