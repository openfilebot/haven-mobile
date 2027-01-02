package haven.mobile.feature.watch

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.component.QrCode
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.launch

/**
 * Full in-app Uniswap v4 trade panel for one gate token.
 *
 * Chain-agnostic: the trading chain resolves from the networks selected in
 * Settings ([enabledChains]) — the token's own chain when enabled, Arbitrum
 * by default — and can be switched inline among the enabled networks (plus
 * the Arbitrum default). Quotes come from the v4 Quoter over the token's
 * native-currency pool (fee tier discovered by probing); execution runs the
 * ERC-20 → Permit2 approval, Permit2 batch signature and Universal Router
 * swap flow through the connected wallet, each step a wallet confirmation.
 * Buys spend native ETH (the pool settles natively); sells receive native ETH.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TradePanel(
    wallet: WalletSession,
    address: String,
    tokenChain: HavenChain?,
    enabledChains: Set<HavenChain>,
    tokenAddress: String,
    modifier: Modifier = Modifier,
    /** Fired after a buy is broadcast and the balance reflects it (or on sell completion):
     *  the caller re-checks the gate and resumes playback instead of stranding the reader. */
    onTraded: (() -> Unit)? = null,
    /** Pre-filled ETH amount for a buy (e.g. the estimated cost of the exact
     *  number of gate tokens needed to unlock, computed by the caller). */
    initialBuyEth: String? = null,
) {
    var chain by remember(tokenAddress, tokenChain, enabledChains) {
        mutableStateOf(TradingChains.resolve(tokenChain, enabledChains))
    }
    var isBuy by remember { mutableStateOf(true) }
    // Saveable (keyed by chain NAME - enums don't survive the default saver):
    // a typed amount shouldn't vanish when Android kills the process mid-trade.
    var amountText by rememberSaveable(tokenAddress, chain.name, initialBuyEth) { mutableStateOf(initialBuyEth ?: "") }
    var slippageBps by remember { mutableIntStateOf(HavenTrade.DEFAULT_SLIPPAGE_BPS) }

    var tokenDecimals by remember(tokenAddress, chain) { mutableIntStateOf(18) }
    var tokenSymbol by remember(tokenAddress, chain) { mutableStateOf("tokens") }
    var spendBalance by remember(tokenAddress, chain, isBuy) { mutableStateOf<java.math.BigInteger?>(null) }
    var quote by remember(tokenAddress, chain, isBuy, slippageBps) { mutableStateOf<HavenTrade.TradeQuote?>(null) }
    var quoting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var balanceTick by remember { mutableIntStateOf(0) }
    var quoteAtMs by remember { mutableStateOf(0L) }
    var quoteNowMs by remember { mutableStateOf(0L) }
    var quoteNonce by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(tokenAddress, chain) {
        val metadata = HavenTrade.tokenMetadata(chain, tokenAddress)
        tokenDecimals = metadata.first
        tokenSymbol = metadata.second
    }
    LaunchedEffect(tokenAddress, chain, isBuy, address, balanceTick) {
        spendBalance = runCatching {
            if (isBuy) {
                HavenTrade.nativeBalance(chain, address)
            } else {
                HavenTrade.tokenBalance(chain, tokenAddress, address)
            }
        }.getOrNull()
    }

    val amount = HavenTrade.parseAmount(amountText, if (isBuy) 18 else tokenDecimals)

    LaunchedEffect(amountText, isBuy, chain, slippageBps, tokenDecimals, quoteNonce) {
        quote = null
        quoteAtMs = 0L
        status = null
        val a = HavenTrade.parseAmount(amountText, if (isBuy) 18 else tokenDecimals)
            ?: run {
                // An invalid/empty amount must also clear a stale quoting flag from
                // the previous effect, or the panel sticks on "Quoting…" forever.
                quoting = false
                return@LaunchedEffect
            }
        quoting = true
        try {
            quote = HavenTrade.quote(chain, tokenAddress, isBuy, a, slippageBps)
            if (quote != null) {
                quoteAtMs = System.currentTimeMillis()
                quoteNowMs = quoteAtMs
            }
        } finally {
            quoting = false
        }
    }

    // Age the quote visibly and auto-requote before it can be swapped on stale.
    LaunchedEffect(quoteAtMs) {
        if (quoteAtMs == 0L) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(1_000)
            quoteNowMs = System.currentTimeMillis()
            if (QuoteFreshness.state(quoteAtMs, quoteNowMs) != QuoteFreshness.State.FRESH) {
                quoteNonce++
                break
            }
        }
    }
    val quoteState = if (quote == null) null else QuoteFreshness.state(quoteAtMs, quoteNowMs)

    // Empty/insufficient for this buy: keep re-reading the balance so a
    // deposit the reader just sent appears without leaving the panel.
    LaunchedEffect(tokenAddress, chain, isBuy, address) {
        while (true) {
            kotlinx.coroutines.delay(5_000)
            val bal = spendBalance
            val amt = HavenTrade.parseAmount(amountText, if (isBuy) 18 else tokenDecimals)
            val needsFunds = isBuy && (bal == null || bal == java.math.BigInteger.ZERO ||
                (amt != null && amt > bal))
            if (!needsFunds) break
            balanceTick++
        }
    }

    val selectable = TradingChains.selectableChains(enabledChains)
    val spendDecimals = if (isBuy) 18 else tokenDecimals
    val units = tradeUnits(isBuy, tokenSymbol)
    val outDecimals = if (isBuy) tokenDecimals else 18
    val balanceSnapshot = spendBalance
    val insufficient = balanceSnapshot != null && amount != null && amount > balanceSnapshot
    // A buy that spends every wei fails at broadcast: the swap's gas is
    // paid from the same native balance. Distinct from insufficient so
    // the copy can say "leave gas" instead of "get more (of the same)".
    val leavesNoGas = isBuy && balanceSnapshot != null && amount != null &&
        amount <= balanceSnapshot && !buyLeavesGas(balanceSnapshot, amount)

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "Network · ${chain.label}",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
            selectable.forEach { option ->
                FilterChip(
                    selected = option == chain,
                    onClick = { chain = option },
                    label = { Text(option.label) },
                )
            }
        }
        HorizontalDivider()
        FlowRow(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
            FilterChip(selected = isBuy, onClick = { isBuy = true }, label = { Text("Buy") })
            FilterChip(selected = !isBuy, onClick = { isBuy = false }, label = { Text("Sell") })
        }
        Spacer(Modifier.height(HavenSpacing.xs))
        OutlinedTextField(
            value = amountText,
            onValueChange = { amountText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } },
            label = { Text("You pay · ${units.pay}") },
            textStyle = MaterialTheme.typography.titleLarge,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
        spendBalance?.let { balance ->
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Balance: ${HavenTrade.formatAmount(balance, spendDecimals)} ${units.pay}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.xs))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.xs)) {
                listOf(25, 50, 75, 100).forEach { pct ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            val usable = if (isBuy) {
                                (balance - DepositGuide.GAS_RESERVE_WEI).coerceAtLeast(java.math.BigInteger.ZERO)
                            } else {
                                balance
                            }
                            val part = usable * java.math.BigInteger.valueOf(pct.toLong()) /
                                java.math.BigInteger.valueOf(100)
                            amountText = HavenTrade.formatAmount(part, spendDecimals)
                        },
                        label = { Text(if (pct == 100) "Max" else "$pct%") },
                    )
                }
            }
            if (isBuy) {
                Text(
                    text = "Max keeps ${HavenTrade.formatAmount(DepositGuide.GAS_RESERVE_WEI, 18)} ETH back for gas.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (isBuy && balance == java.math.BigInteger.ZERO) {
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    text = "This wallet is empty on ${chain.label}. " +
                        (if (chain.isTestnet) "It's a test network — send test ETH only. " else "") +
                        "Send ETH to it — we're checking every few seconds and the quote will light up when it lands:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                QrCode(
                    payload = DepositGuide.paymentUri(address, chain, DepositPath.BASE_ASSET, null, null),
                    contentDescription = "QR code for depositing ETH to $address on ${chain.label}",
                )
                Spacer(Modifier.height(HavenSpacing.xs))
                Text(
                    text = address,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = "Slippage tolerance",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
            listOf(50 to "0.5%", 100 to "1%", 300 to "3%").forEach { (bps, label) ->
                FilterChip(
                    selected = slippageBps == bps,
                    onClick = { slippageBps = bps },
                    label = { Text(label) },
                )
            }
        }
        HorizontalDivider()
        Spacer(Modifier.height(HavenSpacing.sm))
        val currentQuote = quote
        when {
            leavesNoGas -> Text(
                text = "Leave ETH for gas. Use Max to reserve ${HavenTrade.formatAmount(DepositGuide.GAS_RESERVE_WEI, 18)} ETH.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            insufficient -> Text(
                text = units.shortfall(chain.label),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            quoting -> Text("Getting an estimate…", style = MaterialTheme.typography.bodyMedium)
            currentQuote != null -> Column(verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs)) {
                Text(
                    text = "You receive (estimated) · ${units.receive}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = HavenTrade.formatUnitsExact(currentQuote.amountOut, outDecimals),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "Minimum after slippage: ${HavenTrade.formatUnitsExact(currentQuote.minAmountOut, outDecimals)} ${units.receive}",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    text = QuoteFreshness.label(quoteAtMs, quoteNowMs),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (quoteState == QuoteFreshness.State.FRESH) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            amount != null -> {
                Text(
                    text = quoteFailureMessage(chain.label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = { quoteNonce++ }, enabled = !busy) { Text("Retry quote") }
            }
            else -> Text(
                text = "Enter an amount to see a quote. A quote doesn’t submit a trade.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        Button(
            onClick = {
                val a: java.math.BigInteger = amount ?: return@Button
                val poolKey = quote?.poolKey ?: return@Button
                scope.launch {
                    busy = true
                    try {
                        val controller = HavenTrade.swapController(
                            session = wallet,
                            chain = chain,
                            token = tokenAddress,
                            isBuy = isBuy,
                            amountIn = a,
                            slippageBps = slippageBps,
                            poolKey = poolKey,
                        )
                        status = "Checking approvals…"
                        controller.quoteQuery.refetch()
                        val signed = controller.permit2.approveAndSign()
                        status = "Confirm swap in wallet…"
                        val hash = controller.swapExecute(signed)
                        status = "Sent: ${hash.take(10)}…${hash.takeLast(6)}"
                        controller.close()
                        if (onTraded != null) {
                            status = "Confirming…"
                            // Poll the balance until the buy lands (cap ~60s), then hand
                            // back so the caller can re-check the gate and auto-play.
                            val before = runCatching { HavenTrade.tokenBalance(chain, tokenAddress, address) }.getOrNull()
                            var landed = false
                            var tries = 0
                            while (tries < 20) {
                                try {
                                    val now = HavenTrade.tokenBalance(chain, tokenAddress, address)
                                    if (!isBuy || before == null || now > before) { landed = true; break }
                                } catch (_: Exception) { }
                                tries++
                                kotlinx.coroutines.delay(3_000)
                            }
                            status = if (landed) "Done — checking your access…" else "Sent — it may take a moment to land."
                            balanceTick++
                            onTraded()
                        }
                    } catch (e: Exception) {
                        status = friendlyTradeError(e)
                    }
                    busy = false
                }
            },
            enabled = amount != null && quote != null && quoteState == QuoteFreshness.State.FRESH &&
                !insufficient && !leavesNoGas && !busy && !quoting,
            modifier = Modifier.fillMaxWidth().heightIn(min = HavenSpacing.touchTarget),
        ) {
            if (busy) {
                CircularProgressIndicator(modifier = Modifier.size(HavenSpacing.md))
                Spacer(Modifier.width(HavenSpacing.sm))
            }
            Text(
                when {
                    quoting -> "Quoting…"
                    quoteState != null && quoteState != QuoteFreshness.State.FRESH -> "Refreshing quote…"
                    isBuy -> "Buy $tokenSymbol"
                    else -> "Sell $tokenSymbol"
                },
            )
        }
        status?.let {
            Spacer(Modifier.height(HavenSpacing.sm))
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(HavenSpacing.xs))
        OutlinedButton(
            onClick = { amountText = ""; status = null },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Reset")
        }
    }
}

/**
 * A quote that comes back empty means one of two things the client cannot tell
 * apart today — no pool on this network, or the network/RPC never answered.
 * The honest copy names both and gives the next step for each, instead of
 * telling an offline reader their token simply has no pool. Pure/tested.
 */
internal fun quoteFailureMessage(chainLabel: String): String =
    "Couldn't get a quote on $chainLabel just now. Check your connection and try again — " +
        "or this token may not have a pool on $chainLabel yet. If it trades elsewhere, " +
        "enable that network in Settings; trading follows your enabled networks."

/**
 * Swap failures arrive as RPC/connector text (URLs, revert reasons, JSON-RPC codes).
 * The reader gets a sentence that says whether money moved and what to do next; the
 * raw cause stays in logs. Pure so the copy is unit-tested.
 */
internal fun friendlyTradeError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "4001" in haystack || "rejected" in haystack || "denied" in haystack ||
            "cancel" in haystack || "user rejected" in haystack ->
            "Cancelled in your wallet - nothing was spent."
        "insufficient" in haystack || "allowance" in haystack ||
            "balance" in haystack && "too low" in haystack ->
            "Not enough balance for this swap. Check the amount and try again."
        "timeout" in haystack || "timed out" in haystack || "unable to resolve" in haystack ||
            "unknownhost" in haystack || "socket" in haystack || "network" in haystack ||
            "no connection" in haystack ->
            "Couldn't reach the network. Check your connection and try again."
        "slippage" in haystack || "price moved" in haystack ->
            "The price moved before the swap landed. Try again - nothing was spent beyond the wallet prompt you approved."
        else -> "The swap couldn't go through. Check your balance and connection, then try again."
    }
}

