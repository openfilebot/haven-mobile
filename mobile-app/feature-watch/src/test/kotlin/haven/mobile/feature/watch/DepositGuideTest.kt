package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigInteger

class DepositGuideTest {

    private val required = BigInteger("2000000") // 2.0 at 6dp

    private fun eval(
        snapshot: DepositSnapshot,
        path: DepositPath = DepositPath.UNLOCK_TOKEN,
        canTrade: Boolean = false,
        estimated: BigInteger? = null,
    ) = DepositGuide.evaluate(
        snapshot = snapshot,
        chain = HavenChain.BASE_MAINNET,
        requiredUnits = required,
        estimatedBaseWei = estimated,
        selectedPath = path,
        canTradeFromThisWallet = canTrade,
    )

    @Test
    fun `empty wallet is unsatisfied with a token shortfall`() {
        val result = eval(
            DepositSnapshot(
                nativeWei = BigInteger.ZERO,
                tokenUnits = BigInteger.ZERO,
                tokenDecimals = 6,
                tokenSymbol = "GATE",
            ),
        )
        assertFalse(result.satisfied)
        assertFalse(result.unlockSatisfied)
        assertEquals(required, result.tokenShortfall)
        assertTrue(result.steps.first { it.id == DepositStepId.TOKEN }.detail.contains("send 2"))
    }

    @Test
    fun `partial token deposit reports exact remaining amount`() {
        val result = eval(
            DepositSnapshot(
                nativeWei = BigInteger.ZERO,
                tokenUnits = BigInteger("1500000"),
                tokenDecimals = 6,
                tokenSymbol = "GATE",
            ),
        )
        assertFalse(result.satisfied)
        assertEquals(BigInteger("500000"), result.tokenShortfall)
        val tokenStep = result.steps.first { it.id == DepositStepId.TOKEN }
        assertFalse(tokenStep.done)
        assertTrue(tokenStep.detail.contains("0.5"))
    }

    @Test
    fun `token at threshold satisfies regardless of selected path`() {
        val result = eval(
            DepositSnapshot(nativeWei = BigInteger.ZERO, tokenUnits = required),
            path = DepositPath.BASE_ASSET,
        )
        assertTrue(result.unlockSatisfied)
        assertTrue(result.satisfied)
        assertEquals(1f, result.progress)
    }

    @Test
    fun `base deposit must cover estimate plus gas reserve`() {
        val estimated = BigInteger("100000000000000000") // 0.1 ETH
        val under = eval(
            DepositSnapshot(nativeWei = estimated, tokenUnits = BigInteger.ZERO),
            path = DepositPath.BASE_ASSET,
            canTrade = true,
            estimated = estimated,
        )
        assertFalse(under.tradeFunded)
        assertEquals(DepositGuide.GAS_RESERVE_WEI, under.baseShortfallWei)

        val funded = eval(
            DepositSnapshot(
                nativeWei = estimated + DepositGuide.GAS_RESERVE_WEI,
                tokenUnits = BigInteger.ZERO,
            ),
            path = DepositPath.BASE_ASSET,
            canTrade = true,
            estimated = estimated,
        )
        assertTrue(funded.tradeFunded)
        assertTrue(funded.satisfied)
    }

    @Test
    fun `device wallet can never satisfy via base asset alone`() {
        val result = eval(
            DepositSnapshot(nativeWei = BigInteger("1000000000000000000"), tokenUnits = BigInteger.ZERO),
            path = DepositPath.BASE_ASSET,
            canTrade = false,
        )
        assertFalse(result.satisfied)
        assertTrue(
            result.steps.first { it.id == DepositStepId.BASE }
                .detail.contains("can't buy the token"),
        )
    }

    @Test
    fun `threshold-less token deposit satisfies the token path when any arrives`() {
        val result = DepositGuide.evaluate(
            snapshot = DepositSnapshot(
                nativeWei = BigInteger.ZERO,
                tokenUnits = BigInteger("5"),
                tokenSymbol = "GATE",
            ),
            chain = HavenChain.BASE_MAINNET,
            requiredUnits = null,
            estimatedBaseWei = null,
            selectedPath = DepositPath.UNLOCK_TOKEN,
            canTradeFromThisWallet = false,
        )
        assertTrue(result.satisfied)
        assertTrue(result.steps.first { it.id == DepositStepId.TOKEN }.done)
    }

    @Test
    fun `rpc failure is waiting, never satisfied`() {
        val result = eval(DepositSnapshot(rpcError = "offline"))
        assertFalse(result.satisfied)
        assertTrue(result.headline.contains("Can't check"))
    }

    @Test
    fun `poll delay backs off and slows when satisfied`() {
        assertEquals(4_000L, DepositGuide.pollDelayMs(0, satisfied = false))
        assertEquals(15_000L, DepositGuide.pollDelayMs(9, satisfied = false))
        assertEquals(30_000L, DepositGuide.pollDelayMs(0, satisfied = true))
    }

    @Test
    fun `payment uri prefills erc20 transfer and falls back to plain address`() {
        val tokenUri = DepositGuide.paymentUri(
            walletAddress = "0x1111111111111111111111111111111111111111",
            chain = HavenChain.BASE_MAINNET,
            path = DepositPath.UNLOCK_TOKEN,
            tokenAddress = "0x2222222222222222222222222222222222222222",
            amountUnits = required,
        )
        assertEquals(
            "ethereum:0x2222222222222222222222222222222222222222@8453/transfer" +
                "?address=0x1111111111111111111111111111111111111111&uint256=2000000",
            tokenUri,
        )
        val baseUri = DepositGuide.paymentUri(
            walletAddress = "0x1111111111111111111111111111111111111111",
            chain = HavenChain.ARBITRUM_ONE,
            path = DepositPath.BASE_ASSET,
            tokenAddress = null,
            amountUnits = null,
        )
        assertEquals("ethereum:0x1111111111111111111111111111111111111111@42161", baseUri)
    }

    @Test
    fun `network step proves liveness with block height`() {
        val result = eval(
            DepositSnapshot(
                nativeWei = BigInteger.ZERO,
                tokenUnits = BigInteger.ZERO,
                blockNumber = BigInteger("123456"),
            ),
        )
        assertTrue(
            result.steps.first { it.id == DepositStepId.NETWORK }.detail.contains("123456"),
        )
    }

    @Test
    fun `deposit rpc errors read as next steps`() {
        assertTrue(friendlyDepositRpcError(java.net.UnknownHostException("dns")).contains("connection"))
        assertTrue(friendlyDepositRpcError(java.io.IOException("timeout")).contains("keep checking"))
    }
}
