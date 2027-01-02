package haven.mobile.feature.watch

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.arkiv.ArkivClient
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Route id shared with the app module's route table. */
const val TRADE_ROUTE: String = "trade"

fun NavGraphBuilder.tradeRoute(navController: NavController) {
    composable(route = TRADE_ROUTE) {
        TradeScreen(navController = navController)
    }
}

/** Saved-state handoff keys: Watch hands the Trade tab a token to pre-select,
 *  the exact base units required to unlock, and the gate kind, after the
 *  reader expressed interest in opening a locked item. */
const val TRADE_PRESELECT_TOKEN_KEY: String = "tradePreselectToken"
const val TRADE_PRESELECT_CHAIN_KEY: String = "tradePreselectChain"
const val TRADE_PRESELECT_REQUIRED_KEY: String = "tradePreselectRequiredUnits"
const val TRADE_PRESELECT_TITLE_KEY: String = "tradePreselectTitle"
const val TRADE_PRESELECT_GATE_TYPE_KEY: String = "tradePreselectGateType"
const val TRADE_PRESELECT_STANDARD_KEY: String = "tradePreselectStandard"
const val TRADE_PRESELECT_ITEM_KEY: String = "tradePreselectItemId"

/** What unlocking this item needs, handed over from Watch. */
data class UnlockRequirement(
    val title: String?,
    /** Base units of the gate token required to hold (TokenGate.threshold as stored). */
    val requiredUnits: java.math.BigInteger,
    /** Arkiv gate_type: 1 per-file, 3 per-epoch (dataDAO), 4 per-marketcap premiere. */
    val gateType: Int?,
    val tokenStandard: String?,
    /** Watch item to return to after a landing buy, so the file just opens. */
    val itemId: String? = null,
)

/** Shortfall arithmetic for the pre-filled buy. Pure. */
fun unlockShortfall(requiredUnits: java.math.BigInteger, balanceUnits: java.math.BigInteger): java.math.BigInteger =
    (requiredUnits - balanceUnits).coerceAtLeast(java.math.BigInteger.ZERO)

/**
 * Next probe from a proportional quote: if [weiIn] bought [amountOut] of the
 * [target] needed, scale linearly (ceiling so we never probe below). Pure.
 */
fun nextProbeWei(weiIn: java.math.BigInteger, amountOut: java.math.BigInteger, target: java.math.BigInteger): java.math.BigInteger {
    if (amountOut <= java.math.BigInteger.ZERO) return weiIn.shiftLeft(3)
    val numerator = weiIn * target
    val quotient = numerator / amountOut
    return if (numerator % amountOut == java.math.BigInteger.ZERO) quotient else quotient + java.math.BigInteger.ONE
}

/**
 * Estimated wei cost to buy [tokenAmount] base units. Proportional probing —
 * quote once, scale by target/out, re-quote at the estimate and rescale —
 * converges in 2-4 quotes for display/pre-fill purposes; the trade panel then
 * re-quotes the exact pre-filled amount, so cent-level accuracy here is not
 * load-bearing. (Replaces an exponential+bisection search that could fire
 * ~60 quote RPCs to fill one field.) Null when no pool quotes.
 */
suspend fun estimateWeiForTokenAmount(
    chain: HavenChain,
    token: String,
    tokenAmount: java.math.BigInteger,
): java.math.BigInteger? {
    if (tokenAmount <= java.math.BigInteger.ZERO) return java.math.BigInteger.ZERO
    var wei = java.math.BigInteger("100000000000000000") // 0.1 ETH first probe
    var probes = 0
    while (probes++ < 4) {
        val out = HavenTrade.quote(chain, token, isBuy = true, amountIn = wei)?.amountOut ?: return null
        if (out >= tokenAmount) {
            // Within ~2% of target is plenty for a pre-fill; otherwise one rescale.
            val overshootPermille = ((out - tokenAmount) * java.math.BigInteger.valueOf(1000)) / tokenAmount
            if (overshootPermille <= java.math.BigInteger.valueOf(20)) return wei
        }
        val next = nextProbeWei(wei, out, tokenAmount)
        if (next == wei) return wei
        wei = next
    }
    return wei
}

