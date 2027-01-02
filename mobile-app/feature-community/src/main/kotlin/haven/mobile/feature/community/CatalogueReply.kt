package haven.mobile.feature.community

internal data class CatalogueRow(val title: String, val detail: String?)

internal fun catalogueHeading(count: Int): String = when (count) {
    0 -> "No matches. Try a broader search."
    1 -> "1 catalogue result"
    else -> "$count catalogue results"
}

/** Never expose metadata in visible text or accessibility labels for a locked result. */
internal fun catalogueRow(kind: String, locked: Boolean, title: String?, owner: String?): CatalogueRow {
    if (locked) return CatalogueRow("$kind · Locked", null)
    val publisher = owner?.trim()?.takeIf { it.isNotEmpty() }?.shortAddress()
    return CatalogueRow(
        title = title?.trim()?.takeIf { it.isNotEmpty() } ?: "Untitled",
        detail = if (publisher == null) kind else "$kind · $publisher",
    )
}

internal fun String.shortAddress(): String =
    if (startsWith("0x") && length > 12) "${take(6)}…${takeLast(4)}" else this
