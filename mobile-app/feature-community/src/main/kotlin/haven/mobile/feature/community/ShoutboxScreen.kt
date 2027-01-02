package haven.mobile.feature.community

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.compose.currentBackStackEntryAsState
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.ErrorState
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.label
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.xmtp.CompanionReadiness
import haven.mobile.core.xmtp.HavenFeedCodec
import haven.mobile.core.xmtp.ShoutboxMessage
import haven.mobile.core.xmtp.ShoutboxStatus
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Route string for the shoutbox chat, registered beside [communityRoute]. */
const val SHOUTBOX_ROUTE: String = "shoutbox"

/** Saved-state handoff key: Watch/Library set a draft here ("ask <title>") so the
 *  agent conversation starts from the file in context -- the sender's wallet is
 *  already injected server-side (transport resolves inbox -> wallet), and the
 *  title keys the item lookup in the agent's catalogue. No address origami in chat. */
const val SHOUTBOX_PREFILL_KEY: String = "shoutboxPrefill"

/**
 * The XMTP shoutbox room: a direct-to-room group chat reached from the
 * Community tab. Asking for media here is the point — a `feed` line gets an
 * agent reply judged by this wallet's holdings, rendered below as cards.
 * Locked replies show the media type only, exactly like the feed's locked
 * cards; tapping an unlocked card opens it in Watch.
 */
