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

    @Test fun authenticatedPlaybackSeeksWithoutRefetchOrFallback() = runBlocking {
        val key = ByteArray(32) { (it + 1).toByte() }
        val iv = ByteArray(12) { it.toByte() }
        val plain = ByteArray(29) { (it * 3).toByte() }
        val protected = byteArrayOf(0x43, 0xa1.toByte(), 1, 3)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv))
        cipher.updateAAD(byteArrayOf(0x83.toByte(), 0x68) + "Encrypt0".toByteArray() + protected + 0x40.toByte())
        val blob = byteArrayOf(0xd0.toByte(), 0x83.toByte()) + protected +
            byteArrayOf(0xa1.toByte(), 5, 0x4c) + iv + 0xf6.toByte() + cipher.doFinal(plain)
        val root = cid.copyOf(4) + MessageDigest.getInstance("SHA-256").digest(blob)
        val header = car(root).dropLast(1 + cid.size + payload.size).toByteArray()
        val bytes = header + (root.size + blob.size).toByte() + root + blob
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
            assertNull(cache.openAuthenticated(piece, key))
            assertEquals(0, calls)
            cache.file(piece)
            assertTrue(runCatching { cache.openAuthenticated(piece, ByteArray(32))?.close() }.isFailure)
            assertNull(RawIdentityStore(directory).lookup(piece))
            requireNotNull(cache.openAuthenticated(piece, key)).use {
                assertEquals(plain.size.toLong(), it.length)
                assertArrayEquals(plain.copyOfRange(21, 29), it.readAt(21, 8))
                assertArrayEquals(plain.copyOfRange(1, 7), it.readAt(1, 6))
            }
            assertEquals(blob.size.toLong(), RawIdentityStore(directory).lookup(piece)?.logicalSize)
            assertEquals(1, calls)
        } finally {
            cache.close()
        }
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
