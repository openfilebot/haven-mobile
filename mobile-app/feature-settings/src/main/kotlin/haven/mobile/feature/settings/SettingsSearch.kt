package haven.mobile.feature.settings

/**
 * Section keywords for settings search. Section-granular by design: a match
 * shows the whole section (its controls keep their hoisted state), so the
 * vocabulary covers section titles and the words on their controls.
 */
internal val SETTINGS_SECTION_KEYWORDS: Map<String, List<String>> = mapOf(
    "identities" to listOf("identit", "switch", "rename", "add wallet", "profiles", "remove identity", "reconnect to sign"),
    "wallet" to listOf("wallet", "address", "disconnect", "reconnect", "connect"),
    "storage" to listOf(
        "storage", "cache", "quota", "ttl", "expir", "unlocked", "keep", "spool",
        "clear", "size", "days", "room", "offline", "download", "automatic",
    ),
    "membership" to listOf("chain", "network", "member", "foc", "filecoin", "access", "mainnet", "calibration", "trading"),
    "feed" to listOf(
        "feed", "media", "kind", "types", "seen", "hold", "hide", "heart", "follow",
        "blocked uploaders", "unblock", "publisher", "mute", "watched", "video", "audio", "document",
    ),
    "shoutbox" to listOf("shoutbox", "room", "xmtp", "chat", "agent"),
    "security" to listOf("security", "wipe", "disconnect", "keys", "clear on disconnect"),
    "diagnostics" to listOf("diagnostic", "log", "error", "event", "share", "recorded"),
    "developer" to listOf("debug", "developer", "tools"),
)

/** Blank query shows everything; otherwise any keyword containing the query wins. Pure/tested. */
internal fun settingsSectionMatches(query: String, section: String): Boolean {
    val needle = query.trim().lowercase()
    if (needle.isEmpty()) return true
    return SETTINGS_SECTION_KEYWORDS[section].orEmpty().any { it.contains(needle) || needle.contains(it) }
}

private val recoveryTerms = listOf("backup", "back up", "recovery phrase", "export", "12 words")

internal fun matchingSettingsSections(query: String, showDeveloper: Boolean, deviceIdentity: Boolean): List<String> {
    val needle = query.trim().lowercase()
    return SETTINGS_SECTION_KEYWORDS.keys.filter { section ->
        if (section == "developer" && !showDeveloper) return@filter false
        settingsSectionMatches(needle, section) ||
            (section == "security" && deviceIdentity && recoveryTerms.any { it.contains(needle) || needle.contains(it) })
    }
}

internal fun anySettingsSectionMatches(query: String): Boolean =
    matchingSettingsSections(query, showDeveloper = true, deviceIdentity = true).isNotEmpty()
