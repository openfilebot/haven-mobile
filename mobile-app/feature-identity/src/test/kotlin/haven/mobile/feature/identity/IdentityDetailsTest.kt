package haven.mobile.feature.identity

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class IdentityDetailsTest {
    @Test fun defaultLabelDoesNotRepeatTheAddress() {
        assertEquals(IdentityDetails(null, "Active · Connected"), identityDetails("abc", "abc", true, true))
    }

    @Test fun longNameDoesNotReplaceAddressOrReconnectPrompt() {
        val result = identityDetails("Example ".repeat(20), "abc", true, false)
        assertEquals(IdentityDetails("abc", "Active · Reconnect to sign"), result)
    }

    @Test fun inactiveWalletNeverInheritsTheCurrentConnection() {
        for (live in listOf(false, true)) {
            assertEquals(IdentityDetails("abc", null), identityDetails("Example", "abc", false, live))
        }
    }
}
