package com.nuvio.app.features.anilist

import com.nuvio.app.core.network.createApiHttpClient
import com.nuvio.app.core.network.readBoundedResponseBody
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.http.contentLength
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

@Serializable
internal data class AniListUser(val id: Int, val name: String)

@Serializable
internal data class AniListTitle(val userPreferred: String? = null, val romaji: String? = null)

@Serializable
internal data class AniListCover(val large: String? = null)

@Serializable
internal data class AniListMedia(
    val id: Int,
    val idMal: Int? = null,
    val episodes: Int? = null,
    val format: String? = null,
    val title: AniListTitle = AniListTitle(),
    val coverImage: AniListCover? = null,
    val bannerImage: String? = null,
    val siteUrl: String? = null,
    val seasonYear: Int? = null,
) {
    val name: String get() = title.userPreferred ?: title.romaji ?: "AniList #$id"
    val idKey: String get() = "anilist:$id"
    val contentType: String get() = if (format == "MOVIE" && (episodes ?: 1) <= 1) "movie" else "series"
}

@Serializable
internal data class AniListEntry(
    val id: Int,
    val status: AniListStatus,
    val progress: Int = 0,
    val updatedAt: Long = 0,
    val score: Double = 0.0,
    val media: AniListMedia,
)

@Serializable
internal enum class AniListStatus {
    CURRENT, PLANNING, COMPLETED, DROPPED, PAUSED, REPEATING;

    val key: String get() = "anilist:status:${name.lowercase()}"
}

@Serializable
private data class AniListPage(val pageInfo: AniListPageInfo, val mediaList: List<AniListEntry>)

@Serializable
private data class AniListPageInfo(val hasNextPage: Boolean)

internal class AniListRequestException(val status: Int) : Exception("AniList request failed ($status)")

internal object AniListApi {
    private val client by lazy(::createApiHttpClient)
    private val json = Json { ignoreUnknownKeys = true }
    private const val mediaFields = "id idMal episodes format title { userPreferred romaji } coverImage { large } bannerImage siteUrl seasonYear"
    private const val entryFields = "id status progress updatedAt score media { $mediaFields }"

    suspend fun viewer(token: String): AniListUser =
        json.decodeFromJsonElement(request(token, "query { Viewer { id name } }")["Viewer"] ?: error("AniList viewer missing"))

    suspend fun list(token: String, userId: Int): List<AniListEntry> = buildList {
        var page = 1
        do {
            val data = request(token, """
                query(${'$'}userId: Int!, ${'$'}page: Int!) {
                  Page(page: ${'$'}page, perPage: 50) {
                    pageInfo { hasNextPage }
                    mediaList(userId: ${'$'}userId, type: ANIME, sort: UPDATED_TIME_DESC) { $entryFields }
                  }
                }
            """.trimIndent(), buildJsonObject {
                put("userId", userId)
                put("page", page)
            })
            val result = json.decodeFromJsonElement<AniListPage>(data.getValue("Page"))
            addAll(result.mediaList)
            page++
        } while (result.pageInfo.hasNextPage && result.mediaList.isNotEmpty())
    }.distinctBy { it.media.id }

    suspend fun currentEntry(token: String, id: Int): AniListEntry? {
        val data = request(token, """
            query(${'$'}id: Int!) { Media(id: ${'$'}id, type: ANIME) { mediaListEntry { $entryFields } } }
        """.trimIndent(), buildJsonObject { put("id", id) })
        val entry = data["Media"]?.jsonObject?.get("mediaListEntry")
        return entry?.takeUnless { it == kotlinx.serialization.json.JsonNull }?.let { json.decodeFromJsonElement(it) }
    }

    suspend fun media(token: String, id: Int): AniListMedia =
        json.decodeFromJsonElement(
            request(token, """
                query(${'$'}id: Int!) { Media(id: ${'$'}id, type: ANIME) { $mediaFields } }
            """.trimIndent(), buildJsonObject { put("id", id) }).getValue("Media"),
        )

    suspend fun save(token: String, id: Int, status: AniListStatus?, progress: Int?): AniListEntry =
        json.decodeFromJsonElement(
            request(token, """
                mutation(${'$'}mediaId: Int!, ${'$'}status: MediaListStatus, ${'$'}progress: Int) {
                  SaveMediaListEntry(mediaId: ${'$'}mediaId, status: ${'$'}status, progress: ${'$'}progress) { $entryFields }
                }
            """.trimIndent(), buildJsonObject {
                put("mediaId", id)
                status?.let { put("status", it.name) }
                progress?.let { put("progress", it) }
            }).getValue("SaveMediaListEntry"),
        )

    suspend fun delete(token: String, entryId: Int) {
        val data = request(token, """
            mutation(${'$'}id: Int!) { DeleteMediaListEntry(id: ${'$'}id) { deleted } }
        """.trimIndent(), buildJsonObject { put("id", entryId) })
        check(data["DeleteMediaListEntry"]?.jsonObject?.get("deleted")?.jsonPrimitive?.content == "true") {
            "AniList did not delete the list entry"
        }
    }

    private suspend fun request(token: String, query: String, variables: JsonObject = buildJsonObject {}): JsonObject =
        client.prepareRequest("https://graphql.anilist.co") {
            method = HttpMethod.Post
            header("Authorization", "Bearer $token")
            header("Content-Type", "application/json")
            header("Accept", "application/json")
            header("User-Agent", "Anivio")
            setBody(buildJsonObject {
                put("query", query)
                put("variables", variables)
            }.toString())
        }.execute { response ->
            val status = response.status.value
            if (status !in 200..299) throw AniListRequestException(status)
            val body = readBoundedResponseBody(response.bodyAsChannel(), response.contentLength())
            val envelope = json.parseToJsonElement(body).jsonObject
            val error = envelope["errors"]?.jsonArray?.firstOrNull()?.jsonObject
            if (error != null) throw AniListRequestException(error["status"]?.jsonPrimitive?.intOrNull ?: status)
            envelope.getValue("data").jsonObject
        }
}
