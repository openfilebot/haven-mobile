package haven.mobile.core.cache.mirror

import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.domain.ContentCacheStatus
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins multi-piece FBL residency resolution so loading only an FBL manifest CAR
 * never marks a multi-part video as Offline before its leaf pieces arrive.
 */
class FblCacheResidencyTest {

    @Test
    fun `manifest-only FBL piece stays UNCACHED instead of claiming Offline`() = runTest {
        val cid = "bafkzcibmanifestonly"
        val havenCache = mockk<HavenCache> {
            coEvery { cacheStatus(cid) } returns ContentCacheStatus.UNCACHED
        }
        val unlockedStore = mockk<UnlockedStore> {
            coEvery { exists(cid) } returns false
        }

        assertEquals(
            ContentCacheStatus.UNCACHED,
            resolveItemCacheStatus(cid, havenCache, unlockedStore),
        )
    }

    @Test
    fun `partially downloaded FBL leaves report PARTIAL`() = runTest {
        val cid = "bafkzcibpartialfbl"
        val havenCache = mockk<HavenCache> {
            coEvery { cacheStatus(cid) } returns ContentCacheStatus.PARTIAL
        }
        val unlockedStore = mockk<UnlockedStore> {
            coEvery { exists(cid) } returns false
        }

        assertEquals(
            ContentCacheStatus.PARTIAL,
            resolveItemCacheStatus(cid, havenCache, unlockedStore),
        )
    }

    @Test
    fun `complete FBL leaf set reports CACHED for offline playback`() = runTest {
        val cid = "bafkzcibcompletefbl"
        val havenCache = mockk<HavenCache> {
            coEvery { cacheStatus(cid) } returns ContentCacheStatus.CACHED
        }
        val unlockedStore = mockk<UnlockedStore> {
            coEvery { exists(cid) } returns false
        }

        assertEquals(
            ContentCacheStatus.CACHED,
            resolveItemCacheStatus(cid, havenCache, unlockedStore),
        )
    }

    @Test
    fun `durable UnlockedStore copy reports CACHED even when raw leaves were evicted`() = runTest {
        val cid = "bafkzcibunlockedfbl"
        val havenCache = mockk<HavenCache> {
            coEvery { cacheStatus(cid) } returns ContentCacheStatus.PARTIAL
        }
        val unlockedStore = mockk<UnlockedStore> {
            coEvery { exists(cid) } returns true
        }

        assertEquals(
            ContentCacheStatus.CACHED,
            resolveItemCacheStatus(cid, havenCache, unlockedStore),
        )
    }

    @Test
    fun `missing pieceCid or cache failure degrades safely to UNCACHED`() = runTest {
        val havenCache = mockk<HavenCache> {
            coEvery { cacheStatus(any()) } throws IllegalStateException("closed")
        }
        val unlockedStore = mockk<UnlockedStore> {
            coEvery { exists(any()) } returns false
        }

        assertEquals(ContentCacheStatus.UNCACHED, resolveItemCacheStatus(null, havenCache, unlockedStore))
        assertEquals(ContentCacheStatus.UNCACHED, resolveItemCacheStatus("bafkzciberr", havenCache, unlockedStore))
    }
}
