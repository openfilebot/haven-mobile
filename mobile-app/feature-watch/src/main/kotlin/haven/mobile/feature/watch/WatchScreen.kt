package haven.mobile.feature.watch

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.OpenInNew
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.IconButton
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.media3.ui.PlayerView
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.AttestationState
import haven.mobile.core.design.component.CacheStatusChip
import haven.mobile.core.design.component.ConfirmDialog
import haven.mobile.core.design.component.ErrorState
import haven.mobile.core.design.component.Explain
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.MediaKindGlyph
import haven.mobile.core.design.component.byteLabel
import haven.mobile.core.design.component.label
import haven.mobile.core.design.component.summaryLine
import haven.mobile.core.design.component.truncateMiddle
import haven.mobile.core.cache.mirror.BoardComment
import haven.mobile.core.domain.CREATOR_UNVERIFIABLE
import haven.mobile.core.domain.WatchUnavailableNotice
import haven.mobile.core.domain.SIGN_DISCLOSURE_GUARANTEES
import haven.mobile.core.domain.SIGN_DISCLOSURE_SESSION_NOTE
import haven.mobile.core.domain.SIGN_DISCLOSURE_WHY_BODY
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.captionLine
import haven.mobile.core.domain.shareUrl
import haven.mobile.core.domain.gateRequirementLine
import haven.mobile.core.domain.havenChain
import haven.mobile.core.domain.isCreatorVerifiable
import haven.mobile.core.domain.signDisclosureGateLine
import haven.mobile.core.domain.signingWontOpen
import haven.mobile.core.domain.signDisclosureHeadline
import haven.mobile.core.domain.unavailableReturnNotice
import haven.mobile.core.domain.WATCH_UNAVAILABLE_NOTICE_KEY
import haven.mobile.core.domain.artworkFileFor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The viewer.
 *
 * One pipeline (see [WatchViewModel]) stages decrypted content to a file; five renderers read that
 * file. Every one of them is written for a device with little RAM to spare: the player streams from
 * disk, images are downsampled to the screen before decoding, PDF pages are rendered one at a time,
 * and export copies stream-to-stream.
 *
 * Inline kinds start as soon as the item resolves — a user who tapped an item has already expressed
 * intent. `FILE` is the exception: it does not render, it exports, and export is gated behind an
 * explicit action plus a one-time warning (FR-FILE-3). A gated file additionally passes the same
 * signature disclosure as every other kind before anything signs for it.
 */
