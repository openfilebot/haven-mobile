package haven.mobile.core.wallet

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class DeviceBackupKeyTest {

    @Test
    fun `backup key is per address and case-insensitive`() {
        assertEquals(
            deviceBackupKey("0xABC0000000000000000000000000000000000001"),
            deviceBackupKey(" 0xabc0000000000000000000000000000000000001 "),
        )
        assertNotEquals(
            deviceBackupKey("0xabc0000000000000000000000000000000000001"),
            deviceBackupKey("0xabc0000000000000000000000000000000000002"),
        )
    }
}
