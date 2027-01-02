package haven.mobile.feature.library

import haven.mobile.core.domain.GateMetadata
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.MediaItem
import java.math.BigInteger

/**
 * What the reader asked to do on a checked set in the Archive Shelf:
 *  - [UNLOCK_KEYS]: acquire and persist content keys (into the Keystore-backed
 *    per-piece and per-epoch stores) without downloading bytes yet — every item in
 *    those epochs then autoplays without a prompt when swiped to in the feed.
 *  - [STAGE_OFFLINE]: acquire any missing keys AND stream/decrypt/save the files
 *    locally (plus extract audio cover art and ID3 chapters) so the whole selection
 *    plays in airplane mode with zero latency.
 */
enum class OfflinePackIntent {
    UNLOCK_KEYS,
    STAGE_OFFLINE,
}

/**
 * Pre-execution disclosure plan for a batch selection.
 *
 * Computed before any wallet signature is requested so the confirmation dialog states
 * the exact signature count (`"1 wallet signature"`, `"2 wallet signatures"`, or
 * `"No wallet signature needed"`) rather than popping N blind signing prompts.
 */
data class OfflinePackPlan(
    val intent: OfflinePackIntent,
    /** Eligible unlocked items selected for this batch (locked rows excluded). */
    val items: List<MediaItem>,
    /** Subset of [items] that are encrypted and do not yet have a cached key on device. */
    val itemsNeedingKeys: List<MediaItem>,
    /** Subset of [items] that still need bytes fetched/staged for [OfflinePackIntent.STAGE_OFFLINE]. */
    val itemsNeedingDownload: List<MediaItem>,
    /**
     * Exact number of wallet signatures `HavenAol.decryptAll(itemsNeedingKeys)` will ask
     * for, mirroring `HavenAolImpl`'s batch grouping:
     *  - Sealed v1 items sharing `(chainVariant, tokenAddress, normalizedThreshold)` chunk
     *    at [MAX_V1_BATCH_CIDS] (20) — 1 signature per chunk.
     *  - Sealed v3/v4 items sharing `(protocol, chainVariant, tokenAddress, threshold,
     *    effectiveEpoch, marketCapTarget)` — 1 signature per bucket.
     *  - Items with malformed/legacy gate metadata fail closed before signing (0 signatures).
     */
    val signatureCount: Int,
    /** Sum of known `sizeBytes` / `pieceRef.size` for items needing download, or null if none known. */
    val knownDownloadBytes: Long?,
    /** How many items needing download carry no resolved byte size yet. */
    val unknownSizeCount: Int,
) {
    /** Nothing left to do (all keys already held, or all files already offline). */
    val isAlreadySatisfied: Boolean
        get() = when (intent) {
            OfflinePackIntent.UNLOCK_KEYS -> itemsNeedingKeys.isEmpty()
            OfflinePackIntent.STAGE_OFFLINE -> itemsNeedingKeys.isEmpty() && itemsNeedingDownload.isEmpty()
        }
}

/** Live progress and terminal report for a batch unlock / offline pack run. */
sealed interface BatchPackState {
    data object Idle : BatchPackState

    /** Confirmation sheet/dialog shown before any wallet signature or download starts. */
    data class Confirming(val plan: OfflinePackPlan) : BatchPackState

    /** In-flight run; [phase] names whether keys are being unlocked or files are staging. */
    data class Running(
        val intent: OfflinePackIntent,
        val phase: String,
        val completed: Int,
        val total: Int,
        val currentTitle: String? = null,
        /** During file staging, completed includes both saved and failed items. */
        val failed: Int = 0,
    ) : BatchPackState

    /** Terminal summary notice shown in the Archive Shelf header. */
    data class Finished(
        val intent: OfflinePackIntent,
        val succeeded: Int,
        val failed: Int,
        val firstError: String? = null,
    ) : BatchPackState
}

/**
 * Pure planner mirroring `HavenAolImpl.decryptAllInner` so the signature count disclosed
 * to the reader matches the exact number of wallet prompts that will fire.
 */
internal object OfflinePackPlanner {

    /** Matches `HavenAolImpl.MAX_BATCH_CIDS`. */
    const val MAX_V1_BATCH_CIDS = 20

