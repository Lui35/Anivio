package com.nuvio.app.features.player.skip

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal data class SkipDbResponse(val segments: Map<String, SkipDbSegment?>) {
    fun intervals(movie: Boolean): List<SkipInterval> = segments.mapNotNull { (type, segment) ->
        if (segment == null || segment.match == "out-of-range") return@mapNotNull null
        if (segment.startMs < 0 || segment.endMs <= segment.startMs) return@mapNotNull null
        val kind = when (type) {
            "intro", "recap", "preview" -> type
            "outro" -> if (movie) "movie-credits" else "outro"
            else -> return@mapNotNull null
        }
        SkipInterval(segment.startMs / 1000.0, segment.endMs / 1000.0, kind, "skipdb")
    }
}

@Serializable
internal data class SkipDbSegment(
    @SerialName("start_ms") val startMs: Long,
    @SerialName("end_ms") val endMs: Long,
    val match: String? = null,
)
