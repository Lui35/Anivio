package com.nuvio.app.features.player.skip

import com.nuvio.app.features.details.MetaDetails
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.player.isMetaMatchingParent
import com.nuvio.app.resolveMetaVideoIdForLaunch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SkipEpisodeTargetTest {

    @Test
    fun parsesAnimeSourceIdsFromEpisodeAndShowIdentifiers() {
        assertEquals("anilist" to "16498", parseAnimeSourceId("anilist:16498:1:3"))
        assertEquals("kitsu" to "7442", parseAnimeSourceId("Kitsu:7442:3"))
        assertEquals("mal" to "16498", parseAnimeSourceId("mal:16498"))
        assertEquals("anidb" to "9541", parseAnimeSourceId("anidb:9541:12"))
        assertNull(parseAnimeSourceId("tt2560140:1:3"))
        assertNull(parseAnimeSourceId("anilist:"))
        assertNull(parseAnimeSourceId(null))
    }

    @Test
    fun resolvesAniListVideoIdAndSeasonlessAnimeTargets() {
        assertEquals(
            SkipEpisodeTarget.Anime(
                source = "anilist",
                id = "16498",
                episode = 3,
                imdbSeason = 1,
            ),
            parseSkipEpisodeTarget(
                videoId = "anilist:16498:1:3",
                parentMetaId = "anilist:16498",
                season = 1,
                episode = 3,
            ),
        )

        // Anime addons often omit season; anime skip lookup should still resolve.
        assertEquals(
            SkipEpisodeTarget.Anime(
                source = "kitsu",
                id = "7442",
                episode = 5,
                imdbSeason = null,
            ),
            parseSkipEpisodeTarget(
                videoId = "kitsu:7442:5",
                parentMetaId = "anilist:16498",
                season = null,
                episode = 5,
            ),
        )

        // Falls back to parentMetaId when videoId is not an anime/IMDb/TMDB id.
        assertEquals(
            SkipEpisodeTarget.Anime(
                source = "anilist",
                id = "16498",
                episode = 7,
                imdbSeason = 1,
            ),
            parseSkipEpisodeTarget(
                videoId = "custom:stream:7",
                parentMetaId = "anilist:16498",
                season = 1,
                episode = 7,
            ),
        )
    }

    @Test
    fun retainsParentAnimeFallbackForImdbAndTmdbTargets() {
        val imdbTarget = parseSkipEpisodeTarget(
            videoId = "tt2560140:1:3",
            parentMetaId = "anilist:16498",
            season = 1,
            episode = 3,
        )
        assertEquals(
            SkipEpisodeTarget.Imdb(
                imdbId = "tt2560140",
                season = 1,
                episode = 3,
                fallbackAnime = SkipEpisodeTarget.Anime("anilist", "16498", 3, 1),
            ),
            imdbTarget,
        )

        val tmdbTarget = parseSkipEpisodeTarget(
            videoId = "tmdb:1429:1:3",
            parentMetaId = "anilist:16498",
            season = 1,
            episode = 3,
        )
        assertEquals(
            SkipEpisodeTarget.Tmdb(
                tmdbId = 1429,
                season = 1,
                episode = 3,
                fallbackAnime = SkipEpisodeTarget.Anime("anilist", "16498", 3, 1),
            ),
            tmdbTarget,
        )
    }

    @Test
    fun resolvesSeasonlessAnimeVideoIdWhenAniListLaunchPassesSeasonOne() {
        val kitsuMeta = MetaDetails(
            id = "kitsu:7442",
            type = "anime",
            name = "Attack on Titan",
            videos = listOf(
                MetaVideo(id = "kitsu:7442:4", title = "Ep 4", season = null, episode = 4),
                MetaVideo(id = "kitsu:7442:5", title = "Ep 5", season = null, episode = 5),
            ),
        )

        assertEquals(
            "kitsu:7442:5",
            resolveMetaVideoIdForLaunch(meta = kitsuMeta, seasonNumber = 1, episodeNumber = 5),
        )
        assertNull(
            resolveMetaVideoIdForLaunch(meta = kitsuMeta, seasonNumber = 2, episodeNumber = 5),
        )
    }

    @Test
    fun matchesSeriesAndAnimeParentMetaTypes() {
        val animeMeta = MetaDetails(
            id = "anilist:16498",
            type = "anime",
            name = "Attack on Titan",
        )
        assertTrue(isMetaMatchingParent(animeMeta, "series", "anilist:16498"))
        assertFalse(isMetaMatchingParent(animeMeta, "series", "anilist:99999"))
        assertFalse(isMetaMatchingParent(animeMeta, "movie", "anilist:16498"))
    }
}
