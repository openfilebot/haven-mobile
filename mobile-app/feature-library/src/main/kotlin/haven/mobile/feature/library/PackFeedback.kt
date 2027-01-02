package haven.mobile.feature.library

/** The denominator stays the full selection, including failures before file staging. */
internal fun savingProgress(title: String, saved: Int, failed: Int, total: Int) =
    BatchPackState.Running(
        intent = OfflinePackIntent.STAGE_OFFLINE,
        phase = "Saving offline",
        completed = saved + failed,
        total = total,
        currentTitle = title,
        failed = failed,
    )

/** A file title identifies the item in flight, not one already saved. */
internal fun BatchPackState.Running.progressHeadline(): String = when {
    total <= 0 -> phase
    currentTitle != null -> "$phase · ${(completed + 1).coerceAtMost(total)} of $total"
    completed > 0 -> "$phase $completed of $total"
    else -> phase
}

internal fun BatchPackState.Finished.resultHeadline(): String {
    val action = if (intent == OfflinePackIntent.STAGE_OFFLINE) "saved offline" else "unlocked"
    val count = if (succeeded == 1) "1 item" else "$succeeded items"
    return if (failed == 0) "$count $action" else "$count $action · $failed failed"
}
