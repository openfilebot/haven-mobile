
package haven.mobile.feature.watch

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import dev.ic.kotlin.crypto.fee.Fee
import dev.ic.kotlin.crypto.fee.FeeRangeSource
import haven.mobile.core.cache.PieceByteSource
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** One raw-leaf payload of the FEE blob, at [fileStart] in the CAR file. */
internal data class CarExtent(val logicalStart: Long, val fileStart: Long, val length: Long)

private data class CidInfo(val codec: Long, val length: Int, val multihash: ByteArray)

private fun readVarintBytes(data: ByteArray, offset: Int): Pair<Long, Int>? {
    var value = 0L
    var shift = 0
    var pos = offset
    while (pos < data.size && pos - offset < 10) {
        val b = data[pos].toInt() and 0xFF
        value = value or ((b and 0x7F).toLong() shl shift)
        pos++
        if (b and 0x80 == 0) return value to pos
        shift += 7
    }
    return null
}

private fun varintLength(value: Long): Int {
    var v = value
    var n = 1
    while (v >= 0x80) {
        v = v ushr 7
        n++
    }
    return n
}

private fun parseCidBytes(data: ByteArray, offset: Int): CidInfo? {
    val (version, p1) = readVarintBytes(data, offset) ?: return null
    if (version != 1L) return null
    val (codec, p2) = readVarintBytes(data, p1) ?: return null
    val (_, p3) = readVarintBytes(data, p2) ?: return null
    val (digestLen, p4) = readVarintBytes(data, p3) ?: return null
    if (digestLen <= 0 || digestLen > 128 || data.size - p4 < digestLen) return null
    val end = p4 + digestLen.toInt()
    // The multihash starts at its code varint (p2), matching bare dag-pb link hashes.
    return CidInfo(codec, end - offset, data.copyOfRange(p2, end))
}

private data class DagPbLink(val hash: ByteArray, val tsize: Long?)

/** Parses dag-pb `PBLink`s (field 2) keeping each link's cumulative size (field 3). */
private fun parseDagPbLinksWithSizes(node: ByteArray): List<DagPbLink>? {
    val out = mutableListOf<DagPbLink>()
    var pos = 0
    fun varintAt(p: Int): Pair<Long, Int>? = readVarintBytes(node, p)
    while (pos < node.size) {
        val (tag, afterTag) = varintAt(pos) ?: return null
        pos = afterTag
        val field = tag ushr 3
        when (tag and 0x07) {
            0L -> pos = varintAt(pos)?.second ?: return null
            1L -> pos += 8
            5L -> pos += 4
            2L -> {
                val (len, start) = varintAt(pos) ?: return null
                if (len < 0 || start + len > node.size) return null
                val end = (start + len).toInt()
                if (field == 2L) {
                    var hash: ByteArray? = null
                    var tsize: Long? = null
                    var q = start
                    while (q < end) {
                        val (ltag, lAfter) = varintAt(q) ?: return null
                        q = lAfter
                        when (ltag and 0x07) {
                            0L -> {
                                val (v, nq) = varintAt(q) ?: return null
                                if (ltag ushr 3 == 3L) tsize = v
                                q = nq
                            }
                            1L -> q += 8
                            5L -> q += 4
                            2L -> {
                                val (llen, lstart) = varintAt(q) ?: return null
                                if (llen < 0 || lstart + llen > end) return null
                                if (ltag ushr 3 == 1L) {
                                    val raw = node.copyOfRange(lstart, (lstart + llen).toInt())
                                    // JS importers (Helia/@ipld/dag-pb) write the full
                                    // CIDv1 bytes here, not a bare multihash; normalize
                                    // so link hashes compare equal to CID multihashes.
                                    hash = parseCidBytes(raw, 0)?.multihash ?: raw
                                }
                                q = (lstart + llen).toInt()
                            }
                            else -> return null
                        }
                        if (q > end) return null
                    }
                    out += DagPbLink(hash ?: return null, tsize)
                }
                pos = end
            }
            else -> return null
        }
        if (pos > node.size) return null
    }
    return out
}

/**
 * O(1)-read CARv1 index: derives every raw-leaf extent from the 4 KiB head plus a
 * tail read, without scanning frame headers in between. This is what makes
 * playback independent of who uploaded the piece and how their tool chunked
 * it: any container (trailing or leading `moov`, audio, anything) can be
 * range-decrypted at any offset once the CAR leaves are indexed.
 *
 * Fast paths, all fully validated before use (any mismatch returns null and
 * the caller falls back to sequential frame indexing, so non-standard CARs
 * stay correct):
 *  - single-block piece: the head alone shows one raw frame filling the file;
 *  - multi-block UnixFS piece, root trailing (the filecoin-pin/Helia shape)
 *    or leading (Kubo shape): the dag-pb root's links name the leaves in
 *    order, directly (flat root, up to the importer's link width) or through
 *    intermediate dag-pb nodes (multi-level tree for larger files, whose
 *    frames sit next to the root and are picked up by the same tail scan).
 *    Leaf file offsets are arithmetic from the first leaf frame's position
 *    and CID length — checked by landing exactly on the first non-leaf frame
 *    after the leaves and by matching the first leaf's multihash.
 */
