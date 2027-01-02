package haven.mobile.feature.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.ErrorState
import haven.mobile.core.design.component.HavenSearchField
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.LibrarySkeleton
import haven.mobile.core.domain.FEED_LAUNCH_QUERY_KEY
import haven.mobile.core.domain.havenChain
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.WATCH_UNAVAILABLE_NOTICE_KEY
import haven.mobile.core.domain.WatchUnavailableNotice
import haven.mobile.core.domain.UNAVAILABLE_NOTICE_MILLIS
import haven.mobile.core.domain.unavailableReturnMessage
import haven.mobile.feature.identity.IdentityViewModel
import haven.mobile.feature.watch.DepositOnboardingPanel
import haven.mobile.feature.watch.FeedPager
import haven.mobile.feature.watch.TradePanel
import kotlinx.coroutines.delay

/**
 * The disconnected empty state's body. A failed reconnect must be visible here —
 * this screen is where the Reconnect action lives, so swallowing the identity
 * message would leave a tap that appears to do nothing. Pure, so the copy is tested.
 */
internal fun disconnectedBody(identityMessage: String?): String {
    val base = "Connect a wallet to load the content it has access to."
    val detail = identityMessage?.trim().orEmpty()
    return if (detail.isEmpty()) base else "$base $detail"
}

