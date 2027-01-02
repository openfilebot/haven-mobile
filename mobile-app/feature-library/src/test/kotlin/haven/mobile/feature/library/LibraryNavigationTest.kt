package haven.mobile.feature.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LibraryNavigationTest {
    private fun state(
        feed: Boolean = true,
        ready: Boolean = true,
        media: Boolean = true,
        selecting: Boolean = false,
        expanded: Boolean = false,
        required: Boolean = false,
        visible: Boolean = false,
    ) = libraryNavigation(feed, ready, media, selecting, expanded, required, visible)

    private val normal = LibraryNavigation(true, LibraryBack.Delegate)

    @Test fun backRevealsControlsOnceThenDelegates() {
        assertEquals(LibraryNavigation(false, LibraryBack.ShowControls), state())
        assertEquals(normal, state(visible = true))
    }

    @Test fun selectionPrecedesFiltersAndActiveFiltersKeepControlsVisible() {
        assertEquals(LibraryNavigation(true, LibraryBack.ClearSelection), state(selecting = true, expanded = true))
        assertEquals(LibraryNavigation(true, LibraryBack.CollapseFilters), state(expanded = true, required = true))
        assertEquals(normal, state(required = true))
    }

    @Test fun staleImmersiveStateCannotHideNavigationWithoutAPager() {
        assertEquals(normal, state(feed = false, expanded = true))
        assertEquals(normal, state(ready = false, expanded = true))
        assertEquals(normal, state(media = false))
        assertEquals(LibraryNavigation(true, LibraryBack.CollapseFilters), state(media = false, expanded = true))
    }
}
