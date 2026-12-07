package com.nuvio.app.features.details

import com.nuvio.app.features.addons.httpGetText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

private const val EPISODES_PER_PAGE = 100

internal fun MetaVideo.animeEpisodeNumber(parentId: String): Int? =
    id.takeIf { it.startsWith("$parentId:") }
        ?.removePrefix("$parentId:")
        ?.toIntOrNull()
        ?.takeIf { it > 0 }

internal fun animeEpisodePage(number: Int): Int = (number - 1) / EPISODES_PER_PAGE + 1

internal object AnimeFillerRepository {
    private val lock = Mutex()
    private val mappedIds = mutableMapOf<String, Int>()
    private val pages = linkedMapOf<Pair<Int, Int>, Set<Int>>()

    suspend fun lookup(parentId: String, page: Int): Set<Int> = lock.withLock {
        val provider = parentId.substringBefore(':').lowercase()
        if (provider !in setOf("mal", "kitsu", "anilist", "anidb")) return@withLock emptySet()
        val animeId = parentId.substringAfter(':').toIntOrNull()?.takeIf { it > 0 }
            ?: return@withLock emptySet()

        try {
            val malId = if (provider == "mal") animeId else mappedIds[parentId] ?: run {
                val mapping = getObject("https://api.ani.zip/mappings?${provider}_id=$animeId")
                val ids = mapping["mappings"] as? JsonObject
                val id = (ids?.get("mal_id") as? JsonPrimitive)?.intOrNull
                    ?.takeIf { it > 0 } ?: return@withLock emptySet()
                if (mappedIds.size >= 64) mappedIds.clear()
                mappedIds[parentId] = id
                id
            }
            val key = malId to page
            pages[key]?.let { return@withLock it }
            val response = getObject("https://jikan.lucashdo.com/v1/anime/$malId/episodes?page=$page")
            val episodes = response["data"] as? JsonArray ?: return@withLock emptySet()
            val filler = episodes.mapNotNull { element ->
                val episode = element as? JsonObject ?: return@mapNotNull null
                (episode["number"] as? JsonPrimitive)?.intOrNull?.takeIf {
                    (episode["filler"] as? JsonPrimitive)?.booleanOrNull == true
                }
            }.toSet()
            if (pages.size >= 64) pages.remove(pages.keys.first())
            pages[key] = filler
            filler
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptySet()
        }
    }

    private suspend fun getObject(url: String): JsonObject =
        Json.parseToJsonElement(httpGetText(url)) as JsonObject
}
