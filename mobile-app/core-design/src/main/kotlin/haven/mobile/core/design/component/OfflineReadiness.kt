package haven.mobile.core.design.component

import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.LocalUnlock

internal enum class OfflineReadiness(val label: String) {
    READY("Ready offline"),
    UNLOCK("Unlock required"),
    DOWNLOAD("Download required"),
    ON_DEVICE("On device"),
    PARTIAL("Partial download"),
    EXPIRED("Expired"),
}

/** No badge for a remote-only item without a known unlock or for a redacted row. */
internal fun offlineReadiness(
    status: ContentCacheStatus,
    encrypted: Boolean,
    locked: Boolean,
    unlock: LocalUnlock?,
): OfflineReadiness? = when {
    locked -> null
    encrypted && unlock == LocalUnlock.STAGED -> OfflineReadiness.READY
    status == ContentCacheStatus.CACHED -> when {
        !encrypted || unlock == LocalUnlock.KEY_HELD -> OfflineReadiness.READY
        unlock == LocalUnlock.NOT_HELD -> OfflineReadiness.UNLOCK
        else -> OfflineReadiness.ON_DEVICE
    }
    status == ContentCacheStatus.PARTIAL -> OfflineReadiness.PARTIAL
    status == ContentCacheStatus.EXPIRED -> OfflineReadiness.EXPIRED
    encrypted && unlock == LocalUnlock.KEY_HELD -> OfflineReadiness.DOWNLOAD
    else -> null
}