/** True when buying [amountIn] from [balance] still leaves the gas reserve. Pure. */
fun buyLeavesGas(balance: java.math.BigInteger, amountIn: java.math.BigInteger): Boolean =
    balance - amountIn >= DepositGuide.GAS_RESERVE_WEI

/**
 * How long a quote may be acted on. Prices move while the reader reads:
 * FRESH quotes can swap, STALE quotes are shown but blocked while a
 * re-quote runs, EXPIRED quotes trigger that re-quote automatically.
 * Pure so the boundaries are unit-tested.
 */
object QuoteFreshness {
    enum class State { FRESH, STALE, EXPIRED }

    const val STALE_AFTER_MS: Long = 15_000
    const val EXPIRE_AFTER_MS: Long = 30_000

    fun state(quotedAtMs: Long, nowMs: Long): State {
        if (quotedAtMs <= 0L) return State.EXPIRED
        val age = (nowMs - quotedAtMs).coerceAtLeast(0L)
        return when {
            age <= STALE_AFTER_MS -> State.FRESH
            age <= EXPIRE_AFTER_MS -> State.STALE
            else -> State.EXPIRED
        }
    }

    fun label(quotedAtMs: Long, nowMs: Long): String {
        if (quotedAtMs <= 0L) return "No quote yet"
        val seconds = ((nowMs - quotedAtMs).coerceAtLeast(0L)) / 1000
        return when (state(quotedAtMs, nowMs)) {
            State.FRESH -> "Quote ${seconds}s old — re-quotes automatically"
            State.STALE -> "Quote ${seconds}s old — refreshing before you can swap"
            State.EXPIRED -> "Quote expired — getting a fresh one"
        }
    }
}
