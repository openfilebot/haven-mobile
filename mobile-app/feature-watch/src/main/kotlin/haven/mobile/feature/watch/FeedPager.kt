package haven.mobile.feature.watch

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import haven.mobile.core.design.MediaControlScrim
import haven.mobile.core.design.MediaControlAccent
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.runtime.rememberCoroutineScope
import androidx.media3.common.Player
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.design.component.AttestationState
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.ARTWORK_CARD_TARGET_PX
import haven.mobile.core.design.component.FavouriteButton
import haven.mobile.core.design.component.KeyStatusChip
import haven.mobile.core.design.component.MediaKindGlyph
import haven.mobile.core.design.component.label
import haven.mobile.core.design.component.rememberArtworkVisual
import haven.mobile.core.design.component.summaryLine
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.captionLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The full-screen vertical feed page area: one media item per screen, swipe up/down to
 * move between items newest-first, video and audio autoplay (muted by default; sound is
 * opt-in via the sound pill) when their page settles.
 *
 * One shared [WatchViewModel] drives every page — playback, staging and the now-playing
 * session are singletons in the service, so per-page ViewModels would only fight over
 * them. The settled page opens its item (`open` + `prepare`, the viewer's own calls) and
 * hosts the live stage; neighbouring pages render poster/metadata only, which is also
 * what keeps a swipe from staging a storm of items nobody landed on. Autoplay stops at
 * exactly the honest boundary the viewer stops at: an item whose gate/epoch unlock is not
 * yet cached settles on its poster with the one-time sign-to-open disclosure in the
 * details sheet — never a cold wallet popup per swipe. Once that bucket is signed (v3/v4
 * epoch unlocks are durable, see `EpochKeyStore`), every sibling page autoplays.
 *
 * The list is snapshotted on entry: opening an item marks it seen, and the hide-seen
 * filter would otherwise pull the page out from under the reader mid-swipe. The snapshot
 * refreshes only when the caller's filter signature changes ([snapshotKey]) or a refresh
 * grows the catalogue, keeping the settled item in place either way.
 *
 * Locked pages receive only the media kind (see [LockedFeedPage]) — the type-only rule
 * holds by construction, exactly as on the card it replaces.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)
