package haven.mobile.feature.watch

/** Follow targets the owner. Never credit a different creator as the follow target. */
internal fun feedPublisher(owner: String, handle: String?, creator: String?): String? {
    val address = owner.trim().ifEmpty { return null }
    val fallback = shortAddress(address)
    if (!creator.isNullOrBlank() && !address.equals(creator.trim(), ignoreCase = true)) return fallback
    val name = handle?.trim()?.takeIf { it.isNotEmpty() } ?: return fallback
    // Address-shaped handles are not proof of identity. Show the actual owner instead.
    if (name.startsWith("0x", ignoreCase = true) || name.any { it.isISOControl() }) return fallback
    return name
}