@Composable
fun WatchScreen(
    navController: NavController,
    itemId: String,
    viewModel: WatchViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val watchContext = LocalContext.current
    val diagnostics by viewModel.diagnostics.collectAsState()
    val chapters by viewModel.chapters.collectAsState()
    val shuffleMode by viewModel.shuffleMode.collectAsState()
    val shuffleNotice by viewModel.shuffleNotice.collectAsState()
    val sleepDeadlineMs by viewModel.sleepDeadlineMs.collectAsState()
    val playbackSpeed by viewModel.playbackSpeed.collectAsState()
    val playQueue by viewModel.playQueue.collectAsState()

    LaunchedEffect(itemId) { viewModel.open(itemId) }

    // The drag lives here, around the whole screen (top bar included), not inside one
    // viewer: inner scrollables consume what they can, so only genuine overscroll at the
    // top reaches the drag — from any viewer kind, from any Compose-drawn chrome. One
    // exception nothing app-side can fix: the video surface is a native view, so drags
    // starting on the picture itself never reach Compose. There the top bar (drag or
    // back button) is the way out.
    DismissableViewer(onCollapse = { navController.popBackStack() }) {
    Column(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        val item = (uiState as? WatchUiState.Ready)?.item
        HavenTopBar(
            title = item?.title ?: "Loading\u2026",
            subtitle = item?.let { media ->
                listOfNotNull(media.kind.label(), media.byteLabel()).joinToString(" \u00b7 ")
            },
            onBack = { navController.popBackStack() },
        )

        when (val state = uiState) {
            WatchUiState.Loading -> ProgressBlock(label = "Opening\u2026")

            WatchUiState.NotFound -> ErrorState(
                title = "This isn't in your library",
                message = "It may have been removed by its community, it belongs to a different " +
                    "wallet than the one you have connected, or you're offline and it isn't on " +
                    "this device yet.",
                onRetry = { viewModel.reopen() },
            )

            is WatchUiState.Ready -> {
                val media = state.item
                val locked = state.content as? ContentState.LockedPremiere
                // Method 4 (gate_type 4): the chunk unlocks collectively when the gate token is
                // pumped to its market-cap target. Sealed v4 stages go through the normal unlock
                // (which checks the live cap before any signature) and show this sheet only while
                // locked; legacy V4 shapes can never decrypt, so they always show it. A
                // feed-locked premiere (see watchBlocked) also lands here: the sheet is the
                // trading surface where a non-holder buys in, and it stages nothing — prepare()
                // below never runs for it.
                val premiereBypassIds by viewModel.premiereBypassIds.collectAsState()
                val pump = media.premiereGate(current = locked?.actual)
                    ?.takeIf {
                        !it.unlockable || locked != null ||
                            (media.feedLocked && media.id !in premiereBypassIds)
                    }
                val walletAddress by viewModel.walletSession.address.collectAsState()
                val enabledChains by viewModel.enabledChains.collectAsState()
                val isDeviceIdentity by viewModel.isDeviceIdentity.collectAsState()

                if (pump != null) {
                    // Collective unlocks land without any tap from this reader (the
                    // crew pumps): re-check on a slow timer while the sheet is up,
                    // so the premiere simply opens here when the target hits.
                    // Cancels with the composition; legacy sheets never auto-check.
                    if (pump.autoRechecks()) {
                        LaunchedEffect(media.id) {
                            while (true) {
                                delay(PREMIERE_RECHECK_INTERVAL_MS)
                                viewModel.recheckPremiere(media)
                            }
                        }
                    }
                    PremiereScreen(
                        media = media,
                        pump = pump,
                        // Always re-checkable now: refresh holdings and run the signed
                        // unlock (prepare bypasses the stale feedLocked verdict).
                        onRetry = { viewModel.recheckPremiere(media) },
                        wallet = viewModel.walletSession,
                        walletAddress = walletAddress,
                        enabledChains = enabledChains,
                        onTraded = { viewModel.onPremiereTraded(media) },
                        isDeviceWallet = isDeviceIdentity,
                        onOpenTradeTab = { navController.openTradeForUnlock(media) },
                    )
                } else {
                    // Every kind prepares: inline kinds stage, gated files stop
                    // at the signature disclosure, ungated files stay Idle for
                    // their explicit save action (see WatchViewModel.prepare).
                    LaunchedEffect(media.id) { viewModel.prepare(media) }

                    // The viewer takes whatever height is left; read-only comments sit
                    // underneath it in their own capped scroll area. Viewers fillMaxSize,
                    // so without the weight the section would be pushed off-screen.
                    Box(modifier = Modifier.weight(1f)) {
                    when (val content = state.content) {
                        is ContentState.NeedsSignature ->
                            SignatureDisclosure(
                                media = media,
                                gateHeld = content.gateHeld,
                                walletAddress = walletAddress,
                                onUnlock = { viewModel.unlock(media) },
                                onCancel = { navController.popBackStack() },
                                onBuyToUnlock = if (media.gate?.tokenAddress?.startsWith("0x") == true) {
                                    ({ navController.openTradeForUnlock(media) })
                                } else null,
                                onAskAgent = { navController.openAgentAbout(media) },
                            )

                        ContentState.Idle ->
                            if (media.kind == MediaKind.FILE) {
                                FileViewer(
                                    media = media,
                                    staged = null,
                                    viewModel = viewModel,
                                    walletAddress = walletAddress,
                                    diagnostics = diagnostics,
                                )
                            } else {
                                ProgressBlock(label = "Preparing\u2026")
                            }

                        is ContentState.Working -> ProgressBlock(
                            label = content.stage.label,
                            progress = content.progress,
                        )

                        // Seekable FEE streaming: the player range-decrypts from the foc
                        // piece while it downloads; there is no staged file yet. When the
                        // verified piece materializes chapters in the background, we pass
                        // any queue tracks that belong to this album and point to a real file
                        // (otherwise ChapterList still seeks the stream directly by startMs).
                        is ContentState.Streaming -> when (media.kind) {
                            MediaKind.AUDIO -> AudioViewer(
                                media = media,
                                file = null,
                                streamUri = content.uri,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                chapters = chapters,
                                playQueue = if (chapters.isNotEmpty()) {
                                    playQueue.filter {
                                        it.albumId == media.id &&
                                            it.filePath.isNotBlank() &&
                                            File(it.filePath).exists()
                                    }
                                } else {
                                    emptyList()
                                },
                                shuffleMode = shuffleMode,
                                shuffleNotice = shuffleNotice,
                                onConsumeShuffleNotice = { viewModel.consumeShuffleNotice() },
                                sleepDeadlineMs = sleepDeadlineMs,
                                onSleepTimerMinutes = { viewModel.onSleepTimerMinutes(it) },
                                playbackSpeed = playbackSpeed,
                                onCyclePlaybackSpeed = {
                                    viewModel.onPlaybackSpeed(nextPlaybackSpeed(playbackSpeed))
                                },
                                onToggleAlbumShuffle = { viewModel.toggleAlbumShuffle() },
                                onGlobalShuffle = { viewModel.startGlobalShuffle() },
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                            )
                            else -> PlayerViewer(
                                media = media,
                                streamUri = content.uri,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                                playbackSpeed = playbackSpeed,
                                onCyclePlaybackSpeed = {
                                    viewModel.onPlaybackSpeed(nextPlaybackSpeed(playbackSpeed))
                                },
                                sleepDeadlineMs = sleepDeadlineMs,
                                onSleepTimerMinutes = { viewModel.onSleepTimerMinutes(it) },
                            )
                        }

                        // Only reachable when the item has no premiere facts to show the sheet with.
                        is ContentState.LockedPremiere -> ErrorState(
                            title = "Not unlocked yet",
                            message = "This premiere opens when its gate token's market cap " +
                                "reaches ${content.required} ETH (now ${content.actual} ETH).",
                            onRetry = { viewModel.retry(media) },
                        )

                        is ContentState.Failed ->
                            if (shouldAutoReturnUnavailable(content)) {
                                val returnNotice = remember(media.id) {
                                    unavailableReturnNotice(media.id, media.title)
                                }
                                UnavailableAutoReturn(
                                    message = content.message,
                                    onRetry = { viewModel.retry(media) },
                                    onReturnNow = {
                                        returnUnavailableToLibrary(navController, returnNotice)
                                    },
                                )
                            } else {
                                // Ordinary token-gated refusal: offer the buy right here
                                // instead of sending the reader hunting for a trade surface.
                                val gateToken = media.gate?.tokenAddress?.takeIf { it.startsWith("0x") }
                                val connectedAddress = walletAddress
                                if (gateToken != null && connectedAddress != null && content.code == "INSUFFICIENT_GATE_BALANCE") {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .verticalScroll(rememberScrollState())
                                            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
                                    ) {
                                        Text(
                                            text = "Gate token required",
                                            style = MaterialTheme.typography.titleMedium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                        )
                                        Spacer(Modifier.height(HavenSpacing.xs))
                                        Text(
                                            text = content.message,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.height(HavenSpacing.md))
                                        OutlinedButton(
                                            onClick = { navController.openTradeForUnlock(media) },
                                            modifier = Modifier.fillMaxWidth().height(HavenSpacing.touchTarget),
                                        ) { Text("Open in Trade tab \u2014 exact amount pre-filled") }
                                        Spacer(Modifier.height(HavenSpacing.md))
                                        TradePanel(
                                            wallet = viewModel.walletSession,
                                            address = connectedAddress,
                                            tokenChain = media.gate?.let { haven.mobile.core.domain.HavenChain.parse(it.chain) },
                                            enabledChains = enabledChains,
                                            tokenAddress = gateToken,
                                            onTraded = { viewModel.onPremiereTraded(media) },
                                        )
                                    }
                                } else ErrorState(
                                    title = "Couldn't open this",
                                    message = content.message,
                                    onRetry = { viewModel.retry(media) },
                                    onSecondary = if (content.code == "WALLET_NOT_CONNECTED") {
                                        ({ viewModel.reconnectWallet(media) })
                                    } else null,
                                    secondaryLabel = "Reconnect wallet",
                                )
                            }

                        is ContentState.Ready -> when (content.presentationKind ?: media.kind) {
                            MediaKind.VIDEO -> PlayerViewer(
                                media = media,
                                file = content.file,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                                playbackSpeed = playbackSpeed,
                                onCyclePlaybackSpeed = {
                                    viewModel.onPlaybackSpeed(nextPlaybackSpeed(playbackSpeed))
                                },
                                sleepDeadlineMs = sleepDeadlineMs,
                                onSleepTimerMinutes = { viewModel.onSleepTimerMinutes(it) },
                            )
                            MediaKind.AUDIO -> AudioViewer(
                                media = media,
                                file = content.file,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                chapters = chapters,
                                playQueue = playQueue,
                                shuffleMode = shuffleMode,
                                shuffleNotice = shuffleNotice,
                                onConsumeShuffleNotice = { viewModel.consumeShuffleNotice() },
                                sleepDeadlineMs = sleepDeadlineMs,
                                onSleepTimerMinutes = { viewModel.onSleepTimerMinutes(it) },
                                playbackSpeed = playbackSpeed,
                                onCyclePlaybackSpeed = {
                                    viewModel.onPlaybackSpeed(nextPlaybackSpeed(playbackSpeed))
                                },
                                onToggleAlbumShuffle = { viewModel.toggleAlbumShuffle() },
                                onGlobalShuffle = { viewModel.startGlobalShuffle() },
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                            )
                            MediaKind.IMAGE -> ImageViewer(
                                media = media,
                                file = content.file,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                            )
                            MediaKind.DOCUMENT -> DocumentViewer(
                                media = media,
                                file = content.file,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                                onToggleFavourite = { viewModel.toggleFavourite(media) },
                                onShare = { shareMedia(watchContext, media) },
                                onLaunchToken = { navController.openAgentLaunch(media) },
                            )
                            MediaKind.FILE -> FileViewer(
                                media = media,
                                staged = content.file,
                                viewModel = viewModel,
                                walletAddress = walletAddress,
                                diagnostics = diagnostics,
                            )
                        }
                    }
                    }
                    // Read-only discussion: only under media that actually opened (staged or
                    // streaming), only where the refresh found comments. Writing discussion is
                    // a later product decision, not an accident of this section.
                    if (state.content is ContentState.Ready || state.content is ContentState.Streaming) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 240.dp)
                                .padding(horizontal = HavenSpacing.gutter)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            CommentsSection(comments = state.comments)
                        }
                    }
                }
            }
        }
    }
    }
}

/** What a comment card says when there is no readable text to show. Pure, so the copy is tested. */
internal fun commentBodyText(comment: BoardComment): String = comment.text ?: when {
    comment.sealed -> "Sealed comment \u2014 this app can't open it."
    comment.hasMedia -> "This comment is only a media attachment, which the app doesn't show."
    else -> "This comment has no text."
}

