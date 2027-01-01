package haven.mobile.feature.watch

import cloud.filecoin.foc.cache.FeePlayback
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import kotlinx.coroutines.runBlocking
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException

/** Media3 calls from a loader thread. Offsets and lengths are plaintext-relative; foc owns the key and ciphertext. */
internal class AuthenticatedSource(private val reader: FeePlayback) : FeeRangeSource, Closeable {
    override fun sizeLong(): Long = reader.length
    override fun size(): Int = Math.toIntExact(reader.length)
    override fun readAt(offset: Int, length: Int) = readAt(offset.toLong(), length)

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > reader.length - length) {
            throw IOException("Invalid playback range")
        }
        return try {
            runBlocking { reader.readAt(offset, length) }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Playback interrupted").apply { initCause(e) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Authenticated playback unavailable", e)
        }
    }

    override fun close() = reader.close()
}