@Composable
fun ShoutboxScreen(
    navController: NavController,
    viewModel: ShoutboxViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val composer by viewModel.composer.collectAsState()
    val draft = composer.draft
    val pendingEnvelope = composer.envelope
    val pendingAction = remember(pendingEnvelope) { pendingEnvelope?.let(::parseEnvelopeDraft) }
    val shoutboxEntry by navController.currentBackStackEntryAsState()
    val shoutboxHandle = shoutboxEntry?.savedStateHandle
    val prefill by remember(shoutboxHandle) {
        shoutboxHandle?.getStateFlow<String?>(SHOUTBOX_PREFILL_KEY, null) ?: kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    }.collectAsState()
    LaunchedEffect(prefill, shoutboxHandle) {
        val text = prefill?.takeIf { it.isNotBlank() }
        if (text != null) {
            if (text.startsWith(ENVELOPE_PREFIX)) {
                viewModel.stageEnvelope(text)
            } else {
                viewModel.editDraft(text)
            }
            shoutboxHandle?.remove<String?>(SHOUTBOX_PREFILL_KEY)
        }
    }
    val listState = rememberLazyListState()
    val joined = state.status is ShoutboxStatus.Joined

    // Follow new messages only when already at the latest one (reverse layout:
    // index 0 is newest, so there is nowhere further back to scroll). Yanking
    // a reader who scrolled up into history down on every arrival is hostile.
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty() && !listState.canScrollBackward) {
            listState.animateScrollToItem(0)
        }
    }

    Column(modifier = Modifier.fillMaxSize().imePadding()) {
        HavenTopBar(
            title = "OpenFileBot agent",
            // Human subtitle: the raw room URL is a settings-grade detail, not a header.
            // Presence leads once known - an empty-seeming room with no count
            // reads as broken rather than merely quiet.
            subtitle = state.memberCount?.takeIf { it > 0 }?.let { count ->
                "$count in the room · replies judged by what you hold"
            } ?: "Ask for files — replies judged by what you hold",
        )

        CompanionReadinessStrip(
            readiness = state.readiness,
            isPaired = state.isPaired,
        )

        val status = state.status
        when {
            status is ShoutboxStatus.NoWallet -> EmptyState(
                icon = Icons.Default.Groups,
                title = "Connect a wallet",
                body = "The room joins XMTP as your wallet, so replies can be judged by " +
                    "what you actually hold.",
                actionLabel = "Connect a wallet",
                onAction = { navController.navigate("onboarding") },
            )

            status is ShoutboxStatus.Error -> ErrorState(
                title = "Couldn't join the room",
                message = (status as ShoutboxStatus.Error).message,
                onRetry = { viewModel.retry() },
            )

            status is ShoutboxStatus.Idle && !state.identityReady -> EmptyState(
                icon = Icons.Default.Groups,
                title = "Join the agent room",
                body = "Your wallet will sign one message to create your XMTP inbox \u2014 no transaction, " +
                    "no gas. That identity lets the OpenFileBot agent judge replies by what you hold. " +
                    "It happens once; joining the room after that never asks to sign again.",
                actionLabel = "Join with one signature",
                onAction = { viewModel.joinRoom() },
            )

            else -> {
                if (status is ShoutboxStatus.Connecting || status is ShoutboxStatus.WaitingForGroup) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    )
                    Text(
                        text = if (status is ShoutboxStatus.Connecting) {
                            "Joining XMTP as your wallet…"
                        } else {
                            "In the room lobby — waiting for the group to form…"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(
                            horizontal = HavenSpacing.gutter,
                            vertical = HavenSpacing.sm,
                        ),
                    )
                    if (status is ShoutboxStatus.WaitingForGroup) {
                        // Bounded lobby wait: surface an explicit diagnosis once the
                        // deadline passes instead of spinning indefinitely.
                        Text(
                            text = if (state.waitingTimedOut) {
                                "The room didn't respond in time. Check the status strip above, then retry joining."
                            } else {
                                "This usually takes a few seconds. If the room doesn't answer, retry joining."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.waitingTimedOut) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = HavenSpacing.gutter),
                        )
                        TextButton(onClick = { viewModel.retry() }) {
                            Text("Retry joining")
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    state = listState,
                    reverseLayout = true,
                    contentPadding = PaddingValues(
                        start = HavenSpacing.gutter,
                        end = HavenSpacing.gutter,
                        top = HavenSpacing.md,
                        bottom = HavenSpacing.md,
                    ),
                    verticalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
                ) {
                    items(
                        items = state.messages.asReversed(),
                        key = { it.id },
                    ) { message ->
                        MessageBubble(
                            message = message,
                            onOpenItem = { itemId -> navController.navigate("watch/$itemId") },
                        )
                    }
                    if (state.messages.isEmpty() && joined) {
                        item {
                            Text(
                                text = "Say \u201cfeed\u201d to see the catalogue, or \u201cfeed " +
                                    "video\u201d-style asks for what you're looking for. Replies " +
                                    "are judged by your wallet — locked items show their type only.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                if (draft.isEmpty() && pendingEnvelope == null && joined) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                            .padding(horizontal = HavenSpacing.gutter),
                        horizontalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
                    ) {
                        listOf("feed", "feed video", "help").forEach { prompt ->
                            TextButton(
                                enabled = composer.sending == null,
                                onClick = { viewModel.sendPrompt(prompt) },
                            ) {
                                Text(prompt)
                            }
                        }
                    }
                }
                if (pendingAction != null && pendingEnvelope != null) {
                    PendingActionCard(
                        action = pendingAction,
                        enabled = joined && composer.sending == null,
                        sending = composer.sending == RoomSend.Envelope,
                        onConfirm = { viewModel.confirmEnvelope(pendingEnvelope) },
                        onCancel = { viewModel.stageEnvelope(null) },
                    )
                }
                // A failed send stays in the room as one line above the composer;
                // the draft is kept, so sending again retries the same text.
                state.sendError?.takeIf { composer.sending == null }?.let { sendError ->
                    Text(
                        text = sendError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }.padding(
                            horizontal = HavenSpacing.gutter,
                            vertical = HavenSpacing.sm,
                        ),
                    )
                }
                Row(
                    modifier = Modifier.padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = viewModel::editDraft,
                        placeholder = { Text("Message the room") },
                        maxLines = 4,
                        shape = RoundedCornerShape(24.dp),
                        enabled = joined,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = { viewModel.sendDraft() },
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(HavenSpacing.sm))
                    FilledIconButton(
                        onClick = { viewModel.sendDraft() },
                        enabled = joined && draft.isNotBlank() && composer.sending == null,
                        modifier = Modifier.padding(bottom = 4.dp).size(48.dp),
                    ) {
                        if (composer.sending != null) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp).semantics {
                                    contentDescription = "Sending to room"
                                    liveRegion = LiveRegionMode.Polite
                                },
                                strokeWidth = 2.dp,
                            )
                        } else {
                            Icon(Icons.Default.Send, contentDescription = "Send to room")
                        }
                    }
                }
            }
        }
    }
}

private const val ENVELOPE_PREFIX = "HAVEN_ENVELOPE/1 "

private data class EnvelopeDraft(
    val intent: String,
    val title: String,
    val gateSummary: String,
)

private fun parseEnvelopeDraft(raw: String): EnvelopeDraft? {
    if (!raw.startsWith(ENVELOPE_PREFIX)) return null
    val jsonText = raw.removePrefix(ENVELOPE_PREFIX).trim()
    return runCatching {
        val obj = JSONObject(jsonText)
        val intent = obj.optString("intent", "action").replaceFirstChar { it.uppercase() }
        val title = obj.optString("title").ifBlank { "Selected file" }
        val gateType = obj.optInt("gateType", 0)
        val chain = obj.optString("chain").takeIf { it.isNotBlank() }
        val units = obj.optString("requiredUnits").takeIf { it.isNotBlank() }
        val summary = buildString {
            append(if (gateType > 0) "Gate v$gateType" else "Gated item")
            if (chain != null) append(" · $chain")
            if (units != null) append(" · min $units")
        }
        EnvelopeDraft(intent = intent, title = title, gateSummary = summary)
    }.getOrNull()
}

