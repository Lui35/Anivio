package com.nuvio.app.features.details

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AnimeFillerRepositoryTest {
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