/** Wei -> plain ETH decimal string for the buy field (trimmed). Pure. */
fun weiToEthText(wei: java.math.BigInteger): String {
    val scaled = wei.toString().padStart(19, '0')
    val whole = scaled.dropLast(18).ifEmpty { "0" }
    val frac = scaled.takeLast(18).trimEnd('0')
    return if (frac.isEmpty()) whole else "$whole.$frac"
}

/**
 * One tradable token in the standalone Trade tab: a gate token from a launch or
 * a library item, or any contract address the reader pastes in. Trading is no
 * longer only reachable behind a locked video/premiere — with nothing launched
 * yet the tab still works for arbitrary tokens with a Uniswap v4 pool.
 */
data class TradeToken(
    val address: String,
    val chain: HavenChain?,
    /** Human label when known (launch/item title); null for a pasted address. */
    val label: String? = null,
    val source: String,
)

/** Address-shaped = 0x + 40 hex chars. Pure so the manual-entry gate is testable. */
fun isTokenAddressShaped(value: String): Boolean {
    val t = value.trim()
    return t.length == 42 && t.startsWith("0x") && t.drop(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}

private val ADDRESS_IN_TEXT = Regex("0x[0-9a-fA-F]{40}")

/**
 * The token address inside whatever the reader pasted: a bare address, an
 * explorer link (…/token/0x…), or an EIP-681 URI from a deposit QR. First
 * address-shaped match wins; null when there is none. Pure/tested.
 */
fun extractTokenAddress(raw: String): String? =
    ADDRESS_IN_TEXT.find(raw.trim())?.value

/**
 * Distinct tradable tokens from launch stages and library items, launches first
 * (they are the ones with nothing unlocked yet), then gate tokens. Pure.
 */
fun distinctTradeTokens(launches: List<LaunchStage>, items: List<MediaItem>): List<TradeToken> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<TradeToken>()
    fun add(address: String, chain: HavenChain?, label: String?, source: String) {
        val a = address.trim()
        if (!isTokenAddressShaped(a)) return
        val key = a.lowercase() + "|" + (chain?.name ?: "")
        if (!seen.add(key)) return
        out += TradeToken(address = a, chain = chain, label = label?.takeIf { it.isNotBlank() }, source = source)
    }
    launches.forEach { stage ->
        if (stage.gateToken.isNotBlank()) add(stage.gateToken, stage.gateChain, stage.title, "Launch")
    }
    items.forEach { item ->
        val gate = item.gate ?: return@forEach
        add(gate.tokenAddress, HavenChain.parse(gate.chain), item.title, "Gate token")
    }
    return out
}