internal object CarFastIndex {
    const val RAW_CODEC = 0x55L
    const val DAG_PB_CODEC = 0x70L
    private const val MAX_TAIL_WINDOW_BYTES = 32 * 1024 * 1024
    private const val HEAD_BYTES = 4096
    private const val MAX_TREE_DEPTH = 8

    private class DagPbFrame(val frameStart: Long, val frameEnd: Long, val payload: ByteArray)

    fun tryIndex(readAt: (Long, Int) -> ByteArray, total: Long): List<CarExtent>? {
        if (total <= 0) return null
        val head = readAt(0, minOf(total, HEAD_BYTES.toLong()).toInt())
        val (headerLen, headerStart) = readVarintBytes(head, 0) ?: return null
        if (headerLen <= 0 || headerLen > 4096 || headerStart + headerLen > head.size) return null
        val header = head.copyOfRange(headerStart, (headerStart + headerLen).toInt())
        if (!containsVersion1(header)) return null
        val firstFramePos = headerStart + headerLen
        if (firstFramePos >= total) return null

        val firstHead = readAt(firstFramePos, minOf(256L, total - firstFramePos).toInt())
        val (firstFrameLen, firstCidStart) = readVarintBytes(firstHead, 0) ?: return null
        val firstCid = parseCidBytes(firstHead, firstCidStart) ?: return null
        val firstPayloadStart = firstFramePos + firstCidStart + firstCid.length
        val firstPayloadLen = firstFrameLen - firstCid.length
        if (firstPayloadLen < 0) return null
        if (firstCid.codec == RAW_CODEC && firstPayloadStart + firstPayloadLen == total) {
            return listOf(CarExtent(0, firstPayloadStart, firstPayloadLen))
        }

        // Collect every dag-pb frame in the tail window, keyed by the
        // multihash links use to name it, widening the window until the
        // tree resolves or the cap is hit. Intermediate UnixFS nodes sit
        // beside the root, so one tail scan normally picks up the whole
        // tree; the leaves themselves are never read here.
        var window = minOf(total - firstFramePos, 1024 * 1024L)
        while (true) {
            val tailStart = total - window
            val tail = readAt(tailStart, window.toInt())
            val dagPbFrames = mutableListOf<DagPbFrame>()
            val nodesByHash = HashMap<String, ByteArray>()
            for (i in tail.indices) {
                val (frameLen, cidStartRel) = readVarintBytes(tail, i) ?: continue
                val cid = parseCidBytes(tail, cidStartRel) ?: continue
                if (cid.codec != DAG_PB_CODEC) continue
                val payloadStartAbs = tailStart + cidStartRel + cid.length
                val payloadLen = frameLen - cid.length
                if (payloadLen <= 0 || payloadStartAbs + payloadLen > total) continue
                val payload = tail.copyOfRange(
                    (payloadStartAbs - tailStart).toInt(),
                    (payloadStartAbs - tailStart + payloadLen).toInt(),
                )
                dagPbFrames += DagPbFrame(
                    tailStart + i,
                    tailStart + i + (cidStartRel - i) + frameLen,
                    payload,
                )
                nodesByHash[multihashOf(payload).toHex()] = payload
            }

            // Candidate roots: a trailing dag-pb frame, or the first frame
            // itself when the writer put the root first.
            val candidates = mutableListOf<Pair<ByteArray, Long>>() // payload to leavesStart
            for (frame in dagPbFrames) {
                if (frame.frameEnd == total && firstCid.codec == RAW_CODEC) {
                    candidates += frame.payload to firstFramePos
                }
            }
            if (firstCid.codec == DAG_PB_CODEC && firstPayloadLen <= total - firstPayloadStart) {
                val rootPayload = readAt(firstPayloadStart, firstPayloadLen.toInt())
                candidates += rootPayload to (firstPayloadStart + firstPayloadLen)
            }

            var missingNode = false
            for ((rootPayload, leavesStart) in candidates) {
                val sizes = expandLeaves(rootPayload, nodesByHash, depth = 0) { missingNode = true }
                    ?: continue
                if (sizes.size < 2) continue
                // The first leaf frame must be where the leaves are said to
                // start, and its multihash must match the tree's first link.
                val leafHead = readAt(leavesStart, minOf(256L, total - leavesStart).toInt())
                val (_, leafCidStart) = readVarintBytes(leafHead, 0) ?: continue
                val leafCid = parseCidBytes(leafHead, leafCidStart) ?: continue
                if (leafCid.codec != RAW_CODEC) continue
                val firstLeafHash = firstLeafHash(rootPayload, nodesByHash) ?: continue
                if (!firstLeafHash.contentEquals(leafCid.multihash)) continue
                val extents = mutableListOf<CarExtent>()
                var logical = 0L
                var pos = leavesStart
                for (size in sizes) {
                    val payloadAt = pos + varintLength(leafCid.length + size) + leafCid.length
                    extents += CarExtent(logical, payloadAt, size)
                    logical += size
                    pos = payloadAt + size
                }
                // Leaves must end exactly at the next non-leaf frame (an
                // intermediate/root frame) or at EOF for a leading root
                // whose tree frames all precede the leaves.
                val nextFrame = dagPbFrames.map { it.frameStart }.filter { it >= pos }.minOrNull()
                val leadingRootEnd = firstPayloadStart + firstPayloadLen
                if (pos != total && pos != nextFrame && !(pos > leadingRootEnd && firstCid.codec == DAG_PB_CODEC && pos <= total)) {
                    continue
                }
                if (pos > total) continue
                return extents
            }
            if (!missingNode || window >= minOf(total - firstFramePos, MAX_TAIL_WINDOW_BYTES.toLong())) {
                // Arithmetic layouts declined: fall back to a frame walk that
                // maps every block by CID and emits leaves in DAG order, so
                // any block order (DFS, interleaved, shuffled) and dag-pb
                // leaves still index without scanning payload bytes.
                return walkIndex(readAt, total, firstFramePos)
            }
            window = minOf(window * 4, total - firstFramePos, MAX_TAIL_WINDOW_BYTES.toLong())
        }
    }

