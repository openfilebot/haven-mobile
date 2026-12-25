package haven.mobile.core.cache

import cloud.filecoin.foc.cache.CarException
import cloud.filecoin.foc.cache.FblException
import cloud.filecoin.foc.cache.FblReader
import cloud.filecoin.foc.cache.FblSession
import java.io.IOException
import java.io.InterruptedIOException

/**
 * [PieceByteSource] over an FBL (Filecoin Byte List) tree, backed by foc-cache's
 * [FblSession] (or a bare [FblReader] in unit tests): logical offset 0 is byte 0
 * of the first leaf, so the FEE envelope at the head of the stored file parses
 * exactly as it does for a legacy single-piece upload.
 *
 *  - Clamps reads past [totalBytes] to EOF per [PieceByteSource]'s contract.
 *  - Preserves [InterruptedIOException] on thread interrupts (ExoPlayer seeks) and
 *    translates [FblException] / [CarException] into [IOException].
 *  - Implements [VerifiedCompletionSource] over [FblSession] so `StreamingSession`
 *    fires residency and audio-chapter hooks once every leaf piece resides on disk.
 */
class FblPieceByteSource private constructor(
    private val reader: FblReader,
    private val session: FblSession?,
) : PieceByteSource, VerifiedCompletionSource {

    constructor(reader: FblReader) : this(reader, null)
    constructor(session: FblSession) : this(session.reader, session)

    @Volatile
    private var cachedTotal: Long? = null

    override val totalBytes: Long?
        get() = cachedTotal ?: runCatching { reader.size() }
            .getOrNull()
            ?.also { cachedTotal = it }

    override val isComplete: Boolean
        get() = session?.isComplete ?: true

    @Throws(IOException::class)
    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0L || length < 0) {
            throw IOException("Negative read bounds: offset=$offset, length=$length")
        }
        if (length == 0) return ByteArray(0)
        val total = awaitTotalBytes()
        if (offset >= total) return ByteArray(0)
        val clamped = minOf(length.toLong(), total - offset).toInt()
        session?.notifyReadOffset(offset)
        return try {
            reader.readAt(offset, clamped)
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: FblException) {
            throw IOException("FBL read failed at $offset/$clamped: ${e.message}", e)
        } catch (e: CarException) {
            throw IOException("FBL CAR unwrap failed at $offset/$clamped: ${e.message}", e)
        }
    }

    @Throws(IOException::class)
    override fun awaitTotalBytes(): Long {
        cachedTotal?.let { return it }
        return try {
            reader.size().also { cachedTotal = it }
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            throw e
        } catch (e: FblException) {
            throw IOException("FBL size failed: ${e.message}", e)
        } catch (e: CarException) {
            throw IOException("FBL CAR size failed: ${e.message}", e)
        }
    }

    override fun onVerifiedComplete(listener: () -> Unit): AutoCloseable {
        val active = session
        if (active != null) return active.onVerifiedComplete(listener)
        listener()
        return AutoCloseable {}
    }

    override fun close() {
        session?.close()
    }
}
