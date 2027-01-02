package haven.mobile.feature.community

import haven.mobile.core.xmtp.CompanionReadiness
import haven.mobile.core.xmtp.ShoutboxStatus
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class RoomNoticeTest {
    private fun notice(
        status: ShoutboxStatus,
        readiness: CompanionReadiness = CompanionReadiness.Checking,
        timeout: Boolean = false,
    ) = roomNotice(status, readiness, timeout, paired = true, identityReady = true)

    @Test fun timeoutReplacesProgressWithRecovery() {
        val waiting = ShoutboxStatus.WaitingForGroup
        assertTrue(notice(waiting).busy)
        val slow = notice(waiting, CompanionReadiness.RelayOffline, true)
        assertFalse(slow.busy)
        assertTrue(slow.alert && slow.retry && slow.detail.contains("Relay offline"))
    }

    @Test fun missingAgentDoesNotTurnJoinedChatIntoAJoinFailure() {
        val joined = ShoutboxStatus.Joined("fixture")
        val absent = notice(joined, CompanionReadiness.AgentNotSeen, true)
        assertFalse(absent.busy || absent.alert || absent.retry)
        assertEquals("Agent online · v3 · paired", notice(joined, CompanionReadiness.Live(null, 3)).title)
    }

    @Test fun compatibilityIssuesIdentifyBothSides() {
        val waiting = ShoutboxStatus.WaitingForGroup
        val version = notice(waiting, CompanionReadiness.VersionMismatch(2, 3))
        assertTrue(version.detail.contains("v2") && version.detail.contains("v3"))
        val env = notice(waiting, CompanionReadiness.EnvMismatch("alpha", "beta"), true)
        assertTrue(env.detail.contains("alpha") && env.detail.contains("beta"))
    }

    @Test fun preserveConnectionFailureAndProvideIdleRecovery() {
        val failed = notice(ShoutboxStatus.Error("Fixture failure"), CompanionReadiness.AgentNotSeen)
        assertEquals("Fixture failure", failed.detail)
        assertTrue(failed.retry && notice(ShoutboxStatus.Idle).retry)
        assertFalse(notice(ShoutboxStatus.Connecting).retry)
    }
}