    private class WalkedNode(val payload: ByteArray, val payloadStart: Long)

    /**
     * Frame-walk index: one small header read per frame (payloads skipped by
     * length), blocks keyed by CID multihash, then the UnixFS tree expanded
     * in link order. Handles block orders and leaf encodings the arithmetic
     * layouts cannot, at O(blocks) header reads instead of O(bytes).
     */
    private fun walkIndex(
        readAt: (Long, Int) -> ByteArray,
        total: Long,
        firstFramePos: Long,
    ): List<CarExtent>? {
        val rawByHash = HashMap<String, CarExtent>()
        val nodesByHash = HashMap<String, WalkedNode>()
        var pos = firstFramePos
        while (pos < total) {
            val head = readAt(pos, minOf(256L, total - pos).toInt())
            val (frameLen, cidStart) = readVarintBytes(head, 0) ?: return null
            val cid = parseCidBytes(head, cidStart) ?: return null
            val payloadStart = pos + cidStart + cid.length
            val payloadLen = frameLen - cid.length
            if (payloadLen < 0 || payloadStart + payloadLen > total) return null
            val key = cid.multihash.toHex()
            when (cid.codec) {
                RAW_CODEC -> rawByHash.putIfAbsent(key, CarExtent(0, payloadStart, payloadLen))
                DAG_PB_CODEC -> {
                    if (payloadLen > 16 * 1024 * 1024) return null
                    val payload = readAt(payloadStart, payloadLen.toInt())
                    nodesByHash.putIfAbsent(key, WalkedNode(payload, payloadStart))
                }
                else -> return null
            }
            pos = payloadStart + payloadLen
        }
        if (nodesByHash.isEmpty()) return null
        // Root = a dag-pb node no other node links to.
        val referenced = HashSet<String>()
        for (node in nodesByHash.values) {
            parseDagPbLinksWithSizes(node.payload)?.forEach { referenced += it.hash.toHex() }
        }
        val roots = nodesByHash.entries.filter { it.key !in referenced }.map { it.value }
        if (roots.isEmpty()) return null
        for (root in roots) {
            val ordered = expandWalked(root, nodesByHash, rawByHash, depth = 0) ?: continue
            if (ordered.isEmpty()) continue
            var logical = 0L
            val extents = ordered.map { e ->
                CarExtent(logical, e.fileStart, e.length).also { logical += e.length }
            }
            // When the root declares a UnixFS file size, it must match exactly.
            val declared = unixFsInfo(root.payload)?.fileSize
            if (declared != null && declared != logical) continue
            return extents
        }
        return null
    }

    private fun expandWalked(
        node: WalkedNode,
        nodesByHash: Map<String, WalkedNode>,
        rawByHash: Map<String, CarExtent>,
        depth: Int,
    ): List<CarExtent>? {
        if (depth > MAX_TREE_DEPTH) return null
        val links = parseDagPbLinksWithSizes(node.payload) ?: return null
        if (links.isEmpty()) {
            // Inline data (single-block file or dag-pb leaf reached as root).
            val info = unixFsInfo(node.payload) ?: return null
            val data = info.dataRange ?: return null
            return listOf(CarExtent(0, node.payloadStart + data.first, data.second.toLong()))
        }
        val out = mutableListOf<CarExtent>()
        for (link in links) {
            val key = link.hash.toHex()
            val child = nodesByHash[key]
            if (child != null && !child.payload.contentEquals(node.payload)) {
                val childLinks = parseDagPbLinksWithSizes(child.payload) ?: return null
                if (childLinks.isNotEmpty()) {
                    out += expandWalked(child, nodesByHash, rawByHash, depth + 1) ?: return null
                } else {
                    // dag-pb leaf: file bytes are its UnixFS Data payload.
                    val info = unixFsInfo(child.payload) ?: return null
                    val data = info.dataRange ?: return null
                    out += CarExtent(0, child.payloadStart + data.first, data.second.toLong())
                }
            } else {
                out += rawByHash[key] ?: return null
            }
        }
        return out
    }

    class UnixFsInfo(val dataRange: Pair<Int, Int>?, val fileSize: Long?)