@Composable
private fun CompanionReadinessStrip(
    readiness: CompanionReadiness,
    isPaired: Boolean,
) {
    val (label, isAlert) = when (readiness) {
        is CompanionReadiness.Checking -> "Checking OpenFileBot companion…" to false
        is CompanionReadiness.Live -> {
            val ver = readiness.protocolVersion?.let { "v$it" } ?: "compatible"
            "Live · $ver${if (isPaired) " · paired" else ""}" to false
        }
        is CompanionReadiness.RelayOffline -> "Relay offline — check connection or container relay" to true
        is CompanionReadiness.AgentNotSeen -> "Agent not seen in this room yet" to true
        is CompanionReadiness.VersionMismatch ->
            "Version mismatch (app v${readiness.expected}, agent v${readiness.actual}) — update app or container" to true
        is CompanionReadiness.EnvMismatch ->
            "XMTP environment mismatch (app ${readiness.expected}, agent ${readiness.actual})" to true
    }
    Surface(
        color = if (isAlert) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (isAlert) {
                MaterialTheme.colorScheme.onErrorContainer
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.xs),
        )
    }
}

@Composable
private fun PendingActionCard(
    action: EnvelopeDraft,
    enabled: Boolean,
    sending: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
    ) {
        Column(modifier = Modifier.padding(HavenSpacing.md)) {
            Text(
                text = "${action.intent} request · ${action.title}",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(HavenSpacing.xxs))
            Text(
                text = action.gateSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.height(HavenSpacing.xs))
            Row(horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
                TextButton(onClick = onConfirm, enabled = enabled) {
                    Text("Confirm & send")
                }
                TextButton(onClick = onCancel, enabled = !sending) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(
    message: ShoutboxMessage,
    onOpenItem: (String) -> Unit,
) {
    val mine = message.isMine
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = if (mine) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Column(modifier = Modifier.padding(HavenSpacing.md)) {
                if (!mine) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = message.senderAddress?.shortAddress() ?: "Member",
                            style = HavenTheme.text.monoSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (message.isAgent) {
                            Spacer(Modifier.width(HavenSpacing.xs))
                            Text(
                                text = "AGENT",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    Spacer(Modifier.height(HavenSpacing.xxs))
                }

                val feed = message.feed
                if (feed != null) {
                    FeedReplyLines(lines = feed, onOpenItem = onOpenItem)
                } else {
                    Text(
                        text = message.text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }

                Spacer(Modifier.height(HavenSpacing.xxs))
                Text(
                    text = formatTime(message.sentAtMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.align(if (mine) Alignment.End else Alignment.Start),
                )
            }
        }
    }
}

@Composable
private fun FeedReplyLines(
    lines: List<HavenFeedCodec.FeedLine>,
    onOpenItem: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs)) {
        Text(
            text = if (lines.isEmpty()) "Nothing matches" else "From the catalogue",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        lines.forEach { line ->
            if (line.locked) {
                LockedFeedLine(kind = line.kind, onOpenItem = { onOpenItem(line.id) })
            } else {
                OpenableFeedLine(line = line, onOpenItem = onOpenItem)
            }
        }
    }
}

/** Type-only locked row: no title, owner or action — the facts exist, this row just never receives them. */
@Composable
private fun LockedFeedLine(kind: MediaKind, onOpenItem: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clickable(onClick = onOpenItem)
            .semantics(mergeDescendants = true) {
                contentDescription = "Locked ${kind.label()} — tap to open its locked page"
            },
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(HavenSpacing.xs))
        Text(
            text = "${kind.label()} — Locked",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(HavenSpacing.xs))
        Text(
            text = "Trade",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

@Composable
private fun OpenableFeedLine(
    line: HavenFeedCodec.FeedLine,
    onOpenItem: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpenItem(line.id) }
            .padding(vertical = HavenSpacing.xxs),
    ) {
        Text(
            text = line.title ?: "Untitled",
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = line.kind.label(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            line.owner?.let { owner ->
                Spacer(Modifier.width(HavenSpacing.xs))
                Text(
                    text = owner.shortAddress(),
                    style = HavenTheme.text.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun String.shortAddress(): String =
    if (startsWith("0x") && length > 12) "${take(6)}…${takeLast(4)}" else this

private fun formatTime(ms: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))