@HiltViewModel
class TradeViewModel @Inject constructor(
    private val arkivClient: ArkivClient,
    private val mediaRepository: MediaRepository,
    val walletSession: WalletSession,
    settingsRepository: SettingsRepository,
) : ViewModel() {

    val enabledChains: StateFlow<Set<HavenChain>> = settingsRepository.tradeEnabledChains
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    /** True once the device identity's recovery phrase was confirmed backed up. */
    val deviceBackupConfirmed: StateFlow<Boolean> = walletSession.deviceBackupConfirmed

    /** True when the active identity is this device's own (empty, silent-signing) key. */
    val isDeviceIdentity: StateFlow<Boolean> = walletSession.activeIdentity
        .map { it?.connector == haven.mobile.core.wallet.WalletSessionImpl.DEVICE_CONNECTOR }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _recheckNonce = MutableStateFlow(0)

    /** Bumped when the user says they funded the device wallet; balance re-reads follow. */
    val recheckNonce: StateFlow<Int> = _recheckNonce

    fun recheckBalances() {
        _recheckNonce.value += 1
        refreshLaunches()
    }

    private val launches = MutableStateFlow<List<LaunchStage>>(emptyList())
    private val libraryItems = MutableStateFlow<List<MediaItem>>(emptyList())

    val tokens: StateFlow<List<TradeToken>> = combine(launches, libraryItems) { l, i ->
        distinctTradeTokens(l, i)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Live premiere stages, shown in the merged Trade tab below the token lists. */
    val stages: StateFlow<List<LaunchStage>> = launches

    init {
        viewModelScope.launch {
            mediaRepository.observeAccessible().collect { libraryItems.value = it }
        }
        refreshLaunches()
    }

    fun refreshLaunches() {
        viewModelScope.launch {
            arkivClient.listLaunches().onSuccess { launches.value = it }
        }
    }

    private val _connectError = MutableStateFlow<String?>(null)

    /** Why the last connect/reconnect attempt failed, as a reader sentence. */
    val connectError: StateFlow<String?> = _connectError

    private val _connecting = MutableStateFlow(false)

    /** True while a connect/reconnect attempt is in flight (incl. the approval poll). */
    val connecting: StateFlow<Boolean> = _connecting

    fun connect() {
        if (_connecting.value) return
        viewModelScope.launch {
            _connecting.value = true
            _connectError.value = null
            val result = if (walletSession.address.value != null) {
                walletSession.reconnect()
            } else {
                walletSession.connect()
            }
            _connecting.value = false
            result.onFailure { _connectError.value = friendlyTradeConnectError(it) }
        }
    }
}

/**
 * Trade-tab connect failures arrive as wallet/transport text. Same contract as
 * the onboarding/identity mappers: a sentence + next step, raw cause in logs.
 * Pure so the copy is unit-tested.
 */
internal fun friendlyTradeConnectError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "4001" in haystack || "rejected" in haystack || "denied" in haystack ||
            "cancel" in haystack ->
            "The wallet request was cancelled. Nothing changed - try again when you're ready."
        "appkitnotinitialized" in haystack || "projectid" in haystack ||
            "aren't available in this build" in haystack ->
            "Wallet connections aren't available in this build of OpenFileBot."
        "noaddressreturned" in haystack || "no address" in haystack ->
            "That wallet didn't return an address. Try another wallet."
        "not connected" in haystack || "timeout" in haystack || "timed out" in haystack ||
            "no session was approved" in haystack ->
            "Your wallet didn't respond. Open the wallet app and approve the connection."
        "unable to resolve" in haystack || "socket" in haystack || "network" in haystack ->
            "Couldn't reach the wallet. Check your connection and try again."
        else -> "Couldn't connect to your wallet. Please try again."
    }
}

/** The last connect attempt's failure, under the button that made it. */
@Composable
private fun TradeConnectErrorText(error: String?) {
    error?.let { message ->
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )
    }
}

/**
 * Intent-triggered deposit guide for an empty device wallet: shown ONLY
 * where the buy panel would be, after the reader tapped to unlock/trade.
 * The device key cannot trade, so satisfaction is a transfer in — token or
 * (with the honest warning) base asset — verified by live RPC polling in
 * [DepositOnboardingPanel], never by a manual "I've sent it" claim.
 */
