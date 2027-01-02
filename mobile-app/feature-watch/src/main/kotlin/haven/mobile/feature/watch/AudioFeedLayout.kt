package haven.mobile.feature.watch

internal data class AudioFeedLayout(val coverDp: Int, val start: Int, val count: Int)

/** Budget for transport, waveform, two title lines, artist and a 48 dp full-list link first. */
internal fun audioFeedLayout(
    height: Float,
    width: Float,
    fontScale: Float,
    tracks: Int,
    current: Int,
): AudioFeedLayout {
    val scale = fontScale.coerceAtLeast(1f)
    val controls = 228f + 100f * scale
    val available = height - controls
    val row = maxOf(48f, 24f * scale)
    val count = (minOf(4, tracks) downTo 0).firstOrNull { n ->
        n * row + (if (n < tracks) 48f else 0f) + 112f <= available
    } ?: 0
    val remaining = available - count * row - if (count < tracks) 48f else 0f
    val cover = minOf(remaining.coerceAtLeast(56f), width * 0.85f, if (tracks > 0) 192f else 256f)
    val start = if (count == 0) 0 else (current - if (count > 2) 1 else 0).coerceIn(0, tracks - count)
    return AudioFeedLayout(cover.toInt().coerceAtLeast(0), start, count)
}
