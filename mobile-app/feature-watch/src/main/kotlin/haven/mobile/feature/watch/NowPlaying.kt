package haven.mobile.feature.watch

import haven.mobile.core.domain.MediaKind
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What the mini player shows. Metadata only — playback position and play state stay with the
 * service player ([HavenPlaybackService]), which is the single owner of audio. The bar is a
 * remote view onto that player, not a second one.
 *
 * Entities carry no thumbnails (there is no `thumbnail_cid` in practice), so [artworkPath]
 * points at cover art pulled out of the media itself — the MP3's embedded picture, extracted
 * once at staging into the app cache — and the bar falls back to the kind glyph when it is
 * absent. A local file path, never a URL: staged content is already-decrypted plaintext on
 * disk, so there is nothing to download and no image-loader disk cache to consult.
 */
data class NowPlayingTrack(
    val itemId: String,
    val title: String,
    val kind: MediaKind,
    val artworkPath: String? = null,
    /** Identity that staged this track; playback must not leak into another identity on switch. */
    val walletAddress: String? = null,
)

/**
 * Session-wide "what is playing", shared between the full viewer and the shell's mini bar.
 *
 * Published when audio/video content stages ([WatchViewModel] owns that moment); read by the
 * app shell to decide whether the mini bar shows. Never cleared on navigation — leaving the
 * viewer *is* the collapse gesture, and playback continues in the service behind it.
 */
@Singleton
class NowPlayingRepository @Inject constructor() {
    private val _track = MutableStateFlow<NowPlayingTrack?>(null)
    val track: StateFlow<NowPlayingTrack?> = _track.asStateFlow()

    fun open(track: NowPlayingTrack) {
        _track.value = track
    }

    fun clear() {
        _track.value = null
    }
}

/**
 * The bar shows on every route except the viewer itself, where the full player is already
 * visible and a second one would stack. Pure so it stays unit-testable without Robolectric.
 *
 * On the library route, the full-screen feed ([libraryFeedActive] = true) owns its own
 * page player; when the reader switches Library to the grid/list Archive Shelf
 * ([libraryFeedActive] = false), background playback returns to the mini bar just like
 * on every other tab.
 */
fun shouldShowMiniPlayer(
    track: NowPlayingTrack?,
    currentRoute: String?,
    libraryFeedActive: Boolean = true,
): Boolean {
    if (track == null) return false
    if (currentRoute?.startsWith(WATCH_ROUTE_PREFIX) == true) return false
    if (currentRoute == FEED_ROUTE && libraryFeedActive) return false
    return true
}

/**
 * The mini bar's caption: kind, plus the two session playback facts a reader
 * collapsed the player to check on - non-normal speed and a running sleep
 * timer. Normal speed and no timer stay silent (the common case reads clean).
 * Pure so the caption shape is unit-tested.
 */
fun miniPlayerSubtitle(
    kindLabel: String,
    playbackSpeed: Float,
    sleepRemainingMinutes: Int?,
): String = buildString {
    append(kindLabel)
    if (kotlin.math.abs(playbackSpeed - 1f) > 0.001f) {
        append(" · ")
        append(formatPlaybackSpeed(playbackSpeed))
    }
    if (sleepRemainingMinutes != null) {
        append(" · sleep ")
        append(sleepRemainingMinutes)
        append("m")
    }
}

/**
 * What the mini bar actually renders under the title: the artist when
 * known, plus non-default speed/sleep. Null when there is nothing to
 * add — at defaults with no artist the bar is title-only rather than
 * repeating the media kind the artwork already states. Pure/tested.
 */
fun miniPlayerCaption(
    artistLabel: String?,
    playbackSpeed: Float,
    sleepRemainingMinutes: Int?,
): String? {
    val parts = mutableListOf<String>()
    artistLabel?.takeIf { it.isNotBlank() }?.let { parts += it }
    if (kotlin.math.abs(playbackSpeed - 1f) > 0.001f) {
        parts += formatPlaybackSpeed(playbackSpeed)
    }
    if (sleepRemainingMinutes != null) {
        parts += "sleep ${sleepRemainingMinutes}m"
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private const val WATCH_ROUTE_PREFIX = "watch/"

/** The library route pattern is also the full-screen feed; its pages carry their own player. */
private const val FEED_ROUTE = "library"