/** "Reply to 0x1234\u2026abcd" for a comment answering one in the same thread, else null. */
internal fun commentReplyLabel(comment: BoardComment, byKey: Map<String, BoardComment>): String? =
    comment.parentRef?.let { byKey[it] }?.let { parent -> "Reply to ${shortAddress(parent.author)}" }

/**
 * Read-only board comments under the open item.
 *
 * Renders nothing when the last refresh found no comments — most items sit under an empty
 * section the reader never sees. The header counts the comments and says in plain words
 * where they come from and why there is no composer (posting from the app is a later
 * product decision, not a broken control). Replies indent and name the author they
 * answer; sealed bodies and attachments say what they are instead of pretending to
 * be comment text. Capped-height scroll of its own where the caller gives it one:
 * the viewer above keeps its full-screen scroll.
 */
@Composable
internal fun CommentsSection(comments: List<BoardComment>) {
    if (comments.isEmpty()) return
    val byKey = comments.associateBy { it.key }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = HavenSpacing.md),
    ) {
        Text(
            text = if (comments.size == 1) "1 comment" else "${comments.size} comments",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.xxs))
        Text(
            text = "Posted to this item's public board. You can read them here \u2014 " +
                "posting from the app isn't available yet.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        comments.forEach { comment ->
            val replyLabel = commentReplyLabel(comment, byKey)
            val isReply = replyLabel != null
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = if (isReply) 16.dp else 0.dp, bottom = HavenSpacing.sm),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(HavenSpacing.hairline, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(modifier = Modifier.padding(HavenSpacing.md)) {
                    Text(
                        text = shortAddress(comment.author),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (replyLabel != null) {
                        Text(
                            text = replyLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(HavenSpacing.xxs))
                    Text(
                        text = commentBodyText(comment),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (comment.text != null && comment.hasMedia) {
                        Spacer(Modifier.height(HavenSpacing.xxs))
                        Text(
                            text = "Also has a media attachment, which the app doesn't show.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/* ── Video / audio ─────────────────────────────────────────────────────────────────────────── */

/**
 * Video: Media3's stock [PlayerView] playing the staged file through [HavenPlaybackService].
 *
 * A file URI is the cheapest possible source: ExoPlayer memory-maps and seeks it, so scrubbing a
 * two-hour video costs a few hundred KB of buffers. The full 16:9 surface is the video-native
 * controller — its play/pause, seekbar and PiP belong here. Audio does not use this view; it has
 * a purpose-built now-playing screen in [AudioViewer].
 *
 * The player itself lives in the service rather than here, which is what lets audio keep going
 * when the app is backgrounded and gives video somewhere to continue from in picture-in-picture.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun PlayerViewer(
    media: MediaItem,
    file: File? = null,
    streamUri: Uri? = null,
    walletAddress: String? = null,
    diagnostics: List<String> = emptyList(),
    onToggleFavourite: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onLaunchToken: (() -> Unit)? = null,
    playbackSpeed: Float = 1f,
    onCyclePlaybackSpeed: () -> Unit = {},
    sleepDeadlineMs: Long? = null,
    onSleepTimerMinutes: (Int) -> Unit = {},
) {
    val controller by if (streamUri != null) {
        rememberPlaybackController(streamUri = streamUri, playbackSpeed = playbackSpeed)
    } else {
        rememberPlaybackController(
            file = checkNotNull(file) { "PlayerViewer needs a file or a stream URI" },
            playbackSpeed = playbackSpeed,
        )
    }

    // Video floats over whatever the user opens next; audio does not need a window, it just keeps
    // playing through the service.
    EnablePictureInPicture(player = controller, enabled = true)

    // Popping the viewer leaves the service player untouched, so playback continues
    // behind the mini bar. Swipe-down-to-collapse lives one level up in DismissableViewer,
    // around the whole screen, so every viewer kind shares one gesture.
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md)
                .aspectRatio(16f / 9f),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
        ) {
            val player = controller
            if (player == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            useController = true
                            controllerShowTimeoutMs = 3_000
                            setShowNextButton(false)
                            setShowPreviousButton(false)
                        }
                    },
                    // A MediaController *is* a Player, so the view is indifferent to the fact that the
                    // real player is in another process. Set in `update` because the controller
                    // arrives asynchronously, after the view has been created.
                    update = { view -> view.player = player },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        // Speed + sleep chips: the stock controller has no speed control, and
        // long-form video is where 1.25x/1.5x earns its keep. Sleep shares the
        // audio deadline - expiry pauses the service player either way.
        val sleepRemaining = sleepDeadlineMs?.let {
            sleepRemainingMinutes(it, System.currentTimeMillis())
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HavenSpacing.gutter),
            horizontalArrangement = Arrangement.Center,
        ) {
            TextButton(onClick = onCyclePlaybackSpeed) {
                Text(
                    text = "Speed: ${formatPlaybackSpeed(playbackSpeed)}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            TextButton(
                onClick = {
                    onSleepTimerMinutes(
                        nextSleepMinutes(sleepRemaining?.let(::sleepPresetForRemaining) ?: 0),
                    )
                },
            ) {
                Text(
                    text = if (sleepRemaining == null) "Sleep: off" else "Sleep: ${sleepRemaining}m left",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        MediaMeta(
            media = media,
            walletAddress = walletAddress,
            onToggleFavourite = onToggleFavourite,
            onShare = onShare,
            onLaunchToken = onLaunchToken,
        )
    }
}

/**
 * Audio's own viewer: a designed now-playing surface plus the album/shuffle tools and the
 * chapter track list. Playback still lives entirely in [HavenPlaybackService]; this connects a
 * [MediaController][androidx.media3.session.MediaController] to it (one owner), steers it, and
 * renders [AudioPlayerScreen] instead of cramming the stock video controller into a short strip.
 *
 * A shuffle/album queue, when present, replaces the single item so previous/next skip between
 * clipped chapter tracks rather than rewinding one long file.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun AudioViewer(
    media: MediaItem,
    file: File? = null,
    streamUri: Uri? = null,
    walletAddress: String? = null,
    diagnostics: List<String> = emptyList(),
    chapters: List<AudioChapter> = emptyList(),
    playQueue: List<QueueTrack> = emptyList(),
    shuffleMode: WatchViewModel.ShuffleMode = WatchViewModel.ShuffleMode.OFF,
    shuffleNotice: String? = null,
    onConsumeShuffleNotice: () -> Unit = {},
    sleepDeadlineMs: Long? = null,
    onSleepTimerMinutes: (Int) -> Unit = {},
    playbackSpeed: Float = 1f,
    onCyclePlaybackSpeed: () -> Unit = {},
    onToggleAlbumShuffle: () -> Unit = {},
    onGlobalShuffle: () -> Unit = {},
    onToggleFavourite: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onLaunchToken: (() -> Unit)? = null,
) {
    val useQueue = playQueue.isNotEmpty()
    val context = LocalContext.current
    val artworkFile = remember(media.id) { artworkFileFor(context.cacheDir, media.id) }
    val controller by rememberPlaybackController(
        file = file,
        queue = playQueue,
        streamUri = streamUri,
        playbackSpeed = playbackSpeed,
        mediaId = media.id,
        mediaTitle = media.title,
        albumTitle = media.title,
        artworkFile = artworkFile,
    )

    // Reconnecting to the service must never restart the album. `ensurePlayQueue` compares the
    // player's *actual* timeline to the desired queue: on a cold start it differs and the clipped
    // tracks are installed, but after a collapse/expand the service still holds the same queue, so
    // this is a no-op and the current track and position survive. Driving it from the player state
    // (which lives in the service) rather than a composition-local "already applied" flag is what
    // makes it survive the viewer being popped and rebuilt.
    LaunchedEffect(controller, playQueue) {
        val c = controller ?: return@LaunchedEffect
        if (useQueue) {
            ensurePlayQueue(
                controller = c,
                queue = playQueue,
                artworkFileForId = { id -> artworkFileFor(context.cacheDir, id) },
            )
        }
    }

    val progress = rememberPlaybackProgress(controller)
    val isPlaying = rememberIsPlaying(controller)
    val wave = remember(media.id) { waveformBuckets(media.id) }
    val currentChapter = controller?.let { c ->
        playQueue.getOrNull(c.currentMediaItemIndex)?.chapterIndex?.takeIf { it >= 0 }
    } ?: chapterIndexAt(chapters, progress.positionMs)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        AudioPlayerScreen(
            media = media,
            controller = controller,
            progress = progress,
            isPlaying = isPlaying,
            isBuffering = progress.isBuffering,
            wave = wave,
            artworkFile = artworkFile,
            onSeek = { ms -> controller?.seekTo(ms) },
            onSkipPrevious = {
                controller?.let { c ->
                    if (useQueue && c.hasPreviousMediaItem()) c.seekToPreviousMediaItem()
                    else c.seekTo(0L)
                }
            },
            onSkipNext = {
                controller?.let { c ->
                    if (useQueue && c.hasNextMediaItem()) c.seekToNextMediaItem()
                }
            },
            sleepDeadlineMs = sleepDeadlineMs,
            onSleepTimerMinutes = onSleepTimerMinutes,
            playbackSpeed = playbackSpeed,
            onCyclePlaybackSpeed = onCyclePlaybackSpeed,
        )

        // Controls and the track list lead. Provenance/diagnostics are reference material, so they
        // sit at the very bottom — a listener should never have to scroll past them to reach the
        // tracks, which was the whole complaint about the old oversized header.
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = HavenSpacing.gutter)) {
            OutlinedButton(onClick = onToggleAlbumShuffle) {
                Text(if (shuffleMode == WatchViewModel.ShuffleMode.ALBUM) "Album shuffle: on" else "Shuffle album")
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            OutlinedButton(onClick = onGlobalShuffle) {
                Text(if (shuffleMode == WatchViewModel.ShuffleMode.GLOBAL) "Global shuffle: on" else "Shuffle all")
            }
            if (shuffleMode == WatchViewModel.ShuffleMode.GLOBAL) {
                Spacer(Modifier.width(HavenSpacing.sm))
                Text(
                    text = "${playQueue.size} tracks",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        // Why a shuffle tap didn't start (empty on-device library): stated
        // where the button lives, then dismissed - success never shows this.
        shuffleNotice?.let { notice ->
            LaunchedEffect(notice) {
                delay(6_000)
                onConsumeShuffleNotice()
            }
            Text(
                text = notice,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.xs),
            )
        }
        if (chapters.isNotEmpty()) {
            ChapterList(
                chapters = chapters,
                currentIndex = currentChapter,
                onSeek = { index, startMs ->
                    val queueIndex = playQueue.indexOfFirst {
                        it.albumId == media.id && it.chapterIndex == index
                    }
                    if (useQueue && queueIndex >= 0) controller?.seekTo(queueIndex, 0L)
                    else controller?.seekTo(startMs)
                },
            )
        }

        MediaMeta(
            media = media,
            walletAddress = walletAddress,
            onToggleFavourite = onToggleFavourite,
            onShare = onShare,
            onLaunchToken = onLaunchToken,
        )
    }
}

/**
 * Track list for a merged single-file album, from the file's own ID3 chapters. A plain
 * `Column`, not lazy: albums hold a handful of tracks, and this lives inside the viewer's
 * scroll — a nested lazy list would fight it for gestures. Tapping a row seeks the
 * service player, so the list steers the same playback the mini bar mirrors.
 *
 * Rows emit `(index, startMs)` so callers with a clipped play queue can match by
 * `chapterIndex` rather than `startMs` (duplicate `startMs` values won't collide).
 */
@Composable
internal fun ChapterList(
    chapters: List<AudioChapter>,
    currentIndex: Int,
    onSeek: (index: Int, startMs: Long) -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Tracks",
    showHeader: Boolean = true,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter),
    ) {
        if (showHeader) {
            Spacer(Modifier.height(HavenSpacing.md))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(HavenSpacing.xs))
        }
        chapters.forEachIndexed { index, chapter ->
            val current = index == currentIndex
            val trackNum = chapter.trackNumber ?: (index + 1)
            val durationMs = chapter.endMs?.takeIf { it > chapter.startMs }?.let { it - chapter.startMs }
                ?: chapters.getOrNull(index + 1)?.startMs?.takeIf { it > chapter.startMs }?.let { it - chapter.startMs }
            val trailingTime = if (durationMs != null) {
                formatPlaybackTime(durationMs)
            } else {
                formatPlaybackTime(chapter.startMs)
            }

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.small)
                    .clickable { onSeek(index, chapter.startMs) },
                shape = MaterialTheme.shapes.small,
                color = if (current) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                } else {
                    androidx.compose.ui.graphics.Color.Transparent
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = HavenSpacing.sm, vertical = HavenSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = trackNum.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (current) FontWeight.Bold else null,
                        color = if (current) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.width(24.dp),
                    )
                    Spacer(Modifier.width(HavenSpacing.xs))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = chapter.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (current) FontWeight.SemiBold else null,
                            color = if (current) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val artist = chapter.artist?.takeIf { it.isNotBlank() }
                        if (artist != null) {
                            Text(
                                text = artist,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.width(HavenSpacing.sm))
                    Text(
                        text = trailingTime,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (current) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
            }
            if (index < chapters.lastIndex && !current && index + 1 != currentIndex) {
                HorizontalDivider(
                    thickness = HavenSpacing.hairline,
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = HavenSpacing.sm),
                )
            }
        }
        if (showHeader) {
            Spacer(Modifier.height(HavenSpacing.md))
        }
    }
}

/* ── Image ─────────────────────────────────────────────────────────────────────────────────── */

/**
 * Decoded from the staged file, downsampled to the screen.
 *
 * The two-pass `inJustDecodeBounds` + `inSampleSize` dance is the whole point: a 6000×4000 photo is
 * 96MB as ARGB_8888 and will OOM a low-end device outright, but at `inSampleSize=4` it is 6MB and
 * still sharper than the display can show.
 */
@Composable
private fun ImageViewer(
    media: MediaItem,
    file: File,
    walletAddress: String? = null,
    diagnostics: List<String> = emptyList(),
    onToggleFavourite: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onLaunchToken: (() -> Unit)? = null,
) {
    // Window width, not screen width: identical fullscreen, correct in split-screen.
    val targetWidthPx = LocalWindowInfo.current.containerSize.width

    // decodeDownsampled returns null for both "not done" and "failed" - without
    // a separate flag a corrupt/unsupported image spins forever. Same pattern
    // as PdfPage: only a completed-but-null attempt counts as failed.
    var decodeFailed by remember(file.absolutePath, targetWidthPx) { mutableStateOf(false) }
    var retryTick by remember(file.absolutePath, targetWidthPx) { mutableIntStateOf(0) }
    val bitmap by produceState<Bitmap?>(initialValue = null, file.absolutePath, targetWidthPx, retryTick) {
        val decoded = withContext(Dispatchers.Default) { decodeDownsampled(file, targetWidthPx) }
        decodeFailed = decoded == null
        value = decoded
    }

    // Pinch/pan zoom (double-tap toggles reset/centred 2.5x): a crop of the
    // already-screen-width bitmap, not a re-decode - no extra memory. The
    // card clips overflow; unzoomed single-finger scroll is untouched.
    val zoom = remember(file.absolutePath) { ZoomHolder() }
    val transformableState = rememberTransformableState { zoomChange: Float, panChange: Offset, _: Float ->
        zoom.onTransform(zoomChange, panChange.x, panChange.y)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            val decoded = bitmap
            if (decoded == null && decodeFailed) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Couldn't display this image",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                decodeFailed = false
                                retryTick++
                            },
                        ) {
                            Text("Try again")
                        }
                    }
                }
            } else if (decoded == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(4f / 3f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp))
                }
            } else {
                Image(
                    bitmap = decoded.asImageBitmap(),
                    contentDescription = media.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .graphicsLayer {
                            scaleX = zoom.scale
                            scaleY = zoom.scale
                            translationX = zoom.offsetX
                            translationY = zoom.offsetY
                        }
                        .transformable(transformableState)
                        .onSizeChanged {
                            zoom.viewWidthPx = it.width.toFloat()
                            zoom.viewHeightPx = it.height.toFloat()
                        }
                        .pointerInput(file.absolutePath) {
                            detectTapGestures(onDoubleTap = { zoom.toggleDoubleTap() })
                        },
                )
            }
        }
        MediaMeta(
            media = media,
            walletAddress = walletAddress,
            onToggleFavourite = onToggleFavourite,
            onShare = onShare,
            onLaunchToken = onLaunchToken,
        )
    }
}

