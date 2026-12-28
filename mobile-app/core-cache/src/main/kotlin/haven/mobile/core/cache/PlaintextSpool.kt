package haven.mobile.core.cache

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where decrypted content lands.
 *
 * Haven originally held plaintext in memory only. That is the strongest privacy position, but it
 * caps playable content at whatever a single buffer can occupy — hopeless on a 2GB device, and it
 * made every viewer allocate the whole file twice (ciphertext + plaintext) before drawing a frame.
 *
 * So plaintext is now *staged to disk*, and the trade is made explicitly:
 *
 *  - Staged under `cacheDir/plaintext/<wallet>/`, which is app-private storage: unreadable by other
 *    apps without root, and dropped by the OS under storage pressure.
 *  - Namespaced per wallet, wiped by [clearFor] on disconnect alongside the ciphertext cache.
 *  - Trimmed to a budget, oldest-touched first, so a session of large videos cannot fill the device.
 *  - Written to `<cid>.part` and renamed on success, so an interrupted decrypt never leaves a
 *    half-file that looks complete.
 *
 * Peak memory becomes one pipeline chunk instead of one file, which is the entire point.
 */
interface PlaintextSpool {
    /** Completed staging file for this piece, or null if it has not been staged (or was trimmed). */
    suspend fun find(pieceCid: String, expectedSize: Long? = null): File?

    /**
     * Drain [chunks] to disk and return the completed file. [onBytesWritten] reports cumulative
     * progress so callers can show a determinate bar rather than an indefinite spinner.
     */
    suspend fun write(
        pieceCid: String,
        chunks: Flow<ByteArray>,
        onBytesWritten: (Long) -> Unit = {},
    ): Result<File>

    suspend fun evict(pieceCid: String)

    suspend fun clearFor(walletAddress: String)
}

