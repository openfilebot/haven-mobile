package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigInteger

class DepositSnapshotFetchTest {

    @Test
    fun `one failing read keeps the balances that did answer`() = runTest {
        val snapshot = fetchDepositSnapshot(
            timeoutMs = 5_000,
            native = { BigInteger("42") },
            token = { throw java.io.IOException("timeout") },
            metadata = { 6 to "GATE" },
            block = { BigInteger("123") },
        )
        assertEquals(BigInteger("42"), snapshot.nativeWei)
        assertEquals(null, snapshot.tokenUnits)
        assertEquals(6, snapshot.tokenDecimals)
        assertEquals("GATE", snapshot.tokenSymbol)
        assertEquals(BigInteger("123"), snapshot.blockNumber)
        assertNotNull(snapshot.rpcError)
    }

    @Test
    fun `reads run concurrently not one after another`() = runTest {
        val snapshot = fetchDepositSnapshot(
            timeoutMs = 5_000,
            native = { delay(1_000); BigInteger.ONE },
            token = { delay(1_000); BigInteger.TEN },
            metadata = { delay(1_000); 18 to "GATE" },
            block = { delay(1_000); BigInteger("7") },
        )
        assertEquals(BigInteger.TEN, snapshot.tokenUnits)
        assertEquals(1_000L, currentTime)
    }

    @Test
    fun `a hanging read times out instead of freezing the panel`() = runTest {
        val snapshot = fetchDepositSnapshot(
            timeoutMs = 1_000,
            native = { delay(Long.MAX_VALUE); BigInteger.ONE },
            token = { BigInteger.TEN },
            metadata = { 18 to "GATE" },
            block = { BigInteger("7") },
        )
        assertEquals(1_000L, currentTime)
        assertNotNull(snapshot.rpcError)
        assertTrue(snapshot.rpcError!!.contains("timed out", ignoreCase = true))
    }

    @Test
    fun `partial failure tells the reader the token check failed not that it is still checking`() {
        val result = DepositGuide.evaluate(
            snapshot = DepositSnapshot(
                nativeWei = BigInteger.ZERO,
                tokenUnits = null,
                rpcError = "The network check timed out.",
            ),
            chain = HavenChain.BASE_MAINNET,
            requiredUnits = BigInteger("2000000"),
            estimatedBaseWei = null,
            selectedPath = DepositPath.UNLOCK_TOKEN,
            canTradeFromThisWallet = false,
        )
        assertFalse(result.satisfied)
        assertTrue(result.headline.contains("Can't check"))
        val tokenStep = result.steps.first { it.id == DepositStepId.TOKEN }
        assertTrue(tokenStep.detail.contains("Can't check"), tokenStep.detail)
        assertFalse(tokenStep.detail.contains("Checking token balance"))
    }
}
