package haven.mobile.feature.watch

/** Preview and commit the same timestamp. A live stream without a duration cannot be scrubbed. */
internal fun feedSeekTarget(fraction: Float?, durationMs: Long): Long? {
    if (durationMs <= 0 || fraction == null || !fraction.isFinite()) return null
    return (fraction.coerceIn(0f, 1f).toDouble() * durationMs).toLong()
}
