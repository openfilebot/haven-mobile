package haven.mobile.core.cache

import cloud.filecoin.foc.cache.FblReader
import java.io.IOException

/**
 * [PieceByteSource] over an FBL (Filecoin Byte List) tree, backed by foc-cache's
 * [FblReader]: logical offset 0 is byte 0 of the first leaf, so the FEE envelope
 * at the head of the stored file parses exactly as it does for a legacy
 * single-piece upload. Leaf fetches go through foc-cache's piece fanout
 * (see `FocCache.openFbl`), supplying whole-leaf bytes on demand.
 */
class FblPieceByteSource(
    private val reader: FblReader,
) : PieceByteSource {

    override val totalBytes: Long? get() = reader.size()

    @Throws(IOException::class)
    override fun readAt(offset: Long, length: Int): ByteArray = reader.readAt(offset, length)

    @Throws(IOException::class)
    override fun awaitTotalBytes(): Long = reader.size()

    /** [FblReader] holds no handles; leaf transfers are owned by foc-cache. */
    override fun close() = Unit
}
