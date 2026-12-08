package com.nuvio.app.features.anilist

import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingMediaReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

internal data class AniListSnapshot(
    val generation: Long = -1,
    val entries: List<AniListEntry> = emptyList(),
    val refreshedAt: Long? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

internal object AniListSync {
    private val lock = Mutex()
    private val state = MutableStateFlow(AniListSnapshot())
    val changes = state.asStateFlow()

    fun snapshot(): AniListSnapshot {
        val account = AniListAuth.account() ?: return AniListSnapshot()
        return state.value.takeIf { it.generation == account.generation } ?: AniListSnapshot(account.generation)
    }

    suspend fun refresh(force: Boolean = false): Boolean = lock.withLock {
        val account = AniListAuth.account() ?: return@withLock false
        val previous = snapshot()
        val now = Clock.System.now().toEpochMilliseconds()
        if (!force && previous.refreshedAt?.let { now - it in 0..60_000 } == true) return@withLock true
        state.value = previous.copy(loading = true, failed = false)
        try {
            val entries = AniListApi.list(account.session.token, account.session.user.id)
            checkCurrent(account)
            state.value = AniListSnapshot(account.generation, entries, now)
            true
        } catch (error: CancellationException) {
            if (AniListAuth.isCurrent(account)) state.value = previous
            throw error
        } catch (error: Exception) {
            onError(account, error)
            false
        }
    }

    suspend fun setStatus(profileId: Int, id: Int, status: AniListStatus?, allowRemoval: Boolean) =
        withAccount(profileId) { account ->
            val token = account.session.token
            val current = AniListApi.currentEntry(token, id)
            checkCurrent(account)
            when {
                status != null && status != current?.status ->
                    update(account, id, AniListApi.save(token, id, status, progress = null))
                status == null && current != null -> {
                    check(allowRemoval || (current.progress == 0 && current.score == 0.0 && current.status != AniListStatus.COMPLETED)) {
                        "Removing this AniList entry requires confirmation"
                    }
                    AniListApi.delete(token, current.id)
                    update(account, id, null)
                }
            }
        }

    suspend fun setWatched(profileId: Int, media: TrackingMediaReference, watched: Boolean) =
        setWatched(profileId, listOf(media), watched)

    suspend fun setWatched(profileId: Int, media: List<TrackingMediaReference>, watched: Boolean) =
        withAccount(profileId) { account ->
            val first = media.firstOrNull() ?: return@withAccount
            val id = AniListIds.resolve(first) ?: return@withAccount
            val episodes = media.mapNotNull(::aniListEpisodeNumber).toSet()
            val entireTitle = media.any { it.episode == null }
            if (!entireTitle && episodes.isEmpty()) return@withAccount

            val token = account.session.token
            val current = AniListApi.currentEntry(token, id)
            if (!watched && current == null) return@withAccount
            val title = current?.media ?: AniListApi.media(token, id)
            val total = title.episodes?.takeIf { it > 0 } ?: 1.takeIf { title.contentType == "movie" }
            val oldProgress = if (current?.status == AniListStatus.COMPLETED && total != null) {
                maxOf(current.progress, total)
            } else {
                current?.progress ?: 0
            }
            val progress = when {
                entireTitle -> aniListProgressAfterWatch(oldProgress, total, null, watched)
                watched -> aniListProgressAfterWatch(oldProgress, total, episodes.maxOrNull(), true)
                else -> aniListProgressAfterRemoval(oldProgress, episodes)
            } ?: return@withAccount
            if (current != null && oldProgress == progress) return@withAccount

            val status = when {
                watched && total != null && progress == total -> AniListStatus.COMPLETED
                !watched && current?.status == AniListStatus.COMPLETED -> AniListStatus.CURRENT
                watched && current?.status != AniListStatus.REPEATING -> AniListStatus.CURRENT
                else -> current?.status
            }
            checkCurrent(account)
            update(account, id, AniListApi.save(token, id, status, progress))
        }

    private fun update(account: AniListAccount, id: Int, entry: AniListEntry?) {
        checkCurrent(account)
        val previous = snapshot()
        val entries = previous.entries.filterNot { it.media.id == id }
        state.value = previous.copy(entries = listOfNotNull(entry) + entries, loading = false, failed = false)
    }

    private suspend fun withAccount(profileId: Int, action: suspend (AniListAccount) -> Unit) = lock.withLock {
        val account = AniListAuth.account() ?: return@withLock
        if (account.profileId != profileId || profileId != ProfileRepository.activeProfileId) return@withLock
        try {
            action(account)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            onError(account, error)
            throw error
        }
    }

    private fun onError(account: AniListAccount, error: Exception) {
        if (!AniListAuth.isCurrent(account)) return
        if ((error as? AniListRequestException)?.status == 401) {
            AniListAuth.invalidateSession(account)
        } else {
            state.value = snapshot().copy(loading = false, failed = true)
        }
    }

    private fun checkCurrent(account: AniListAccount) {
        if (!AniListAuth.isCurrent(account)) throw CancellationException("AniList account changed")
    }
}

internal fun aniListProgressAfterWatch(previous: Int, total: Int?, episode: Int?, watched: Boolean): Int? {
    if (episode != null && (episode <= 0 || total != null && episode > total)) return null
    return if (watched) {
        maxOf(previous, episode ?: total ?: return null)
    } else {
        when {
            episode == null -> 0
            else -> aniListProgressAfterRemoval(previous, setOf(episode))
        }
    }
}

/** AniList stores a prefix count, so only a contiguous suffix can be cleared safely. */
internal fun aniListProgressAfterRemoval(previous: Int, removed: Set<Int>): Int? {
    var progress = previous
    while (progress > 0 && progress in removed) progress--
    return progress.takeIf { it < previous && removed.none { number -> number in 1..progress } }
}
