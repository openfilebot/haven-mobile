package haven.mobile.feature.onboarding

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.material3.HorizontalDivider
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

/**
 * Absences, not features. Every line is something a reader has been trained to expect from an app
 * that gates content, and does not have to give up here.
 */
private val NEVER_ASKED_FOR = listOf(
    "An email address",
    "A password",
    "A username",
    "A subscription",
    "Custody of anything you hold",
    "Permission to spend",
)

/**
 * The gate.
 *
 * One job: get a wallet connected, and set expectations before the wallet app takes over. The
 * three assurances are here because the moment of highest anxiety in this product is the first
 * time a wallet asks for a signature — saying "no gas, no transaction, here is what you will
 * see" up front removes the reason to bail out.
 *
 * The hero is the OpenFileBot mark and wordmark from the Juice onboarding design; the
 * assurances below it keep the app's existing left-aligned native structure.
 */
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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = HavenSpacing.xl),
        // Top, not Center: in a scrollable column a Center arrangement can clip
        // the top (hero/title) off-screen on small devices or large fonts,
        // where the content only becomes reachable by scrolling up to a
        // position that does not exist.
        verticalArrangement = Arrangement.Top,
    ) {
        Spacer(Modifier.height(HavenSpacing.xxxl))

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            OpenFileBotMark()
        }

        Spacer(Modifier.height(HavenSpacing.xl))

        Text(
            text = "Meet\nOpenFileBot",
            style = MaterialTheme.typography.displaySmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(HavenSpacing.md))
        Text(
            text = "Connect a wallet to see the content it holds the keys to. Everything is " +
                "decrypted on this device and cached for offline viewing.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        if (identityState.identities.isNotEmpty()) {
            Spacer(Modifier.height(HavenSpacing.lg))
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

        // Status first, then the control — the control keeps the same position in every state so
        // a failed attempt does not move the button out from under the user's thumb.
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

        if (uiState !is OnboardingUiState.Connected) {
            if (!viewModel.isWalletConfigured) {
                Spacer(Modifier.height(HavenSpacing.md))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape = MaterialTheme.shapes.medium)
                        .padding(HavenSpacing.md),
                ) {
                    Text(
                        text = "Wallet connections aren't available in this build of OpenFileBot. " +
                            "If you received this build from someone, ask them for a configured one — " +
                            "building it yourself? Set wallet.projectId (see local.properties.example) and rebuild.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Filled primary: this is the one action the gate exists for,
                // and it should read as such at arm's length.
                Button(
                    onClick = { viewModel.connect() },
                    enabled = uiState !is OnboardingUiState.Connecting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = RoundedCornerShape(30.dp),
                ) {
                    Text(
                        text = if (uiState is OnboardingUiState.Connecting) "Connecting…" else "Connect wallet",
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                Spacer(Modifier.height(HavenSpacing.md))
                Text(
                    text = "MetaMask, Rainbow, Trust, or any WalletConnect v2 wallet. No gas, no transaction — just a signature.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // Device identity (haven-wear style): a key created on this phone,
            // signing unlocks silently — no wallet app needed at all. Gate
            // tokens must be held by its address, shown after it is created.
            Spacer(Modifier.height(HavenSpacing.md))
            OutlinedButton(
                onClick = { viewModel.connectDevice() },
                enabled = uiState !is OnboardingUiState.Connecting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(30.dp),
            ) {
                Text("Use this device — no wallet app", style = MaterialTheme.typography.titleSmall)
            }
            Text(
                text = "Creates a key on this phone that signs unlocks silently. It starts empty — " +
                    "when you tap to open or trade something, we'll show a QR deposit guide and " +
                    "check the network until the right tokens arrive. No deposit is asked for now.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(HavenSpacing.lg))
        HorizontalDivider(
            thickness = HavenSpacing.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Spacer(Modifier.height(HavenSpacing.xl))

        Spacer(Modifier.height(HavenSpacing.xl))

        Assurance(
            icon = Icons.Default.Fingerprint,
            title = "A signature, not a payment",
            body = "OpenFileBot asks your wallet to sign a message proving the address is yours. It costs " +
                "nothing and moves nothing — like signing your name rather than writing a cheque.",
        )
        Assurance(
            icon = Icons.Default.EnhancedEncryption,
            title = "Only your device can open it",
            body = "Content is decrypted here, on this phone. OpenFileBot has no server holding your key " +
                "and no account holding your library.",
        )
        Assurance(
            icon = Icons.Default.CloudOff,
            title = "Works without a signal",
            body = "Anything you have opened stays playable offline until you clear it.",
        )

        Spacer(Modifier.height(HavenSpacing.lg))

        // The web's "what you are never asked for" list, which is the most effective thing on that
        // page: every item is an absence a reader has learned to expect from an app like this.
        Text(
            text = "What OpenFileBot never asks for",
            style = HavenTheme.text.overline,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        NEVER_ASKED_FOR.forEach { item ->
            Row(
                modifier = Modifier.padding(vertical = HavenSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "—",
                    style = HavenTheme.text.mono,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(HavenSpacing.sm))
                Text(
                    text = item,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(HavenSpacing.lg))

        Explain(
            question = "What is a wallet, and do I need one?",
            body = "A wallet is an app that holds a key and signs messages with it. That is all OpenFileBot " +
                "needs it for — it never asks a wallet to spend anything. If you do not have one, the " +
                "connect button lists the ones it works with and where to get them.",
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        Explain(
            question = "Why does a community need me to hold something?",
            body = "It is how membership works without anyone keeping a list of members. What you hold " +
                "lives in your wallet, anyone can verify it, and no company can revoke it. Pass it on " +
                "and you stop being a member, automatically.",
        )

        Spacer(Modifier.height(HavenSpacing.xxxl))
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

/**
 * The OpenFileBot robot mark (Juice onboarding design): a violet rounded head with antennae
 * and two calm eyes, over a softer halo stroke. The web original blurs the halo; Canvas has
 * no blur filter, so a wider low-alpha stroke in the halo colour is the native approximation.
 * Geometry is the 150-unit web mark scaled to the 150dp box.
 */
@Composable
private fun OpenFileBotMark(modifier: Modifier = Modifier) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val halo = Color(0xFF53537D)
    Canvas(modifier = modifier.size(112.dp)) {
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
            .padding(vertical = HavenSpacing.md),
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.size(HavenSpacing.glyph),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(HavenSpacing.md))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(HavenSpacing.xxs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodySmall,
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