    fun buildPlan(
        intent: OfflinePackIntent,
        selectedItems: List<MediaItem>,
        keyReadyIds: Set<String>,
        playableOnDiskIds: Set<String>,
    ): OfflinePackPlan {
        val eligible = selectedItems.filter { !it.feedLocked }
        val needingKeys = eligible.filter { item ->
            item.isEncrypted && item.id !in keyReadyIds
        }
        val needingDownload = if (intent == OfflinePackIntent.STAGE_OFFLINE) {
            eligible.filter { item ->
                item.pieceRef != null && item.id !in playableOnDiskIds
            }
        } else {
            emptyList()
        }

        val sizes = needingDownload.map { item ->
            item.sizeBytes?.takeIf { it > 0 } ?: item.pieceRef?.size?.takeIf { it > 0 }
        }
        val knownSizes = sizes.filterNotNull()
        val knownBytes = if (knownSizes.isEmpty()) null else knownSizes.sum()
        val unknownCount = sizes.count { it == null }

        return OfflinePackPlan(
            intent = intent,
            items = eligible,
            itemsNeedingKeys = needingKeys,
            itemsNeedingDownload = needingDownload,
            signatureCount = estimateSignatures(needingKeys),
            knownDownloadBytes = knownBytes,
            unknownSizeCount = unknownCount,
        )
    }

    /**
     * Exact wallet-signature count for `HavenAol.decryptAll(items)` when none of [items]
     * currently hold a cached key.
     *
     * Fail-closed items (unknown chain, missing seal fields, legacy pre-seal V1/V3/V4 shapes,
     * `gateTypeConflict`) contribute 0 signatures because `HavenAolImpl` rejects them before
     * `signSerialized` is ever reached.
     */
    fun estimateSignatures(items: List<MediaItem>): Int {
        if (items.isEmpty()) return 0

        val v1Counts = mutableMapOf<V1GroupKey, Int>()
        val epochBuckets = mutableSetOf<EpochBucketKey>()

        for (item in items) {
            if (!item.isEncrypted) continue
            val sealed = item.encryptionMetadata as? GateMetadata.Sealed ?: continue
            if (sealed.gateTypeConflict) continue

            when (sealed.version) {
                1L -> {
                    val v1Key = v1GroupKeyOrNull(sealed) ?: continue
                    v1Counts[v1Key] = (v1Counts[v1Key] ?: 0) + 1
                }
                3L, 4L -> {
                    val epochKey = epochBucketKeyOrNull(sealed) ?: continue
                    epochBuckets += epochKey
                }
                else -> Unit // unsupported versions fail closed before signing
            }
        }

        val v1Signatures = v1Counts.values.sumOf { count ->
            (count + MAX_V1_BATCH_CIDS - 1) / MAX_V1_BATCH_CIDS
        }
        return v1Signatures + epochBuckets.size
    }

    private data class V1GroupKey(
        val chainVariant: String,
        val tokenAddress: String,
        val thresholdNorm: String,
    )

    private data class EpochBucketKey(
        val protocol: Long,
        val chainVariant: String,
        val tokenAddress: String,
        val threshold: BigInteger,
        val effectiveEpoch: BigInteger,
        val marketCapTarget: BigInteger?,
    )

    private fun v1GroupKeyOrNull(sealed: GateMetadata.Sealed): V1GroupKey? {
        if (sealed.cid.isBlank() || sealed.chain.isBlank() || sealed.tokenAddress.isBlank()) return null
        val chainVariant = HavenChain.parse(sealed.chain)?.aolVariant ?: return null
        val thresholdNorm = sealed.threshold.trim().toLongOrNull()?.coerceAtLeast(1L)?.toString() ?: "1"
        return V1GroupKey(
            chainVariant = chainVariant,
            tokenAddress = sealed.tokenAddress,
            thresholdNorm = thresholdNorm,
        )
    }

    private fun epochBucketKeyOrNull(sealed: GateMetadata.Sealed): EpochBucketKey? {
        val protocol = sealed.version
        if (protocol != 3L && protocol != 4L) return null
        val epoch = sealed.epoch ?: return null
        if (sealed.chain.isBlank() || sealed.tokenAddress.isBlank()) return null
        val target = if (protocol == 4L) {
            val t = sealed.marketCapTarget
            if (t == null || sealed.oracleAddress.isBlank()) return null
            BigInteger.valueOf(t)
        } else {
            null
        }
        val trimmedThreshold = sealed.threshold.trim()
        if (!EPOCH_THRESHOLD_REGEX.matches(trimmedThreshold)) return null
        val threshold = BigInteger(trimmedThreshold)
        val chainVariant = HavenChain.parse(sealed.chain)?.aolVariant ?: return null
        val requestEpoch = BigInteger.valueOf(epoch)
        val effectiveEpoch = if (threshold.signum() == 0) BigInteger.ZERO else requestEpoch
        return EpochBucketKey(
            protocol = protocol,
            chainVariant = chainVariant,
            tokenAddress = sealed.tokenAddress,
            threshold = threshold,
            effectiveEpoch = effectiveEpoch,
            marketCapTarget = target,
        )
    }

    private val EPOCH_THRESHOLD_REGEX = Regex("^(0|[1-9][0-9]*)$")
}
