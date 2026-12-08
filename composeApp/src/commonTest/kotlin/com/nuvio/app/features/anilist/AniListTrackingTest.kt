package com.nuvio.app.features.anilist

import com.nuvio.app.features.tracking.buildTrackingMediaReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AniListTrackingTest {
    @Test
    fun validatesRedirectAndStateBeforeAcceptingFragmentToken() {
        val token = "sample.oauth.token_000"
        val url = "$ANILIST_REDIRECT_URI#access_token=$token&state=expected&expires_in=3600"

        val callback = assertNotNull(parseAniListCallback(url, "expected"))
        assertEquals(token, callback.token)
        assertEquals(3_600L, callback.expiresIn)
        assertNull(parseAniListCallback(url, "other"))
        assertNull(parseAniListCallback("$url&state=expected", "expected"))
        assertNull(parseAniListCallback(url.replace("/anilist", "/other"), "expected"))
        assertNull(parseAniListCallback(url.replace('#', '?'), "expected"))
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
}
