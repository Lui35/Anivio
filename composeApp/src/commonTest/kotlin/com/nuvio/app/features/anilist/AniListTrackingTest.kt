package com.nuvio.app.features.anilist

import com.nuvio.app.features.details.components.formatEpisodeResumeProgress
import com.nuvio.app.features.player.hasReachedEpisodeEndingOrThreshold
import com.nuvio.app.features.player.skip.SkipInterval
import com.nuvio.app.features.tracking.buildTrackingMediaReference
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.WatchProgressUiState
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AniListTrackingTest {
    @Test
    fun implicitAuthorizeUrlOmitsRedirectUriAndState() {
        assertEquals(
            "https://anilist.co/api/v2/oauth/authorize?client_id=12345&response_type=token",
            buildAniListAuthorizeUrl("12345"),
        )
    }

    @Test
    fun validatesRedirectAndOptionalStateBeforeAcceptingFragmentToken() {
        val token = "sample.oauth.token_000"
        val implicitUrl = "$ANILIST_REDIRECT_URI#access_token=$token&token_type=Bearer&expires_in=31536000"
        val implicitCallback = assertNotNull(parseAniListCallback(implicitUrl))
        assertEquals(token, implicitCallback.token)
        assertEquals(31_536_000L, implicitCallback.expiresIn)
        assertNull(parseAniListCallback("$ANILIST_REDIRECT_URI#error=access_denied"))

        val urlWithState = "$ANILIST_REDIRECT_URI#access_token=$token&state=expected&expires_in=3600"
        val callback = assertNotNull(parseAniListCallback(urlWithState, "expected"))
        assertEquals(token, callback.token)
        assertEquals(3_600L, callback.expiresIn)
        assertNull(parseAniListCallback(urlWithState, "other"))
        assertNull(parseAniListCallback("$urlWithState&state=expected", "expected"))
        assertNull(parseAniListCallback(urlWithState.replace("/anilist", "/other"), "expected"))
        assertNull(parseAniListCallback(urlWithState.replace('#', '?'), "expected"))
    }

    @Test
    fun parsesManualPinUrlCallbackUrlAndRawAccessToken() {
        val token = "sample.oauth.token_000"
        val pinCallback = "$ANILIST_PIN_REDIRECT_URI#access_token=$token&token_type=Bearer&expires_in=31536000"
        val directCallback = "$ANILIST_REDIRECT_URI#access_token=$token&token_type=Bearer&expires_in=3600"

        assertEquals(token, assertNotNull(parseAniListManualInput(pinCallback)).token)
        assertEquals(token, assertNotNull(parseAniListManualInput(directCallback)).token)
        assertEquals(3600L, parseAniListManualInput(directCallback)?.expiresIn)
        assertEquals(token, assertNotNull(parseAniListManualInput("  $token  ")).token)
        assertNull(parseAniListManualInput("$ANILIST_PIN_REDIRECT_URI#error=invalid_client"))
        assertNull(parseAniListManualInput("{\"error\":\"invalid_client\"}"))
        assertNull(parseAniListManualInput("short"))
    }

    @Test
    fun usesAbsoluteAddonNumberAndRejectsAmbiguousSeasonNumber() {
        val media = buildTrackingMediaReference(
            "series", "kitsu:11", "kitsu:11:101", seasonNumber = 2, episodeNumber = 1,
        )
        assertEquals(101, aniListEpisodeNumber(media))
        assertNull(aniListEpisodeNumber(media.copy(catalog = media.catalog?.copy(videoId = null))))
    }

    @Test
    fun progressCannotRegressWhenReplayingOrUnwatchingAnEarlierEpisode() {
        assertEquals(12, aniListProgressAfterWatch(12, 24, 4, watched = true))
        assertEquals(15, aniListProgressAfterWatch(12, 24, 15, watched = true))
        assertEquals(24, aniListProgressAfterWatch(12, 24, null, watched = true))
        assertEquals(11, aniListProgressAfterWatch(12, 24, 12, watched = false))
        assertNull(aniListProgressAfterWatch(12, 24, 3, watched = false))
        assertNull(aniListProgressAfterWatch(12, 24, 25, watched = true))
        assertEquals(9, aniListProgressAfterRemoval(12, setOf(10, 11, 12)))
        assertNull(aniListProgressAfterRemoval(12, setOf(3, 11, 12)))
    }

    @Test
    fun autoCompletesFinishedSeriesOnlyWhenTotalIsReachedAndSeriesNotOngoing() {
        assertEquals(
            AniListStatus.COMPLETED,
            resolveAniListWatchedStatus(
                currentStatus = AniListStatus.CURRENT,
                progress = 170,
                total = 170,
                watched = true,
                allowsAutoCompletion = true,
            ),
        )
        assertEquals(
            AniListStatus.CURRENT,
            resolveAniListWatchedStatus(
                currentStatus = AniListStatus.CURRENT,
                progress = 12,
                total = 12,
                watched = true,
                allowsAutoCompletion = false,
            ),
        )
        assertEquals(
            AniListStatus.CURRENT,
            resolveAniListWatchedStatus(
                currentStatus = AniListStatus.COMPLETED,
                progress = 169,
                total = 170,
                watched = false,
                allowsAutoCompletion = true,
            ),
        )
    }

    @Test
    fun relatedAnimeSortChronologicallyThenCanonically() {
        val sequel = AniListRelatedMedia(
            relationType = "SEQUEL",
            media = AniListMedia(id = 195604, format = "TV", seasonYear = 2026, season = "FALL"),
        )
        val movie = AniListRelatedMedia(
            relationType = "SIDE_STORY",
            media = AniListMedia(id = 131680, format = "MOVIE", seasonYear = 2023, season = "SPRING"),
        )
        val spinoff = AniListRelatedMedia(
            relationType = "SPIN_OFF",
            media = AniListMedia(id = 110318, format = "ONA", seasonYear = 2019, season = "SUMMER"),
        )
        val special = AniListRelatedMedia(
            relationType = "ALTERNATIVE",
            media = AniListMedia(id = 87528, format = "SPECIAL", seasonYear = 2016, season = "FALL"),
        )

        val sorted = listOf(sequel, movie, spinoff, special).sortedWith(aniListRelatedMediaComparator)
        assertEquals(listOf(87528, 110318, 131680, 195604), sorted.map { it.media.id })
        assertTrue(sequel.isMainStory)
        assertFalse(movie.isMainStory)
        assertFalse(spinoff.isMainStory)
        assertEquals("Sequel", formatAniListRelationLabel("SEQUEL", "TV"))
        assertEquals("Side Story · Movie", formatAniListRelationLabel("SIDE_STORY", "MOVIE"))
    }

    @Test
    fun endingSkipSegmentCompletesEpisodeBeforeFinalFrame() {
        val outro = listOf(
            SkipInterval(
                startTime = 1_230.0,
                endTime = 1_320.0,
                type = "ed",
                provider = "aniskip",
            ),
        )
        // Before outro start and below 85% -> not yet completed
        assertFalse(
            hasReachedEpisodeEndingOrThreshold(
                positionMs = 1_200_000L,
                durationMs = 1_440_000L,
                isEnded = false,
                skipIntervals = outro,
            ),
        )
        // Inside outro ending music (~85.5% or outro interval) -> auto-complete
        assertTrue(
            hasReachedEpisodeEndingOrThreshold(
                positionMs = 1_231_000L,
                durationMs = 1_440_000L,
                isEnded = false,
                skipIntervals = outro,
            ),
        )
    }

    @Test
    fun formatsEpisodeResumeProgressForPartialWatchState() {
        val partial = WatchProgressEntry(
            contentType = "series",
            parentMetaId = "anilist:97940",
            parentMetaType = "series",
            videoId = "kitsu:13209:1",
            title = "Black Clover",
            seasonNumber = 1,
            episodeNumber = 1,
            lastPositionMs = 240_000L,
            durationMs = 1_440_000L,
            lastUpdatedEpochMs = 1_000L,
            isCompleted = false,
        )
        assertEquals("4:00 / 24:00 · 20m left", formatEpisodeResumeProgress(partial))
        assertNull(formatEpisodeResumeProgress(partial.copy(isCompleted = true)))

        val map = WatchProgressUiState(entries = listOf(partial)).byVideoIdForContent(
            parentMetaId = "kitsu:13209",
            siblingIds = setOf("anilist:97940"),
        )
        assertEquals(partial, map[buildPlaybackVideoId("kitsu:13209", 1, 1, "kitsu:13209:1")])
    }
}
