package com.nuvio.app.features.home

internal const val ANIME_KITSU_MANIFEST = "https://anime-kitsu.strem.fun/manifest.json"

internal fun isAnimeContent(type: String, id: String, genres: List<String> = emptyList()): Boolean =
    type.equals("anime", ignoreCase = true) ||
        genres.any { it.equals("anime", ignoreCase = true) } ||
        id.substringBefore(':').lowercase() in animeIdPrefixes && ':' in id

private val animeIdPrefixes = setOf("kitsu", "mal", "anilist", "anidb")

internal fun MetaPreview.isAnime(): Boolean = isAnimeContent(type, id, genres)

internal fun HomeCatalogSection.animePreview(): HomeCatalogSection? {
    val anime = items.filter(MetaPreview::isAnime)
    if (anime.isEmpty()) return null
    val animeCatalog = items.all { it.type.equals("anime", ignoreCase = true) } &&
        target.contentType.equals("anime", ignoreCase = true)
    return if (animeCatalog) this else copy(items = anime, availableItemCount = anime.size, hasMore = false)
}
