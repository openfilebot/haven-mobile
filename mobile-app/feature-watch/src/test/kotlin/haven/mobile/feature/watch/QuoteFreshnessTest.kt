package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QuoteFreshnessTest {

    @Test
    fun `boundaries are fresh then stale then expired`() {
        val t0 = 1_000_000L
        assertEquals(QuoteFreshness.State.FRESH, QuoteFreshness.state(t0, t0))
        assertEquals(QuoteFreshness.State.FRESH, QuoteFreshness.state(t0, t0 + 15_000))
        assertEquals(QuoteFreshness.State.STALE, QuoteFreshness.state(t0, t0 + 15_001))
        assertEquals(QuoteFreshness.State.STALE, QuoteFreshness.state(t0, t0 + 30_000))
        assertEquals(QuoteFreshness.State.EXPIRED, QuoteFreshness.state(t0, t0 + 30_001))
    }

    @Test
    fun `no quote and clock skew never read as fresh`() {
        assertEquals(QuoteFreshness.State.EXPIRED, QuoteFreshness.state(0L, 5_000L))
        assertEquals(QuoteFreshness.State.FRESH, QuoteFreshness.state(5_000L, 1_000L))
    }

    @Test
    fun `buy must leave the gas reserve behind`() {
        val balance = java.math.BigInteger("1000000000000000000")
        assertTrue(buyLeavesGas(balance, balance - DepositGuide.GAS_RESERVE_WEI))
        assertEquals(
            false,
            buyLeavesGas(balance, balance - DepositGuide.GAS_RESERVE_WEI + java.math.BigInteger.ONE),
        )
        assertEquals(false, buyLeavesGas(balance, balance))
    }

    @Test
    fun `labels name the age and the next step`() {
        val t0 = 1_000_000L
        assertTrue(QuoteFreshness.label(t0, t0 + 3_000).contains("3s"))
        assertTrue(QuoteFreshness.label(t0, t0 + 20_000).contains("refreshing"))
        assertTrue(QuoteFreshness.label(t0, t0 + 60_000).contains("expired"))
        assertEquals("No quote yet", QuoteFreshness.label(0L, t0))
    }
}