@Composable
fun FeedPager(
    items: List<MediaItem>,
    snapshotKey: String,
    onTrade: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    // Shared immersive-chrome state (owned by the library shell): when false, the settled
    // page's rail/meta and the shell's top/bottom bars are gone and only media remains.
    // Playing media no longer hides it on a timer (taps land on the native player
    // surface, so immersive mode was unescapable); it only hides on explicit toggle.
    chromeVisible: Boolean = true,
    onToggleChrome: () -> Unit = {},
    onShowChrome: () -> Unit = {},
    onHideChrome: () -> Unit = {},
    // Deliberate web refresh: a long pull down at the first (newest) page. Flicks
    // between videos never trigger it — the pager paging gesture and the refresh
    // gesture stay distinct by distance, not by intent guessing.
    isRefreshing: Boolean = false,
    onRefreshRequest: () -> Unit = {},
    // Library-scope action that moved off the (now on-demand) top toolbar:
    // the filters toggle rides the rail.
    onToggleFilters: () -> Unit = {},
    filtersHighlighted: Boolean = false,
    // Switches from the full-screen feed pager into the Archive Shelf (grid/list browse
    // + batch offline pack staging). Null hides the rail button.
    onOpenShelf: (() -> Unit)? = null,
    // Details-sheet ("i") content actions, owned by the library: hiding persists
    // the item id, blocking persists the uploader and drops their items.
    onHideItem: (MediaItem) -> Unit = {},
    onBlockOwner: (MediaItem) -> Unit = {},
    hiddenIds: Set<String> = emptySet(),
    blockedOwners: Set<String> = emptySet(),
    viewModel: WatchViewModel = hiltViewModel(),
) {
    val watchState by viewModel.uiState.collectAsState()
    val chapters by viewModel.chapters.collectAsState()
    val diagnostics by viewModel.diagnostics.collectAsState()
    val shuffleMode by viewModel.shuffleMode.collectAsState()
    val sleepDeadlineMs by viewModel.sleepDeadlineMs.collectAsState()
    val playbackSpeed by viewModel.playbackSpeed.collectAsState()
    val playQueue by viewModel.playQueue.collectAsState()
    // Feed-wide sound choice: autoplay starts muted so a swipe never blasts
    // sound uninvited; unmuting sticks across pages - per-stage state would
    // reset the choice on the next video.
    var feedMuted by rememberSaveable { mutableStateOf(true) }
    val walletAddress by viewModel.walletSession.address.collectAsState()
    val enabledChains by viewModel.enabledChains.collectAsState()
    val followedOwners by viewModel.followedOwners.collectAsState()
    val serviceController by rememberServiceController()
    var detailsItem by remember { mutableStateOf<MediaItem?>(null) }

    // System bars follow the same immersive state as the app chrome: hidden for pure
    // media, transiently revealed by a swipe, and always restored while a details
    // sheet is up. Restored on dispose so leaving the feed never strands the
    // window in immersive mode.
    val immersive = !chromeVisible && detailsItem == null
    val rootView = LocalView.current
    val systemBarController = remember(rootView) {
        val activity = rootView.context.findActivity()
        activity?.window?.let { WindowCompat.getInsetsController(it, rootView) }
    }
    LaunchedEffect(systemBarController, immersive) {
        val controller = systemBarController ?: return@LaunchedEffect
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) controller.hide(WindowInsetsCompat.Type.systemBars())
        else controller.show(WindowInsetsCompat.Type.systemBars())
    }
    DisposableEffect(systemBarController) {
        onDispose {
            runCatching {
                systemBarController?.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    var feedItems by remember { mutableStateOf(items) }
    var lastSnapshotKey by remember { mutableStateOf(snapshotKey) }
    var lastHidden by remember { mutableStateOf(hiddenIds) }
    var lastBlocked by remember { mutableStateOf(blockedOwners) }
    val pagerState = rememberPagerState(pageCount = { feedItems.size })
    val pagerScope = rememberCoroutineScope()

    LaunchedEffect(items, snapshotKey, hiddenIds, blockedOwners) {
        val keyChanged = snapshotKey != lastSnapshotKey
        // Unlike automatic seen filtering, an explicit hide/block must evict even
        // a page already missing from the live list. No catalogue refresh needed.
        val moderationChanged = hiddenIds != lastHidden || blockedOwners != lastBlocked
        val grew = items.size > feedItems.size
        // Same ids, different lock/heart facts (a token sold mid-feed, a heart
        // toggled from the rail): refresh the snapshot in place. Id-set changes
        // are deliberately NOT reconciled here — a seen item leaving the filtered
        // list must not move the page (that's what the snapshot is for); the
        // caller-side key (wallet, filters) covers identity switches.
        val sameIds = items.map { it.id } == feedItems.map { it.id }
        val accessChanged = sameIds && items.zip(feedItems).any { (live, snap) ->
            live.feedLocked != snap.feedLocked || live.isFavourite != snap.isFavourite
        }
        if (keyChanged || moderationChanged || grew || accessChanged || feedItems.isEmpty()) {
            val page = pagerState.settledPage
            val index = if (moderationChanged && !keyChanged) {
                pageAfterModeration(feedItems.map { it.id }, items.map { it.id }, page)
            } else {
                val keepId = feedItems.getOrNull(page)?.id
                items.indexOfFirst { it.id == keepId }
            }
            feedItems = items
            lastSnapshotKey = snapshotKey
            lastHidden = hiddenIds
            lastBlocked = blockedOwners
            if (index >= 0 && index != pagerState.settledPage) pagerState.scrollToPage(index)
        }
    }

    var settledPage by remember { mutableIntStateOf(0) }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { settledPage = it }
    }

    // Fresh feed entries always land on page 0 — the newest item (the feed
    // is newest-first) — never on the last item this wallet played. A signed-
    // in reader who can see media always starts at the newest, by design;
    // there is no resume-position restore.
    var lastSettledId by remember { mutableStateOf<String?>(null) }
    // Keyed on the settled item's id, NOT the feedItems list: a heart toggle (or a
    // lock-fact refresh) swaps the snapshot list instance, and re-running this effect
    // on that swap re-called prepare() under a playing page — restarting streaming
    // video for a favourite tap. The list is read through rememberUpdatedState so the
    // effect sees fresh facts without re-firing on them.
    val settledItemId = feedItems.getOrNull(settledPage)?.id
    val latestFeedItems by rememberUpdatedState(feedItems)
    LaunchedEffect(settledPage, settledItemId) {
        val item = latestFeedItems.getOrNull(settledPage)
            ?.takeIf { it.id == settledItemId } ?: return@LaunchedEffect
        if (lastSettledId != null && lastSettledId != item.id) {
            // Leaving a page pauses whatever it started: the previous item's surface is
            // gone, and its audio playing over the new page would be nobody's intent.
            serviceController?.pause()
            detailsItem = null
        }
        lastSettledId = item.id
        // Drop warm-ahead preparations outside the settled page's neighbourhood
        // (locked settles included: the window still narrows around them).
        viewModel.prepareFeedWindow(latestFeedItems, settledPage)
        // Locked-classified pages open too: feedLocked is a read-only holdings
        // heuristic (failed balance reads and unenabled chains masquerade as
        // "not held"); prepare() runs the precheck/probe and stops at the
        // disclosure so explicit unlock() remains the authority.
        // Skipping open() here stranded such items on the type-only locked page
        // with no path to the disclosure or playback at all.
        viewModel.open(item.id)
        if (item.isFeedPumpPage()) return@LaunchedEffect
        viewModel.prepare(item)
    }

    val ready = watchState as? WatchUiState.Ready

    // Progressive feed: once the settled page is actually playing, warm the next
    // page in the background so the next swipe lands on a running transfer. The
    // manager refuses locked/pump/unsigned items by construction, and warming
    // never marks anything seen — seen is a settled-page publication only.
    LaunchedEffect(ready?.item?.id, ready?.content, settledPage) {
        val current = ready ?: return@LaunchedEffect
        if (current.item.id != feedItems.getOrNull(settledPage)?.id) return@LaunchedEffect
        if (current.content is ContentState.Ready || current.content is ContentState.Streaming) {
            viewModel.warmNextFeedItem(feedItems, settledPage)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Long-pull refresh at the newest page: only overscroll past the first
        // page (a sustained pull, not a flick — a flick down at page 0 has no
        // previous page to go to and its finger travel is far short of the
        // threshold) triggers a web refresh. Mid-feed, pulling down pages
        // toward newer items as before; reaching the top and continuing the
        // pull is the refresh act.
        val pullState = rememberPullToRefreshState()
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefreshRequest,
            state = pullState,
            modifier = Modifier.fillMaxSize(),
        ) {
        VerticalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
        ) { index ->
            val item = feedItems[index]
            val itemReady = ready?.takeIf { it.item.id == item.id }
            FeedPage(
                item = item,
                ready = itemReady,
                isSettled = index == settledPage,
                chapters = chapters,
                diagnostics = diagnostics,
                walletAddress = walletAddress,
                shuffleMode = shuffleMode,
                playQueue = playQueue,
                viewModel = viewModel,
                onTrade = onTrade,
                onOpenDetails = { detailsItem = it },
                hasNext = index < feedItems.lastIndex,
                onToggleFilters = onToggleFilters,
                filtersHighlighted = filtersHighlighted,
                onOpenShelf = onOpenShelf,
                followedOwners = followedOwners,
                chromeVisible = chromeVisible,
                onToggleChrome = onToggleChrome,
                onShowChrome = onShowChrome,
                onHideChrome = onHideChrome,
                muted = feedMuted,
                onMutedChange = { feedMuted = it },
                sleepDeadlineMs = sleepDeadlineMs,
                onSleepTimerMinutes = { viewModel.onSleepTimerMinutes(it) },
                playbackSpeed = playbackSpeed,
                onCyclePlaybackSpeed = { viewModel.onPlaybackSpeed(nextPlaybackSpeed(playbackSpeed)) },
                // Autoplay-next: a finished video advances the feed; the next
                // page autoplays on settle like any swipe landing there.
                onVideoEnded = {
                    val next = settledPage + 1
                    if (next < feedItems.size) {
                        pagerScope.launch { pagerState.animateScrollToPage(next) }
                    }
                },
            )
        }
        }
    }

    detailsItem?.let { sheetItem ->
        val sheetReady = ready?.takeIf { it.item.id == sheetItem.id }
        ModalBottomSheet(
            onDismissRequest = { detailsItem = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            FeedDetailsSheet(
                media = sheetReady?.item ?: sheetItem,
                ready = sheetReady,
                chapters = chapters,
                diagnostics = diagnostics,
                walletAddress = walletAddress,
                enabledChains = enabledChains,
                shuffleMode = shuffleMode,
                playQueue = playQueue,
                viewModel = viewModel,
                onClose = { detailsItem = null },
                onBuyToUnlock = { item ->
                    detailsItem = null
                    onTrade(item)
                },
                followedOwners = followedOwners,
                chromeVisible = chromeVisible,
                onToggleChrome = onToggleChrome,
                onHideItem = { item ->
                    onHideItem(item)
                    detailsItem = null
                },
                onBlockOwner = { item ->
                    onBlockOwner(item)
                    detailsItem = null
                },
            )
        }
    }
}

/**
 * Legacy (non-sealed) premiere gates never unlock in-app: the premiere sheet is the whole
 * experience, mirroring the viewer's own predicate. Sealed v4 premieres that are still
 * below target surface through [ContentState.LockedPremiere] after `prepare` instead.
 */
private fun MediaItem.isFeedPumpPage(): Boolean =
    !feedLocked && premiereGate()?.let { !it.unlockable } == true

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FeedPage(
    item: MediaItem,
    ready: WatchUiState.Ready?,
    isSettled: Boolean,
    chapters: List<AudioChapter>,
    diagnostics: List<String>,
    walletAddress: String?,
    shuffleMode: WatchViewModel.ShuffleMode,
    playQueue: List<QueueTrack>,
    viewModel: WatchViewModel,
    onTrade: (MediaItem) -> Unit,
    onOpenDetails: (MediaItem) -> Unit,
    hasNext: Boolean = false,
    chromeVisible: Boolean = true,
    onToggleChrome: () -> Unit = {},
    onShowChrome: () -> Unit = {},
    onHideChrome: () -> Unit = {},
    onToggleFilters: () -> Unit = {},
    filtersHighlighted: Boolean = false,
    onOpenShelf: (() -> Unit)? = null,
    followedOwners: Set<String> = emptySet(),
    muted: Boolean = false,
    onMutedChange: (Boolean) -> Unit = {},
    sleepDeadlineMs: Long? = null,
    onSleepTimerMinutes: (Int) -> Unit = {},
    playbackSpeed: Float = 1f,
    onCyclePlaybackSpeed: () -> Unit = {},
    onVideoEnded: () -> Unit = {},
) {
    val context = LocalContext.current
    // The floating sections bar is Material's 80dp NavigationBar PLUS the system
    // navigation inset (3-button bars add ~48dp inside it) — a fixed clearance
    // left the rail's bottom item and the Follow pill underneath it.
    val navClearance = FEED_NAV_CLEARANCE +
        WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // A live stage owns its own taps (play/pause); a poster with no stage behind
    // it (prepare wedged, failed, or still idle) must not swallow the tap — the
    // details sheet carries the retry/sign-to-open paths out of that state.
    val stageLive = ready?.content is ContentState.Ready || ready?.content is ContentState.Streaming
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
            .combinedClickable(
                onClick = {
                    when {
                        item.feedLocked -> onToggleChrome()
                        (item.kind == MediaKind.VIDEO || item.kind == MediaKind.AUDIO) && stageLive -> Unit
                        (item.kind == MediaKind.VIDEO || item.kind == MediaKind.AUDIO) -> onOpenDetails(item)
                        else -> onToggleChrome()
                    }
                },
            ),
    ) {
        val content = if (isSettled) ready?.content else null
        // Locked-classified pages keep the type-only treatment only until the
        // signed unlock resolves: once staging publishes Ready/Streaming the
        // live stage below takes over, and a Failed refusal (the canister
        // saying this wallet really does not qualify) surfaces its message
        // instead of hiding behind the lock emblem. While Working, the locked
        // page stands in as the poster for the in-flight sign/stream attempt.
        if (item.feedLocked &&
            content !is ContentState.Ready &&
            content !is ContentState.Streaming &&
            content !is ContentState.Failed
        ) {
            LockedFeedPage(
                kind = item.kind,
                onTrade = { onTrade(item) },
            )
            return@Box
        }
        val effectiveKind = (content as? ContentState.Ready)?.presentationKind ?: item.kind
        val liveVideo = content is ContentState.Streaming && item.kind == MediaKind.VIDEO ||
            content is ContentState.Ready && effectiveKind == MediaKind.VIDEO
        // Known audio items (and FILE items sniffed as audio once Ready) keep the
        // top-centered audio stage layout across unsettled/pre-ready states so
        // metadata never flashes bottom-left before jumping to FeedAudioStage.
        val isAudioPage = effectiveKind == MediaKind.AUDIO

        if (isAudioPage) {
            // The poster is only a placeholder: once the settled page's live
            // stage renders, it owns the cover and title. Leaving the poster
            // underneath showed both through the stage's translucent ambient
            // ground — a larger cover behind the smaller one, and the title twice.
            val liveStage = content is ContentState.Ready || content is ContentState.Streaming
            if (audioPosterVisible(isSettled = isSettled, stageLive = liveStage)) {
                FeedAudioPoster(item = ready?.item ?: item, navClearance = navClearance)
            }
        } else {
            FeedPoster(item)
        }

        if (isSettled && ready != null && content != null) {
            when (content) {
                is ContentState.Ready -> when (effectiveKind) {
                    MediaKind.VIDEO -> FeedVideoStage(
                        file = content.file,
                        chromeVisible = chromeVisible,
                        onShowChrome = onShowChrome,
                        onHideChrome = onHideChrome,
                        bottomClearance = if (chromeVisible) navClearance else 0.dp,
                        muted = muted,
                        onMutedChange = onMutedChange,
                        playbackSpeed = playbackSpeed,
                        onCyclePlaybackSpeed = onCyclePlaybackSpeed,
                        sleepDeadlineMs = sleepDeadlineMs,
                        onSleepTimerMinutes = onSleepTimerMinutes,
                        onVideoEnded = onVideoEnded,
                    )
                    MediaKind.AUDIO -> FeedAudioStage(
                        item = ready.item,
                        file = content.file,
                        streamUri = null,
                        chapters = chapters,
                        playQueue = playQueue,
                        hasNext = hasNext,
                        onOpenTracks = { onOpenDetails(ready.item) },
                        chromeVisible = chromeVisible,
                        onHideChrome = onHideChrome,
                        navClearance = navClearance,
                        sleepDeadlineMs = sleepDeadlineMs,
                        onSleepTimerMinutes = onSleepTimerMinutes,
                        playbackSpeed = playbackSpeed,
                        onCyclePlaybackSpeed = onCyclePlaybackSpeed,
                    )
                    MediaKind.IMAGE -> FeedImageStage(item = ready.item, file = content.file)
                    MediaKind.DOCUMENT -> FeedDocumentStage(file = content.file)
                    MediaKind.FILE -> Unit // the poster + details sheet carry this kind
                }
                is ContentState.Streaming -> when (item.kind) {
                    MediaKind.AUDIO -> FeedAudioStage(
                        item = ready.item,
                        file = null,
                        streamUri = content.uri,
                        chapters = chapters,
                        playQueue = if (chapters.isNotEmpty()) {
                            playQueue.filter {
                                it.albumId == ready.item.id &&
                                    it.filePath.isNotBlank() &&
                                    File(it.filePath).exists()
                            }
                        } else {
                            emptyList()
                        },
                        hasNext = hasNext,
                        onOpenTracks = { onOpenDetails(ready.item) },
                        chromeVisible = chromeVisible,
                        onHideChrome = onHideChrome,
                        navClearance = navClearance,
                        sleepDeadlineMs = sleepDeadlineMs,
                        onSleepTimerMinutes = onSleepTimerMinutes,
                        playbackSpeed = playbackSpeed,
                        onCyclePlaybackSpeed = onCyclePlaybackSpeed,
                    )
                    else -> FeedVideoStage(
                        streamUri = content.uri,
                        chromeVisible = chromeVisible,
                        onShowChrome = onShowChrome,
                        onHideChrome = onHideChrome,
                        bottomClearance = if (chromeVisible) navClearance else 0.dp,
                        muted = muted,
                        onMutedChange = onMutedChange,
                        playbackSpeed = playbackSpeed,
                        onCyclePlaybackSpeed = onCyclePlaybackSpeed,
                        sleepDeadlineMs = sleepDeadlineMs,
                        onSleepTimerMinutes = onSleepTimerMinutes,
                        onVideoEnded = onVideoEnded,
                    )
                }
                else -> Unit // poster + state affordance below
            }

            when (content) {
                is ContentState.NeedsSignature -> Box(
                    modifier = Modifier.align(Alignment.Center),
                ) {
                    Button(onClick = { onOpenDetails(item) }) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(HavenSpacing.sm))
                        Text("Sign to open")
                    }
                }
                is ContentState.Working -> Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.width(HavenSpacing.sm))
                        Text(
                            text = content.stage.label +
                                (content.progress?.let { " ${(it * 100).toInt()}%" } ?: ""),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
                ContentState.Idle -> if (item.kind != MediaKind.FILE && item.isEncrypted) {
                    // Nothing is in flight yet (prepare wedged or not yet run):
                    // the sign-to-open path lives in Details — put it on the poster.
                    Box(modifier = Modifier.align(Alignment.Center)) {
                        Button(onClick = { onOpenDetails(item) }) {
                            Icon(
                                imageVector = Icons.Default.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(HavenSpacing.sm))
                            Text("Sign to open")
                        }
                    }
                } else if (item.kind != MediaKind.FILE) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                            .padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
                    ) {
                        Text(
                            text = "Preparing\u2026",
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
                is ContentState.LockedPremiere -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(HavenSpacing.gutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Premiere not reached yet",
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                    )
                    Spacer(Modifier.height(HavenSpacing.sm))
                    Button(onClick = { onOpenDetails(item) }) { Text("View premiere") }
                }
                is ContentState.Failed -> Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(HavenSpacing.gutter),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = content.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(HavenSpacing.sm))
                    OutlinedButton(onClick = { viewModel.retry(item) }) { Text("Try again") }
                }
                else -> Unit
            }
        }

        if (item.isFeedPumpPage()) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(HavenSpacing.gutter),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Premiere",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                )
                Spacer(Modifier.height(HavenSpacing.sm))
                Button(onClick = { onOpenDetails(item) }) { Text("View premiere") }
            }
        }

        // Fade controls back in, but remove hit targets immediately on entering immersive mode.
        androidx.compose.animation.AnimatedVisibility(
            visible = chromeVisible,
            enter = fadeIn(tween(150)),
            exit = ExitTransition.None,
        ) {
            Box(Modifier.fillMaxSize()) {
                FeedMetaOverlay(
                    item = ready?.item ?: item,
                    onDetails = { onOpenDetails(item) },
                    showText = !isAudioPage && (!item.feedLocked ||
                        content is ContentState.Ready || content is ContentState.Streaming),
                    // Title hugs the bottom stack: directly above the slim seekbar row on
                    // video (row height + gap), or just above the sections bar otherwise.
                    bottomInset = (if (liveVideo) 56.dp else HavenSpacing.lg) + navClearance,
                    attestation = ready?.attestation,
                    following = item.owner.lowercase() in followedOwners,
                    showFollow = walletAddress != null && !item.owner.equals(walletAddress, ignoreCase = true),
                    onToggleFollow = { viewModel.toggleFollow(item.owner) },
                )
                FeedRail(
                    item = ready?.item ?: item,
                    onToggleFavourite = { viewModel.toggleFavourite(ready?.item ?: item) },
                    onShare = { shareMedia(context, item) },
                    onDetails = { onOpenDetails(item) },
                    onToggleFilters = onToggleFilters,
                    filtersHighlighted = filtersHighlighted,
                    onOpenShelf = onOpenShelf,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(bottom = navClearance),
                )
            }
        }
    }
}

