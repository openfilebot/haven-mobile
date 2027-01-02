package haven.mobile.feature.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PackFeedbackTest {
    @Test fun failureAdvancesProgressWithoutCountingAsSaved() {
        val first = savingProgress("A", 0, 0, 3)
        val next = savingProgress("B", 0, 1, 3)
        val last = savingProgress("C", 1, 1, 3)
        assertEquals("Saving offline · 1 of 3", first.progressHeadline())
        assertEquals("Saving offline · 2 of 3", next.progressHeadline())
        assertEquals(0, next.completed - next.failed)
        assertEquals("Saving offline · 3 of 3", last.progressHeadline())
        assertEquals(2, last.completed)
        assertEquals(1, last.completed - last.failed)
    }

    @Test fun setupDoesNotClaimAnItemIsBeingSaved() {
        val setup = BatchPackState.Running(OfflinePackIntent.UNLOCK_KEYS, "Connecting", 0, 5)
        assertEquals("Connecting", setup.progressHeadline())
        assertEquals("Unlocking 2 of 5", setup.copy(phase = "Unlocking", completed = 2).progressHeadline())
    }

    @Test fun reportsResultsSeparatelyForEachIntent() {
        val result = BatchPackState.Finished(OfflinePackIntent.STAGE_OFFLINE, 1, 2)
        assertEquals("1 item saved offline · 2 failed", result.resultHeadline())
        assertEquals("0 items saved offline · 2 failed", result.copy(succeeded = 0).resultHeadline())
        assertEquals("1 item unlocked", result.copy(intent = OfflinePackIntent.UNLOCK_KEYS, failed = 0).resultHeadline())
    }
}
