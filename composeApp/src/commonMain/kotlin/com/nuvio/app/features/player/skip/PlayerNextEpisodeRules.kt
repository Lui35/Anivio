package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration

data class NextEpisodeResolution(
    val primary: MetaVideo?,
    val alternate: MetaVideo? = null,
    val primaryIsFiller: Boolean = false,
    val alternateIsFiller: Boolean = false,
    val skippedFillerCount: Int = 0,
)

object PlayerNextEpisodeRules {

    fun sortedSeriesEpisodes(videos: List<MetaVideo>): List<MetaVideo> =
        videos
            .filter { it.season != null && it.episode != null }
            .sortedWith(
                compareBy<MetaVideo> { it.season ?: Int.MAX_VALUE }
                    .thenBy { it.episode ?: Int.MAX_VALUE }
            )

    fun resolveNextEpisode(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
    ): MetaVideo? {
        if (currentSeason == null || currentEpisode == null) return null
        val sortedEpisodes = sortedSeriesEpisodes(videos)
        val currentIndex = sortedEpisodes.indexOfFirst {
            it.season == currentSeason && it.episode == currentEpisode
        }
        if (currentIndex < 0) return null
        return sortedEpisodes.getOrNull(currentIndex + 1)
    }

    internal fun isAvailableSkipTarget(video: MetaVideo): Boolean =
        video.available && hasEpisodeAired(video.released)

    fun resolveNextEpisodeWithFiller(
        videos: List<MetaVideo>,
        currentSeason: Int?,
        currentEpisode: Int?,
        mode: NextEpisodeFillerMode,
        isFiller: (MetaVideo) -> Boolean,
    ): NextEpisodeResolution {
        if (currentSeason == null || currentEpisode == null) return NextEpisodeResolution(primary = null)
        val sortedEpisodes = sortedSeriesEpisodes(videos)
        val currentIndex = sortedEpisodes.indexOfFirst {
            it.season == currentSeason && it.episode == currentEpisode
        }
        if (currentIndex < 0) return NextEpisodeResolution(primary = null)
        val immediateNext = sortedEpisodes.getOrNull(currentIndex + 1)
            ?: return NextEpisodeResolution(primary = null)

        if (mode == NextEpisodeFillerMode.OFF) {
            return NextEpisodeResolution(primary = immediateNext)
        }

        val immediateIsFiller = isFiller(immediateNext)
        if (!immediateIsFiller) {
            return NextEpisodeResolution(primary = immediateNext)
        }

        var fillerCount = 1
        var firstCanon: MetaVideo? = null
        for (idx in (currentIndex + 2) until sortedEpisodes.size) {
            val candidate = sortedEpisodes[idx]
            if (!isAvailableSkipTarget(candidate)) continue
            if (isFiller(candidate)) {
                fillerCount++
            } else {
                firstCanon = candidate
                break
            }
        }

        if (firstCanon == null) {
            return NextEpisodeResolution(
                primary = immediateNext,
                primaryIsFiller = true,
            )
        }

        return when (mode) {
            NextEpisodeFillerMode.SKIP_ON_TAP -> NextEpisodeResolution(
                primary = firstCanon,
                alternate = immediateNext,
                primaryIsFiller = false,
                alternateIsFiller = true,
                skippedFillerCount = fillerCount,
            )
            NextEpisodeFillerMode.PLAY_ON_TAP -> NextEpisodeResolution(
                primary = immediateNext,
                alternate = firstCanon,
                primaryIsFiller = true,
                alternateIsFiller = false,
                skippedFillerCount = fillerCount,
            )
            NextEpisodeFillerMode.OFF -> NextEpisodeResolution(primary = immediateNext)
        }
    }

