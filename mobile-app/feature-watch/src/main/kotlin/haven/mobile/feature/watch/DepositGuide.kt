package haven.mobile.feature.watch

import haven.mobile.core.domain.HavenChain
import java.math.BigInteger

/** How the reader intends to satisfy an unlock/trade from an empty wallet. */
enum class DepositPath {
    /** Send the gate/unlock token itself. Satisfied when balance >= required. */
    UNLOCK_TOKEN,

    /** Send the chain's base asset (ETH) so a trade can buy the token. */
    BASE_ASSET,
}

enum class DepositStepId { WALLET, NETWORK, TOKEN, BASE, READY }

/** One auto-ticked checkbox row in the deposit onboarding checklist. */
data class DepositStep(
    val id: DepositStepId,
    val title: String,
    val detail: String,
    val done: Boolean,
    val active: Boolean,
)

/** One RPC snapshot of the wallet on one chain. Null balance = read failed. */
data class DepositSnapshot(
    val nativeWei: BigInteger? = null,
    val tokenUnits: BigInteger? = null,
    val tokenDecimals: Int = 18,
    val tokenSymbol: String = "tokens",
    val rpcError: String? = null,
    /** Chain height at read time: proves the watcher is live, not stale. */
    val blockNumber: BigInteger? = null,
)

/** What the checklist concluded from a [DepositSnapshot]. Pure. */
data class DepositEvaluation(
    val steps: List<DepositStep>,
    /** Token path satisfied: holds at least the required unlock amount. */
    val unlockSatisfied: Boolean,
    /** Base path funded: enough base asset to cover the estimated buy + gas. */
    val tradeFunded: Boolean,
    /** Either path is complete for the selected intent. */
    val satisfied: Boolean,
    val headline: String,
    val tokenShortfall: BigInteger,
    val baseShortfallWei: BigInteger,
    /** 0f..1f for a determinate progress bar. */
    val progress: Float,
)

/**
 * Pure deposit-readiness logic for wallets created in-app (and any empty
 * wallet). No I/O here: callers feed RPC snapshots in and render the steps,
 * so every amount comparison is unit-tested without a chain.
 */
object DepositGuide {
    /** Dust that must remain for one swap's gas after the buy amount. */
    val GAS_RESERVE_WEI: BigInteger = BigInteger("200000000000000") // 0.0002

    /** Below this, a wallet reads as empty for trading purposes. */
    val DUST_WEI: BigInteger = BigInteger("10000000000000") // 0.00001

