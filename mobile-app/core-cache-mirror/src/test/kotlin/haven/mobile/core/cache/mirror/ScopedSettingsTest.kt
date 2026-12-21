package haven.mobile.core.cache.mirror

import cloud.filecoin.foc.cache.FocChain
import haven.mobile.core.cache.DEFAULT_SPOOL_BUDGET_BYTES
import haven.mobile.core.cache.MIN_SPOOL_BUDGET_BYTES
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Settings live under the active identity's namespace: two wallets must not
 * see each other's quota/TTL/chains, and a pre-multi-identity install's
 * global values remain the fallback for its first identity.
 */
class ScopedSettingsTest {

    @Test
    fun `scoped key namespaces by wallet`() {
        assertEquals("id/0xaaa/cache.quota_bytes", scopedSettingsKey("0xaaa", "cache.quota_bytes"))
        assertEquals("id/0xbbb/cache.quota_bytes", scopedSettingsKey("0xbbb", "cache.quota_bytes"))
    }

    @Test
    fun `no wallet falls back to the plain key`() {
        assertEquals("cache.quota_bytes", scopedSettingsKey(null, "cache.quota_bytes"))
        assertEquals("cache.quota_bytes", scopedSettingsKey("", "cache.quota_bytes"))
    }

    @Test
    fun `scoped value wins, then legacy, then default`() {
        assertEquals(5L, resolveScoped(5L, 9L, 0L))
        assertEquals(9L, resolveScoped(null, 9L, 0L))
        assertEquals(0L, resolveScoped(null, null, 0L))
    }

    @Test
    fun `stored media kinds parse back to the selection`() {
        assertEquals(
            setOf(MediaKind.VIDEO, MediaKind.AUDIO),
            parseFeedMediaKinds("VIDEO,AUDIO"),
        )
    }

    @Test
    fun `missing or unreadable chains default to Sepolia only`() {
        // Songbook's membership default: a reader who never touched the setting checks
        // Sepolia, never "nothing" and never the mainnet set by accident.
        assertEquals(setOf(HavenChain.ETH_SEPOLIA), parseEnabledChains(null))
        assertEquals(setOf(HavenChain.ETH_SEPOLIA), parseEnabledChains(""))
        assertEquals(setOf(HavenChain.ETH_SEPOLIA), parseEnabledChains("NOPE"))
    }

    @Test
    fun `explicit chains only when a stored selection parses`() {
        // Fresh install / unreadable: the Sepolia above is a fallback, not a choice.
        assertEquals(false, parseEnabledChainsExplicit(null))
        assertEquals(false, parseEnabledChainsExplicit(""))
        assertEquals(false, parseEnabledChainsExplicit("NOPE"))
        // A deliberate Sepolia pick is still a choice.
        assertEquals(true, parseEnabledChainsExplicit("ETH_SEPOLIA"))
        assertEquals(true, parseEnabledChainsExplicit("BASE_MAINNET"))
    }

    @Test
    fun `stored chains parse back to the selection`() {
        assertEquals(
            setOf(HavenChain.ETH_MAINNET, HavenChain.BASE_MAINNET),
            parseEnabledChains("ETH_MAINNET,BASE_MAINNET"),
        )
    }

    @Test
    fun `missing or unreadable FOC network defaults to calibration`() {
        // Automatic is the explicit `auto` choice, never the missing-key result.
        assertEquals(FocChain.CALIBRATION, parseFocNetwork(null))
        assertEquals(FocChain.CALIBRATION, parseFocNetwork(""))
        assertEquals(FocChain.CALIBRATION, parseFocNetwork("NOPE"))
        assertEquals(FocChain.CALIBRATION, parseFocNetwork("calibration"))
        assertEquals(FocChain.MAINNET, parseFocNetwork("mainnet"))
        assertEquals(null, parseFocNetwork("auto"))
    }

    @Test
    fun `spool budget defaults to 8 GiB and never reads below the 1 GiB floor`() {
        assertEquals(8L * 1024 * 1024 * 1024, DEFAULT_SPOOL_BUDGET_BYTES)
        assertEquals(1L * 1024 * 1024 * 1024, MIN_SPOOL_BUDGET_BYTES)
        // Unreadable parses to null so the flow's default applies.
        assertEquals(null, parseSpoolBudget(null))
        assertEquals(null, parseSpoolBudget("junk"))
        // Below the floor is raised to it; at/above it, the stored value stands.
        assertEquals(MIN_SPOOL_BUDGET_BYTES, parseSpoolBudget("536870912"))
        assertEquals(16L * 1024 * 1024 * 1024, parseSpoolBudget("17179869184"))
    }

    @Test
    fun `missing or unreadable media kinds default to everything`() {
        // The default is the whole catalogue: a bad write must not empty the feed.
        val all = MediaKind.entries.toSet()
        assertEquals(all, parseFeedMediaKinds(null))
        assertEquals(all, parseFeedMediaKinds(""))
        assertEquals(all, parseFeedMediaKinds("NOPE"))
    }

    @Test
    fun `library display mode parses grid and list and defaults to feed`() {
        assertEquals("feed", parseLibraryDisplayMode(null))
        assertEquals("feed", parseLibraryDisplayMode(""))
        assertEquals("feed", parseLibraryDisplayMode("NOPE"))
        assertEquals("feed", parseLibraryDisplayMode("feed"))
        assertEquals("grid", parseLibraryDisplayMode("grid"))
        assertEquals("grid", parseLibraryDisplayMode("GRID"))
        assertEquals("list", parseLibraryDisplayMode("list"))
        assertEquals("list", parseLibraryDisplayMode(" List "))
    }
}
