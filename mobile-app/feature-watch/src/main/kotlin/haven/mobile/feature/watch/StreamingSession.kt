
package haven.mobile.feature.watch

import dev.ic.kotlin.crypto.fee.FeeEnvelope
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import haven.mobile.core.cache.PieceByteSource
import haven.mobile.core.cache.VerifiedCompletionSource
import java.io.Closeable

/**
 * Shared per-piece playback state kept alive across ExoPlayer's seek-driven
 * `DataSource.close()`/`open()` cycles (`open(0) -> close() -> open(end) -> close() ->
 * open(start)` for a trailing container index).
 *
 * One session owns the seekable piece lease, its CAR-indexed [FeeRangeSource], the parsed
 * FEE [envelope] and the once-unwrapped CEK, so a seek re-open re-reads zero head bytes,
 * re-parses no CBOR, re-runs no A256KW unwrap, and — critically — never closes the foc
 * transfer that a plain `DataSource.close()` used to abort. Individual DataSources borrow
 * the session via [acquire]/[release]; the owner (WatchViewModel) [close]s it when the piece
 * is forgotten or the identity leaves.
 */
class StreamingSession(
    val recordKey: String,
    val pieceCid: String,
    val source: FeeRangeSource,
    /** Parsed once at session creation; null for clear (unencrypted) media. */
    val envelope: FeeEnvelope?,
    /** CEK unwrapped once at session creation; null for clear media. */
    val cek: ByteArray?,
    /** Declared plaintext length for gated media; total blob length for clear media. */
    val lengthBytes: Long,
    pieceSource: PieceByteSource? = null,
    onVerifiedComplete: (() -> Unit)? = null,
) : Closeable {

    private var borrowers = 0
    private val completionSubscription: AutoCloseable? =
        if (pieceSource is VerifiedCompletionSource && onVerifiedComplete != null) {
            pieceSource.onVerifiedComplete(onVerifiedComplete)
        } else {
            null
        }

    @Volatile
    private var closed = false

    init {
        if (source is AuthenticatedSource) source.retire = ::close
    }

    val isClosed: Boolean get() = closed

    /** Number of DataSources currently borrowing this session (diagnostics/tests). */
    val borrowerCount: Int get() = synchronized(this) { borrowers }

    @Synchronized fun acquire() {
        check(!closed) { "Playback session has ended" }
        borrowers++
    }

    fun release() {
        val last = synchronized(this) {
            check(borrowers > 0) { "Unbalanced playback release" }
            --borrowers == 0 && closed
        }
        if (last) teardown()
    }

    override fun close() {
        val idle = synchronized(this) {
            if (closed) return
            closed = true
            borrowers == 0
        }
        runCatching { completionSubscription?.close() }
        if (idle) teardown()
    }

    private fun teardown() {
        try {
            (source as? Closeable)?.close()
        } finally {
            cek?.fill(0)
        }
    }
}