    /** Locates the UnixFS Data bytes (PBNode field 1 -> UnixFS field 2) and file size (field 3). */
    fun unixFsInfo(node: ByteArray): UnixFsInfo? {
        // PBNode field 1 holds the UnixFS message.
        var pos = 0
        var unix: ByteArray? = null
        var unixStart = 0
        while (pos < node.size) {
            val (tag, afterTag) = readVarintBytes(node, pos) ?: return null
            pos = afterTag
            when (tag and 0x07) {
                0L -> pos = readVarintBytes(node, pos)?.second ?: return null
                1L -> pos += 8
                5L -> pos += 4
                2L -> {
                    val (len, start) = readVarintBytes(node, pos) ?: return null
                    if (len < 0 || start + len > node.size) return null
                    if (tag ushr 3 == 1L) {
                        unix = node.copyOfRange(start, (start + len).toInt())
                        unixStart = start
                    }
                    pos = (start + len).toInt()
                }
                else -> return null
            }
        }
        val msg = unix ?: return UnixFsInfo(null, null)
        var dataRange: Pair<Int, Int>? = null
        var fileSize: Long? = null
        pos = 0
        while (pos < msg.size) {
            val (tag, afterTag) = readVarintBytes(msg, pos) ?: return null
            pos = afterTag
            when (tag and 0x07) {
                0L -> {
                    val (v, next) = readVarintBytes(msg, pos) ?: return null
                    if (tag ushr 3 == 3L) fileSize = v
                    pos = next
                }
                1L -> pos += 8
                5L -> pos += 4
                2L -> {
                    val (len, start) = readVarintBytes(msg, pos) ?: return null
                    if (len < 0 || start + len > msg.size) return null
                    if (tag ushr 3 == 2L) dataRange = (unixStart + start) to len.toInt()
                    pos = (start + len).toInt()
                }
                else -> return null
            }
        }
        return UnixFsInfo(dataRange, fileSize)
    }

    /**
     * Extent of the file bytes inside a link-less dag-pb node (a `--raw-leaves=false`
     * leaf, or a single-block file whose root carries data inline); null for
     * tree nodes, which carry no file bytes of their own.
     */
    fun inlineDataExtent(payload: ByteArray, payloadStart: Long, logical: Long): CarExtent? {
        val links = parseDagPbLinksWithSizes(payload) ?: return null
        if (links.isNotEmpty()) return null
        val data = unixFsInfo(payload)?.dataRange ?: return null
        if (data.second <= 0) return null
        return CarExtent(logical, payloadStart + data.first, data.second.toLong())
    }

    /** Leaf sizes in order, expanding intermediate dag-pb nodes by multihash. */
    private fun expandLeaves(
        node: ByteArray,
        nodesByHash: Map<String, ByteArray>,
        depth: Int,
        onMissingNode: () -> Unit,
    ): List<Long>? {
        if (depth > MAX_TREE_DEPTH) return null
        val links = parseDagPbLinksWithSizes(node) ?: return null
        if (links.isEmpty()) return null
        val out = mutableListOf<Long>()
        for (link in links) {
            val tsize = link.tsize ?: return null
            if (tsize <= 0) return null
            val child = nodesByHash[link.hash.toHex()]
            if (child != null && !child.contentEquals(node)) {
                out += expandLeaves(child, nodesByHash, depth + 1, onMissingNode) ?: return null
            } else if (child == null && couldBeInternalNode(link)) {
                // A link whose Tsize spans far more than one leaf may be an
                // intermediate node outside the scanned window: let the
                // caller widen it. Small links are raw leaves.
                onMissingNode()
                out += tsize
            } else {
                out += tsize
            }
        }
        return out
    }

    private fun couldBeInternalNode(link: DagPbLink): Boolean = (link.tsize ?: 0) > 4 * 1024 * 1024L

    private fun firstLeafHash(node: ByteArray, nodesByHash: Map<String, ByteArray>): ByteArray? {
        var current = node
        repeat(MAX_TREE_DEPTH) {
            val links = parseDagPbLinksWithSizes(current) ?: return null
            val first = links.firstOrNull() ?: return null
            val child = nodesByHash[first.hash.toHex()]
            if (child == null || child.contentEquals(current)) return first.hash
            current = child
        }
        return null
    }

    private fun multihashOf(payload: ByteArray): ByteArray {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(payload)
        return byteArrayOf(0x12, digest.size.toByte()) + digest
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun containsVersion1(header: ByteArray): Boolean {
        val pattern = byteArrayOf(0x67) + "version".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x01)
        if (header.size < pattern.size) return false
        outer@ for (start in 0..header.size - pattern.size) {
            for (i in pattern.indices) if (header[start + i] != pattern[i]) continue@outer
            return true
        }
        return false
    }
}

/**
 * Random-access [FeeRangeSource] over a foc-cache piece file.
 *
 * The piece on disk is a CARv1 container; the FEE blob is the concatenation of its raw-leaf
 * (`0x55`) block payloads in arrival order — exactly what `stripCarContainer()` emits.
 * Indexing first tries [CarFastIndex] (head + tail reads); non-standard CARs fall back to
 * scanning frame headers (payloads skipped by seeking). A non-CAR file is treated as the
 * blob itself, matching the passthrough in the staged path. Sizes and offsets are 64-bit.
 */
class CarFeeRangeSource(file: File) : FeeRangeSource, java.io.Closeable {
    private val raf = RandomAccessFile(file, "r")
    private val extents: List<CarExtent>
    val logicalSize: Long

    init {
        extents = CarFastIndex.tryIndex({ offset, length ->
            synchronized(raf) {
                raf.seek(offset)
                ByteArray(length).also { raf.readFully(it) }
            }
        }, raf.length()) ?: index(raf)
        logicalSize = extents.sumOf { it.length }
    }

    override fun size(): Int {
        if (logicalSize > Int.MAX_VALUE) {
            throw IllegalStateException("FEE blob of $logicalSize bytes exceeds Int size(); use sizeLong()")
        }
        return logicalSize.toInt()
    }