    fun isInsideOutroSegment(
        positionMs: Long,
        skipIntervals: List<SkipInterval>,
    ): Boolean {
        if (positionMs < 0L) return false
        val positionSec = positionMs / 1_000.0
        return skipIntervals.any { interval ->
            interval.type.trim().lowercase() in OUTRO_SEGMENT_TYPES &&
                interval.startTime.isFinite() &&
                interval.startTime >= 0.0 &&
                positionSec >= interval.startTime &&
                (!interval.endTime.isFinite() || interval.endTime > interval.startTime && positionSec < interval.endTime)
        }
    }

    fun shouldShowNextEpisodeCard(
        positionMs: Long,
        durationMs: Long,
        skipIntervals: List<SkipInterval>,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
        showAtOutro: Boolean = true,
    ): Boolean {
        if (isShortPlaceholderDuration(durationMs)) return false
        if (showAtOutro && durationMs > 0L && isInsideOutroSegment(positionMs, skipIntervals)) {
            return true
        }
        return shouldAutoPlayNextEpisode(
            positionMs = positionMs,
            durationMs = durationMs,
            skipIntervals = skipIntervals,
            thresholdMode = thresholdMode,
            thresholdPercent = thresholdPercent,
            thresholdMinutesBeforeEnd = thresholdMinutesBeforeEnd,
        )
    }

    fun shouldAutoPlayNextEpisode(
        positionMs: Long,
        durationMs: Long,
        skipIntervals: List<SkipInterval>,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
    ): Boolean {
        if (isShortPlaceholderDuration(durationMs)) return false
        // A mixed ending or a marked scene can contain dialogue even at the autoplay threshold.
        if (skipIntervals.any {
                (it.type == "mixed-ed" || it.type == "post-credits") &&
                    it.endTime > it.startTime && positionMs < it.endTime * 1000.0
            }
        ) return false
        val outroSegments = skipIntervals.filter { it.type.trim().lowercase() in OUTRO_SEGMENT_TYPES }

        if (outroSegments.isNotEmpty()) {
            if (durationMs <= 0L) return false

            // Use the same post-credits detection as the skip button so auto-play
            // never cuts off a post-credits scene.
            val latestOutro = outroSegments.maxByOrNull { it.endTime }
            val postCreditsScene = latestOutro?.findFollowingPostCreditsScene(skipIntervals, durationMs)

            if (postCreditsScene != null) {
                val sceneEndMs = (postCreditsScene.endTime * 1_000.0).toLong()
                    .coerceAtMost(durationMs)
                val userTriggerMs = userThresholdPositionMs(
                    durationMs, thresholdMode, thresholdPercent, thresholdMinutesBeforeEnd
                )
                val isHeuristic = postCreditsScene.provider == "heuristic"
                val sceneDurationMs = sceneEndMs - (postCreditsScene.startTime * 1_000.0).toLong()
                val userThresholdFromEndMs = durationMs - userTriggerMs
                return if (isHeuristic && sceneDurationMs < userThresholdFromEndMs) {
                    false
                } else if (isHeuristic) {
                    positionMs >= userTriggerMs
                } else {
                    positionMs >= maxOf(sceneEndMs, userTriggerMs)
                }
            }

            val latestOutroEndMs = (outroSegments.maxOf { it.endTime } * 1_000.0).toLong()
            val postOutroGapMs = durationMs - latestOutroEndMs

            // Calculate the user's configured threshold as milliseconds from end.
            val userThresholdMs = when (thresholdMode) {
                NextEpisodeThresholdMode.PERCENTAGE -> {
                    val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                    ((1.0 - clampedPercent / 100.0) * durationMs).toLong()
                }
                NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                    val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                    (clampedMinutes * 60_000f).toLong()
                }
            }

            return if (postOutroGapMs > userThresholdMs) {
                when (thresholdMode) {
                    NextEpisodeThresholdMode.PERCENTAGE -> {
                        val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                        (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
                    }
                    NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                        val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                        val remainingMs = durationMs - positionMs
                        remainingMs <= (clampedMinutes * 60_000f).toLong()
                    }
                }
            } else {
                // Outro ends close to the file end — fire at earliest outro start.
                positionMs / 1_000.0 >= outroSegments.minOf { it.startTime }
            }
        }

