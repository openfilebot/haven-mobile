package haven.mobile.core.cache

import java.io.File
import java.security.MessageDigest

/**
 * Length + SHA-256 sidecar for a staged plaintext file, written at decrypt time.
 *
 * Plaintext files are named by remote CID, not by their own content hash, so a
 * truncated or corrupted file would otherwise be indistinguishable from a good
 * one ("non-empty" was the only check). [verify] fails closed: a missing or
 * malformed sidecar, a length mismatch, or a digest mismatch all reject the
 * file, and legacy files written before sidecars existed are rejected too —
 * they simply get re-decrypted from the still-cached ciphertext.
 */
internal object PlaintextIntegrity {
    private const val SIDECAR_SUFFIX = ".sha256"

    fun sidecarFor(file: File): File = File(file.parentFile, file.name + SIDECAR_SUFFIX)

    /** Records [length] and the hex [digest] computed over the bytes just written. */
    fun writeSidecar(file: File, length: Long, digest: ByteArray) {
        val hex = digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        sidecarFor(file).writeText("$length:$hex")
    }

    fun sha256(file: File): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest()
    }

    /** True iff the sidecar exists and matches the file's current length and bytes. */
    fun verify(file: File): Boolean {
        val sidecar = sidecarFor(file)
        if (!sidecar.isFile) return false
        val parts = sidecar.readText().trim().split(":", limit = 2)
        if (parts.size != 2) return false
        val expectedLength = parts[0].toLongOrNull() ?: return false
        if (expectedLength != file.length()) return false
        val actualHex = sha256(file).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return actualHex == parts[1]
    }

    /** Deletes [file] and its sidecar; ignores failures. */
    fun delete(file: File) {
        runCatching { file.delete() }
        runCatching { sidecarFor(file).delete() }
    }
}
