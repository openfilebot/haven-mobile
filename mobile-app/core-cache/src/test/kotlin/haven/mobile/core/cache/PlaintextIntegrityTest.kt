package haven.mobile.core.cache

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class PlaintextIntegrityTest {

    @TempDir
    lateinit var dir: File

    private fun staged(bytes: ByteArray): File {
        val file = File(dir, "bafkzcibtest.bin")
        file.writeBytes(bytes)
        PlaintextIntegrity.writeSidecar(file, bytes.size.toLong(), PlaintextIntegrity.sha256(file))
        return file
    }

    @Test
    fun `intact staged file verifies`() {
        assertTrue(PlaintextIntegrity.verify(staged("hello plaintext".toByteArray())))
    }

    @Test
    fun `truncated staged file is rejected`() {
        val file = staged("hello plaintext".toByteArray())
        file.writeBytes("hello".toByteArray())
        assertFalse(PlaintextIntegrity.verify(file))
    }

    @Test
    fun `same-length corruption is rejected`() {
        val file = staged("hello plaintext".toByteArray())
        file.writeBytes("hallo plaintext".toByteArray())
        assertFalse(PlaintextIntegrity.verify(file))
    }

    @Test
    fun `legacy file without sidecar is rejected`() {
        val file = File(dir, "legacy.bin")
        file.writeBytes("hello plaintext".toByteArray())
        assertFalse(PlaintextIntegrity.verify(file))
    }
}
