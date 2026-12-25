package com.nuvio.app.features.player

import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.pccompanion.PcCompanionClient
import com.nuvio.app.features.pccompanion.PcCompanionRepository
import com.nuvio.app.features.pccompanion.PcCompanionUiState
import com.nuvio.app.features.pccompanion.PcHandoffPayload
import com.nuvio.app.features.pccompanion.PcSyncProgressPayload
import com.nuvio.app.features.servers.ServerStreams
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Clock

private val ANIME_ID_PREFIXES = setOf("mal", "kitsu", "anilist", "anidb")

internal fun String.isPcCompanionPlaylistUrl(): Boolean =
    contains("/api/sessions/") && substringBefore('?').endsWith("playlist.m3u8", ignoreCase = true)

internal fun PlayerScreenRuntime.isLikelyAnimeContent(): Boolean {
    val prefix = parentMetaId.substringBefore(':').lowercase()
    if (prefix in ANIME_ID_PREFIXES) return true
    if (contentType.equals("anime", ignoreCase = true)) return true
    return playerMeta?.genres?.any { genre ->
        genre.equals("Anime", ignoreCase = true) || genre.equals("Animation", ignoreCase = true)
    } == true
}

internal fun PlayerScreenRuntime.isPcEnhanceEligible(
    companionUiState: PcCompanionUiState = PcCompanionRepository.snapshot(),
): Boolean {
    if (!companionUiState.isPaired) return false
    val candidateUrl = pcOriginalDirectUrl ?: activeSourceUrl
    val isHttp = candidateUrl.startsWith("http://", ignoreCase = true) ||
        candidateUrl.startsWith("https://", ignoreCase = true)
    if (!isHttp) return false
    if (activeTorrentInfoHash != null) return false
    if (activeStream?.behaviorHints?.clearKeys != null) return false
    if (ServerStreams.isServerSourceId(activeProviderAddonId)) return false
    return true
}

internal fun PlayerScreenRuntime.buildPcEnhanceTitle(): String =
    if (activeSeasonNumber != null && activeEpisodeNumber != null) {
        "$title S${activeSeasonNumber}E${activeEpisodeNumber}"
    } else {
        title
    }

internal fun PlayerScreenRuntime.buildPcMediaCacheKey(): String =
    listOfNotNull(
        parentMetaId.takeIf { it.isNotBlank() },
        activeVideoId?.takeIf { it.isNotBlank() },
        activeSeasonNumber?.toString(),
        activeEpisodeNumber?.toString(),
        activeStreamTitle.takeIf { it.isNotBlank() },
        activeProviderName.takeIf { it.isNotBlank() },
    ).joinToString("|")

internal fun PlayerScreenRuntime.resolvedPreferredPcAudioLanguages(): List<String> {
    val activeLang = audioTracks.firstOrNull { it.index == selectedAudioIndex }?.language
        ?.trim()?.takeIf { it.isNotBlank() }
    return (listOfNotNull(activeLang) + preferredAudioLanguageTargets)
        .map { it.trim().lowercase() }
        .filter { it.isNotBlank() }
        .distinct()
}

internal fun PlayerScreenRuntime.closeActivePcEnhanceSession(
    clearOriginalState: Boolean = true,
    keepCache: Boolean = true,
) {
    pcEnhanceJob?.cancel()
    pcEnhanceJob = null
    pcEnhanceLoading = false
    val sid = pcEnhanceSessionId
    val baseUrl = pcEnhanceBaseUrl
    pcEnhanceSessionId = null
    pcEnhanceBaseUrl = null
    if (!sid.isNullOrBlank() && !baseUrl.isNullOrBlank()) {
        PcCompanionRepository.closeSessionAsync(baseUrl = baseUrl, sessionId = sid, keepCache = keepCache)
    }
    if (clearOriginalState) {
        pcEnhanceActive = false
        pcOriginalDirectUrl = null
        pcOriginalHeaders = emptyMap()
        pcOriginalStreamType = null
    }
}

