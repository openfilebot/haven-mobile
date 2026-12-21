package haven.mobile.core.cache.mirror

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cloud.filecoin.foc.cache.FocChain
import haven.mobile.core.cache.DEFAULT_SPOOL_BUDGET_BYTES
import haven.mobile.core.cache.MIN_SPOOL_BUDGET_BYTES
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsDataStore by preferencesDataStore(name = "haven-settings")

/** DataStore key for [base] under [walletLower]'s namespace; the plain base key when no wallet. */
internal fun scopedSettingsKey(walletLower: String?, base: String): String =
    if (walletLower.isNullOrBlank()) base else "id/$walletLower/$base"

/** Per-identity value wins, then the legacy global value, then the default. */
internal fun <T> resolveScoped(scoped: T?, legacy: T?, default: T): T = scoped ?: legacy ?: default

/**
 * Parses a stored spool budget. Unreadable reads as null (the flow's 8 GiB default applies);
 * anything below the 1 GiB floor is raised to it, so a value written for a smaller device
 * cannot make a long video unstageable here.
 */
internal fun parseSpoolBudget(raw: String?): Long? =
    raw?.toLongOrNull()?.coerceAtLeast(MIN_SPOOL_BUDGET_BYTES)

/**
 * Parses a stored FOC network. Missing or unreadable reads as calibration — the default
 * deployment network — so "automatic" ([null]) is only ever the explicit `auto` choice a
 * reader made in Settings, never the accidental result of a bad write.
 */
internal fun parseFocNetwork(raw: String?): FocChain? = when (raw) {
    "calibration" -> FocChain.CALIBRATION
    "mainnet" -> FocChain.MAINNET
    "auto" -> null
    else -> FocChain.CALIBRATION
}

/**
 * Parses a stored enabled-chains list. Missing, empty or unreadable reads as Sepolia only —
 * the default for a reader who has never touched the setting, mirrored from Songbook. A
 * stored value that no longer parses must not leave a reader with nothing checked.
 */
internal fun parseEnabledChains(raw: String?): Set<HavenChain> =
    raw?.split(",")
        ?.mapNotNull { name -> HavenChain.entries.firstOrNull { it.name == name.trim() } }
        ?.toSet()
        ?.takeIf { it.isNotEmpty() }
        ?: setOf(HavenChain.ETH_SEPOLIA)

/** True when [raw] holds at least one parseable chain — a real stored selection. */
internal fun parseEnabledChainsExplicit(raw: String?): Boolean =
    raw?.split(",")
        ?.mapNotNull { name -> HavenChain.entries.firstOrNull { it.name == name.trim() } }
        ?.isNotEmpty() == true

/**
 * Parses a stored media-kind list. Missing, empty or unreadable reads as every kind:
 * a stored value that no longer parses must not leave the feed showing nothing.
 */
internal fun parseFeedMediaKinds(raw: String?): Set<MediaKind> =
    raw?.split(",")
        ?.mapNotNull { name -> MediaKind.entries.firstOrNull { it.name == name.trim() } }
        ?.toSet()
        ?.takeIf { it.isNotEmpty() }
        ?: MediaKind.entries.toSet()

/**
 * Parses a stored library display mode. Missing or unknown values default to `"feed"`
 * (the full-screen vertical pager); `"grid"` and `"list"` restore the Archive Shelf.
 */
internal fun parseLibraryDisplayMode(raw: String?): String = when (raw?.trim()?.lowercase()) {
    "grid" -> "grid"
    "list" -> "list"
    else -> "feed"
}

