package haven.mobile.feature.library

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import haven.mobile.core.design.HavenSpacing
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.HavenTopBar
import haven.mobile.core.design.component.LockedMediaCard
import haven.mobile.core.design.component.LockedMediaRow
import haven.mobile.core.design.component.MediaCard
import haven.mobile.core.design.component.MediaRow
import haven.mobile.core.design.component.formatBytes
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.SIGN_DISCLOSURE_GUARANTEES
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.captionLine
import haven.mobile.core.domain.shareUrl

/**
 * Archive Shelf: the dense 2-column Grid / List browser over the same local-first catalogue
 * as the full-screen feed, plus multi-select Offline Pack preparation (`Unlock keys` and
 * `Save offline`).
 *
 * Matches `design/screens/library.md`:
 *  - Top bar with total/offline residency subtitle, layout toggle (Grid ⇄ List), multi-select
 *    toggle, refresh action, and a one-tap return to the full-screen feed pager.
 *  - Fixed search + residency/bookmark/kind filter chips above the scroll.
 *  - Type-only [LockedMediaCard] / [LockedMediaRow] for locked entries (zero metadata leak).
 *  - Local download and unlock readiness per item.
 *  - Persistent bottom selection bar when items are checked, disclosing the exact wallet
 *    signature count before any prompt fires.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryShelfContent(
    state: LibraryUiState.Ready,
    displayMode: LibraryDisplayMode,
    walletAddress: String?,
    selecting: Boolean,
    selectedIds: Set<String>,
    localUnlocks: Map<String, haven.mobile.core.domain.LocalUnlock>,
    batchPackState: BatchPackState,
    reconnectBannerLabel: String?,
    reconnectWorking: Boolean,
    onReconnect: () -> Unit,
    unavailableMessage: String?,
    onShowHiddenFromNotice: () -> Unit,
    onDismissUnavailable: () -> Unit,
    onDismissRefreshError: () -> Unit,
    onQueryChange: (String) -> Unit,
    onCategoryChange: (LibraryCategory) -> Unit,
    onToggleOffline: () -> Unit,
    onToggleFavourites: () -> Unit,
    onToggleFollowing: () -> Unit,
    onClearFilters: () -> Unit,
    onToggleShowHidden: () -> Unit,
    onToggleLayout: () -> Unit,
    onSwitchToFeed: () -> Unit,
    onRefresh: () -> Unit,
    onOpenItem: (MediaItem) -> Unit,
    onTradeLocked: (MediaItem) -> Unit,
    onToggleFavouriteItem: (String) -> Unit,
    onEnterSelection: (String?) -> Unit,
    onToggleSelectItem: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onHideSelected: () -> Unit,
    onRequestOfflinePack: (OfflinePackIntent) -> Unit,
    onConfirmOfflinePack: () -> Unit,
    onCancelOfflinePack: () -> Unit,
    onDismissBatchResult: () -> Unit,
    onEmptyAction: () -> Unit,
    emptyBody: String,
    emptyActionLabel: String,
) {
    val context = LocalContext.current
    // A narrowing search/filter while scrolled deep would strand the viewport
    // at a clamped index: jump to the first match in whichever layout shows.
    val shelfListState = rememberLazyListState()
    val shelfGridState = rememberLazyGridState()
    // Keep the restored position on entry and on background library refreshes.
    val filterKey = listOf(state.query, state.category.name, state.offlineOnly.toString(),
        state.favouritesOnly.toString(), state.followingOnly.toString())
    var previousFilters by rememberSaveable { mutableStateOf(filterKey) }
    LaunchedEffect(filterKey) {
        if (filterKey != previousFilters) {
            previousFilters = filterKey
            shelfListState.requestScrollToItem(0)
            shelfGridState.requestScrollToItem(0)
        }
    }
    val subtitle = buildList {
        if (state.totalCount > 0) {
            add("${state.totalCount} items \u00b7 ${state.offlineCount} on device")
        }
        if (state.isSyncing) add("Checking for new items")
    }.joinToString(" \u00b7 ").takeIf { it.isNotEmpty() }

    Column(modifier = Modifier.fillMaxSize()) {
        if (selecting) {
            HavenTopBar(
                title = "${selectedIds.size} selected",
                subtitle = "Tap unlocked items to include them in this batch",
                onBack = onClearSelection,
                actions = {
                    IconButton(onClick = onSelectAllVisible) {
                        Icon(
                            imageVector = Icons.Default.SelectAll,
                            contentDescription = "Select all unlocked items",
                        )
                    }
                    if (selectedIds.isNotEmpty()) {
                        IconButton(onClick = onHideSelected) {
                            Icon(
                                imageVector = Icons.Default.VisibilityOff,
                                contentDescription = "Hide selected items",
                            )
                        }
                    }
                },
            )
        } else {
            HavenTopBar(
                title = "Library",
                subtitle = subtitle,
                actions = {
                    IconButton(onClick = onSwitchToFeed) {
                        Icon(
                            imageVector = Icons.Default.PlayCircleOutline,
                            contentDescription = "Switch to feed view",
                        )
                    }
                    IconButton(onClick = onToggleLayout) {
                        val isGrid = displayMode != LibraryDisplayMode.LIST
                        Icon(
                            imageVector = if (isGrid) Icons.AutoMirrored.Filled.ViewList else Icons.Default.GridView,
                            contentDescription = if (isGrid) "Switch to list view" else "Switch to grid view",
                        )
                    }
                    IconButton(
                        onClick = { onEnterSelection(null) },
                        enabled = state.items.any { !it.feedLocked },
                    ) {
                        Icon(
                            imageVector = Icons.Default.Checklist,
                            contentDescription = "Select items for offline pack",
                        )
                    }
                    IconButton(onClick = onRefresh, enabled = !state.isRefreshing) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh library",
                        )
                    }
                },
            )
        }

        if (state.isRefreshing || state.isSyncing) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }

        if (reconnectBannerLabel != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Viewing $reconnectBannerLabel \u2014 reconnect to sign or unlock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onReconnect, enabled = !reconnectWorking) {
                    Text("Reconnect")
                }
            }
        }

        if (unavailableMessage != null) {
            UnavailableNotice(
                message = unavailableMessage,
                onShowHidden = onShowHiddenFromNotice,
                onDismiss = onDismissUnavailable,
            )
        }

        state.refreshError?.let { err ->
            RefreshErrorBanner(message = err, onDismiss = onDismissRefreshError, onRetry = onRefresh)
        }

        BatchPackBanner(
            state = batchPackState,
            onCancel = onCancelOfflinePack,
            onDismiss = onDismissBatchResult,
        )

        LibraryHeader(
            query = state.query,
            counts = state.counts,
            selected = state.category,
            offlineOnly = state.offlineOnly,
            offlineCount = state.offlineCount,
            favouritesOnly = state.favouritesOnly,
            favouriteCount = state.favouriteCount,
            onQueryChange = onQueryChange,
            onCategoryChange = onCategoryChange,
            onToggleOffline = onToggleOffline,
            onToggleFavourites = onToggleFavourites,
            followingOnly = state.followingOnly,
            followingCount = state.followingCount,
            onToggleFollowing = onToggleFollowing,
            onClearFilters = onClearFilters,
            matchCount = state.items.size,
            onCollapse = null,
        )

        if (state.hiddenCount > 0) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = HavenSpacing.gutter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onToggleShowHidden) {
                    Text(
                        if (state.showHidden) {
                            "Showing ${state.hiddenCount} hidden \u2014 tap to hide"
                        } else {
                            "Show ${state.hiddenCount} hidden"
                        },
                    )
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            when {
                state.totalCount == 0 -> EmptyState(
                    icon = Icons.Default.LibraryAddCheck,
                    title = "Nothing published yet",
                    body = "The archive is the whole public catalogue, newest first. " +
                        "Nothing has been published to it yet. Refresh to check again.",
                    actionLabel = "Refresh",
                    onAction = onRefresh,
                )

                state.items.isEmpty() -> EmptyState(
                    icon = Icons.Default.SearchOff,
                    title = "No matches",
                    body = emptyBody,
                    actionLabel = emptyActionLabel,
                    onAction = onEmptyAction,
                )

                else -> PullToRefreshBox(
                    isRefreshing = state.isRefreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    if (displayMode == LibraryDisplayMode.LIST) {
                        LazyColumn(
                            state = shelfListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = HavenSpacing.xxl),
                        ) {
                            items(items = state.items, key = { it.id }) { item ->
                                if (item.feedLocked) {
                                    LockedMediaRow(
                                        kind = item.kind,
                                        onUnlockClick = { onTradeLocked(item) },
                                    )
                                } else {
                                    val artFile = remember(item.id) {
                                        artworkFileFor(context.cacheDir, item.id)
                                    }
                                    MediaRow(
                                        item = item,
                                        onClick = {
                                            if (selecting) onToggleSelectItem(item.id)
                                            else onOpenItem(item)
                                        },
                                        onLongClick = {
                                            if (selecting) onToggleSelectItem(item.id)
                                            else onEnterSelection(item.id)
                                        },
                                        selected = if (selecting) item.id in selectedIds else null,
                                        caption = item.captionLine(walletAddress),
                                        unlock = localUnlocks[item.id],
                                        artworkFile = artFile,
                                    )
                                }
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = HavenSpacing.gutter),
                                    thickness = HavenSpacing.hairline,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                )
                            }
                        }
                    } else {
                        LazyVerticalGrid(
                            state = shelfGridState,
                            columns = GridCells.Fixed(2),
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = HavenSpacing.gutter,
                                end = HavenSpacing.gutter,
                                top = HavenSpacing.xs,
                                bottom = HavenSpacing.xxl,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.md),
                            verticalArrangement = Arrangement.spacedBy(HavenSpacing.md),
                        ) {
                            items(items = state.items, key = { it.id }) { item ->
                                if (item.feedLocked) {
                                    LockedMediaCard(
                                        kind = item.kind,
                                        onUnlockClick = { onTradeLocked(item) },
                                    )
                                } else {
                                    val artFile = remember(item.id) {
                                        artworkFileFor(context.cacheDir, item.id)
                                    }
                                    MediaCard(
                                        item = item,
                                        onClick = {
                                            if (selecting) onToggleSelectItem(item.id)
                                            else onOpenItem(item)
                                        },
                                        onLongClick = {
                                            if (selecting) onToggleSelectItem(item.id)
                                            else onEnterSelection(item.id)
                                        },
                                        selected = if (selecting) item.id in selectedIds else null,
                                        unlock = localUnlocks[item.id],
                                        artworkFile = artFile,
                                        onToggleFavourite = if (selecting) null else ({ onToggleFavouriteItem(item.id) }),
                                        onShareClick = if (selecting) null else ({ shareShelfItem(context, item) }),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (selecting) {
            SelectionActionBar(
                selectedCount = selectedIds.size,
                busy = batchPackState is BatchPackState.Running,
                onUnlockKeys = { onRequestOfflinePack(OfflinePackIntent.UNLOCK_KEYS) },
                onSaveOffline = { onRequestOfflinePack(OfflinePackIntent.STAGE_OFFLINE) },
            )
        }
    }

    val confirming = batchPackState as? BatchPackState.Confirming
    if (confirming != null) {
        OfflinePackConfirmDialog(
            plan = confirming.plan,
            onConfirm = onConfirmOfflinePack,
            onDismiss = onCancelOfflinePack,
        )
    }
}

@Composable
private fun SelectionActionBar(
    selectedCount: Int,
    busy: Boolean,
    onUnlockKeys: () -> Unit,
    onSaveOffline: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(HavenSpacing.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(
                onClick = onUnlockKeys,
                enabled = selectedCount > 0 && !busy,
                contentPadding = PaddingValues(horizontal = HavenSpacing.sm, vertical = HavenSpacing.sm),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = HavenSpacing.touchTarget),
            ) {
                Icon(
                    imageVector = Icons.Default.LockOpen,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(HavenSpacing.xs))
                Text("Unlock keys")
            }
            Button(
                onClick = onSaveOffline,
                enabled = selectedCount > 0 && !busy,
                contentPadding = PaddingValues(horizontal = HavenSpacing.sm, vertical = HavenSpacing.sm),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = HavenSpacing.touchTarget),
            ) {
                Icon(
                    imageVector = Icons.Default.CloudDownload,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(HavenSpacing.xs))
                Text("Save offline")
            }
        }
    }
}

@Composable
private fun BatchPackBanner(
    state: BatchPackState,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
) {
    when (state) {
        BatchPackState.Idle, is BatchPackState.Confirming -> Unit

        is BatchPackState.Running -> Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.xs),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(modifier = Modifier.padding(HavenSpacing.md)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = state.progressHeadline(),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        if (state.failed > 0) {
                            Text(
                                text = "${state.completed - state.failed} saved · ${state.failed} failed",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        state.currentTitle?.let { title ->
                            Text(
                                text = title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(onClick = onCancel) { Text("Cancel") }
                }
                Spacer(Modifier.height(HavenSpacing.xs))
                if (state.total > 0 && state.completed > 0) {
                    val fraction = (state.completed.toFloat() / state.total.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    )
                } else {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    )
                }
            }
        }

        is BatchPackState.Finished -> {
            val headline = state.resultHeadline()
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.xs),
                shape = MaterialTheme.shapes.small,
                color = if (state.failed > 0 && state.succeeded == 0) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
            ) {
                Row(
                    modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = HavenSpacing.sm),
                    ) {
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.titleSmall,
                            color = if (state.failed > 0 && state.succeeded == 0) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                        state.firstError?.let { err ->
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (state.failed > 0 && state.succeeded == 0) {
                                    MaterialTheme.colorScheme.onErrorContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Dismiss",
                            tint = if (state.failed > 0 && state.succeeded == 0) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflinePackConfirmDialog(
    plan: OfflinePackPlan,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val title = if (plan.intent == OfflinePackIntent.STAGE_OFFLINE) {
        "Save ${plan.items.size} ${if (plan.items.size == 1) "item" else "items"} for offline?"
    } else {
        "Unlock keys for ${plan.items.size} ${if (plan.items.size == 1) "item" else "items"}?"
    }

    val sigSentence = when (val n = plan.signatureCount) {
        0 -> "No wallet signature needed \u2014 keys are already held on this device (or items are ungated)."
        1 -> "Your wallet will ask for 1 message signature to unlock ${plan.itemsNeedingKeys.size} " +
            "${if (plan.itemsNeedingKeys.size == 1) "item" else "items"}."
        else -> "Your wallet will ask for $n message signatures across ${plan.itemsNeedingKeys.size} gated items."
    }

    val sizeSentence = if (plan.intent == OfflinePackIntent.STAGE_OFFLINE) {
        val count = plan.itemsNeedingDownload.size
        val sizePart = when {
            plan.knownDownloadBytes != null && plan.unknownSizeCount == 0 ->
                " (${formatBytes(plan.knownDownloadBytes)})"
            plan.knownDownloadBytes != null ->
                " (${formatBytes(plan.knownDownloadBytes)} + ${plan.unknownSizeCount} unsized)"
            else -> ""
        }
        "$count ${if (count == 1) "file" else "files"}$sizePart will be fetched and decrypted onto this device so they open with no signal."
    } else {
        "Keys are kept encrypted in Android Keystore on this device, so swiping through these items later plays with zero prompts."
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(HavenSpacing.sm)) {
                Text(
                    text = sigSentence,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = sizeSentence,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (plan.signatureCount > 0) {
                    Spacer(Modifier.height(HavenSpacing.xxs))
                    SIGN_DISCLOSURE_GUARANTEES.forEach { guarantee ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(HavenSpacing.xs))
                            Text(
                                text = guarantee,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(
                    when {
                        plan.intent == OfflinePackIntent.STAGE_OFFLINE && plan.signatureCount > 0 ->
                            "Sign & save offline"
                        plan.intent == OfflinePackIntent.STAGE_OFFLINE ->
                            "Save offline"
                        plan.signatureCount == 1 ->
                            "Sign once to unlock"
                        plan.signatureCount > 1 ->
                            "Sign (${plan.signatureCount}) to unlock"
                        else ->
                            "Unlock"
                    },
                )
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

private fun shareShelfItem(context: android.content.Context, item: MediaItem) {
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, item.shareUrl())
    }
    runCatching {
        context.startActivity(Intent.createChooser(send, "Share"))
    }
}
