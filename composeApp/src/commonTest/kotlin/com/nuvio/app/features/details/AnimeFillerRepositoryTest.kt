package com.nuvio.app.features.details

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnimeFillerRepositoryTest {
    @Test
    fun parsesArmMalIdsIgnoringNullAndDuplicates() {
        val response = Json.parseToJsonElement(
            """[{"myanimelist":20},{"myanimelist":null},{"other":1},{"myanimelist":20},{"myanimelist":7367},{"myanimelist":0}]""",
        ).jsonArray

        assertEquals(listOf(20, 7367), parseArmMalIds(response))
    }

    @Test
    fun parsesAniZipSeasonEpisodeMappingsAndSkipsSpecials() {
        val response = Json.parseToJsonElement(
            """
            {
              "episodes": {
                "1": {"seasonNumber": 1, "episodeNumber": 1, "episode": "1"},
                "97": {"seasonNumber": 3, "episodeNumber": 14, "absoluteEpisodeNumber": 97, "episode": "97"},
                "218": {"seasonNumber": 5, "episodeNumber": 39, "episode": "218"},
                "S1": {"seasonNumber": 0, "episodeNumber": 1, "episode": "S1"},
                "bad": {"seasonNumber": null, "episodeNumber": 2}
              }
            }
            """.trimIndent(),
        ).jsonObject

        assertEquals(97, parseAniZipEpisodeMapping(response, season = 3, episode = 14))
        assertEquals(97, parseAniZipEpisodeMapping(response, season = 1, episode = 97))
        assertEquals(218, parseAniZipEpisodeMapping(response, season = 5, episode = 39))
        assertNull(parseAniZipEpisodeMapping(response, season = 9, episode = 1))
        assertNull(parseAniZipEpisodeMapping(response, season = 0, episode = 1))
    }

    @Test
    fun retriesEmptyPagesAndStopsOnSuccess() = runTest {
        val page = mapOf(101 to AnimeEpisodeClassification(filler = true, recap = false))
        var calls = 0
        val result = retryFillerLookup { if (++calls == 1) emptyMap() else page }
        assertEquals(page, result)
        assertEquals(2, calls)
    }

    @Test
    fun stopsRetryingUnavailablePages() = runTest {
        var calls = 0
        val result = retryFillerLookup {
            calls++
            emptyMap()
        }
        assertEquals(emptyMap(), result)
        assertEquals(3, calls)
    }

    @Test
    fun keepsBothConfirmedStatusesAndLeavesMissingFlagsUnknown() {
        val response = Json.parseToJsonElement(
            """{"data":[{"number":1,"filler":false},{"number":29,"filler":false,"recap":true},{"number":97,"filler":true},{"number":98},{"number":99,"filler":null}]}""",
        ).jsonObject

        assertEquals(mapOf(1 to false, 29 to true, 97 to true), parseEpisodeFillerStatuses(response, includeRecap = true))
        assertEquals(mapOf(1 to false, 29 to false, 97 to true), parseEpisodeFillerStatuses(response, includeRecap = false))
    }

    @Test
    fun usesTheAbsoluteAniListEpisodeIdForPagination() {
        val episode = MetaVideo(id = "anilist:20:101", title = "Episode 101", season = 2, episode = 1)

        assertEquals(101, episode.animeEpisodeNumber("anilist:20"))
        assertEquals(2, animeEpisodePage(101))
        assertEquals(1, animeEpisodePage(100))
        assertNull(episode.animeEpisodeNumber("anilist:21"))
    }
}
