package com.nuvio.app.features.anilist

import com.nuvio.app.features.library.LibraryItem
import com.nuvio.app.features.library.LibrarySection
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.*
import com.nuvio.app.features.watched.WatchedItem
import com.nuvio.app.features.watching.domain.WatchingContentRef
import com.nuvio.app.features.watching.domain.watchedKey
import com.nuvio.app.features.watchprogress.WatchProgressCompletionPercentThreshold
import com.nuvio.app.features.watchprogress.WatchProgressEntry
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

internal fun registerAniListTracking() { registration }

private val registration by lazy {
    TrackingProviderRegistry.register(AniListAuth)
    TrackingProviderRegistry.registerLibraryProvider(AniListLibraryProvider)
    TrackingProviderRegistry.registerProgressProvider(AniListProgressProvider)
    TrackingProviderRegistry.registerWatchedProvider(AniListWatchedProvider)
    TrackingProviderRegistry.registerScrobbler(AniListScrobbler)
}

private val providerId = TrackingProviderId.ANILIST
private val projectionChanges = combine(AniListSync.changes, AniListAuth.changes, AniListIds.changes) { _, _, _ -> Unit }
private val libraryTabs = AniListStatus.entries.map { status ->
    TrackingLibraryTab(
        key = status.key,
        title = when (status) {
            AniListStatus.CURRENT -> "Watching"
            AniListStatus.PLANNING -> "Plan to Watch"
            AniListStatus.COMPLETED -> "Completed"
            AniListStatus.DROPPED -> "Dropped"
            AniListStatus.PAUSED -> "Paused"
            AniListStatus.REPEATING -> "Rewatching"
        },
        providerId = providerId,
        kind = TrackingLibraryTabKind.STATUS,
        selectionGroup = "anilist:status",
        supportedContentTypes = setOf("anime", "series", "movie"),
    )
}

private fun AniListEntry.libraryItem() = LibraryItem(
    id = media.idKey,
    type = media.contentType,
    name = media.name,
    poster = media.coverImage?.large,
    banner = media.bannerImage,
    releaseInfo = media.seasonYear?.toString(),
    genres = listOf("Anime"),
    listKeys = setOf(status.key),
    mediaCategory = "anime",
    trackingProviderId = providerId.storageId,
    trackingProviderItemId = media.id.toString(),
    trackingSourceUrl = media.siteUrl,
    savedAtEpochMs = updatedAt * 1_000,
)

private fun AniListEntry.contentIds(): Set<String> =
    (AniListIds.cached(media.idKey)?.contentIds ?: setOf(media.idKey)) +
        setOfNotNull(media.idMal?.let { "mal:$it" })

internal object AniListLibraryProvider : TrackingLibraryProvider {
    override val providerId = TrackingProviderId.ANILIST
    override val changes = projectionChanges
    override val connectionRefreshIntent = TrackingRefreshIntent.AUTOMATIC
    override fun ensureLoaded() = AniListAuth.ensureLoaded()

    override suspend fun refresh(intent: TrackingRefreshIntent) {
        AniListSync.refresh(force = intent != TrackingRefreshIntent.AUTOMATIC)
    }

    override fun snapshot(): TrackingLibrarySnapshot {
        val state = AniListSync.snapshot()
        val items = state.entries.map(AniListEntry::libraryItem)
        val grouped = items.groupBy { it.listKeys.single() }
        return TrackingLibrarySnapshot(
            items = items,
            sections = libraryTabs.mapNotNull { tab ->
                grouped[tab.key]?.let { LibrarySection(tab.key, tab.title, it) }
            },
            tabs = libraryTabs,
            hasLoaded = state.refreshedAt != null,
            isLoading = state.loading,
            errorMessage = "Could not refresh AniList.".takeIf { state.failed },
        )
    }

    override fun contains(contentId: String, contentType: String?) = find(contentId) != null

    override fun find(contentId: String): LibraryItem? = AniListSync.snapshot().entries
        .firstOrNull { contentId in it.contentIds() }
        ?.libraryItem()

    override suspend fun membership(item: LibraryItem): Map<String, Boolean> {
        val id = AniListIds.resolve(item.reference())
        if (id != null) AniListSync.refresh()
        return membershipFor(id)
    }

    private fun membershipFor(id: Int?): Map<String, Boolean> {
        val status = AniListSync.snapshot().entries.firstOrNull { it.media.id == id }?.status
        return libraryTabs.associate { it.key to (it.key == status?.key) }
    }