internal fun PlayerScreenRuntime.togglePcEnhance() {
    if (pcEnhanceLoading) {
        pcEnhanceJob?.cancel()
        pcEnhanceJob = null
        pcEnhanceLoading = false
        pcEnhancePendingAutoStart = false
        return
    }
    if (pcEnhanceActive) {
        val resumePosMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: activeInitialPositionMs
        val origUrl = pcOriginalDirectUrl
        val origHeaders = pcOriginalHeaders
        val origType = pcOriginalStreamType
        pcEnhancePendingAutoStart = false
        closeActivePcEnhanceSession(clearOriginalState = true)
        if (!origUrl.isNullOrBlank()) {
            activeSourceUrl = origUrl
            activeSourceHeaders = origHeaders
            activeStreamType = origType
            activeInitialPositionMs = resumePosMs
            activeInitialProgressFraction = null
            controlsVisible = true
            NuvioToastController.show("Switched back to original stream")
        }
        return
    }
    val sourceToEnhance = (pcOriginalDirectUrl ?: activeSourceUrl).takeIf {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    } ?: return
    val headersToUse = pcOriginalHeaders.ifEmpty { activeSourceHeaders }
    val streamTypeToSave = if (pcOriginalDirectUrl != null) pcOriginalStreamType else activeStreamType
    startPcEnhanceSessionForUrl(
        sourceUrl = sourceToEnhance,
        sourceHeaders = headersToUse,
        sourceStreamType = streamTypeToSave,
        silentOnFailure = false,
    )
}

internal fun PlayerScreenRuntime.startPcEnhanceSessionForUrl(
    sourceUrl: String,
    sourceHeaders: Map<String, String>,
    sourceStreamType: String?,
    silentOnFailure: Boolean,
) {
    val initialState = PcCompanionRepository.snapshot()
    if (!initialState.isPaired) return
    if (sourceUrl.isPcCompanionPlaylistUrl()) return

    pcEnhanceJob?.cancel()
    pcEnhanceJob = scope.launch {
        pcEnhanceLoading = true
        try {
            val state = PcCompanionRepository.snapshot()
            if (!state.isPaired) {
                pcEnhanceLoading = false
                return@launch
            }
            if (!silentOnFailure) {
                NuvioToastController.show("Connecting to ${state.serverName.ifBlank { "Home PC" }}…")
            }
            val baseUrl = PcCompanionClient.resolveReachableEndpoint(
                endpoints = state.endpoints,
                token = state.deviceToken,
                preferredUrl = state.lastReachableUrl,
            )
            if (baseUrl == null) {
                pcEnhanceLoading = false
                if (!silentOnFailure) {
                    NuvioToastController.show("PC unreachable — check Wi-Fi or Windows Hotspot")
                }
                return@launch
            }
            val capturedPosMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: activeInitialPositionMs
            val capturedDurationSec = playbackSnapshot.durationMs.takeIf { it > 10_000L }?.let { it / 1000.0 }
            val startSec = if (capturedPosMs > 0L) capturedPosMs / 1000.0 else 0.0
            val session = PcCompanionClient.startSession(
                baseUrl = baseUrl,
                token = state.deviceToken,
                streamUrl = sourceUrl,
                headers = sourceHeaders,
                title = buildPcEnhanceTitle(),
                startSeconds = startSec,
                durationSeconds = capturedDurationSec,
                preset = state.preset,
                resolution = state.resolution,
                bitrateKbps = PcCompanionRepository.effectiveBitrateKbps(state),
                mediaKey = buildPcMediaCacheKey(),
                preferredAudio = resolvedPreferredPcAudioLanguages(),
            )
            if (activeSourceUrl != sourceUrl && activeSourceUrl != session.playlistUrl) {
                PcCompanionRepository.closeSessionAsync(session.baseUrl, session.sessionId, keepCache = true)
                pcEnhanceLoading = false
                return@launch
            }
            val oldSid = pcEnhanceSessionId
            val oldBase = pcEnhanceBaseUrl
            if (!oldSid.isNullOrBlank() && !oldBase.isNullOrBlank() && oldSid != session.sessionId) {
                PcCompanionRepository.closeSessionAsync(oldBase, oldSid, keepCache = true)
            }
            val latestPosMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: capturedPosMs
            pcOriginalDirectUrl = sourceUrl
            pcOriginalHeaders = sourceHeaders
            pcOriginalStreamType = sourceStreamType
            pcEnhanceSessionId = session.sessionId
            pcEnhanceBaseUrl = session.baseUrl
            pcEnhanceActive = true
            pcEnhanceLoading = false
            pcEnhancePendingAutoStart = false
            activeSourceUrl = session.playlistUrl
            activeSourceHeaders = emptyMap()
            activeStreamType = "hls"
            if (latestPosMs > 0L) {
                activeInitialPositionMs = latestPosMs
                activeInitialProgressFraction = null
            }
            NuvioToastController.show("PC Anime4K: ${state.preset.label} · ${state.resolution.label}")
        } catch (cancel: CancellationException) {
            pcEnhanceLoading = false
            throw cancel
        } catch (error: Exception) {
            pcEnhanceLoading = false
            if (!silentOnFailure) {
                NuvioToastController.show("PC Anime4K failed: ${error.message ?: "unknown error"}")
            }
        }
    }
}