/** Poster under the live stage, and the whole page for neighbours still being swiped to. */
@Composable
private fun FeedPoster(item: MediaItem) {
    val context = LocalContext.current
    val artworkFile = remember(item.id) { artworkFileFor(context.cacheDir, item.id) }
    val visual = rememberArtworkVisual(artworkFile, POSTER_ARTWORK_PX)
    val art = visual?.bitmap
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        if (art != null) {
            Image(
                bitmap = art.asImageBitmap(),
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MediaKindGlyph(kind = item.kind, size = 96.dp)
            }
        }
    }
}

/**
 * Whether the placeholder audio poster should render: it stands in while a
 * page is unsettled or still preparing, and must go away once the settled
 * page's live stage ([ContentState.Ready] / [ContentState.Streaming]) renders
 * its own cover and title on top of it.
 */
internal fun audioPosterVisible(isSettled: Boolean, stageLive: Boolean): Boolean =
    !(isSettled && stageLive)

/**
 * Audio poster aligned with [FeedAudioStage]: renders the ambient ground, square cover art,
 * kind overline, and centered title while unsettled or waiting for Ready/Streaming so swiping
 * between audio items never jumps from the bottom-left overlay to the top-center stage.
 */
@Composable
private fun FeedAudioPoster(item: MediaItem, navClearance: Dp) {
    val context = LocalContext.current
    val artworkFile = remember(item.id) { artworkFileFor(context.cacheDir, item.id) }
    val visual = rememberArtworkVisual(artworkFile, ARTWORK_CARD_TARGET_PX)
    val ground = ambientGround(visual?.dominant)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ground),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = HavenSpacing.lg, bottom = navClearance),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AudioArtwork(
                artwork = visual?.bitmap,
                playerArt = null,
                itemId = item.id,
                modifier = Modifier.size(256.dp),
            )
            Spacer(Modifier.height(HavenSpacing.md))
            // Title only: the artwork already says what this is. A kind
            // overline above it was one more layer competing with the cover.
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HavenSpacing.gutter),
            )
        }
    }
}

