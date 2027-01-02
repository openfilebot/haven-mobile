package haven.mobile.feature.watch

import org.junit.Assert.*
import org.junit.Test

class AudioFeedLayoutTest {
    @Test fun queueWindowIncludesCurrentTrackEvenAtAlbumEnds() {
        for (tracks in 1..12) for (index in 0 until tracks) for (height in 300..920 step 8) {
            val layout = audioFeedLayout(height.toFloat(), 320f, 1f, tracks, index)
            assertTrue(layout.count in 0..4)
            assertTrue(layout.start >= 0 && layout.start + layout.count <= tracks)
            if (layout.count > 0) assertTrue(index in layout.start until layout.start + layout.count)
        }
    }

    @Test fun shortOrLargeTypeLayoutsPreferControlsToRows() {
        assertEquals(0, audioFeedLayout(320f, 640f, 1f, 8, 5).count)
        assertEquals(0, audioFeedLayout(560f, 320f, 2f, 8, 5).count)
        assertEquals(4, audioFeedLayout(820f, 320f, 1f, 8, 5).count)
    }

    @Test fun standaloneArtRespectsWidthAndNeverInventsTracks() {
        assertEquals(AudioFeedLayout(256, 0, 0), audioFeedLayout(800f, 400f, 1f, 0, -1))
        assertEquals(170, audioFeedLayout(800f, 200f, 1f, 0, -1).coverDp)
    }
}
