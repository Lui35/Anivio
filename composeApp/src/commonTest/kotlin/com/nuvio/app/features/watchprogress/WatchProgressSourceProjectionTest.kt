package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.tracking.WatchProgressSource
import kotlin.test.Test
import kotlin.test.assertEquals

class WatchProgressSourceProjectionTest {
    @Test
    fun `remote source excludes every Nuvio progress entry`() {
        val nuvioEntries = listOf(
            entry(parentMetaId = "shared", updatedAt = 200L),
            entry(parentMetaId = "nuvio-only", updatedAt = 300L),
        )
        val providerEntries = listOf(
            entry(parentMetaId = "shared", updatedAt = 100L),
        )

        listOf(WatchProgressSource.TRAKT, WatchProgressSource.SIMKL).forEach { source ->
            val projected = projectWatchProgressSourceEntries(
                source = source,
                nuvioEntries = nuvioEntries,
                providerEntries = providerEntries,
            )

            assertEquals(providerEntries, projected)
        }
    }

    @Test
    fun `AniList source preserves local in-progress resume timestamps alongside remote completed counts`() {
        val partialEpisodeTwo = entry(parentMetaId = "anilist:97940", updatedAt = 500L)
            .copy(
                videoId = "kitsu:13209:2",
                episodeNumber = 2,
                lastPositionMs = 240_000L,
                durationMs = 1_440_000L,
                isCompleted = false,
            )
        val staleEpisodeOne = entry(parentMetaId = "anilist:97940", updatedAt = 100L)
            .copy(
                episodeNumber = 1,
                lastPositionMs = 120_000L,
                durationMs = 1_440_000L,
                isCompleted = false,
            )
        val completedLocal = entry(parentMetaId = "other", updatedAt = 400L)
            .copy(lastPositionMs = 1_440_000L, durationMs = 1_440_000L, isCompleted = true)
        val remoteCompleted = entry(parentMetaId = "anilist:97940", updatedAt = 300L)
            .copy(
                episodeNumber = 1,
                lastPositionMs = 0L,
                durationMs = 0L,
                isCompleted = true,
            )

        val projected = projectWatchProgressSourceEntries(
            source = WatchProgressSource.ANILIST,
            nuvioEntries = listOf(partialEpisodeTwo, staleEpisodeOne, completedLocal),
            providerEntries = listOf(remoteCompleted),
        )

        assertEquals(setOf(remoteCompleted, partialEpisodeTwo), projected.toSet())
    }

    @Test
    fun `Nuvio source excludes every provider progress entry`() {
        val nuvioEntries = listOf(entry(parentMetaId = "nuvio"))
        val providerEntries = listOf(entry(parentMetaId = "provider"))

        val projected = projectWatchProgressSourceEntries(
            source = WatchProgressSource.NUVIO_SYNC,
            nuvioEntries = nuvioEntries,
            providerEntries = providerEntries,
        )

        assertEquals(nuvioEntries, projected)
    }

    private fun entry(
        parentMetaId: String,
        updatedAt: Long = 1L,
    ): WatchProgressEntry = WatchProgressEntry(
        contentType = "series",
        parentMetaId = parentMetaId,
        parentMetaType = "series",
        videoId = "$parentMetaId:1:1",
        title = parentMetaId,
        seasonNumber = 1,
        episodeNumber = 1,
        lastPositionMs = 10L,
        durationMs = 100L,
        lastUpdatedEpochMs = updatedAt,
    )
}
