package com.nuvio.app.features.player

import com.nuvio.app.core.i18n.localizedSeasonEpisodeCode
import com.nuvio.app.core.network.NetworkCondition
import com.nuvio.app.core.network.NetworkStatusRepository
import com.nuvio.app.core.ui.LocalFold
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.features.party.PartyRepository
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.shuffle.EpisodeShuffleRepository
import com.nuvio.app.features.shuffle.ShuffleSurface
import com.nuvio.app.features.shuffle.watchedShuffleEpisodes
import com.nuvio.app.features.shuffle.shuffleEpisodeProgress
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import com.nuvio.app.features.watching.domain.isShortPlaceholderDuration
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.nuvio.app.features.addons.AddonPlayerAction
import com.nuvio.app.features.details.AnimeEpisodeClassification
import com.nuvio.app.features.details.classification
import com.nuvio.app.features.details.needsClassification
import com.nuvio.app.features.details.AnimeFillerRepository
import com.nuvio.app.features.details.MetaDetailsRepository
import com.nuvio.app.features.details.MetaVideo
import com.nuvio.app.features.details.animeEpisodeNumber
import com.nuvio.app.features.details.animeEpisodePage
import com.nuvio.app.features.p2p.P2pSettingsRepository
import com.nuvio.app.features.p2p.P2pStreamRequest
import com.nuvio.app.features.p2p.P2pStreamingEngine
import com.nuvio.app.features.p2p.P2pStreamingState
import com.nuvio.app.features.pccompanion.PcCompanionRepository
import com.nuvio.app.features.player.skip.NextEpisodeFillerMode
import com.nuvio.app.features.player.skip.NextEpisodeInfo
import com.nuvio.app.features.player.skip.PlayerNextEpisodeRules
import com.nuvio.app.features.player.skip.SimklIdResolver
import com.nuvio.app.features.player.skip.SkipIntroRepository
import com.nuvio.app.features.player.skip.segmentCategory
import com.nuvio.app.features.player.skip.shouldAutoSkip
import com.nuvio.app.features.player.skip.internalSkipAction
import com.nuvio.app.features.player.skip.intervalsAtSeekPositions
import com.nuvio.app.features.servers.ServerPlayback
import com.nuvio.app.features.servers.ServerStreams
import com.nuvio.app.features.streams.BingeGroupCacheRepository
import com.nuvio.app.features.streams.StreamLinkCacheRepository
import com.nuvio.app.features.debrid.DirectDebridPlayableResult
import com.nuvio.app.features.debrid.DirectDebridPlaybackResolver
import com.nuvio.app.features.streams.StreamItem
import com.nuvio.app.features.streams.hasLikelyExpiringPlaybackCredentials
import com.nuvio.app.features.tracking.TrackingScrobbleAction
import com.nuvio.app.features.usenet.UsenetPlayback
import com.nuvio.app.features.watchprogress.WatchProgressRepository
import com.nuvio.app.features.watchprogress.buildPlaybackVideoId
import com.nuvio.app.features.watching.application.WatchingState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.getString

private const val SKIP_INTERVAL_RESOLVE_TIMEOUT_MS = 11_000L

/**
 * Coarse view of the playback snapshot. The engine publishes a snapshot every 250ms, while the
 * effects below only care about the state flags and about the position at second granularity.
 */
private data class PlayerSnapshotSignals(
    val isPlaying: Boolean,
    val isLoading: Boolean,
    val isEnded: Boolean,
    val durationMs: Long,
    val positionSeconds: Long,
)

/**
 * True when the app already knows it has no usable connection. Unknown/Checking states are
 * treated as "not offline" so we never suppress work we are not sure about.
 */
internal fun isNetworkOffline(): Boolean =
    NetworkStatusRepository.uiState.value.condition == NetworkCondition.NoInternet

@Composable
private fun rememberNetworkCondition(): NetworkCondition {
    val uiState by remember { NetworkStatusRepository.uiState }.collectAsStateWithLifecycle()
    return uiState.condition
}