/**
 * The locked page, by construction: the only input is the media kind — lock emblem,
 * type label, and the Trade pill that takes the reader to buying the gate asset. No
 * title, owner, artwork or time exists here to leak, in semantics or on screen.
 */
@Composable
private fun LockedFeedPage(kind: MediaKind, onTrade: (() -> Unit)?) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .size(420.dp)
                .background(
                    Brush.radialGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            Color.Transparent,
                        ),
                    ),
                    CircleShape,
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(HavenSpacing.md),
        ) {
            Surface(
                modifier = Modifier.semantics(mergeDescendants = true) {
                    contentDescription = "Locked ${kind.label()}"
                },
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.36f)),
            ) {
                Box(modifier = Modifier.size(64.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            Text(
                text = kind.label().uppercase(),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                letterSpacing = 2.sp,
            )
            // The type-only guarantee holds (kind is all this page may say), but
            // "locked" itself was only in the lock icon + semantics - spell it out
            // so a first-time reader knows holding the gate token opens this.
            Text(
                text = "Locked — hold its gate token to open",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (onTrade != null) {
                Spacer(Modifier.height(HavenSpacing.sm))
                OutlinedButton(
                    onClick = onTrade,
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ),
                    modifier = Modifier
                        .height(HavenSpacing.touchTarget)
                        .width(148.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Inventory2,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(HavenSpacing.sm))
                    Text("Trade")
                }
            }
        }
    }
}

