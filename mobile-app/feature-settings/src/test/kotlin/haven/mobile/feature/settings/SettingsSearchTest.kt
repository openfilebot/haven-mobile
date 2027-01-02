package haven.mobile.feature.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsSearchTest {
    @Test fun everySearchResultHasOneDestination() {
        org.junit.jupiter.api.Assertions.assertEquals(SETTINGS_SECTION_KEYWORDS.keys.toList(), SettingsPage.entries.map { it.id })
        val matches = matchingSettingsSections("disconnect", false, false)
        org.junit.jupiter.api.Assertions.assertEquals(SettingsPage.Security, settingsDestination("security", matches))
        org.junit.jupiter.api.Assertions.assertEquals(SettingsPage.Wallet, settingsDestination("wallet", matches))
        org.junit.jupiter.api.Assertions.assertNull(settingsDestination(null, matches))
    }

    @Test fun restoredSectionCannotBypassAvailability() {
        val pages = matchingSettingsSections("", false, false)
        org.junit.jupiter.api.Assertions.assertNull(settingsDestination("developer", pages))
        org.junit.jupiter.api.Assertions.assertNull(settingsDestination("obsolete", pages))
        org.junit.jupiter.api.Assertions.assertNull(settingsDestination("storage", emptyList()))
    }

    @Test fun hiddenControlsDoNotCreatePhantomResults() {
        assertTrue(matchingSettingsSections("debug", false, false).isEmpty())
        assertTrue(matchingSettingsSections("debug", true, false) == listOf("developer"))
        for (query in listOf("backup", "recovery phrase", "12 words")) {
            assertTrue(matchingSettingsSections(query, false, false).isEmpty())
            assertTrue(matchingSettingsSections(query, false, true) == listOf("security"))
        }
    }

    @Test fun visibleResultsFollowScreenOrderAndRecogniseControlLabels() {
        assertTrue(matchingSettingsSections("disconnect", false, false) == listOf("wallet", "security"))
        assertTrue(matchingSettingsSections(" WATCHED ", false, false) == listOf("feed"))
        assertTrue(matchingSettingsSections("offline", false, false) == listOf("storage"))
        assertFalse("developer" in matchingSettingsSections("", false, true))
    }


    @Test
    fun `blank query shows every section`() {
        for (section in SETTINGS_SECTION_KEYWORDS.keys) {
            assertTrue(settingsSectionMatches("", section), section)
            assertTrue(settingsSectionMatches("  ", section), section)
        }
        assertTrue(anySettingsSectionMatches(""))
    }

    @Test
    fun `control vocabulary finds its section`() {
        assertTrue(settingsSectionMatches("quota", "storage"))
        assertTrue(settingsSectionMatches("unlocked", "storage"))
        assertTrue(settingsSectionMatches("disconnect", "security"))
        assertTrue(settingsSectionMatches("disconnect", "wallet"))
        assertTrue(settingsSectionMatches("room url", "shoutbox"))
        assertTrue(settingsSectionMatches("seen", "feed"))
        assertTrue(settingsSectionMatches("unblock", "feed"))
        assertTrue(settingsSectionMatches("blocked uploaders", "feed"))
        assertTrue(settingsSectionMatches("publisher", "feed"))
        assertTrue(settingsSectionMatches("diagnostic", "diagnostics"))
        assertTrue(settingsSectionMatches("debug", "developer"))
    }

    @Test
    fun `unrelated words match nothing anywhere`() {
        assertFalse(settingsSectionMatches("quota", "feed"))
        assertFalse(settingsSectionMatches("blockchain", "storage"))
        assertFalse(anySettingsSectionMatches("zzzqqq"))
        // …while "blockchain" genuinely contains the membership keyword "chain".
        assertTrue(anySettingsSectionMatches("blockchain"))
    }

    @Test
    fun `multi-word queries match by keyword containment`() {
        assertTrue(settingsSectionMatches("clear cached", "storage"))
        assertTrue(anySettingsSectionMatches("xmtp room"))
    }
}