@Composable
internal fun PlayerScreenRuntime.BindPlayerRuntimeEffects() {
    val networkCondition = rememberNetworkCondition()
    val pcCompanionUiState by remember {
        PcCompanionRepository.ensureLoaded()
        PcCompanionRepository.uiState
    }.collectAsStateWithLifecycle()

    LaunchedEffect(
        activeSourceUrl,
        pcCompanionUiState.autoEnhanceAnime,
        pcCompanionUiState.isPaired,
        playerMeta?.genres,
        activeTorrentInfoHash,
        pcEnhancePendingAutoStart,
    ) {
        val url = activeSourceUrl
        if (url.isPcCompanionPlaylistUrl()) return@LaunchedEffect
        if (pcEnhanceActive || pcEnhanceLoading) return@LaunchedEffect
        if (!isPcEnhanceEligible(pcCompanionUiState)) return@LaunchedEffect
        val shouldAutoStart = pcEnhancePendingAutoStart ||
            (pcCompanionUiState.autoEnhanceAnime && isLikelyAnimeContent() && pcAutoEnhanceTriedForUrl != url)
        if (!shouldAutoStart) return@LaunchedEffect
        pcAutoEnhanceTriedForUrl = url
        pcEnhancePendingAutoStart = false
        startPcEnhanceSessionForUrl(
            sourceUrl = url,
            sourceHeaders = activeSourceHeaders,
            sourceStreamType = activeStreamType,
            silentOnFailure = true,
        )
    }
    val currentFeedback = liveGestureFeedback ?: gestureFeedback
    LaunchedEffect(currentFeedback) {
        if (currentFeedback != null) {
            renderedGestureFeedback = currentFeedback
        }
    }

    val seriesKey = "series:$profileId:$parentMetaType:$parentMetaId"
    LaunchedEffect(seriesKey, networkCondition) {
        val memory = MetaDetailsRepository.peek(parentMetaType, parentMetaId)
        if (memory != null) playerMeta = memory
        if (memory != null && memory.videos.isNotEmpty()) {
            playerMetaVideos = memory.videos
        } else {
            if (playerMetaVideos.isEmpty()) {
                val saved = EpisodeCache.read<List<MetaVideo>>(seriesKey, EpisodeCache.FALLBACK)
                if (playerMetaVideos.isEmpty() && saved != null) playerMetaVideos = saved
            }
            if (!isNetworkOffline()) {
                MetaDetailsRepository.fetch(parentMetaType, parentMetaId)?.let { meta ->
                    playerMeta = meta
                    if (meta.videos.isNotEmpty()) playerMetaVideos = meta.videos
                }
            }
        }
    }

    LaunchedEffect(seriesKey, playerMeta) {
        val meta = matchingPlayerMeta() ?: return@LaunchedEffect
        if (meta.videos.isNotEmpty()) EpisodeCache.write(seriesKey, meta.videos)
    }

    LaunchedEffect(metaUiState.meta, parentMetaType, parentMetaId) {
        val currentMeta = metaUiState.meta ?: return@LaunchedEffect
        if (isMetaMatchingParent(currentMeta, parentMetaType, parentMetaId)) {
            playerMeta = currentMeta
            if (currentMeta.videos.isNotEmpty()) playerMetaVideos = currentMeta.videos
        }
    }

    LaunchedEffect(currentStreamBingeGroup, currentStreamFilename, currentStreamInfoHash, parentMetaId) {
        val bg = currentStreamBingeGroup
        if (bg != null && parentMetaId.isNotBlank()) {
            BingeGroupCacheRepository.save(parentMetaId, bg, currentStreamFilename, currentStreamInfoHash)
        }
    }

    LaunchedEffect(activePlaybackKey, activeSourceUrl, activeSourceAudioUrl, activeSourceHeaders, activeSourceResponseHeaders) {
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        playbackSnapshotKey = null
        cancelNextEpisodeAutoPlay()
        isScrubbingTimeline = false
        scrubbingPositionMs = null
        liveGestureFeedback = null
        renderedGestureFeedback = null
        lockedOverlayVisible = false
        credentialRefreshJob?.cancel()
        credentialRefreshJob = null
        credentialRefreshAttemptedSourceUrl = null
        initialLoadCompleted = false
        lastProgressPersistEpochMs = 0L
        previousIsPlaying = false
        pendingSeekScrobbleRestart = false
        seekProgressSyncJob?.cancel()
        seekProgressSyncJob = null
        accumulatedSeekResetJob?.cancel()
        accumulatedSeekResetJob = null
        accumulatedSeekState = null
        speedBoostRestoreSpeed = null
        preferredAudioSelectionApplied = false
        appliedAudioPreferences = null
        preferredSubtitleSelectionApplied = false
        isUserExplicitAudioSelection = false
        isUserExplicitSubtitleSelection = false
        hasScannedTextTracksOnce = false
        selectedSubtitleIndex = -1
        selectedAddonSubtitleId = null
        useCustomSubtitles = false
        showSourcesPanel = false
        showEpisodesPanel = false
        showChaptersPanel = false
        chapters = emptyList()
        chaptersLoadedForSourceUrl = null
        clearChapterSkipState()
        episodeStreamsPanelState = EpisodeStreamsPanelState()
        PlayerStreamsRepository.clearEpisodeStreams()
        resetAddonSubtitlesIfSourceChanged()
        WatchProgressRepository.ensureLoaded()

        // A source that does not finish loading within the configured time counts as failed when
        // falling back to the next source. It has an effect only where that fallback applies.
        val startupTimeoutSeconds = playerSettingsUiState.streamAutoPlayFallbackStartupTimeoutSeconds
        delay(startupTimeoutSeconds * 1_000L)
        if (!initialLoadCompleted && errorMessage == null) {
            tryFallbackToNextSourceAfterError(
                getString(Res.string.player_error_source_startup_timeout, startupTimeoutSeconds),
            )
        }
    }

    LaunchedEffect(
        activeTorrentInfoHash,
        activeTorrentFileIdx,
        activeTorrentFilename,
        activeTorrentTrackers,
        p2pSettingsUiState.p2pEnabled,
    ) {
        val infoHash = activeTorrentInfoHash
        if (infoHash == null) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }
        if (!P2pSettingsRepository.isVisible || !p2pSettingsUiState.p2pEnabled) {
            p2pResolvedSourceUrl = null
            P2pStreamingEngine.stopStream()
            return@LaunchedEffect
        }

        p2pResolvedSourceUrl = null
        val requestedFileIdx = activeTorrentFileIdx
        val requestedFilename = activeTorrentFilename
        val requestedTrackers = activeTorrentTrackers
        errorMessage = null
        playerController = null
        playerControllerSourceUrl = null
        playbackSnapshot = PlayerPlaybackSnapshot()
        initialLoadCompleted = false

        try {
            val localUrl = P2pStreamingEngine.startStream(
                P2pStreamRequest(
                    infoHash = infoHash,
                    fileIdx = requestedFileIdx,
                    filename = requestedFilename,
                    trackers = requestedTrackers,
                ),
            )
            if (activeTorrentInfoHash == infoHash && activeTorrentFileIdx == requestedFileIdx) {
                activeSourceAudioUrl = null
                activeSourceHeaders = emptyMap()
                activeSourceResponseHeaders = emptyMap()
                p2pResolvedSourceUrl = localUrl
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            errorMessage = getString(
                Res.string.player_error_failed_start_torrent,
                error.message ?: genericUnknownLabel,
            )
            controlsVisible = !playerControlsLocked
            initialLoadCompleted = true
        }
    }

    LaunchedEffect(p2pStreamingState, activeTorrentInfoHash) {
        val state = p2pStreamingState
        if (activeTorrentInfoHash != null && state is P2pStreamingState.Error) {
            p2pResolvedSourceUrl = null
            playerController = null
            playerControllerSourceUrl = null
            playbackSnapshot = PlayerPlaybackSnapshot()
            initialLoadCompleted = true
            errorMessage = getString(Res.string.player_error_torrent, state.message)
            controlsVisible = !playerControlsLocked
        }
    }

    LaunchedEffect(playbackSession.videoId) {
        subtitleDelayMs = PlayerTrackPreferenceStorage.loadSubtitleDelayMs(playbackSession.videoId) ?: 0
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    LaunchedEffect(playerController, subtitleDelayMs) {
        playerController?.setSubtitleDelayMs(subtitleDelayMs)
    }

    BindAudioDelayEffects()
    BindAudioAmplificationEffects()
    BindNightModeEffects()

    LaunchedEffect(selectedAddonSubtitleId, useCustomSubtitles, activeSourceUrl) {
        subtitleAutoSyncState = SubtitleAutoSyncUiState()
    }

    val activeStyle = activeSubtitleStyle
    LaunchedEffect(playerController, activeStyle) {
        playerController?.applySubtitleStyle(activeStyle)
    }

    val subtitlePreferenceKey = listOf(
        playerSettingsUiState.preferredSubtitleLanguage,
        playerSettingsUiState.secondaryPreferredSubtitleLanguage.orEmpty(),
        subtitleStyle.useForcedSubtitles,
    ).joinToString("|")
    var lastSubtitlePreferenceKey by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        playerController,
        subtitlePreferenceKey,
        preferredSubtitleSelectionApplied,
        selectedSubtitleIndex,
        selectedAddonSubtitleId,
        useCustomSubtitles,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        val preferenceChanged = lastSubtitlePreferenceKey != null &&
            lastSubtitlePreferenceKey != subtitlePreferenceKey
        lastSubtitlePreferenceKey = subtitlePreferenceKey

        controller.applySubtitlePreferences(
            preferredLanguage = playerSettingsUiState.preferredSubtitleLanguage,
            secondaryPreferredLanguage = playerSettingsUiState.secondaryPreferredSubtitleLanguage,
            useForcedSubtitles = subtitleStyle.useForcedSubtitles,
            autoSelectionApplied = preferredSubtitleSelectionApplied,
            hasActiveSubtitle = selectedSubtitleIndex >= 0 || selectedAddonSubtitleId != null,
            useCustomSubtitles = useCustomSubtitles,
        )

        if (preferenceChanged) {
            preferredSubtitleSelectionApplied = false
            refreshTracks()
        }
    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        activeSourceUrl,
        title,
        activeStreamTitle,
        activeSeasonNumber,
        activeEpisodeNumber,
        activeEpisodeTitle,
        poster,
        background,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        controller.updateNowPlayingMetadata(buildNowPlayingInfo())
    }

    LaunchedEffect(
        activeSourceUrl,
        p2pResolvedSourceUrl,
        addonSubtitleFetchKey,
        networkCondition,
    ) {
        if (activeSourceUrl.startsWith("file:") && externalSubtitles.isNotEmpty()) return@LaunchedEffect
        val fetchKey = addonSubtitleFetchKey ?: return@LaunchedEffect
        // For P2P streams, wait until the local engine URL is available before
        // triggering the fetch so that hash computation can use the real HTTP URL.
        if (activeTorrentInfoHash != null && p2pResolvedSourceUrl == null) return@LaunchedEffect
        val effectiveFetchKey = if (p2pResolvedSourceUrl != null) "$fetchKey|p2p" else fetchKey
        if (autoFetchedAddonSubtitlesForKey == effectiveFetchKey) return@LaunchedEffect
        // Offline: leave the key unset so the fetch can run once connectivity returns.
        if (isNetworkOffline()) return@LaunchedEffect
        autoFetchedAddonSubtitlesForKey = effectiveFetchKey
        fetchAddonSubtitlesForActiveItem()
    }

    LaunchedEffect(playerController, playerControllerSourceUrl, activeSourceUrl, preferredAudioLanguageTargets) {
        if (playerControllerSourceUrl == activeSourceUrl) {
            applyPreferredAudioTrack(preferredAudioLanguageTargets)
        }
    }

    LaunchedEffect(activeSourceUrl, preferredAudioLanguageTargets) {
        refreshServerTracks()
        applyPreferredServerAudioTrack()
    }

    LaunchedEffect(playbackSnapshot.isLoading, playerController, preferredAudioLanguageTargets) {
        if (!playbackSnapshot.isLoading && playerController != null) {
            refreshTracks()
        }
    }

    LaunchedEffect(activePlaybackKey, playbackSnapshotKey, playbackSnapshot.isLoading, playerController, playerControllerSourceUrl, activeSourceUrl) {
        if (!playbackSnapshot.isLoading && playbackSnapshotKey == activePlaybackKey) {
            loadChaptersIfNeeded()
        }
    }

    LaunchedEffect(
        playerController,
        playbackSnapshot.isLoading,
        preferredAudioSelectionApplied,
        preferredSubtitleSelectionApplied,
        trackPreferenceRestoreApplied,
        addonSubtitles,
        isLoadingAddonSubtitles,
    ) {
        if (playerController == null || playbackSnapshot.isLoading) {
            return@LaunchedEffect
        }
        if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
            // Addon subtitles usually arrive after the first selection pass; one of them may rank higher.
            if (addonSubtitles.isNotEmpty() && !isLoadingAddonSubtitles) refreshTracks()
            return@LaunchedEffect
        }

        repeat(10) {
            refreshTracks()
            if (trackPreferenceRestoreApplied && preferredAudioSelectionApplied && preferredSubtitleSelectionApplied) {
                return@LaunchedEffect
            }
            delay(300)
        }
    }

    // A pending carry-over is re-applied as soon as the new engine exposes its tracks; poll
    // briefly, then give up.
    LaunchedEffect(playerController, pendingEngineSwitchTrackPreference != null) {
        if (playerController == null) return@LaunchedEffect
        if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect

        repeat(30) {
            refreshTracks()
            if (pendingEngineSwitchTrackPreference == null) return@LaunchedEffect
            delay(300)
        }

        val pending = pendingEngineSwitchTrackPreference ?: return@LaunchedEffect
        if (playerController?.playbackEngine == pending.targetEngine) {
            // The new engine never exposed a matching track: drop the carry-over.
            clearPendingEngineSwitchTrackPreference()
        }    }

    LaunchedEffect(
        playerController,
        playerControllerSourceUrl,
        playbackSnapshot.isLoading,
        playbackSnapshot.durationMs,
        activeInitialPositionMs,
        activeInitialProgressFraction,
        initialSeekApplied,
    ) {
        val controller = playerController ?: return@LaunchedEffect
        if (playerControllerSourceUrl != activeSourceUrl) return@LaunchedEffect
        if (initialSeekApplied || playbackSnapshot.isLoading) return@LaunchedEffect
        if (isPartySynced && PartyRepository.playback.value != null) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        val progressFraction = activeInitialProgressFraction
            ?.takeIf { it > 0f }
            ?.coerceIn(0f, 1f)
        val targetPositionMs = when {
            activeInitialPositionMs > 0L -> activeInitialPositionMs
            progressFraction != null && playbackSnapshot.durationMs > 0L -> {
                (playbackSnapshot.durationMs.toDouble() * progressFraction.toDouble()).toLong()
            }
            progressFraction != null -> return@LaunchedEffect
            else -> 0L
        }
        if (targetPositionMs <= 0L) {
            initialSeekApplied = true
            return@LaunchedEffect
        }

        controller.seekTo(targetPositionMs)
        initialSeekApplied = true
    }

    BindPlayerUiVisibilityEffects()
    BindPlayerMetadataAndSkipEffects()
    BindPartyEffects()

    ObservePlayerAppBackground {
        flushWatchProgress(
            if (isCurrentPlaybackAtEndingOrComplete()) {
                TrackingScrobbleAction.STOP
            } else {
                TrackingScrobbleAction.PAUSE
            },
        )
    }

    DisposableEffect(activeSourceUrl) {
        val effectSourceUrl = activeSourceUrl
        onDispose {
            ServerPlayback.stop(effectSourceUrl)
            // Only the session that still plays this URL is closed; a newer one keeps playing.
            UsenetPlayback.release(effectSourceUrl)
        }
    }

    DisposableEffect(playbackSession.videoId, activeSourceUrl, activeSourceAudioUrl) {
        val effectVideoId = playbackSession.videoId
        val effectSourceUrl = activeSourceUrl
        val effectSourceAudioUrl = activeSourceAudioUrl
        onDispose {
            if (
                playbackSession.videoId == effectVideoId &&
                activeSourceUrl == effectSourceUrl &&
                activeSourceAudioUrl == effectSourceAudioUrl
            ) {
                flushWatchProgress()
            }
        }
    }

    DisposableEffect(Unit) {
        PlayerStreamsRepository.pauseSearchForPlayback()
        onDispose {
            args.launchId?.let { launchId ->
                PlayerLaunchStore.update(launchId) { currentLaunch(it) }
                // The player is gone: release the launch payload once the restore window has
                // passed (a configuration change recreates the composition and the player
                // re-reads its launch from the store).
                PlayerLaunchStore.markExited(launchId)
            }
            playerController?.clearNowPlayingInfo()
            closeActivePcEnhanceSession(clearOriginalState = true)
            P2pStreamingEngine.shutdown()
            cancelNextEpisodePreload()
            PlayerStreamsRepository.clearAll()
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerUiVisibilityEffects() {
    val folded = LocalFold.current != null

    // The engine publishes a playback snapshot every 250ms. Reading the raw snapshot here
    // would restart these effects four times per second, so the state flags and the position
    // are read through a derived state that only changes when the values really change.
    val snapshotSignals by remember(this) {
        derivedStateOf {
            val snapshot = playbackSnapshot
            PlayerSnapshotSignals(
                isPlaying = snapshot.isPlaying,
                isLoading = snapshot.isLoading,
                isEnded = snapshot.isEnded,
                durationMs = snapshot.durationMs,
                positionSeconds = snapshot.positionMs / 1000L,
            )
        }
    }

    LaunchedEffect(
        folded,
        controlsVisible,
        controlsActivityTick,
        isScrubbingTimeline,
        isHoldingNextEpisode,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        showParentalGuide,
        errorMessage,
    ) {
        if (
            !controlsVisible ||
            isScrubbingTimeline ||
            isHoldingNextEpisode ||
            !playbackSnapshot.isPlaying ||
            playbackSnapshot.isLoading ||
            showParentalGuide ||
            errorMessage != null
        ) {
            return@LaunchedEffect
        }
        delay(if (folded) 5000 else 3500)
        controlsVisible = false
    }

    LaunchedEffect(playerControlsLocked, lockedOverlayVisible) {
        if (!playerControlsLocked || !lockedOverlayVisible) return@LaunchedEffect
        delay(PlayerLockedOverlayDurationMs)
        lockedOverlayVisible = false
    }

    LaunchedEffect(
        playerSettingsUiState.pauseOverlayEnabled,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.durationMs,
        errorMessage,
        stillWatchingCountdown != null,
    ) {
        pausedOverlayVisible = false
        if (!playerSettingsUiState.pauseOverlayEnabled || playbackSnapshot.isPlaying || playbackSnapshot.isLoading || playbackSnapshot.durationMs <= 0L || errorMessage != null ||
            stillWatchingCountdown != null
        ) {
            return@LaunchedEffect
        }
        delay(5000)
        pausedOverlayVisible = true
    }

    // Keyed on the position in whole seconds: the work below (server progress reporting, the
    // scrobble state machine and the 60s persist tick) does not need the 250ms resolution of
    // the engine snapshot, and restarting it that often steals time from the decoder.
    LaunchedEffect(
        snapshotSignals.positionSeconds,
        snapshotSignals.isPlaying,
        snapshotSignals.isLoading,
        snapshotSignals.isEnded,
        snapshotSignals.durationMs,
    ) {
        ServerPlayback.onPlaybackSnapshot(
            url = activeSourceUrl,
            positionMs = playbackSnapshot.positionMs,
            isPlaying = playbackSnapshot.isPlaying,
            isLoading = playbackSnapshot.isLoading,
            isEnded = playbackSnapshot.isEnded,
        )
        if (playbackSnapshot.isEnded) {
            flushWatchProgress(TrackingScrobbleAction.STOP)
            previousIsPlaying = false
            pendingSeekScrobbleRestart = false
            return@LaunchedEffect
        }

        if (previousIsPlaying && !playbackSnapshot.isPlaying && !playbackSnapshot.isLoading) {
            pendingSeekScrobbleRestart = false
            flushWatchProgress(TrackingScrobbleAction.PAUSE)
        }

        if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitAddonPlayerEvent(AddonPlayerAction.START)
        }

        if (playbackSnapshot.isPlaying && pendingSeekScrobbleRestart) {
            pendingSeekScrobbleRestart = false
            if (hasRequestedScrobbleStartForCurrentItem) {
                emitTrackingSeekScrobbleStart()
            } else {
                emitTrackingScrobbleStart()
            }
        } else if (!previousIsPlaying && playbackSnapshot.isPlaying) {
            emitTrackingScrobbleStart()
        }

        if (!playbackSnapshot.isLoading) {
            previousIsPlaying = playbackSnapshot.isPlaying
        }
        if (playbackSnapshot.isPlaying) {
            if (!hasSentCompletionScrobbleForCurrentItem && isCurrentPlaybackAtEndingOrComplete()) {
                flushWatchProgress(TrackingScrobbleAction.STOP)
            } else {
                persistPlaybackProgressTick()
            }
        }
    }
}

@Composable
private fun PlayerScreenRuntime.BindPlayerMetadataAndSkipEffects() {
    val networkCondition = rememberNetworkCondition()
    val shuffleProfile by remember {
        EpisodeShuffleRepository.ensureLoaded()
        EpisodeShuffleRepository.uiState
    }.collectAsStateWithLifecycle()
    val shuffleSettings = remember(shuffleProfile, profileId, parentMetaId, parentMetaType) {
        val profile = if (profileId == com.nuvio.app.features.profiles.ProfileRepository.activeProfileId) shuffleProfile
            else EpisodeShuffleRepository.readProfile(profileId)
        profile.settings(parentMetaId, parentMetaType)
    }

    LaunchedEffect(
        activeVideoId,
        activeSeasonNumber,
        activeEpisodeNumber,
        parentMetaId,
        parentMetaType,
        playerSettingsUiState.showParentalGuide,
        networkCondition,
    ) {
        parentalWarnings = emptyList()
        showParentalGuide = false
        parentalGuideHasShown = false
        playbackStartedForParentalGuide = false

        // The guide is only shown when the setting is enabled, and it needs the network.
        if (!playerSettingsUiState.showParentalGuide) return@LaunchedEffect
        if (networkCondition != NetworkCondition.Online) return@LaunchedEffect

        val imdbId = resolveParentalGuideImdbId() ?: return@LaunchedEffect
        val guide = ParentalGuideRepository.getParentalGuide(imdbId) ?: return@LaunchedEffect
        parentalWarnings = buildParentalWarnings(guide, parentalGuideLabels)

        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(playbackSnapshot.isPlaying, parentalWarnings) {
        if (playbackSnapshot.isPlaying) {
            tryShowParentalGuide()
        }
    }

    LaunchedEffect(
        activePlaybackKey, activeVideoId, parentMetaId, parentMetaType, contentType, activeSeasonNumber, activeEpisodeNumber,
        playerSettingsUiState.skipIntroEnabled,
        playerSettingsUiState.showNextEpisodeAtOutro,
        playerSettingsUiState.animeSkipEnabled,
        playerSettingsUiState.animeSkipClientId,
        networkCondition,
    ) {
        // Only a source change invalidates chapters. Network/settings changes retry the API.
        apiSkipIntervals = emptyList()
        recomputeMergedSkipIntervals()
        autoSkippedIntervals.clear()
        lastManualSkipSeekPositions = null
        activeSkipInterval = null
        skipIntervalDismissed = false
        showNextEpisodeCard = false
        nextEpisodeCardDismissed = false
        cancelNextEpisodePreload()
        cancelNextEpisodeAutoPlay()

        val season = activeSeasonNumber
        val episode = activeEpisodeNumber
        val vid = activeVideoId
        val isMovie = (contentType ?: parentMetaType).equals("movie", ignoreCase = true)
        if (!playerSettingsUiState.skipIntroEnabled && (isMovie || !playerSettingsUiState.showNextEpisodeAtOutro)) {
            return@LaunchedEffect
        }
        if (isMovie && isNetworkOffline()) return@LaunchedEffect
        val durationSeconds = withTimeoutOrNull(15_000L) {
            snapshotFlow { if (playbackSnapshotKey == activePlaybackKey) playbackSnapshot.durationMs else 0L }
                .first { it > 0 && !isShortPlaceholderDuration(it) }
                .let { ((it + 500) / 1_000).toInt() }
        } ?: 0
        if (isMovie) {
            val api = SkipIntroRepository.getMovieSkipIntervals(parentMetaId, vid, durationSeconds = durationSeconds)
            apiSkipIntervals = api
            recomputeMergedSkipIntervals()
            return@LaunchedEffect
        }
        if (vid == null && parentMetaId.isBlank()) return@LaunchedEffect

        val key = markerKey(profileId, parentMetaId, season, episode, vid, playerSettingsUiState.animeSkipEnabled)
        val saved = EpisodeCache.read<EpisodeMarkers>(key, EpisodeCache.FALLBACK)
        if (saved != null && saved.matches(durationSeconds)) {
            apiSkipIntervals = saved.intervals
            recomputeMergedSkipIntervals()
            if (saved.duration > 0 && EpisodeCache.read<EpisodeMarkers>(key) != null) return@LaunchedEffect
        }
        if (isNetworkOffline()) return@LaunchedEffect
        // Retry transient failures while this episode is still active. A late duration
        // or metadata update can also make the second lookup more accurate.
        repeat(3) { attempt ->
            if (attempt > 0) delay(2_000L * attempt)
            val currentDuration = playbackSnapshot.durationMs.takeIf {
                playbackSnapshotKey == activePlaybackKey && it > 0 && !isShortPlaceholderDuration(it)
            }?.let { ((it + 500) / 1_000).toInt() } ?: durationSeconds
            val intervals = withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                SkipIntroRepository.resolveEpisodeSkipIntervals(
                    videoId = vid,
                    parentMetaId = parentMetaId,
                    season = season,
                    episode = episode,
                    imdbFromContent = parentMetaId.takeIf { it.startsWith("tt") }
                        ?: matchingPlayerMeta()?.imdbId?.takeIf { it.startsWith("tt") },
                    durationSeconds = currentDuration,
                    requireSkipIntroEnabled = false,
                )
            }
            if (!intervals.isNullOrEmpty()) {
                apiSkipIntervals = intervals
                recomputeMergedSkipIntervals()
                EpisodeCache.write(key, EpisodeMarkers(currentDuration, intervals))
                return@LaunchedEffect
            }
        }
    }

    LaunchedEffect(
        playbackSnapshot.positionMs, playbackSnapshot.durationMs, playbackSnapshot.isPlaying, skipIntervals,
        playerSettingsUiState.autoSkipSegmentTypes,
        playerSettingsUiState.skipIntroEnabled, isScrubbingTimeline, initialSeekApplied,
        lastManualSkipSeekPositions,
    ) {
        recomputeChapterSkipIntervalsIfNeeded()
        if (!playerSettingsUiState.skipIntroEnabled || skipIntervals.isEmpty()) {
            activeSkipInterval = null
            if (!playerSettingsUiState.skipIntroEnabled) skipIntervalDismissed = false
            return@LaunchedEffect
        }
        val positionSec = playbackSnapshot.positionMs / 1000.0
        lastManualSkipSeekPositions?.let { (fromMs, toMs) ->
            autoSkippedIntervals += skipIntervals.intervalsAtSeekPositions(fromMs, toMs)
        }
        val current = skipIntervals.firstOrNull { interval ->
            positionSec >= interval.startTime && positionSec < interval.endTime &&
                interval.internalSkipAction(skipIntervals, playbackSnapshot.durationMs) != null
        }
        if (current != activeSkipInterval) {
            if (current != null) {
                // Keep dismissed state when replacing same segment type (e.g. API recap -> chapter recap)
                val keepDismissed = activeSkipInterval != null &&
                    segmentCategory(activeSkipInterval?.type ?: "") == segmentCategory(current.type)
                activeSkipInterval = current
                if (!keepDismissed) skipIntervalDismissed = false
            } else if (activeSkipInterval != null) {
                // Position is outside all intervals. Keep the button only if the same type
                // starts within 2s (chapter replacing API with a slightly later start).
                val posSec = playbackSnapshot.positionMs / 1000.0
                val nearby = skipIntervals.firstOrNull {
                    segmentCategory(it.type) == segmentCategory(activeSkipInterval?.type ?: "") &&
                        posSec < it.startTime &&
                        it.startTime - posSec <= 2.0
                }
                if (nearby != null) {
                    activeSkipInterval = nearby
                } else {
                    activeSkipInterval = null
                    skipIntervalDismissed = false
                }
            }
        }
        val controller = playerController
        if (current != null && controller != null &&
            playerControllerSourceUrl == activeSourceUrl &&
            playerSettingsUiState.skipIntroEnabled && playbackSnapshot.isPlaying &&
            !isScrubbingTimeline && initialSeekApplied && !isPartyControlLocked &&
            current.shouldAutoSkip(playerSettingsUiState.autoSkipSegmentTypes) &&
            current !in autoSkippedIntervals
        ) {
            val durationMs = playbackSnapshot.durationMs
            val rawMs = current.internalSkipAction(skipIntervals, durationMs)?.targetMs ?: return@LaunchedEffect
            val seekPositionMs = if (durationMs > 0L) rawMs.coerceAtMost(durationMs - 1) else rawMs
            val notification = current.autoSkipNotificationMessage(seekPositionMs)
            autoSkippedIntervals.add(current)
            controller.seekTo(seekPositionMs)
            scheduleProgressSyncAfterSeek()
            publishPartyPlayback(positionMs = seekPositionMs)
            skipIntervalDismissed = true
            notification?.let { NuvioToastController.show(it, AUTO_SKIP_NOTIFICATION_DURATION_MS) }
        }
    }

    LaunchedEffect(
        playerMetaVideos,
        playerMeta,
        contentType,
        shuffleSettings,
        profileId,
        parentMetaId,
        activeSeasonNumber,
        activeEpisodeNumber,
        if (shuffleSettings.enabled) watchProgressUiState.entries else null,
        watchedUiState.watchedKeys,
        playerSettingsUiState.nextEpisodeFillerMode,
        metaScreenSettingsUiState.includeRecapAsFiller,
        networkCondition,
    ) {
        val includeRecap = metaScreenSettingsUiState.includeRecapAsFiller
        val lookedUpByVideoId = mutableMapOf<String, AnimeEpisodeClassification>()
        fun MetaVideo.status() = classification(lookedUpByVideoId[id])

        fun MetaVideo.toNextEpisodeInfo(
            isFiller: Boolean = false,
            skippedFillerCount: Int = 0,
        ): NextEpisodeInfo? {
            val nextSeason = season ?: return null
            val nextEpisode = episode ?: return null
            val playbackVideoId = buildPlaybackVideoId(
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
                fallbackVideoId = id,
            )
            val isWatched = watchProgressUiState.progressForVideo(
                videoId = playbackVideoId,
                parentMetaId = parentMetaId,
                seasonNumber = nextSeason,
                episodeNumber = nextEpisode,
            )?.isEffectivelyCompleted == true || WatchingState.isEpisodeWatched(
                watchedKeys = watchedUiState.watchedKeys,
                metaType = parentMetaType,
                metaId = parentMetaId,
                episode = this,
            )
            return NextEpisodeInfo(
                videoId = id,
                season = nextSeason,
                episode = nextEpisode,
                title = title,
                thumbnail = thumbnail,
                overview = overview,
                released = released,
                hasAired = PlayerNextEpisodeRules.hasEpisodeAired(released),
                isWatched = isWatched,
                unairedMessage = if (!PlayerNextEpisodeRules.hasEpisodeAired(released)) {
                    "$airsPrefix ${released ?: tbaLabel}"
                } else null,
                isFiller = isFiller,
                isRecap = isFiller && includeRecap && status().recap == true,
                skippedFillerCount = skippedFillerCount,
            )
        }

        // Never offer the previous episode's target while classification is pending.
        nextEpisodeInfo = null
        alternateNextEpisodeInfo = null
        if (!isSeries || playerMetaVideos.isEmpty()) return@LaunchedEffect
        val curSeason = activeSeasonNumber ?: return@LaunchedEffect
        val curEpisode = activeEpisodeNumber ?: return@LaunchedEffect
        if (shuffleSettings.enabled) {
            val nextVideo = EpisodeShuffleRepository.shuffle.select(
                profileId, parentMetaId, playerMetaVideos, shuffleSettings.includeWatched,
                watchedShuffleEpisodes(parentMetaId, parentMetaType, playerMetaVideos, watchedUiState.watchedKeys),
                shuffleEpisodeProgress(parentMetaId, watchProgressUiState.entries),
                ShuffleSurface.PLAYBACK, current = curSeason to curEpisode,
            )
            nextEpisodeInfo = nextVideo?.toNextEpisodeInfo()
            return@LaunchedEffect
        }

        EpisodeShuffleRepository.shuffle.clearSelection(profileId, parentMetaId, ShuffleSurface.PLAYBACK)
        val fillerMode = playerSettingsUiState.nextEpisodeFillerMode
        fun publishNextEpisode() {
            val resolved = PlayerNextEpisodeRules.resolveNextEpisodeWithFiller(
                videos = playerMetaVideos,
                currentSeason = curSeason,
                currentEpisode = curEpisode,
                mode = fillerMode,
                isFiller = { it.status().isFiller(includeRecap) == true },
            )
            nextEpisodeInfo = resolved.primary?.toNextEpisodeInfo(
                isFiller = resolved.primaryIsFiller,
                skippedFillerCount = if (!resolved.primaryIsFiller) resolved.skippedFillerCount else 0,
            )
            alternateNextEpisodeInfo = resolved.alternate?.toNextEpisodeInfo(
                isFiller = resolved.alternateIsFiller,
                skippedFillerCount = if (!resolved.alternateIsFiller) resolved.skippedFillerCount else 0,
            )
        }

        val offline = isNetworkOffline()
        if (fillerMode == NextEpisodeFillerMode.OFF || !isLikelyAnimeContent()) {
            publishNextEpisode()
            return@LaunchedEffect
        }

        val sortedEpisodes = PlayerNextEpisodeRules.sortedSeriesEpisodes(playerMetaVideos)
        val currentIndex = sortedEpisodes.indexOfFirst {
            it.season == curSeason && it.episode == curEpisode
        }
        if (currentIndex < 0 || currentIndex == sortedEpisodes.lastIndex) {
            publishNextEpisode()
            return@LaunchedEffect
        }

        val directPages = mutableMapOf<Int, Map<Int, AnimeEpisodeClassification>>()
        val simklIdsBySeason = mutableMapOf<Int, SimklIdResolver.ResolvedIds?>()
        val simklEpisodeMappingById = mutableMapOf<Long, List<SimklIdResolver.EpisodeMapping>>()
        val malPages = mutableMapOf<Pair<Int, Int>, Map<Int, AnimeEpisodeClassification>>()
        val imdbId = parentMetaId.takeIf { it.startsWith("tt") }
            ?: matchingPlayerMeta()?.imdbId?.takeIf { it.startsWith("tt") }

        for (index in currentIndex + 1 until sortedEpisodes.size) {
            val candidate = sortedEpisodes[index]
            if (index > currentIndex + 1 && !PlayerNextEpisodeRules.isAvailableSkipTarget(candidate)) continue
            if (!candidate.needsClassification(includeRecap)) {
                if (candidate.status().isFiller(includeRecap) != true) break
                continue
            }
            val directNumber = candidate.animeEpisodeNumber(parentMetaId)
            val classificationKey = "classification:$profileId:$parentMetaId:${candidate.id}"
            val status = if (directNumber != null) {
                val page = animeEpisodePage(directNumber)
                val pageMap = directPages.getOrPut(page) {
                    AnimeFillerRepository.lookup(parentMetaId, page, cacheOnly = offline)
                }
                pageMap[directNumber]
            } else if (candidate.season != null && candidate.episode != null) {
                val candSeason = candidate.season
                val candEp = candidate.episode
                val resolvedTarget = if (!offline && imdbId != null) {
                    val simklIds = simklIdsBySeason.getOrPut(candSeason) {
                        SimklIdResolver.resolveIdsForImdbEpisode(imdbId, candSeason, candEp)
                    }
                    val simklMalId = simklIds?.mal?.toIntOrNull()
                    if (simklMalId != null) {
                        val mappedEp = simklEpisodeMappingById.getOrPut(simklIds.simklId) {
                            SimklIdResolver.getEpisodeMapping(simklIds.simklId, simklIds.type)
                        }.firstOrNull {
                            it.tvdbSeason == candSeason && it.tvdbEpisode == candEp
                        }?.animeEpisode ?: if (candSeason == 1) candEp else null
                        mappedEp?.let {
                            com.nuvio.app.features.details.MalEpisodeTarget(simklMalId, it)
                        }
                    } else {
                        null
                    }
                } else {
                    null
                } ?: AnimeFillerRepository.resolveMalEpisodeForParent(
                    parentId = parentMetaId,
                    season = candSeason,
                    episode = candEp,
                    cacheOnly = offline,
                ) ?: if (imdbId != null) {
                    AnimeFillerRepository.resolveMalEpisodeForImdb(
                        imdbId = imdbId,
                        season = candSeason,
                        episode = candEp,
                        cacheOnly = offline,
                    )
                } else {
                    null
                }
                if (resolvedTarget != null) {
                    val page = animeEpisodePage(resolvedTarget.episode)
                    val pageMap = malPages.getOrPut(resolvedTarget.malId to page) {
                        AnimeFillerRepository.lookupByMalId(resolvedTarget.malId, page, cacheOnly = offline)
                    }
                    pageMap[resolvedTarget.episode]?.also {
                        EpisodeCache.write(classificationKey, it)
                    }
                } else null
            } else null

            val resolvedStatus = status ?: if (directNumber == null) {
                EpisodeCache.read<AnimeEpisodeClassification>(classificationKey, EpisodeCache.FALLBACK)
            } else null
            if (resolvedStatus != null) lookedUpByVideoId[candidate.id] = resolvedStatus
            if (candidate.status().isFiller(includeRecap) != true) break
        }

        publishNextEpisode()
    }

    // Follow the resolved target (including shuffle and filler skips), not episode + 1.
    LaunchedEffect(activePlaybackKey, nextEpisodeInfo, networkCondition,
        playerSettingsUiState.skipIntroEnabled, playerSettingsUiState.showNextEpisodeAtOutro,
        playerSettingsUiState.animeSkipEnabled, playerSettingsUiState.animeSkipClientId) {
        val next = nextEpisodeInfo?.takeIf { it.hasAired } ?: return@LaunchedEffect
        if (isNetworkOffline()) return@LaunchedEffect
        snapshotFlow { playbackSnapshot.isPlaying && !playbackSnapshot.isLoading && playbackSnapshotKey == activePlaybackKey }
            .first { it }
        delay(5_000L)
        val key = markerKey(profileId, parentMetaId, next.season, next.episode, next.videoId, playerSettingsUiState.animeSkipEnabled)
        if (playerSettingsUiState.skipIntroEnabled || playerSettingsUiState.showNextEpisodeAtOutro) {
            launch {
                if (EpisodeCache.read<EpisodeMarkers>(key) != null) return@launch
                val intervals = withTimeoutOrNull(SKIP_INTERVAL_RESOLVE_TIMEOUT_MS) {
                    SkipIntroRepository.resolveEpisodeSkipIntervals(
                        videoId = next.videoId, parentMetaId = parentMetaId, season = next.season,
                        episode = next.episode, imdbFromContent = matchingPlayerMeta()?.imdbId,
                        requireSkipIntroEnabled = false,
                    )
                }
                if (!intervals.isNullOrEmpty()) EpisodeCache.write(key, EpisodeMarkers(0, intervals))
            }
        }
        val candidate = playerMetaVideos.firstOrNull { it.id == next.videoId } ?: return@LaunchedEffect
        val number = candidate.animeEpisodeNumber(parentMetaId) ?: return@LaunchedEffect
        if (candidate.needsClassification(metaScreenSettingsUiState.includeRecapAsFiller)) {
            AnimeFillerRepository.lookup(parentMetaId, animeEpisodePage(number))
        }
    }

    LaunchedEffect(playbackSnapshot.isEnded) {
        if (playbackSnapshot.isEnded && nextEpisodeCardDismissed &&
            playerSettingsUiState.streamAutoPlayNextEpisodeEnabled &&
            nextEpisodeInfo?.hasAired == true
        ) {
            nextEpisodeCardDismissed = false
        }
    }

    LaunchedEffect(
        activePlaybackKey,
        playbackSnapshot,
        playbackSnapshotKey,
        initialSeekApplied,
        isScrubbingTimeline,
        errorMessage,
        nextEpisodeInfo,
        isHoldingNextEpisode,
        skipIntervals,
        playerSettingsUiState.nextEpisodeThresholdMode,
        playerSettingsUiState.nextEpisodeThresholdPercent,
        playerSettingsUiState.nextEpisodeThresholdMinutesBeforeEnd,
        playerSettingsUiState.showNextEpisodeAtOutro,
        playerSettingsUiState.streamAutoPlayNextEpisodeEnabled,
        nextEpisodeCardDismissed,
    ) {
        val shouldShow = nextEpisodeInfo != null && !nextEpisodeCardDismissed && isAtNextEpisodeThreshold()
        val shouldAutoPlay = shouldShow && !isHoldingNextEpisode && isAtNextEpisodeAutoPlayThreshold()
        if (nextEpisodeAutoPlayAutomatic &&
            (!shouldAutoPlay || !playerSettingsUiState.streamAutoPlayNextEpisodeEnabled)
        ) {
            cancelNextEpisodeAutoPlay()
        }
        if (shouldShow) {
            if (!showNextEpisodeCard) {
                showNextEpisodeCard = true
            }
            val autoPlayNextEpisode = playerSettingsUiState.streamAutoPlayNextEpisodeEnabled
            val nextEpisodeHasAired = nextEpisodeInfo?.hasAired == true
            if (shouldAutoPlay &&
                stillWatchingCountdown == null &&
                !nextEpisodeAutoPlaySearching &&
                nextEpisodeAutoPlayCountdown == null
            ) {
                when {
                    // Only the party host advances episodes, so guests get neither autoplay nor the prompt.
                    isPartyControlLocked -> Unit
                    shouldEnterStillWatchingPrompt(
                        stillWatchingEnabled = playerSettingsUiState.stillWatchingEnabled,
                        autoPlayNextEpisodeEnabled = autoPlayNextEpisode,
                        nextEpisodeHasAired = nextEpisodeHasAired,
                        consecutiveAutoPlayCount = consecutiveAutoPlayCount,
                        threshold = playerSettingsUiState.stillWatchingEpisodeThreshold,
                    ) -> enterStillWatchingPrompt()
                    autoPlayNextEpisode && nextEpisodeHasAired -> playNextEpisode(automatic = true)
                }
            }
        } else if (stillWatchingCountdown == null || nextEpisodeInfo == null) {
            showNextEpisodeCard = false
            cancelStillWatchingPrompt()
        }
    }

    LaunchedEffect(stillWatchingCountdown != null, playbackSnapshot.isPlaying) {
        onStillWatchingPlaybackChanged(playbackSnapshot.isPlaying)
    }
}

private fun PlayerScreenRuntime.buildNowPlayingInfo(): PlayerNowPlayingInfo {
    val isEpisode = activeSeasonNumber != null && activeEpisodeNumber != null
    return PlayerNowPlayingInfo(
        title = title.ifBlank { activeStreamTitle },
        subtitle = buildNowPlayingSubtitle(
            isEpisode = isEpisode,
            seasonNumber = activeSeasonNumber,
            episodeNumber = activeEpisodeNumber,
            episodeTitle = activeEpisodeTitle,
        ),
        artworkUrl = firstNonBlankUrl(poster, background),
    )
}

private fun buildNowPlayingSubtitle(
    isEpisode: Boolean,
    seasonNumber: Int?,
    episodeNumber: Int?,
    episodeTitle: String?,
): String? {
    if (!isEpisode) return null

    val episodeParts = buildList {
        localizedSeasonEpisodeCode(seasonNumber, episodeNumber)?.let { add(it) }
        episodeTitle?.takeIf { it.isNotBlank() }?.let { add(it) }
    }

    return when (episodeParts.size) {
        0 -> null
        1 -> episodeParts.first()
        else -> "${episodeParts[0]} - ${episodeParts[1]}"
    }
}

private fun firstNonBlankUrl(vararg values: String?): String? =
    values.firstOrNull { !it.isNullOrBlank() }?.trim()

internal fun PlayerScreenRuntime.removeFailedStreamFromCache() {
    val currentVideoId = activeVideoId ?: return
    val cacheKey = StreamLinkCacheRepository.contentKey(
        type = contentType ?: parentMetaType,
        videoId = currentVideoId,
        parentMetaId = parentMetaId,
        season = activeSeasonNumber,
        episode = activeEpisodeNumber,
    )
    StreamLinkCacheRepository.remove(cacheKey)
}

/**
 * Fetches the playing source again from its add-on (re-resolving debrid) and continues from the
 * same position when its link has likely expired:
 * - a link reopened from the reuse-last-link cache, which may have expired since it was saved;
 * - a link with expiring credentials in its URL, which may already be stale when picked from
 *   warmed-up results or may expire during playback.
 * Each failed URL is refreshed at most once.
 */
internal fun PlayerScreenRuntime.tryRefreshExpiredLinkAfterError(message: String?): Boolean {
    if (ServerStreams.isServerSourceId(activeProviderAddonId)) return retryServerSourceAfterError(message)
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (failedUrl.isBlank()) return false
    val fromLinkCache = failedUrl == linkCacheSourceUrl
    if (!fromLinkCache && !failedUrl.hasLikelyExpiringPlaybackCredentials()) return false
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false

    val currentVideoId = activeVideoId ?: return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    linkCacheSourceUrl = null
    removeFailedStreamFromCache()

    val expectedProviderAddonId = activeProviderAddonId
    val expectedProviderName = activeProviderName
    val expectedStreamTitle = activeStreamTitle
    val expectedBingeGroup = currentStreamBingeGroup
    val expectedInfoHash = activeStream?.p2pInfoHash ?: currentStreamInfoHash
    val expectedFilename = activeStream?.behaviorHints?.filename ?: currentStreamFilename
    val type = contentType ?: parentMetaType
    val season = activeSeasonNumber
    val episode = activeEpisodeNumber

    errorMessage = null
    controlsVisible = !playerControlsLocked

    credentialRefreshJob = scope.launch {
        try {
            PlayerStreamsRepository.loadSources(
                type = type,
                parentMetaId = parentMetaId,
                videoId = currentVideoId,
                season = season,
                episode = episode,
                forceRefresh = true,
            )

            var refreshedStream: StreamItem? = null
            var pollCount = 0
            while (pollCount < CREDENTIAL_REFRESH_POLL_COUNT && refreshedStream == null) {
                val state = PlayerStreamsRepository.sourceState.value
                refreshedStream = findCredentialRefreshCandidate(
                    streams = state.groups.flatMap { it.streams },
                    failedUrl = failedUrl,
                    expectedProviderAddonId = expectedProviderAddonId,
                    expectedProviderName = expectedProviderName,
                    expectedStreamTitle = expectedStreamTitle,
                    expectedBingeGroup = expectedBingeGroup,
                    expectedInfoHash = expectedInfoHash,
                    expectedFilename = expectedFilename,
                )
                if (
                    refreshedStream != null ||
                    state.emptyStateReason != null ||
                    (!state.isAnyLoading && state.groups.isNotEmpty())
                ) {
                    break
                }
                delay(CREDENTIAL_REFRESH_POLL_INTERVAL_MS)
                pollCount++
            }

            val candidate = refreshedStream
            if (candidate == null) {
                showErrorUnlessSourceFallback(message)
                return@launch
            }
            // Debrid links are always requested anew; a prepared or in-memory one may be the expired link.
            val unresolved = if (candidate.debridResolved) candidate.copy(url = null, debridResolved = false) else candidate
            val stream = when (
                val resolved = DirectDebridPlaybackResolver.resolveToPlayableStream(
                    stream = unresolved,
                    season = season,
                    episode = episode,
                    forceRefresh = true,
                )
            ) {
                is DirectDebridPlayableResult.Success -> resolved.stream
                else -> {
                    showErrorUnlessSourceFallback(message)
                    return@launch
                }
            }

            val refreshedUrl = stream.playableDirectUrl
            if (refreshedUrl.isNullOrBlank() || refreshedUrl == failedUrl) {
                showErrorUnlessSourceFallback(message)
                return@launch
            }

            playReplacementSource(stream, refreshedUrl, currentVideoId)
        } finally {
            PlayerStreamsRepository.stopSourcesLoading()
        }
    }
    return true
}

private fun PlayerScreenRuntime.retryServerSourceAfterError(message: String?): Boolean {
    if (credentialRefreshJob?.isActive == true) return true
    val failedUrl = activeSourceUrl
    if (credentialRefreshAttemptedSourceUrl == failedUrl) return false
    credentialRefreshAttemptedSourceUrl = failedUrl
    val savedPositionMs = playbackSnapshot.positionMs.coerceAtLeast(0L)
    errorMessage = null
    credentialRefreshJob = scope.launch {
        val playback = ServerPlayback.fallback(failedUrl)
        if (playback == null) {
            errorMessage = message
            controlsVisible = !playerControlsLocked
            return@launch
        }
        externalSubtitles = playback.subtitles
        activeSourceUrl = playback.url
        activeSourceHeaders = playback.headers
        activeInitialPositionMs = savedPositionMs
        activeInitialProgressFraction = null
    }
    return true
}

internal fun findCredentialRefreshCandidate(
    streams: List<StreamItem>,
    failedUrl: String,
    expectedProviderAddonId: String?,
    expectedProviderName: String,
    expectedStreamTitle: String,
    expectedBingeGroup: String?,
    expectedInfoHash: String? = null,
    expectedFilename: String? = null,
    canResolveDebrid: (StreamItem) -> Boolean = DirectDebridPlaybackResolver::shouldResolveToPlayableStream,
): StreamItem? =
    streams
        .asSequence()
        .mapNotNull { stream ->
            val hasFreshUrl = stream.playableDirectUrl?.let { it.isNotBlank() && it != failedUrl } == true
            if (!hasFreshUrl && !stream.debridResolved && !canResolveDebrid(stream)) return@mapNotNull null
            val providerMatches = if (!expectedProviderAddonId.isNullOrBlank()) {
                stream.addonId == expectedProviderAddonId
            } else {
                stream.addonName == expectedProviderName
            }
            if (!providerMatches) return@mapNotNull null

            var score = 100
            if (!expectedInfoHash.isNullOrBlank() && stream.p2pInfoHash.equals(expectedInfoHash, ignoreCase = true)) {
                score += 60
            }
            if (stream.streamLabel == expectedStreamTitle) score += 40
            if (!expectedFilename.isNullOrBlank() && stream.behaviorHints.filename == expectedFilename) score += 30
            if (!expectedBingeGroup.isNullOrBlank() && stream.behaviorHints.bingeGroup == expectedBingeGroup) {
                score += 20
            }
            if (stream.playableDirectUrl?.hasLikelyExpiringPlaybackCredentials() == true) score += 5
            score to stream
        }
        .maxByOrNull { (score, _) -> score }
        ?.second

private const val CREDENTIAL_REFRESH_POLL_COUNT = 30
private const val CREDENTIAL_REFRESH_POLL_INTERVAL_MS = 500L
