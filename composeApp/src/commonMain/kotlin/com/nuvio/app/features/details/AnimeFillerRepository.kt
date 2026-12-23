package com.nuvio.app.features.details

import com.nuvio.app.features.player.EpisodeCache
import com.nuvio.app.features.player.isNetworkOffline
import com.nuvio.app.features.addons.httpGetTextWithHeaders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val EPISODES_PER_PAGE = 100

internal fun MetaVideo.animeEpisodeNumber(parentId: String): Int? =
    id.takeIf { it.startsWith("$parentId:") }
        ?.removePrefix("$parentId:")
        ?.toIntOrNull()
        ?.takeIf { it > 0 }

internal fun animeEpisodePage(number: Int): Int = (number - 1) / EPISODES_PER_PAGE + 1

@kotlinx.serialization.Serializable
internal data class AnimeEpisodeClassification(
    val filler: Boolean?,
    val recap: Boolean?,
) {
    fun isFiller(includeRecap: Boolean): Boolean? = when {
        filler == true -> true
        includeRecap && recap == true -> true
        filler == false -> false
        includeRecap && recap == false -> false
        else -> null
    }
}

internal fun MetaVideo.classification(remote: AnimeEpisodeClassification? = null) =
    AnimeEpisodeClassification(
        filler = filler ?: remote?.filler,
        recap = recap ?: remote?.recap,
    )

internal fun MetaVideo.needsClassification(includeRecap: Boolean): Boolean =
    classification().isFiller(includeRecap) != true && (filler == null || (includeRecap && recap == null))

internal fun parseEpisodeFillerClassifications(response: JsonObject): Map<Int, AnimeEpisodeClassification> =
    (response["data"] as? JsonArray).orEmpty().mapNotNull { element ->
        val episode = element as? JsonObject ?: return@mapNotNull null
        val number = (episode["number"] as? JsonPrimitive)?.intOrNull
            ?.takeIf { it > 0 } ?: return@mapNotNull null
        val filler = (episode["filler"] as? JsonPrimitive)?.booleanOrNull
        val recap = (episode["recap"] as? JsonPrimitive)?.booleanOrNull
        if (filler == null && recap == null) return@mapNotNull null
        number to AnimeEpisodeClassification(filler = filler, recap = recap)
    }.toMap()

internal fun parseEpisodeFillerStatuses(
    response: JsonObject,
    includeRecap: Boolean = true,
): Map<Int, Boolean> =
    parseEpisodeFillerClassifications(response).mapNotNull { (number, classification) ->
        classification.isFiller(includeRecap)?.let { number to it }
    }.toMap()

// Wait outside the repository lock so other pages and offline reads can proceed.
internal suspend fun retryFillerLookup(
    fetch: suspend () -> Map<Int, AnimeEpisodeClassification>,
): Map<Int, AnimeEpisodeClassification> {
    repeat(3) { attempt ->
        if (attempt > 0) delay(3_100L * attempt)
        val result = fetch()
        if (result.isNotEmpty()) return result
    }
    return emptyMap()
}

internal object AnimeFillerRepository {
    private val lock = Mutex()
    private val mappedIds = mutableMapOf<String, Int>()
    private val pages = linkedMapOf<Pair<String, Int>, CachedPage>()

    private data class CachedPage(
        val classifications: Map<Int, AnimeEpisodeClassification>,
        val retryAt: TimeMark? = null,
    )

    suspend fun lookup(parentId: String, page: Int, cacheOnly: Boolean = false): Map<Int, AnimeEpisodeClassification> {
        if (parentId.substringBefore(':').lowercase() !in setOf("mal", "kitsu", "anilist", "anidb")) return emptyMap()
        if (cacheOnly || isNetworkOffline()) return lookupOnce(parentId, page, true)
        return retryFillerLookup { lookupOnce(parentId, page, false) }
    }

    private suspend fun lookupOnce(parentId: String, page: Int, cacheOnly: Boolean) = lock.withLock {
        val provider = parentId.substringBefore(':').lowercase()
        val animeId = parentId.substringAfter(':').toIntOrNull()?.takeIf { it > 0 }
            ?: return@withLock emptyMap()

        val malId = if (provider == "mal") animeId else mappedIds[parentId] ?: run {
            val mappingKey = "mapping:$parentId"
            EpisodeCache.read<Int>(mappingKey, EpisodeCache.FALLBACK)?.let { return@run it }
            if (cacheOnly) return@withLock emptyMap()
            try {
                val mapping = getObject("https://api.ani.zip/mappings?${provider}_id=$animeId")
                val ids = mapping["mappings"] as? JsonObject
                val id = (ids?.get("mal_id") as? JsonPrimitive)?.intOrNull
                    ?.takeIf { it > 0 }
                if (id != null) {
                    if (mappedIds.size >= 64) mappedIds.clear()
                    mappedIds[parentId] = id
                    EpisodeCache.write(mappingKey, id)
                }
                id
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        } ?: return@withLock emptyMap()

        lookupByMalIdLocked(malId, page, cacheOnly)
    }

    suspend fun lookupByMalId(malId: Int, page: Int): Map<Int, AnimeEpisodeClassification> =
        if (malId <= 0) emptyMap() else retryFillerLookup {
            lock.withLock { lookupByMalIdLocked(malId = malId, page = page) }
        }

    private suspend fun lookupByMalIdLocked(
        malId: Int,
        page: Int,
        cacheOnly: Boolean = false,
    ): Map<Int, AnimeEpisodeClassification> {
        val key = "mal:$malId" to page
        return pages[key]
            ?.takeIf { it.retryAt?.hasPassedNow() != true }
            ?.classifications
            ?: run {
                val diskKey = "filler:$malId:$page"
                val stored = EpisodeCache.read<Map<Int, AnimeEpisodeClassification>>(diskKey, EpisodeCache.FALLBACK)
                if (cacheOnly) return stored.orEmpty()
                if (stored != null) {
                    val lifetime = if (stored.size < EPISODES_PER_PAGE) 300_000L else EpisodeCache.DAY
                    EpisodeCache.read<Map<Int, AnimeEpisodeClassification>>(diskKey, lifetime)?.let { return it }
                }
                val fetched = try {
                    val response = getObject("https://jikan.lucashdo.com/v1/anime/$malId/episodes?page=$page")
                    parseEpisodeFillerClassifications(response)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    emptyMap()
                }
                // Several visible rows can request the same page during an outage.
                val retryAt = when {
                    fetched.isEmpty() -> TimeSource.Monotonic.markNow() + 3.seconds
                    fetched.size < EPISODES_PER_PAGE -> TimeSource.Monotonic.markNow() + 300.seconds
                    else -> TimeSource.Monotonic.markNow() + 86_400.seconds
                }
                if (key !in pages && pages.size >= 64) pages.remove(pages.keys.first())
                val combined = stored.orEmpty() + fetched
                if (fetched.isNotEmpty()) EpisodeCache.write(diskKey, combined)
                pages[key] = CachedPage(combined, retryAt)
                combined
            }
    }

    private suspend fun getObject(url: String): JsonObject =
        withTimeoutOrNull(5_000L) {
            Json.parseToJsonElement(
                httpGetTextWithHeaders(url, mapOf("Accept" to "application/json", "User-Agent" to "Anivio")),
            ) as JsonObject
        } ?: JsonObject(emptyMap())
}
