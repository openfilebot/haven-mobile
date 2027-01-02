package haven.mobile.feature.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedSeekTest {
    @Test fun ignoresMissingGesturesAndUnknownDurations() {
        assertNull(feedSeekTarget(null, 9000L))
        assertNull(feedSeekTarget(Float.NaN, 9000L))
        assertNull(feedSeekTarget(0.5f, 0L))
        assertNull(feedSeekTarget(0.5f, -1L))
    }

    @Test fun clampsDragAndKeepsLongMediaPrecise() {
        assertEquals(0L, feedSeekTarget(-0.1f, 8000L))
        assertEquals(2000L, feedSeekTarget(0.25f, 8000L))
        assertEquals(86400001L, feedSeekTarget(1.1f, 86400001L))
    }
}
