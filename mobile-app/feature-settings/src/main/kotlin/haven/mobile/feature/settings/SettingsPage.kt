package haven.mobile.feature.settings

internal enum class SettingsPage(val id: String, val title: String) {
    Identities("identities", "Identities"),
    Wallet("wallet", "Wallet"),
    Storage("storage", "Storage"),
    Membership("membership", "Membership and networks"),
    Feed("feed", "Feed"),
    Shoutbox("shoutbox", "Shoutbox room"),
    Security("security", "Security"),
    Diagnostics("diagnostics", "Diagnostics"),
    Developer("developer", "Developer"),
}

internal fun settingsDestination(selected: String?, visible: List<String>): SettingsPage? =
    SettingsPage.entries.firstOrNull { it.id == selected && it.id in visible }
