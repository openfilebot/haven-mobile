package haven.mobile.core.cache

import cloud.filecoin.foc.cache.Config
import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.FblManifest
import cloud.filecoin.foc.cache.PieceCidVerifier
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import cloud.filecoin.foc.cache.Retriever
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class MultipartPlaybackTest {
    @TempDir lateinit var directory: File
    private val key = ByteArray(32) { (it + 1).toByte() }
    private val plain = ByteArray(60) { it.toByte() }
    private val pieces = mutableMapOf<String, ByteArray>()
    private val calls = AtomicInteger()
    private fun cache() = CacheFixture.create(
        Config(cacheDir = directory, quotaBytes = 1L shl 20, enableProviderLookup = false),
        object : Retriever {
            override suspend fun fetch(ref: PieceRef): ByteArray {
                calls.incrementAndGet()
                return pieces.getValue(ref.pieceCid)
            }
        },
    )

    private fun cid(data: ByteArray, codec: Int = 0x55) =
        byteArrayOf(1, codec.toByte(), 0x12, 32) + MessageDigest.getInstance("SHA-256").digest(data)

    private fun car(root: ByteArray, vararg blocks: Pair<ByteArray, ByteArray>): ByteArray {
        var bytes = byteArrayOf(58, 0xa2.toByte(), 0x65) + "roots".toByteArray() +
            byteArrayOf(0x81.toByte(), 0xd8.toByte(), 42, 0x58, 37, 0) + root +
            byteArrayOf(0x67) + "version".toByteArray() + byteArrayOf(1)
        for ((id, block) in blocks) {
            val n = id.size + block.size
            val size = if (n < 128) byteArrayOf(n.toByte())
                else byteArrayOf((n or 128).toByte(), (n shr 7).toByte())
            bytes += size + id + block
        }
        return bytes
    }

    private fun store(payload: ByteArray): PieceRef {
        val bytes = car(cid(payload), cid(payload) to payload)
        val id = PieceCidVerifier.computePieceCidV2(bytes)
        pieces[id] = bytes
        return PieceRef(id, bytes.size.toLong(), emptyList())
    }

    private fun fixture(): List<PieceRef> {
        val iv = ByteArray(12) { it.toByte() }
        val protected = byteArrayOf(0x43, 0xa1.toByte(), 1, 3)
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"),
            javax.crypto.spec.GCMParameterSpec(128, iv))
        cipher.updateAAD(byteArrayOf(0x83.toByte(), 0x68) + "Encrypt0".toByteArray() + protected + 0x40.toByte())
        val blob = byteArrayOf(0xd0.toByte(), 0x83.toByte()) + protected +
            byteArrayOf(0xa1.toByte(), 5, 0x4c) + iv + 0xf6.toByte() + cipher.doFinal(plain)
        val leaves = listOf(blob.copyOfRange(0, 49), blob.copyOfRange(49, blob.size))
        var tree = byteArrayOf(0x82.toByte())
        var index = byteArrayOf(0xa1.toByte(), 0x75) + FblManifest.INDEX_MARKER.toByteArray() + 0x82.toByte()
        val refs = leaves.map { leaf ->
            val ref = store(leaf)
            tree += byteArrayOf(0x82.toByte(), 0x18, leaf.size.toByte(), 0xd8.toByte(), 42, 0x58, 37, 0) + cid(leaf)
            index += byteArrayOf(0x78, ref.pieceCid.length.toByte()) + ref.pieceCid.toByteArray()
            ref
        }
        val root = cid(tree, 0x71)
        val inner = car(root, root to tree, cid(index, 0x71) to index)
        return listOf(store(inner)) + refs
    }

    @Test fun verifiedManifestSurvivesReopenAndNeverMasqueradesAsMedia() = runBlocking {
        val refs = fixture()
        val piece = refs.first()
        cache().use { cache ->
            refs.forEach { cache.file(it) }
            calls.set(0)
            assertNull(cache.openPlaybackRaw(piece))
            assertTrue(runCatching { cache.openAuthenticated(piece, ByteArray(32))?.close() }.isFailure)
            assertNull(cache.knownManifest(piece))
            requireNotNull(cache.openAuthenticated(piece, key)).use {
                assertEquals(plain.size.toLong(), it.length)
                assertArrayEquals(plain.copyOfRange(19, 39), it.readAt(19, 20))
                assertArrayEquals(plain.copyOfRange(1, 9), it.readAt(1, 8))
            }
            assertNull(RawIdentityStore(directory).lookup(piece))
            assertTrue(FblCids.isFblRootCandidate(requireNotNull(cache.knownManifest(piece)).root))
            assertEquals(0, calls.get())
            requireNotNull(cache.openAuthenticated(piece, key, RetrievalPolicy.DeviceOnly)).use {
                assertArrayEquals(plain, it.readAt(0, plain.size))
            }
            assertTrue(cache.remove(refs.last().pieceCid))
            var probes = 0
            assertFalse(cache.availableForKey(piece) { probes++; false })
            assertEquals(1, probes)
            for (policy in listOf(RetrievalPolicy.DeviceOnly, RetrievalPolicy.LocalOnly)) {
                assertTrue(runCatching { cache.openAuthenticated(piece, key, policy)?.close() }.isFailure)
            }
            assertEquals(0, calls.get())
            requireNotNull(cache.openAuthenticated(piece, key)).use {
                assertArrayEquals(plain, it.readAt(0, plain.size))
            }
            assertEquals(1, calls.get())
            assertFalse(cache.exists(refs.last().pieceCid))
        }
        // forJvmTest creates a new in-memory piece index. The wallet hint must
        // survive independently, without claiming the manifest is installed.
        cache().use { reopened ->
            assertNotNull(reopened.knownManifest(piece))
            assertFalse(reopened.exists(piece.pieceCid))
            assertTrue(runCatching { reopened.openAuthenticated(piece, key, RetrievalPolicy.DeviceOnly)?.close() }.isFailure)
            assertEquals(1, calls.get())
        }
    }

    @Test fun tamperedOuterCarCannotPublishAnInnerIdentity() = runBlocking {
        val piece = fixture().first()
        cache().use { cache ->
            val file = cache.file(piece)
            val bytes = file.readBytes()
            bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
            file.writeBytes(bytes)
            calls.set(0)
            assertTrue(runCatching { cache.openAuthenticated(piece, key)?.close() }.isFailure)
            assertNull(cache.knownManifest(piece))
            assertNull(RawIdentityStore(directory).lookup(piece))
            assertEquals(0, calls.get())
        }
    }
}