/** Two-pass decode: measure, pick a power-of-two sample size, then decode at that size. */
internal fun decodeDownsampled(file: File, targetWidthPx: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0) return null

    var sampleSize = 1
    while (bounds.outWidth / (sampleSize * 2) >= targetWidthPx) {
        sampleSize *= 2
    }

    val options = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        // Photos are opaque; RGB_565 halves the footprint again for the common case.
        inPreferredConfig = if (bounds.outMimeType == "image/png") {
            Bitmap.Config.ARGB_8888
        } else {
            Bitmap.Config.RGB_565
        }
    }
    return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
}

/* ── Document ──────────────────────────────────────────────────────────────────────────────── */

/**
 * Pages rendered on demand from the staged file, then released.
 *
 * `PdfRenderer` permits one open page at a time, so rendering is serialised through each page's own
 * `produceState`. Scrolling past a page lets its bitmap go, which is what keeps a long document flat
 * in memory instead of linear in page count.
 */
@Composable
internal fun DocumentViewer(
    media: MediaItem,
    file: File,
    walletAddress: String? = null,
    diagnostics: List<String> = emptyList(),
    onToggleFavourite: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    onLaunchToken: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val pageWidthPx = remember(windowWidthPx, density) {
        (windowWidthPx - with(density) { (HavenSpacing.gutter * 2).roundToPx() })
            .coerceAtLeast(MIN_PAGE_WIDTH_PX)
    }

    val document = remember(file.absolutePath) { PdfDocument.open(file) }
    DisposableEffect(document) {
        onDispose { document.getOrNull()?.close() }
    }

    val opened = document.getOrNull()
    if (opened == null) {
        ErrorState(
            title = "Couldn't open this document",
            message = "This document couldn't be opened as a PDF. It may be corrupt, or not a PDF at all.",
        )
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = HavenSpacing.gutter,
            end = HavenSpacing.gutter,
            top = HavenSpacing.md,
            bottom = HavenSpacing.xxl,
        ),
        verticalArrangement = Arrangement.spacedBy(HavenSpacing.md),
    ) {
        item {
                MediaMeta(
                    media = media,
                    inset = false,
                    walletAddress = walletAddress,
                    onToggleFavourite = onToggleFavourite,
                    onShare = onShare,
                    onLaunchToken = onLaunchToken,
                )
            }

        items(count = opened.pageCount, key = { index -> "page-$index" }) { index ->
            PdfPage(
                document = opened,
                index = index,
                widthPx = pageWidthPx,
                totalPages = opened.pageCount,
            )
        }
    }
}