@Composable
private fun DeviceLoadUpPanel(
    address: String,
    chain: HavenChain,
    tokenAddress: String?,
    requiredUnits: java.math.BigInteger? = null,
    estimatedBaseWei: java.math.BigInteger? = null,
    itemTitle: String? = null,
    showBackupReminder: Boolean = false,
    onOpenBackup: (() -> Unit)? = null,
    onSentIt: () -> Unit,
) {
    Spacer(Modifier.height(HavenSpacing.md))
    DepositOnboardingPanel(
        address = address,
        chain = chain,
        tokenAddress = tokenAddress,
        requiredUnits = requiredUnits,
        estimatedBaseWei = estimatedBaseWei,
        canTradeFromThisWallet = false,
        itemTitle = itemTitle,
        onSatisfied = onSentIt,
        onRecheck = onSentIt,
        showBackupReminder = showBackupReminder,
        onOpenBackup = onOpenBackup,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TradeScreen(navController: NavController, viewModel: TradeViewModel = hiltViewModel()) {
    val tokens by viewModel.tokens.collectAsState()
    val stages by viewModel.stages.collectAsState()
    var expandedStageId by remember { mutableStateOf<String?>(null) }
    val walletAddress by viewModel.walletSession.address.collectAsState()
    val isDeviceIdentity by viewModel.isDeviceIdentity.collectAsState()
    val deviceBackupConfirmed by viewModel.deviceBackupConfirmed.collectAsState()
    val recheckNonce by viewModel.recheckNonce.collectAsState()
    val isLive by viewModel.walletSession.isLive.collectAsState()
    val connectError by viewModel.connectError.collectAsState()
    val connecting by viewModel.connecting.collectAsState()
    val enabledChains by viewModel.enabledChains.collectAsState()
    var selection by remember { mutableStateOf<TradeSelection?>(null) }
    val selected = selection?.token
    val unlockRequirement = selection?.requirement
    val pickerScroll = rememberScrollState()
    val detailScroll = rememberScrollState()
    val focus = LocalFocusManager.current
    var manualAddress by remember { mutableStateOf("") }
    var manualChain by remember { mutableStateOf<HavenChain?>(null) }
    val scope = rememberCoroutineScope()
    // Late RPC results can only update the state of the request that started them.
    var unlockEstimateText by remember(selection, walletAddress, recheckNonce) { mutableStateOf<String?>(null) }
    var unlockHeadline by remember(selection, walletAddress, recheckNonce) { mutableStateOf<String?>(null) }
    var suggestedBuyEth by remember(selection, walletAddress, recheckNonce) { mutableStateOf<String?>(null) }
    var unlockAlreadySatisfied by remember(selection, walletAddress, recheckNonce) { mutableStateOf(false) }

    // Watch -> Trade handoff: pre-select the token and the unlock requirement.
    // The handoff keys are NOT consumed on read: a deposit sends the reader
    // into a wallet app, Android may kill this process while they are there,
    // and the saved-state handle is the only part of this screen that
    // survives that. Keeping them re-selects the unlock token on recreation;
    // they are cleared when the reader picks a token themselves or the
    // unlock completes (see clearPreselect calls below).
    val tradeEntry by navController.currentBackStackEntryAsState()
    val tradeHandle = tradeEntry?.savedStateHandle
    val clearPreselect: () -> Unit = {
        listOf(
            TRADE_PRESELECT_TOKEN_KEY, TRADE_PRESELECT_CHAIN_KEY, TRADE_PRESELECT_REQUIRED_KEY,
            TRADE_PRESELECT_TITLE_KEY, TRADE_PRESELECT_GATE_TYPE_KEY, TRADE_PRESELECT_STANDARD_KEY,
            TRADE_PRESELECT_ITEM_KEY,
        ).forEach { tradeHandle?.remove<Any?>(it) }
    }
    val chooseToken: (TradeToken) -> Unit = { token ->
        focus.clearFocus()
        clearPreselect()
        expandedStageId = null
        selection = TradeSelection.browse(token)
    }
    val showPicker: () -> Unit = {
        focus.clearFocus()
        clearPreselect()
        selection = null
    }
    BackHandler(enabled = selection?.fromPicker == true, onBack = showPicker)
    val preselectToken by remember(tradeHandle) {
        tradeHandle?.getStateFlow<String?>(TRADE_PRESELECT_TOKEN_KEY, null) ?: MutableStateFlow<String?>(null)
    }.collectAsState()
    LaunchedEffect(preselectToken, tradeHandle) {
        val token = preselectToken?.takeIf { isTokenAddressShaped(it) }
        if (token != null && tradeHandle != null) {
            val required = tradeHandle.get<String?>(TRADE_PRESELECT_REQUIRED_KEY)
                ?.let { runCatching { java.math.BigInteger(it) }.getOrNull() }
            val requirement = required?.let {
                UnlockRequirement(
                    title = tradeHandle.get<String?>(TRADE_PRESELECT_TITLE_KEY),
                    requiredUnits = it,
                    gateType = tradeHandle.get<Int?>(TRADE_PRESELECT_GATE_TYPE_KEY),
                    tokenStandard = tradeHandle.get<String?>(TRADE_PRESELECT_STANDARD_KEY),
                    itemId = tradeHandle.get<String?>(TRADE_PRESELECT_ITEM_KEY),
                )
            }
            val chainName = tradeHandle.get<String?>(TRADE_PRESELECT_CHAIN_KEY)
            val target = TradeToken(
                address = token,
                chain = chainName?.let { runCatching { HavenChain.valueOf(it) }.getOrNull() },
                label = tradeHandle.get<String?>(TRADE_PRESELECT_TITLE_KEY),
                source = "Unlock",
            )
            selection = TradeSelection.watch(target, requirement)
            // Keys stay (see above): recreation after process death replays
            // this selection instead of stranding the half-funded unlock.
        }
    }

    // Price the shortfall: tokens still needed x current quote = pre-filled ETH cost.
    // recheckNonce re-runs this after the user funds a device wallet.
    LaunchedEffect(selection, walletAddress, recheckNonce) {
        val token = selected ?: return@LaunchedEffect
        val req = unlockRequirement ?: return@LaunchedEffect
        val chain = token.chain ?: return@LaunchedEffect
        val address = walletAddress ?: return@LaunchedEffect
        runCatching {
            val decimals = HavenTrade.tokenDecimals(chain, token.address)
            val symbol = HavenTrade.tokenSymbol(chain, token.address)
            val requiredHuman = HavenTrade.formatAmount(req.requiredUnits, decimals)
            if (req.tokenStandard != null && req.tokenStandard != "ERC20") {
                unlockEstimateText = "To unlock${req.title?.let { " \u201c$it\u201d" } ?: ""}: hold $requiredHuman $symbol (required). " +
                    "This is an NFT-style gate — buy the token itself; the amount needed is a count of items, not a price quote."
                return@runCatching
            }
            val balance = HavenTrade.tokenBalance(chain, token.address, address)
            val shortfall = unlockShortfall(req.requiredUnits, balance)
            val balanceHuman = HavenTrade.formatAmount(balance, decimals)
            val byType = when (req.gateType) {
                4 -> "Buying pumps the market cap; this unlocks for everyone only when the target is reached."
                3 -> "Holding the required amount unlocks this epoch's files with one signature."
                1 -> "Holding this token unlocks this file."
                else -> "Holding the required amount unlocks this item."
            }
            if (shortfall <= java.math.BigInteger.ZERO) {
                unlockAlreadySatisfied = true
                unlockHeadline = "You can unlock${req.title?.let { " \u201c$it\u201d" } ?: ""} now \u2014 no buy needed"
                unlockEstimateText = "You already hold $balanceHuman $symbol. $byType"
                return@runCatching
            }
            val shortfallHuman = HavenTrade.formatAmount(shortfall, decimals)
            val wei = estimateWeiForTokenAmount(chain, token.address, shortfall)
            if (wei != null) suggestedBuyEth = weiToEthText(wei)
            unlockHeadline = (wei?.let { "\u2248 ${weiToEthText(it)} ETH to unlock${req.title?.let { " \u201c$it\u201d" } ?: " this item"}" }
                ?: "Buy $shortfallHuman $symbol to unlock${req.title?.let { " \u201c$it\u201d" } ?: " this item"}")
            unlockEstimateText = "You need to hold $requiredHuman $symbol; you have $balanceHuman, so buy $shortfallHuman more. " +
                (if (wei != null) "The amount below is pre-filled with the current cost \u2014 the panel quotes the exact tokens and minimum you'll receive before you confirm. " else "No live quote yet \u2014 enter an ETH amount below. ") +
                byType
        }
    }

    val chainOptions = enabledChains.ifEmpty { HavenChain.entries.toSet() }
    val activeChain = manualChain ?: chainOptions.firstOrNull()
    LaunchedEffect(selection) {
        if (selection != null) detailScroll.scrollTo(0)
    }

    Column(modifier = Modifier.fillMaxSize()) {
        HavenTopBar(
            title = "Trade",
            subtitle = if (selected == null) "Choose a token" else "Uniswap v4",
            onBack = if (selection?.fromPicker == true) showPicker else null,
            actions = {
                if (selection?.fromPicker == false) {
                    TextButton(onClick = showPicker) { Text("Change token") }
                }
            },
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(if (selected == null) pickerScroll else detailScroll)
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        ) content@{
            if (walletAddress == null) {
                Text(
                    text = if (selected == null) "Browse without a wallet. Connect to trade." else "Connect a wallet to trade.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Button(onClick = { viewModel.connect() }, enabled = !connecting) {
                    Text(if (connecting) "Waiting for wallet…" else "Connect wallet")
                }
                TradeConnectErrorText(connectError)
                Spacer(Modifier.height(HavenSpacing.md))
            } else if (!isLive) {
                Text(
                    text = "Wallet stored but not connected — reconnect to sign trades.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Button(onClick = { viewModel.connect() }, enabled = !connecting) {
                    Text(if (connecting) "Waiting for wallet…" else "Reconnect wallet")
                }
                TradeConnectErrorText(connectError)
                Spacer(Modifier.height(HavenSpacing.md))
            }

            if (selected != null) {
                val token = selected
                Text(token.label ?: "Token contract", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(HavenSpacing.xs))
                MonoIdentifier(value = token.address, full = true)
                unlockHeadline?.let { headline ->
                    Spacer(Modifier.height(HavenSpacing.md))
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                unlockEstimateText?.let { estimate ->
                    Spacer(Modifier.height(HavenSpacing.md))
                    Text(
                        text = estimate,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.height(HavenSpacing.lg))
                if (isDeviceIdentity && walletAddress != null && unlockAlreadySatisfied && unlockRequirement?.itemId != null) {
                    // Already holds enough: no deposit guide, go straight back.
                    Button(
                        onClick = {
                            clearPreselect()
                            navController.navigate("watch/${unlockRequirement.itemId}") {
                                launchSingleTop = true
                            }
                        },
                        modifier = Modifier.fillMaxWidth().height(HavenSpacing.touchTarget),
                    ) { Text("Open it now") }
                } else if (isDeviceIdentity && walletAddress != null) {
                    // Intent shown (unlock tap / token selected): guide a
                    // transfer in instead of a trade this key cannot sign.
                    // The guide self-checks via RPC and re-prices on arrival.
                    DeviceLoadUpPanel(
                        address = walletAddress!!,
                        chain = token.chain ?: TradingChains.resolve(token.chain, enabledChains),
                        tokenAddress = token.address,
                        requiredUnits = unlockRequirement?.requiredUnits,
                        estimatedBaseWei = suggestedBuyEth?.let { HavenTrade.parseAmount(it, 18) },
                        itemTitle = unlockRequirement?.title ?: token.label,
                        showBackupReminder = !deviceBackupConfirmed,
                        onOpenBackup = { navController.navigate("settings") },
                        onSentIt = { viewModel.recheckBalances() },
                    )
                } else if (walletAddress != null) {
                    TradePanel(
                        wallet = viewModel.walletSession,
                        address = walletAddress!!,
                        tokenChain = token.chain,
                        enabledChains = enabledChains,
                        tokenAddress = token.address,
                        modifier = Modifier.fillMaxWidth(),
                        onTraded = {
                            val backToItem = unlockRequirement?.itemId
                            clearPreselect()
                            if (backToItem != null) {
                                navController.navigate("watch/$backToItem") { launchSingleTop = true }
                            } else {
                                scope.launch { viewModel.refreshLaunches() }
                            }
                        },
                        initialBuyEth = suggestedBuyEth,
                    )
                }
                Spacer(Modifier.height(HavenSpacing.xxl))
                return@content
            }

            Text("Token address", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Paste a contract address, explorer link or deposit code.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
            OutlinedTextField(
                value = manualAddress,
                onValueChange = { manualAddress = it },
                label = { Text("Token contract address (0x…)") },
                singleLine = true,
                trailingIcon = {
                    androidx.compose.material3.TextButton(
                        onClick = {
                            clipboard.getText()?.text?.let { manualAddress = it }
                        },
                    ) { Text("Paste") }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            extractTokenAddress(manualAddress)?.takeIf { !isTokenAddressShaped(manualAddress) }?.let { found ->
                Spacer(Modifier.height(HavenSpacing.xs))
                Text(
                    text = "Found $found in that — Trade will use it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(HavenSpacing.sm))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
                chainOptions.forEach { chain ->
                    FilterChip(
                        selected = chain == activeChain,
                        onClick = { manualChain = chain },
                        label = { Text(chain.label) },
                    )
                }
            }
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedButton(
                onClick = {
                    extractTokenAddress(manualAddress)?.let { found ->
                        chooseToken(TradeToken(address = found, chain = activeChain, source = "Manual"))
                    }
                },
                enabled = extractTokenAddress(manualAddress) != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Open token") }
            if (manualAddress.isNotEmpty() && extractTokenAddress(manualAddress) == null) {
                Spacer(Modifier.height(HavenSpacing.xs))
                Text(
                    text = "That doesn't contain a full 0x token contract address yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "From launches & gates",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            if (tokens.isEmpty()) {
                Text(
                    text = "No launches or gate tokens yet. When creators publish them they appear here — " +
                        "until then, paste any token address above.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                tokens.forEachIndexed { index, token ->
                    if (index > 0) HorizontalDivider()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClickLabel = "Open token") { chooseToken(token) }
                            .padding(vertical = HavenSpacing.md),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = token.label ?: "Token",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = listOfNotNull(token.source, token.chain?.label).joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MonoIdentifier(value = token.address, head = 6, tail = 4)
                        }
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "Launches",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Select a premiere to see its gate token and unlock target.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            if (stages.isEmpty()) {
                Text(
                    text = "No launches live right now. Premieres appear here as creators publish them.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                stages.forEach { stage ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandedStageId = if (expandedStageId == stage.id) null else stage.id }
                            .padding(vertical = HavenSpacing.sm),
                    ) {
                        Text(
                            text = stage.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Stage ${stage.stageIndex + 1}/${stage.stageTotal} \u00b7 unlocks at ${formatUsdCompact(stage.marketCapTargetUsd)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (stage.gateToken.isNotBlank()) {
                            MonoIdentifier(value = stage.gateToken, head = 6, tail = 4)
                        }
                        if (expandedStageId == stage.id) {
                            Spacer(Modifier.height(HavenSpacing.sm))
                            if (isDeviceIdentity && walletAddress != null && stage.gateToken.isNotBlank()) {
                                DeviceLoadUpPanel(
                                    address = walletAddress!!,
                                    chain = stage.gateChain ?: TradingChains.resolve(stage.gateChain, enabledChains),
                                    tokenAddress = stage.gateToken,
                                    itemTitle = stage.title,
                                    showBackupReminder = !deviceBackupConfirmed,
                                    onOpenBackup = { navController.navigate("settings") },
                                    onSentIt = { viewModel.recheckBalances() },
                                )
                            } else if (walletAddress != null && stage.gateToken.isNotBlank()) {
                                TradePanel(
                                    wallet = viewModel.walletSession,
                                    address = walletAddress!!,
                                    tokenChain = stage.gateChain,
                                    enabledChains = enabledChains,
                                    tokenAddress = stage.gateToken,
                                    modifier = Modifier.fillMaxWidth(),
                                    onTraded = { viewModel.refreshLaunches() },
                                )
                            } else if (stage.gateToken.isBlank()) {
                                Text(
                                    text = "This stage has no gate token attached yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = "Connect a wallet above to trade this token.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(HavenSpacing.xxl))
        }
    }
}
