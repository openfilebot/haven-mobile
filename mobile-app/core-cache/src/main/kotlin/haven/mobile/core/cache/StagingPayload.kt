package haven.mobile.core.cache

import cloud.filecoin.foc.cache.PieceRef
import haven.mobile.core.crypto.stripCarContainer
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Ordinary LocalFirst staging, not a restricted DeviceOnly or LocalOnly request.
 * Only an inapplicable device reader permits the existing live CAR path. A verified
 * logical payload has no outer CAR left, even if its own bytes resemble a CAR.
 */
fun HavenCache.stagingPayload(piece: PieceRef): Flow<ByteArray> = flow {
    currentCoroutineContext().ensureActive()
    val reader = openPlaybackRaw(piece)
    if (reader == null) {
        currentCoroutineContext().ensureActive()
        emitAll(streamLive(piece).stripCarContainer())
        return@flow
    }
    reader.use {
        var offset = 0L
        val length = reader.length
        if (length <= 0) throw IOException("Empty device payload")
        while (offset < length) {
            currentCoroutineContext().ensureActive()
            val count = minOf(length - offset, 256L * 1024).toInt()
            val bytes = reader.readAt(offset, count)
            if (bytes.size != count) throw IOException("Incomplete device payload")
            emit(bytes)
            offset += count
        }
    }
}.flowOn(Dispatchers.IO).buffer(0)
