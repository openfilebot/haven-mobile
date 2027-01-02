package haven.mobile.feature.community

import haven.mobile.core.xmtp.CompanionReadiness
import haven.mobile.core.xmtp.ShoutboxStatus

internal data class RoomNotice(
    val title: String,
    val detail: String = "",
    val busy: Boolean = false,
    val alert: Boolean = false,
    val retry: Boolean = false,
)

/** Room membership and agent presence are independent. Never disable a joined chat for a missing agent. */
internal fun roomNotice(
    status: ShoutboxStatus,
    readiness: CompanionReadiness,
    timedOut: Boolean,
    paired: Boolean,
    identityReady: Boolean,
): RoomNotice {
    val issue = when (readiness) {
        CompanionReadiness.RelayOffline -> "Relay offline. Check your connection and the room relay."
        CompanionReadiness.AgentNotSeen -> "No agent detected yet. Replies may be delayed."
        is CompanionReadiness.VersionMismatch ->
            "App v${readiness.expected} and agent v${readiness.actual} are incompatible. Update the app or agent."
        is CompanionReadiness.EnvMismatch ->
            "Different XMTP networks: app ${readiness.expected}, agent ${readiness.actual}. Check the agent configuration."
        else -> null
    }
    return when (status) {
        is ShoutboxStatus.Joined -> when {
            issue != null -> RoomNotice(issue, alert = readiness !is CompanionReadiness.AgentNotSeen)
            readiness is CompanionReadiness.Live -> RoomNotice(buildString {
                append("Agent online")
                readiness.protocolVersion?.let { append(" · v$it") }
                if (paired) append(" · paired")
            })
            else -> RoomNotice("Checking agent availability…")
        }
        is ShoutboxStatus.Error -> RoomNotice(
            "Couldn’t join the room",
            if (timedOut && issue != null) issue else status.message,
            alert = true,
            retry = true,
        )
        ShoutboxStatus.WaitingForGroup -> when {
            timedOut -> RoomNotice(
                "Joining is taking longer than expected",
                issue ?: "The room hasn’t responded. Check your connection and try again.",
                alert = true,
                retry = true,
            )
            readiness is CompanionReadiness.VersionMismatch || readiness is CompanionReadiness.EnvMismatch ->
                RoomNotice("Check the agent connection", requireNotNull(issue), alert = true, retry = true)
            else -> RoomNotice("Waiting for the room", "Your inbox is ready. Waiting for the group to form.", busy = true, retry = true)
        }
        ShoutboxStatus.Connecting -> RoomNotice(
            "Connecting to XMTP",
            if (identityReady) "Opening your saved inbox." else "Check your wallet for the inbox signature request.",
            busy = true,
        )
        ShoutboxStatus.Idle -> RoomNotice("Room disconnected", "Reconnect to open your saved inbox.", retry = true)
        ShoutboxStatus.NoWallet -> RoomNotice("Connect a wallet")
    }
}
