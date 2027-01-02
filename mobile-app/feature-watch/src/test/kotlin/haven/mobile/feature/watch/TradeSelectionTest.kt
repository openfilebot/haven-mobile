package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import java.math.BigInteger
import org.junit.Assert.*
import org.junit.Test

class TradeSelectionTest {
    private val token = TradeToken("0x" + "ab".repeat(20), HavenChain.BASE_MAINNET, source = "Fixture")
    private val request = UnlockRequirement(null, BigInteger.TEN, 1, "ERC20", "item-a")

    @Test fun pickingSameContractDropsUnlockAndReturnsToPicker() {
        val handoff = TradeSelection.watch(token, request)
        val picked = TradeSelection.browse(handoff.token)
        assertNull(picked.requirement)
        assertTrue(picked.fromPicker)
        assertNotEquals(handoff, picked)
    }

    @Test fun estimateScopeChangesForDifferentItemsOrChains() {
        val original = TradeSelection.watch(token, request)
        assertNotEquals(original, TradeSelection.watch(token, request.copy(itemId = "item-b")))
        assertNotEquals(original, TradeSelection.watch(token.copy(chain = HavenChain.ARBITRUM_ONE), request))
        assertEquals(original, TradeSelection.watch(token, request.copy()))
    }

    @Test fun watchWithoutThresholdStillReturnsToWatch() {
        assertFalse(TradeSelection.watch(token, null).fromPicker)
    }
}
