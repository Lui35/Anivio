package com.nuvio.app.features.player

import com.nuvio.app.features.player.skip.SkipInterval
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock

internal expect object EpisodeCacheFiles {
    fun read(slot: String): String?
    fun write(slot: String, text: String)
}

@Serializable
internal data class EpisodeCacheEntry<T>(val key: String, val saved: Long, val value: T) {
    fun validFor(expected: String, now: Long, lifetime: Long): Boolean =
        expected == key && now - saved in 0..lifetime
}

// Fixed slot counts bound disk usage. A collision evicts an entry, never returns another show's data.
internal object EpisodeCache {
    const val DAY = 86_400_000L
    const val FALLBACK = 30 * DAY
    val json = Json { ignoreUnknownKeys = true }

    fun slot(key: String): String {
        val group = key.substringBefore(':')
        val count = when (group) {
            "series" -> 16
            "markers" -> 256
            "filler" -> 256
            "mapping" -> 128
            "classification" -> 256
            else -> 128
        }
        return "v1-$group-${key.hashCode().mod(count)}"
    }

    suspend inline fun <reified T> read(key: String, lifetime: Long = DAY): T? = withContext(Dispatchers.IO) {
        runCatching {
            val text = EpisodeCacheFiles.read(slot(key)) ?: return@runCatching null
            val entry = json.decodeFromString<EpisodeCacheEntry<T>>(text)
            entry.takeIf { it.validFor(key, Clock.System.now().toEpochMilliseconds(), lifetime) }?.value
        }.getOrNull()
    }

    suspend inline fun <reified T> write(key: String, value: T) = withContext(Dispatchers.IO) {
        runCatching {
            val text = json.encodeToString(EpisodeCacheEntry(key, Clock.System.now().toEpochMilliseconds(), value))
            val limit = if (key.startsWith("series:")) 1_048_576 else 32_768
            if (text.encodeToByteArray().size <= limit) EpisodeCacheFiles.write(slot(key), text)
        }
        Unit
    }
}

@Serializable
internal data class EpisodeMarkers(val duration: Int, val intervals: List<SkipInterval>) {
    // Prefetch has no stream duration. Never reuse a known, different cut.
    fun matches(seconds: Int) = duration == 0 || seconds == 0 || kotlin.math.abs(duration - seconds) <= 2
}

internal fun markerKey(profile: Int, parent: String, season: Int?, episode: Int?, video: String?, animeSkip: Boolean) =
    "markers:$profile:$parent:$season:$episode:$video:$animeSkip"
