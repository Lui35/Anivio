package com.nuvio.app.features.player.skip

import com.nuvio.app.features.anilist.AniListIds
import com.nuvio.app.features.player.PlayerSettingsRepository
import com.nuvio.app.features.tmdb.TmdbService
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.hours
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

object SkipIntroRepository {

    private val cache = linkedMapOf<String, Pair<kotlin.time.TimeMark, List<SkipInterval>>>()

    private fun cached(key: String): List<SkipInterval>? =
        cache[key]?.takeIf { !it.first.hasPassedNow() }?.second

    private fun remember(key: String, intervals: List<SkipInterval>) {
        if (cache.size >= 256) cache.remove(cache.keys.first())
        cache[key] = (kotlin.time.TimeSource.Monotonic.markNow() + 24.hours) to intervals
    }
    private val animeSkipShowIdCache = HashMap<String, String>()
    private const val NO_ID = "__none__"

    suspend fun resolveEpisodeSkipIntervals(
        videoId: String?,
        parentMetaId: String?,
        season: Int?,
        episode: Int?,
        imdbFromContent: String? = null,
        requireSkipIntroEnabled: Boolean = true,
        durationSeconds: Int = 0,
        resolveTmdbToImdb: suspend (Int) -> String? = { TmdbService.tmdbToImdb(it, "series") },
    ): List<SkipInterval> {
        val target = parseSkipEpisodeTarget(
            videoId = videoId,
            parentMetaId = parentMetaId,
            season = season,
            episode = episode,
        ) ?: return emptyList()

        return when (target) {
            is SkipEpisodeTarget.Anime -> getSkipIntervalsForAnimeSource(
                source = target.source,
                id = target.id,
                episode = target.episode,
                requireSkipIntroEnabled = requireSkipIntroEnabled,
                durationSeconds = durationSeconds,
                imdbId = imdbFromContent,
                imdbSeason = target.imdbSeason,
                imdbEpisode = target.episode,
            )
            is SkipEpisodeTarget.Imdb -> resolveImdbWithAnimeFallback(
                imdbId = target.imdbId,
                season = target.season,
                episode = target.episode,
                fallbackAnime = target.fallbackAnime,
                requireSkipIntroEnabled = requireSkipIntroEnabled,
                durationSeconds = durationSeconds,
            )
            is SkipEpisodeTarget.Tmdb -> {
                val imdbId = resolveTmdbToImdb(target.tmdbId)
                    ?.trim()
                    ?.takeIf { IMDB_ID_PATTERN.matches(it) }
                when {
                    imdbId != null -> resolveImdbWithAnimeFallback(
                        imdbId = imdbId,
                        season = target.season,
                        episode = target.episode,
                        fallbackAnime = target.fallbackAnime,
                        requireSkipIntroEnabled = requireSkipIntroEnabled,
                        durationSeconds = durationSeconds,
                    )
                    target.fallbackAnime != null -> getSkipIntervalsForAnimeSource(
                        source = target.fallbackAnime.source,
                        id = target.fallbackAnime.id,
                        episode = target.episode,
                        requireSkipIntroEnabled = requireSkipIntroEnabled,
                        durationSeconds = durationSeconds,
                        imdbId = imdbFromContent,
                        imdbSeason = target.fallbackAnime.imdbSeason,
                        imdbEpisode = target.episode,
                    )
                    else -> emptyList()
                }
            }
        }
    }

    internal suspend fun resolveAnimeImdbId(
        videoId: String?,
        parentMetaId: String?,
    ): String? {
        val anime = parseAnimeSourceId(videoId) ?: parseAnimeSourceId(parentMetaId) ?: return null
        val (source, id) = anime
        if (source != "anidb") {
            SimklIdResolver.resolveIds(source, id)?.imdb
                ?.takeIf { IMDB_ID_PATTERN.matches(it) }
                ?.let { return it }
        }
        val mapped = AniListIds.resolve("$source:$id") ?: return null
        val simklCandidates = listOfNotNull(
            mapped.mal?.let { "mal" to it.toString() },
            "anilist" to mapped.aniList.toString(),
            mapped.kitsu?.let { "kitsu" to it.toString() },
        ).filterNot { it.first == source && it.second == id }

        for ((candidateSource, candidateId) in simklCandidates) {
            SimklIdResolver.resolveIds(candidateSource, candidateId)?.imdb
                ?.takeIf { IMDB_ID_PATTERN.matches(it) }
                ?.let { return it }
        }
        return null
    }

