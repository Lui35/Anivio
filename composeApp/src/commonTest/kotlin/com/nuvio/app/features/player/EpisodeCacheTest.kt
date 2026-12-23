package com.nuvio.app.features.player

import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.AnimeEpisodeClassification
import com.nuvio.app.features.player.skip.SkipInterval
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class EpisodeCacheTest {
    @Test fun expiryAndCollision() {
        val entry = EpisodeCacheEntry("series:1:A", 100, "episode")
        assertTrue(entry.validFor(entry.key, 110, 10))
        assertFalse(entry.validFor(entry.key, 111, 10))
        assertFalse(entry.validFor(entry.key, 99, 10))
        assertFalse(entry.validFor("series:2:A", 110, 10))
    }

    @Test fun concreteCutsMustMatch() {
        val markers = EpisodeMarkers(1400, listOf(SkipInterval(0.0, 90.0, "op", "test")))
        assertTrue(markers.matches(1401))
        assertFalse(markers.matches(1550))
        assertTrue(markers.copy(duration = 0).matches(1400))
    }

    @Test fun diskRoundTrip() = runTest {
        val key = "series:test:cache"
        val episodes = listOf(MetaVideo(id = "test:1", title = "Pilot", episode = 1, thumbnail = "private"))
        EpisodeCache.write(key, episodes)
        assertEquals(episodes.map { it.copy(thumbnail = null) }, EpisodeCache.read<List<MetaVideo>>(key))
        val statuses = mapOf(1 to AnimeEpisodeClassification(true, false))
        EpisodeCache.write("filler:test", statuses)
        assertEquals(statuses, EpisodeCache.read<Map<Int, AnimeEpisodeClassification>>("filler:test"))
        val markers = EpisodeMarkers(1200, listOf(SkipInterval(15.0, 60.0, "intro", "test")))
        EpisodeCache.write("markers:test", markers)
        assertEquals(markers, EpisodeCache.read<EpisodeMarkers>("markers:test"))
    }
}