@Composable
private fun PdfPage(
    document: PdfDocument,
    index: Int,
    widthPx: Int,
    totalPages: Int,
) {
    // renderPage returns null for both "not ready" and "failed" - without a
    // separate flag a failed page spins forever, indistinguishable from a slow
    // render. renderFailed is set only when an attempt completes with null,
    // and retryTick re-runs the producer.
    var renderFailed by remember(index, widthPx) { mutableStateOf(false) }
    var retryTick by remember(index, widthPx) { mutableIntStateOf(0) }
    val page by produceState<Bitmap?>(initialValue = null, index, widthPx, retryTick) {
        val rendered = withContext(Dispatchers.Default) { document.renderPage(index, widthPx) }
        renderFailed = rendered == null
        value = rendered
    }

    // Pinch/pan zoom (double-tap toggles reset/centred), same crop-not-re-render
    // trick as the image viewer: scaling the rendered page bitmap costs no
    // extra memory, where re-rendering at a larger width would multiply it.
    val zoom = remember(index, widthPx) { ZoomHolder() }
    val transformableState = rememberTransformableState { zoomChange: Float, panChange: Offset, _: Float ->
        zoom.onTransform(zoomChange, panChange.x, panChange.y)
    }

    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val rendered = page
        if (rendered == null && renderFailed) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(PAGE_PLACEHOLDER_ASPECT),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Couldn't render page ${index + 1}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(
                        onClick = {
                            renderFailed = false
                            retryTick++
                        },
                    ) {
                        Text("Try again")
                    }
                }
            }
        } else if (rendered == null) {
            // Placeholder keeps the scroll position stable while the page is rasterising.
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(PAGE_PLACEHOLDER_ASPECT),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp))
            }
        } else {
            Image(
                bitmap = rendered.asImageBitmap(),
                contentDescription = "Page ${index + 1} of $totalPages",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.extraSmall)
                    .graphicsLayer {
                        scaleX = zoom.scale
                        scaleY = zoom.scale
                        translationX = zoom.offsetX
                        translationY = zoom.offsetY
                    }
                    .transformable(transformableState)
                    .onSizeChanged {
                        zoom.viewWidthPx = it.width.toFloat()
                        zoom.viewHeightPx = it.height.toFloat()
                    }
                    .pointerInput(index, widthPx) {
                        detectTapGestures(onDoubleTap = { zoom.toggleDoubleTap() })
                    },
            )
        }
    }
}

/* ── Generic file ──────────────────────────────────────────────────────────────────────────── */

/**
 * Save-to-device and Open-with (FR-FILE-1..4): an explicit action, a one-time warning, and a hard
 * block when the item's integrity check did not hold.
 */