    private suspend fun resolveImdbWithAnimeFallback(
        imdbId: String,
        season: Int,
        episode: Int,
        fallbackAnime: SkipEpisodeTarget.Anime?,
        durationSeconds: Int,
        requireSkipIntroEnabled: Boolean,
    ): List<SkipInterval> {
        val imdbIntervals = getSkipIntervals(
            imdbId = imdbId,
            season = season,
            episode = episode,
            requireSkipIntroEnabled = requireSkipIntroEnabled,
            durationSeconds = durationSeconds,
        )
        val hasAnimeProviders = imdbIntervals.any { it.provider == "aniskip" || it.provider == "animeskip" }
        if (fallbackAnime == null || hasAnimeProviders) {
            return imdbIntervals
        }
        // A slow cross-ID lookup should not discard a recap already found by IMDb ID.
        val animeIntervals = withTimeoutOrNull(3_000L) {
            getSkipIntervalsForAnimeSource(
                source = fallbackAnime.source,
                id = fallbackAnime.id,
                episode = episode,
                requireSkipIntroEnabled = requireSkipIntroEnabled,
                durationSeconds = durationSeconds,
                imdbId = imdbId,
                imdbSeason = season,
                imdbEpisode = episode,
                includeImdb = false,
            )
        }.orEmpty()
        return mergeByPriority(imdbIntervals, animeIntervals)
    }

    suspend fun getMovieSkipIntervals(
        contentId: String?,
        videoId: String?,
        requireSkipIntroEnabled: Boolean = true,
        durationSeconds: Int = 0,
    ): List<SkipInterval> {
        if (requireSkipIntroEnabled && !PlayerSettingsRepository.uiState.value.skipIntroEnabled) return emptyList()
        val imdbId = resolveMovieSkipImdbId(
            contentId, videoId,
            resolveTmdb = { TmdbService.tmdbToImdb(it, "movie") },
            resolveAnime = { source, id -> SimklIdResolver.resolveIds(source, id)?.imdb },
        ) ?: return emptyList()
        val cacheKey = "movie:$imdbId:$durationSeconds"
        cached(cacheKey)?.let { return it }
        return fetchImdbSegments(imdbId, null, null, durationSeconds)
            .also { if (it.isNotEmpty()) remember(cacheKey, it) }
    }

    suspend fun getSkipIntervals(
        imdbId: String?,
        season: Int,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        durationSeconds: Int = 0,
    ): List<SkipInterval> = coroutineScope {
        if (imdbId == null) return@coroutineScope emptyList()
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) return@coroutineScope emptyList()

        val cacheKey = "$imdbId:$season:$episode:$durationSeconds"
        cached(cacheKey)?.let { return@coroutineScope it }

        val introDbDeferred = async {
            fetchImdbSegments(imdbId, season, episode, durationSeconds)
        }
        // Resolve IMDB -> season-specific MAL/AniList via Simkl full_anime_seasons
        val simklIds = withTimeoutOrNull(2_500L) {
            SimklIdResolver.resolveIdsForImdbEpisode(imdbId, season, episode)
        }
        val malId = simklIds?.mal
        val anilistId = simklIds?.anilist

        // Remap the TVDB episode number to the anime-entry-local episode number.
        val animeEpisode = if (simklIds != null) {
            val mapping = withTimeoutOrNull(1_500L) { SimklIdResolver.getEpisodeMapping(simklIds.simklId, simklIds.type) }.orEmpty()
            mapping.firstOrNull { it.tvdbSeason == season && it.tvdbEpisode == episode }
                ?.animeEpisode
                ?: episode
        } else episode

