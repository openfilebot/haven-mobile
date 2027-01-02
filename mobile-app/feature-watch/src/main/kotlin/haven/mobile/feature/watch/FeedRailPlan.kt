package haven.mobile.feature.watch

internal enum class FeedAction { DETAILS, SHARE, SHELF, FILTERS, FAVOURITE }

internal data class FeedRailPlan(
    val showFavourite: Boolean,
    val showFilters: Boolean,
    val menu: List<FeedAction>,
)

/** Reserve one full touch target for More, even in split screen. */
internal fun feedRailPlan(height: Float, target: Float, gap: Float, hasShelf: Boolean): FeedRailPlan {
    val favourite = height >= 2 * target + gap
    val filters = height >= 3 * target + 2 * gap
    return FeedRailPlan(favourite, filters, buildList {
        add(FeedAction.DETAILS)
        add(FeedAction.SHARE)
        if (!favourite) add(FeedAction.FAVOURITE)
        if (!filters) add(FeedAction.FILTERS)
        if (hasShelf) add(FeedAction.SHELF)
    })
}
