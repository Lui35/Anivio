package com.nuvio.app.features.player.skip

import com.nuvio.app.features.player.awaitNextEpisodeCountdown
import com.nuvio.app.features.player.mergeSkipIntervals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SegmentPlaybackTest {
    @Test
    fun skipDbAcceptsAdjustedTimesAndIgnoresMissingAndUnreliableSegments() {
        val data = Json { ignoreUnknownKeys = true }.decodeFromString<SkipDbResponse>(
            """{"segments":{
                "intro":{"start_ms":23750,"end_ms":113750,"match":"shifted","adjusted":true},
                "recap":{"start_ms":0,"end_ms":0},
                "outro":{"start_ms":300,"end_ms":600,"match":"out-of-range"},
                "preview":null
            }}""",
        )
        assertEquals(listOf(SkipInterval(23.75, 113.75, "intro", "skipdb")), data.intervals(false))
    }

    @Test
    fun manualSeekIntoIntroLeavesManualActionAndProtectsAgainstAutoSkip() {
        val intro = SkipInterval(60.0, 150.0, "op", "aniskip")
        val intervals = listOf(intro)
        assertEquals(intervals, intervals.intervalsAtSeekPositions(0L, 90_000L))
        assertEquals(150_000L, intro.internalSkipAction(intervals, 1_440_000L)?.targetMs)
        assertTrue(intervals.intervalsAtSeekPositions(0L, 150_000L).isEmpty())
    }

    @Test
    fun chaptersKeepTimingAndMixedWarningsSurviveMerging() {
        val recap = SkipInterval(0.0, 61.0, "recap", "introdb")
        val api = SkipIntroRepository.mergeByPriority(
            listOf(recap, SkipInterval(61.0, 151.0, "intro", "skipdb")),
            listOf(SkipInterval(60.0, 150.0, "mixed-op", "aniskip")),
        )
        val chapter = SkipInterval(58.0, 148.0, "intro", "chapters")
        val intervals = mergeSkipIntervals(api, listOf(chapter))
        assertEquals(58.0, intervals.single { it.type == "recap" }.endTime)
        val opening = intervals.single { it.type == "mixed-op" }
        assertEquals(58.0, opening.startTime)
        assertFalse(opening.shouldAutoSkip(setOf(AutoSkipSegmentType.INTRO)))
        assertTrue(opening.shouldAutoSkip(setOf(AutoSkipSegmentType.MIXED_INTRO)))
    }

    @Test
    fun distinctMixedOpeningDoesNotHideRecapOrRegularOpening() {
        val intervals = SkipIntroRepository.mergeByPriority(listOf(
            SkipInterval(310.571, 400.571, "op", "aniskip"),
            SkipInterval(132.773, 201.296, "recap", "aniskip"),
            SkipInterval(0.0, 134.0, "mixed-op", "aniskip"),
        ))
        assertEquals(3, intervals.size)
        assertEquals(132.773, intervals.single { it.type == "mixed-op" }.endTime)
        assertEquals(310.571, intervals.single { it.type == "op" }.startTime)
    }

    @Test
    fun overlappingEndingStopsAtPreviewAndProtectsStory() {
        val intervals = listOf(
            SkipInterval(1300.0, 1440.0, "ed", "aniskip"),
            SkipInterval(1380.0, 1410.0, "preview", "skipdb"),
            SkipInterval(1400.0, 1440.0, "post-credits", "introdb"),
        ).protectSceneBoundaries()
        assertEquals(1380000L, intervals[0].internalSkipAction(intervals)?.targetMs)
        assertEquals(1400000L, intervals[1].internalSkipAction(intervals)?.targetMs)
        assertNull(intervals[2].internalSkipAction(intervals))
        assertFalse(PlayerNextEpisodeRules.shouldAutoPlayNextEpisode(
            1430000L, 1440000L, intervals, NextEpisodeThresholdMode.PERCENTAGE, 97f, 1f,
        ))
    }

    @Test
    fun manualTapSkipsCountdownAndCanTakeOverAutoplay() = runTest {
        val signal = CompletableDeferred<Unit>()
        val ticks = mutableListOf<Int>()
        launch { delay(100); signal.complete(Unit) }
        awaitNextEpisodeCountdown(signal) { ticks += it }
        assertEquals(listOf(3), ticks)
        awaitNextEpisodeCountdown(signal) { error("Manual play should never count down") }
        ticks.clear()
        awaitNextEpisodeCountdown(CompletableDeferred()) { ticks += it }
        assertEquals(listOf(3, 2, 1), ticks)
    }
}