@Composable
internal fun FileViewer(
    media: MediaItem,
    staged: File?,
    viewModel: WatchViewModel,
    walletAddress: String? = null,
    diagnostics: List<String> = emptyList(),
) {
    val context = LocalContext.current
    var showWarning by rememberSaveable { mutableStateOf(false) }
    var savedUri by rememberSaveable { mutableStateOf<String?>(null) }
    var status by rememberSaveable { mutableStateOf<String?>(null) }

    val exportable = media.isExportable()
    val mimeType = media.mimeType ?: FALLBACK_MIME

    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(mimeType),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        status = "Saving\u2026"
        viewModel.exportTo(media, uri, context.contentResolver) { result ->
            status = if (result.isSuccess) {
                savedUri = uri.toString()
                // Persist the grant so "Open with…" still works after process death.
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                }
                "Saved to device"
            } else {
                "Couldn't save this file. Try again, or choose a different location."
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = HavenSpacing.gutter),
    ) {
        Spacer(Modifier.height(HavenSpacing.lg))
        Row(verticalAlignment = Alignment.CenterVertically) {
            MediaKindGlyph(kind = media.kind, size = 48.dp)
            Spacer(Modifier.width(HavenSpacing.md))
            Column {
                Text(
                    text = media.filenameHint ?: media.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = listOfNotNull(media.byteLabel(), media.mimeType).joinToString(" \u00b7 "),
                    style = HavenTheme.text.monoSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(HavenSpacing.lg))
        Text(
            text = "OpenFileBot can't display this type inline. Saving decrypts it to a location you " +
                "choose, where other apps can read it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(HavenSpacing.lg))
        Button(
            onClick = {
                val seen = context
                    .getSharedPreferences(FILE_PREFS, android.content.Context.MODE_PRIVATE)
                    .getBoolean(KEY_WARNING_SEEN, false)
                if (seen) {
                    createDocument.launch(media.filenameHint ?: media.title)
                } else {
                    showWarning = true
                }
            },
            enabled = exportable,
            modifier = Modifier
                .fillMaxWidth()
                .height(HavenSpacing.touchTarget),
        ) {
            Icon(Icons.Default.FileDownload, contentDescription = null)
            Spacer(Modifier.width(HavenSpacing.sm))
            Text(if (staged != null) "Save to device" else "Unlock and save")
        }

        Spacer(Modifier.height(HavenSpacing.sm))
        OutlinedButton(
            onClick = {
                val uri = savedUri?.let(Uri::parse) ?: return@OutlinedButton
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, mimeType)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                runCatching { context.startActivity(Intent.createChooser(view, "Open with\u2026")) }
                    .onFailure {
                        status = "No app on this device can open ${media.fileExtension ?: "this file"}"
                    }
            },
            enabled = savedUri != null,
            modifier = Modifier
                .fillMaxWidth()
                .height(HavenSpacing.touchTarget),
        ) {
            Icon(Icons.Default.OpenInNew, contentDescription = null)
            Spacer(Modifier.width(HavenSpacing.sm))
            Text("Open with\u2026")
        }

        if (!exportable) {
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "This file can't be saved to your device — its content check didn't pass " +
                    "in OpenFileBot, so it stays protected inside the app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        status?.let { message ->
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.height(HavenSpacing.lg))
        MediaMeta(
            media = media,
            inset = false,
            walletAddress = walletAddress,
            onToggleFavourite = { viewModel.toggleFavourite(media) },
            onShare = { shareMedia(context, media) },
        )
    }

    if (showWarning) {
        ConfirmDialog(
            title = "Save this file?",
            body = "Once saved, the decrypted file is readable by any app on this phone and is no " +
                "longer covered by OpenFileBot's cache wipe. This warning is only shown once.",
            confirmLabel = "Save anyway",
            onConfirm = {
                context.getSharedPreferences(FILE_PREFS, android.content.Context.MODE_PRIVATE)
                    .edit { putBoolean(KEY_WARNING_SEEN, true) }
                showWarning = false
                createDocument.launch(media.filenameHint ?: media.title)
            },
            onDismiss = { showWarning = false },
        )
    }
}

/* ── Shared bits ───────────────────────────────────────────────────────────────────────────── */

/**
 * Description, residency, and — behind a disclosure — the storage identifier.
 *
 * The identifier used to sit in the open under every title. It is the right thing to have when
 * comparing against a storage provider and the wrong thing to lead with: a reader cannot act on a
 * hash, and printing one under everything makes an archive look like a console. It stays reachable in
 * one tap for the rare moment somebody needs it.
 */
/**
 * Hands the item's dapp link (`/watch?v=<entityKey>`, see [shareUrl]) to the system
 * share sheet. A cancelled chooser is not an error worth surfacing.
 */
internal fun shareMedia(context: android.content.Context, media: MediaItem) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, media.shareUrl())
    }
    runCatching {
        context.startActivity(Intent.createChooser(send, "Share"))
    }
}

