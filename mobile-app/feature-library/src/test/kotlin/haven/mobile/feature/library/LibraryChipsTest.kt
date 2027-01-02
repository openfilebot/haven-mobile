package haven.mobile.feature.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LibraryChipsTest {
    @Test fun everyCombinationKeepsActiveChipsFirstWithoutDuplicatingControls() {
        for (category in LibraryCategory.entries) for (mask in 0..7) {
            val chips = libraryChips(category, mask and 1 != 0, mask and 2 != 0, mask and 4 != 0)
            val active = mask.countOneBits() + if (category == LibraryCategory.ALL) 0 else 1
            assertEquals(3 + LibraryCategory.entries.size, chips.size)
            assertEquals(chips.size, chips.distinctBy { it.filter }.size)
            assertEquals(active, chips.takeWhile { it.removable }.size)
            assertTrue(chips.drop(active).none { it.removable })
            assertTrue(chips.take(active).all { it.enabled(0) })
        }
    }

    @Test fun emptySelectedCategoryStillResetsAndOtherEmptyCategoriesStayDisabled() {
        val chips = libraryChips(LibraryCategory.DOCUMENT, false, false, false)
        val docs = chips.first()
        assertEquals("Docs", docs.label(0))
        assertEquals(LibraryCategory.ALL, docs.categoryTarget())
        val audio = chips.single { it.filter == LibraryFilter.Category(LibraryCategory.AUDIO) }
        assertFalse(audio.enabled(0))
        assertTrue(audio.enabled(1))
        assertEquals(LibraryCategory.AUDIO, audio.categoryTarget())
    }

    @Test fun defaultShelfKeepsOfflineFirstAndAllIsNotRemovable() {
        val chips = libraryChips(LibraryCategory.ALL, false, false, false)
        assertEquals("On device 3", chips.first().label(3))
        assertFalse(chips.single { it.selected }.removable)
    }
}