    fun evaluate(
        snapshot: DepositSnapshot,
        chain: HavenChain,
        requiredUnits: BigInteger?,
        estimatedBaseWei: BigInteger?,
        selectedPath: DepositPath,
        canTradeFromThisWallet: Boolean,
    ): DepositEvaluation {
        val native = snapshot.nativeWei
        val token = snapshot.tokenUnits
        val required = requiredUnits?.takeIf { it > BigInteger.ZERO }
        val tokenShortfall = if (required != null && token != null) {
            (required - token).coerceAtLeast(BigInteger.ZERO)
        } else {
            required ?: BigInteger.ZERO
        }
        val unlockSatisfied = required != null && token != null && token >= required

        // Base needed: estimated buy cost + gas reserve. With no estimate,
        // any non-dust balance counts as funded (the panel will quote next).
        val baseNeeded = estimatedBaseWei?.let { it + GAS_RESERVE_WEI } ?: GAS_RESERVE_WEI
        val baseShortfall = if (native != null) {
            (baseNeeded - native).coerceAtLeast(BigInteger.ZERO)
        } else {
            baseNeeded
        }
        val tradeFunded = native != null && native >= baseNeeded && native > DUST_WEI

        val checking = native == null && token == null && snapshot.rpcError == null
        val steps = mutableListOf<DepositStep>()
        steps += DepositStep(
            id = DepositStepId.WALLET,
            title = "Wallet created in this app",
            detail = "It starts empty by design — nothing is wrong.",
            done = true,
            active = false,
        )
        steps += DepositStep(
            id = DepositStepId.NETWORK,
            title = "Send on ${chain.label}",
            detail = when {
                snapshot.rpcError != null -> "Can't reach ${chain.label} right now — deposits on other networks won't show here."
                native == null -> "Checking ${chain.label}…"
                else -> "Watching this address on ${chain.label}" +
                    (snapshot.blockNumber?.let { " (block $it)" } ?: "") +
                    ". Funds sent on another network won't appear."
            },
            done = native != null,
            active = native == null && snapshot.rpcError == null,
        )
        if (required == null && token != null) {
            // No known threshold (e.g. a manually selected token): holding
            // any of it is the observable milestone, amount stays reader-chosen.
            steps += DepositStep(
                id = DepositStepId.TOKEN,
                title = "Deposit the token",
                detail = if (token > BigInteger.ZERO) {
                    "Received ${HavenTrade.formatAmount(token, snapshot.tokenDecimals)} ${snapshot.tokenSymbol}."
                } else {
                    "No ${snapshot.tokenSymbol} yet — send the amount you want to hold or trade from."
                },
                done = token > BigInteger.ZERO,
                active = selectedPath == DepositPath.UNLOCK_TOKEN && token == BigInteger.ZERO,
            )
        }
        if (required != null) {
            steps += DepositStep(
                id = DepositStepId.TOKEN,
                title = "Deposit the unlock token",
                detail = when {
                    token == null && snapshot.rpcError != null ->
                        "Can't check the token balance yet — we'll keep checking automatically."
                    token == null -> "Checking token balance…"
                    unlockSatisfied -> "Received ${HavenTrade.formatAmount(token, snapshot.tokenDecimals)} ${snapshot.tokenSymbol} — requirement met."
                    else -> "Have ${HavenTrade.formatAmount(token, snapshot.tokenDecimals)} ${snapshot.tokenSymbol}; " +
                        "send ${HavenTrade.formatAmount(tokenShortfall, snapshot.tokenDecimals)} more " +
                        "(need ${HavenTrade.formatAmount(required, snapshot.tokenDecimals)})."
                },
                done = unlockSatisfied,
                active = selectedPath == DepositPath.UNLOCK_TOKEN && !unlockSatisfied,
            )
        }
        steps += DepositStep(
            id = DepositStepId.BASE,
            title = "Or deposit ETH on ${chain.label} to trade",
            detail = when {
                !canTradeFromThisWallet ->
                    "This in-app wallet signs unlocks but never sends trades, so ETH here can't buy the token. " +
                        "Send the token itself, or trade in an external wallet and send the token in."
                native == null -> "Checking ETH balance…"
                tradeFunded -> "Received ${HavenTrade.formatAmount(native, 18)} ETH — ready to get a quote."
                estimatedBaseWei != null ->
                    "Have ${HavenTrade.formatAmount(native, 18)} ETH; send about " +
                        "${HavenTrade.formatAmount(baseShortfall, 18)} more (buy + gas)."
                else -> "Have ${HavenTrade.formatAmount(native, 18)} ETH. Any amount works — the trade panel quotes it next."
            },
            done = tradeFunded && canTradeFromThisWallet,
            active = selectedPath == DepositPath.BASE_ASSET && !tradeFunded,
        )
        val anyTokenHeld = required == null && token != null && token > BigInteger.ZERO
        val satisfied = when (selectedPath) {
            DepositPath.UNLOCK_TOKEN -> unlockSatisfied || anyTokenHeld
            DepositPath.BASE_ASSET -> tradeFunded && canTradeFromThisWallet
        } || unlockSatisfied // Token arriving satisfies every intent.
        steps += DepositStep(
            id = DepositStepId.READY,
            title = when {
                unlockSatisfied -> "Ready to unlock"
                satisfied -> "Ready to trade"
                else -> "Ready"
            },
            detail = when {
                unlockSatisfied -> "You hold enough — continue and this opens with one signature. No gas needed."
                satisfied -> "Continue to the trade panel — it re-quotes before anything is signed."
                else -> "This ticks itself when a deposit lands. You can leave and come back."
            },
            done = satisfied,
            active = satisfied,
        )
        val doneCount = steps.count { it.done }
        // The two deposit paths are alternatives: satisfying either one
        // completes the guide, even though the other row stays unticked.
        val effectiveProgress = if (satisfied) 1f else doneCount.toFloat() / steps.size.coerceAtLeast(1)
        return DepositEvaluation(
            steps = steps,
            unlockSatisfied = unlockSatisfied,
            tradeFunded = tradeFunded,
            satisfied = satisfied,
            headline = when {
                snapshot.rpcError != null -> "Can't check the network yet"
                unlockSatisfied -> "Deposit received — you can unlock now"
                satisfied -> "Deposit received — ready to trade"
                checking -> "Checking your wallet on ${chain.label}…"
                selectedPath == DepositPath.UNLOCK_TOKEN -> "Waiting for the unlock token"
                else -> "Waiting for ETH on ${chain.label}"
            },
            tokenShortfall = tokenShortfall,
            baseShortfallWei = baseShortfall,
            progress = effectiveProgress,
        )
    }

    /** Poll cadence: brisk at first, backing off, never hammering the RPC. */
    fun pollDelayMs(consecutiveFailures: Int, satisfied: Boolean): Long = when {
        satisfied -> 30_000L
        consecutiveFailures <= 0 -> 4_000L
        consecutiveFailures == 1 -> 6_000L
        consecutiveFailures == 2 -> 10_000L
        else -> 15_000L
    }

    /**
     * EIP-681 payment URI for the QR: scanning it in any wallet pre-fills the
     * destination (and, for the token path, the exact ERC-20 transfer).
     */
    fun paymentUri(
        walletAddress: String,
        chain: HavenChain,
        path: DepositPath,
        tokenAddress: String?,
        amountUnits: BigInteger?,
    ): String {
        val wallet = walletAddress.trim()
        return if (path == DepositPath.UNLOCK_TOKEN && tokenAddress != null && amountUnits != null) {
            "ethereum:$tokenAddress@${chain.chainId}/transfer?address=$wallet&uint256=$amountUnits"
        } else {
            "ethereum:$wallet@${chain.chainId}"
        }
    }

    /** Reader copy for how long ago the last successful RPC check ran. */
    @Suppress("unused")
    fun lastCheckedLabel(secondsAgo: Long?): String = when {
        secondsAgo == null -> "Not checked yet"
        secondsAgo < 5 -> "Checked just now"
        secondsAgo < 60 -> "Checked ${secondsAgo}s ago"
        else -> "Checked ${secondsAgo / 60}m ago"
    }
}
