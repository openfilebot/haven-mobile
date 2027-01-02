package haven.mobile.feature.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsSearchTest {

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
