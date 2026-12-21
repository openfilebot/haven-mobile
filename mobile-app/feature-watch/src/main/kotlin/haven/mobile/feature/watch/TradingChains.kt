package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain

/**
 * Chain selection for in-app trading.
 *
 * Trading follows the networks the user explicitly picked in Settings
 * (`SettingsRepository.tradeEnabledChains` — deliberately not the
 * gate-check `enabledChains`, whose Sepolia fallback on a fresh install
 * is a membership-check default, not a trade choice), preferring the gate
 * token's own chain when that chain is enabled. **Arbitrum is the
 * default** whenever nothing else applies (no explicit pick yet, or the
 * token's chain isn't among them and Arbitrum itself isn't enabled
 * either — the resolver still lands on Arbitrum, and the trade panel
 * always offers it).
 */
object TradingChains {
    val DEFAULT: HavenChain = HavenChain.ARBITRUM_ONE

    /** Preference order when several enabled chains could serve a trade. */
    private val preference: List<HavenChain> = listOf(
        HavenChain.ARBITRUM_ONE,
        HavenChain.BASE_MAINNET,
        HavenChain.ETH_MAINNET,
        HavenChain.OPTIMISM_MAINNET,
        HavenChain.ETH_SEPOLIA,
    )

    /**
     * The chain a trade should default to: the token's chain when enabled,
     * else Arbitrum when enabled, else the most-preferred enabled chain,
     * else [DEFAULT] (Arbitrum).
     */
    fun resolve(tokenChain: HavenChain?, enabledChains: Set<HavenChain>): HavenChain {
        if (tokenChain != null && tokenChain in enabledChains) return tokenChain
        if (HavenChain.ARBITRUM_ONE in enabledChains) return HavenChain.ARBITRUM_ONE
        return preference.firstOrNull { it in enabledChains } ?: DEFAULT
    }

    /** Chains offered in the trade panel's picker: enabled ones plus the Arbitrum default. */
    fun selectableChains(enabledChains: Set<HavenChain>): List<HavenChain> =
        (listOf(DEFAULT) + preference).filter { it in enabledChains || it == DEFAULT }.distinct()

    /** First public RPC per chain (matches the SDK's built-in lists). */
    fun rpcUrl(chain: HavenChain): String = rpcUrls(chain).first()

    /**
     * Public RPCs per chain, best first. More than one matters: a single
     * public endpoint rate-limits or dies and every balance/quote read in
     * Trade and the deposit guide fails with it. Callers rotate on failure
     * (see OkHttpEthRpc) instead of surfacing one endpoint's bad day.
     */
    fun rpcUrls(chain: HavenChain): List<String> = when (chain) {
        HavenChain.ETH_MAINNET -> listOf(
            "https://ethereum-rpc.publicnode.com",
            "https://eth.llamarpc.com",
        )
        HavenChain.BASE_MAINNET -> listOf(
            "https://base-rpc.publicnode.com",
            "https://mainnet.base.org",
        )
        HavenChain.ARBITRUM_ONE -> listOf(
            "https://arbitrum-rpc.publicnode.com",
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