internal fun PlayerScreenRuntime.tryRecoverFromPcEnhanceError(): Boolean {
    if (!pcEnhanceActive) return false
    val origUrl = pcOriginalDirectUrl ?: return false
    val origHeaders = pcOriginalHeaders
    val origType = pcOriginalStreamType
    val resumeMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: activeInitialPositionMs
    pcEnhancePendingAutoStart = false
    closeActivePcEnhanceSession(clearOriginalState = true)
    activeSourceUrl = origUrl
    activeSourceHeaders = origHeaders
    activeStreamType = origType
    activeInitialPositionMs = resumeMs
    activeInitialProgressFraction = null
    errorMessage = null
    NuvioToastController.show("PC connection lost — resumed original stream")
    return true
}

internal fun PlayerScreenRuntime.extractAniListId(): Int? {
    val id = parentMetaId.trim()
    return if (id.startsWith("anilist:", ignoreCase = true)) {
        id.substringAfter(':').substringBefore(':').toIntOrNull()
    } else {
        null
    }
}

internal fun PlayerScreenRuntime.buildPcSyncProgressPayload(completed: Boolean = false): PcSyncProgressPayload? {
    val url = pcOriginalDirectUrl ?: activeSourceUrl
    if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
        return null
    }
    val headers = pcOriginalHeaders.ifEmpty { activeSourceHeaders }
    val ep = activeEpisodeNumber ?: 1
    val key = if (parentMetaId.isNotBlank()) "$parentMetaId|e$ep" else buildPcMediaCacheKey()
    if (key.isBlank()) return null
    val posMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: activeInitialPositionMs
    val durMs = playbackSnapshot.durationMs.coerceAtLeast(0L)
    return PcSyncProgressPayload(
        mediaKey = key,
        parentMetaId = parentMetaId,
        anilistId = extractAniListId(),
        title = title,
        poster = playerMeta?.poster.orEmpty(),
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
        episodeTitle = episodeTitle.orEmpty(),
        positionMs = posMs,
        durationMs = durMs,
        streamUrl = url,
        headers = headers,
        source = "mobile",
        completed = completed,
        updatedAtMs = Clock.System.now().toEpochMilliseconds(),
    )
}

internal fun PlayerScreenRuntime.syncCurrentProgressToPc(force: Boolean = false) {
    if (!PcCompanionRepository.snapshot().isPaired) return
    val payload = buildPcSyncProgressPayload(completed = isCurrentPlaybackAtEndingOrComplete()) ?: return
    PcCompanionRepository.syncProgressToPcAsync(payload, force = force)
}

internal fun PlayerScreenRuntime.continueOnPc() {
    val state = PcCompanionRepository.snapshot()
    if (!state.isPaired) {
        NuvioToastController.show("Pair with your PC first in Settings")
        return
    }
    val url = (pcOriginalDirectUrl ?: activeSourceUrl).takeIf {
        it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
    } ?: run {
        NuvioToastController.show("This stream cannot be handed off to PC")
        return
    }
    val headers = pcOriginalHeaders.ifEmpty { activeSourceHeaders }
    val posMs = playbackSnapshot.positionMs.takeIf { it > 0L } ?: activeInitialPositionMs
    val durMs = playbackSnapshot.durationMs.coerceAtLeast(0L)
    val ep = activeEpisodeNumber ?: 1
    val key = if (parentMetaId.isNotBlank()) "$parentMetaId|e$ep" else buildPcMediaCacheKey()
    // Pause locally so both devices don't play audio simultaneously
    if (playbackSnapshot.isPlaying) {
        togglePlayback()
    }
    scope.launch {
        NuvioToastController.show("Sending to ${state.serverName.ifBlank { "PC" }}…")
        val res = PcCompanionRepository.handoffToPc(
            PcHandoffPayload(
                mediaKey = key,
                parentMetaId = parentMetaId,
                anilistId = extractAniListId(),
                title = title,
                poster = playerMeta?.poster.orEmpty(),
                season = activeSeasonNumber,
                episode = activeEpisodeNumber,
                episodeTitle = episodeTitle.orEmpty(),
                positionMs = posMs,
                durationMs = durMs,
                streamUrl = url,
                headers = headers,
                updatedAtMs = Clock.System.now().toEpochMilliseconds(),
            ),
        )
        NuvioToastController.show(res.getOrElse { it.message ?: "Failed to continue on PC" })
    }
}
