package haven.mobile.feature.watch

import cloud.filecoin.foc.cache.RetrievalPolicy
import dev.ic.kotlin.cbor.CborEncoder
import dev.ic.kotlin.cbor.CborValue
import dev.ic.kotlin.crypto.fee.Fee
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class DeviceRawSourceTest {

    @TempDir
    lateinit var tempDir: File

    private val kek = ByteArray(32) { (it + 1).toByte() }
    private val cek = ByteArray(32) { (it + 0x40).toByte() }
    private val plaintext = ByteArray(10_000) { ((it * 7) % 251).toByte() }
    @Test
    fun `verified device CAR feeds authenticated seeks without another provider call`() = kotlinx.coroutines.runBlocking {
        val blob = buildBlob()
        val root = cid(RAW_CODEC, blob)
        val header = CborEncoder.encode(CborValue.CborMap(linkedMapOf(
            CborValue.CborTextString("roots") to CborValue.CborArray(listOf(
                CborValue.CborTag(42L, CborValue.CborByteString(byteArrayOf(0) + root)),
            )),
            CborValue.CborTextString("version") to CborValue.CborUnsigned(1L),
        )))
        val car = varint(header.size.toLong()) + header + varint((root.size + blob.size).toLong()) + root + blob
        val piece = cloud.filecoin.foc.cache.PieceRef(
            cloud.filecoin.foc.cache.PieceCidVerifier.computePieceCidV2(car), car.size.toLong(), emptyList(),
        )
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val cache = CacheFixture.create(
            cloud.filecoin.foc.cache.Config(cacheDir = tempDir, quotaBytes = 1L shl 20, enableProviderLookup = false),
            object : cloud.filecoin.foc.cache.Retriever {
                override suspend fun fetch(ref: cloud.filecoin.foc.cache.PieceRef): ByteArray {
                    calls.incrementAndGet()
                    return car
                }
            },
        )
        try {
            val file = cache.file(piece)
            assertEquals(1, calls.get())
            val ref = cloud.filecoin.foc.cache.RawContentRef(cloud.filecoin.foc.cache.FblCids.encode(root), blob.size.toLong(), piece)
            assertEquals(blob.size.toLong(), ref.logicalSize)
            val policy = cloud.filecoin.foc.cache.RetrievalPolicy.DeviceOnly
            val source = DeviceRawSource(cache.openRawContent(ref, policy))
            val ds = FeeDataSource(source, kek.copyOf(), true, plaintext.size.toLong())
            ds.begin(4089, 30)
            val bytes = ByteArray(30)
            assertEquals(7, ds.read(bytes, 0, 30))
            assertEquals(23, ds.read(bytes, 7, 23))
            assertArrayEquals(plaintext.copyOfRange(4089, 4119), bytes)
            ds.close()
            assertEquals(1, calls.get())
            val restored = ref
            for (intent in listOf(RetrievalPolicy.LocalFirst, RetrievalPolicy.LocalOnly)) {
                cache.openRawContent(restored, intent).use {
                    assertArrayEquals(blob.copyOfRange(17, 33), it.readAt(17, 16))
                }
                assertEquals(1, calls.get())
            }
            cache.openRawContent(restored, RetrievalPolicy.RemoteOnly).use {
                assertArrayEquals(blob.copyOfRange(17, 33), it.readAt(17, 16))
            }
            assertEquals(2, calls.get())
            file.writeBytes(car.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() })
            DeviceRawSource(cache.openRawContent(ref, policy)).use {
                assertThrows(IOException::class.java) { it.readAt(0, 1) }
            }
            DeviceRawSource(cache.openRawContent(restored, RetrievalPolicy.LocalOnly)).use {
                assertThrows(IOException::class.java) { it.readAt(0, 1) }
            }
            assertEquals(2, calls.get())
            cache.openRawContent(restored, RetrievalPolicy.LocalFirst).use {
                assertArrayEquals(blob.copyOfRange(17, 33), it.readAt(17, 16))
            }
            assertEquals(3, calls.get())
        } finally {
            cache.close()
        }
    }

    private fun cid(codec: Long, payload: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("SHA-256").digest(payload)
        val out = ByteArrayOutputStream()
        out.write(varint(1))
        out.write(varint(codec))
        out.write(varint(0x12))
        out.write(varint(digest.size.toLong()))
        out.write(digest)
        return out.toByteArray()
    }

    private fun varint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        do {
            var b = (v and 0x7F).toInt()
            v = v ushr 7
            if (v != 0L) b = b or 0x80
            out.write(b)
        } while (v != 0L)
        return out.toByteArray()
    }

    // ---- FEE Scheme 2 blob (mirrors core-crypto FeeDecryptionTest's encoder) ----

    private fun buildBlob(chunkSize: Int = 4096): ByteArray {
        val baseNonce = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07)
        val protectedMap = CborValue.CborMap(
            linkedMapOf(
                CborValue.CborUnsigned(1L) to CborValue.CborNegative(Fee.ALG_STREAM),
                CborValue.CborUnsigned(5L) to CborValue.CborByteString(baseNonce),
                CborValue.CborUnsigned(16L) to CborValue.CborTextString(Fee.TYP_FEE),
                CborValue.CborNegative(-1L) to CborValue.CborUnsigned(chunkSize.toLong()),
                CborValue.CborNegative(-65789L) to CborValue.CborUnsigned(plaintext.size.toLong()),
            ),
        )
        val protectedBytes = CborEncoder.encode(protectedMap)
        val recipient = CborValue.CborArray(
            listOf(
                CborValue.CborByteString(ByteArray(0)),
                CborValue.CborMap(
                    linkedMapOf(CborValue.CborUnsigned(1L) to CborValue.CborNegative(Fee.ALG_A256KW)),
                ),
                CborValue.CborByteString(aesKeyWrap(kek, cek)),
            ),
        )
        val envelopeBytes = CborEncoder.encode(
            CborValue.CborTag(
                tag = 96L,
                value = CborValue.CborArray(
                    listOf(
                        CborValue.CborByteString(protectedBytes),
                        CborValue.CborMap(emptyMap()),
                        CborValue.CborNull,
                        CborValue.CborArray(listOf(recipient)),
                    ),
                ),
            ),
        )
        val aad = CborEncoder.encode(
            CborValue.CborArray(
                listOf(
                    CborValue.CborTextString("Encrypt"),
                    CborValue.CborByteString(protectedBytes),
                    CborValue.CborByteString(ByteArray(0)),
                ),
            ),
        )
        val out = ByteArrayOutputStream()
        out.write(envelopeBytes)
        val chunkCount = maxOf(1, (plaintext.size + chunkSize - 1) / chunkSize)
        for (i in 0 until chunkCount) {
            val slice = plaintext.copyOfRange(i * chunkSize, minOf((i + 1) * chunkSize, plaintext.size))
            val nonce = ByteArray(12)
            System.arraycopy(baseNonce, 0, nonce, 0, 7)
            nonce[7] = ((i ushr 24) and 0xff).toByte()
            nonce[8] = ((i ushr 16) and 0xff).toByte()
            nonce[9] = ((i ushr 8) and 0xff).toByte()
            nonce[10] = (i and 0xff).toByte()
            nonce[11] = if (i == chunkCount - 1) 0x01 else 0x00
            val gcm = Cipher.getInstance("AES/GCM/NoPadding")
            gcm.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
            gcm.updateAAD(aad)
            out.write(gcm.doFinal(slice))
        }
        return out.toByteArray()
    }

    private fun aesKeyWrap(kek: ByteArray, plain: ByteArray): ByteArray {
        val ecb = Cipher.getInstance("AES/ECB/NoPadding")
        ecb.init(Cipher.ENCRYPT_MODE, SecretKeySpec(kek, "AES"))
        val n = plain.size / 8
        var a = ByteArray(8) { 0xA6.toByte() }
        val b = Array(n) { plain.copyOfRange(it * 8, it * 8 + 8) }
        for (j in 0..5) {
            for (i in 1..n) {
                val block = ByteArray(16)
                System.arraycopy(a, 0, block, 0, 8)
                System.arraycopy(b[i - 1], 0, block, 8, 8)
                val enc = ecb.doFinal(block)
                val msb = enc.copyOfRange(0, 8)
                b[i - 1] = enc.copyOfRange(8, 16)
                val t = (n * j + i).toLong()
                a = ByteArray(8) { k -> (msb[k].toInt() xor ((t ushr (8 * (7 - k))) and 0xff).toInt()).toByte() }
            }
        }
        val out = ByteArray(8 + plain.size)
        System.arraycopy(a, 0, out, 0, 8)
        for (i in 0 until n) System.arraycopy(b[i], 0, out, 8 + i * 8, 8)
        return out
    }

    private companion object {
        const val RAW_CODEC = 0x55L
        const val DAG_PB_CODEC = 0x70L
    }
}