/** Attach the fade to the caption, not the viewport: large text still sits on dark pixels. */
@Composable
private fun FeedMetaOverlay(
    item: MediaItem,
    onDetails: () -> Unit,
    showText: Boolean,
    bottomInset: androidx.compose.ui.unit.Dp,
    attestation: AttestationState? = null,
    following: Boolean = false,
    showFollow: Boolean = false,
    onToggleFollow: () -> Unit = {},
) {
    if (!showText) return
    val fade = HavenSpacing.xxl
    val fadePx = with(LocalDensity.current) { fade.toPx() }
    val publisher = remember(item.owner, item.creatorHandle, item.creatorAddress) {
        feedPublisher(item.owner, item.creatorHandle, item.creatorAddress)
    }
    val failed = attestation == AttestationState.FAILED
    Box(Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(bottom = bottomInset - HavenSpacing.sm)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, MediaControlScrim),
                        endY = fadePx,
                    ),
                )
                .padding(start = HavenSpacing.gutter, top = fade, end = 76.dp, bottom = HavenSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
        ) {
            Text(
                text = item.title,
                modifier = Modifier.clickable(onClickLabel = "Open details", role = Role.Button, onClick = onDetails),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            // A long summary must never crowd out a failed check. Keep the verdict
            // independent of the publisher: it applies to this item, not their name.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (failed || attestation == AttestationState.VERIFIED) {
                    val tint = if (failed) Color(0xFFFFC1B8) else Color.White
                    Icon(
                        imageVector = if (failed) Icons.Default.Error else Icons.Default.VerifiedUser,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(HavenSpacing.xs))
                    Text(
                        text = if (failed) "Failed check" else "Verified",
                        style = MaterialTheme.typography.labelMedium,
                        color = tint,
                    )
                    Spacer(Modifier.width(HavenSpacing.sm))
                }
                Text(
                    text = item.summaryLine(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (publisher != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = publisher,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelLarge,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (showFollow) {
                        Spacer(Modifier.width(HavenSpacing.sm))
                        val action = if (following) "Unfollow" else "Follow"
                        TextButton(
                            onClick = onToggleFollow,
                            modifier = Modifier
                                .heightIn(min = HavenSpacing.touchTarget)
                                .semantics { contentDescription = "$action $publisher" },
                        ) {
                            Text(
                                text = if (following) "Following" else "+ Follow",
                                modifier = Modifier.clearAndSetSemantics { },
                                style = MaterialTheme.typography.labelLarge,
                                color = if (following) Color.White else MediaControlAccent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedRail(
    item: MediaItem,
    modifier: Modifier = Modifier,
    onToggleFavourite: () -> Unit,
    onShare: () -> Unit,
    onDetails: () -> Unit,
    onToggleFilters: () -> Unit = {},
    filtersHighlighted: Boolean = false,
    onOpenShelf: (() -> Unit)? = null,
) {
    var expanded by remember(item.id) { mutableStateOf(false) }
    val gap = HavenSpacing.sm
    BoxWithConstraints(modifier.padding(end = gap, bottom = HavenSpacing.lg)) {
        val plan = remember(maxHeight, onOpenShelf != null) {
            feedRailPlan(maxHeight.value, HavenSpacing.touchTarget.value, gap.value, onOpenShelf != null)
        }
        val favourite = if (item.isFavourite) "Remove from favourites" else "Favourite"
        val filters = if (filtersHighlighted) "Search and filters, highlighted" else "Search and filters"
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (plan.showFavourite) {
                FavouriteButton(item.isFavourite, onToggleFavourite, Modifier.clip(CircleShape))
            }
            if (plan.showFilters) {
                RailIconButton(filters, onToggleFilters) {
                    Icon(
                        Icons.Default.FilterList, null, Modifier.size(22.dp),
                        tint = if (filtersHighlighted) MediaControlAccent else Color.White,
                    )
                }
            }
            Box {
                val highlight = !plan.showFilters && filtersHighlighted
                RailIconButton(if (highlight) "More actions, filters highlighted" else "More actions", { expanded = true }) {
                    Icon(
                        Icons.Default.MoreVert, null, Modifier.size(22.dp),
                        tint = if (highlight) MediaControlAccent else Color.White,
                    )
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    plan.menu.forEach { action ->
                        val label = when (action) {
                            FeedAction.DETAILS -> "Details"
                            FeedAction.SHARE -> "Share"
                            FeedAction.SHELF -> "Browse archive shelf"
                            FeedAction.FILTERS -> filters
                            FeedAction.FAVOURITE -> favourite
                        }
                        DropdownMenuItem(
                            text = { Text(label) },
                            leadingIcon = {
                                val icon = when (action) {
                                    FeedAction.DETAILS -> Icons.Default.Info
                                    FeedAction.SHARE -> Icons.Default.Share
                                    FeedAction.SHELF -> Icons.Default.GridView
                                    FeedAction.FILTERS -> Icons.Default.FilterList
                                    FeedAction.FAVOURITE -> Icons.Default.Favorite
                                }
                                Icon(icon, null)
                            },
                            onClick = {
                                expanded = false
                                when (action) {
                                    FeedAction.DETAILS -> onDetails()
                                    FeedAction.SHARE -> onShare()
                                    FeedAction.SHELF -> onOpenShelf?.invoke()
                                    FeedAction.FILTERS -> onToggleFilters()
                                    FeedAction.FAVOURITE -> onToggleFavourite()
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackPill(
    icon: ImageVector,
    description: String,
    value: String? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(CircleShape)
            .background(MediaControlScrim)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .sizeIn(minWidth = HavenSpacing.touchTarget, minHeight = HavenSpacing.touchTarget)
            .padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (value == null) Color.White else MediaControlAccent)
        if (value != null) {
            Spacer(Modifier.width(HavenSpacing.xs))
            Text(
                value,
                modifier = Modifier.clearAndSetSemantics { },
                style = MaterialTheme.typography.labelMedium,
                color = Color.White,
            )
        }
    }
}

@Composable
private fun RailIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(HavenSpacing.touchTarget)
            .background(MediaControlScrim, CircleShape)
            .semantics { this.contentDescription = contentDescription },
    ) {
        icon()
    }
}

/**
 * Full-bleed video with Compose-owned chrome. The stock `PlayerView` controller cannot
 * be used here: touches starting on its surface are consumed by the native view, so the
 * pager's vertical drag would never fire. A Compose tap surface above the surface owns
 * play/pause, and a slim seekbar sits at the bottom edge — the pager's drag works from
 * anywhere, including mid-video.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedVideoStage(
    file: File? = null,
    streamUri: Uri? = null,
    chromeVisible: Boolean = true,
    onShowChrome: () -> Unit = {},
    onHideChrome: () -> Unit = {},
    bottomClearance: Dp = 0.dp,
    muted: Boolean = false,
    onMutedChange: (Boolean) -> Unit = {},
    playbackSpeed: Float = 1f,
    onCyclePlaybackSpeed: () -> Unit = {},
    sleepDeadlineMs: Long? = null,
    onSleepTimerMinutes: (Int) -> Unit = {},
    onVideoEnded: () -> Unit = {},
) {
    val controller by if (streamUri != null) {
        rememberPlaybackController(streamUri = streamUri, playbackSpeed = playbackSpeed)
    } else {
        rememberPlaybackController(
            file = checkNotNull(file) { "FeedVideoStage needs a file or a stream URI" },
            playbackSpeed = playbackSpeed,
        )
    }
    EnablePictureInPicture(player = controller, enabled = true)
    // A revisit reconnects to the service player already holding this item; resuming is
    // the feed's contract (the viewer relied on never having paused).
    LaunchedEffect(controller) { controller?.play() }

    // Autoplay-next: when this (settled-only) stage reaches the end, the pager
    // advances and the next page autoplays on settle. STATE_ENDED fires once
    // per arrival at the end; seeking back and replaying re-arms it naturally.
    val latestOnVideoEnded by rememberUpdatedState(onVideoEnded)
    DisposableEffect(controller) {
        val player = controller
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) latestOnVideoEnded()
            }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }

    val progress = rememberPlaybackProgress(controller)
    val isPlaying = rememberIsPlaying(controller)
    // Autoplay starts muted; this pill is the in-page way to turn sound on.
    // The choice is hoisted to the feed (feedMuted): changing it on one video
    // and swiping must not reset it on the next one - the pill's promise is persistence.
    LaunchedEffect(controller, muted) {
        controller?.setVolume(if (muted) 0f else 1f)
    }
    var scrubFraction by remember(controller) { mutableStateOf<Float?>(null) }
    // Transient "+1:00"/"−0:30" confirmation after a double-tap seek (below).
    var seekHint by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(seekHint) {
        if (seekHint != null) {
            delay(SEEK_HINT_MS)
            seekHint = null
        }
    }
    // No auto-hide timer: it hid the rail/meta/tab bar after a grace period, but
    // the only way back was a tap on the video — and that tap lands on the native
    // PlayerView surface, which consumes touches before the Compose overlay
    // below ever sees them. Immersive mode was a one-way trap (no buttons, no
    // comments, no tabs). Chrome stays up while media plays instead; the center
    // play affordance still renders whenever paused.

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        val player = controller
        if (player == null) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(24.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    }
                },
                update = { view -> view.player = player },
                modifier = Modifier.fillMaxSize(),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(controller, chromeVisible) {
                    detectTapGestures(
                        onTap = {
                            val pl = controller ?: return@detectTapGestures
                            // A tap in immersive mode only reveals chrome: pausing as a
                            // side effect interrupted playback just to show the rail,
                            // and the reveal timer then hid it again almost at once.
                            // Play/pause stays on taps while chrome is up.
                            if (chromeVisible) {
                                if (pl.isPlaying) pl.pause() else pl.play()
                            }
                            onShowChrome()
                        },
                        // Double-tap seek, asymmetric like podcast players: left
                        // side replays the last 30s, right side skips a minute.
                        // No persistent button added to the already-busy feed.
                        onDoubleTap = { offset ->
                            val pl = controller ?: return@detectTapGestures
                            val duration = pl.duration.takeIf { it > 0 } ?: return@detectTapGestures
                            val deltaMs = if (offset.x < size.width / 2f) {
                                -SEEK_BACK_MS
                            } else {
                                SEEK_FORWARD_MS
                            }
                            val target = (pl.currentPosition + deltaMs).coerceIn(0L, duration)
                            pl.seekTo(target)
                            seekHint = if (deltaMs > 0) "+1:00" else "−0:30"
                            onShowChrome()
                        },
                    )
                },
        )

        // Transient double-tap-seek confirmation ("+1:00" / "−0:30"); also the
        // gesture's only advertisement. Non-clickable like the hint below.
        seekHint?.let { hint ->
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .clip(CircleShape)
                    .background(MediaControlScrim, CircleShape)
                    .padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
            ) {
                Text(
                    text = hint,
                    style = MaterialTheme.typography.labelLarge,
                    color = Color.White,
                )
            }
        }

        // Immersive mode has no visible affordance left — the rail, tab bar and
        // system bars are all gone — so a quiet hint is the only signpost back.
        // Non-clickable: taps fall through to the surface box above.
        if (player != null && !chromeVisible && isPlaying) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = HavenSpacing.md)
                    .clip(CircleShape)
                    .background(MediaControlScrim, CircleShape)
                    .padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.TouchApp,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(HavenSpacing.xs))
                Text(
                    text = "Tap for controls",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                )
            }
        }

        if (player != null && progress.isBuffering) {
            CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(24.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }

        if (player != null && chromeVisible) {
            val remaining = sleepDeadlineMs?.let {
                sleepRemainingMinutes(it, System.currentTimeMillis())
            }
            // Keep the image clear below the top edge; scaled speed and timer labels can wrap.
            FlowRow(
                modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(HavenSpacing.md),
                horizontalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
            ) {
                PlaybackPill(
                    if (muted) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                    if (muted) "Unmute" else "Mute",
                ) {
                    onMutedChange(!muted)
                    onShowChrome()
                }
                PlaybackPill(
                    Icons.Default.Speed,
                    "Playback speed ${formatPlaybackSpeed(playbackSpeed)}",
                    if (playbackSpeed == 1f) null else formatPlaybackSpeed(playbackSpeed),
                ) {
                    onCyclePlaybackSpeed()
                    onShowChrome()
                }
                PlaybackPill(
                    Icons.Default.Bedtime,
                    if (remaining == null) "Sleep timer off" else "Sleep timer $remaining minutes left",
                    remaining?.let { "${it}m" },
                ) {
                    onSleepTimerMinutes(nextSleepMinutes(remaining?.let(::sleepPresetForRemaining) ?: 0))
                    onShowChrome()
                }
            }
        }

        if (player != null && !isPlaying) {
            IconButton(
                onClick = { player.play(); onShowChrome() },
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(64.dp)
                    .background(MediaControlScrim, CircleShape),
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play",
                    tint = Color.White,
                    modifier = Modifier.size(32.dp),
                )
            }
        }

        if (player != null && (chromeVisible || !isPlaying)) {
            // One slim row (elapsed | slider | duration) instead of a stacked
            // times-over-slider column: the shorter block lets the title block sit
            // lower, hugging the bottom of the screen instead of floating above
            // a tall control column.
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(
                        bottom = bottomClearance,
                        start = HavenSpacing.gutter,
                        // Leave the rail's bottom button and its tap area clear.
                        end = HavenSpacing.gutter + (if (chromeVisible) HavenSpacing.touchTarget else 0.dp),
                    )
                    .background(MediaControlScrim, MaterialTheme.shapes.large)
                    .padding(horizontal = HavenSpacing.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = formatPlaybackTime(feedSeekTarget(scrubFraction, progress.durationMs) ?: progress.positionMs),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
                val fraction = progressFraction(progress.positionMs, progress.durationMs)
                Slider(
                    value = scrubFraction ?: fraction,
                    enabled = progress.durationMs > 0L,
                    // Touching the bar surfaces the rest of the chrome too (the bar can
                    // be visible while paused with chrome hidden).
                    onValueChange = { scrubFraction = it; onShowChrome() },
                    onValueChangeFinished = {
                        feedSeekTarget(scrubFraction, progress.durationMs)?.let { target ->
                            player.seekTo(target)
                        }
                        scrubFraction = null
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = MediaControlAccent,
                        activeTrackColor = MediaControlAccent,
                        inactiveTrackColor = Color.White.copy(alpha = 0.3f),
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = "Seek video" }
                        .padding(horizontal = HavenSpacing.xs),
                )
                Text(
                    text = if (progress.durationMs > 0L) formatPlaybackTime(progress.durationMs) else "--:--",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                )
            }
        }
    }
}

/**
 * Audio page in the swipe library: takes full advantage of the vertical screen real estate with
 * a prominent square cover over an ambient dominant-color wash, album title and artist,
 * waveform scrubbing, transport controls, and a compact non-scrolling preview of up to
 * 4 tracks windowed around the active track (with a button to open the full scrollable track list
 * in the details sheet). Avoiding an inner scroll container keeps vertical swipes smooth anywhere
 * on the page for the enclosing [VerticalPager].
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun FeedAudioStage(
    item: MediaItem,
    file: File?,
    streamUri: Uri?,
    chapters: List<AudioChapter>,
    playQueue: List<QueueTrack>,
    hasNext: Boolean = false,
    onOpenTracks: () -> Unit = {},
    chromeVisible: Boolean = true,
    onHideChrome: () -> Unit = {},
    navClearance: Dp = FEED_NAV_CLEARANCE,
    sleepDeadlineMs: Long? = null,
    onSleepTimerMinutes: (Int) -> Unit = {},
    playbackSpeed: Float = 1f,
    onCyclePlaybackSpeed: () -> Unit = {},
) {
    val context = LocalContext.current
    val artworkFile = remember(item.id) { artworkFileFor(context.cacheDir, item.id) }
    val controller by rememberPlaybackController(
        file = file,
        queue = playQueue,
        streamUri = streamUri,
        playbackSpeed = playbackSpeed,
        mediaId = item.id,
        mediaTitle = item.title,
        albumTitle = item.title,
        artworkFile = artworkFile,
    )
    LaunchedEffect(controller, playQueue) {
        val c = controller ?: return@LaunchedEffect
        if (playQueue.isNotEmpty()) {
            ensurePlayQueue(
                controller = c,
                queue = playQueue,
                artworkFileForId = { id -> artworkFileFor(context.cacheDir, id) },
            )
        }
    }
    LaunchedEffect(controller) { controller?.play() }

    val progress = rememberPlaybackProgress(controller)
    val isPlaying = rememberIsPlaying(controller)
    // No auto-hide timer (see FeedVideoStage): hiding the shell bars/rail around
    // a playing audio page left no reliable way back to them.
    val wave = remember(item.id) { waveformBuckets(item.id) }
    val visual = rememberArtworkVisual(artworkFile, ARTWORK_CARD_TARGET_PX)
    val ground = ambientGround(visual?.dominant)
    val currentChapter = controller?.let { c ->
        playQueue.getOrNull(c.currentMediaItemIndex)?.chapterIndex?.takeIf { it >= 0 }
    } ?: chapterIndexAt(chapters, progress.positionMs)
    val activeChapter = chapters.getOrNull(currentChapter)
    val hasChapters = chapters.isNotEmpty()
    val railClearance = if (chromeVisible) 72.dp else HavenSpacing.gutter
    val playerMeta = rememberPlayerMediaMetadata(controller)
    val matchesItem = controller?.let { playerMatchesItem(it, item.id) } == true
    val artistLabel = activeChapter?.artist?.takeIf { it.isNotBlank() }
        ?: if (matchesItem) playerMeta?.artist?.toString()?.takeIf { it.isNotBlank() } else null
    val useQueue = playQueue.isNotEmpty()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(ground),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .padding(top = HavenSpacing.lg, bottom = navClearance),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Prominent square album artwork, sized to leave generous room for the inline
            // track list when chapters exist and filling out heroically for single tracks.
            AudioArtwork(
                artwork = visual?.bitmap,
                playerArt = controller,
                itemId = item.id,
                modifier = Modifier.size(if (hasChapters) 172.dp else 256.dp),
            )

            Spacer(Modifier.height(HavenSpacing.md))

            // Album title and artist only. Which track is playing is shown by
            // the highlighted row in the track list below, not repeated here,
            // and there is no kind overline: the cover already says it.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HavenSpacing.gutter),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (artistLabel != null) {
                    Spacer(Modifier.height(HavenSpacing.xxs))
                    Text(
                        text = artistLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(HavenSpacing.md))

            WaveformSeekBar(
                progress = progress,
                wave = wave,
                onSeek = { ms -> controller?.seekTo(ms) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HavenSpacing.gutter),
            )

            Spacer(Modifier.height(HavenSpacing.sm))

            TransportControls(
                isPlaying = isPlaying,
                isBuffering = progress.isBuffering,
                enabled = controller != null,
                onToggle = {
                    controller?.let { player ->
                        if (player.isPlaying) player.pause() else player.play()
                    }
                },
                onReplay = { controller?.let { c -> c.seekTo((c.currentPosition - 10_000L).coerceAtLeast(0L)) } },
                onForward = { controller?.let { c -> c.seekTo(c.currentPosition + 10_000L) } },
                onPrevious = {
                    val c = controller
                    if (c != null && useQueue && c.hasPreviousMediaItem()) {
                        c.seekToPreviousMediaItem()
                    } else {
                        c?.seekTo(0L)
                    }
                },
                onNext = {
                    val c = controller
                    if (c != null && useQueue && c.hasNextMediaItem()) {
                        c.seekToNextMediaItem()
                    }
                },
            )

            SleepSpeedRow(
                sleepDeadlineMs = sleepDeadlineMs,
                playbackSpeed = playbackSpeed,
                onSleepTimerMinutes = onSleepTimerMinutes,
                onCyclePlaybackSpeed = onCyclePlaybackSpeed,
            )

            if (hasChapters) {
                val windowStart = if (chapters.size <= TRACK_PREVIEW_LIMIT) {
                    0
                } else {
                    val anchor = if (currentChapter >= 0) currentChapter else 0
                    (anchor - 1).coerceIn(0, chapters.size - TRACK_PREVIEW_LIMIT)
                }
                val previewEnd = (windowStart + TRACK_PREVIEW_LIMIT).coerceAtMost(chapters.size)
                val previewChapters = chapters.subList(windowStart, previewEnd)

                Spacer(Modifier.height(HavenSpacing.xs))
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = HavenSpacing.gutter, end = railClearance),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.72f),
                    border = BorderStroke(
                        HavenSpacing.hairline,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = HavenSpacing.sm, vertical = HavenSpacing.xs),
                    ) {
                        // No "Tracks" header: numbered rows in a card
                        // need no caption, and the page is already dense.
                        previewChapters.forEachIndexed { localIndex, chapter ->
                            val originalIndex = windowStart + localIndex
                            val current = originalIndex == currentChapter
                            val trackNum = chapter.trackNumber ?: (originalIndex + 1)
                            val durationMs = chapter.endMs?.takeIf { it > chapter.startMs }?.let { it - chapter.startMs }
                                ?: chapters.getOrNull(originalIndex + 1)?.startMs?.takeIf { it > chapter.startMs }?.let { it - chapter.startMs }
                            val trailingTime = if (durationMs != null) {
                                formatPlaybackTime(durationMs)
                            } else {
                                formatPlaybackTime(chapter.startMs)
                            }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable {
                                        val c = controller
                                        val queueIndex = playQueue.indexOfFirst {
                                            it.albumId == item.id && it.chapterIndex == originalIndex
                                        }
                                        if (c != null && useQueue && queueIndex >= 0) {
                                            c.seekTo(queueIndex, 0L)
                                        } else {
                                            c?.seekTo(chapter.startMs)
                                        }
                                    },
                                shape = MaterialTheme.shapes.small,
                                color = if (current) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                } else {
                                    Color.Transparent
                                },
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = HavenSpacing.sm, vertical = 6.dp),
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
                                        modifier = Modifier.weight(1f),
                                    )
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
                        }
                        if (chapters.size > TRACK_PREVIEW_LIMIT) {
                            TextButton(
                                onClick = onOpenTracks,
                                modifier = Modifier.align(Alignment.End),
                            ) {
                                Text(
                                    text = "Show all ${chapters.size} tracks",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))
            // No "Swipe for next" hint: the pager teaches itself on the
            // first swipe, and a permanent caption at the foot of every
            // song is exactly the layer this page does not need.
        }
    }
}

/** Image page: the staged photo downsampled to the screen, full-bleed. */
@Composable
private fun FeedImageStage(item: MediaItem, file: File) {
    // Window width, not screen width: identical fullscreen, correct in split-screen.
    val targetWidthPx = LocalWindowInfo.current.containerSize.width
    // Completed-but-null decode is a failure, not "still loading" (same pattern
    // as WatchScreen's ImageViewer/PdfPage): spin only while actually decoding.
    var decodeFailed by remember(file.absolutePath, targetWidthPx) { mutableStateOf(false) }
    var retryTick by remember(file.absolutePath, targetWidthPx) { mutableIntStateOf(0) }
    val bitmap by produceState<Bitmap?>(initialValue = null, file.absolutePath, targetWidthPx, retryTick) {
        val decoded = withContext(Dispatchers.Default) { decodeDownsampled(file, targetWidthPx) }
        decodeFailed = decoded == null
        value = decoded
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLowest),
        contentAlignment = Alignment.Center,
    ) {
        val decoded = bitmap
        if (decoded == null && decodeFailed) {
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
        } else if (decoded == null) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp))
        } else {
            Image(
                bitmap = decoded.asImageBitmap(),
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Document page: the first rendered page as the poster; the sheet hosts the full viewer. */
@Composable
private fun FeedDocumentStage(file: File) {
    val density = LocalDensity.current
    val windowWidthPx = LocalWindowInfo.current.containerSize.width
    val pageWidthPx = remember(windowWidthPx, density) {
        (windowWidthPx - with(density) { (HavenSpacing.gutter * 2).roundToPx() })
            .coerceAtLeast(320)
    }
    var openTick by remember(file.absolutePath) { mutableIntStateOf(0) }
    val document = remember(file.absolutePath, openTick) { PdfDocument.open(file) }
    DisposableEffect(document) {
        onDispose { document.getOrNull()?.close() }
    }
    val opened = document.getOrNull()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow),
        contentAlignment = Alignment.TopCenter,
    ) {
        if (opened == null) {
            // open() is synchronous: null here is a determinate failure, not a
            // wait - say so and offer the re-open instead of spinning forever.
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "Couldn't open this document",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { openTick++ }) {
                        Text("Try again")
                    }
                }
            }
        } else {
            var renderFailed by remember(file.absolutePath, pageWidthPx) { mutableStateOf(false) }
            var renderTick by remember(file.absolutePath, pageWidthPx) { mutableIntStateOf(0) }
            val page by produceState<Bitmap?>(
                initialValue = null,
                file.absolutePath,
                pageWidthPx,
                renderTick,
            ) {
                val rendered = withContext(Dispatchers.Default) { opened.renderPage(0, pageWidthPx) }
                renderFailed = rendered == null
                value = rendered
            }
            val rendered = page
            if (rendered == null && renderFailed) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f / 1.414f),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = "Couldn't preview this document",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                renderFailed = false
                                renderTick++
                            },
                        ) {
                            Text("Try again")
                        }
                    }
                }
            } else if (rendered == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f / 1.414f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp))
                }
            } else {
                Image(
                    bitmap = rendered.asImageBitmap(),
                    contentDescription = "First page",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/**
 * The details sheet: everything the viewer used to carry below the media — provenance,
 * chapters, read-only comments — plus the states that have no page of their own
 * (signature disclosure, premiere sheet, file export, full document). Playback itself stays
 * on the page behind the sheet, and the sheet does not repeat the page's title: it opens
 * with provenance, tracks and comments instead. This is the rail's one sheet, so there
 * is no separate Comments entry — comments are the section at its bottom.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FeedDetailsSheet(
    media: MediaItem,
    ready: WatchUiState.Ready?,
    chapters: List<AudioChapter>,
    diagnostics: List<String>,
    walletAddress: String?,
    enabledChains: Set<HavenChain>,
    shuffleMode: WatchViewModel.ShuffleMode,
    playQueue: List<QueueTrack>,
    viewModel: WatchViewModel,
    onClose: () -> Unit,
    onBuyToUnlock: ((MediaItem) -> Unit)? = null,
    followedOwners: Set<String> = emptySet(),
    chromeVisible: Boolean = true,
    onToggleChrome: () -> Unit = {},
    onHideItem: (MediaItem) -> Unit = {},
    onBlockOwner: (MediaItem) -> Unit = {},
) {
    val context = LocalContext.current
    val shuffleNotice by viewModel.shuffleNotice.collectAsState()
    val isDeviceIdentity by viewModel.isDeviceIdentity.collectAsState()
    val content = ready?.content
    val pumpFacts = media.premiereGate(current = (content as? ContentState.LockedPremiere)?.actual)
    val isPump = !media.feedLocked && pumpFacts != null && !pumpFacts.unlockable
    val effectiveKind = (content as? ContentState.Ready)?.presentationKind ?: media.kind

    val uploader = feedUploaderActions(media.owner, walletAddress)
    var menuOpen by remember(media.id, media.owner, walletAddress) { mutableStateOf(false) }
    var confirmingBlock by remember(media.id, media.owner, walletAddress) { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        OutlinedButton(
            modifier = Modifier.weight(1f, fill = false).heightIn(min = 48.dp),
            onClick = {
                onToggleChrome()
                onClose()
            },
        ) {
            Text(if (chromeVisible) "Immersive mode" else "Show controls")
        }
        Box {
            IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(48.dp)) {
                Icon(Icons.Default.MoreVert, contentDescription = "Feed options")
            }
            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text(if (effectiveKind == MediaKind.VIDEO) "Hide this video" else "Hide this item") },
                    onClick = {
                        menuOpen = false
                        onHideItem(media)
                    },
                )
                if (uploader.canBlock) {
                    DropdownMenuItem(
                        text = { Text("Block uploader") },
                        onClick = {
                            menuOpen = false
                            confirmingBlock = true
                        },
                    )
                }
            }
        }
    }
    if (confirmingBlock && uploader.canBlock) {
        AlertDialog(
            onDismissRequest = { confirmingBlock = false },
            title = { Text("Block ${shortAddress(media.owner)}?") },
            text = {
                Text("This hides their uploads and unfollows them. You can unblock them in Settings > Feed.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmingBlock = false
                    onBlockOwner(media)
                }) {
                    Text("Block uploader", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingBlock = false }) { Text("Cancel") }
            },
        )
    }

    when {
        isPump || content is ContentState.LockedPremiere -> {
            if (pumpFacts != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 640.dp),
                ) {
                    PremiereScreen(
                        media = media,
                        pump = pumpFacts,
                        onRetry = if (media.feedLocked) null else ({ viewModel.retry(media) }),
                        wallet = viewModel.walletSession,
                        walletAddress = walletAddress,
                        enabledChains = enabledChains,
                        // A buy landing in this sheet must resume playback here, not
                        // strand the reader on a still-locked page until they guess
                        // to swipe away and back (the full-screen viewer already does).
                        onTraded = { viewModel.onPremiereTraded(media) },
                        isDeviceWallet = isDeviceIdentity,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                // Locked premiere but the gate facts didn't resolve: never a bare
                // dead-end label - one tap re-runs the check that fills the sheet in.
                Column(
                    modifier = Modifier.padding(HavenSpacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Not unlocked yet",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(HavenSpacing.sm))
                    OutlinedButton(onClick = { viewModel.retry(media) }) {
                        Text("Try again")
                    }
                }
            }
        }

        content is ContentState.NeedsSignature -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp),
        ) {
            SignatureDisclosure(
                media = media,
                gateHeld = content.gateHeld,
                walletAddress = walletAddress,
                onUnlock = { viewModel.unlock(media) },
                onCancel = onClose,
                // The feed sheet used to strand non-holders here: signing
                // can't open it and there was no path to get the token.
                onBuyToUnlock = if (onBuyToUnlock != null &&
                    media.gate?.tokenAddress?.startsWith("0x") == true
                ) {
                    ({ onBuyToUnlock(media) })
                } else {
                    null
                },
            )
        }

        media.kind == MediaKind.FILE && (content == null || content is ContentState.Idle) -> Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 640.dp),
        ) {
            FileViewer(
                media = media,
                staged = null,
                viewModel = viewModel,
                walletAddress = walletAddress,
                diagnostics = diagnostics,
            )
        }

        content is ContentState.Ready && effectiveKind == MediaKind.FILE -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp),
            ) {
                FileViewer(
                    media = media,
                    staged = content.file,
                    viewModel = viewModel,
                    walletAddress = walletAddress,
                    diagnostics = diagnostics,
                )
            }
            CommentsSection(comments = ready?.comments ?: emptyList())
        }

        content is ContentState.Ready && effectiveKind == MediaKind.DOCUMENT -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 640.dp),
            ) {
                DocumentViewer(
                    media = media,
                    file = content.file,
                    walletAddress = walletAddress,
                    diagnostics = diagnostics,
                    onToggleFavourite = { viewModel.toggleFavourite(media) },
                    onShare = { shareMedia(context, media) },
                )
            }
            CommentsSection(comments = ready?.comments ?: emptyList())
        }

        else -> Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        ) {
            // No title here: the page behind the sheet already shows it, so the
            // sheet starts with the facts the page doesn't carry.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(HavenSpacing.sm))
                Text(
                    text = if (content is ContentState.Ready || content is ContentState.Streaming) {
                        "Decrypted on-device \u00b7 ${shortAddress(media.owner)}"
                    } else {
                        media.captionLine(walletAddress)
                    },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (uploader.canFollow) {
                    Spacer(Modifier.width(HavenSpacing.sm))
                    val following = media.owner.lowercase() in followedOwners
                    TextButton(onClick = { viewModel.toggleFollow(media.owner) }) {
                        Text(if (following) "Following" else "Follow")
                    }
                }
            }

            val isAudio = effectiveKind == MediaKind.AUDIO || media.kind == MediaKind.AUDIO
            if (isAudio && (content is ContentState.Ready || content is ContentState.Streaming)) {
                Spacer(Modifier.height(HavenSpacing.md))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
                ) {
                    OutlinedButton(onClick = { viewModel.toggleAlbumShuffle() }) {
                        Text(
                            if (shuffleMode == WatchViewModel.ShuffleMode.ALBUM) {
                                "Album shuffle: on"
                            } else {
                                "Shuffle album"
                            },
                        )
                    }
                    OutlinedButton(onClick = { viewModel.startGlobalShuffle() }) {
                        Text(
                            if (shuffleMode == WatchViewModel.ShuffleMode.GLOBAL) {
                                "Global shuffle: on"
                            } else {
                                "Shuffle all"
                            },
                        )
                    }
                }
                // Same dead-tap guard as the watch screen's audio viewer: an
                // empty on-device library must say why Shuffle all didn't start.
                shuffleNotice?.let { notice ->
                    LaunchedEffect(notice) {
                        delay(6_000)
                        viewModel.consumeShuffleNotice()
                    }
                    Text(
                        text = notice,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = HavenSpacing.xs),
                    )
                }
                if (chapters.isNotEmpty()) {
                    val serviceController by rememberServiceController()
                    val sheetProgress = rememberPlaybackProgress(serviceController)
                    val currentChapter = serviceController?.let { c ->
                        playQueue.getOrNull(c.currentMediaItemIndex)?.chapterIndex?.takeIf { it >= 0 }
                    } ?: chapterIndexAt(chapters, sheetProgress.positionMs)
                    ChapterList(
                        chapters = chapters,
                        currentIndex = currentChapter,
                        onSeek = { index, startMs ->
                            val c = serviceController
                            val queueIndex = playQueue.indexOfFirst {
                                it.albumId == media.id && it.chapterIndex == index
                            }
                            if (c != null && playQueue.isNotEmpty() && queueIndex >= 0) {
                                c.seekTo(queueIndex, 0L)
                            } else {
                                c?.seekTo(startMs)
                            }
                        },
                    )
                }
            }

            MediaMeta(
                media = media,
                walletAddress = walletAddress,
                attestation = ready?.attestation,
                onToggleFavourite = { viewModel.toggleFavourite(media) },
                onShare = { shareMedia(context, media) },
                showProvenance = false,
            )

            if (content is ContentState.Failed || content is ContentState.Idle) {
                if (content is ContentState.Failed) {
                    Text(
                        text = content.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(vertical = HavenSpacing.sm),
                    )
                }
                Button(onClick = { viewModel.retry(media) }) {
                    Text(if (content is ContentState.Failed) "Try again" else "Play")
                }
                Spacer(Modifier.height(HavenSpacing.sm))
            }

            if ((content is ContentState.Ready || content is ContentState.Streaming) && ready != null) {
                CommentsSection(comments = ready.comments)
            }
        }
    }
}

private const val POSTER_ARTWORK_PX = 1024
private const val TRACK_PREVIEW_LIMIT = 4

/** Double-tap seek deltas for the feed video stage: asymmetric podcast-style. */
private const val SEEK_FORWARD_MS = 60_000L
private const val SEEK_BACK_MS = 30_000L
private const val SEEK_HINT_MS = 900L
// (No CHROME_HIDE_MS any more: the auto-hide timer it fed was removed — see
// FeedVideoStage for why immersive mode was a one-way trap.)

/** Height the bottom sections bar occupies over the feed while chrome is visible. */
private val FEED_NAV_CLEARANCE = 88.dp

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
