package haven.mobile.core.cache

import cloud.filecoin.foc.cache.FblReader
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.security.MessageDigest

/**
 * The stored-file bytes behind an FBL tree must surface at logical offsets
 * unchanged: byte 0 is where the FEE envelope starts, and every leaf boundary
 * must be invisible to the reader above (the FEE range source / decryptor).
 */
class FblPieceByteSourceTest {

    /** CIDv1(raw, sha2-256) bytes for [data], as FblReader expects them. */
    private fun rawCid(data: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return byteArrayOf(0x01, 0x55, 0x12, 0x20) + digest
    }

    private fun sourceOver(vararg leaves: ByteArray): FblPieceByteSource {
        require(leaves.size == 1) { "single-leaf reader fixture" }
        val leaf = leaves[0]
        val reader = FblReader(rawCid(leaf)) { leaf }
        return FblPieceByteSource(reader)
    }

    @Test
    fun `logical reads return stored bytes from offset zero`() {
        val stored = byteArrayOf(0xD8.toByte(), 0x60) + ByteArray(64) { (it * 7).toByte() }
        val source = sourceOver(stored)

        assertEquals(stored.size.toLong(), source.totalBytes)
        assertArrayEquals(stored.copyOfRange(0, 16), source.readAt(0, 16))
        assertArrayEquals(stored.copyOfRange(40, 66), source.readAt(40, 26))
        assertArrayEquals(stored, source.readAt(0, stored.size))
    }

    @Test
    fun `awaitTotalBytes reports the stored length`() {
        val stored = ByteArray(128) { it.toByte() }
        assertEquals(128L, sourceOver(stored).awaitTotalBytes())
    }
}
