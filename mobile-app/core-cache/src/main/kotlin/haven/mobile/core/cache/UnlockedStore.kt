package haven.mobile.core.cache

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Durable store for decrypted media when "Keep unlocked content on this device" is enabled.
 *
 * Kept separate from [HavenCache] so raw fetched pieces (ciphertext) and decrypted playable
 * files are independent artifacts:
 *  - Fetching a piece into [HavenCache] never requires a key or signature, and a failed
 *    signature or canister call never discards an already-downloaded piece.
 *  - Turning "Keep unlocked content on this device" off deletes only this store, leaving raw
 *    cached downloads intact in [HavenCache].
 *  - Lives under `filesDir/unlocked/<wallet>/` (not `cacheDir`, so the OS does not purge it),
 *    and is wiped unconditionally on disconnect alongside [PlaintextSpool].
 */
interface UnlockedStore {
    suspend fun find(pieceCid: String): File?
    suspend fun exists(pieceCid: String): Boolean
    suspend fun write(
        pieceCid: String,
        chunks: Flow<ByteArray>,
        onBytesWritten: (Long) -> Unit = {},
    ): Result<File>
    suspend fun evict(pieceCid: String)
    suspend fun clearFor(walletAddress: String)
    suspend fun usedBytes(): Long = 0L

    object NoOp : UnlockedStore {
        override suspend fun find(pieceCid: String): File? = null
        override suspend fun exists(pieceCid: String): Boolean = false
        override suspend fun write(pieceCid: String, chunks: Flow<ByteArray>, onBytesWritten: (Long) -> Unit): Result<File> =
            Result.failure(UnsupportedOperationException("NoOp UnlockedStore"))
        override suspend fun evict(pieceCid: String) = Unit
        override suspend fun clearFor(walletAddress: String) = Unit
    }
}

@Singleton
class UnlockedStoreImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) : UnlockedStore {

    private fun storedFiles(): Array<File> {
        val wallet = walletSession.address.value ?: return emptyArray()
        return directoryFor(wallet)
            .listFiles { file -> file.isFile && file.name.endsWith(UNLOCKED_SUFFIX) }
            ?: emptyArray()
    }

    override suspend fun usedBytes(): Long = withContext(Dispatchers.IO) {
        storedFiles().sumOf { it.length() }
    }

    override suspend fun find(pieceCid: String): File? = withContext(Dispatchers.IO) {
        val file = fileFor(pieceCid) ?: return@withContext null
        if (!file.isFile || file.length() == 0L) return@withContext null
        // Fail closed on a truncated/corrupted staged file (or a legacy file
        // without an integrity sidecar): drop it so stage() re-decrypts.
        if (!PlaintextIntegrity.verify(file)) {
            PlaintextIntegrity.delete(file)
            return@withContext null
        }
        file
    }

    override suspend fun exists(pieceCid: String): Boolean = find(pieceCid) != null

    override suspend fun write(
        pieceCid: String,
        chunks: Flow<ByteArray>,
        onBytesWritten: (Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = fileFor(pieceCid)
            ?: return@withContext Result.failure(HavenError.WalletNotConnected("No wallet connected"))
        val partial = File(target.parentFile, "${target.name}$PARTIAL_SUFFIX")

        var written = 0L
        try {
            target.parentFile?.mkdirs()
            if (partial.exists()) partial.delete()

            val digest = java.security.MessageDigest.getInstance("SHA-256")
            partial.outputStream().buffered(BUFFER_BYTES).use { sink ->
                chunks.collect { chunk ->
                    sink.write(chunk)
                    digest.update(chunk)
                    written += chunk.size
                    onBytesWritten(written)
                }
                sink.flush()
            }

            if (written == 0L) {
                partial.delete()
                return@withContext Result.failure(HavenError.CacheMiss("Unlock produced no bytes"))
            }

            if (target.exists()) target.delete()
            val digestBytes = digest.digest()
            if (!partial.renameTo(target)) {
                Timber.w("UnlockedStore: rename failed cid=%s written=%d", pieceCid, written)
                partial.delete()
                return@withContext Result.failure(
                    HavenError.CacheWriteFailed("Could not finalise unlocked content for $pieceCid"),
                )
            }
            // Sidecar last, after the rename: a file without one fails closed in find().
            PlaintextIntegrity.writeSidecar(target, written, digestBytes)
            Result.success(target)
        } catch (e: Exception) {
            Timber.w(e, "UnlockedStore: write failed cid=%s written=%d", pieceCid, written)
            runCatching { partial.delete() }
            Result.failure(
                when (e) {
                    is HavenError -> e
                    else -> HavenError.CacheWriteFailed(
                        "${e.javaClass.simpleName}: ${e.message ?: "Unlock write failed for $pieceCid"}",
                        e,
                    )
                },
            )
        }
    }

    override suspend fun evict(pieceCid: String) {
        withContext(Dispatchers.IO) {
            fileFor(pieceCid)?.let { PlaintextIntegrity.delete(it) }
        }
    }

    override suspend fun clearFor(walletAddress: String) {
        withContext(Dispatchers.IO) {
            val failed = mutableListOf<String>()
            failed += wipeDir(File(context.filesDir, DIRECTORY), walletAddress)
            failed += wipeDir(File(context.filesDir, LEGACY_DIRECTORY), walletAddress)
            if (failed.isNotEmpty()) {
                throw java.io.IOException("Failed to delete unlocked content directory: ${failed.distinct().joinToString()}")
            }
        }
    }

    private fun wipeDir(parent: File, walletAddress: String): List<String> {
        val lower = sanitise(walletAddress).lowercase()
        val failed = mutableListOf<String>()
        parent.listFiles()?.filter {
            it.isDirectory && it.name.equals(lower, ignoreCase = true)
        }?.forEach { dir ->
            if (dir.exists() && !dir.deleteRecursively()) failed += "${parent.name}/${dir.name}"
        }
        val canonical = File(parent, lower)
        if (canonical.exists() && !canonical.deleteRecursively()) failed += "${parent.name}/${canonical.name}"
        return failed
    }

    private fun fileFor(pieceCid: String): File? {
        val wallet = walletSession.address.value ?: return null
        return File(directoryFor(wallet), "${sanitise(pieceCid)}$UNLOCKED_SUFFIX")
    }

    private fun directoryFor(walletAddress: String): File {
        val parent = File(context.filesDir, DIRECTORY)
        val lower = sanitise(walletAddress).lowercase()
        val canonical = File(parent, lower)
        if (canonical.isDirectory) return canonical
        parent.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(lower, ignoreCase = true)
        }?.let { return it }
        return canonical
    }

    private fun sanitise(value: String): String =
        value.map { char -> if (char.isLetterOrDigit() || char == '-' || char == '_') char else '_' }
            .joinToString("")
            .take(MAX_NAME_LENGTH)

    private companion object {
        const val DIRECTORY = "unlocked"
        const val LEGACY_DIRECTORY = "foc-unlocked"
        const val UNLOCKED_SUFFIX = ".bin"
        const val PARTIAL_SUFFIX = ".part"
        const val BUFFER_BYTES = 64 * 1024
        const val MAX_NAME_LENGTH = 96
    }
}
