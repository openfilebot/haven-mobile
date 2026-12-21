package haven.mobile.feature.watch

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.design.component.QrCode
import haven.mobile.core.domain.HavenChain
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.math.BigInteger

/** Hard deadline for one deposit check: past this the panel reports the failure instead of spinning. */
internal const val DEPOSIT_CHECK_TIMEOUT_MS: Long = 15_000

/**
 * One deposit snapshot from four independent reads, run concurrently and
 * bounded by [timeoutMs]. A read that fails or hangs costs only its own
 * field: balances that did answer are kept, and the first failure becomes
 * the snapshot's [DepositSnapshot.rpcError] instead of discarding the rest.
 */
internal suspend fun fetchDepositSnapshot(
    timeoutMs: Long = DEPOSIT_CHECK_TIMEOUT_MS,
    native: suspend () -> BigInteger,
    token: suspend () -> BigInteger?,
    metadata: suspend () -> Pair<Int, String>,
    block: suspend () -> BigInteger?,
): DepositSnapshot {
    val completed = withTimeoutOrNull(timeoutMs) {
        coroutineScope {
            val nativeResult = async { runCatching { native() } }
            val tokenResult = async { runCatching { token() } }
            val metadataResult = async { runCatching { metadata() } }
            val blockResult = async { runCatching { block() } }
            val nativeRead = nativeResult.await()
            val tokenRead = tokenResult.await()
            val metadataRead = metadataResult.await()
            val blockRead = blockResult.await()
            val firstError = listOf(nativeRead, tokenRead, metadataRead, blockRead)
                .firstNotNullOfOrNull { it.exceptionOrNull() }
            DepositSnapshot(
                nativeWei = nativeRead.getOrNull(),
                tokenUnits = tokenRead.getOrNull(),
                tokenDecimals = metadataRead.getOrNull()?.first ?: 18,
                tokenSymbol = metadataRead.getOrNull()?.second ?: "tokens",
                rpcError = firstError?.let { friendlyDepositRpcError(it) },
                blockNumber = blockRead.getOrNull(),
            )
        }
    }
    return completed ?: DepositSnapshot(
        rpcError = friendlyDepositRpcError(IOException("timeout")),
    )
}

/**
 * Intent-triggered deposit onboarding for an empty in-app (device) wallet —
 * and for any wallet that cannot yet fund the unlock/trade the reader just
 * asked for. Shown ONLY after intent (an unlock tap or a selected trade),
 * never as a cold-start gate.
 *
 * The reader picks a path — deposit the unlock token itself, or deposit the
 * base asset to trade — scans the QR (EIP-681, amount pre-filled on the
 * token path) or copies the address, and watches checklist steps tick
 * themselves from live RPC balance reads. Polling backs off on failure and
 * stops being urgent once satisfied; [onSatisfied] fires exactly once the
 * moment the token requirement is met, so the caller can resume the unlock.
 */
