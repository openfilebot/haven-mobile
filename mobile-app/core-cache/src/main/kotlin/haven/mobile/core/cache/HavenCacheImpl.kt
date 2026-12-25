package haven.mobile.core.cache

import android.content.Context
import cloud.filecoin.foc.cache.AutoQuota
import cloud.filecoin.foc.cache.Config
import cloud.filecoin.foc.cache.FocChain
import cloud.filecoin.foc.cache.PieceTransform
import timber.log.Timber
import cloud.filecoin.foc.cache.FocCache
import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.PieceVerificationMode
import cloud.filecoin.foc.cache.SpaceInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin facade over `foc-cache`.
 *
 * Three jobs, all boring on purpose:
 *  1. namespace the cache directory per wallet (`<cacheDir>/foc/<address>/`) so a disconnect wipes
 *     exactly one wallet's content;
 *  2. apply the user's quota and TTL, rebuilding the cache when either changes;
 *  3. translate foc failures into the app's [HavenError] taxonomy.
 *
 * **Content integrity is foc's job, per ref.** The catalog is mixed: gated records carry
 * PieceCIDv2 (`bafkzcib…`) while clear records are IPFS-only (`bafkre…`). foc-cache 0.8.0's
 * `verificationMode` is `WHEN_PIECE_CID_V2` below, so v2 pieces are FRC-0069-verified while
 * IPFS-only refs retrieve without a commitment check (HTTP/range/length checks still apply).
 * Nothing verifies in this layer itself.
 */
