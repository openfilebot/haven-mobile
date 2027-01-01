package haven.mobile.core.cache

import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentRef
import java.io.File
import java.io.IOException

/** Wallet-scoped hints, not residency. Every open must still verify the CAR against the piece. */
internal class RawIdentityStore(cacheDir: File) {
    private val directory = File(cacheDir, "raw-v1")

    private fun location(piece: PieceRef): File? {
        if (!piece.pieceCid.matches(Regex("bafkzcib[a-z2-7]{1,120}"))) return null
        return File(directory, piece.pieceCid)
    }

    fun lookup(piece: PieceRef): RawContentRef? {
        val file = location(piece) ?: return null
        if (!file.isFile || file.length() !in 1..100L) return null
        return try {
            val fields = file.readText().split(':')
            if (fields.size != 2) return null
            val size = fields[1].toLongOrNull()?.takeIf { it > 0 } ?: return null
            RawContentRef(fields[0], size, piece)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun rememberVerified(ref: RawContentRef) {
        val piece = ref.carPiece ?: return
        val target = location(piece) ?: return
        if (lookup(piece) == ref) return
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create playback index")
        }
        val temp = File.createTempFile("raw-", ".tmp", directory)
        try {
            temp.writeText(ref.encryptedRootCid + ":" + ref.logicalSize)
            if (!temp.renameTo(target)) throw IOException("Cannot update playback index")
        } finally {
            temp.delete()
        }
    }
}
