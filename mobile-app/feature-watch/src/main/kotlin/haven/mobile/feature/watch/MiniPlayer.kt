package haven.mobile.feature.watch

import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.component.ARTWORK_THUMB_TARGET_PX
import haven.mobile.core.design.component.MediaKindGlyph
import haven.mobile.core.design.component.decodeArtworkBytes
import haven.mobile.core.design.component.decodeArtworkFile
import haven.mobile.core.design.component.notifyArtworkUpdated
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.writeArtworkAtomically
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Persistent "Now Playing" bar: artwork, title, and play/pause, one tap from anywhere.
 *
 * Modelled on AntennaPod's collapsed player (`ExternalPlayerFragment`): cover slot on the
 * left, title over a stable subtitle, a play/pause button on the right, and a thin progress
 * edge along the bottom. The bar never seeks — tapping it expands the full viewer, and the
 * button steers the service player so it stays truthful when playback changes elsewhere
 * (viewer, notification, lockscreen).
 *
 * Entities carry no thumbnails (there is no `thumbnail_cid` in practice), so the kind glyph
 * stands in for AntennaPod's cover art at the same 64dp row height.
 */
@Composable
fun MiniPlayerBar(
    track: NowPlayingTrack,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    playbackSpeed: Float = 1f,
    sleepDeadlineMs: Long? = null,
) {
    val controller by rememberServiceController()
    val isPlaying = rememberIsPlaying(controller)
    val progress = rememberPlaybackProgress(controller)
    val playerMeta = rememberPlayerMediaMetadata(controller)
    val matchesTrack = controller?.let { playerMatchesItem(it, track.itemId) } == true
    val displayTitle = if (matchesTrack) {
        playerMeta?.title?.toString()?.takeIf { it.isNotBlank() } ?: track.title
    } else {
        track.title
    }
    val artistLabel = if (matchesTrack) {
        playerMeta?.artist?.toString()?.takeIf { it.isNotBlank() }
    } else {
        null
    }

    // Swipe-up expands, tap expands: the bar rides the finger upward and settles on
    // release — past the threshold (or on a fast upward fling) it opens the viewer,
    // otherwise it springs back. The threshold is shorter than the viewer's: this is a
    // 64dp strip, not a full screen, and a full thumb-length here feels broken.
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val expandThresholdPx = remember(density) { with(density) { EXPAND_SWIPE_DISTANCE.toPx() } }
    val expandOffset = remember { Animatable(0f) }
    val expandDrag = rememberDraggableState { delta ->
        val current = expandOffset.value
        if (delta < 0f || current < 0f) {
            scope.launch { expandOffset.snapTo((current + delta).coerceAtMost(0f)) }
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(MINI_PLAYER_HEIGHT)
                    .graphicsLayer { translationY = expandOffset.value }
                    .draggable(
                        state = expandDrag,
                        orientation = Orientation.Vertical,
                        onDragStopped = { velocity ->
                            scope.launch {
                                if (shouldExpandOnRelease(expandOffset.value, expandThresholdPx, velocity)) {
                                    expandOffset.snapTo(0f)
                                    onExpand()
                                } else {
                                    expandOffset.animateTo(0f)
                                }
                            }
                        },
                    )
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Expand player",
                        onClick = onExpand,
                    )
                    .padding(start = HavenSpacing.sm, end = HavenSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiniPlayerArtwork(track = track, player = controller)
                Spacer(Modifier.width(HavenSpacing.md))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = displayTitle,
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    // No caption at defaults: title + cover already carry
                    // the bar. Artist/speed/sleep earn the second line.
                    miniPlayerCaption(
                        artistLabel = artistLabel,
                        playbackSpeed = playbackSpeed,
                        sleepRemainingMinutes = sleepDeadlineMs?.let {
                            sleepRemainingMinutes(it, System.currentTimeMillis())
                        },
                    )?.let { caption ->
                        Text(
                            text = caption,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(HavenSpacing.sm))
                // Nested tap target: consumed here, so it never bubbles up into the expand tap.
                if (progress.isBuffering && controller != null) {
                    Box(
                        modifier = Modifier
                            .size(MINI_PLAY_BUTTON_SIZE)
                            // The spinner replaces the labelled play button while
                            // buffering - name the state so it isn't a silent stop.
                            .semantics { contentDescription = "Buffering" },
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(24.dp),
                            color = MaterialTheme.colorScheme.primary,
                            strokeWidth = 2.5.dp,
                        )
                    }
                } else {
                    // Filled ember button — the same visual language as the full player's large
                    // transport control, so play/pause reads as the primary action even here.
                    FilledIconButton(
                        onClick = {
                            val player = controller ?: return@FilledIconButton
                            if (player.isPlaying) player.pause() else player.play()
                        },
                        enabled = controller != null,
                        shape = CircleShape,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ),
                        modifier = Modifier.size(MINI_PLAY_BUTTON_SIZE),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
            LinearProgressIndicator(
                progress = { progressFraction(progress.positionMs, progress.durationMs) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(PROGRESS_EDGE_HEIGHT),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }
    }
}

/**
 * The cover slot: the track's embedded picture when staging found one, the kind glyph
 * otherwise. Decoded off-main and downsampled to the slot — a 3000px embedded JPEG must
 * never become a 36MB bitmap for a 48dp thumbnail.
 *
 * Two sources, in order: the file staging extracted, then the live player's own
 * `artworkData`. The second is a same-parser repair — the player surface demonstrably
 * renders art from this exact file, so when staging drew blank the bar takes ExoPlayer's
 * bytes and files them for next time instead of trusting a second parser.
 */
@Composable
private fun MiniPlayerArtwork(track: NowPlayingTrack, player: Player?) {
    val context = LocalContext.current
    val playerMeta = rememberPlayerMediaMetadata(player)
    val matchesTrack = player != null && playerMatchesItem(player, track.itemId)
    val playerArt = if (matchesTrack) playerMeta?.artworkData else null
    val bitmap by produceState<Bitmap?>(
        initialValue = null,
        track.itemId,
        track.artworkPath,
        playerArt,
        matchesTrack,
    ) {
        value = withContext(Dispatchers.IO) {
            val cachedFile = track.artworkPath?.let(::File)
                ?: artworkFileFor(context.cacheDir, track.itemId)
            decodeArtworkFile(cachedFile, ARTWORK_THUMB_TARGET_PX)
                ?: playerArt?.let { bytes ->
                    if (matchesTrack) {
                        persistPlayerArtwork(context.cacheDir, track.itemId, bytes)
                    }
                    decodeArtworkBytes(bytes, ARTWORK_THUMB_TARGET_PX)
                }
        }
    }

    val art = bitmap
    if (art == null) {
        MediaKindGlyph(kind = track.kind, size = 48.dp)
    } else {
        Image(
            bitmap = art.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(48.dp)
                .clip(MaterialTheme.shapes.small),
        )
    }
}

/** Files one item's player-supplied cover atomically for the next open. Null-safe no-op on failure. */
private fun persistPlayerArtwork(cacheDir: File, itemId: String, bytes: ByteArray): File? =
    runCatching {
        val target = artworkFileFor(cacheDir, itemId)
        if (!target.exists() && writeArtworkAtomically(target, bytes)) {
            notifyArtworkUpdated()
        }
        target.takeIf { it.exists() }
    }.getOrNull()

private val MINI_PLAYER_HEIGHT = 64.dp
private val MINI_PLAY_BUTTON_SIZE = 40.dp
private val PROGRESS_EDGE_HEIGHT = 3.dp
/** Short pull: the bar is a 64dp strip, and a full thumb-length here feels broken. */
private val EXPAND_SWIPE_DISTANCE = 48.dp