    override fun sizeLong(): Long = logicalSize

    override fun readAt(offset: Int, length: Int): ByteArray = readAt(offset.toLong(), length)

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0 || length < 0 || offset > logicalSize - length) {
            throw IllegalStateException("Short read at $offset: wanted $length of $logicalSize")
        }
        val out = ByteArray(length)
        var done = 0
        synchronized(raf) {
            while (done < length) {
                val logical = offset + done
                val extent = extents.firstOrNull { logical >= it.logicalStart && logical < it.logicalStart + it.length }
                    ?: throw IllegalStateException("No CAR extent at logical offset $logical")
                val within = logical - extent.logicalStart
                val take = minOf(extent.length - within, (length - done).toLong()).toInt()
                raf.seek(extent.fileStart + within)
                raf.readFully(out, done, take)
                done += take
            }
        }
        return out
    }

    override fun close() {
        synchronized(raf) { runCatching { raf.close() } }
    }

    private fun index(raf: RandomAccessFile): List<CarExtent> {
        val fileLen = raf.length()
        if (fileLen == 0L) return listOf(CarExtent(0, 0, 0))
        raf.seek(0)
        val prefix = ByteArray(minOf(fileLen, 4096L).toInt())
        raf.readFully(prefix)
        val headerLen = readVarint(prefix, 0) ?: return raw(fileLen)
        // A CAR header is a small dag-cbor map carrying "version": fail open to raw, as
        // stripCarContainer does, and let the FEE layer judge the bytes.
        val headerStart = varintEnd(prefix, 0)
        if (headerLen.value <= 0 || headerLen.value > 4096 || headerStart + headerLen.value > prefix.size) {
            return raw(fileLen)
        }
        val header = prefix.copyOfRange(headerStart, headerStart + headerLen.value.toInt())
        if (!containsVersion1(header)) return raw(fileLen)

        val extents = mutableListOf<CarExtent>()
        var logical = 0L
        var pos = headerStart + headerLen.value
        while (pos < fileLen) {
            raf.seek(pos)
            val frameLen = readVarintFile(raf) ?: throw IOException("Truncated CAR frame length at $pos")
            val cidStart = raf.filePointer
            val cid = parseCidFile(raf) ?: throw IOException("Truncated CAR CID at $cidStart")
            val payloadStart = raf.filePointer
            val payloadLen = frameLen.value - (payloadStart - cidStart)
            if (payloadLen < 0 || payloadStart + payloadLen > fileLen) {
                throw IOException("Truncated CAR block at $payloadStart")
            }
            when (cid.first) {
                RAW_CODEC -> {
                    extents += CarExtent(logical, payloadStart, payloadLen)
                    logical += payloadLen
                }
                DAG_PB_CODEC -> {
                    // Tree nodes carry no file bytes, but a link-less node is a
                    // dag-pb leaf (or inline root): its UnixFS Data is blob bytes.
                    if (payloadLen <= 16 * 1024 * 1024) {
                        raf.seek(payloadStart)
                        val payload = ByteArray(payloadLen.toInt()).also { raf.readFully(it) }
                        CarFastIndex.inlineDataExtent(payload, payloadStart, logical)?.let {
                            extents += it
                            logical += it.length
                        }
                    }
                }
                else -> throw IOException("Unsupported CAR block codec 0x${cid.first.toString(16)}")
            }
            pos = payloadStart + payloadLen
        }
        if (extents.isEmpty()) throw IOException("CAR piece contains no raw blocks")
        return extents
    }

    private fun raw(fileLen: Long) = listOf(CarExtent(0, 0, fileLen))

    private data class Varint(val value: Long, val next: Int)

    private fun readVarint(data: ByteArray, offset: Int): Varint? {
        var value = 0L
        var shift = 0
        var pos = offset
        while (pos < data.size && pos - offset < 10) {
            val b = data[pos].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            pos++
            if (b and 0x80 == 0) return Varint(value, pos)
            shift += 7
        }
        return null
    }

    private fun varintEnd(data: ByteArray, offset: Int): Int = readVarint(data, offset)?.next ?: offset

    private fun readVarintFile(raf: RandomAccessFile): Varint? {
        var value = 0L
        var shift = 0
        repeat(10) {
            val b = raf.read()
            if (b < 0) return null
            value = value or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return Varint(value, 0)
            shift += 7
        }
        return null
    }

    /** Returns (codec, total CID length) after consuming a CIDv1 from [raf]. */
    private fun parseCidFile(raf: RandomAccessFile): Pair<Long, Long>? {
        val start = raf.filePointer
        val version = readVarintFile(raf) ?: return null
        if (version.value != 1L) return null
        val codec = readVarintFile(raf) ?: return null
        readVarintFile(raf) ?: return null // multihash code
        val digestLen = readVarintFile(raf) ?: return null
        if (digestLen.value <= 0 || digestLen.value > 128) return null
        raf.seek(raf.filePointer + digestLen.value)
        return codec.value to (raf.filePointer - start)
    }

    private fun containsVersion1(header: ByteArray): Boolean {
        val pattern = byteArrayOf(0x67) + "version".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x01)
        if (header.size < pattern.size) return false
        outer@ for (start in 0..header.size - pattern.size) {
            for (i in pattern.indices) if (header[start + i] != pattern[i]) continue@outer
            return true
        }
        return false
    }

    private companion object {
        const val RAW_CODEC = 0x55L
        const val DAG_PB_CODEC = 0x70L
    }
}

