package haven.mobile.core.design.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.MediaControlScrim
import haven.mobile.core.design.MediaControlAccent
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import java.io.File

/**
 * The two ways a `MediaItem` is presented. Library and Community render the same object, so they
 * render it the same way — a list row and a grid card, defined once here.
 *
 * The row carries what a reader can act on: what it is, how big, how recent, and whether it
 * will open without a connection. The card is the visual layout — full-bleed art, glass
 * title strip, status chips — with the facts left to the row. The optional `caption` line
 * carries the library wording (`My contribution · Members`, see `LibraryLabels`).
 * **No piece CIDs, no owner addresses, no chain names.** Those are storage
 * internals; an earlier revision printed a `bafkzcib…` hash under every title, which made a media
 * library read like a debugging console. Identifiers live behind a details affordance on the
 * viewer, for the rare moment somebody genuinely needs one.
 */

/**
 * Dense list row. 76dp, one tap target, no nested clickables.
 *
 * `selected` is a visual state only: non-null draws a leading checkbox whose tap is the
 * row's own click (selection mode), so the row stays a single tap target.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaRow(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    attestation: AttestationState? = null,
    selected: Boolean? = null,
    /** Library caption (`My contribution · Members`); null hides it. */
    caption: String? = null,
    /** Long-press action (library: enters selection with the item checked); null disables. */
    onLongClick: (() -> Unit)? = null,
    /** True once the unlock key is held — shows the Unlocked chip. */
    keyReady: Boolean = false,
    /** Extracted cover-art slot file; null (or an empty slot) falls back to the kind glyph. */
    artworkFile: File? = null,
) {
    val pressModifier = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = HavenSpacing.rowHeight)
            .then(pressModifier)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selected != null) {
            Checkbox(checked = selected, onCheckedChange = null)
            Spacer(Modifier.width(HavenSpacing.sm))
        }
        ArtworkImage(file = artworkFile, kind = item.kind)
        Spacer(Modifier.width(HavenSpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (caption != null) {
                Spacer(Modifier.height(HavenSpacing.xxs))
                Text(
                    text = caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(HavenSpacing.xxs))
            Text(
                text = item.summaryLine(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(HavenSpacing.sm))
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
        ) {
            if (cacheChipVisibleInList(item.contentCacheStatus)) {
                CacheStatusChip(status = item.contentCacheStatus, compact = true)
            }
            if (keyReady) {
                KeyStatusChip(compact = true)
            }
            if (attestation != null) {
                AttestationBadge(state = attestation, compact = true)
            }
        }
    }
}

/**
 * Grid card. Full-bleed square art with a glass title strip over the bottom edge — the grid
 * is the visual layout, so the face carries the title and status chips only, and the list
 * row keeps the caption, summary line, and full facts.
 *
 * The glass reflects the cover: its scrim is a gradient of the artwork's own dominant
 * color, darkened for contrast, so each card is tinted by its album. Items without art
 * get the same layout over the kind plate with a neutral scrim.
 *
 * `selected` mirrors the row: a non-null value overlays a checkbox while the card itself
 * stays the single tap target.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MediaCard(
    item: MediaItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    attestation: AttestationState? = null,
    selected: Boolean? = null,
    /** Long-press action (library: enters selection with the item checked); null disables. */
    onLongClick: (() -> Unit)? = null,
    /** True once the unlock key is held — shows the Unlocked chip. */
    keyReady: Boolean = false,
    /** Extracted cover-art slot file; null (or an empty slot) falls back to the kind plate. */
    artworkFile: File? = null,
    /**
     * Heart toggle; null hides the heart. State comes from [MediaItem.isFavourite], so a
     * caller that never stamps it never shows state either. The heart yields the top-start
     * corner to the selection checkbox while selecting.
     */
    onToggleFavourite: (() -> Unit)? = null,
    /**
     * Share button under the heart; null hides it. Hands the caller the tap — the
     * library wires it to the system share sheet with the item's dapp link.
     */
    onShareClick: (() -> Unit)? = null,
) {
    val pressModifier = if (onLongClick != null) {
        Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick)
    } else {
        Modifier.clickable(onClick = onClick)
    }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .then(pressModifier)
            .semantics(mergeDescendants = true) {},
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(HavenSpacing.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
        ) {
            val visual = rememberArtworkVisual(artworkFile, ARTWORK_CARD_TARGET_PX)
            val art = visual?.bitmap
            if (art == null) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = item.kind.icon(),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
            } else {
                Image(
                    bitmap = art.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            // Glass: transparent at the top so the art shows through, settling into the
            // cover's own darkened color behind the title.
            val scrim = scrimBase(visual?.dominant)
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .fillMaxHeight(0.44f)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, scrim.copy(alpha = 0.92f)),
                        ),
                    )
                    .padding(HavenSpacing.md),
                contentAlignment = Alignment.BottomStart,
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(HavenSpacing.sm),
                contentAlignment = Alignment.TopEnd,
            ) {
                if (cacheChipVisibleInList(item.contentCacheStatus)) {
                    CacheStatusChip(status = item.contentCacheStatus, compact = true)
                }
            }
            // Selection wins the corner while it lasts; otherwise the heart and status
            // chips stack here, heart first.
            if (selected != null || onToggleFavourite != null || onShareClick != null || keyReady || attestation != null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(HavenSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(HavenSpacing.xs),
                ) {
                    if (selected != null) {
                        Checkbox(checked = selected, onCheckedChange = null)
                    } else {
                        if (onToggleFavourite != null) {
                            FavouriteButton(
                                isFavourite = item.isFavourite,
                                onToggle = onToggleFavourite,
                            )
                        }
                        if (onShareClick != null) {
                            ShareButton(onClick = onShareClick)
                        }
                        if (keyReady) {
                            KeyStatusChip(compact = true)
                        }
                        if (attestation != null) {
                            AttestationBadge(state = attestation, compact = true)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The heart, Instagram-style: filled when hearted, outline when not. Sits on a scrim disc
 * so it reads over any artwork. The button consumes its own taps; the card underneath stays
 * the tap target everywhere else.
 */
@Composable
fun FavouriteButton(
    isFavourite: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onToggle,
        modifier = modifier
            .size(48.dp)
            .background(MediaControlScrim, MaterialTheme.shapes.large),
    ) {
        Icon(
            imageVector = if (isFavourite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            contentDescription = if (isFavourite) "Remove from favourites" else "Favourite",
            tint = if (isFavourite) MediaControlAccent else Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * The share affordance: same scrim disc as the heart, under it in the corner stack.
 * The button consumes its own taps; what it shares is the caller's business.
 */
@Composable
fun ShareButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .background(MediaControlScrim, MaterialTheme.shapes.large),
    ) {
        Icon(
            imageVector = Icons.Filled.Share,
            contentDescription = "Share",
            tint = Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * The locked item's one affordance, sitting where the heart sits on an unlocked card
 * (top-start corner, same scrim disc): a chest — press it and the caller takes the reader
 * to trading, where buying what the gate asks for is how this chest opens. Null handler,
 * no chest: the card is then purely declarative.
 */
@Composable
fun UnlockButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
            .size(48.dp)
            .background(MediaControlScrim, MaterialTheme.shapes.large),
    ) {
        Icon(
            imageVector = Icons.Filled.Inventory2,
            contentDescription = "Buy to unlock",
            tint = Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}

/**
 * A locked feed entry, by construction: the only data input is the media kind, so there is no
 * title, artwork, owner, size or date to leak — on the card, in semantics, or in a
 * screenshot. It says the media type and that it is locked, nothing else.
 *
 * The card itself is deliberately not clickable: a locked item has nowhere to go until the
 * wallet holds what its gate asks for, at which point the next refresh renders it as a
 * normal card. The one exception is [UnlockButton] in the heart's corner, shown only when
 * the caller supplies [onUnlockClick] — a handler closure that binds the item's identity
 * at the call site, so the card still receives (and can leak) nothing but the kind.
 */
@Composable
fun LockedMediaCard(
    kind: MediaKind,
    modifier: Modifier = Modifier,
    onUnlockClick: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            // Merged semantics only when there is no button to announce on its own;
            // with the chest present it keeps its own focusable node and label.
            .semantics(mergeDescendants = onUnlockClick == null) {
                contentDescription = "Locked ${kind.label()}"
            },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(HavenSpacing.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(40.dp),
                    )
                    Spacer(Modifier.height(HavenSpacing.md))
                    Text(
                        text = kind.label(),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(HavenSpacing.xxs))
                    Text(
                        text = "Locked",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // The chest takes the heart's corner (top-start) — the one place a reader
            // already looks for the card's action button. It consumes its own taps; the
            // rest of the card stays inert.
            if (onUnlockClick != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(HavenSpacing.sm),
                ) {
                    UnlockButton(onClick = onUnlockClick)
                }
            }
        }
    }
}

/**
 * A locked list row, by construction: same strict type-only guarantee as [LockedMediaCard].
 * The only data input is the media kind — no title, artwork, owner, size or date reaches
 * this composable, so nothing can leak on screen, in accessibility semantics, or in a
 * screenshot. When [onUnlockClick] is supplied, the trailing chest takes the reader to
 * the trading surface that opens the gate.
 */
@Composable
fun LockedMediaRow(
    kind: MediaKind,
    modifier: Modifier = Modifier,
    onUnlockClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = HavenSpacing.rowHeight)
            .semantics(mergeDescendants = onUnlockClick == null) {
                contentDescription = "Locked ${kind.label()}"
            }
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(HavenSpacing.glyph),
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
        Spacer(Modifier.width(HavenSpacing.md))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = kind.label(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(HavenSpacing.xxs))
            Text(
                text = "Locked",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onUnlockClick != null) {
            Spacer(Modifier.width(HavenSpacing.sm))
            UnlockButton(onClick = onUnlockClick)
        }
    }
}

/**
 * The one subtitle used everywhere: kind, runtime, size, age. Identical in the row and the card so a
 * reader switching layouts is not re-learning the screen.
 *
 * Runtime comes first after the kind because it is the fact people actually decide on — "is this a
 * two-minute clip or an hour" is a different question from "how many megabytes".
 */
fun MediaItem.summaryLine(): String = listOfNotNull(
    kind.label(),
    durationLabel(),
    byteLabel(),
    RelativeTime.format(createdAt),
).joinToString(" \u00b7 ")

/** Runtime, for the kinds that have one. */
fun MediaItem.durationLabel(): String? = durationSeconds
    ?.takeIf { it > 0 && (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) }
    ?.let { formatDuration(it) }

/**
 * `4:07`, `1:02:33`. Never zero-pads the leading unit, always pads the rest — the convention every
 * player uses, and the reason `12:05` cannot be mistaken for twelve hours.
 */
fun formatDuration(totalSeconds: Long): String {
    if (totalSeconds < 0) return "—"
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        "$hours:${minutes.pad()}:${seconds.pad()}"
    } else {
        "$minutes:${seconds.pad()}"
    }
}

private fun Long.pad(): String = if (this < 10) "0$this" else toString()

/**
 * Human byte size. Binary units, because the cache quota is measured in them — a "2 GiB" quota
 * that fills up after 1.86 "GB" of content is a support ticket.
 */
fun MediaItem.byteLabel(): String? = sizeBytes?.let { formatBytes(it) }

fun formatBytes(bytes: Long): String {
    if (bytes < 0) return "—"
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KiB", "MiB", "GiB", "TiB")
    var value = bytes.toDouble() / 1024.0
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return if (value >= 100.0) {
        "${value.toLong()} ${units[unitIndex]}"
    } else {
        val rounded = (value * 10).toLong() / 10.0
        "$rounded ${units[unitIndex]}"
    }
}