        val aniSkipDeferred = async {
            if (malId != null) fetchFromAniSkip(malId, animeEpisode, durationSeconds) else emptyList()
        }
        val animeSkipDeferred = async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, animeEpisode, season = null) else emptyList()
        }

        return@coroutineScope mergeByPriority(
            introDbDeferred.await(),
            aniSkipDeferred.await(),
            animeSkipDeferred.await(),
        ).also { if (it.isNotEmpty()) remember(cacheKey, it) }
    }

    suspend fun getSkipIntervalsForMal(
        malId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
    ): List<SkipInterval> = getSkipIntervalsForAnimeSource(
        source = "mal",
        id = malId,
        episode = episode,
        requireSkipIntroEnabled = requireSkipIntroEnabled,
        imdbId = imdbId,
        imdbSeason = imdbSeason,
        imdbEpisode = imdbEpisode,
    )

    suspend fun getSkipIntervalsForKitsu(
        kitsuId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
    ): List<SkipInterval> = getSkipIntervalsForAnimeSource(
        source = "kitsu",
        id = kitsuId,
        episode = episode,
        requireSkipIntroEnabled = requireSkipIntroEnabled,
        imdbId = imdbId,
        imdbSeason = imdbSeason,
        imdbEpisode = imdbEpisode,
    )

    suspend fun getSkipIntervalsForAniList(
        anilistId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
    ): List<SkipInterval> = getSkipIntervalsForAnimeSource(
        source = "anilist",
        id = anilistId,
        episode = episode,
        requireSkipIntroEnabled = requireSkipIntroEnabled,
        imdbId = imdbId,
        imdbSeason = imdbSeason,
        imdbEpisode = imdbEpisode,
    )

    suspend fun getSkipIntervalsForAniDb(
        anidbId: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean = true,
        imdbId: String? = null,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null,
    ): List<SkipInterval> = getSkipIntervalsForAnimeSource(
        source = "anidb",
        id = anidbId,
        episode = episode,
        requireSkipIntroEnabled = requireSkipIntroEnabled,
        imdbId = imdbId,
        imdbSeason = imdbSeason,
        imdbEpisode = imdbEpisode,
    )

    private suspend fun getSkipIntervalsForAnimeSource(
        source: String,
        id: String,
        episode: Int,
        requireSkipIntroEnabled: Boolean,
        imdbId: String?,
        imdbSeason: Int?,
        imdbEpisode: Int?,
        durationSeconds: Int = 0,
        includeImdb: Boolean = true,
    ): List<SkipInterval> = coroutineScope {
        val settings = PlayerSettingsRepository.uiState.value
        if (requireSkipIntroEnabled && !settings.skipIntroEnabled) return@coroutineScope emptyList()

        val cacheKey = "$source:$id:$episode:$imdbId:$imdbSeason:$imdbEpisode:$durationSeconds:$includeImdb"
        cached(cacheKey)?.let { return@coroutineScope it }

        val directMalId = id.takeIf { source == "mal" }
        val directAniListId = id.takeIf { source == "anilist" }

        // Start providers whose required ID is already known without waiting on cross-ID mapping.
        val directAniSkipDeferred = directMalId?.let { async { fetchFromAniSkip(it, episode, durationSeconds) } }
        val directAnimeSkipDeferred = directAniListId?.let {
            async { fetchFromAnimeSkip(it, episode, season = null) }
        }

        val aniListMappingDeferred = async { withTimeoutOrNull(2_500L) { AniListIds.resolve("$source:$id") } }
        val simklIdsDeferred = async {
            if (source == "anidb") null else withTimeoutOrNull(2_500L) { SimklIdResolver.resolveIds(source, id) }
        }

        val aniListMapping = aniListMappingDeferred.await()
        val simklIds = simklIdsDeferred.await()

        val malId = directMalId
            ?: simklIds?.mal
            ?: aniListMapping?.mal?.toString()
        val anilistId = directAniListId
            ?: simklIds?.anilist
            ?: aniListMapping?.aniList?.toString()
        val resolvedImdbId = imdbId ?: simklIds?.imdb

        val aniSkipDeferred = directAniSkipDeferred ?: async {
            if (malId != null) fetchFromAniSkip(malId, episode, durationSeconds) else emptyList()
        }
        val animeSkipDeferred = directAnimeSkipDeferred ?: async {
            if (anilistId != null) fetchFromAnimeSkip(anilistId, episode, season = null) else emptyList()
        }

        val introDb = if (includeImdb && resolvedImdbId != null) {
            // Season 1 on AniList/Kitsu can be a synthetic placeholder for later seasons, so prefer
            // Simkl's TVDB mapping when available.
            val tvdb = if (simklIds != null && (imdbSeason == null || imdbSeason <= 1)) {
                withTimeoutOrNull(1_500L) { SimklIdResolver.resolveEpisodeTvdb(source, id, episode) }
            } else {
                null
            }
            val introDbSeason = tvdb?.first ?: imdbSeason
            if (introDbSeason != null) {
                val introDbEpisode = tvdb?.second ?: imdbEpisode ?: episode
                fetchImdbSegments(resolvedImdbId, introDbSeason, introDbEpisode, durationSeconds)
            } else {
                emptyList()
            }
        } else {
            emptyList()
        }

        return@coroutineScope mergeByPriority(introDb, aniSkipDeferred.await(), animeSkipDeferred.await())
            .also { if (it.isNotEmpty()) remember(cacheKey, it) }
    }

    private suspend fun fetchImdbSegments(
        imdbId: String,
        season: Int?,
        episode: Int?,
        durationSeconds: Int,
    ): List<SkipInterval> = coroutineScope {
        val skipDb = async {
            withTimeoutOrNull(3_000L) {
                SkipIntroApi.getSkipDbSegments(imdbId, season, episode, durationSeconds)
            }.orEmpty()
        }
        val introDb = withTimeoutOrNull(3_000L) {
            when {
                season == null || episode == null -> SkipIntroApi.getIntroDbMovieSegments(imdbId)?.movieSkipIntervals()
                else -> fetchFromIntroDb(imdbId, season, episode)
            }
        }.orEmpty()
        val matched = skipDb.await()
        if (durationSeconds > 0) mergeByPriority(matched, introDb) else mergeByPriority(introDb, matched)
    }

    internal fun mergeByPriority(vararg providerResults: List<SkipInterval>): List<SkipInterval> {
        val chosen = mutableListOf<SkipInterval>()
        for (interval in providerResults.asSequence().flatten()) {
            val category = segmentCategory(interval.type) ?: continue
            if (!interval.startTime.isFinite() || !interval.endTime.isFinite() ||
                interval.startTime < 0 || interval.endTime <= interval.startTime
            ) continue
            // One episode can have a mixed opening, a recap and then a separate theme.
            // Combine overlapping reports, retaining the warning even from a lower priority source.
            val mixed = interval.type.startsWith("mixed-")
            val index = chosen.indexOfFirst { existing ->
                segmentCategory(existing.type) == category &&
                    (existing.type.startsWith("mixed-") == mixed ||
                        (existing.startTime < interval.endTime && interval.startTime < existing.endTime))
            }
            if (index == -1) chosen += interval
            else if (mixed) chosen[index] = chosen[index].copy(type = interval.type)
        }
        return chosen.protectSceneBoundaries()
    }

    private suspend fun fetchFromIntroDb(imdbId: String, season: Int, episode: Int): List<SkipInterval> {
        return try {
            val data = SkipIntroApi.getIntroDbSegments(imdbId, season, episode)
            if (data == null) return emptyList()
            listOfNotNull(
                data.intro.toSkipIntervalOrNull("intro"),
                data.recap.toSkipIntervalOrNull("recap"),
                data.outro.toSkipIntervalOrNull("outro"),
                data.postCredits.toSkipIntervalOrNull("post-credits"),
            )
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun IntroDbSegment?.toSkipIntervalOrNull(type: String): SkipInterval? {
        if (this == null) return null
        val start = startSec ?: startMs?.let { it / 1000.0 }
        val end = endSec ?: endMs?.let { it / 1000.0 }
        if (start == null || end == null || !start.isFinite() || !end.isFinite() || start < 0 || end <= start) return null
        return SkipInterval(startTime = start, endTime = end, type = type, provider = "introdb")
    }

    private suspend fun fetchFromAniSkip(malId: String, episode: Int, durationSeconds: Int): List<SkipInterval> {
        return try {
            val response = withTimeoutOrNull(3_000L) { SkipIntroApi.getAniSkipTimes(malId, episode, durationSeconds) }
            if (response == null) return emptyList()
            if (!response.found) return emptyList()
            response.results?.map { result ->
                SkipInterval(
                    startTime = result.interval.startTime,
                    endTime = result.interval.endTime,
                    type = result.skipType,
                    provider = "aniskip",
                )
            } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun fetchFromAnimeSkip(anilistId: String, episode: Int, season: Int?): List<SkipInterval> =
        withTimeoutOrNull(3_000L) { queryAnimeSkipIntervals(anilistId, episode, season) }.orEmpty()

    private suspend fun queryAnimeSkipIntervals(anilistId: String, episode: Int, season: Int?): List<SkipInterval> {
        val settings = PlayerSettingsRepository.uiState.value
        val clientId = settings.animeSkipClientId.trim()
        if (clientId.isBlank()) return emptyList()
        if (!settings.animeSkipEnabled) return emptyList()

        return try {
            val showIds = resolveAnimeSkipShowIds(anilistId, clientId)
            if (showIds.isEmpty()) return emptyList()

            for (showId in showIds) {
                val query = "{ findEpisodesByShowId(showId: \"$showId\") { season number baseDuration timestamps { at type { name } } } }"
                val response = SkipIntroApi.queryAnimeSkip(clientId, query) ?: continue
                val episodes = response.data?.findEpisodesByShowId ?: continue

                val result = episodes
                    .filter { ep ->
                        ep.number?.toIntOrNull() == episode &&
                            (season == null || ep.season?.toIntOrNull() == season)
                    }
                    .bestAnimeSkipIntervals()
                if (result.isNotEmpty()) return result
            }
            emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun resolveAnimeSkipShowIds(anilistId: String, clientId: String): List<String> {
        animeSkipShowIdCache[anilistId]?.let { cached ->
            return if (cached == NO_ID) emptyList() else listOf(cached)
        }
        val query = "{ findShowsByExternalId(service: ANILIST, serviceId: \"$anilistId\") { id } }"
        val showIds = try {
            SkipIntroApi.queryAnimeSkip(clientId, query)
                ?.data?.findShowsByExternalId?.map { it.id } ?: emptyList()
        } catch (_: Exception) { emptyList() }

        if (showIds.size == 1) animeSkipShowIdCache[anilistId] = showIds[0]
        else if (showIds.isEmpty()) animeSkipShowIdCache[anilistId] = NO_ID
        return showIds
    }

    suspend fun submitIntro(
        imdbId: String,
        season: Int,
        episode: Int,
        startSec: Double,
        endSec: Double,
        segmentType: String,
    ): Boolean {
        val settings = PlayerSettingsRepository.uiState.value
        val apiKey = settings.introDbApiKey.trim()
        if (!settings.introSubmitEnabled || apiKey.isBlank()) return false

        val request = SubmitIntroRequest(
            imdbId = imdbId,
            season = season,
            episode = episode,
            startSec = startSec,
            endSec = endSec,
            startMs = (startSec * 1000).toLong(),
            endMs = (endSec * 1000).toLong(),
            segmentType = segmentType,
        )

        return SkipIntroApi.submitIntro(apiKey, request)
    }

    suspend fun verifyIntroDbApiKey(apiKey: String): Boolean {
        return SkipIntroApi.verifyIntroDbApiKey(apiKey)
    }

    fun clearCache() {
        cache.clear()
        animeSkipShowIdCache.clear()
        SimklIdResolver.clearCache()
    }
}

private val IMDB_ID_PATTERN = Regex("tt[0-9]+")
private val ANIME_SKIP_SOURCE_PREFIXES = setOf("mal", "kitsu", "anilist", "anidb")

internal sealed interface SkipEpisodeTarget {
    val episode: Int

    data class Anime(
        val source: String,
        val id: String,
        override val episode: Int,
        val imdbSeason: Int?,
    ) : SkipEpisodeTarget

    data class Imdb(
        val imdbId: String,
        val season: Int,
        override val episode: Int,
        val fallbackAnime: Anime?,
    ) : SkipEpisodeTarget

    data class Tmdb(
        val tmdbId: Int,
        val season: Int,
        override val episode: Int,
        val fallbackAnime: Anime?,
    ) : SkipEpisodeTarget
}

internal fun parseAnimeSourceId(candidate: String?): Pair<String, String>? {
    val trimmed = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val colonIndex = trimmed.indexOf(':')
    if (colonIndex <= 0) return null
    val source = trimmed.substring(0, colonIndex).lowercase()
    if (source !in ANIME_SKIP_SOURCE_PREFIXES) return null
    val id = trimmed.substring(colonIndex + 1).substringBefore(':').trim()
    return id.takeIf { it.isNotEmpty() }?.let { source to it }
}

private fun extractAnimeEpisodeFromVideoId(videoId: String?): Int? {
    val trimmed = videoId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (parseAnimeSourceId(trimmed) == null) return null
    val parts = trimmed.split(':')
    if (parts.size < 3) return null
    return parts.lastOrNull()?.toIntOrNull()?.takeIf { it > 0 }
}

private fun extractTmdbId(candidate: String?): Int? {
    val trimmed = candidate?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (!trimmed.startsWith("tmdb:", ignoreCase = true)) return null
    return trimmed.substringAfter(':').substringBefore(':').trim().toIntOrNull()?.takeIf { it > 0 }
}

internal fun parseSkipEpisodeTarget(
    videoId: String?,
    parentMetaId: String?,
    season: Int?,
    episode: Int?,
): SkipEpisodeTarget? {
    val ep = episode?.takeIf { it > 0 } ?: extractAnimeEpisodeFromVideoId(videoId) ?: return null
    val parentAnime = parseAnimeSourceId(parentMetaId)?.let { (source, id) ->
        SkipEpisodeTarget.Anime(source = source, id = id, episode = ep, imdbSeason = season)
    }

    parseAnimeSourceId(videoId)?.let { (source, id) ->
        return SkipEpisodeTarget.Anime(source = source, id = id, episode = ep, imdbSeason = season)
    }

    val vidImdb = videoId?.trim()?.substringBefore(':')?.takeIf { IMDB_ID_PATTERN.matches(it) }
    if (vidImdb != null && season != null) {
        return SkipEpisodeTarget.Imdb(
            imdbId = vidImdb,
            season = season,
            episode = ep,
            fallbackAnime = parentAnime,
        )
    }

    val vidTmdb = extractTmdbId(videoId)
    if (vidTmdb != null && season != null) {
        return SkipEpisodeTarget.Tmdb(
            tmdbId = vidTmdb,
            season = season,
            episode = ep,
            fallbackAnime = parentAnime,
        )
    }

    if (parentAnime != null) return parentAnime

    val parentImdb = parentMetaId?.trim()?.substringBefore(':')?.takeIf { IMDB_ID_PATTERN.matches(it) }
    if (parentImdb != null && season != null) {
        return SkipEpisodeTarget.Imdb(
            imdbId = parentImdb,
            season = season,
            episode = ep,
            fallbackAnime = null,
        )
    }

    val parentTmdb = extractTmdbId(parentMetaId)
    if (parentTmdb != null && season != null) {
        return SkipEpisodeTarget.Tmdb(
            tmdbId = parentTmdb,
            season = season,
            episode = ep,
            fallbackAnime = null,
        )
    }

    return null
}

internal suspend fun resolveMovieSkipImdbId(
    contentId: String?,
    videoId: String?,
    resolveTmdb: suspend (Int) -> String?,
    resolveAnime: suspend (String, String) -> String?,
): String? {
    val ids = listOfNotNull(contentId, videoId).map(String::trim).distinct()
    ids.map { it.substringBefore(':') }.firstOrNull { IMDB_ID_PATTERN.matches(it) }?.let { return it }
    return ids.firstNotNullOfOrNull { id ->
        val parts = id.split(':')
        val value = parts.getOrNull(1)?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: return@firstNotNullOfOrNull null
        when (parts.first().lowercase()) {
            "tmdb" -> value.toIntOrNull()?.takeIf { it > 0 }?.let { resolveTmdb(it) }
            "mal", "kitsu", "anilist" -> resolveAnime(parts.first().lowercase(), value)
            else -> null
        }?.trim()?.takeIf { IMDB_ID_PATTERN.matches(it) }
    }
}

/**
 * A show can hold several community entries for the same episode number, some of them incomplete.
 * Pick the entry covering the most segment categories (opening / ending / recap), then the one
 * with the most segments; on a tie the earlier entry wins.
 */
internal fun List<AnimeSkipEpisode>.bestAnimeSkipIntervals(): List<SkipInterval> =
    map { it.timestamps.orEmpty().toAnimeSkipIntervals(it.baseDuration) }
        .filter { it.isNotEmpty() }
        .maxWithOrNull(
            compareBy<List<SkipInterval>>(
                { intervals -> intervals.mapNotNull { segmentCategory(it.type) }.toSet().size },
                { it.size }
            )
        )
        .orEmpty()

/**
 * Anime-Skip timestamps only mark where a segment starts; each one ends where the next begins.
 * The last timestamp has no known end. A trailing preview or scene needs a known duration. An ending may run to EOF only
 * when it starts in the second half of it (if the duration is known); an open-ended intro or recap
 * is dropped, since stretching it would skip the whole episode.
 */
internal fun List<AnimeSkipTimestamp>.toAnimeSkipIntervals(baseDuration: Double? = null): List<SkipInterval> {
    val sorted = sortedBy { it.at }
    return sorted.mapIndexedNotNull { i, ts ->
        val type = when (ts.type.name.lowercase()) {
            "intro", "new intro" -> "op"
            "credits", "new credits" -> "ed"
            "mixed intro" -> "mixed-op"
            "mixed credits" -> "mixed-ed"
            "recap" -> "recap"
            "preview", "next episode preview" -> "preview"
            "post credits", "post-credits" -> "post-credits"
            else -> return@mapIndexedNotNull null
        }
        val next = sorted.getOrNull(i + 1)
        val endTime = when {
            next != null -> next.at.takeIf { it > ts.at } ?: return@mapIndexedNotNull null
            type in setOf("preview", "post-credits") && baseDuration != null &&
                ts.at >= baseDuration / 2 && ts.at < baseDuration -> baseDuration
            segmentCategory(type) == "ending" && (baseDuration == null || ts.at >= baseDuration / 2) ->
                Double.MAX_VALUE
            else -> return@mapIndexedNotNull null
        }
        SkipInterval(startTime = ts.at, endTime = endTime, type = type, provider = "animeskip")
    }
}

internal fun segmentCategory(type: String): String? = when (type.lowercase()) {
    "intro", "op", "mixed-op" -> "opening"
    "outro", "ed", "mixed-ed", "credits", "ending" -> "ending"
    "recap", "preview", "post-credits", "movie-credits" -> type.lowercase()
    else -> null
}