/**
 * Media3 [DataSource] that decrypts a Scheme 2 FEE blob on demand.
 *
 * Each read decrypts only the STREAM chunk(s) overlapping the requested plaintext range
 * (via [Fee.decryptRangeWithKek] / [Fee.decryptRangeWithCek]); the last decrypted chunk is
 * cached so sequential reads do not re-decrypt it. Seeking is a position change — no bytes
 * outside the target chunk are touched.
 *
 * Callers must only construct this for seekable blobs: [Fee.ALG_STREAM] with a declared
 * plaintext length. Everything else belongs on the staged-file path
 * (see WatchViewModel fee-stream preparation).
 *
 * When [preloadedEnvelope]/[preloadedCek] are supplied (a shared `StreamingSession`), the
 * envelope is not re-parsed and the CEK is not re-unwrapped per open, and [close] with
 * [ownsSource] = false leaves the source and key material alive for the next seek open.
 */
@OptIn(UnstableApi::class)
class FeeDataSource(
    private val source: FeeRangeSource,
    private val key: ByteArray,
    private val keyIsKek: Boolean,
    private val plaintextLength: Long,
    private val preloadedEnvelope: dev.ic.kotlin.crypto.fee.FeeEnvelope? = null,
    private val preloadedCek: ByteArray? = null,
    private val ownsSource: Boolean = true,
) : BaseDataSource(/* isNetwork = */ false) {

    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    private var chunkSize = Fee.DEFAULT_CHUNK_SIZE
    private var cachedChunkStart = -1L
    private var cachedChunk: ByteArray? = null
    private var envelope: dev.ic.kotlin.crypto.fee.FeeEnvelope? = preloadedEnvelope
    private var cek: ByteArray? = preloadedCek
    private var cekFailure: Exception? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val length = begin(dataSpec.position, dataSpec.length)
        transferStarted(dataSpec)
        return length
    }

    /** [open] without the Media3 transfer bookkeeping, so the read path is unit-testable. */
    internal fun begin(startPosition: Long, requestedLength: Long): Long {
        val available = playbackRange(plaintextLength, startPosition, requestedLength)
        val env = try {
            envelope ?: Fee.readEnvelope(source).also { envelope = it }
        } catch (e: Exception) {
            throw IOException("Invalid FEE envelope", e)
        }
        require(env.alg == Fee.ALG_STREAM) { "FeeDataSource requires Scheme 2 (STREAM), got alg ${env.alg}" }
        if (cek == null && cekFailure == null) {
            // Deferred: a wrong key surfaces as an IOException on first read, not here,
            // so open() behaviour matches a plain DataSource.
            runCatching { if (keyIsKek) env.unwrapCek(key) else key.copyOf() }
                .onSuccess { cek = it }
                .onFailure { cekFailure = it as? Exception ?: Exception(it) }
        }
        chunkSize = env.chunkSize
        position = startPosition
        remaining = available
        opened = true
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val chunkStart = (position / chunkSize) * chunkSize
        val chunk = cachedChunk?.takeIf { cachedChunkStart == chunkStart } ?: run {
            val len = minOf(chunkSize.toLong(), plaintextLength - chunkStart).toInt()
            val plain = try {
                val unwrapped = cek ?: throw IOException("FEE CEK unwrap failed", cekFailure)
                Fee.decryptRangeWithCek(source, checkNotNull(envelope), chunkStart, len, unwrapped)
            } catch (e: IOException) {
                throw e
            } catch (e: Exception) {
                throw IOException("FEE range decryption failed at plaintext offset $chunkStart", e)
            }
            if (plain.size != len) throw IOException("Incomplete authenticated chunk")
            cachedChunk?.fill(0)
            cachedChunkStart = chunkStart
            cachedChunk = plain
            plain
        }
        val within = (position - chunkStart).toInt()
        val take = minOf(want, chunk.size - within)
        System.arraycopy(chunk, within, buffer, offset, take)
        position += take
        remaining -= take
        bytesTransferred(take)
        return take
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        remaining = 0
        cachedChunk?.fill(0)
        cachedChunk = null
        cachedChunkStart = -1
        if (ownsSource) {
            (source as? java.io.Closeable)?.close()
            key.fill(0)
            if (preloadedCek == null) cek?.fill(0)
            cek = null
        }
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/**
 * [FeeRangeSource] over a piece that is still downloading — true streaming.
 *
 * The CAR index first tries [CarFastIndex]: once the piece's total size is known (a
 * seekable foc piece knows it from its ref/headers), head + tail reads derive every
 * raw-leaf extent, so a read at the blob's end (a trailing `moov`) indexes in O(1) reads
 * instead of scanning every frame header in order. When the total is not yet known or
 * the CAR is non-standard, indexing falls back to lazy sequential frame scanning, only
 * as far as the player has read. [sizeLong] does not scan either: once the FEE envelope
 * at the head of the blob is parsed, the blob length is exactly
 * `envelope + plaintext + 16 bytes of GCM tag per chunk`. Sizes/offsets are 64-bit.
 *
 * A non-CAR payload is the blob itself, as in [CarFeeRangeSource].
 */
class ProgressiveCarFeeRangeSource(
    private val piece: PieceByteSource,
) : FeeRangeSource, Closeable {

    private val lock = Any()
    private var headerChecked = false
    private var rawFile = false
    private var nextFilePos = 0L
    private var indexedLogical = 0L
    private val extents = mutableListOf<CarExtent>()
    private var cachedSize: Long? = null
    private var fastIndexTried = false
    private var indexComplete = false

    /** The wrapped piece, e.g. to observe verified completion of the underlying transfer. */
    val pieceSource: PieceByteSource get() = piece

    override fun size(): Int {
        val size = sizeLong()
        if (size > Int.MAX_VALUE) {
            throw IllegalStateException("FEE blob of $size bytes exceeds Int size(); use sizeLong()")
        }
        return size.toInt()
    }

    override fun sizeLong(): Long = synchronized(lock) {
        cachedSize?.let { return it }
        ensureHeaderLocked()
        if (rawFile) {
            return piece.awaitTotalBytes().also { cachedSize = it }
        }
        // Index until we hold an envelope-sized prefix, then derive the exact blob size.
        // A blob smaller than the probe simply indexes to EOF.
        ensureIndexedLocked(ENVELOPE_READ_BYTES.toLong(), allowEof = true)
        val available = indexedLogical
        if (available == 0L) throw IOException("CAR piece contains no raw blocks")
        val prefix = readAtLocked(0L, minOf(available, ENVELOPE_READ_BYTES.toLong()).toInt())
        val env = try {
            Fee.parseEnvelope(prefix)
        } catch (e: Exception) {
            throw IOException("Invalid FEE envelope", e)
        }
        val plaintext = env.plaintextLengthLong
            ?: throw IOException("FEE envelope declares no plaintext length; not progressively playable")
        val chunkCount = (plaintext + env.chunkSize - 1) / env.chunkSize
        val blobSize = env.envelopeLength + plaintext + TAG_BYTES * chunkCount
        blobSize.also { cachedSize = it }
    }

    override fun readAt(offset: Int, length: Int): ByteArray = readAt(offset.toLong(), length)

    override fun readAt(offset: Long, length: Int): ByteArray = synchronized(lock) {
        if (offset < 0 || length < 0 || offset > Long.MAX_VALUE - length) {
            throw IllegalStateException("Invalid range at $offset/$length")
        }
        if (length == 0) return ByteArray(0)
        ensureHeaderLocked()
        if (rawFile) return piece.readAt(offset, length)
        // Only a read past the sequentially indexed frontier (an extractor seek to a
        // trailing index, or a playhead jump) pays for the head+tail fast index; head
        // reads index sequentially so early playback never fetches the tail early.
        if (offset > indexedLogical) tryFastIndexLocked()
        ensureIndexedLocked(offset + length)
        readAtLocked(offset, length)
    }

    private fun readAtLocked(offset: Long, length: Int): ByteArray {
        val out = ByteArray(length)
        var done = 0
        while (done < length) {
            val logical = offset + done
            val extent = extents.firstOrNull { logical >= it.logicalStart && logical < it.logicalStart + it.length }
                ?: throw IllegalStateException("No CAR extent at logical offset $logical")
            val within = logical - extent.logicalStart
            val take = minOf(extent.length - within, (length - done).toLong()).toInt()
            val bytes = piece.readAt(extent.fileStart + within, take)
            System.arraycopy(bytes, 0, out, done, take)
            done += take
        }
        return out
    }

    /** One head+tail index attempt, once the piece's total size is known. */
    private fun tryFastIndexLocked() {
        if (fastIndexTried || indexComplete) return
        val total = piece.totalBytes ?: return
        fastIndexTried = true
        val fast = runCatching {
            CarFastIndex.tryIndex({ offset, length -> piece.readAt(offset, length) }, total)
        }.getOrNull() ?: return
        extents.clear()
        extents += fast
        indexedLogical = fast.sumOf { it.length }
        indexComplete = true
    }

    /** Parses the CAR header (once) to learn where frame 0 starts. */
    private fun ensureHeaderLocked() {
        if (headerChecked) return
        headerChecked = true
        val head = piece.readAt(0, HEADER_PROBE_BYTES)
        val headerLen = readVarint(head, 0) ?: run { rawFile = true; return }
        val headerStart = varintEnd(head, 0)
        if (headerLen.value <= 0 || headerLen.value > 4096 || headerStart + headerLen.value > head.size) {
            rawFile = true
            return
        }
        val header = head.copyOfRange(headerStart, headerStart + headerLen.value.toInt())
        if (!containsVersion1(header)) {
            rawFile = true
            return
        }
        nextFilePos = headerStart + headerLen.value
    }

    /** Indexes CAR frames until [logicalEnd] is covered or the downloaded file ends. */
    private fun ensureIndexedLocked(logicalEnd: Long, allowEof: Boolean = false) {
        if (indexComplete) return
        while (indexedLogical < logicalEnd) {
            val total = piece.totalBytes
            if (total != null && nextFilePos >= total) {
                if (allowEof) return
                throw IllegalStateException("CAR indexing reached end of file at $nextFilePos needing logical $logicalEnd")
            }
            val frameStart = nextFilePos
            val frameLen = readVarintAt(frameStart) ?: run {
                // A streamed piece can report its total only once the stream lands;
                // a varint read at the frontier may have raced that and come back empty.
                val totalNow = piece.totalBytes
                if (allowEof && totalNow != null && frameStart >= totalNow) return
                throw IOException("Truncated CAR frame length at $frameStart")
            }
            val cidStart = frameStart + frameLen.first
            val (codec, cidLen) = parseCidAt(cidStart)
                ?: throw IOException("Truncated CAR CID at $cidStart")
            val payloadStart = cidStart + cidLen
            val payloadLen = frameLen.second - cidLen
            if (payloadLen < 0) throw IOException("Truncated CAR block at $payloadStart")
            when (codec) {
                RAW_CODEC -> {
                    extents += CarExtent(indexedLogical, payloadStart, payloadLen)
                    indexedLogical += payloadLen
                }
                DAG_PB_CODEC -> {
                    // As in CarFeeRangeSource: a link-less dag-pb node is a leaf
                    // whose UnixFS Data is blob bytes; tree nodes contribute none.
                    if (payloadLen <= 16 * 1024 * 1024) {
                        val payload = piece.readAt(payloadStart, payloadLen.toInt())
                        CarFastIndex.inlineDataExtent(payload, payloadStart, indexedLogical)?.let {
                            extents += it
                            indexedLogical += it.length
                        }
                    }
                }
                else -> throw IOException("Unsupported CAR block codec 0x${codec.toString(16)}")
            }
            nextFilePos = payloadStart + payloadLen
        }
    }

    /** Returns (bytes consumed, value). Reads at most 10 bytes, clamped to the known total. */
    private fun readVarintAt(pos: Long): Pair<Int, Long>? {
        val total = piece.totalBytes
        val want = if (total == null) 10 else minOf(10L, total - pos).toInt()
        if (want <= 0) return null
        val data = piece.readAt(pos, want)
        var value = 0L
        var shift = 0
        for (i in data.indices) {
            val b = data[i].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return (i + 1) to value
            shift += 7
        }
        return null
    }

    /** Returns (codec, total CID length) for the CIDv1 starting at [pos]. */
    private fun parseCidAt(pos: Long): Pair<Long, Long>? {
        var cursor = pos
        val version = readVarintAt(cursor) ?: return null
        if (version.second != 1L) return null
        cursor += version.first
        val codec = readVarintAt(cursor) ?: return null
        cursor += codec.first
        val mhCode = readVarintAt(cursor) ?: return null
        cursor += mhCode.first
        val digestLen = readVarintAt(cursor) ?: return null
        if (digestLen.second <= 0 || digestLen.second > 128) return null
        cursor += digestLen.first + digestLen.second
        return codec.second to (cursor - pos)
    }

    private fun readVarint(data: ByteArray, offset: Int): Varint? {
        var value = 0L
        var shift = 0
        var pos = offset
        while (pos < data.size && pos - offset < 10) {
            val b = data[pos].toInt() and 0xFF
            value = value or ((b and 0x7F).toLong() shl shift)
            pos++
            if (b and 0x80 == 0) return Varint(value, pos)
            shift += 7
        }
        return null
    }

    private fun varintEnd(data: ByteArray, offset: Int): Int = readVarint(data, offset)?.next ?: offset

    private fun containsVersion1(header: ByteArray): Boolean {
        val pattern = byteArrayOf(0x67) + "version".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x01)
        if (header.size < pattern.size) return false
        outer@ for (start in 0..header.size - pattern.size) {
            for (i in pattern.indices) if (header[start + i] != pattern[i]) continue@outer
            return true
        }
        return false
    }

    private data class Varint(val value: Long, val next: Int)

    override fun close() = piece.close()

    private companion object {
        const val RAW_CODEC = 0x55L
        const val DAG_PB_CODEC = 0x70L
        const val TAG_BYTES = 16L
        const val ENVELOPE_READ_BYTES = 1024 * 1024
        const val HEADER_PROBE_BYTES = 4096
    }
}

