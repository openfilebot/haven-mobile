package haven.mobile.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.EnhancedEncryption
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.Explain
import haven.mobile.core.design.component.MonoIdentifier
import haven.mobile.core.design.component.QrCode
import androidx.compose.foundation.clickable
import haven.mobile.feature.identity.IdentityAvatar
import haven.mobile.feature.identity.IdentityViewModel

/** Keep the identity choice distinct from the unlock and messaging steps that follow. */
@Composable
fun OnboardingScreen(
    navController: NavController,
    onNavigate: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
    identityViewModel: IdentityViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val xmtpStep by viewModel.xmtpStep.collectAsState()
    val unlockStep by viewModel.unlockStep.collectAsState()
    val identityState by identityViewModel.uiState.collectAsState()

    // Navigate once connected and the unlock step is settled (ready, skipped
    // via its own button, or nothing-to-do). The optional XMTP step never
    // gates navigation: while its stored-inbox check is still Unknown the
    // reader goes straight to Library and can join later from the Agent tab.
    LaunchedEffect(uiState, xmtpStep, unlockStep) {
        val xmtpSettled = xmtpStep is XmtpStepState.Ready || xmtpStep is XmtpStepState.Skipped ||
            xmtpStep is XmtpStepState.Unknown
        if (uiState is OnboardingUiState.Connected && xmtpSettled && unlockStep.settled) onNavigate()
    }

    val welcome = welcomeChoices(
        walletConfigured = viewModel.isWalletConfigured,
        connecting = uiState is OnboardingUiState.Connecting,
        connected = uiState is OnboardingUiState.Connected,
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        // Top, not Center: in a scrollable column a Center arrangement can clip
        // the top (hero/title) off-screen on small devices or large fonts,
        // where the content only becomes reachable by scrolling up to a
        // position that does not exist.
        verticalArrangement = Arrangement.Top,
    ) {
        Spacer(Modifier.height(32.dp))
        Surface(
            modifier = Modifier.align(Alignment.CenterHorizontally).size(72.dp),
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(contentAlignment = Alignment.Center) { OpenFileBotMark() }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            text = "OpenFileBot",
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().semantics { heading() },
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = when {
                welcome == null -> "Finish setting up your library."
                identityState.identities.isNotEmpty() -> "Continue with a saved identity or add another."
                else -> "Discover music and video. Save your favourites for offline playback."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(24.dp))

        if (identityState.identities.isNotEmpty()) {
            Text(
                text = "Your identities on this device",
                style = HavenTheme.text.overline,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.sm))
            identityState.identities.forEach { identity ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { identityViewModel.switchTo(identity.address) }
                        .padding(vertical = HavenSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IdentityAvatar(identity)
                    Spacer(Modifier.width(HavenSpacing.md))
                    Column {
                        Text(
                            text = identity.displayLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Tap to continue — nothing is cleared",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // A failed switch from the list above must say so here, where the tap
            // happened - otherwise it reads as a dead tap (message was collected
            // but never rendered on this screen).
            identityState.message?.let { message ->
                Spacer(Modifier.height(HavenSpacing.sm))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        if (welcome != null && welcome.enabled) {
            if (welcome.showWallet) {
                Assurance(
                    icon = Icons.Default.Fingerprint,
                    title = "A signature, not a payment",
                    body = "Connect your wallet to prove ownership. Signing in costs nothing and moves no funds.",
                )
            }
            Assurance(
                icon = Icons.Default.EnhancedEncryption,
                title = "No wallet app needed",
                body = "Use this device to create an empty wallet. Its key signs unlocks automatically on this phone. No deposit is needed now.",
            )
            Assurance(
                icon = Icons.Default.CloudOff,
                title = "Works without a signal",
                body = "An unlock alone doesn’t download the file. Look for “Ready offline” in your library.",
            )
            Spacer(Modifier.height(24.dp))
        }
        when (val state = uiState) {
            OnboardingUiState.Idle -> Unit

            OnboardingUiState.Connecting -> ConnectingStatus(viewModel = viewModel)

            is OnboardingUiState.Connected -> Column {
                Text(
                    text = "Connected",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(HavenSpacing.xs))
                MonoIdentifier(value = state.address, head = 10, tail = 8)
                Spacer(Modifier.height(HavenSpacing.md))
                when (val unlock = unlockStep) {
                    UnlockStepState.Checking -> Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = HavenSpacing.sm),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(HavenSpacing.md))
                            Text(
                                text = "Checking what your wallet already unlocks\u2026",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // Escape hatch: this check must never trap a
                        // just-connected user on the gate. Library asks at
                        // first open if skipped (or if the check times out).
                        TextButton(onClick = { viewModel.skipUnlock() }) {
                            Text("Continue anyway \u2014 unlock when a video opens")
                        }
                        Spacer(Modifier.height(HavenSpacing.md))
                    }
                    is UnlockStepState.NeedsUnlock, is UnlockStepState.Error -> Column {
                        Text(
                            text = "Your wallet already unlocks your library",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Spacer(Modifier.height(HavenSpacing.xs))
                        Text(
                            text = "We found ${if (unlock is UnlockStepState.NeedsUnlock) unlock.itemCount else "these"} " +
                                "video${if (unlock is UnlockStepState.NeedsUnlock && unlock.itemCount == 1) "" else "s"} " +
                                "this wallet can open. One signature (no gas, nothing moves) unlocks " +
                                "this whole epoch at once \u2014 then Library starts playing on its own, " +
                                "and the next videos preload behind it.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(HavenSpacing.md))
                        OutlinedButton(
                            onClick = { viewModel.unlockLibrary() },
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(30.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                        ) {
                            Text("Unlock with one signature", style = MaterialTheme.typography.titleSmall)
                        }
                        (unlock as? UnlockStepState.Error)?.let { error ->
                            Spacer(Modifier.height(HavenSpacing.sm))
                            Text(
                                text = error.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        TextButton(onClick = { viewModel.skipUnlock() }) {
                            Text("Skip for now \u2014 Library will ask when a video opens")
                        }
                        Spacer(Modifier.height(HavenSpacing.md))
                    }
                    UnlockStepState.Unlocking -> Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(vertical = HavenSpacing.sm),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(HavenSpacing.md))
                            Text(
                                text = "Unlocking your epoch\u2026",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // Same escape as the Checking state above: waiting on a
                        // wallet signature must never trap a just-connected reader.
                        TextButton(onClick = { viewModel.skipUnlock() }) {
                            Text("Skip for now \u2014 Library will ask when a video opens")
                        }
                        Spacer(Modifier.height(HavenSpacing.md))
                    }
                    else -> Unit
                }
                if (xmtpStep is XmtpStepState.NeedsJoin || xmtpStep is XmtpStepState.Joining || xmtpStep is XmtpStepState.Error) {
                    Text(
                        text = "One more signature — join the agent room (optional)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(HavenSpacing.xs))
                    Text(
                        text = "Your wallet will sign one message to create your XMTP inbox — no transaction, " +
                            "no gas, nothing moves. That identity is what lets the OpenFileBot agent judge its " +
                            "replies by what you hold and seat you in the room. It happens once; after that, " +
                            "the room never asks to sign again.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(HavenSpacing.md))
                    OutlinedButton(
                        onClick = { viewModel.joinAgentRoom() },
                        enabled = xmtpStep !is XmtpStepState.Joining,
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(30.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    ) {
                        Text(
                            text = if (xmtpStep is XmtpStepState.Joining) "Waiting for your wallet\u2026" else "Join agent room",
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    (xmtpStep as? XmtpStepState.Error)?.let { error ->
                        Spacer(Modifier.height(HavenSpacing.sm))
                        Text(
                            text = error.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    Spacer(Modifier.height(HavenSpacing.sm))
                    TextButton(onClick = { viewModel.skipXmtp() }) {
                        Text("Skip for now — join later from the Agent tab")
                    }
                    Spacer(Modifier.height(HavenSpacing.md))
                }
                if (xmtpStep is XmtpStepState.Unknown) {
                    // Stored-inbox check still running: it gates navigation
                    // (see the settled check above) but must not be a trap.
                    TextButton(onClick = { viewModel.skipXmtp() }) {
                        Text("Skip for now \u2014 join later from the Agent tab")
                    }
                }
                TextButton(onClick = { viewModel.disconnect() }) {
                    Text("Use a different wallet")
                }
            }

            is OnboardingUiState.Error -> Text(
                text = friendlyConnectError(state.message),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = HavenSpacing.lg),
            )
        }

        if (welcome != null) {
            val action = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            if (welcome.showWallet) {
                Button(
                    onClick = { viewModel.connect() },
                    enabled = welcome.enabled,
                    modifier = action,
                    shape = RoundedCornerShape(50),
                ) {
                    Text("Connect wallet", style = MaterialTheme.typography.titleMedium)
                }
                Spacer(Modifier.height(4.dp))
                TextButton(
                    onClick = { viewModel.connectDevice() },
                    enabled = welcome.enabled,
                    modifier = action,
                ) {
                    Text("Use this device", color = if (welcome.enabled) MaterialTheme.colorScheme.onSurface else Color.Unspecified)
                }
            } else {
                Button(
                    onClick = { viewModel.connectDevice() },
                    enabled = welcome.enabled,
                    modifier = action,
                    shape = RoundedCornerShape(50),
                ) {
                    Text("Use this device", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "External wallet connections aren’t available in this build.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (welcome.enabled) {
                Spacer(Modifier.height(16.dp))
                Explain(
                    question = "Which identity should I use?",
                    body = "If you already hold access tokens, use the wallet that holds them. " +
                        "A new device wallet has a different address. For gated items, you’ll need the right tokens at that address. " +
                        "OpenFileBot can show a deposit QR code when you need it.",
                )
                Spacer(Modifier.height(8.dp))
                Explain(
                    question = "What stays on this phone?",
                    body = "Files are decrypted here. Saved unlocks can survive an app restart, but disconnecting the wallet clears its cached unlocks. " +
                        "You don’t need an email, password or subscription to sign in.",
                )
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}

/**
 * The connecting state: spinner plus, once a pairing URI exists, a fallback path — re-open the
 * wallet chooser or copy the URI — for when the automatic hand-off to a wallet app did not happen
 * (no wallet installed yet, or the user dismissed it).
 */
@Composable
private fun ConnectingStatus(viewModel: OnboardingViewModel) {
    val pairingUri by viewModel.pairingUri.collectAsState()
    val context = LocalContext.current
    var showQr by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = HavenSpacing.lg)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(HavenSpacing.md))
            Text(
                text = "Waiting for your wallet\u2026",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (pairingUri != null) {
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "Tap below to open MetaMask or another wallet on this device, " +
                    "or copy the connection link into any WalletConnect wallet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (showQr) {
                Spacer(Modifier.height(HavenSpacing.sm))
                QrCode(
                    payload = pairingUri!!,
                    contentDescription = "QR code to connect a wallet with WalletConnect",
                )
            }
            Row {
                TextButton(onClick = {
                    try {
                        context.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(pairingUri))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (_: Exception) {
                        // No handler answered: say so instead of a dead tap, and
                        // point at the copy path that always works.
                        android.widget.Toast.makeText(
                            context,
                            "No wallet app could open that link. Copy it into any WalletConnect wallet instead.",
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }) {
                    Text("Open wallet app")
                }
                TextButton(onClick = {
                    val uri = pairingUri ?: return@TextButton
                    val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                        as? android.content.ClipboardManager
                    clipboard?.setPrimaryClip(
                        android.content.ClipData.newPlainText("WalletConnect", uri)
                    )
                    android.widget.Toast.makeText(
                        context,
                        "Connection link copied — paste it into your wallet",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }) {
                    Text("Copy link")
                }
                TextButton(onClick = { showQr = !showQr }) {
                    Text(if (showQr) "Hide QR" else "QR for another device")
                }
            }
        }
        // Always available, pairing link or not: the approval wait can run up to
        // two minutes, and a reader who closed the wallet prompt must be able
        // to bail out immediately instead of watching a spinner expire.
        TextButton(onClick = { viewModel.cancelConnect() }) {
            Text("Cancel connecting")
        }
    }
}

/** OpenFileBot mark scaled from a 150-unit drawing. */
@Composable
private fun OpenFileBotMark(modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val halo = Color(0xFF53537D)
    Canvas(modifier = modifier.size(52.dp)) {
        val unit = size.width / 150f
        val headLeft = 27f * unit
        val headTop = 45f * unit
        val headSize = Size(96f * unit, 82f * unit)
        val corner = CornerRadius(30f * unit, 30f * unit)
        // Halo: wider, dimmer stroke behind the crisp head and antennae.
        drawRoundRect(
            color = halo.copy(alpha = 0.55f),
            topLeft = Offset(headLeft, headTop),
            size = headSize,
            cornerRadius = corner,
            style = Stroke(width = 14f * unit),
        )
        drawLine(
            color = halo.copy(alpha = 0.55f),
            start = Offset(54f * unit, 22f * unit),
            end = Offset(54f * unit, headTop),
            strokeWidth = 8f * unit,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = halo.copy(alpha = 0.55f),
            start = Offset(96f * unit, 22f * unit),
            end = Offset(96f * unit, headTop),
            strokeWidth = 8f * unit,
            cap = StrokeCap.Round,
        )
        // Crisp head and antennae, with the faint inner highlight the web mark carries.
        drawRoundRect(
            color = accent,
            topLeft = Offset(headLeft, headTop),
            size = headSize,
            cornerRadius = corner,
            style = Stroke(width = 12f * unit),
        )
        drawRoundRect(
            color = ink.copy(alpha = 0.22f),
            topLeft = Offset(headLeft, headTop),
            size = headSize,
            cornerRadius = corner,
            style = Stroke(width = 2f * unit),
        )
        drawLine(
            color = accent,
            start = Offset(54f * unit, 23f * unit),
            end = Offset(54f * unit, headTop),
            strokeWidth = 8f * unit,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = accent,
            start = Offset(96f * unit, 23f * unit),
            end = Offset(96f * unit, headTop),
            strokeWidth = 8f * unit,
            cap = StrokeCap.Round,
        )
        drawCircle(ink, radius = 7f * unit, center = Offset(61f * unit, 87f * unit))
        drawCircle(ink, radius = 7f * unit, center = Offset(89f * unit, 87f * unit))
    }
}

@Composable
private fun Assurance(
    icon: ImageVector,
    title: String,
    body: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.xxs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Wallet plumbing failures are not user-facing language.
 *
 * The unconfigured case in particular used to surface build instructions ("set wallet.projectId in
 * local.properties") to whoever happened to be holding the phone. A reader cannot act on that, and a
 * shipped build should never produce it — so it now reads as a fault on our side, which is what it is.
 */
fun friendlyConnectError(message: String): String = when {
    message.contains("AppKitNotInitialized", ignoreCase = true) ||
        message.contains("projectId", ignoreCase = true) ||
        message.contains("aren't available in this build", ignoreCase = true) ->
        "Wallet connections aren't available in this build of OpenFileBot."
    message.contains("NoAddressReturned", ignoreCase = true) ->
        "That wallet didn't return an address. Try another wallet."
    message.contains("InvalidSignatureFormat", ignoreCase = true) ||
        message.contains("invalid signature format", ignoreCase = true) ->
        "The signature came back in a form OpenFileBot couldn't read. Please try again."
    message.contains("ConnectFailed", ignoreCase = true) ||
        message.contains("not connected", ignoreCase = true) ->
        "Your wallet didn't respond. Open the wallet app and approve the connection."
    else -> "Couldn't connect to your wallet. Please try again."
}
