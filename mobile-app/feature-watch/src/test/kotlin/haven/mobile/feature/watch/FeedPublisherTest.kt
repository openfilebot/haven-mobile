package haven.mobile.feature.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FeedPublisherTest {
    private val owner = "0xabcdef1234567890"
    private val short = "0xabcdef…567890"

    @Test fun creditsMatchingPublisherWithoutRequiringAProfileLookup() {
        assertEquals("Studio", feedPublisher(owner, " Studio ", owner.uppercase()))
        assertEquals("Studio", feedPublisher(owner, "Studio", null))
    }

    @Test fun fallsBackToFollowTargetForMissingOrConflictingNames() {
        assertEquals(short, feedPublisher(owner, "Other", "0x9999"))
        assertEquals(short, feedPublisher(owner, "0x9999", null))
        assertEquals(short, feedPublisher(owner, "A\nB", null))
        assertEquals(short, feedPublisher(owner, " ", null))
        assertEquals(short, feedPublisher(owner, null, null))
    }

    @Test fun noPublisherWhenThereIsNoFollowTarget() {
        assertNull(feedPublisher("  ", "Studio", null))
    }
}
