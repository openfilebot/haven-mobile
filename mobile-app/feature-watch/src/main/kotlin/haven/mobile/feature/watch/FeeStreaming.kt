package haven.mobile.feature.watch

import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide registry of in-flight FEE streaming sessions, keyed by piece CID.
 *
 * The playback service is a manifest-declared [androidx.media3.session.MediaSessionService]
 * the UI talks to through a MediaController, so there is no Hilt graph to hand it a
 * session: WatchViewModel publishes the session here when it opens seekable streaming
 * playback for an item, and the service's data-source factory resolves the
 * `havenfee://stream/<pieceCid>` URI back to it. Sessions outlive individual
 * DataSource open/close cycles (ExoPlayer seeks close and reopen); the registry
 * owns their lifetime and closes them on replace/forget.
 */
object FeeStreamRegistry {

    const val SCHEME = "havenfee"

    private val sessions = ConcurrentHashMap<String, StreamingSession>()

    fun uriFor(pieceCid: String): Uri = "$SCHEME://stream/$pieceCid".toUri()

    /** Publishes [session], closing any superseded session for the same piece. */
    fun register(session: StreamingSession): Uri {
        sessions.put(session.pieceCid, session)?.takeIf { it !== session }?.close()
        return uriFor(session.pieceCid)
    }

    fun sessionFor(uri: Uri): StreamingSession? {
        if (uri.scheme != SCHEME) return null
        val pieceCid = uri.path?.trim('/')?.substringAfterLast('/') ?: return null
        return sessions[pieceCid]
    }

    fun forget(pieceCid: String) {
        sessions.remove(pieceCid)?.close()
    }

    fun forgetAll() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
    }
}

/** Creates [FeeRoutingDataSource] instances for the playback service's player. */
@OptIn(UnstableApi::class)
class FeeRoutingDataSourceFactory : DataSource.Factory {
    override fun createDataSource(): DataSource = FeeRoutingDataSource()
}

/**
 * Routes `havenfee://` URIs to a [FeeDataSource] borrowing the registered
 * [StreamingSession] (seek close/open cycles must not close its source, zero its
 * CEK, or stop the underlying foc transfer), and delegates everything else to a
 * plain [FileDataSource] over the staged plaintext file.
 */
@OptIn(UnstableApi::class)
internal class FeeRoutingDataSource : BaseDataSource(/* isNetwork = */ true) {

    private var inner: DataSource? = null
    private var uri: Uri? = null
    private var session: StreamingSession? = null

    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        check(inner == null)
        try {
            return openDelegate(dataSpec)
        } catch (failure: Throwable) {
            runCatching { close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private fun openDelegate(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val registered = FeeStreamRegistry.sessionFor(dataSpec.uri)
        val delegate: DataSource = if (registered == null) {
            // havenfee:// with a missing/closed session must never silently fall back to a
            // same-path local file (could play wrong/stale plaintext); fail fast with sentinel.
            if (dataSpec.uri.scheme == FeeStreamRegistry.SCHEME) throw IOException("session expired: no streaming session for ${dataSpec.uri}")
            FileDataSource()
        } else if (registered.isClosed) {
            throw IOException("session expired: streaming session for ${dataSpec.uri} is closed")
        } else {
            val borrowed = registered.also { runCatching { it.acquire() }.getOrElse { throw IOException("session expired: ${it.message}") } }
            session = borrowed
            FeeDataSource(
                source = borrowed.source,
                key = ByteArray(0),
                keyIsKek = false,
                plaintextLength = borrowed.lengthBytes,
                preloadedEnvelope = borrowed.envelope,
                preloadedCek = borrowed.cek,
                ownsSource = false,
            )
        }
        inner = delegate
        val length = try {
            delegate.open(dataSpec)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("staging interrupted")
        }
        started = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val result = checkNotNull(inner) { "read before open" }.read(buffer, offset, length)
        if (result > 0) bytesTransferred(result)
        return result
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            inner?.close()
        } finally {
            inner = null
            val borrowed = session
            session = null
            try {
                borrowed?.release()
            } finally {
                if (started) {
                    started = false
                    transferEnded()
                }
            }
        }
    }
}