/**
 * Plain (unencrypted) playback over any [FeeRangeSource]: position is a byte offset,
 * reads are served by the source — which, for a progressive source, range-fetches on
 * demand. Used for clear pieces so they stream exactly like gated ones.
 */
@OptIn(UnstableApi::class)
class RangeSourceDataSource(
    private val source: FeeRangeSource,
    private val lengthBytes: Long,
    private val ownsSource: Boolean = true,
) : BaseDataSource(/* isNetwork = */ false) {

    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        position = dataSpec.position
        remaining = playbackRange(lengthBytes, position, dataSpec.length)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val bytes = try {
            source.readAt(position, want)
        } catch (e: Exception) {
            throw IOException("Range read failed at $position", e)
        }
        if (bytes.size != want) throw IOException("Unexpected range length")
        System.arraycopy(bytes, 0, buffer, offset, want)
        position += bytes.size
        remaining -= bytes.size
        bytesTransferred(bytes.size)
        return bytes.size
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        remaining = 0
        if (ownsSource) (source as? Closeable)?.close()
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** Validate before touching storage. Subtraction keeps even Long.MAX_VALUE requests bounded. */
@OptIn(UnstableApi::class)
internal fun playbackRange(size: Long, start: Long, requested: Long): Long {
    if (start < 0 || start > size) {
        throw androidx.media3.datasource.DataSourceException(
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        )
    }
    if (requested == C.LENGTH_UNSET.toLong()) return size - start
    if (requested < 0) throw IOException("Invalid playback length")
    return minOf(requested, size - start)
}