@Composable
internal fun MediaMeta(
    media: MediaItem,
    inset: Boolean = true,
    walletAddress: String? = null,
    attestation: AttestationState? = null,
    onToggleFavourite: (() -> Unit)? = null,
    onShare: (() -> Unit)? = null,
    /** "Launch a token for this file" — hands the agent a structured launch intent. */
    onLaunchToken: (() -> Unit)? = null,
    /** False when the caller already shows provenance above (feed details sheet). */
    showProvenance: Boolean = true,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (inset) HavenSpacing.gutter else 0.dp),
    ) {
        // Copied to a local: `description` is a val in another module, so Kotlin will not smart-cast
        // it after the null check.
        val description = media.description
        if (!description.isNullOrBlank()) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(HavenSpacing.md))
        }
        HorizontalDivider(
            thickness = HavenSpacing.hairline,
            color = MaterialTheme.colorScheme.outlineVariant,
        )
        Spacer(Modifier.height(HavenSpacing.md))
        // Library wording, one vocabulary everywhere: provenance first, shade second.
        // Skipped when the sheet header already said it (feed details): the
        // same line twice in one scroll is the layering this pass removes.
        if (showProvenance) {
            Text(
                text = media.captionLine(walletAddress),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // Attestation verdict (migrated from the retired Feed tab's badges):
        // shown in full here in Details; the feed meta shows only decisive states.
        attestation?.let { verdict ->
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = when (verdict) {
                    AttestationState.VERIFIED -> "Attestation verified by the canister"
                    AttestationState.FAILED -> "Attestation failed \u2014 treat this item with caution"
                    AttestationState.UNVERIFIED -> "No attestation on this item"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (verdict == AttestationState.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (!media.isCreatorVerifiable()) {
            Spacer(Modifier.height(HavenSpacing.xs))
            Text(
                text = CREATOR_UNVERIFIABLE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(HavenSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CacheStatusChip(status = media.contentCacheStatus, compact = true)
            Spacer(Modifier.width(HavenSpacing.md))
            Text(
                text = media.summaryLine(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // The two reader actions on this item: heart it (kept on this device) and
            // share it (the dapp watch link for its Arkiv entity). Both live here so
            // every viewer kind gets them from the one shared block.
            if (onToggleFavourite != null || onShare != null) {
                Spacer(Modifier.weight(1f))
                if (onToggleFavourite != null) {
                    IconButton(onClick = onToggleFavourite) {
                        Icon(
                            imageVector = if (media.isFavourite) {
                                Icons.Filled.Favorite
                            } else {
                                Icons.Outlined.FavoriteBorder
                            },
                            contentDescription = if (media.isFavourite) {
                                "Remove from favourites"
                            } else {
                                "Favourite"
                            },
                            tint = if (media.isFavourite) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                if (onShare != null) {
                    IconButton(onClick = onShare) {
                        Icon(
                            imageVector = Icons.Filled.Share,
                            contentDescription = "Share",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (onLaunchToken != null) {
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedButton(
                onClick = onLaunchToken,
                modifier = Modifier.fillMaxWidth().height(HavenSpacing.touchTarget),
            ) {
                Text("Launch a token for this file via the agent")
            }
        }
        Spacer(Modifier.height(HavenSpacing.lg))
    }
}

/** Determinate when the size is known, indeterminate when it is not. */
@Composable
private fun ProgressBlock(label: String, progress: Float? = null) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(HavenSpacing.xl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (progress == null) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
        } else {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
        Spacer(Modifier.height(HavenSpacing.md))
        Text(
            text = if (progress == null) label else "$label ${(progress * 100).toInt()}%",
            style = HavenTheme.text.mono,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Return an unavailable item to the library, identifying the row for the
 * library to suppress. The library owns the hide decision; this only delivers
 * the evidence for it, then prefers the existing library destination.
 */
private fun returnUnavailableToLibrary(
    navController: NavController,
    notice: WatchUnavailableNotice,
) {
    // Deliver the evidence to the library destination itself, even when the
    // viewer was opened from another tab. Otherwise a community-launched open
    // would leave the notice on a popped entry and the library would never act.
    val recipient = runCatching { navController.getBackStackEntry("library") }.getOrNull()
        ?: navController.previousBackStackEntry
    recipient?.savedStateHandle?.set(
        WATCH_UNAVAILABLE_NOTICE_KEY,
        notice,
    )
    if (navController.popBackStack("library", inclusive = false)) return
    navController.popBackStack()
}

/**
 * An unavailable notice rather than a dead-end modal. It explains the failure
 * once and gives the reader manual controls; it never navigates away on a
 * timer, so the message stays until the reader is done with it.
 */
@Composable
private fun UnavailableAutoReturn(
    message: String,
    onRetry: () -> Unit,
    onReturnNow: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = HavenSpacing.xl, vertical = HavenSpacing.xxl),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = Icons.Default.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(HavenSpacing.md))
        Text(
            text = "Not available right now",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = "Going back will hide this item in your library.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(HavenSpacing.xl))
        Button(
            onClick = onReturnNow,
            modifier = Modifier
                .fillMaxWidth()
                .height(HavenSpacing.touchTarget),
        ) {
            Text("Back to library now")
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        OutlinedButton(
            onClick = onRetry,
            modifier = Modifier
                .fillMaxWidth()
                .height(HavenSpacing.touchTarget),
        ) {
            Text("Try again")
        }
    }
}

/**
 * "I want in" from Watch: hand the Trade tab the gate token, the exact base
 * units required to hold (gate_threshold as stored), and the gate kind, so it
 * can show the shortfall and pre-fill the ETH cost of buying exactly that.
 * Gate kinds: 1 per-file (1 NFT/token = that file), 3 per-epoch (dataDAO —
 * one signature per epoch), 4 per-marketcap premiere (drip — unlocks for
 * everyone only when the cap target is reached).
 */
internal fun NavController.openAgentAbout(media: MediaItem) {
    navigate(haven.mobile.feature.community.SHOUTBOX_ROUTE) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    runCatching { getBackStackEntry(haven.mobile.feature.community.SHOUTBOX_ROUTE) }.getOrNull()
        ?.savedStateHandle?.set(haven.mobile.feature.community.SHOUTBOX_PREFILL_KEY, "ask ${media.title}")
}

internal fun NavController.openAgentLaunch(media: MediaItem) {
    val envelope = org.json.JSONObject().apply {
        put("v", 1)
        put("intent", "launch")
        put("itemId", media.id)
        put("title", media.title)
        val gateType = when (val meta = media.encryptionMetadata ?: media.cidEncryptionMetadata) {
            is haven.mobile.core.domain.GateMetadata.Sealed -> meta.version.toInt()
            is haven.mobile.core.domain.GateMetadata.V1 -> 1
            is haven.mobile.core.domain.GateMetadata.V3 -> 3
            is haven.mobile.core.domain.GateMetadata.V4 -> 4
            else -> 3 // dataDAO epoch default for a newly gated acquired file
        }
        put("gateType", gateType)
        media.gate?.tokenAddress?.takeIf { it.startsWith("0x") }?.let { put("gateToken", it) }
        media.gate?.chain?.takeIf { it.isNotBlank() }?.let { put("chain", it) }
        media.gate?.threshold?.let { put("requiredUnits", it.toLong().coerceAtLeast(0).toString()) }
    }.toString()
    navigate(haven.mobile.feature.community.SHOUTBOX_ROUTE) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    runCatching { getBackStackEntry(haven.mobile.feature.community.SHOUTBOX_ROUTE) }.getOrNull()
        ?.savedStateHandle?.set(
            haven.mobile.feature.community.SHOUTBOX_PREFILL_KEY,
            "HAVEN_ENVELOPE/1 $envelope",
        )
}

internal fun NavController.openTradeForUnlock(media: MediaItem) {
    val gate = media.gate ?: return
    val token = gate.tokenAddress.trim().takeIf { it.startsWith("0x") } ?: return
    val gateType = when (val meta = media.encryptionMetadata ?: media.cidEncryptionMetadata) {
        is haven.mobile.core.domain.GateMetadata.Sealed -> meta.version.toInt()
        is haven.mobile.core.domain.GateMetadata.V1 -> 1
        is haven.mobile.core.domain.GateMetadata.V3 -> 3
        is haven.mobile.core.domain.GateMetadata.V4 -> 4
        else -> (media.encryptionMetadata as? haven.mobile.core.domain.GateMetadata.Sealed)?.version?.toInt()
    }
    navigate(TRADE_ROUTE) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
    runCatching { getBackStackEntry(TRADE_ROUTE) }.getOrNull()?.savedStateHandle?.apply {
        set(TRADE_PRESELECT_TOKEN_KEY, token)
        set(TRADE_PRESELECT_CHAIN_KEY, gate.havenChain()?.name)
        set(TRADE_PRESELECT_REQUIRED_KEY, gate.threshold.toLong().coerceAtLeast(0).toString())
        set(TRADE_PRESELECT_TITLE_KEY, media.title)
        set(TRADE_PRESELECT_GATE_TYPE_KEY, gateType)
        set(TRADE_PRESELECT_STANDARD_KEY, gate.tokenStandard.name)
        set(TRADE_PRESELECT_ITEM_KEY, media.id)
    }
}

/**
 * Pre-disclosure before the first wallet signature for an item.
 *
 * The signature prompt is the scariest moment in the app — a cold wallet popup
 * with no context teaches blind-signing. So this keeps the item the reader
 * tapped in view (title, who may open it, what it is), states the guarantees
 * as promises that can be checked in the wallet prompt itself, and waits for
 * an explicit tap; nothing here signs on entry. Cached keys and ungated items
 * never reach this screen, and [WatchViewModel.prepare] has already probed
 * that the piece can be served and — read-only, no signature — whether this
 * wallet already holds the gate token.
 *
 * The full explanation is shown once. After the reader has accepted it, this
 * is a one-line confirmation with the long answer behind "Why am I signing?":
 * repeating the whole lecture on every item trains tap-through, which is the
 * blind-signing habit this screen exists to prevent.
 */
@Composable
internal fun SignatureDisclosure(
    media: MediaItem,
    gateHeld: Boolean?,
    walletAddress: String?,
    onUnlock: () -> Unit,
    onCancel: () -> Unit,
    /** "I don't hold it" path: hand off to Trade with the required amount pre-filled. */
    onBuyToUnlock: (() -> Unit)? = null,
    /** Hand off to the agent conversation with this item pre-asked. */
    onAskAgent: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var firstTime by remember {
        mutableStateOf(
            !context.getSharedPreferences(SIGN_PREFS, android.content.Context.MODE_PRIVATE)
                .getBoolean(KEY_SIGN_DISCLOSURE_SEEN, false),
        )
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(HavenSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // The item stays in view: "you tapped this, by them" is context the
        // reader can verify, and it is what makes the ask below legible.
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier.padding(HavenSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MediaKindGlyph(kind = media.kind)
                Spacer(Modifier.width(HavenSpacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = media.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = media.captionLine(walletAddress),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = media.summaryLine(),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        media.description?.takeIf { it.isNotBlank() }?.let { description ->
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(HavenSpacing.lg))
        Text(
            text = if (signingWontOpen(gateHeld)) {
                "Signing won't open this item"
            } else {
                signDisclosureHeadline(firstTime)
            },
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(HavenSpacing.sm))
        Text(
            text = media.gateRequirementLine() + ".",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
        val wontOpen = signingWontOpen(gateHeld)
        signDisclosureGateLine(gateHeld)?.let { heldLine ->
            Spacer(Modifier.height(HavenSpacing.sm))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (wontOpen) Icons.Default.WarningAmber else Icons.Default.Check,
                    contentDescription = null,
                    tint = if (wontOpen) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(HavenSpacing.sm))
                Text(
                    text = heldLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.height(HavenSpacing.md))
        if (wontOpen) {
            Text(
                text = "Don't sign for this one — a signature only proves a wallet holds " +
                    "the token, and this wallet doesn't, so the key service would refuse it. " +
                    "Get the token (or use a wallet that holds it), then open it again.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (firstTime) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
            ) {
                SIGN_DISCLOSURE_GUARANTEES.forEach { guarantee ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(HavenSpacing.sm))
                        Text(
                            text = guarantee,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = SIGN_DISCLOSURE_SESSION_NOTE,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            Text(
                text = "Same signature as before — no transaction, no gas fee, nothing leaves your wallet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        walletAddress?.takeIf { it.isNotBlank() }?.let { address ->
            Spacer(Modifier.height(HavenSpacing.md))
            Text(
                text = "Signing as ${truncateMiddle(address)}",
                style = HavenTheme.text.monoSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(HavenSpacing.md))
        Explain(
            question = "Why am I signing?",
            body = SIGN_DISCLOSURE_WHY_BODY,
        )
        Spacer(Modifier.height(HavenSpacing.lg))
        if (!wontOpen) {
            Button(
                onClick = {
                    if (firstTime) {
                        context.getSharedPreferences(SIGN_PREFS, android.content.Context.MODE_PRIVATE)
                            .edit { putBoolean(KEY_SIGN_DISCLOSURE_SEEN, true) }
                        firstTime = false
                    }
                    onUnlock()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(HavenSpacing.touchTarget),
            ) {
                Text("Sign to open")
            }
        }
        if (onBuyToUnlock != null) {
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedButton(
                onClick = onBuyToUnlock,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(HavenSpacing.touchTarget),
            ) {
                Text(if (wontOpen) "I don't hold it — deposit or buy to unlock" else "I don't hold it — buy to unlock")
            }
        }
        if (onAskAgent != null) {
            Spacer(Modifier.height(HavenSpacing.sm))
            OutlinedButton(
                onClick = onAskAgent,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(HavenSpacing.touchTarget),
            ) {
                Text("Ask the agent about this file")
            }
        }
        Spacer(Modifier.height(HavenSpacing.sm))
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .height(HavenSpacing.touchTarget),
        ) {
            Text("Not now")
        }
    }
}

/**
 * Whole-screen drag-to-dismiss, shared by every viewer kind.
 *
 * The content follows the finger with a slight fade and settles on release: past
 * [COLLAPSE_SWIPE_DISTANCE] — or on a fast downward fling — it exits off the bottom and
 * [onCollapse] fires; otherwise it springs back. The settle rule itself is the pure
 * [shouldCollapseOnRelease], so the gesture math stays unit-tested without a device.
 *
 * Placement matters: this wraps the screen *outside* the viewers' own scrollables, so
 * normal scrolling wins first and only genuine overscroll at the top reaches the drag.
 */
@Composable
private fun DismissableViewer(
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val thresholdPx = remember(density) { with(density) { COLLAPSE_SWIPE_DISTANCE.toPx() } }
    // Full window height to dismiss: the drag distance that clears this viewer.
    val windowHeightPx = LocalWindowInfo.current.containerSize.height
    val exitDistancePx = remember(windowHeightPx) { windowHeightPx.toFloat() }
    val dismissOffset = remember { Animatable(0f) }
    val dismissDrag = rememberDraggableState { delta ->
        val current = dismissOffset.value
        if (delta > 0f || current > 0f) {
            scope.launch { dismissOffset.snapTo((current + delta).coerceAtLeast(0f)) }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer {
                translationY = dismissOffset.value
                // Fade slightly with the drag so the motion reads as dismissing the screen
                // rather than the content tearing into blank space.
                alpha = 1f - (dismissOffset.value / (thresholdPx * 2f))
                    .coerceIn(0f, 1f) * 0.4f
            }
            .draggable(
                state = dismissDrag,
                orientation = Orientation.Vertical,
                onDragStopped = { velocity ->
                    scope.launch {
                        if (shouldCollapseOnRelease(dismissOffset.value, thresholdPx, velocity)) {
                            dismissOffset.animateTo(exitDistancePx)
                            onCollapse()
                        } else {
                            dismissOffset.animateTo(0f)
                        }
                    }
                },
            ),
    ) {
        content()
    }
}

/** A deliberate pull past the top, not a stray scroll — roughly one thumb-length. */
private val COLLAPSE_SWIPE_DISTANCE = 96.dp

private const val FILE_PREFS = "haven_file_export"
private const val KEY_WARNING_SEEN = "file_warning_seen"
private const val SIGN_PREFS = "haven_sign_disclosure"
private const val KEY_SIGN_DISCLOSURE_SEEN = "sign_disclosure_seen"
private const val FALLBACK_MIME = "application/octet-stream"
private const val MIN_PAGE_WIDTH_PX = 320
private const val PAGE_PLACEHOLDER_ASPECT = 1f / 1.414f

/** Double-tap zoom target in the image/PDF viewers: inspect kept detail. */
private const val IMAGE_ZOOM_SCALE = 2.5f

/** Hard pinch cap: past this the downsampled bitmap only gets softer. */
private const val MAX_ZOOM_SCALE = 4f

/** Zoom scale after applying a pinch [zoomChange] to [current], clamped to [1, MAX]. Pure/tested. */
internal fun coerceZoomScale(current: Float, zoomChange: Float): Float =
    (current * zoomChange).coerceIn(1f, MAX_ZOOM_SCALE)

/**
 * Pan offset clamp for a scaled image: at scale 1 there is nowhere to pan;
 * beyond it, at most half the overflow per axis. Pure/tested.
 */
internal fun clampZoomOffset(offset: Float, pan: Float, viewSizePx: Float, scale: Float): Float {
    if (scale <= 1f) return 0f
    val max = viewSizePx * (scale - 1f) / 2f
    return (offset + pan).coerceIn(-max, max)
}

/**
 * Pinch/pan zoom state for one image. Scale is a crop of the already-decoded
 * bitmap (no re-decode, no extra memory); offsets clamp to the overflow so
 * the image can never be panned lost off-card. Double-tap toggles between
 * reset and [IMAGE_ZOOM_SCALE] centred.
 */
@androidx.compose.runtime.Stable
internal class ZoomHolder {
    var scale by mutableFloatStateOf(1f)
    var offsetX by mutableFloatStateOf(0f)
    var offsetY by mutableFloatStateOf(0f)
    var viewWidthPx by mutableFloatStateOf(0f)
    var viewHeightPx by mutableFloatStateOf(0f)

    fun onTransform(zoomChange: Float, panX: Float, panY: Float) {
        scale = coerceZoomScale(scale, zoomChange)
        offsetX = clampZoomOffset(offsetX, panX, viewWidthPx, scale)
        offsetY = clampZoomOffset(offsetY, panY, viewHeightPx, scale)
    }

    fun toggleDoubleTap() {
        if (scale > 1f) {
            reset()
        } else {
            scale = IMAGE_ZOOM_SCALE
        }
    }

    fun reset() {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }
}
