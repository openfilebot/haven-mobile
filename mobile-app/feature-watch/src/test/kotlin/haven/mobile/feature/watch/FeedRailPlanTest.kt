package haven.mobile.feature.watch

import org.junit.Assert.*
import org.junit.Test

class FeedRailPlanTest {
    private fun plan(height: Int, shelf: Boolean = true) = feedRailPlan(height.toFloat(), 48f, 8f, shelf)

    @Test fun keepsFullTargetsAtExactBoundaries() {
        assertFalse(plan(103).showFavourite)
        assertTrue(plan(104).showFavourite)
        assertFalse(plan(159).showFilters)
        assertTrue(plan(160).showFilters)
    }

    @Test fun eachAvailableActionHasExactlyOneRailOrMenuEntry() {
        for (height in 0..400) for (shelf in listOf(false, true)) {
            val layout = plan(height, shelf)
            val actions = layout.menu.toMutableList()
            if (layout.showFavourite) actions.add(FeedAction.FAVOURITE)
            if (layout.showFilters) actions.add(FeedAction.FILTERS)
            assertEquals(actions.size, actions.distinct().size)
            assertEquals(FeedAction.entries.filter { shelf || it != FeedAction.SHELF }.toSet(), actions.toSet())
        }
    }

    @Test fun regularRailKeepsDetailsAndShareFirst() {
        assertEquals(listOf(FeedAction.DETAILS, FeedAction.SHARE, FeedAction.SHELF), plan(640).menu)
    }
}
