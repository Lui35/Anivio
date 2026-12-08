package com.nuvio.app.features.anilist

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.tracking.TrackingExternalIds
import com.nuvio.app.features.tracking.TrackingMediaReference
import com.nuvio.app.features.tracking.parseTrackingExternalIds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal data class AniListCatalogIds(
    val aniList: Int,
    val kitsu: Int? = null,
    val mal: Int? = null,
    val aniDb: Int? = null,
) {
    val contentIds: Set<String> get() = setOfNotNull("anilist:$aniList", kitsu?.let { "kitsu:$it" },
        mal?.let { "mal:$it" }, aniDb?.let { "anidb:$it" })
}

internal object AniListIds {
    private val cache = MutableStateFlow<Map<String, AniListCatalogIds>>(emptyMap())
    val changes = cache.asStateFlow()
    private val lock = Mutex()

    fun cached(id: String): AniListCatalogIds? = cache.value[id.lowercase()]
    fun canonical(id: String): String = cached(id)?.let { "anilist:${it.aniList}" } ?: id

    suspend fun resolve(media: TrackingMediaReference): Int? {
        media.ids.anilist?.positiveInt()?.let { return it }
        val id = media.ids.animeCatalogId() ?: media.catalog?.contentId ?: return null
        return resolve(id)?.aniList
    }

    suspend fun resolve(id: String): AniListCatalogIds? = lock.withLock {
        cached(id)?.let { return@withLock it }
        val ids = parseTrackingExternalIds(id)
        val key = ids.anilist?.positiveInt()?.let { "anilist:$it" } ?: ids.animeCatalogId() ?: return@withLock null
        val prefix = key.substringBefore(':')
        val number = key.substringAfter(':')
        try {
            val payload = withTimeoutOrNull(8_000) {
                httpGetTextWithHeaders(
                    "https://api.ani.zip/mappings?${prefix}_id=$number",
                    mapOf("Accept" to "application/json", "User-Agent" to "Anivio"),
                )
            } ?: return@withLock null
            val aliases = Json.parseToJsonElement(payload).jsonObject.getValue("mappings").jsonObject
            fun field(name: String) = aliases[name]?.jsonPrimitive?.intOrNull?.takeIf { it > 0 }
            val mapping = AniListCatalogIds(field("anilist_id") ?: return@withLock null,
                field("kitsu_id"), field("mal_id"), field("anidb_id"))
            if (key !in mapping.contentIds) return@withLock null
            cache.update { previous ->
                val retained = if (previous.size >= 1_024) emptyMap() else previous
                retained + mapping.contentIds.associateWith { mapping }
            }
            mapping
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    private fun TrackingExternalIds.animeCatalogId(): String? =
        kitsu?.positiveInt()?.let { "kitsu:$it" }
            ?: mal?.positiveInt()?.let { "mal:$it" }
            ?: anidb?.positiveInt()?.let { "anidb:$it" }

    private fun Long.positiveInt(): Int? = takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt()
}

/** AniList counts from the start of a title. A season-relative number is only safe for season one. */
internal fun aniListEpisodeNumber(media: TrackingMediaReference): Int? {
    val catalog = media.catalog
    if (catalog != null && catalog.contentId.startsWithAnyAnimeNamespace()) {
        catalog.videoId?.takeIf { it.startsWith("${catalog.contentId}:") }
            ?.removePrefix("${catalog.contentId}:")?.toIntOrNull()?.takeIf { it > 0 }?.let { return it }
    }
    return media.episode?.takeIf { it.season == null || it.season == 1 }?.number?.takeIf { it > 0 }
}

private fun String.startsWithAnyAnimeNamespace(): Boolean =
    substringBefore(':').lowercase() in setOf("anilist", "kitsu", "mal", "anidb")
