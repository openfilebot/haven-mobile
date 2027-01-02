package haven.mobile.feature.library

internal sealed class LibraryFilter(val title: String) {
    data object Device : LibraryFilter("On device")
    data object Favourites : LibraryFilter("Favourites")
    data object Following : LibraryFilter("Following")
    data class Category(val kind: LibraryCategory) : LibraryFilter(kind.label)
}

internal data class LibraryChip(val filter: LibraryFilter, val selected: Boolean) {
    private val category = (filter as? LibraryFilter.Category)?.kind
    val removable = selected && category != LibraryCategory.ALL

    // A catalogue refresh can take the selected category to zero. It must still be dismissible.
    fun enabled(count: Int) = selected || category == null || category == LibraryCategory.ALL || count > 0

    fun categoryTarget(): LibraryCategory = if (selected) LibraryCategory.ALL else requireNotNull(category)

    fun label(count: Int): String = if (count > 0) "${filter.title} $count" else filter.title
}

/** Stable within each group. All is a category reset, never an active restriction. */
internal fun libraryChips(
    category: LibraryCategory,
    offline: Boolean,
    favourites: Boolean,
    following: Boolean,
): List<LibraryChip> = buildList {
    add(LibraryChip(LibraryFilter.Device, offline))
    add(LibraryChip(LibraryFilter.Favourites, favourites))
    add(LibraryChip(LibraryFilter.Following, following))
    LibraryCategory.entries.forEach { add(LibraryChip(LibraryFilter.Category(it), it == category)) }
}.sortedByDescending { it.removable }