@Composable
fun DepositOnboardingPanel(
    address: String,
    chain: HavenChain,
    tokenAddress: String?,
    requiredUnits: BigInteger?,
    estimatedBaseWei: BigInteger?,
    canTradeFromThisWallet: Boolean,
    modifier: Modifier = Modifier,
    itemTitle: String? = null,
    /** Fired once when the unlock-token requirement is first met. */
    onSatisfied: (() -> Unit)? = null,
    /** Fired once when the base-asset path first becomes trade-funded. */
    onTradeFunded: (() -> Unit)? = null,
    /** Manual/automatic re-check hook for the parent (e.g. re-price). */
    onRecheck: (() -> Unit)? = null,
    /** Show the recovery-backup warning once funds have landed un-backed-up. */
    showBackupReminder: Boolean = false,
    onOpenBackup: (() -> Unit)? = null,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var path by remember(tokenAddress, requiredUnits) {
        mutableStateOf(if (requiredUnits != null) DepositPath.UNLOCK_TOKEN else DepositPath.BASE_ASSET)
    }
    var snapshot by remember(address, chain, tokenAddress) { mutableStateOf(DepositSnapshot()) }
    var checking by remember { mutableStateOf(false) }
    var failures by remember { mutableIntStateOf(0) }
    var manualNonce by remember { mutableIntStateOf(0) }
    var lastCheckedAt by remember { mutableLongStateOf(0L) }
    var satisfiedFired by remember { mutableStateOf(false) }
    var fundedFired by remember { mutableStateOf(false) }

    val evaluation = DepositGuide.evaluate(
        snapshot = snapshot,
        chain = chain,
        requiredUnits = requiredUnits,
        estimatedBaseWei = estimatedBaseWei,
        selectedPath = path,
        canTradeFromThisWallet = canTradeFromThisWallet,
    )

    // Automatic RPC watcher: fetch, then sleep with failure back-off.
    LaunchedEffect(address, chain, tokenAddress, manualNonce) {
        var first = true
        while (true) {
            if (!first || manualNonce > 0 || snapshot.nativeWei == null) {
                checking = true
                val fresh = fetchDepositSnapshot(
                    native = { HavenTrade.nativeBalance(chain, address) },
                    token = {
                        if (tokenAddress != null) {
                            HavenTrade.tokenBalance(chain, tokenAddress, address)
                        } else {
                            null
                        }
                    },
                    metadata = {
                        if (tokenAddress != null) {
                            HavenTrade.tokenMetadata(chain, tokenAddress)
                        } else {
                            18 to "tokens"
                        }
                    },
                    block = { HavenTrade.latestBlock(chain) },
                )
                // Keep balances/metadata an earlier check already proved:
                // one failed read must not blank out the rest of the panel.
                val keepMetadata = fresh.tokenSymbol == "tokens" && snapshot.tokenSymbol != "tokens"
                snapshot = fresh.copy(
                    nativeWei = fresh.nativeWei ?: snapshot.nativeWei,
                    tokenUnits = fresh.tokenUnits ?: snapshot.tokenUnits.takeIf { tokenAddress != null },
                    tokenDecimals = if (keepMetadata) snapshot.tokenDecimals else fresh.tokenDecimals,
                    tokenSymbol = if (keepMetadata) snapshot.tokenSymbol else fresh.tokenSymbol,
                    blockNumber = fresh.blockNumber ?: snapshot.blockNumber,
                )
                if (fresh.rpcError != null) {
                    failures += 1
                } else {
                    failures = 0
                }
                if (fresh.nativeWei != null || fresh.tokenUnits != null) {
                    lastCheckedAt = System.currentTimeMillis()
                }
                checking = false
            }
            first = false
            val current = DepositGuide.evaluate(
                snapshot = snapshot,
                chain = chain,
                requiredUnits = requiredUnits,
                estimatedBaseWei = estimatedBaseWei,
                selectedPath = path,
                canTradeFromThisWallet = canTradeFromThisWallet,
            )
            if (current.satisfied && path == DepositPath.UNLOCK_TOKEN) break
            delay(DepositGuide.pollDelayMs(failures, current.satisfied))
            if (current.satisfied && current.tradeFunded && !current.unlockSatisfied) {
                // Keep watching cheaply: a later token deposit may still land.
            }
        }
    }

    LaunchedEffect(evaluation.unlockSatisfied) {
        if (evaluation.unlockSatisfied && !satisfiedFired) {
            satisfiedFired = true
            onSatisfied?.invoke()
        }
    }
    LaunchedEffect(evaluation.tradeFunded) {
        if (evaluation.tradeFunded && evaluation.satisfied && !fundedFired) {
            fundedFired = true
            onTradeFunded?.invoke()
        }
    }

    // Ask only for what is still missing: after a partial deposit the QR
    // must shrink to the shortfall, not re-request the full requirement.
    val qrAmount = evaluation.tokenShortfall.takeIf { it > BigInteger.ZERO }
        ?: requiredUnits?.takeIf { it > BigInteger.ZERO }
    val qrPayload = DepositGuide.paymentUri(address, chain, path, tokenAddress, qrAmount)

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = itemTitle?.let { "Unlock \u201C$it\u201D" } ?: "Fund this wallet to continue",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(HavenSpacing.xs))
        Text(
            text = "This wallet was created in the app and starts empty. " +
                "Deposit below — this screen checks the network itself and ticks each step as your deposit lands.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (chain.isTestnet) {
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "${chain.label} is a test network — send test assets only. Real funds sent here don't count.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(HavenSpacing.md))

        // Path choice: the two ways to satisfy the same intent.
        Row {
            if (tokenAddress != null) {
                FilterChip(
                    selected = path == DepositPath.UNLOCK_TOKEN,
                    onClick = { path = DepositPath.UNLOCK_TOKEN },
                    label = { Text(if (requiredUnits != null) "Send unlock token" else "Send token") },
                )
                Spacer(Modifier.width(HavenSpacing.sm))
            }
            FilterChip(
                selected = path == DepositPath.BASE_ASSET,
                onClick = { path = DepositPath.BASE_ASSET },
                label = { Text("Send ETH to trade") },
            )
        }
        if (path == DepositPath.BASE_ASSET && !canTradeFromThisWallet) {
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = "Heads up: this in-app wallet can't send trades, so ETH alone won't unlock. " +
                    "Either send the token itself, or buy it in another wallet and send the token here.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Spacer(Modifier.height(HavenSpacing.md))
        QrCode(
            payload = qrPayload,
            contentDescription = "QR code for depositing to $address on ${chain.label}",
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = if (path == DepositPath.UNLOCK_TOKEN) {
                "Scan with any wallet app — the token, amount and network are pre-filled. Check them before sending."
            } else {
                "Scan with any wallet app — this address on ${chain.label} is pre-filled."
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        MonoIdentifier(value = address, full = true)
        Spacer(Modifier.height(HavenSpacing.sm))
        Row {
            OutlinedButton(onClick = { clipboard.setText(AnnotatedString(address)) }) {
                Text("Copy address")
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            OutlinedButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, address)
                }
                context.startActivity(Intent.createChooser(send, null))
            }) {
                Text("Share")
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            TextButton(onClick = {
                manualNonce += 1
                onRecheck?.invoke()
            }) {
                Text("Check now")
            }
        }

        Spacer(Modifier.height(HavenSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (checking && !evaluation.satisfied) {
                CircularProgressIndicator(modifier = Modifier.size(HavenSpacing.md))
                Spacer(Modifier.width(HavenSpacing.sm))
            }
            Text(
                text = evaluation.headline,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(Modifier.height(HavenSpacing.xs))
        LinearProgressIndicator(
            progress = { evaluation.progress },
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(HavenSpacing.xs))
        Text(
            text = DepositGuide.lastCheckedLabel(
                lastCheckedAt.takeIf { it > 0L }?.let { (System.currentTimeMillis() - it) / 1000 },
            ) + if (snapshot.rpcError != null) " — ${snapshot.rpcError}" else "",
            style = MaterialTheme.typography.bodySmall,
            color = if (snapshot.rpcError != null) {
                MaterialTheme.colorScheme.error
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
        )

        Spacer(Modifier.height(HavenSpacing.sm))
        evaluation.steps.forEach { step ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = step.done, onCheckedChange = null, enabled = false)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = step.title,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = step.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (step.active && !step.done && checking) {
                    CircularProgressIndicator(modifier = Modifier.size(HavenSpacing.md))
                }
            }
        }

        if (evaluation.satisfied) {
            Spacer(Modifier.height(HavenSpacing.md))
            Button(
                onClick = { (onSatisfied ?: onTradeFunded)?.invoke() },
                modifier = Modifier.fillMaxWidth().height(HavenSpacing.touchTarget),
            ) {
                Text(if (evaluation.unlockSatisfied) "Continue to unlock" else "Continue to trade")
            }
            if (showBackupReminder) {
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    text = "This wallet now holds funds, but its recovery phrase hasn't been backed up. " +
                        "It's only on this phone — write the phrase down before you rely on it.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (onOpenBackup != null) {
                    Spacer(Modifier.height(HavenSpacing.xs))
                    OutlinedButton(
                        onClick = onOpenBackup,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Back up recovery phrase")
                    }
                }
            }
        }
    }
}

/** RPC failures as a next step, never raw transport text. Pure copy mapping. */
internal fun friendlyDepositRpcError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "timeout" in haystack || "timed out" in haystack ->
            "The network check timed out. Your deposit may still be on its way — we'll keep checking."
        "unable to resolve" in haystack || "unknownhost" in haystack ||
            "socket" in haystack || "network" in haystack ->
            "Can't reach the network. Check your connection — we'll keep checking automatically."
        else -> "Couldn't check balances just now. We'll keep checking automatically."
    }
}
