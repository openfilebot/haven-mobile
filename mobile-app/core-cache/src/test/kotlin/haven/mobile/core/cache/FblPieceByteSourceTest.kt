package haven.mobile.core.cache

import cloud.filecoin.foc.cache.FblReader
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.security.MessageDigest

/**
 * The stored-file bytes behind an FBL tree must surface at logical offsets
 * unchanged: byte 0 is where the FEE envelope starts, every leaf boundary
 * must be invisible to the reader above (the FEE range source / decryptor),
 * reads past EOF must clamp per [PieceByteSource], and FBL/interrupt errors
 * must obey the [IOException] / [InterruptedIOException] contract.
 */
class FblPieceByteSourceTest {

    private fun sha256(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(data)

    /** CIDv1(raw, sha2-256) bytes for [data], as FblReader expects them. */
    private fun rawCid(data: ByteArray): ByteArray =
        byteArrayOf(0x01, 0x55, 0x12, 0x20) + sha256(data)

    private fun sourceOver(leaf: ByteArray): FblPieceByteSource {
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

    @Test
    fun `reads past totalBytes clamp to EOF per PieceByteSource contract`() {
        val stored = ByteArray(64) { (it + 3).toByte() }
        val source = sourceOver(stored)

        // ProgressiveCarFeeRangeSource probes 4096 head bytes on first open.
        assertArrayEquals(stored, source.readAt(0, 4096))
        assertArrayEquals(stored.copyOfRange(60, 64), source.readAt(60, 32))
        assertArrayEquals(ByteArray(0), source.readAt(64, 16))
        assertArrayEquals(ByteArray(0), source.readAt(100, 16))
        assertArrayEquals(ByteArray(0), source.readAt(0, 0))
    }

    @Test
    fun `multi-leaf FBL tree reads seamlessly across leaf boundaries`() {
        val leafA = "hello ".toByteArray()
        val leafB = "fbl ".toByteArray()
        val leafC = "world".toByteArray()
        val cidA = rawCid(leafA)
        val cidB = rawCid(leafB)
        val cidC = rawCid(leafC)

        fun link(cid: ByteArray) = byteArrayOf(0xD8.toByte(), 0x2A, 0x58, 0x25, 0x00) + cid
        val rootBlock = byteArrayOf(0x83.toByte()) +
            byteArrayOf(0x82.toByte(), leafA.size.toByte()) + link(cidA) +
            byteArrayOf(0x82.toByte(), leafB.size.toByte()) + link(cidB) +
            byteArrayOf(0x82.toByte(), leafC.size.toByte()) + link(cidC)
        val rootCid = byteArrayOf(0x01, 0x71, 0x12, 0x20) + sha256(rootBlock)

        fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val blocks = mapOf(
            rootCid.hex() to rootBlock,
            cidA.hex() to leafA,
            cidB.hex() to leafB,
            cidC.hex() to leafC,
        )
        val reader = FblReader(rootCid) { cid ->
            blocks[cid.hex()] ?: error("missing block ${cid.hex()}")
        }
        val source = FblPieceByteSource(reader)

        assertEquals(15L, source.totalBytes)
        assertArrayEquals("hello fbl world".toByteArray(), source.readAt(0, 15))
        assertArrayEquals("o fbl w".toByteArray(), source.readAt(4, 7))
    }

    @Test
    fun `FblException and negative bounds surface as IOException`() {
        val data = "abc".toByteArray()
        val failing = FblPieceByteSource(
            FblReader(rawCid(data)) { throw IllegalStateException("leaf unavailable") },
        )
        assertThrows(IOException::class.java) { failing.readAt(0, 3) }
        assertThrows(IOException::class.java) { sourceOver(data).readAt(-1, 1) }
        assertThrows(IOException::class.java) { sourceOver(data).readAt(0, -1) }
    }

    @Test
    fun `interrupted leaf fetch propagates InterruptedIOException and preserves interrupt status`() {
        val leafA = "aaaa".toByteArray()
        val cidA = rawCid(leafA)
        val rootBlock = byteArrayOf(0x81.toByte(), 0x82.toByte(), 0x04, 0xD8.toByte(), 0x2A, 0x58, 0x25, 0x00) + cidA
        val rootCid = byteArrayOf(0x01, 0x71, 0x12, 0x20) + sha256(rootBlock)

        val reader = FblReader(rootCid) { cid ->
            if (cid.contentEquals(rootCid)) rootBlock
            else throw InterruptedException("exoplayer seek cancellation")
        }
        val source = FblPieceByteSource(reader)
        try {
            assertThrows(InterruptedIOException::class.java) { source.readAt(0, 4) }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `bare reader source reports complete immediately`() {
        val source = sourceOver("ready".toByteArray())
        assertTrue(source.isComplete)
        var notified = 0
        source.onVerifiedComplete { notified++ }.close()
        assertEquals(1, notified)
    }
}
