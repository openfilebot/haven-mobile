package haven.mobile.feature.watch

import haven.mobile.core.domain.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The mini player's contract: when it appears, what it carries, and that it survives
 * navigation (leaving the viewer is the collapse gesture, not a stop).
 */
class NowPlayingTest {

    private val track = NowPlayingTrack(
        itemId = "abc",
        title = "Late Night Set",
        kind = MediaKind.AUDIO,
    )

    @Test
    fun `subtitle stays clean at normal speed with no timer`() {
        assertEquals("Audio", miniPlayerSubtitle("Audio", 1f, null))
    }

    @Test
    fun `subtitle captions non-normal speed and a running sleep timer`() {
        assertEquals("Audio · 1.5×", miniPlayerSubtitle("Audio", 1.5f, null))
        assertEquals("Video · sleep 23m", miniPlayerSubtitle("Video", 1f, 23))
        assertEquals("Audio · 0.75× · sleep 5m", miniPlayerSubtitle("Audio", 0.75f, 5))
    }

    @Test
    fun `rendered caption is absent at defaults without an artist`() {
        assertNull(miniPlayerCaption(null, 1f, null))
        assertNull(miniPlayerCaption("  ", 1f, null))
        assertEquals("Nova", miniPlayerCaption("Nova", 1f, null))
        assertEquals("1.5× · sleep 5m", miniPlayerCaption(null, 1.5f, 5))
        assertEquals("Nova · sleep 5m", miniPlayerCaption("Nova", 1f, 5))
    }

    @Test
    fun `no track means no bar`() {
        assertFalse(shouldShowMiniPlayer(null, "library"))
        assertFalse(shouldShowMiniPlayer(null, null))
    }

    @Test
    fun `bar hides on the feed where the settled page owns the player`() {
        assertFalse(shouldShowMiniPlayer(track, "library"))
        assertFalse(shouldShowMiniPlayer(track, "library", libraryFeedActive = true))
    }

    @Test
    fun `bar shows on the library archive shelf while background audio plays`() {
        assertTrue(shouldShowMiniPlayer(track, "library", libraryFeedActive = false))
    }

    @Test
    fun `bar shows on tab routes while something plays`() {
        assertTrue(shouldShowMiniPlayer(track, "community"))
        assertTrue(shouldShowMiniPlayer(track, "settings"))
        assertTrue(shouldShowMiniPlayer(track, null))
    }

    @Test
    fun `bar hides on the viewer where the full player is visible`() {
        assertFalse(shouldShowMiniPlayer(track, "watch/abc"))
        assertFalse(shouldShowMiniPlayer(track, "watch/other-id"))
    }

    @Test
    fun `repository publishes the opened track`() {
        val repository = NowPlayingRepository()
        assertNull(repository.track.value)
        repository.open(track)
        assertEquals(track, repository.track.value)
    }

    @Test
    fun `repository keeps the track across navigation`() {
        // Leaving the viewer collapses into the bar; nothing clears the track on the way out.
        val repository = NowPlayingRepository()
        repository.open(track)
        assertTrue(shouldShowMiniPlayer(repository.track.value, "settings"))
    }

    @Test
    fun `reopening replaces the track rather than stacking`() {
        val repository = NowPlayingRepository()
        repository.open(track)
        val next = track.copy(itemId = "def", title = "Another Set")
        repository.open(next)
        assertEquals(next, repository.track.value)
    }

    @Test
    fun `short slow drag springs back`() {
        assertFalse(shouldCollapseOnRelease(offsetPx = 40f, thresholdPx = 100f, velocityPxPerSec = 0f))
    }

    @Test
    fun `drag past the threshold collapses`() {
        assertTrue(shouldCollapseOnRelease(offsetPx = 120f, thresholdPx = 100f, velocityPxPerSec = 0f))
    }

    @Test
    fun `fast downward fling collapses from a short drag`() {
        assertTrue(shouldCollapseOnRelease(offsetPx = 20f, thresholdPx = 100f, velocityPxPerSec = 2_500f))
    }

    @Test
    fun `upward fling from a short drag springs back`() {
        // Past-threshold offset still collapses (the drag already committed); velocity only
        // rescues short drags, so an upward fling on a short drag must not dismiss.
        assertFalse(shouldCollapseOnRelease(offsetPx = 20f, thresholdPx = 100f, velocityPxPerSec = -2_500f))
    }

    @Test
    fun `zero offset never collapses even when moving`() {
        assertFalse(shouldCollapseOnRelease(offsetPx = 0f, thresholdPx = 100f, velocityPxPerSec = 5_000f))
    }

    @Test
    fun `halfway progress is one half`() {
        assertEquals(0.5f, progressFraction(30_000L, 60_000L), 0.001f)
    }

    @Test
    fun `unknown duration renders an empty edge`() {
        assertEquals(0f, progressFraction(30_000L, 0L), 0.001f)
        assertEquals(0f, progressFraction(30_000L, -1L), 0.001f)
    }

    @Test
    fun `overrun clamps to full rather than overflowing`() {
        assertEquals(1f, progressFraction(70_000L, 60_000L), 0.001f)
    }

    @Test
    fun `zero position renders empty`() {
        assertEquals(0f, progressFraction(0L, 60_000L), 0.001f)
    }

    @Test
    fun `short clock is minutes and seconds`() {
        assertEquals("0:00", formatPlaybackTime(0L))
        assertEquals("1:05", formatPlaybackTime(65_000L))
        assertEquals("59:59", formatPlaybackTime(3_599_000L))
    }

    @Test
    fun `long clock grows an hour field`() {
        assertEquals("1:00:00", formatPlaybackTime(3_600_000L))
        assertEquals("1:06:29", formatPlaybackTime(3_989_000L))
    }

    @Test
    fun `unknown time never shows a bogus zero`() {
        assertEquals("--:--", formatPlaybackTime(-1L))
    }

    @Test
    fun `tracks carry no artwork unless staging found some`() {
        assertNull(track.artworkPath)
    }

    @Test
    fun `short slow upward drag springs back`() {
        assertFalse(shouldExpandOnRelease(offsetPx = -20f, thresholdPx = 48f, velocityPxPerSec = 0f))
    }

    @Test
    fun `drag past the upward threshold expands`() {
        assertTrue(shouldExpandOnRelease(offsetPx = -60f, thresholdPx = 48f, velocityPxPerSec = 0f))
    }

    @Test
    fun `fast upward fling expands from a short drag`() {
        assertTrue(shouldExpandOnRelease(offsetPx = -10f, thresholdPx = 48f, velocityPxPerSec = -2_500f))
    }

    @Test
    fun `downward motion never expands`() {
        assertFalse(shouldExpandOnRelease(offsetPx = 60f, thresholdPx = 48f, velocityPxPerSec = 0f))
        assertFalse(shouldExpandOnRelease(offsetPx = 0f, thresholdPx = 48f, velocityPxPerSec = -5_000f))
    }

    @Test
    fun `clear hides the bar`() {
        val repository = NowPlayingRepository()
        repository.open(track)
        repository.clear()
        assertNull(repository.track.value)
        assertFalse(shouldShowMiniPlayer(repository.track.value, "library"))
    }
}
