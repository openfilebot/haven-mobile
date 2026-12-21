package haven.mobile.core.wallet

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val NO_IDENTITIES: StateFlow<List<WalletIdentity>> = MutableStateFlow(emptyList())
private val NO_ACTIVE: StateFlow<WalletIdentity?> = MutableStateFlow(null)
private val NOT_LIVE: StateFlow<Boolean> = MutableStateFlow(false)
private val RESTORED: StateFlow<Boolean> = MutableStateFlow(true)
private val NOT_BACKED_UP: StateFlow<Boolean> = MutableStateFlow(false)

interface WalletSession {
    /** The active (browsing) identity's address, live or stored. Null when no identity is known. */
    val address: StateFlow<String?>

    /**
     * True once stored-identity restore has reconciled [address]. False only during
     * cold-start restore, when a null [address] means "not known yet", not "no wallet".
     * Screens that would otherwise flash a disconnected state must gate on this.
     * Defaults to true: sessions without an async restore have nothing to wait for.
     */
    val isRestored: StateFlow<Boolean> get() = RESTORED

    /** All known identities, in the order they were added. */
    val identities: StateFlow<List<WalletIdentity>> get() = NO_IDENTITIES

    /** The active identity, or null when none is known. */
    val activeIdentity: StateFlow<WalletIdentity?> get() = NO_ACTIVE

    /**
     * True when a live WalletConnect session exists for the active identity
     * (so it can sign). A stored identity browses instantly but needs
     * [reconnect] before signing — AppKit holds one live session at a time.
     */
    val isLive: StateFlow<Boolean> get() = NOT_LIVE

    /**
     * Recent wallet-stack diagnostic events (init/restore/delegate/connect), newest last.
     * Surfaced in the onboarding UI so connection failures are visible without adb logcat.
     */
    val diagnostics: StateFlow<List<String>>

    /**
     * Latest WalletConnect pairing URI (wc:…) awaiting wallet approval, if any. Surfaced so the
     * UI can offer a QR / copy fallback when no installed wallet picks up the deep link.
     */
    val pairingUri: StateFlow<String?>

    suspend fun connect(): Result<String>

    /**
     * Makes [address] the active identity. Clears nothing: the previous
     * identity's keys, cache, mirror and settings stay on device for when it
     * is switched back to. Ends the previous live WalletConnect session.
     */
    suspend fun switchTo(address: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("switchTo not supported by this session"))

    /** Connects a wallet that is not the active one, adding/activating its identity. */
    suspend fun connectNewIdentity(): Result<String> = connect()

    /**
     * Creates (or reuses) this device's own wallet and activates it as an
     * identity, haven-wear style: silent local signing, no wallet app, no
     * transactions. Default failure: sessions without a device key.
     */
    suspend fun connectDeviceIdentity(): Result<String> =
        Result.failure(UnsupportedOperationException("device identity not supported by this session"))

    /** True when a device wallet already exists (vs. one about to be created empty). */
    suspend fun hasDeviceIdentity(): Boolean = false

    /**
     * The active device identity's 12 recovery words. Callers must have
     * confirmed the device screen lock first and must show the result only
     * on a FLAG_SECURE surface, off the clipboard and out of logs.
     */
    suspend fun deviceRecoveryWords(): Result<List<String>> =
        Result.failure(UnsupportedOperationException("no device identity on this session"))

    /**
     * True once the user confirmed they wrote the device identity's recovery
     * phrase down. The phrase itself is never stored by this flag — only the
     * fact that a backup exists, per device address. Defaults to false:
     * sessions without a device key have nothing to back up.
     */
    val deviceBackupConfirmed: StateFlow<Boolean> get() = NOT_BACKED_UP

    /** Records that the recovery phrase was written down. */
    suspend fun markDeviceBackupConfirmed(): Result<Unit> =
        Result.failure(UnsupportedOperationException("no device identity on this session"))

    /** Re-establishes a live session for the active (stored) identity. */
    suspend fun reconnect(): Result<String> = connect()

    suspend fun renameIdentity(address: String, label: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("renameIdentity not supported by this session"))

    /** Removes the identity record only; per-identity data wipe is SecurityCleanup's job. */
    suspend fun forgetIdentity(address: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("forgetIdentity not supported by this session"))

    /** Ends the live WalletConnect session. The identity and its data stay on device. */
    suspend fun disconnect()

    suspend fun signTypedDataV4(json: String, chainId: Long): Result<String>

    /**
     * Personal-signs ([personal_sign]) the UTF-8 [message] with the live wallet and
     * returns the `0x`-prefixed 65-byte signature. This is the identity proof XMTP's
     * `SigningKey` needs: the SDK signs its authentication strings with it and verifies
     * recovery against the connected address. Default failure so fakes/tests that never
     * sign a message need not implement it.
     */
    suspend fun signMessage(message: String): Result<String> =
        Result.failure(UnsupportedOperationException("signMessage not supported by this session"))

    /**
     * Submits a contract call through the connected wallet (`eth_sendTransaction`).
     * The wallet signs and broadcasts; [Result] holds the tx hash on success.
     */
    suspend fun sendTransaction(to: String, data: String, chainId: Long, valueHex: String = "0x0"): Result<String>
}
