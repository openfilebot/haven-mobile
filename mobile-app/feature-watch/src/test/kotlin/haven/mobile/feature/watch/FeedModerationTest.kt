package haven.mobile.feature.watch

import org.junit.Assert.assertEquals
import org.junit.Test

class FeedModerationTest {
    private val feed = listOf("a", "b", "c", "d", "e", "f")

    @Test fun ownUploadsNeverOfferBlockOrFollow() {
        assertEquals(FeedUploaderActions(false, false), feedUploaderActions("Alice", "ALICE"))
        assertEquals(FeedUploaderActions(false, false), feedUploaderActions(" ", "Bob"))
    }

    @Test fun localModerationDoesNotRequireAnActiveWallet() {
        assertEquals(FeedUploaderActions(true, false), feedUploaderActions("Alice", null))
        assertEquals(FeedUploaderActions(true, true), feedUploaderActions("Alice", "Bob"))
    }

    @Test fun keepsCurrentWhenEarlierRowsLeaveOrReturn() {
        assertEquals(1, pageAfterModeration(feed, listOf("a", "d", "f"), 3))
        assertEquals(3, pageAfterModeration(listOf("d", "f"), feed, 0))
    }

    @Test fun blockingMultipleRowsPicksNextSurvivorNotOldIndex() {
        assertEquals(1, pageAfterModeration(feed, listOf("b", "e", "f"), 2))
        assertEquals(0, pageAfterModeration(feed, feed.drop(1), 0))
    }

    @Test fun fallsBackToPreviousAtEndAndHandlesReplacementOrEmptyFeed() {
        assertEquals(1, pageAfterModeration(feed, listOf("a", "c"), 5))
        assertEquals(0, pageAfterModeration(feed, listOf("new"), 4))
        assertEquals(-1, pageAfterModeration(feed, emptyList(), 0))
    }
}
