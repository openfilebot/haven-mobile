package haven.mobile.feature.watch

/** Picking a contract never inherits Watch's amount or return destination, even for the same token. */
@ConsistentCopyVisibility
internal data class TradeSelection private constructor(
    val token: TradeToken,
    val requirement: UnlockRequirement?,
    val fromPicker: Boolean,
) {
    companion object {
        fun browse(token: TradeToken) = TradeSelection(token, null, true)
        fun watch(token: TradeToken, requirement: UnlockRequirement?) = TradeSelection(token, requirement, false)
    }
}
