package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.AnimeEpisodeClassification
import com.nuvio.app.features.details.classification
import com.nuvio.app.features.details.needsClassification
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerNextEpisodeRulesTest {
    private fun outro(startSec: Double, endSec: Double) =
        SkipInterval(startTime = startSec, endTime = endSec, type = "outro", provider = "introdb")

    private fun episode(number: Int, filler: Boolean? = null) = MetaVideo(
        id = "mal:1:$number",
        title = "Episode $number",
        season = 1,
        episode = number,
        filler = filler,
    )

    @Test
    fun recapFollowedByFillerSkipsToFirstAvailableEpisodeAndKeepsRecapForHold() {
        val recap = episode(66, filler = false)
        val lookup = AnimeEpisodeClassification(filler = false, recap = true)
        assertTrue(recap.needsClassification(includeRecap = true))
        assertFalse(recap.needsClassification(includeRecap = false))
        val videos = listOf(
            episode(65), recap, episode(67, filler = true), episode(68).copy(recap = true),
            episode(69).copy(available = false), episode(70, filler = false),
        )
        fun resolve(includeRecap: Boolean) = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
            videos, 1, 65, NextEpisodeFillerMode.SKIP_ON_TAP,
        ) { video ->
            video.classification(if (video == recap) lookup else null).isFiller(includeRecap) == true
        }
        val result = resolve(true)
        assertEquals(70, result.primary?.episode)
        assertEquals(66, result.alternate?.episode)
        assertEquals(3, result.skippedFillerCount)
        assertEquals(66, resolve(false).primary?.episode)
    }

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByAnExplicitScene() {
        val intervals = listOf(
            outro(startSec = 2_400.0, endSec = 2_520.0),
            SkipInterval(startTime = 2_525.0, endTime = 2_580.0, type = "post-credits", provider = "introdb"),
        )
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun postCreditsSkipStartsAtTheOutroFollowedByALongTail() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_520.0))
        assertEquals(2_400_000L, PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWhenTheOutroEndsAtTheFileEnd() {
        val intervals = listOf(outro(startSec = 2_400.0, endSec = 2_598.0))
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun noPostCreditsSkipWithoutCreditsIntervals() {
        val intervals = listOf(
            SkipInterval(startTime = 60.0, endTime = 150.0, type = "intro", provider = "introdb"),
        )
        assertNull(PlayerNextEpisodeRules.postCreditsSkipStartMs(intervals, 2_600_000L))
    }

    @Test
    fun nextEpisodeCardIsTimedWithOutroEvenWhenPreviewFollows() {
        // 24m episode: outro 21:30..23:00 (1290s..1380s), 60s preview afterwards (1440s total)
        val durationMs = 1_440_000L
        val intervals = listOf(SkipInterval(startTime = 1_290.0, endTime = 1_380.0, type = "ed", provider = "aniskip"))

        // Before outro: neither card nor autoplay
        assertFalse(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 1_280_000L,
                durationMs = durationMs,
                skipIntervals = intervals,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 2f,
                showAtOutro = true,
            ),
        )

        // Inside outro: card shows timed with outro, while autoplay waits for preview/threshold
        assertTrue(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 1_295_000L,
                durationMs = durationMs,
                skipIntervals = intervals,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 2f,
                showAtOutro = true,
            ),
        )
        assertFalse(
            PlayerNextEpisodeRules.shouldAutoPlayNextEpisode(
                positionMs = 1_295_000L,
                durationMs = durationMs,
                skipIntervals = intervals,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 2f,
            ),
        )

        // When showAtOutro is disabled, post-credits heuristic still suppresses card during outro
        assertFalse(
            PlayerNextEpisodeRules.shouldShowNextEpisodeCard(
                positionMs = 1_295_000L,
                durationMs = durationMs,
                skipIntervals = intervals,
                thresholdMode = NextEpisodeThresholdMode.PERCENTAGE,
                thresholdPercent = 99f,
                thresholdMinutesBeforeEnd = 2f,
                showAtOutro = false,
            ),
        )
    }

    @Test
    fun skipOnTapModeSkipsConsecutiveFillersAndOffersFirstFillerOnHold() {
        val videos = listOf(
            episode(54, filler = false),
            episode(55, filler = true),
            episode(56, filler = true),
            episode(57, filler = false),
        )

        val resolution = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 54,
            mode = NextEpisodeFillerMode.SKIP_ON_TAP,
            isFiller = { it.filler == true },
        )

        assertEquals(57, resolution.primary?.episode)
        assertFalse(resolution.primaryIsFiller)
        assertEquals(55, resolution.alternate?.episode)
        assertTrue(resolution.alternateIsFiller)
        assertEquals(2, resolution.skippedFillerCount)
    }

    @Test
    fun playOnTapModePlaysFillerAndOffersCanonOnHold() {
        val videos = listOf(
            episode(54, filler = false),
            episode(55, filler = true),
            episode(56, filler = true),
            episode(57, filler = false),
        )

        val resolution = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 54,
            mode = NextEpisodeFillerMode.PLAY_ON_TAP,
            isFiller = { it.filler == true },
        )

        assertEquals(55, resolution.primary?.episode)
        assertTrue(resolution.primaryIsFiller)
        assertEquals(57, resolution.alternate?.episode)
        assertFalse(resolution.alternateIsFiller)
        assertEquals(2, resolution.skippedFillerCount)
    }

    @Test
    fun offModeIgnoresFillers() {
        val videos = listOf(
            episode(54, filler = false),
            episode(55, filler = true),
            episode(56, filler = false),
        )

        val resolution = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 54,
            mode = NextEpisodeFillerMode.OFF,
            isFiller = { it.filler == true },
        )

        assertEquals(55, resolution.primary?.episode)
        assertNull(resolution.alternate)
        assertEquals(0, resolution.skippedFillerCount)
    }

    @Test
    fun allRemainingFillersFallsBackToImmediateNextWithoutAlternate() {
        val videos = listOf(
            episode(54, filler = false),
            episode(55, filler = true),
            episode(56, filler = true),
        )

        val resolution = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
            videos = videos,
            currentSeason = 1,
            currentEpisode = 54,
            mode = NextEpisodeFillerMode.SKIP_ON_TAP,
            isFiller = { it.filler == true },
        )

        assertEquals(55, resolution.primary?.episode)
        assertTrue(resolution.primaryIsFiller)
        assertNull(resolution.alternate)
    }
}