    override fun toggledDefaultMembership(currentMembership: Map<String, Boolean>): Map<String, Boolean> =
        if (currentMembership.values.any { it }) libraryTabs.associate { it.key to false }
        else currentMembership + (AniListStatus.PLANNING.key to true)

    override fun membershipRemovalConfirmation(
        item: LibraryItem,
        desiredMembership: Map<String, Boolean>,
    ): TrackingMembershipRemovalConfirmation? {
        if (selectedStatus(desiredMembership) != null) return null
        val entry = AniListSync.snapshot().entries.firstOrNull { item.id in it.contentIds() } ?: return null
        val impacts = buildSet {
            if (entry.progress > 0 || entry.status == AniListStatus.COMPLETED) add(TrackingMembershipRemovalImpact.WATCHED_HISTORY)
            if (entry.score > 0) add(TrackingMembershipRemovalImpact.RATING)
        }
        return if (impacts.isEmpty()) null else TrackingMembershipRemovalConfirmation(providerId, impacts)
    }

    override suspend fun applyMembership(
        profileId: Int,
        item: LibraryItem,
        desiredMembership: Map<String, Boolean>,
        destructiveRemovalConfirmed: Boolean,
    ): TrackingMembershipResolution? {
        val status = selectedStatus(desiredMembership)
        val id = AniListIds.resolve(item.reference()) ?: run {
            if (status != null) error("AniList could not match this title")
            return null
        }
        val knownEntry = AniListSync.snapshot().entries.firstOrNull { it.media.id == id }
        if (status != null || knownEntry != null) {
            AniListSync.setStatus(profileId, id, status, destructiveRemovalConfirmed)
        }
        return null
    }

    private fun selectedStatus(values: Map<String, Boolean>): AniListStatus? =
        AniListStatus.entries.firstOrNull { values[it.key] == true }

    private fun LibraryItem.reference() = buildTrackingMediaReference(type, id, title = name, releaseInfo = releaseInfo)
}

internal object AniListProgressProvider : TrackingProgressProvider {
    override val providerId = TrackingProviderId.ANILIST
    private val hidden = MutableStateFlow<Pair<Long, Set<String>>>(-1L to emptySet())
    override val changes = combine(projectionChanges, hidden) { _, _ -> Unit }
    override val ownsCompletedHistoryProjection = true
    override val providesCompleteMetadata = true

    override fun ensureLoaded() = AniListAuth.ensureLoaded()

    override suspend fun refresh(force: Boolean, sourceChanged: Boolean) {
        AniListSync.refresh(force = force)
    }

    override fun snapshot(): TrackingProgressSnapshot {
        val state = AniListSync.snapshot()
        val hiddenIds = hidden.value.takeIf { it.first == state.generation }?.second.orEmpty()
        return TrackingProgressSnapshot(
            entries = state.entries.mapNotNull { entry ->
                val media = entry.media
                val episode = entry.progress
                if (entry.status !in setOf(AniListStatus.CURRENT, AniListStatus.REPEATING) ||
                    media.contentType != "series" || episode <= 0 ||
                    media.episodes?.let { episode >= it } == true || media.idKey in hiddenIds) return@mapNotNull null
                WatchProgressEntry(
                    contentType = "series",
                    parentMetaId = media.idKey,
                    parentMetaType = "series",
                    videoId = buildPlaybackVideoId(media.idKey, 1, episode),
                    title = media.name,
                    poster = media.coverImage?.large,
                    background = media.bannerImage,
                    seasonNumber = 1,
                    episodeNumber = episode,
                    lastPositionMs = 0,
                    durationMs = 0,
                    lastUpdatedEpochMs = entry.updatedAt * 1_000,
                    isCompleted = true,
                    trackingProviderId = providerId.storageId,
                    trackingProviderItemId = media.id.toString(),
                    trackingSourceUrl = media.siteUrl,
                )
            },
            hiddenContentIds = hiddenIds,
            hasLoadedRemoteProgress = state.refreshedAt != null,
            errorMessage = "Could not refresh AniList.".takeIf { state.failed },
        )
    }

    override fun showIdSiblings(): Map<String, Set<String>> = buildMap {
        for (entry in AniListSync.snapshot().entries) {
            val siblings = entry.contentIds()
            siblings.forEach { put(it, siblings - it) }
        }
    }

    override fun normalizeParentContentId(parentContentId: String, videoId: String?) = AniListIds.canonical(parentContentId)

    override suspend fun refreshEpisodeProgress(contentId: String, forceRefresh: Boolean) {
        AniListIds.resolve(contentId)
        AniListSync.refresh(force = forceRefresh)
    }

