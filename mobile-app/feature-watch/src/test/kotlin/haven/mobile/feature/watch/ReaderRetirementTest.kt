package haven.mobile.feature.watch

import cloud.filecoin.foc.cache.FeePlayback
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderRetirementTest {
    private val reader = mockk<FeePlayback> {
        every { length } returns 64L
        every { close() } returns Unit
    }
    private val session = StreamingSession("record", "piece", AuthenticatedSource(reader), null, null, 64L)

    @Test fun failedRangeRetiresSessionWithoutClosingAnotherBorrowersHandle() {
        coEvery { reader.readAt(5L, 3) } throws IOException("expired network scope")
        session.acquire()
        session.acquire()
        assertThrows(IOException::class.java) { session.source.readAt(5L, 3) }
        assertTrue(session.isClosed)
        assertTrue(runCatching { session.acquire() }.isFailure)
        session.release()
        verify(exactly = 0) { reader.close() }
        session.release()
        session.close()
        verify(exactly = 1) { reader.close() }
    }

    @Test fun cancelledSeekDoesNotRevokeTheSharedReader() {
        coEvery { reader.readAt(5L, 3) } throws CancellationException("seek replaced")
        coEvery { reader.readAt(1L, 1) } returns byteArrayOf(7)
        assertThrows(CancellationException::class.java) { session.source.readAt(5L, 3) }
        assertFalse(session.isClosed)
        assertTrue(session.source.readAt(1L, 1).contentEquals(byteArrayOf(7)))
        session.close()
        verify(exactly = 1) { reader.close() }
    }
}