@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class SettingsRepositoryImpl @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) : SettingsRepository {

    companion object {
        private const val QUOTA_BASE = "cache.quota_bytes"
        private const val TTL_BASE = "cache.ttl_days"
        private const val CLEAR_BASE = "cache.clear_on_disconnect"
        private const val CHAINS_BASE = "access.enabled_chains"
        private const val KEEP_BASE = "cache.keep_unlocked"
        private const val SPOOL_BASE = "cache.spool_budget_bytes"
        private const val ONLY_HELD_BASE = "feed.only_held"
        private const val HIDE_SEEN_BASE = "feed.hide_seen"
        private const val MEDIA_KINDS_BASE = "feed.media_kinds"
        private const val LIBRARY_MODE_BASE = "library.display_mode"
        private const val ROOM_URL_BASE = "xmtp.room_url"
        private const val PLAYBACK_SPEED_KEY = "playback.speed"
        private const val FOC_NETWORK_KEY = "foc.network"
        private const val FOC_NETWORK_CALIBRATION = "calibration"
        private const val FOC_NETWORK_MAINNET = "mainnet"
        private const val FOC_NETWORK_AUTO = "auto"
        private const val SEPARATOR = ","
        /** Automatic (`AUTOMATIC_QUOTA`): foc sizes the cache from free space. */
        private const val DEFAULT_QUOTA_BYTES = 0L
        private const val DEFAULT_TTL_DAYS = 30
        // Off by default: disconnecting ends the session, it does not delete
        // the offline library. Wiping stays available as an explicit opt-in.
        private const val DEFAULT_CLEAR_ON_DISCONNECT = false
    }

    private fun walletLower(): String? = walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    private fun keyFor(base: String, walletLower: String?) = stringPreferencesKey(scopedSettingsKey(walletLower, base))
    private fun legacyKeyFor(base: String) = stringPreferencesKey(base)

    private fun <T> scopedFlow(base: String, default: T, parse: (String) -> T?): Flow<T> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            context.settingsDataStore.data.map { prefs ->
                resolveScoped(
                    prefs[keyFor(base, lower)]?.let(parse),
                    prefs[legacyKeyFor(base)]?.let(parse),
                    default,
                )
            }
        }

    override val cacheQuotaBytes: Flow<Long> =
        scopedFlow(QUOTA_BASE, DEFAULT_QUOTA_BYTES) { it.toLongOrNull() }

    // Application-wide, not per identity: plain unscoped key, and clearFor() below must not remove it.
    override val shoutboxRoomUrl: Flow<String> =
        scopedFlow(ROOM_URL_BASE, DEFAULT_SHOUTBOX_ROOM_URL) { it.takeIf { s -> s.isNotBlank() } }

    // Application-wide like focNetwork: a listening preference, not identity data.
    override val playbackSpeed: Flow<Float> =
        context.settingsDataStore.data.map { prefs ->
            prefs[stringPreferencesKey(PLAYBACK_SPEED_KEY)]?.toFloatOrNull()
                ?.takeIf { it > 0f } ?: 1f
        }

    override val focNetwork: Flow<FocChain?> =
        context.settingsDataStore.data.map { prefs ->
            parseFocNetwork(prefs[stringPreferencesKey(FOC_NETWORK_KEY)])
        }

    override val cacheTtlDays: Flow<Int> =
        scopedFlow(TTL_BASE, DEFAULT_TTL_DAYS) { it.toIntOrNull() }

    override val clearOnDisconnect: Flow<Boolean> =
        scopedFlow(CLEAR_BASE, DEFAULT_CLEAR_ON_DISCONNECT) { it.toBooleanStrictOrNull() }

    override val keepUnlocked: Flow<Boolean> =
        scopedFlow(KEEP_BASE, true) { it.toBooleanStrictOrNull() }

    override val spoolBudgetBytes: Flow<Long> =
        scopedFlow(SPOOL_BASE, DEFAULT_SPOOL_BUDGET_BYTES) { parseSpoolBudget(it) }

    override val onlyHeldInFeed: Flow<Boolean> =
        scopedFlow(ONLY_HELD_BASE, false) { it.toBooleanStrictOrNull() }

    // Off by default: watched items stay in the feed (the reader resumes at the
    // last-played cursor instead of the head slot silently advancing past what
    // they just watched). Hiding seen rows is an explicit Settings choice.
    override val hideSeenInFeed: Flow<Boolean> =
        scopedFlow(HIDE_SEEN_BASE, false) { it.toBooleanStrictOrNull() }

    override val libraryDisplayMode: Flow<String> =
        scopedFlow(LIBRARY_MODE_BASE, "feed") { parseLibraryDisplayMode(it) }

    override val feedMediaKinds: Flow<Set<MediaKind>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            context.settingsDataStore.data.map { prefs ->
                parseFeedMediaKinds(prefs[keyFor(MEDIA_KINDS_BASE, lower)] ?: prefs[legacyKeyFor(MEDIA_KINDS_BASE)])
            }
        }

    override val enabledChains: Flow<Set<HavenChain>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            context.settingsDataStore.data.map { prefs ->
                val raw = prefs[keyFor(CHAINS_BASE, lower)] ?: prefs[legacyKeyFor(CHAINS_BASE)]
                // Empty or unreadable falls back to the defaults (see parseEnabledChains): a
                // stored value that no longer parses must not leave a reader with nothing
                // checked and no explanation.
                parseEnabledChains(raw)
            }
        }

    override val enabledChainsExplicit: Flow<Boolean> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            context.settingsDataStore.data.map { prefs ->
                val raw = prefs[keyFor(CHAINS_BASE, lower)] ?: prefs[legacyKeyFor(CHAINS_BASE)]
                parseEnabledChainsExplicit(raw)
            }
        }

    private suspend fun write(base: String, value: String) {
        val key = keyFor(base, walletLower())
        context.settingsDataStore.edit { prefs -> prefs[key] = value }
    }

    override suspend fun setEnabledChains(chains: Set<HavenChain>) {
        write(CHAINS_BASE, chains.joinToString(SEPARATOR) { it.name })
    }

    override suspend fun setPlaybackSpeed(speed: Float) {
        context.settingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey(PLAYBACK_SPEED_KEY)] = speed.toString()
        }
    }

    override suspend fun setFocNetwork(network: FocChain?) {
        context.settingsDataStore.edit { prefs ->
            when (network) {
                FocChain.CALIBRATION -> prefs[stringPreferencesKey(FOC_NETWORK_KEY)] = FOC_NETWORK_CALIBRATION
                FocChain.MAINNET -> prefs[stringPreferencesKey(FOC_NETWORK_KEY)] = FOC_NETWORK_MAINNET
                // Automatic is stored explicitly: a missing key now reads as calibration.
                null -> prefs[stringPreferencesKey(FOC_NETWORK_KEY)] = FOC_NETWORK_AUTO
            }
        }
    }

    override suspend fun setSpoolBudgetBytes(bytes: Long) =
        write(SPOOL_BASE, bytes.coerceAtLeast(MIN_SPOOL_BUDGET_BYTES).toString())

    override suspend fun setCacheQuotaBytes(bytes: Long) = write(QUOTA_BASE, bytes.toString())

    override suspend fun setCacheTtlDays(days: Int) = write(TTL_BASE, days.toString())

    override suspend fun setKeepUnlocked(enabled: Boolean) = write(KEEP_BASE, enabled.toString())

    override suspend fun setShoutboxRoomUrl(url: String) {
        val clean = url.trim()
        write(ROOM_URL_BASE, clean.ifEmpty { DEFAULT_SHOUTBOX_ROOM_URL })
    }

    override suspend fun setOnlyHeldInFeed(enabled: Boolean) = write(ONLY_HELD_BASE, enabled.toString())

    override suspend fun setHideSeenInFeed(enabled: Boolean) = write(HIDE_SEEN_BASE, enabled.toString())

    override suspend fun setLibraryDisplayMode(mode: String) =
        write(LIBRARY_MODE_BASE, parseLibraryDisplayMode(mode))

    override suspend fun setFeedMediaKinds(kinds: Set<MediaKind>) =
        write(MEDIA_KINDS_BASE, kinds.joinToString(SEPARATOR) { it.name })

    override suspend fun setClearOnDisconnect(enabled: Boolean) = write(CLEAR_BASE, enabled.toString())

    override suspend fun clearFor(walletAddress: String) {
        val prefix = "id/${walletAddress.trim().lowercase()}/"
        context.settingsDataStore.edit { prefs ->
            prefs.asMap().keys
                .filter { it.name.startsWith(prefix) }
                .forEach { prefs.remove(it) }
        }
    }
}