@Singleton
class PlaintextSpoolImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
    private val config: CacheConfig,
    private val settings: CacheSettingsSource,
    private val pins: SpoolPins,
) : PlaintextSpool {

    /** The user's budget, never below the floor; the static default if the setting is unreadable. */
    private suspend fun budgetBytes(): Long =
        runCatching { settings.spoolBudgetBytes.first() }
            .getOrDefault(config.plaintextBudgetBytes)
            .coerceAtLeast(MIN_SPOOL_BUDGET_BYTES)

    private fun pinnedNames(): Set<String> =
        pins.snapshot().map { "${sanitise(it)}$STAGED_SUFFIX" }.toSet()

    override suspend fun find(pieceCid: String, expectedSize: Long?): File? = withContext(Dispatchers.IO) {
        val file = fileFor(pieceCid) ?: return@withContext null
        if (!file.isFile || file.length() == 0L) return@withContext null
        if (expectedSize != null && file.length() != expectedSize) return@withContext null
        // Fail closed on a truncated/corrupted staged file (or a legacy file
        // without an integrity sidecar): drop it so stage() re-decrypts.
        if (!PlaintextIntegrity.verify(file)) {
            PlaintextIntegrity.delete(file)
            return@withContext null
        }
        // Touch so the trimmer treats a replayed item as recently used.
        file.setLastModified(System.currentTimeMillis())
        file
    }

    override suspend fun write(
        pieceCid: String,
        chunks: Flow<ByteArray>,
        onBytesWritten: (Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val target = fileFor(pieceCid)
            ?: return@withContext Result.failure(
                HavenError.WalletNotConnected("No wallet connected"),
            )
        val partial = File(target.parentFile, "${target.name}$PARTIAL_SUFFIX")

        var written = 0L
        for (attempt in 0..1) {
            try {
                target.parentFile?.mkdirs()
                if (partial.exists()) partial.delete()

                written = 0L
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
                    return@withContext Result.failure(HavenError.CacheMiss("Decrypt produced no bytes"))
                }

                if (target.exists()) target.delete()
                val digestBytes = digest.digest()
                if (!partial.renameTo(target)) {
                    partial.delete()
                    return@withContext Result.failure(
                        HavenError.CacheWriteFailed("Could not finalise staged content for $pieceCid"),
                    )
                }

                // Sidecar last, after the rename: a file without one fails closed in find().
                PlaintextIntegrity.writeSidecar(target, written, digestBytes)
                trimToBudget(target, budgetBytes())
                return@withContext Result.success(target)
            } catch (e: Exception) {
                // One retry for the transient ENOENT where the cache dir
                // vanished between materialize and open (a concurrent
                // opposite-mode delete, or the OS reclaiming cacheDir
                // under pressure). The retry re-collects the cold flow,
                // which re-materializes from the local piece. Only when
                // nothing was written and the failure is a plain missing
                // file, never for a decrypt HavenError.
                val isMissingFile = generateSequence<Throwable>(e) { it.cause }
                    .any { it is java.io.FileNotFoundException }
                if (attempt == 0 && written == 0L && e !is HavenError && isMissingFile) {
                    runCatching { partial.delete() }
                    continue
                }
                // Never leave a partial behind: it would be indistinguishable from a short file and
                // would fail later inside a decoder, where the cause is much harder to see.
                runCatching { partial.delete() }
                return@withContext Result.failure(
                    when (e) {
                        is HavenError -> e
                        else -> HavenError.CacheWriteFailed(e.message ?: "Staging failed for $pieceCid", e)
                    },
                )
            }
        }
        return@withContext Result.failure(
            HavenError.CacheWriteFailed("Staging failed for $pieceCid"),
        )
    }

    override suspend fun evict(pieceCid: String) {
        withContext(Dispatchers.IO) {
            fileFor(pieceCid)?.let { PlaintextIntegrity.delete(it) }
        }
    }

    override suspend fun clearFor(walletAddress: String) {
        withContext(Dispatchers.IO) {
            // Delete every cased variant so a disconnect cannot leave
            // a legacy checksummed dir behind an invisible orphan.
            val parent = File(context.cacheDir, "plaintext")
            val lower = sanitise(walletAddress).lowercase()
            val failed = mutableListOf<String>()
            parent.listFiles()?.filter {
                it.isDirectory && it.name.equals(lower, ignoreCase = true)
            }?.forEach { dir ->
                if (dir.exists() && !dir.deleteRecursively()) failed += dir.name
            }
            val canonical = File(parent, lower)
            if (canonical.exists() && !canonical.deleteRecursively()) failed += canonical.name
            if (failed.isNotEmpty()) {
                throw java.io.IOException("Failed to delete staged plaintext directory: ${failed.distinct().joinToString()}")
            }
        }
    }

    private fun fileFor(pieceCid: String): File? {
        val wallet = walletSession.address.value ?: return null
        return File(directoryFor(wallet), "${sanitise(pieceCid)}$STAGED_SUFFIX")
    }

    private fun directoryFor(walletAddress: String): File {
        val parent = File(context.cacheDir, "plaintext")
        val lower = sanitise(walletAddress).lowercase()
        val canonical = File(parent, lower)
        if (canonical.isDirectory) return canonical
        // Same casing trap as the foc dir: reuse a legacy checksummed
        // spool dir rather than staging fresh under lowercase.
        parent.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(lower, ignoreCase = true)
        }?.let { return it }
        return canonical
    }

    /**
     * A piece CID is base32/base58 in practice, but it arrives from a remote entity, so it is
     * treated as untrusted input: anything outside the safe set is replaced rather than allowed to
     * become a path separator.
     */
    private fun sanitise(value: String): String =
        value.map { char -> if (char.isLetterOrDigit() || char == '-' || char == '_') char else '_' }
            .joinToString("")
            .take(MAX_NAME_LENGTH)

    /**
     * Oldest-touched-first trim, skipping the file just written and every pinned piece
     * ([SpoolPins] — the feed window being read around). Staged plaintext is a convenience
     * copy — the ciphertext cache is the durable one — so dropping it is always safe, but
     * evicting what the reader is about to swipe to would turn warm-ahead into a re-fetch.
     */
    private fun trimToBudget(justWritten: File, budget: Long) {
        val wallet = walletSession.address.value ?: return
        val directory = directoryFor(wallet)
        val files = directory.listFiles { file -> file.isFile && file.name.endsWith(STAGED_SUFFIX) }
            ?: return

        var total = files.sumOf { it.length() }
        if (total <= budget) return

        val keep = pinnedNames()
        files.sortedBy { it.lastModified() }
            .filter { it.absolutePath != justWritten.absolutePath && it.name !in keep }
            .forEach { candidate ->
                if (total <= budget) return
                val size = candidate.length()
                if (candidate.delete()) {
                    total -= size
                    runCatching { PlaintextIntegrity.sidecarFor(candidate).delete() }
                }
            }
    }

    private companion object {
        const val STAGED_SUFFIX = ".bin"
        const val PARTIAL_SUFFIX = ".part"
        const val BUFFER_BYTES = 64 * 1024
        const val MAX_NAME_LENGTH = 96
    }
}
