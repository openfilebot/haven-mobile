package haven.mobile.core.cache

import cloud.filecoin.foc.cache.CarV1
import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.FblManifest
import cloud.filecoin.foc.cache.FocCache
import cloud.filecoin.foc.cache.LanGateway
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.PieceUnavailableException
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** LocalFirst key gate only. A range shows reachability, never verification or residency. */
internal suspend fun FocCache.availableForKey(
    piece: PieceRef,
    gateways: List<LanGateway> = emptyList(),
    providerProbe: suspend () -> Boolean = { isAvailable(piece) },
): Boolean {
    currentCoroutineContext().ensureActive()
    if (hasCompleteContent(piece.pieceCid)) return true
    val reachable = try {
        knownLocalContentAvailable(piece, gateways)
    } catch (_: PieceUnavailableException) {
        false
    } catch (_: IOException) {
        false
    }
    currentCoroutineContext().ensureActive()
    return reachable || providerProbe()
}

private suspend fun FocCache.knownLocalContentAvailable(piece: PieceRef, gateways: List<LanGateway>): Boolean {
    if (piece.unixFsRoot != null) return false
    suspend fun read(ref: RawContentRef, count: Int) =
        openRawContent(ref, RetrievalPolicy.LocalOnly, gateways).use { it.readAt(0, count) }

    val manifest = knownManifest(piece)
    val outer = manifest?.outer ?: run {
        RawIdentityStore(config.cacheDir).lookup(piece)?.let { return read(it, 1).size == 1 }
        val file = recoverVaultPiece(piece, RetrievalPolicy.LocalOnly) ?: return false
        var multipart = false
        val fresh = singleBlockCandidate(file, piece) { multipart = true } ?: return false
        if (!multipart) return true
        fresh
    }

    // A reachable manifest alone cannot justify a paid key. Read the complete CID-checked
    // outer block and require a local range from each referenced leaf, without prefetch.
    if (outer.logicalSize !in 1L..16L * 1024 * 1024) return false
    val car = CarV1.parse(read(outer, outer.logicalSize.toInt()))
    val root = car.roots.singleOrNull() ?: return false
    if (!FblCids.isFblRootCandidate(root) || (manifest != null && FblCids.encode(root) != manifest.root)) return false
    val leaves = FblManifest.leafPiecesFromManifest(root, car.blocks) ?: return false
    if (leaves.isEmpty()) return false
    for (leaf in leaves) {
        currentCoroutineContext().ensureActive()
        if (leaf.length !in 1L..16L * 1024 * 1024) return false
        val part = PieceRef(leaf.pieceCid, 0L, emptyList())
        read(RawContentRef(FblCids.encode(leaf.cid), leaf.length, part), 1)
    }
    return true
}
