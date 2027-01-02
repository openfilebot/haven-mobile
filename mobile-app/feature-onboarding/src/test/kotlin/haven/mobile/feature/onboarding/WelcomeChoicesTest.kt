package haven.mobile.feature.onboarding

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class WelcomeChoicesTest {
    @Test fun deviceRemainsAvailableWithoutConnector() {
        assertEquals(WelcomeChoices(false, true), welcomeChoices(false, false, false))
        assertEquals(WelcomeChoices(true, true), welcomeChoices(true, false, false))
    }

    @Test fun handoffKeepsTheSameChoicesButDisablesRepeatTaps() {
        for (configured in listOf(false, true)) {
            assertEquals(WelcomeChoices(configured, false), welcomeChoices(configured, true, false))
        }
    }

    @Test fun connectedStepsDoNotOfferAnotherConnection() {
        for (configured in listOf(false, true)) {
            assertNull(welcomeChoices(configured, false, true))
        }
    }
}
