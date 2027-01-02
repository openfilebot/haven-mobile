package haven.mobile.feature.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TradeUnitsTest {
    @Test fun buySpendsNativeAsset() {
        val units = tradeUnits(true, "FIX")
        assertEquals(TradeUnits("ETH", "FIX"), units)
        assertEquals("Not enough ETH on Demo. Lower the amount or add ETH to this wallet.", units.shortfall("Demo"))
    }

    @Test fun sellNeverRequestsNativeFundsForTokenShortfall() {
        val units = tradeUnits(false, "FIX")
        assertEquals(TradeUnits("FIX", "ETH"), units)
        assertFalse(units.shortfall("Demo").contains("ETH"))
    }

    @Test fun unnamedTokenStillHasUnitsInBothDirections() {
        assertEquals("tokens", tradeUnits(true, "").receive)
        assertEquals("tokens", tradeUnits(false, " ").pay)
    }
}
