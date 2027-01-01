package haven.mobile.core.cache

import cloud.filecoin.foc.cache.PieceRef
import cloud.filecoin.foc.cache.RawContentReader
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class StagingPayloadTest {
    private val piece = PieceRef("synthetic", 1024L, emptyList())
    private val cache = mockk<HavenCache>()
    private val reader = mockk<RawContentReader> {
        every { close() } returns Unit
    }

    @Test fun readsOnlyTheRemainingBytesAndCloses() = runBlocking {
        val chunk = 256 * 1024
        val head = ByteArray(chunk) { it.toByte() }
        val tail = byteArrayOf(4, 5, 6)
        coEvery { cache.openPlaybackRaw(piece) } returns reader
        every { reader.length } returns chunk.toLong() + tail.size
        coEvery { reader.readAt(0L, chunk) } returns head
        coEvery { reader.readAt(chunk.toLong(), tail.size) } returns tail
        val result = cache.stagingPayload(piece).toList()
        assertEquals(2, result.size)
        assertArrayEquals(head, result.first())
        assertArrayEquals(tail, result.last())
        verify(exactly = 1) { reader.close() }
        verify(exactly = 0) { cache.streamLive(any()) }
    }

    @Test fun shortReadDoesNotRestartFromNetwork() {
        coEvery { cache.openPlaybackRaw(piece) } returns reader
        every { reader.length } returns 3L
        coEvery { reader.readAt(0L, 3) } returns byteArrayOf(1)
        assertThrows(IOException::class.java) { runBlocking { cache.stagingPayload(piece).toList() } }
        verify(exactly = 1) { reader.close() }
        verify(exactly = 0) { cache.streamLive(any()) }
    }

    @Test fun cancellationReleasesReaderWithoutFallback() {
        coEvery { cache.openPlaybackRaw(piece) } returns reader
        every { reader.length } returns 3L
        coEvery { reader.readAt(0L, 3) } throws CancellationException("cancel")
        assertThrows(CancellationException::class.java) { runBlocking { cache.stagingPayload(piece).toList() } }
        verify(exactly = 1) { reader.close() }
        verify(exactly = 0) { cache.streamLive(any()) }
    }

    @Test fun legacyUnframedPayloadUsesOneLiveStream() = runBlocking {
        val payload = ByteArray(256) { 0xff.toByte() }
        coEvery { cache.openPlaybackRaw(piece) } returns null
        every { cache.streamLive(piece) } returns flowOf(payload)
        assertArrayEquals(payload, cache.stagingPayload(piece).single())
        verify(exactly = 1) { cache.streamLive(piece) }
    }
}
