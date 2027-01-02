package haven.mobile.core.design.component

import haven.mobile.core.domain.ContentCacheStatus.*
import haven.mobile.core.domain.LocalUnlock.*
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class OfflineReadinessTest {
    @Test fun completeDownloadsNeedEitherClearMediaOrAnUnlock() {
        assertEquals(OfflineReadiness.READY, offlineReadiness(CACHED, false, false, null))
        assertEquals(OfflineReadiness.READY, offlineReadiness(CACHED, true, false, KEY_HELD))
        assertEquals(OfflineReadiness.UNLOCK, offlineReadiness(CACHED, true, false, NOT_HELD))
        assertEquals(OfflineReadiness.ON_DEVICE, offlineReadiness(CACHED, true, false, null))
    }

    @Test fun aKeyIsNotAFileAndAStagedFileNeedsNoSecondDownload() {
        assertEquals(OfflineReadiness.DOWNLOAD, offlineReadiness(UNCACHED, true, false, KEY_HELD))
        assertEquals(OfflineReadiness.READY, offlineReadiness(UNCACHED, true, false, STAGED))
        assertEquals(OfflineReadiness.PARTIAL, offlineReadiness(PARTIAL, true, false, KEY_HELD))
        assertEquals(OfflineReadiness.EXPIRED, offlineReadiness(EXPIRED, false, false, null))
    }

    @Test fun lockedAndOrdinaryRemoteRowsStaySilent() {
        assertNull(offlineReadiness(CACHED, true, true, STAGED))
        assertNull(offlineReadiness(UNCACHED, false, false, null))
        assertNull(offlineReadiness(UNCACHED, true, false, NOT_HELD))
    }
}