        // Fallback to the settings threshold when no outro data exists.
        if (durationMs <= 0L) return false
        return when (thresholdMode) {
            NextEpisodeThresholdMode.PERCENTAGE -> {
                val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
                (positionMs.toDouble() / durationMs.toDouble()) >= (clampedPercent / 100.0)
            }
            NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
                val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
                val remainingMs = durationMs - positionMs
                remainingMs <= (clampedMinutes * 60_000f).toLong()
            }
        }
    }

    fun postCreditsSkipStartMs(
        skipIntervals: List<SkipInterval>,
        durationMs: Long,
    ): Long? =
        skipIntervals
            .filter {
                it.startTime.isFinite() &&
                    it.internalSkipAction(skipIntervals, durationMs)?.skipsToPostCredits == true
            }
            .minOfOrNull { (it.startTime * 1_000.0).toLong() }

    fun hasEpisodeAired(raw: String?): Boolean {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return true
        val dateStr = when {
            value.length >= 10 -> value.substring(0, 10)
            else -> return true
        }
        // Parse YYYY-MM-DD
        val parts = dateStr.split("-")
        if (parts.size != 3) return true
        val year = parts[0].toIntOrNull() ?: return true
        val month = parts[1].toIntOrNull() ?: return true
        val day = parts[2].toIntOrNull() ?: return true

        val today = currentDateComponents()
        return compareDate(year, month, day, today.year, today.month, today.day) <= 0
    }

    private fun compareDate(
        y1: Int, m1: Int, d1: Int,
        y2: Int, m2: Int, d2: Int,
    ): Int {
        if (y1 != y2) return y1.compareTo(y2)
        if (m1 != m2) return m1.compareTo(m2)
        return d1.compareTo(d2)
    }

    val OUTRO_SEGMENT_TYPES = setOf("outro", "ed", "mixed-ed", "credits", "ending")

    private const val POST_CREDITS_GAP_MS = 5_000L

    private fun SkipInterval.findFollowingPostCreditsScene(
        intervals: List<SkipInterval>,
        durationMs: Long,
    ): SkipInterval? {
        if (type.trim().lowercase() !in OUTRO_SEGMENT_TYPES) return null
        val explicit = intervals.filter {
            it.type.trim().lowercase() == "post-credits" &&
                it.startTime.isFinite() && it.endTime.isFinite() &&
                it.startTime >= endTime && it.endTime > it.startTime &&
                (durationMs <= 0L || it.startTime * 1000.0 < durationMs)
        }.minByOrNull { it.startTime }
        if (explicit != null) return explicit
        if (durationMs > 0L) {
            val creditsEndMs = (endTime * 1000.0).toLong()
            val gapMs = durationMs - creditsEndMs
            if (gapMs > POST_CREDITS_GAP_MS) {
                return SkipInterval(
                    startTime = endTime,
                    endTime = durationMs / 1000.0,
                    type = "post-credits",
                    provider = "heuristic",
                )
            }
        }
        return null
    }

    private fun userThresholdPositionMs(
        durationMs: Long,
        thresholdMode: NextEpisodeThresholdMode,
        thresholdPercent: Float,
        thresholdMinutesBeforeEnd: Float,
    ): Long = when (thresholdMode) {
        NextEpisodeThresholdMode.PERCENTAGE -> {
            val clampedPercent = thresholdPercent.coerceIn(97f, 100f)
            kotlin.math.ceil(durationMs * (clampedPercent / 100.0)).toLong()
        }
        NextEpisodeThresholdMode.MINUTES_BEFORE_END -> {
            val clampedMinutes = thresholdMinutesBeforeEnd.coerceIn(0f, 3.5f)
            durationMs - (clampedMinutes * 60_000f).toLong()
        }
    }
}

internal expect fun currentDateComponents(): DateComponents

data class DateComponents(val year: Int, val month: Int, val day: Int)
