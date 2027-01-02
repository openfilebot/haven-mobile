package haven.mobile.feature.library

internal enum class LibraryBack { ClearSelection, CollapseFilters, ShowControls, Delegate }

internal data class LibraryNavigation(val showChrome: Boolean, val back: LibraryBack)

internal fun libraryNavigation(
    feed: Boolean,
    ready: Boolean,
    hasMedia: Boolean,
    selecting: Boolean,
    expanded: Boolean,
    needsControls: Boolean,
    chromeRequested: Boolean,
): LibraryNavigation {
    val showChrome = !feed || !ready || !hasMedia || selecting || expanded || needsControls || chromeRequested
    val back = when {
        selecting -> LibraryBack.ClearSelection
        feed && ready && expanded -> LibraryBack.CollapseFilters
        !showChrome -> LibraryBack.ShowControls
        else -> LibraryBack.Delegate
    }
    return LibraryNavigation(showChrome, back)
}
