package haven.mobile.core.cache

import cloud.filecoin.foc.cache.Config
import cloud.filecoin.foc.cache.PieceCidVerifier
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.Retriever
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PlaybackRawTest {
    @TempDir lateinit var directory: File

    private val payload = ByteArray(37) { it.toByte() }
    private val cid = byteArrayOf(1, 0x55, 0x12, 32) + MessageDigest.getInstance("SHA-256").digest(payload)

    // CARv1: { roots: [42(h'00' + cid)], version: 1 }, then a single raw block.
    private fun car(root: ByteArray = cid): ByteArray {
        val header = byteArrayOf(0xa2.toByte(), 0x65) + "roots".toByteArray() +
            byteArrayOf(0x81.toByte(), 0xd8.toByte(), 42, 0x58, 37, 0) + root +
            byteArrayOf(0x67) + "version".toByteArray() + byteArrayOf(1)
        return byteArrayOf(header.size.toByte()) + header + byteArrayOf((cid.size + payload.size).toByte()) +
            cid + payload
    }

    @Test fun verifiedReopenDoesNotFetchAndCorruptionCannotFallThrough() = runBlocking {
        val bytes = car()
        val piece = PieceRef(PieceCidVerifier.computePieceCidV2(bytes), bytes.size.toLong(), emptyList())
        var calls = 0
        val cache = CacheFixture.create(
            Config(cacheDir = directory, quotaBytes = 1L shl 20, enableProviderLookup = false),
            object : Retriever {
                override suspend fun fetch(ref: PieceRef): ByteArray {
                    calls++
                    return bytes
                }
            },
        )
        try {
            assertNull(cache.openPlaybackRaw(piece))
            assertEquals(0, calls)
            val file = cache.file(piece)
            repeat(2) {
                requireNotNull(cache.openPlaybackRaw(piece)).use {
                    assertArrayEquals(payload.copyOfRange(3, 21), it.readAt(3, 18))
                }
            }
            assertEquals(payload.size.toLong(), RawIdentityStore(directory).lookup(piece)?.logicalSize)
            file.writeBytes(bytes.copyOf().apply { this[lastIndex] = 99 })
            assertTrue(runCatching { cache.openPlaybackRaw(piece)?.close() }.isFailure)
            assertEquals(1, calls)
        } finally {
            cache.close()
        }
    }

    @Test fun mismatchedRootDoesNotSeedAnIdentity() = runBlocking {
        val bytes = car(cid.copyOf().apply { this[lastIndex] = 0 })
        val piece = PieceRef(PieceCidVerifier.computePieceCidV2(bytes), bytes.size.toLong(), emptyList())
        val cache = CacheFixture.create(
            Config(cacheDir = directory, quotaBytes = 1L shl 20, enableProviderLookup = false),
            object : Retriever { override suspend fun fetch(ref: PieceRef) = bytes },
        )
        try {
            cache.file(piece)
            assertTrue(runCatching { cache.openPlaybackRaw(piece)?.close() }.isFailure)
            assertNull(RawIdentityStore(directory).lookup(piece))
        } finally {
            cache.close()
        }
    }

    @Test fun trailingFramesAndTruncatedLengthsAreNotSingleBlocks() {
        val bytes = car()
        val piece = PieceRef(PieceCidVerifier.computePieceCidV2(bytes), bytes.size.toLong(), emptyList())
        val file = File(directory, "fixture")
        for (invalid in listOf(bytes + byteArrayOf(1, 2), bytes.copyOf(25), ByteArray(10) { -1 })) {
            file.writeBytes(invalid)
            assertNull(singleBlockCandidate(file, piece))
        }
    }
}