    override suspend fun removeProgress(entries: Collection<WatchProgressEntry>) {
        applyOptimisticRemoval(entries)
    }

    override fun applyOptimisticRemoval(entries: Collection<WatchProgressEntry>) {
        val generation = AniListSync.snapshot().generation
        hidden.update { current ->
            generation to (current.takeIf { it.first == generation }?.second.orEmpty() +
                entries.map { AniListIds.canonical(it.parentMetaId) })
        }
    }

    override fun applyOptimisticProgress(entry: WatchProgressEntry) {
        hidden.update { (generation, ids) -> generation to (ids - AniListIds.canonical(entry.parentMetaId)) }
    }
}

internal object AniListWatchedProvider : TrackingWatchedProvider {
    override val providerId = TrackingProviderId.ANILIST

    override suspend fun pull(profileId: Int, pageSize: Int): List<WatchedItem> {
        if (profileId != ProfileRepository.activeProfileId) return emptyList()
        AniListSync.refresh()
        val state = AniListSync.snapshot()
        check(!state.failed || state.refreshedAt != null) { "Could not refresh AniList watched history" }
        return state.entries.flatMap { entry -> entry.watchedNumbers().map { episode ->
            val media = entry.media
            WatchedItem(
                id = media.idKey,
                type = media.contentType,
                name = media.name,
                poster = media.coverImage?.large,
                releaseInfo = media.seasonYear?.toString(),
                season = episode?.let { 1 },
                episode = episode,
                videoId = episode?.let { buildPlaybackVideoId(media.idKey, 1, it) },
                trackingProviderId = providerId.storageId,
                trackingProviderItemId = media.id.toString(),
                trackingSourceUrl = media.siteUrl,
                markedAtEpochMs = entry.updatedAt * 1_000,
            )
        } }
    }

    override suspend fun pullFullyWatchedSeriesKeys(profileId: Int): Set<String>? =
        if (profileId != ProfileRepository.activeProfileId) null else AniListSync.snapshot().entries
            .filter { it.media.contentType == "series" && it.status == AniListStatus.COMPLETED }
            .flatMap { entry -> entry.contentIds().map { watchedKey(WatchingContentRef("series", it)) } }.toSet()

    override suspend fun pullExtraWatchedKeys(profileId: Int): Set<String> = aliasKeys(profileId)

    override fun observeExtraWatchedKeys(profileId: Int) =
        projectionChanges.map { aliasKeys(profileId) }.distinctUntilChanged()

    override suspend fun push(profileId: Int, items: Collection<WatchedItem>) {
        items.groupBy { it.id }.values.forEach { titles ->
            AniListSync.setWatched(profileId, titles.map { it.reference() }, watched = true)
        }
    }

    override suspend fun delete(profileId: Int, items: Collection<WatchedItem>) {
        items.groupBy { it.id }.values.forEach { titles ->
            AniListSync.setWatched(profileId, titles.map { it.reference() }, watched = false)
        }
    }

    private fun aliasKeys(profileId: Int): Set<String> {
        if (profileId != ProfileRepository.activeProfileId) return emptySet()
        return buildSet {
            for (entry in AniListSync.snapshot().entries) {
                val aliases = entry.contentIds()
                for (episode in entry.watchedNumbers()) {
                    for (id in aliases) add(watchedKey(WatchingContentRef(entry.media.contentType, id), episode?.let { 1 }, episode))
                }
            }
        }
    }

    private fun AniListEntry.watchedNumbers(): List<Int?> {
        if (media.contentType == "movie") return if (progress > 0 || status == AniListStatus.COMPLETED) listOf(null) else emptyList()
        val total = media.episodes?.takeIf { it > 0 }
        val count = if (status == AniListStatus.COMPLETED) total ?: progress else progress
        return (1..count.coerceIn(0, total ?: 10_000)).toList()
    }

    private fun WatchedItem.reference() =
        buildTrackingMediaReference(type, id, videoId, name, releaseInfo, season, episode)
}

internal object AniListScrobbler : TrackingScrobbler {
    override val providerId = TrackingProviderId.ANILIST

    override suspend fun scrobble(profileId: Int, action: TrackingScrobbleAction, event: TrackingScrobbleEvent) {
        if (action == TrackingScrobbleAction.STOP && event.progressPercent >= WatchProgressCompletionPercentThreshold) {
            AniListSync.setWatched(profileId, event.media, watched = true)
        }
    }
}