/**
 * The feed.
 *
 * The whole catalogue as a full-screen vertical pager, newest first: one media item
 * fills the screen, swipe up/down moves between items, and the settled page autoplays
 * (see `FeedPager` in feature-watch, which owns the pages, staging and players). The
 * wallet's holdings decide how much of an entry may be shown: a locked entry is a
 * type-only page — no title or artwork, because none of that is theirs to see until
 * they hold the gate asset.
 *
 * Reads one stream (the Room mirror), so it behaves the same on a train as on wifi.
 * Search and the kind filters sit behind the feed rail's Filters toggle, collapsed by
 * default so the page gets the screen; an active filter re-expands the header so the
 * narrowing is never invisible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    navController: NavController,
    // Immersive chrome state, hoisted to the app shell so the bottom sections bar
    // follows the same visibility as this screen's feed overlays.
    // The state deliberately lives above the pager: scrolling between items never
    // resets it, so a hidden bar stays hidden on the next page.
    chromeVisible: Boolean = true,
    onChromeToggle: () -> Unit = {},
    onChromeShow: () -> Unit = {},
    onChromeHide: () -> Unit = {},
    onChromeEffectiveChange: (Boolean) -> Unit = {},
    onFeedModeChange: (Boolean) -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
    identityViewModel: IdentityViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val displayMode by viewModel.displayMode.collectAsState()
    val selecting by viewModel.selecting.collectAsState()
    val selectedIds by viewModel.selectedIds.collectAsState()
    val keyReadyIds by viewModel.keyReadyIds.collectAsState()
    val batchPackState by viewModel.batchPackState.collectAsState()
    val walletAddress by viewModel.walletAddress.collectAsState()
    val enabledChains by viewModel.enabledChains.collectAsState()
    val isDeviceIdentity by viewModel.isDeviceIdentity.collectAsState()
    val deviceBackupConfirmed by viewModel.deviceBackupConfirmed.collectAsState()
    val identityState by identityViewModel.uiState.collectAsState()
    var headerExpanded by rememberSaveable { mutableStateOf(false) }
    var tradeItem by remember { mutableStateOf<MediaItem?>(null) }
    val density = LocalDensity.current
    var feedOverlayHeightDp by remember { mutableStateOf(88.dp) }

    val isFeedMode = displayMode == LibraryDisplayMode.FEED
    LaunchedEffect(isFeedMode) { onFeedModeChange(isFeedMode) }
    BackHandler(enabled = selecting) { viewModel.clearSelection() }
    val filtersActive = (uiState as? LibraryUiState.Ready)?.let { state ->
        state.query.isNotBlank() || state.category != LibraryCategory.ALL ||
            state.offlineOnly || state.favouritesOnly || state.followingOnly
    } == true
    LaunchedEffect(filtersActive) {
        if (filtersActive) headerExpanded = true
    }
    val unavailableNotice by viewModel.unavailableNotice.collectAsState()
    val currentEntry by navController.currentBackStackEntryAsState()
    val savedStateHandle = currentEntry?.savedStateHandle
    val unavailableReturn by remember(savedStateHandle) {
        savedStateHandle?.getStateFlow<WatchUnavailableNotice?>(
            WATCH_UNAVAILABLE_NOTICE_KEY,
            null,
        )
    }?.collectAsState() ?: remember { mutableStateOf<WatchUnavailableNotice?>(null) }
    LaunchedEffect(unavailableReturn) {
        val notice = unavailableReturn ?: return@LaunchedEffect
        viewModel.hideUnavailableItem(notice.itemId)
        savedStateHandle?.remove<WatchUnavailableNotice>(WATCH_UNAVAILABLE_NOTICE_KEY)
        viewModel.showUnavailableNotice(notice)
    }

    val readyState = uiState as? LibraryUiState.Ready
    val reconnectBanner = identityState.active != null && !identityState.isLive
    // Chrome is forced visible whenever something on screen needs acting on — a
    // collapsed header, a banner, or a non-feed state — so the immersive
    // toggle only ever hides chrome that is safe to hide. The shell's bottom
    // bar mirrors this effective state (see onChromeEffectiveChange).
    val forceChromeVisible = headerExpanded || filtersActive ||
        reconnectBanner || unavailableNotice != null ||
        readyState?.refreshError != null || readyState == null
    val effectiveChromeVisible = chromeVisible || forceChromeVisible
    LaunchedEffect(effectiveChromeVisible) { onChromeEffectiveChange(effectiveChromeVisible) }

    Box(modifier = Modifier.fillMaxSize()) {
        // No top bar at all in Feed mode: the feed is pure media. This overlay column only
        // ever holds transient surfaces — the sync status row, banners, and
        // the expanded filter header (each with its own background) — and
        // identity lives on the bottom bar's avatar tab. AnimatedVisibility
        // collapses it entirely so hiding chrome never resizes the pager.
        if (isFeedMode) {
        AnimatedVisibility(
            visible = effectiveChromeVisible,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .onSizeChanged { size ->
                    feedOverlayHeightDp = with(density) { size.height.toDp() }
                }
                .zIndex(2f),
            enter = fadeIn() + slideInVertically { -it / 3 },
            exit = fadeOut() + slideOutVertically { -it / 3 },
        ) {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {

                // Transient sync state (the old top-bar subtitle's syncing half):
                // counts persist in the filter header chips, so this row only
                // exists while a background check is running.
                run {
                    readyState?.takeIf { it.isSyncing }?.let { state ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                        ) {
                            Text(
                                text = listOfNotNull(
                                    if (state.totalCount > 0) "${state.totalCount} items · ${state.offlineCount} on device" else null,
                                    "Checking for new items",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (identityState.active != null && !identityState.isLive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Viewing ${identityState.active?.displayLabel} — reconnect to sign or unlock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { identityViewModel.reconnect() }, enabled = !identityState.working) {
                    Text("Reconnect")
                }
            }
        }

        unavailableNotice?.let { notice ->
            UnavailableNotice(
                message = unavailableReturnMessage(notice.title),
                onShowHidden = {
                    viewModel.showHiddenItems()
                    viewModel.dismissUnavailableNotice()
                },
                onDismiss = { viewModel.dismissUnavailableNotice() },
            )
        }

                readyState?.refreshError?.let { message ->
                    RefreshErrorBanner(message = message, onDismiss = { viewModel.dismissRefreshError() }, onRetry = { viewModel.refresh(userInitiated = true) })
                }

                if (headerExpanded) {
                    readyState?.let { state ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
                        ) {
                            LibraryHeader(
                                query = state.query,
                                counts = state.counts,
                                selected = state.category,
                                offlineOnly = state.offlineOnly,
                                offlineCount = state.offlineCount,
                                favouritesOnly = state.favouritesOnly,
                                favouriteCount = state.favouriteCount,
                                onQueryChange = viewModel::setQuery,
                                onCategoryChange = viewModel::selectCategory,
                                onToggleOffline = viewModel::toggleOfflineOnly,
                                onToggleFavourites = viewModel::toggleFavouritesOnly,
                                followingOnly = state.followingOnly,
                                followingCount = state.followingCount,
                                onToggleFollowing = viewModel::toggleFollowingOnly,
                                onClearFilters = viewModel::clearLibraryFilters,
                                matchCount = state.items.size,
                                onCollapse = { headerExpanded = false },
                            )
                        }
                    }
                }
                if ((readyState?.hiddenCount ?: 0) > 0) {
                    val state = readyState
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
                    ) {
                        TextButton(onClick = { viewModel.toggleShowHidden() }) {
                            Text(
                                if (state?.showHidden == true) {
                                    "Showing ${state.hiddenCount} hidden — tap to hide"
                                } else {
                                    "Show ${state?.hiddenCount ?: 0} hidden"
                                },
                            )
                        }
                    }
                }
            }
        }
        }

        when (val state = uiState) {
            LibraryUiState.Loading -> if (!isFeedMode) {
                Column(modifier = Modifier.fillMaxSize()) {
                    HavenTopBar(title = "Library")
                    LibrarySkeleton()
                }
            } else {
                LibrarySkeleton(
                    modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                )
            }

            LibraryUiState.Disconnected -> if (!isFeedMode) {
                Column(modifier = Modifier.fillMaxSize()) {
                    HavenTopBar(title = "Library")
                    EmptyState(
                        icon = Icons.Default.LibraryAddCheck,
                        title = "No wallet connected",
                        body = disconnectedBody(identityState.message),
                        actionLabel = if (identityState.active != null) "Reconnect wallet" else "Connect wallet",
                        onAction = {
                            if (identityState.active != null) {
                                identityViewModel.reconnect()
                            } else {
                                navController.navigate("onboarding") { launchSingleTop = true }
                            }
                        },
                    )
                }
            } else {
                EmptyState(
                    icon = Icons.Default.LibraryAddCheck,
                    title = "No wallet connected",
                    body = disconnectedBody(identityState.message),
                    actionLabel = if (identityState.active != null) "Reconnect wallet" else "Connect wallet",
                    onAction = {
                        if (identityState.active != null) {
                            identityViewModel.reconnect()
                        } else {
                            navController.navigate("onboarding") { launchSingleTop = true }
                        }
                    },
                    modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                )
            }

            is LibraryUiState.Error -> if (!isFeedMode) {
                Column(modifier = Modifier.fillMaxSize()) {
                    HavenTopBar(title = "Library")
                    ErrorState(
                        title = "Couldn't open your library",
                        message = state.message,
                        onRetry = { viewModel.retry() },
                    )
                }
            } else {
                ErrorState(
                    title = "Couldn't open your library",
                    message = state.message,
                    modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                    onRetry = { viewModel.retry() },
                )
            }

            is LibraryUiState.Ready -> {
                val onTradeLocked: (MediaItem) -> Unit = { item ->
                    if (item.lockedUnlockTarget() is LockedUnlockTarget.Launches) {
                        navController.openTradingFor(item)
                    } else {
                        tradeItem = item
                    }
                }
                // Empty because the holdings-only setting hid every locked row.
                val holdingsEmpty = state.onlyHeld && state.query.isBlank() &&
                    !state.offlineOnly && !state.favouritesOnly && !state.followingOnly
                // Empty because Settings switched the remaining kinds off.
                val typesEmpty = state.feedMediaKinds.size < MediaKind.entries.size &&
                    state.query.isBlank() && !state.offlineOnly && !state.favouritesOnly &&
                    !state.followingOnly && !holdingsEmpty
                // A category miss says nothing about the rest of the library. Broaden
                // this view before offering a change to a saved visibility preference.
                val narrowCategory = state.category != LibraryCategory.ALL
                val emptyBody = when {
                    narrowCategory && state.query.isNotBlank() ->
                        "No matches in ${state.category.label.lowercase()}. Try the same search across all categories."
                    narrowCategory ->
                        "No items match in ${state.category.label.lowercase()}. Try all categories."
                    state.favouritesOnly && state.followingOnly && state.query.isBlank() && !state.offlineOnly ->
                        "No favourites from publishers you follow match these filters."
                    holdingsEmpty ->
                        "Your wallet doesn't hold anything here yet, and locked items " +
                            "are hidden. Turn off \u201cShow only what I hold\u201d in Settings " +
                            "to browse the full feed. Access follows what you hold: " +
                            "hold a community's asset (Trade on a locked item) and its " +
                            "archive opens; pass it on and access ends \u2014 there is nothing " +
                            "to sign up for, and no fee to open what you already hold."
                    state.followingOnly && state.query.isBlank() && !state.offlineOnly ->
                        "Not following anyone yet. Open something and tap Follow " +
                            "there \u2014 that publisher's items collect here, on this device only."
                    typesEmpty ->
                        "Nothing here matches the media types shown in Settings. " +
                            "Enable more types there, or show all of them here."
                    state.favouritesOnly && state.query.isBlank() && !state.offlineOnly ->
                        "Nothing hearted yet. Tap the heart on anything in the feed " +
                            "and it is kept here, on this device only."
                    state.offlineOnly && state.query.isBlank() ->
                        "No complete downloads match these filters. Partial downloads appear in the full library."
                    seenHiddenExplainsEmpty(
                        hideSeen = state.hideSeen,
                        queryBlank = state.query.isBlank(),
                        offlineOnly = state.offlineOnly,
                        favouritesOnly = state.favouritesOnly,
                        followingOnly = state.followingOnly,
                    ) ->
                        "You've opened everything here, and opened items are hidden. " +
                            "Show opened items again to keep browsing."
                    state.query.isBlank() ->
                        "Nothing in ${state.category.label.lowercase()} in this library."
                    else ->
                        "Nothing matches \u201c${state.query}\u201d in ${state.category.label.lowercase()}."
                }
                val seenHiddenEmpty = seenHiddenExplainsEmpty(
                    hideSeen = state.hideSeen,
                    queryBlank = state.query.isBlank(),
                    offlineOnly = state.offlineOnly,
                    favouritesOnly = state.favouritesOnly,
                    followingOnly = state.followingOnly,
                )
                val emptyActionLabel = when {
                    narrowCategory -> "All categories"
                    holdingsEmpty -> "Show everything"
                    typesEmpty -> "Show all types"
                    seenHiddenEmpty -> "Show opened items"
                    state.offlineOnly -> "Include other items"
                    else -> "Clear filters"
                }
                val onEmptyAction: () -> Unit = {
                    if (narrowCategory) {
                        viewModel.selectCategory(LibraryCategory.ALL)
                    } else if (holdingsEmpty) {
                        viewModel.showEverything()
                    } else if (typesEmpty) {
                        viewModel.showAllMediaTypes()
                    } else if (seenHiddenEmpty) {
                        viewModel.showOpenedItems()
                    } else if (state.offlineOnly) {
                        viewModel.toggleOfflineOnly()
                    } else {
                        viewModel.clearLibraryFilters()
                    }
                }

                if (!isFeedMode) {
                    LibraryShelfContent(
                        state = state,
                        displayMode = displayMode,
                        walletAddress = walletAddress,
                        selecting = selecting,
                        selectedIds = selectedIds,
                        keyReadyIds = keyReadyIds,
                        batchPackState = batchPackState,
                        reconnectBannerLabel = identityState.active
                            ?.takeIf { !identityState.isLive }
                            ?.displayLabel,
                        reconnectWorking = identityState.working,
                        onReconnect = { identityViewModel.reconnect() },
                        unavailableMessage = unavailableNotice?.let { unavailableReturnMessage(it.title) },
                        onShowHiddenFromNotice = {
                            viewModel.showHiddenItems()
                            viewModel.dismissUnavailableNotice()
                        },
                        onDismissUnavailable = { viewModel.dismissUnavailableNotice() },
                        onDismissRefreshError = { viewModel.dismissRefreshError() },
                        onQueryChange = viewModel::setQuery,
                        onCategoryChange = viewModel::selectCategory,
                        onToggleOffline = viewModel::toggleOfflineOnly,
                        onToggleFavourites = viewModel::toggleFavouritesOnly,
                        onToggleFollowing = viewModel::toggleFollowingOnly,
                        onClearFilters = viewModel::clearLibraryFilters,
                        onToggleShowHidden = viewModel::toggleShowHidden,
                        onToggleLayout = viewModel::toggleShelfLayout,
                        onSwitchToFeed = { viewModel.setDisplayMode(LibraryDisplayMode.FEED) },
                        onRefresh = { viewModel.refresh(userInitiated = true) },
                        onOpenItem = { item ->
                            navController.navigate("watch/${item.id}") {
                                launchSingleTop = true
                            }
                        },
                        onTradeLocked = onTradeLocked,
                        onToggleFavouriteItem = viewModel::toggleFavourite,
                        onEnterSelection = viewModel::enterSelection,
                        onToggleSelectItem = viewModel::toggleSelected,
                        onSelectAllVisible = viewModel::toggleSelectAllVisible,
                        onClearSelection = viewModel::clearSelection,
                        onHideSelected = viewModel::hideSelected,
                        onRequestOfflinePack = viewModel::requestOfflinePack,
                        onConfirmOfflinePack = viewModel::confirmOfflinePack,
                        onCancelOfflinePack = viewModel::cancelOfflinePack,
                        onDismissBatchResult = viewModel::dismissBatchResult,
                        onEmptyAction = onEmptyAction,
                        emptyBody = emptyBody,
                        emptyActionLabel = emptyActionLabel,
                    )
                } else {
                    // Refresh errors, the expanded filter header, and the hidden-items
                    // affordance live in the overlaid top chrome above — not in flow —
                    // so they never resize the feed.
                    Box(modifier = Modifier.fillMaxSize()) {
                        when {
                            state.totalCount == 0 -> EmptyState(
                                icon = Icons.Default.LibraryAddCheck,
                                title = "Nothing published yet",
                                body = "The feed is the whole public catalogue, newest first. " +
                                    "Nothing is in it yet. Refresh to check again, or browse the shelf.",
                                actionLabel = "Refresh",
                                onAction = { viewModel.refresh(userInitiated = true) },
                                secondaryActionLabel = "Browse shelf",
                                onSecondaryAction = { viewModel.openShelf() },
                                modifier = Modifier.padding(
                                    top = if (effectiveChromeVisible) feedOverlayHeightDp.coerceAtLeast(88.dp) else 88.dp,
                                    bottom = 96.dp,
                                ),
                            )

                            state.items.isEmpty() -> EmptyState(
                                icon = Icons.Default.SearchOff,
                                title = "No matches",
                                body = emptyBody,
                                actionLabel = emptyActionLabel,
                                modifier = Modifier.padding(
                                    top = if (effectiveChromeVisible) feedOverlayHeightDp.coerceAtLeast(88.dp) else 88.dp,
                                    bottom = 96.dp,
                                ),
                                onAction = onEmptyAction,
                            )

                            else -> FeedPager(
                                items = state.items,
                                hiddenIds = if (state.showHidden) emptySet() else state.hiddenIds,
                                blockedOwners = state.blockedOwners,
                                // The pager's snapshot refreshes when the filter signature
                                // changes (or a refresh grows the catalogue); a seen item
                                // leaving the filtered list mid-swipe must not move the page.
                                snapshotKey = listOf(
                                    state.query,
                                    state.category.name,
                                    state.offlineOnly.toString(),
                                    state.favouritesOnly.toString(),
                                    state.followingOnly.toString(),
                                    state.showHidden.toString(),
                                    state.onlyHeld.toString(),
                                    state.hideSeen.toString(),
                                    // Identity is part of the signature: an unlocked snapshot
                                    // from the previous wallet must never render under the next.
                                    walletAddress.orEmpty(),
                                    state.feedMediaKinds.map { it.name }.sorted().joinToString(","),
                                ).joinToString("|"),
                                onTrade = onTradeLocked,
                                modifier = Modifier.fillMaxSize(),
                                chromeVisible = effectiveChromeVisible,
                                onToggleChrome = onChromeToggle,
                                onShowChrome = onChromeShow,
                                onHideChrome = onChromeHide,
                                isRefreshing = state.isRefreshing,
                                onRefreshRequest = { viewModel.refresh(userInitiated = true) },
                                onToggleFilters = { headerExpanded = !headerExpanded },
                                filtersHighlighted = headerExpanded || filtersActive,
                                onOpenShelf = { viewModel.openShelf() },
                                onHideItem = { viewModel.hideItem(it.id) },
                                onBlockOwner = { viewModel.blockOwner(it.owner) },
                            )
                        }
                    }
                }
                tradeItem?.let { item ->
                    ModalBottomSheet(
                        onDismissRequest = { tradeItem = null },
                        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                    ) {
                        // Scrollable: with the amount keyboard up the sheet's
                        // window shrinks and a fixed column clips the Buy button
                        // off the bottom while the reader is typing.
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
                        ) {
                            Text(
                                text = "Trade",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Spacer(Modifier.height(HavenSpacing.sm))
                            val gate = item.gate
                            val chain = gate?.havenChain()
                            if (gate == null || chain == null) {
                                Text(
                                    text = "This item has no tradable gate token.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = gate.tokenAddress,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(HavenSpacing.md))
                                if (walletAddress != null && isDeviceIdentity) {
                                    // Locked-item tap is the intent: guide the
                                    // deposit instead of a trade this key can't send.
                                    DepositOnboardingPanel(
                                        address = walletAddress!!,
                                        chain = chain,
                                        tokenAddress = gate.tokenAddress,
                                        requiredUnits = gate.threshold.toLong().coerceAtLeast(0)
                                            .let { java.math.BigInteger.valueOf(it) },
                                        estimatedBaseWei = null,
                                        canTradeFromThisWallet = false,
                                        itemTitle = item.title,
                                        showBackupReminder = !deviceBackupConfirmed,
                                        onOpenBackup = { navController.navigate("settings") },
                                        onSatisfied = {
                                            tradeItem = null
                                            viewModel.refresh(userInitiated = true)
                                            navController.navigate("watch/${item.id}") {
                                                launchSingleTop = true
                                            }
                                        },
                                    )
                                } else if (walletAddress != null) {
                                    TradePanel(
                                        wallet = viewModel.walletSession,
                                        address = walletAddress!!,
                                        tokenChain = chain,
                                        enabledChains = enabledChains,
                                        tokenAddress = gate.tokenAddress,
                                        modifier = Modifier.fillMaxWidth(),
                                        onTraded = { viewModel.refresh(userInitiated = true) },
                                    )
                                } else {
                                    Text(
                                        text = "Connect a wallet to trade.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.height(HavenSpacing.lg))
                        }
                    }
                }
            }
        }
    }
}

/**
 * A locked card's chest, Launches arm: a premiere switches to the Launches
 * tab, which also receives the gate token as its search (regular gates open
 * the in-app Uniswap trade sheet instead — see [lockedUnlockTarget]).
 * gate token as its search, handed over through the destination's saved-state handle —
 * the same mechanism the viewer uses to return its unavailable notice here — because a
 * reader facing a type-only locked card has no title to search by themselves.
 */
