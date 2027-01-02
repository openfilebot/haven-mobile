package haven.mobile.feature.community

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RoomComposerTest {
    private val start = RoomComposer("first", "request")
    private val busy = requireNotNull(start.begin(RoomSend.Draft, "first", true))

    @Test fun onlyUneditedSuccessClearsDraft() {
        assertEquals(RoomComposer("", "request"), busy.finish(true))
        assertEquals("next", busy.edit("next").finish(true).draft)
        assertEquals(start, busy.edit("next").edit("first").finish(true))
    }

    @Test fun retryDoesNotLoseTextOrLeaveSendDisabled() {
        assertEquals(start, busy.finish(false))
        assertEquals(busy, busy.finish(false).begin(RoomSend.Draft, "first", true))
    }

    @Test fun allPathsShareOneBusyGuard() {
        assertNull(busy.begin(RoomSend.Draft, "first", true))
        assertNull(busy.begin(RoomSend.Prompt, "help", true))
        assertNull(busy.begin(RoomSend.Envelope, "request", true))
        assertNull(start.begin(RoomSend.Draft, "first", false))
        assertNull(RoomComposer(" ").begin(RoomSend.Draft, " ", true))
    }

    @Test fun confirmationIsBoundToTheReviewedRequest() {
        assertNull(start.begin(RoomSend.Envelope, "stale", true))
        val pending = requireNotNull(start.begin(RoomSend.Envelope, "request", true))
        assertEquals(RoomComposer("next"), pending.edit("next").finish(true))
        assertEquals("replacement", pending.stage("replacement").finish(true).envelope)
        assertEquals(start, pending.finish(false))
    }

    @Test fun quickPromptNeverConsumesDraftOrRequest() {
        assertEquals(start, start.begin(RoomSend.Prompt, "help", true)?.finish(true))
    }
}
