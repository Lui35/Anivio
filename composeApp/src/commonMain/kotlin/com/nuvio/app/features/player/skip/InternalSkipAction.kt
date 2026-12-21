package com.nuvio.app.features.player.skip

import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration

internal data class InternalSkipAction(
    val targetMs: Long,
    val skipsToPostCredits: Boolean,
)

internal fun SkipInterval.internalSkipAction(
    intervals: List<SkipInterval>,
    durationMs: Long = 0L,
): InternalSkipAction? {
    if (isShortPlaceholderDuration(durationMs)) return null
    val normalizedType = type.trim().lowercase()
    if (normalizedType == "post-credits") return null
    val isMovieCredits = normalizedType == "movie-credits"
    // Episode providers may use Double.MAX_VALUE as an open-ended segment sentinel.
    if (isMovieCredits && !hasValidSeekTimes()) return null
    // Repository intervals (including post-credits) remain intact for external players.
    val canHavePostCredits = isMovieCredits || normalizedType in PlayerNextEpisodeRules.OUTRO_SEGMENT_TYPES
    val scene = if (canHavePostCredits) {
        intervals.filter {
            it.type.trim().lowercase() == "post-credits" && it.hasValidSeekTimes() &&
                it.startTime >= endTime &&
                (durationMs <= 0L || it.startTime < durationMs / 1000.0)
        }.minByOrNull { it.startTime }
    } else null
    if (canHavePostCredits && intervals.any {
            it.type == "preview" && it.startTime >= endTime && it.startTime < (scene?.startTime ?: Double.MAX_VALUE)
        }
    ) return InternalSkipAction((endTime * 1000.0).toLong(), skipsToPostCredits = false)
    val hasPostCreditsTail = canHavePostCredits && hasValidSeekTimes() && durationMs > 0L &&
        durationMs - (endTime * 1000.0).toLong() > POST_CREDITS_GAP_MS
    return InternalSkipAction(
        targetMs = ((scene?.startTime ?: endTime) * 1000.0).toLong(),
        skipsToPostCredits = scene != null || hasPostCreditsTail,
    )
}

private const val POST_CREDITS_GAP_MS = 5_000L

private fun SkipInterval.hasValidSeekTimes(): Boolean =
    startTime.isFinite() && endTime.isFinite() && startTime >= 0 && endTime > startTime &&
        endTime * 1000.0 < Long.MAX_VALUE.toDouble()

/** Different providers can place the credits end past a preview or a story scene. */
internal fun List<SkipInterval>.protectSceneBoundaries(): List<SkipInterval> = mapNotNull { segment ->
    val category = segmentCategory(segment.type)
    val boundary = asSequence().filter { other ->
        if (other.endTime <= segment.startTime) return@filter false
        when (category) {
            "ending", "movie-credits" -> other.type == "preview" || other.type == "post-credits"
            "preview" -> other.type == "post-credits"
            "recap" -> other.startTime >= segment.startTime && segmentCategory(other.type) == "opening"
            "opening" -> other.startTime > segment.startTime && other.type == "recap"
            else -> false
        }
    }.minOfOrNull { it.startTime } ?: return@mapNotNull segment
    if (boundary <= segment.startTime) null else segment.copy(endTime = minOf(segment.endTime, boundary))
}