private fun NavController.openTradingFor(item: MediaItem) {
    fun NavController.switchTab(route: String) {
        navigate(route) {
            popUpTo(graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // Only the Launches arm still navigates: regular-gate trades open the
    // in-app Uniswap sheet (tradeItem in LibraryScreen) instead of a tab.
    val target = item.lockedUnlockTarget() as? LockedUnlockTarget.Launches ?: return
    switchTab("launches")
    val query = target.query
    if (!query.isNullOrBlank()) {
        runCatching { getBackStackEntry("launches") }.getOrNull()
            ?.savedStateHandle?.set(FEED_LAUNCH_QUERY_KEY, query)
    }
}

/**
 * Search, an offline filter, and kind filters.
 *
 * Counts live on the chips so an empty category is visible before tapping it, and the offline chip
 * carries its own count — the answer to "how much of this works on the train" without leaving.
 */
@Composable
internal fun LibraryHeader(
    query: String,
    counts: Map<LibraryCategory, Int>,
    selected: LibraryCategory,
    offlineOnly: Boolean,
    offlineCount: Int,
    favouritesOnly: Boolean,
    favouriteCount: Int,
    onQueryChange: (String) -> Unit,
    onCategoryChange: (LibraryCategory) -> Unit,
    onToggleOffline: () -> Unit,
    onToggleFavourites: () -> Unit,
    followingOnly: Boolean,
    followingCount: Int,
    onToggleFollowing: () -> Unit,
    onClearFilters: () -> Unit,
    matchCount: Int,
    onCollapse: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter),
    ) {
        // Collapse lives in the header itself when floating over the feed: while
        // searching, the keyboard covers the feed rail, so the rail's Filters toggle
        // must not be the only way back out. In the Archive Shelf the header is fixed
        // above the scroll. Only show a reset there when something is active.
        val filtered = query.isNotBlank() || selected != LibraryCategory.ALL ||
            offlineOnly || favouritesOnly || followingOnly
        if (onCollapse != null || filtered) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (filtered) {
                    Text(
                        text = if (matchCount == 1) "1 match" else "$matchCount matches",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onClearFilters) { Text("Clear filters") }
                }
                if (onCollapse != null) {
                    TextButton(onClick = onCollapse) { Text("Done") }
                }
            }
        }
        HavenSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "Search this library",
        )
        Spacer(Modifier.height(HavenSpacing.md))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
        ) {
            // Residency first: it is a different axis from kind, and the one a reader reaches for
            // when the signal drops.
            FilterChip(
                selected = offlineOnly,
                onClick = onToggleOffline,
                label = {
                    Text(
                        text = if (offlineCount > 0) "On device $offlineCount" else "On device",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.CloudDone,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )

            // Hearts second: a local bookmark axis, like Offline, counted on the chip.
            FilterChip(
                selected = favouritesOnly,
                onClick = onToggleFavourites,
                label = {
                    Text(
                        text = if (favouriteCount > 0) "Favourites $favouriteCount" else "Favourites",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (favouritesOnly) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )

            // Following third: publishers, not items — the persistent form of
            // publisher search (follow from a playing item's meta or Details).
            FilterChip(
                selected = followingOnly,
                onClick = onToggleFollowing,
                label = {
                    Text(
                        text = if (followingCount > 0) "Following $followingCount" else "Following",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.PersonAdd,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )

            LibraryCategory.entries.forEach { category ->
                val count = counts[category] ?: 0
                FilterChip(
                    selected = category == selected,
                    onClick = { onCategoryChange(category) },
                    enabled = count > 0 || category == LibraryCategory.ALL,
                    label = {
                        Text(
                            text = if (count > 0) "${category.label} $count" else category.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }
        Spacer(Modifier.height(HavenSpacing.md))
    }
}

/**
 * A transient automatically-dismissing notice for a suppressed row. It keeps
 * the reader oriented after the viewer returns, names the recovery path, and
 * then clears itself without another tap.
 */
@Composable
internal fun UnavailableNotice(
    message: String,
    onShowHidden: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(message) {
        delay(UNAVAILABLE_NOTICE_MILLIS)
        onDismiss()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(HavenSpacing.sm))
            TextButton(onClick = onShowHidden) { Text("Show hidden") }
            IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * A failed refresh is not a failed screen: the mirror is still valid, so this is a dismissible
 * banner rather than an error state that throws the list away.
 */
@Composable
internal fun RefreshErrorBanner(
    message: String,
    onDismiss: () -> Unit,
    /** Retry affordance: the banner names the recovery path, so it offers it. */
    onRetry: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = HavenSpacing.sm)) {
                Text(
                    text = "Showing cached library",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            if (onRetry != null) {
                TextButton(onClick = onRetry) { Text("Retry") }
            }
            IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
