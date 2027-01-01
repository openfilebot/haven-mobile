package haven.mobile.core.cache

import cloud.filecoin.foc.cache.CarV1
import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.FocCache
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentReader
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A remembered root survives eviction. Only a verified device CAR may teach us a new root. */
internal suspend fun FocCache.openAuthenticated(
    piece: PieceRef,
    key: ByteArray,
    policy: RetrievalPolicy = RetrievalPolicy.LocalFirst,
): cloud.filecoin.foc.cache.FeePlayback? {
    val index = RawIdentityStore(config.cacheDir)
    val eligible = piece.unixFsRoot == null && piece.pieceCid.startsWith("bafkzcib")
    if (eligible) knownManifest(piece)?.let { return it.open(this, key, policy) }
    val known = if (eligible) index.lookup(piece) else null
    // Once identified, foc owns all source selection, including device hits.
    if (known != null) return openFeePlayback(known, key, policy)
    // Use the verified installation directly. A restricted miss must never call file().
    val recovered = if (eligible && !exists(piece.pieceCid)) recoverVaultPiece(piece, policy) else null
    if (recovered == null && policy != RetrievalPolicy.LocalFirst) throw IOException("Verified playback identity unavailable")
    if (!eligible || (recovered == null && !exists(piece.pieceCid))) return null
    var multipart = false
    val ref = singleBlockCandidate(recovered ?: file(piece), piece) { multipart = true }
        ?: if (policy == RetrievalPolicy.LocalFirst) return null else throw IOException("Unsupported recovered piece")
    if (multipart) return openDeviceManifest(ref, key, policy)
    // A first-use identity must come from a fully verified local CAR, not a LAN range.
    val player = openFeePlayback(ref, key, RetrievalPolicy.DeviceOnly)
    try {
        currentCoroutineContext().ensureActive()
        try {
            index.rememberVerified(ref)
        } catch (_: IOException) {
            // The active descriptor is still usable without a persistent hint.
        }
        return player
    } catch (failure: Throwable) {
        player.close()
        throw failure
    }
}

/** LocalFirst playback only. Never use materialization to implement a restricted local request. */
internal suspend fun FocCache.openPlaybackRaw(piece: PieceRef): RawContentReader? {
    if (piece.unixFsRoot != null || !piece.pieceCid.startsWith("bafkzcib") || !exists(piece.pieceCid)) return null
    val index = RawIdentityStore(config.cacheDir)
    val known = index.lookup(piece)
    // Initial identification uses the ordinary playback materialization path. If the
    // entry was evicted between exists and file, that path may fetch a verified CAR.
    val ref = known ?: singleBlockCandidate(file(piece), piece) ?: return null
    val reader = openRawContent(ref, RetrievalPolicy.DeviceOnly)
    try {
        // DeviceOnly verifies the CAR commitment, root, frame and full payload digest.
        // A provisional LAN range must never be used to learn an identity.
        reader.readAt(0, 1)
        currentCoroutineContext().ensureActive()
        if (known == null) {
            try {
                index.rememberVerified(ref)
            } catch (_: IOException) {
                // The verified descriptor is usable even if the hint cannot be saved.
            }
        }
        return reader
    } catch (failure: Throwable) {
        reader.close()
        throw failure
    }
}

/** Bounded framing check only. The shared reader is the authority for all bytes. */
internal fun singleBlockCandidate(
    file: File,
    piece: PieceRef,
    onManifest: (() -> Unit)? = null,
): RawContentRef? =
    RandomAccessFile(file, "r").use { input ->
        val prefix = ByteArray(minOf(input.length(), 8192L).toInt())
        input.readFully(prefix)
        if (CarV1.isFblManifestCandidatePrefix(prefix)) {
            if (onManifest == null) return null
            onManifest()
        }
        var pos = 0
        fun length(): Long? {
            var value = 0L
            for (shift in 0..56 step 7) {
                val part = prefix.getOrNull(pos++)?.toInt()?.and(255) ?: return null
                value = value or ((part and 127).toLong() shl shift)
                if (part < 128) return value
            }
            return null
        }
        val header = length() ?: return null
        if (header !in 1L..4096L) return null
        pos += header.toInt()
        val section = length() ?: return null
        if (section <= 36 || section != input.length() - pos || pos + 36 > prefix.size) return null
        val cid = prefix.copyOfRange(pos, pos + 36)
        if (!cid.copyOf(4).contentEquals(byteArrayOf(1, 0x55, 0x12, 32))) return null
        RawContentRef(FblCids.encode(cid), section - 36, piece)
    }
