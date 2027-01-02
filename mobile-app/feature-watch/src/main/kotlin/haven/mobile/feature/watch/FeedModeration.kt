package haven.mobile.feature.watch

internal data class FeedUploaderActions(val canBlock: Boolean, val canFollow: Boolean)

internal fun feedUploaderActions(owner: String, wallet: String?): FeedUploaderActions {
    val other = owner.isNotBlank() && !owner.equals(wallet, ignoreCase = true)
    return FeedUploaderActions(canBlock = other, canFollow = other && !wallet.isNullOrBlank())
}

/** Keep the current item, then prefer the next surviving swipe over replaying an earlier page. */
internal fun pageAfterModeration(before: List<String>, after: List<String>, page: Int): Int {
    if (after.isEmpty()) return -1
    if (page !in before.indices) return 0
    val positions = after.withIndex().associate { it.value to it.index }
    for (index in page..before.lastIndex) positions[before[index]]?.let { return it }
    for (index in page - 1 downTo 0) positions[before[index]]?.let { return it }
    return 0
}
