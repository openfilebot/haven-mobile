package haven.mobile.feature.watch

import cloud.filecoin.foc.cache.RawContentReader
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException

/** Media3 calls from a loader thread. The reader owns the verified, open CAR descriptor. */
internal class DeviceRawSource(private val reader: RawContentReader) : FeeRangeSource, Closeable {
    var envelope: dev.ic.kotlin.crypto.fee.FeeEnvelope? = null

    override fun sizeLong(): Long = reader.length
    override fun size(): Int = Math.toIntExact(reader.length)
    override fun readAt(offset: Int, length: Int) = readAt(offset.toLong(), length)

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > reader.length - length) {
            throw IOException("Invalid ciphertext range")
        }
        return try {
            runBlocking { reader.readAt(offset, length) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Playback interrupted").apply { initCause(e) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Device ciphertext unavailable", e)
        }
    }

    override fun close() = reader.close()
}

/** A verified but non-seekable envelope is not a cache miss. */
internal sealed interface DeviceOpen {
    data object Stage : DeviceOpen
    class Stream(val source: DeviceRawSource) : DeviceOpen
}

/** Null alone permits a probe for a different storage layout. */
internal suspend fun haven.mobile.core.cache.HavenCache.openDeviceStream(
    piece: cloud.filecoin.foc.cache.PieceRef,
    encrypted: Boolean,
): DeviceOpen? {
    var pending: DeviceRawSource? = null
    try {
        val stream = withContext(Dispatchers.IO) {
            val source = DeviceRawSource(openPlaybackRaw(piece) ?: return@withContext null)
            pending = source
            if (encrypted) {
                val env = dev.ic.kotlin.crypto.fee.Fee.readEnvelope(source)
                if (env.alg != dev.ic.kotlin.crypto.fee.Fee.ALG_STREAM || env.plaintextLengthLong == null) {
                    return@withContext DeviceOpen.Stage
                }
                source.envelope = env
            }
            ensureActive()
            DeviceOpen.Stream(source)
        }
        if (stream is DeviceOpen.Stream) pending = null
        return stream
    } finally {
        // Also covers cancellation while dispatching the verified descriptor back to the caller.
        pending?.close()
    }
}
