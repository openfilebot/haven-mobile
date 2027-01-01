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
import java.util.UUID

/**
 * A queued URI belongs to one live session, not to a reusable piece CID.
 * A speculative warm must never displace the foreground player, even on the same record.
 */
object FeeStreamRegistry {
    const val SCHEME = "havenfee"
    private val sessions = mutableMapOf<String, StreamingSession>()
    private val foreground = mutableMapOf<String, String>()

    fun register(session: StreamingSession, warm: Boolean = false): Uri {
        val uri = ("$SCHEME://stream/" + UUID.randomUUID()).toUri()
        val retired = synchronized(this) {
            val key = uri.toString()
            sessions[key] = session
            if (warm) null else foreground.put(session.recordKey, key)?.let { sessions.remove(it) }
        }
        retired?.let { runCatching { it.close() } }
        return uri
    }

    @Synchronized fun sessionFor(uri: Uri): StreamingSession? =
        if (uri.scheme == SCHEME) sessions[uri.toString()]?.takeUnless { it.isClosed } else null

    fun forget(uri: Uri) {
        val removed = synchronized(this) {
            val key = uri.toString()
            val session = sessions.remove(key) ?: return
            if (foreground[session.recordKey] == key) foreground.remove(session.recordKey)
            session
        }
        runCatching { removed.close() }
    }

    fun forgetAll() {
        val retired = synchronized(this) {
            sessions.values.toList().also {
                sessions.clear()
                foreground.clear()
            }
        }
        retired.forEach { runCatching { it.close() } }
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
            if (borrowed.source is AuthenticatedSource) {
                RangeSourceDataSource(borrowed.source, borrowed.lengthBytes, ownsSource = false)
            } else FeeDataSource(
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