@Singleton
class HavenCacheImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
    private val defaults: CacheConfig,
    private val settings: CacheSettingsSource,
) : HavenCache {

    /** What the live instance was built for. A change in any field means it has to be rebuilt. */
    private data class CacheKey(
        val walletAddress: String,
        val quotaBytes: Long,
        val ttlDays: Int,
    )

    private val lock = Mutex()
    private var key: CacheKey? = null
    private var focCache: FocCache? = null

    /**
     * Suspending because it reads the current preferences.
     *
     * `foc` takes its `Config` at construction, so applying a new quota or TTL means building a new
     * instance — which is why this compares a key rather than caching one instance forever. The mutex
     * keeps two concurrent reads from each building one.
     */
    private suspend fun requireFocCache(): FocCache {
        val walletAddress = walletSession.address.value
            ?: throw HavenError.WalletNotConnected("No wallet connected")

        val desired = CacheKey(
            walletAddress = walletAddress.lowercase(),
            quotaBytes = settings.quotaBytes.first(),
            ttlDays = settings.ttlDays.first(),
        )

        lock.withLock {
            val existing = focCache
            if (existing != null && key == desired) return existing

            // Raw pieces always live in `cacheDir/foc/<wallet>/`; decrypted durable copies live
            // separately in [UnlockedStore] so a failed unlock or mode switch never loses raw
            // downloaded bytes. Clean up any legacy `foc-unlocked` directory left by older builds.
            val cacheDir = dirFor(walletAddress, keepUnlocked = false)
            runCatching { deleteModeDir(walletAddress, keepUnlocked = true) }
            cacheDir.mkdirs()
            val automatic = desired.quotaBytes == AUTOMATIC_QUOTA
            // The SP registry listing changes slowly and the HEAD probe below still runs per
            // piece, so letting the process-lifetime cache live forever costs nothing worth
            // bounding — it dies with the app process.
            val created = FocCache(
                context,
                Config(
                    cacheDir = cacheDir,
                    quotaBytes = if (automatic) FALLBACK_QUOTA_BYTES else desired.quotaBytes,
                    autoQuota = if (automatic) AutoQuota() else null,
                    blockTtl = Duration.ofDays(desired.ttlDays.toLong()),
                    chunkSize = defaults.chunkSize,
                    maxParallelFetches = defaults.maxParallelFetches,
                    hedgeDelay = Duration.ofMillis(defaults.hedgeDelayMillis),
                    // The registry has ~50 active PDPs; fan out availability probes so a
                    // serving provider is found in the first wave instead of waiting
                    // behind a batch of dead hosts for the timeout.
                    probeConcurrency = 64,
                    probeTimeout = Duration.ofSeconds(5),
                    // java.time.Duration has no INFINITE; ~1000 years is longer than any process lives.
                    registryCacheTtl = Duration.ofDays(365_000),
                    // See class KDoc: mixed v2/IPFS catalog, verified per ref.
                    verificationMode = PieceVerificationMode.WHEN_PIECE_CID_V2,
                ),
            )
            // foc-cache 0.5.0 registers a ConnectivityManager callback at construction
            // (autoMonitorConnectivity), so a replaced instance must be closed, not dropped.
            val previous = focCache
            focCache = created
            key = desired
            if (previous !== created) runCatching { previous?.close() }
            return created
        }
    }

    /**
     * Registry warm needs a session to have been established (the cache is wallet-scoped), so
     * until then this is a no-op — the first miss pays for the read, as before.
     */
    override suspend fun warmupProviders(chains: List<FocChain>) = withContext(Dispatchers.IO) {
        if (walletSession.address.value == null) return@withContext
        runCatching { requireFocCache().warmupProviders(chains) }
            .onFailure { Timber.w(it, "foc registry warmup failed — first miss pays for the read") }
        Unit
    }

    override suspend fun get(ref: PieceRef): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().get(ref) }
            .recoverToHavenError("Fetch failed for ${ref.pieceCid}")
    }

    override fun stream(ref: PieceRef): Flow<ByteArray> = flow {
        requireFocCache().stream(ref).collect { chunk -> emit(chunk) }
    }.flowOn(Dispatchers.IO)

    override fun streamLive(ref: PieceRef): Flow<ByteArray> = flow {
        requireFocCache().streamLive(ref).collect { chunk -> emit(chunk) }
    }.flowOn(Dispatchers.IO)

    override suspend fun file(ref: PieceRef, transform: PieceTransform?): Result<File> =
        withContext(Dispatchers.IO) {
            runCatching { requireFocCache().file(ref, transform) }
                .recoverToHavenError("Fetch failed for ${ref.pieceCid}")
        }

    override suspend fun storesUnlocked(): Boolean = settings.keepUnlocked.first()

    override suspend fun isAvailable(ref: PieceRef): Boolean = withContext(Dispatchers.IO) {
        // Probe failure also means "don't pay for a key": treat it as unavailable.
        runCatching { requireFocCache().isAvailable(ref) }.getOrDefault(false)
    }

    override suspend fun exists(pieceCid: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().exists(pieceCid) }.getOrDefault(false)
    }

    override suspend fun openStreamed(ref: PieceRef): StreamedPieceHandle? =
        withContext(Dispatchers.IO) {
            if (runCatching { requireFocCache().exists(ref.pieceCid) }.getOrDefault(false)) {
                return@withContext null
            }
            val wallet = walletSession.address.value?.lowercase() ?: return@withContext null
            val dir = File(File(context.cacheDir, "streaming"), wallet).apply { mkdirs() }
            // A leftover .part from an earlier session was appended without a completion
            // marker, so its length cannot be trusted as a valid prefix; start it over.
            val part = File(dir, "${ref.pieceCid}.part").apply { if (exists()) delete() }
            val piece = StreamedPieceFile(part)
            StreamedPieceHandle(piece, part)
        }

    override suspend fun openSeekablePiece(ref: PieceRef): PieceByteSource? =
        withContext(Dispatchers.IO) {
            val foc = requireFocCache()
            // FBL uploads (haven-cli `filecoin_layout=fbl-v1`): `pieceCid` is the
            // *manifest* piece and `unixFsRoot` carries the FBL root CID. The
            // manifest piece is small (padded piece length), so probe it with
            // `openFbl` before the exists() shortcut below — a cached manifest
            // would otherwise be handed to the caller as if it were the file,
            // and the FEE parser would reject its CAR bytes (no tag 16/96).
            // Large pieces skip the probe: `openFbl` fetches the whole piece,
            // which for a legacy file piece would mean downloading the file
            // just to learn it is not a manifest.
            val rootCid = ref.unixFsRoot
            if (rootCid != null) {
                val probe = runCatching {
                    val seekable = foc.openSeekable(ref)
                    val total = seekable.awaitTotalBytes()
                    if (total in 1..FBL_MANIFEST_PROBE_MAX_BYTES) {
                        val reader = runCatching { foc.openFbl(rootCid, ref) }.getOrNull()
                        if (reader != null) {
                            seekable.close()
                            return@runCatching FblPieceByteSource(reader)
                        }
                    }
                    seekable
                }
                val probed = probe.getOrThrow()
                if (probed is FblPieceByteSource) return@withContext probed
                val seekable = probed as cloud.filecoin.foc.cache.SeekablePiece
                if (runCatching { foc.exists(ref.pieceCid) }.getOrDefault(false)) {
                    seekable.close()
                    return@withContext null
                }
                return@withContext SeekablePieceSource(seekable)
            }
            if (runCatching { foc.exists(ref.pieceCid) }.getOrDefault(false)) {
                return@withContext null
            }
            SeekablePieceSource(foc.openSeekable(ref))
        }

    override suspend fun fetch(ref: PieceRef): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching { requireFocCache().fetch(ref) }
            .map { }
            .recoverToHavenError("Prefetch failed for ${ref.pieceCid}")
    }

    override suspend fun remove(pieceCid: String) {
        withContext(Dispatchers.IO) {
            runCatching { requireFocCache().remove(pieceCid) }
        }
    }

    override suspend fun space(): CacheSpace = withContext(Dispatchers.IO) {
        val info: SpaceInfo? = runCatching { requireFocCache().space() }.getOrNull()
        CacheSpace(
            quotaBytes = info?.quotaMaxBytes ?: settings.quotaBytes.first(),
            usedBytes = info?.quotaUsedBytes ?: 0L,
            itemCount = info?.totalPieces?.toInt() ?: 0,
        )
    }

    /**
     * TTL eviction is foc's job — it holds the per-block timestamps and the quota accounting, and runs
     * eviction as part of its own read/write path. There is no selective "drop the expired ones" call
     * to make from here, and the previous implementation quietly delegated to [clearFor], so "clear
     * expired" deleted the entire cache.
     */
    override suspend fun clearExpiredFor(walletAddress: String) = Unit

    override suspend fun clearFor(walletAddress: String) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                var failure: Throwable? = null
                try {
                    deleteModeDir(walletAddress, keepUnlocked = false)
                } catch (e: Throwable) {
                    failure = e
                }
                try {
                    deleteModeDir(walletAddress, keepUnlocked = true)
                } catch (e: Throwable) {
                    if (failure == null) failure = e else failure.addSuppressed(e)
                }
                if (key?.walletAddress == walletAddress.lowercase()) {
                    runCatching { focCache?.close() }
                    focCache = null
                    key = null
                }
                if (failure != null) throw failure
            }
        }
    }

    override suspend fun clearUnlockedFor(walletAddress: String) {
        withContext(Dispatchers.IO) {
            lock.withLock {
                deleteModeDir(walletAddress, keepUnlocked = true)
            }
        }
    }

    /**
     * Ciphertext stays in `cacheDir` (the OS may reclaim it; nothing is lost). Decrypted content is
     * something the user chose to keep, so it lives in `filesDir`, which the OS doesn't purge.
     * Neither is backed up or transferred (`data_extraction_rules.xml`, `allowBackup=false`).
     */
    private fun dirFor(walletAddress: String, keepUnlocked: Boolean): File {
        val root = if (keepUnlocked) context.filesDir else context.cacheDir
        val base = if (keepUnlocked) "foc-unlocked" else "foc"
        val parent = File(root, base)
        val lower = walletAddress.lowercase()
        val canonical = File(parent, lower)
        if (canonical.isDirectory) return canonical
        // WalletConnect restores do not preserve EIP-55 casing: the same
        // account arrives checksummed on one launch and lowercase on the
        // next. A raw-cased path would orphan every cached piece whenever
        // the case flips (epoch keys already lowercase, so no sign prompt
        // explains the empty cache). Reuse a legacy cased dir if one
        // already holds data instead of opening a fresh empty one.
        parent.listFiles()?.firstOrNull {
            it.isDirectory && it.name.equals(lower, ignoreCase = true)
        }?.let { return it }
        return canonical
    }

    /** Delete every cased variant of one mode dir, not just the current one. */
    private fun deleteModeDir(walletAddress: String, keepUnlocked: Boolean) {
        val root = if (keepUnlocked) context.filesDir else context.cacheDir
        val base = if (keepUnlocked) "foc-unlocked" else "foc"
        val parent = File(root, base)
        val lower = walletAddress.lowercase()
        val failed = mutableListOf<String>()
        parent.listFiles()?.filter {
            it.isDirectory && it.name.equals(lower, ignoreCase = true)
        }?.forEach { dir ->
            if (dir.exists() && !dir.deleteRecursively()) failed += "$base/${dir.name}"
        }
        // Parent may not exist yet / listFiles was null: still try canonical.
        if (parent.listFiles() == null) {
            val canonical = File(parent, lower)
            if (canonical.exists() && !canonical.deleteRecursively()) failed += "$base/${canonical.name}"
        }
        if (failed.isNotEmpty()) {
            throw java.io.IOException("Failed to delete cache directory: ${failed.distinct().joinToString()}")
        }
    }
}

private const val FALLBACK_QUOTA_BYTES = 2L * 1024 * 1024 * 1024

/**
 * Padded-piece length ceiling for the FBL manifest probe in [HavenCacheImpl]:
 * an FBL manifest CAR (tree nodes + piece index) stays far below this for any
 * realistic file, while a legacy file piece above it is never fetched whole
 * just to be probed.
 */
private const val FBL_MANIFEST_PROBE_MAX_BYTES = 16L * 1024 * 1024

/** Keep [HavenError]s as themselves; wrap anything else so callers only handle one taxonomy. */
private fun <T> Result<T>.recoverToHavenError(fallbackMessage: String): Result<T> =
    recoverCatching { throwable ->
        throw when (throwable) {
            is HavenError -> throwable
            else -> HavenError.CacheReadFailed(throwable.message ?: fallbackMessage, throwable)
        }
    }
