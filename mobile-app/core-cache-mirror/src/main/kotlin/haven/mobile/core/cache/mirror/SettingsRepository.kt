package haven.mobile.core.cache.mirror

import cloud.filecoin.foc.cache.FocChain
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaKind
import kotlinx.coroutines.flow.Flow

/** The public room web3-desktop defaults to — the app's default shoutbox room. */
const val DEFAULT_SHOUTBOX_ROOM_URL: String = "https://shoutbox.pinme.dev/default"

interface SettingsRepository {
    /** Bytes, or `AUTOMATIC_QUOTA` (0) for "size automatically" — the default. */
    val cacheQuotaBytes: Flow<Long>
    val cacheTtlDays: Flow<Int>
    val clearOnDisconnect: Flow<Boolean>

    /** Store gated content decrypted so it opens without a key or network. On by default. */
    val keepUnlocked: Flow<Boolean>

    /**
     * Feed shows only what this wallet holds — locked rows are hidden instead of
     * rendered as type-only cards. Off by default: the feed is the whole catalogue,
     * locked items included, and this is a reader choice on top of it.
     */
    val onlyHeldInFeed: Flow<Boolean>

    /**
     * Feed hides items this wallet already opened and did not heart. On by default:
     * watched-and-unhearted is read, and the feed is what is next. Hearted items stay
     * visible after opening. Defaulted here so lightweight fakes need not implement it.
     */
    val hideSeenInFeed: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(true)

    /** Stores the hide-seen choice. */
    suspend fun setHideSeenInFeed(enabled: Boolean) = Unit

    /**
     * Playback speed multiplier — application-wide, not per identity (a
     * listening preference, like the Foc network below). Stored raw;
     * feature-watch snaps it to a preset before applying. 1× until changed.
     */
    val playbackSpeed: Flow<Float>
        get() = kotlinx.coroutines.flow.flowOf(1f)

    /** Stores the playback speed multiplier. */
    suspend fun setPlaybackSpeed(speed: Float) = Unit

    /**
     * Which media kinds the feed shows. Defaults to every kind — the feed is the
     * whole catalogue unless the reader narrows it in Settings.
     *
     * Like [enabledChains], a missing, empty or unreadable stored value reads as
     * "everything", so a bad write cannot silently empty the feed.
     */
    val feedMediaKinds: Flow<Set<MediaKind>>

    /**
     * How the library presents the catalogue (`"feed"`, `"grid"`, or `"list"`).
     * Defaults to `"feed"` (the full-screen vertical pager); switching to `"grid"`
     * or `"list"` opens the Archive Shelf for high-density browsing and batch
     * offline pack staging, persisted per identity across restarts.
     */
    val libraryDisplayMode: Flow<String>
        get() = kotlinx.coroutines.flow.flowOf("feed")

    /** Stores the library display mode (`"feed"`, `"grid"`, or `"list"`). */
    suspend fun setLibraryDisplayMode(mode: String) = Unit

    /**
     * Which of Haven-AOL's chains to check for access.
     *
     * A reader's assets are spread across chains, and every chain in scope is a balance query per gate —
     * so this is both a correctness setting and a cost one. Defaults to Sepolia only (the testnet
     * catalogue this deployment reads); the mainnets are available for anyone whose gates live there.
     *
     * An empty set is treated as "the defaults" rather than "check nothing", so a bad write cannot
     * silently empty someone's library.
     */
    val enabledChains: Flow<Set<HavenChain>>

    /**
     * True only when the reader actually picked chains in Settings (a stored
     * value exists and parses). False on a fresh install, where
     * [enabledChains] is just the Sepolia gate-check fallback. Trading must
     * not read that fallback as a deliberate Sepolia trade choice.
     * Defaulted so lightweight fakes need not implement it.
     */
    val enabledChainsExplicit: Flow<Boolean>
        get() = kotlinx.coroutines.flow.flowOf(false)

    /**
     * The chain set trade/deposit resolution may use: the reader's pick when
     * they made one, empty (resolver defaults apply) when they never did.
     * Gate checking keeps using [enabledChains] and its Sepolia fallback.
     */
    val tradeEnabledChains: Flow<Set<HavenChain>>
        get() = kotlinx.coroutines.flow.combine(enabledChains, enabledChainsExplicit) { chains, explicit ->
            if (explicit) chains else emptySet()
        }

    /**
     * The XMTP shoutbox room URL this wallet's chats resolve to. Per-wallet
     * scoped like the feed settings. Defaults to the public web3-desktop
     * room; normalization (scheme/host/path rules) happens at use in
     * core-xmtp's ShoutboxProtocol, so the stored value may be raw user input.
     * Defaulted here so lightweight fakes need not implement it.
     */
    val shoutboxRoomUrl: Flow<String>
        get() = kotlinx.coroutines.flow.flowOf(DEFAULT_SHOUTBOX_ROOM_URL)

    /** Stores [url] verbatim (trimmed); blank resets to the default room. */
    suspend fun setShoutboxRoomUrl(url: String) = Unit

    /**
     * Budget for staged plaintext (the spool the player reads), in bytes, per identity.
     * Defaults to 8 GiB and never reads below 1 GiB, so a stored value from a smaller
     * device cannot make a long video unstageable here.
     */
    val spoolBudgetBytes: Flow<Long>

    suspend fun setSpoolBudgetBytes(bytes: Long)

    suspend fun setCacheQuotaBytes(bytes: Long)
    suspend fun setCacheTtlDays(days: Int)
    suspend fun setClearOnDisconnect(enabled: Boolean)
    suspend fun setKeepUnlocked(enabled: Boolean)
    suspend fun setOnlyHeldInFeed(enabled: Boolean)
    suspend fun setFeedMediaKinds(kinds: Set<MediaKind>)
    suspend fun setEnabledChains(chains: Set<HavenChain>)

    /**
     * Which Filecoin Onchain Cloud network pieces are fetched from — application-wide, not
     * per wallet, because the network is a property of the deployment being read, not of the
     * identity reading it.
     *
     * Defaults to [FocChain.CALIBRATION]: a missing or unreadable stored value reads as
     * calibration, so automatic is the explicit choice, stored as such. `null` means automatic:
     * per-record gate chain when present, otherwise inferred from the Arkiv endpoint (testnet
     * means calibration, anything else mainnet). A non-null value forces that network for every record.
     *
     * Unlike the cache preferences this is stored under a plain (unscoped) DataStore key —
     * it is not per identity, and [clearFor] deliberately leaves it alone.
     */
    val focNetwork: Flow<FocChain?>

    suspend fun setFocNetwork(network: FocChain?)

    /** Deletes every preference stored under [walletAddress]'s identity namespace. */
    suspend fun clearFor(walletAddress: String)
}
