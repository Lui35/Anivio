package com.nuvio.app.features.watchprogress

import com.nuvio.app.features.tracking.WatchProgressSource

internal fun projectWatchProgressSourceEntries(
    source: WatchProgressSource,
    nuvioEntries: Collection<WatchProgressEntry>,
    providerEntries: Collection<WatchProgressEntry>,
    siblings: Map<String, Set<String>> = emptyMap(),
): List<WatchProgressEntry> = when {
    source.providerId == null -> nuvioEntries.toList()
    // AniList only tracks integer completed episode counts, so partial playback timestamps
    // stay local and must remain merged with AniList's completed projection.
    source == WatchProgressSource.ANILIST -> {
        val providerByContent = providerEntries.groupBy { it.parentMetaId }
        val partialLocalEntries = nuvioEntries.filter { local ->
            if (!local.shouldTreatAsInProgressForContinueWatching()) return@filter false
            val matchingProviderEntries = buildList {
                addAll(providerByContent[local.parentMetaId].orEmpty())
                siblings[local.parentMetaId].orEmpty().forEach { siblingId ->
                    addAll(providerByContent[siblingId].orEmpty())
                }
            }
            val completedEpisode = matchingProviderEntries.maxOfOrNull { it.episodeNumber ?: 0 } ?: 0
            val remoteUpdatedAt = matchingProviderEntries.maxOfOrNull { it.lastUpdatedEpochMs } ?: 0L
            val episodeNumber = local.episodeNumber ?: 0
            val supersededByNewerCompletion = completedEpisode > 0 &&
                (local.contentType != "series" || episodeNumber in 1..completedEpisode) &&
                remoteUpdatedAt > local.lastUpdatedEpochMs
            !supersededByNewerCompletion
        }
        (providerEntries + partialLocalEntries)
            .newestByProgressKey()
            .values
            .toList()
    }
    else -> providerEntries.toList()
}
