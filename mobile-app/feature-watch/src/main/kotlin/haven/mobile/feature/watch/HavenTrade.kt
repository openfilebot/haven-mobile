package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import haven.mobile.core.wallet.WalletSession
import studio.zaha.uniswap.eth.Hex
import studio.zaha.uniswap.flow.HookOptions
import studio.zaha.uniswap.flow.QuoteData
import studio.zaha.uniswap.flow.SwapController
import studio.zaha.uniswap.flow.UniswapSdkConfig
import studio.zaha.uniswap.flow.UniswapSdkProvider
import studio.zaha.uniswap.flow.UseSwapParams
import studio.zaha.uniswap.flow.formatUnits
import studio.zaha.uniswap.sdk.SwapQuoteParams
import studio.zaha.uniswap.swap.SwapRouteHop
import studio.zaha.uniswap.v4.PoolKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.ConcurrentHashMap

/**
 * In-app Uniswap **v4** trading for gate tokens, on top of the Kotlin
 * Uniswap SDK (`:uniswap-sdk` + `:uniswap-sdk-flow`, replacing the Mint Club
 * bonding-curve execution and the hand-rolled v3 quoter/router code).
 *
 * Scope: the gate token each item already carries, bought with the native
 * currency or sold back, against the token's native-currency v4 pool when one
 * exists. Quotes are read-only `eth_call`s against the v4 Quoter; pool
 * discovery probes the standard fee tiers (a pool "exists" when the StateView
 * returns a usable slot0 for its key). Execution runs the full flow —
 * ERC-20 → Permit2 approval, Permit2 batch signature, Universal Router swap —
 * through the connected wallet.
 *
 * The chain is never baked in: callers pass the chain resolved by
 * [TradingChains] from the user's Settings selection (Arbitrum by default).
 */
object HavenTrade {
    /** Fee tiers probed during pool discovery, with their standard v4 tick spacings. */
    val FEE_TIERS: List<Pair<Int, Int>> = listOf(
        3000 to 60,
        500 to 10,
        10000 to 200,
        100 to 1,
    )

    const val DEFAULT_SLIPPAGE_BPS: Int = 50

    private val rpcs = ConcurrentHashMap<HavenChain, OkHttpEthRpc>()
    private val providers = ConcurrentHashMap<HavenChain, UniswapSdkProvider>()
    private val discoveredPools = ConcurrentHashMap<Pair<HavenChain, String>, PoolKey>()
    // Token metadata is immutable per contract: the deposit guide polls
    // balances every few seconds and must not re-ask decimals/symbol each time.
    private val tokenDecimalsCache = ConcurrentHashMap<Pair<HavenChain, String>, Int>()
    private val tokenSymbolCache = ConcurrentHashMap<Pair<HavenChain, String>, String>()

    fun rpc(chain: HavenChain): OkHttpEthRpc =
        rpcs.getOrPut(chain) {
            val urls = TradingChains.rpcUrls(chain)
            OkHttpEthRpc(urls.first(), fallbackUrls = urls.drop(1))
        }

    /** Latest block height, or null if every RPC failed. Liveness proof for watchers. */
    suspend fun latestBlock(chain: HavenChain): BigInteger? =
        withContext(Dispatchers.IO) {
            val raw = rpc(chain).rawCall(
                "eth_blockNumber",
                org.json.JSONArray(),
            ) as? String ?: return@withContext null
            runCatching { BigInteger(raw.removePrefix("0x"), 16) }.getOrNull()
        }

    fun provider(chain: HavenChain): UniswapSdkProvider =
        providers.getOrPut(chain) {
            UniswapSdkProvider(
                config = UniswapSdkConfig(),
                rpcForChain = { rpc(chain) },
            )
        }

    /** All fee tiers' pool keys for the native↔token pair on [chain]. */
    fun candidatePoolKeys(token: String): List<PoolKey> {
        val tokenAddress = Hex.checksumAddress(token)
        return FEE_TIERS.map { (fee, spacing) ->
            // The native currency (zero address) sorts first, so it is currency0.
            PoolKey(Hex.ZERO_ADDRESS, tokenAddress, fee, spacing, Hex.ZERO_ADDRESS)
        }
    }

    /**
     * Discovers the token's native v4 pool by probing each fee tier's key
     * against the StateView (via `getPool`). Null when no tier has a pool —
     * that absence is the "not tradable here" answer, not an error.
     */
    suspend fun discoverPoolKey(chain: HavenChain, token: String): PoolKey? =
        withContext(Dispatchers.IO) {
            val cacheKey = chain to token.lowercase()
            discoveredPools[cacheKey]?.let { return@withContext it }
            val sdk = provider(chain).getSdk(chain.chainId.toInt())
            for (candidate in candidatePoolKeys(token)) {
                val pool = runCatching { sdk.getPool(candidate) }.getOrNull() ?: continue
                if (pool.liquidity <= BigInteger.ZERO && pool.sqrtRatioX96 == BigInteger.ZERO) continue
                discoveredPools[cacheKey] = candidate
                return@withContext candidate
            }
            null
        }

    /** Decimals and symbol in one SDK read: asking separately doubled the RPC cost of every first check. */
    suspend fun tokenMetadata(chain: HavenChain, token: String): Pair<Int, String> {
        val key = chain to token.lowercase()
        val cachedDecimals = tokenDecimalsCache[key]
        val cachedSymbol = tokenSymbolCache[key]
        if (cachedDecimals != null && cachedSymbol != null) return cachedDecimals to cachedSymbol
        return withContext(Dispatchers.IO) {
            // Only successes are cached: caching the fallbacks after a
            // transient RPC failure would mis-scale amounts all session.
            runCatching {
                provider(chain).getSdk(chain.chainId.toInt())
                    .getTokens(listOf(token)).first()
            }.onSuccess {
                tokenDecimalsCache[key] = it.decimals
                tokenSymbolCache[key] = it.symbol ?: "tokens"
            }.map { it.decimals to (it.symbol ?: "tokens") }
                .getOrElse { (cachedDecimals ?: 18) to (cachedSymbol ?: "tokens") }
        }
    }

