package haven.mobile.core.cache

import cloud.filecoin.foc.cache.CarV1
import cloud.filecoin.foc.cache.FblCids
import cloud.filecoin.foc.cache.FeePlayback
import cloud.filecoin.foc.cache.FocCache
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentRef
import cloud.filecoin.foc.cache.RetrievalPolicy
import java.io.File
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_MANIFEST = 16L * 1024 * 1024

/** The raw block identifies the complete manifest CAR, not a media payload. */
internal data class ManifestIdentity(val outer: RawContentRef, val root: String) {
    suspend fun open(cache: FocCache, key: ByteArray, policy: RetrievalPolicy): FeePlayback =
        cache.openFblFeePlayback(root, outer, key, policy,
            prefetchInBackground = policy == RetrievalPolicy.LocalFirst)
}

private fun File.manifestHint(piece: PieceRef): File? {
    if (!piece.pieceCid.matches(Regex("bafkzcib[a-z2-7]{1,120}"))) return null
    return File(File(this, "fbl-identity-v1"), piece.pieceCid)
}

internal fun FocCache.knownManifest(piece: PieceRef): ManifestIdentity? {
    val file = config.cacheDir.manifestHint(piece) ?: return null
    if (!file.isFile || file.length() !in 1..160L) return null
    return try {
        val fields = file.readText().split(':')
        if (fields.size != 3 || !FblCids.isFblRootCandidate(fields[2])) return null
        val length = fields[1].toLongOrNull()?.takeIf { it in 1..MAX_MANIFEST } ?: return null
        ManifestIdentity(RawContentRef(fields[0], length, piece), fields[2])
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** Called only for a raw frame with a nested DAG-CBOR CAR prefix. Never infer a root from a piece. */
internal suspend fun FocCache.openDeviceManifest(
    ref: RawContentRef,
    key: ByteArray,
    policy: RetrievalPolicy,
): FeePlayback {
    if (ref.logicalSize !in 1..MAX_MANIFEST) throw IOException("Invalid manifest size")
    val inner = openRawContent(ref, RetrievalPolicy.DeviceOnly).use {
        CarV1.parse(it.readAt(0, ref.logicalSize.toInt()))
    }
    val root = inner.roots.singleOrNull()?.takeIf { FblCids.isFblRootCandidate(it) }
        ?: throw IOException("Invalid multipart root")
    val identity = ManifestIdentity(ref, FblCids.encode(root))
    currentCoroutineContext().ensureActive()
    val player = identity.open(this, key, policy)
    try {
        currentCoroutineContext().ensureActive()
        // Publish the pair only after foc has validated the index and authenticated playback.
        val target = config.cacheDir.manifestHint(requireNotNull(ref.carPiece)) ?: return player
        try {
            val dir = requireNotNull(target.parentFile)
            if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) return player
            val tmp = File.createTempFile("manifest-", ".tmp", dir)
            try {
                tmp.writeText(ref.encryptedRootCid + ":" + ref.logicalSize + ":" + identity.root)
                if (!tmp.renameTo(target)) throw IOException("Cannot save manifest identity")
            } finally {
                tmp.delete()
            }
        } catch (_: IOException) {
            // Index persistence is optional; never replace a valid live reader with a retry.
        }
        return player
    } catch (failure: Throwable) {
        player.close()
        throw failure
    }
}
