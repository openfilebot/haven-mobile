package haven.mobile.core.collections

import haven.mobile.core.domain.HavenChain
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where to read balances, per chain.
 *
 * Defaults are the same public endpoints `haven-dapp` uses (`lib/nft.ts`) — no account, no API key, no
 * per-user registration. That matters for two reasons: a fresh clone can answer "can I open this?"
 * without configuration, and the alternative (leaving it unset) makes the whole reading path depend on
 * a single config key.
 *
 * Each is overridable in `local.properties`, which is the escape hatch for anyone who would rather not
 * send wallet addresses to publicnode — worth knowing, because a balance query does reveal which
 * address is asking about which contract.
 */
@Singleton
class EvmEndpoints @Inject constructor() {

    fun rpcUrl(chain: HavenChain): String = rpcUrls(chain).first()

    /**
     * Endpoints to try, best first. A configured local.properties RPC wins
     * and keeps the public defaults as its fallbacks; otherwise the public
     * list runs primary-then-secondary, mirroring TradingChains in
     * feature-watch (kept in sync by hand — this module cannot depend on
     * the feature module). One dead public node must not read as
     * "holds nothing" for every gate on its chain.
     */
    fun rpcUrls(chain: HavenChain): List<String> {
        val configured = when (chain) {
            HavenChain.ETH_MAINNET -> BuildConfig.RPC_ETHEREUM
            HavenChain.BASE_MAINNET -> BuildConfig.RPC_BASE
            HavenChain.ARBITRUM_ONE -> BuildConfig.RPC_ARBITRUM
            HavenChain.OPTIMISM_MAINNET -> BuildConfig.RPC_OPTIMISM
            HavenChain.ETH_SEPOLIA -> BuildConfig.RPC_SEPOLIA
        }.trim()
        val defaults = defaultRpcUrls(chain)
        return if (configured.isBlank()) defaults else (listOf(configured) + defaults).distinct()
    }

    private fun defaultRpcUrls(chain: HavenChain): List<String> = when (chain) {
        HavenChain.ETH_MAINNET -> listOf(
            "https://ethereum-rpc.publicnode.com",
            "https://eth.llamarpc.com",
        )
        HavenChain.BASE_MAINNET -> listOf(
            "https://base-rpc.publicnode.com",
            "https://mainnet.base.org",
        )
        HavenChain.ARBITRUM_ONE -> listOf(
            "https://arbitrum-one-rpc.publicnode.com",
            "https://arb1.arbitrum.io/rpc",
        )
        HavenChain.OPTIMISM_MAINNET -> listOf(
            "https://optimism-rpc.publicnode.com",
            "https://mainnet.optimism.io",
        )
        HavenChain.ETH_SEPOLIA -> listOf(
            "https://ethereum-sepolia-rpc.publicnode.com",
            "https://rpc.sepolia.org",
        )
    }
}