    suspend fun tokenDecimals(chain: HavenChain, token: String): Int =
        tokenMetadata(chain, token).first

    suspend fun tokenSymbol(chain: HavenChain, token: String): String =
        tokenMetadata(chain, token).second

    /** Native-currency balance of [account] on [chain] (wei). */
    suspend fun nativeBalance(chain: HavenChain, account: String): BigInteger =
        withContext(Dispatchers.IO) {
            rpc(chain).getBalance(account, studio.zaha.uniswap.eth.BlockTag.Latest)
        }

    /** ERC-20 balance of [account] for [token] on [chain] (base units). */
    suspend fun tokenBalance(chain: HavenChain, token: String, account: String): BigInteger =
        withContext(Dispatchers.IO) {
            studio.zaha.uniswap.flow.Erc20.readBalance(rpc(chain), token, account)
        }

    data class TradeQuote(
        val poolKey: PoolKey,
        val amountIn: BigInteger,
        val amountOut: BigInteger,
        val minAmountOut: BigInteger,
    )

    /**
     * Quotes buying [amountIn] (native wei) of [token], or selling [amountIn]
     * base units of [token] for native currency, at [slippageBps].
     */
    suspend fun quote(
        chain: HavenChain,
        token: String,
        isBuy: Boolean,
        amountIn: BigInteger,
        slippageBps: Int = DEFAULT_SLIPPAGE_BPS,
    ): TradeQuote? {
        val poolKey = discoverPoolKey(chain, token) ?: return null
        val sdk = provider(chain).getSdk(chain.chainId.toInt())
        val response = withContext(Dispatchers.IO) {
            runCatching {
                sdk.getQuote(
                    SwapQuoteParams.ExactInput(
                        route = listOf(SwapRouteHop(poolKey)),
                        currency = if (isBuy) Hex.ZERO_ADDRESS else Hex.checksumAddress(token),
                        amount = amountIn,
                    ),
                )
            }.getOrNull()
        } ?: return null
        val minAmountOut = if (isBuy) {
            studio.zaha.uniswap.helpers.calculateMinimumOutput(response.amountOut, slippageBps)
        } else {
            studio.zaha.uniswap.helpers.calculateMinimumOutput(response.amountOut, slippageBps)
        }
        return TradeQuote(
            poolKey = poolKey,
            amountIn = amountIn,
            amountOut = response.amountOut,
            minAmountOut = minAmountOut,
        )
    }

    /**
     * Builds the swap controller for a buy/sell, ready to execute. The caller
     * drives the steps (approvals → permit2 signature → swap) so the UI can
     * narrate them; [executeAll] is the one-shot path.
     */
    fun swapController(
        session: WalletSession,
        chain: HavenChain,
        token: String,
        isBuy: Boolean,
        amountIn: BigInteger,
        slippageBps: Int = DEFAULT_SLIPPAGE_BPS,
        poolKey: PoolKey,
        scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
    ): SwapController {
        val wallet = HavenWallet(session, chain, rpc(chain))
        val params = UseSwapParams.ExactInput(
            route = listOf(SwapRouteHop(poolKey)),
            currency = if (isBuy) Hex.ZERO_ADDRESS else Hex.checksumAddress(token),
            amount = amountIn,
            slippageBps = slippageBps,
        )
        return SwapController(
            provider = provider(chain),
            chainId = chain.chainId.toInt(),
            wallet = wallet,
            params = params,
            options = HookOptions(chainId = chain.chainId.toInt()),
            scope = scope,
        )
    }

    /** One-shot execution: approvals + permit signing + swap. Returns the swap tx hash. */
    suspend fun executeAll(
        session: WalletSession,
        chain: HavenChain,
        token: String,
        isBuy: Boolean,
        amountIn: BigInteger,
        slippageBps: Int = DEFAULT_SLIPPAGE_BPS,
    ): String {
        val poolKey = discoverPoolKey(chain, token)
            ?: throw IllegalStateException("No Uniswap v4 pool for this token")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        return swapController(session, chain, token, isBuy, amountIn, slippageBps, poolKey, scope)
            .executeAll()
    }

    /** Parses "1.5" into base units for [decimals]. Null when malformed or non-positive. */
    fun parseAmount(text: String, decimals: Int = 18): BigInteger? {
        val clean = text.trim().replace(",", ".")
        if (clean.isEmpty()) return null
        val bd = runCatching { BigDecimal(clean) }.getOrNull() ?: return null
        if (bd.signum() <= 0) return null
        if (bd.scale() > decimals) return null
        return try {
            bd.movePointRight(decimals).toBigIntegerExact()
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Human rendering of base-unit [amount], trimmed to 6dp. */
    fun formatAmount(amount: BigInteger, decimals: Int = 18): String {
        if (decimals == 0) return amount.toString()
        val s = amount.toString().padStart(decimals + 1, '0')
        val whole = s.dropLast(decimals)
        val frac = s.takeLast(decimals).trimEnd('0').take(6)
        return if (frac.isEmpty()) whole else "$whole.$frac"
    }

    /** Re-export for callers that formatted with full precision before. */
    fun formatUnitsExact(amount: BigInteger, decimals: Int = 18): String =
        formatUnits(amount, decimals)
}
