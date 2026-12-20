package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigInteger

/**
 * Pins trade chain resolution (Settings-driven, Arbitrum default) and the
 * amount helpers the panel relies on.
 */
class TradingTest {

    @Test
    fun `resolve prefers token chain when enabled`() {
        assertEquals(
            HavenChain.BASE_MAINNET,
            TradingChains.resolve(
                HavenChain.BASE_MAINNET,
                setOf(HavenChain.BASE_MAINNET, HavenChain.ARBITRUM_ONE),
            ),
        )
    }

    @Test
    fun `resolve defaults to arbitrum`() {
        // Nothing enabled yet.
        assertEquals(HavenChain.ARBITRUM_ONE, TradingChains.resolve(null, emptySet()))
        assertEquals(
            HavenChain.ARBITRUM_ONE,
            TradingChains.resolve(HavenChain.BASE_MAINNET, emptySet()),
        )
        // Token chain not enabled, Arbitrum enabled.
        assertEquals(
            HavenChain.ARBITRUM_ONE,
            TradingChains.resolve(
                HavenChain.BASE_MAINNET,
                setOf(HavenChain.ARBITRUM_ONE, HavenChain.ETH_SEPOLIA),
            ),
        )
    }

    @Test
    fun `resolve falls back to preferred enabled chain`() {
        assertEquals(
            HavenChain.BASE_MAINNET,
            TradingChains.resolve(
                HavenChain.OPTIMISM_MAINNET,
                setOf(HavenChain.BASE_MAINNET, HavenChain.ETH_SEPOLIA),
            ),
        )
        assertEquals(
            HavenChain.ETH_SEPOLIA,
            TradingChains.resolve(null, setOf(HavenChain.ETH_SEPOLIA)),
        )
    }

    @Test
    fun `selectable chains always include arbitrum`() {
        assertEquals(
            listOf(HavenChain.ARBITRUM_ONE),
            TradingChains.selectableChains(emptySet()),
        )
        assertEquals(
            listOf(HavenChain.ARBITRUM_ONE, HavenChain.ETH_SEPOLIA),
            TradingChains.selectableChains(setOf(HavenChain.ETH_SEPOLIA)),
        )
    }

    @Test
    fun `extract token address from bare, explorer, and payment pastes`() {
        val address = "0x1111111111111111111111111111111111111111"
        assertEquals(address, extractTokenAddress(address))
        assertEquals(address, extractTokenAddress("https://basescan.org/token/$address#balance"))
        assertEquals(
            address,
            extractTokenAddress("ethereum:$address@8453/transfer?address=0x2222222222222222222222222222222222222222&uint256=5"),
        )
        assertEquals(null, extractTokenAddress("0x1234"))
        assertEquals(null, extractTokenAddress("not an address"))
        assertEquals(null, extractTokenAddress(""))
    }

    @Test
    fun `every chain has a fallback rpc and rotation covers all endpoints`() {
        HavenChain.entries.forEach { chain ->
            val urls = TradingChains.rpcUrls(chain)
            assertTrue(urls.size >= 2, "$chain needs a fallback RPC")
            assertEquals(urls.first(), TradingChains.rpcUrl(chain))
            assertEquals(urls.size, urls.distinct().size)
        }
        val rpc = OkHttpEthRpc("https://a.example", fallbackUrls = listOf("https://b.example"))
        val seen = (1..4).map { rpc.endpointsInOrder().first() }.toSet()
        assertEquals(setOf("https://a.example", "https://b.example"), seen)
    }

    @Test
    fun `parseAmount scales and validates`() {
        assertEquals(BigInteger("1500000000000000000"), HavenTrade.parseAmount("1.5", 18))
        assertEquals(BigInteger("1500000"), HavenTrade.parseAmount("1,5", 6))
        assertNull(HavenTrade.parseAmount("", 18))
        assertNull(HavenTrade.parseAmount("0", 18))
        assertNull(HavenTrade.parseAmount("-1", 18))
        assertNull(HavenTrade.parseAmount("1.1234567", 6))
        assertNull(HavenTrade.parseAmount("abc", 18))
    }

    @Test
    fun `formatAmount trims to 6dp`() {
        assertEquals("1.5", HavenTrade.formatAmount(BigInteger("1500000000000000000"), 18))
        assertEquals("1", HavenTrade.formatAmount(BigInteger("1000000"), 6))
        assertEquals("0.000001", HavenTrade.formatAmount(BigInteger.ONE, 6))
        assertEquals("123456789.123456", HavenTrade.formatAmount(BigInteger("123456789123456"), 6))
        assertEquals("0", HavenTrade.formatAmount(BigInteger.ZERO, 18))
    }

    @Test
    fun `candidate pool keys cover standard fee tiers`() {
        val keys = HavenTrade.candidatePoolKeys("0x1111111111111111111111111111111111111111")
        assertEquals(listOf(3000, 500, 10000, 100), keys.map { it.fee })
        assertEquals(listOf(60, 10, 200, 1), keys.map { it.tickSpacing })
        assertTrue(keys.all { it.currency0 == "0x0000000000000000000000000000000000000000" })
        assertTrue(keys.all { it.hooks == "0x0000000000000000000000000000000000000000" })
    }
}
