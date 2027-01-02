package haven.mobile.feature.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CatalogueReplyTest {
    @Test fun lockedRowsDiscardMetadataEvenWhenProvided() {
        val expected = CatalogueRow("Video · Locked", null)
        assertEquals(expected, catalogueRow("Video", true, "Hidden fixture", "Hidden publisher"))
        assertEquals(expected, catalogueRow("Video", true, null, null))
    }

    @Test fun emptyMetadataDoesNotProduceDanglingSeparators() {
        assertEquals(CatalogueRow("Untitled", "Audio"), catalogueRow("Audio", false, "  ", " "))
        assertEquals(CatalogueRow("Untitled", "Audio"), catalogueRow("Audio", false, null, null))
    }

    @Test fun publisherIsShortenedOnlyForAddresses() {
        assertEquals("Audio · 0x1234…abcd", catalogueRow("Audio", false, "Test", "0x1234567890abcd").detail)
        assertEquals("Audio · Example", catalogueRow("Audio", false, "Test", "Example").detail)
    }

    @Test fun headingHandlesEmptySingleAndMultipleResults() {
        assertEquals("No matches. Try a broader search.", catalogueHeading(0))
        assertEquals("1 catalogue result", catalogueHeading(1))
        assertEquals("3 catalogue results", catalogueHeading(3))
    }
}
