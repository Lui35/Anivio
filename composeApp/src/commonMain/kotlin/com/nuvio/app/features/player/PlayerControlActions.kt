package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.AppIconResource
import androidx.compose.foundation.shape.CircleShape
import com.nuvio.app.core.ui.NuvioBackButton
import com.nuvio.app.core.ui.appIconPainter
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.player.skip.FILLER_ACCENT_COLOR
import com.nuvio.app.features.player.skip.rememberNextEpisodeHoldState
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs

@Composable
internal fun PlayerToolbar(
    showDeviceStatus: Boolean,
    isLocked: Boolean,
    onLockToggle: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPartyClick: (() -> Unit)? = null,
    partyActive: Boolean = false,
    onPcEnhanceClick: (() -> Unit)? = null,
    pcEnhanceActive: Boolean = false,
    pcEnhanceLoading: Boolean = false,
    onContinueOnPcClick: (() -> Unit)? = null,
    onSwitchEngineClick: (() -> Unit)? = null,
) {
    Row(modifier = modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (showDeviceStatus) {
            Box(Modifier.weight(1f)) { PlayerDeviceStatus() }
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (onSwitchEngineClick != null) {
            PlayerAction(
                description = stringResource(Res.string.cd_switch_player_engine),
                icon = Icons.Rounded.SwapHoriz,
                onClick = onSwitchEngineClick,
            )
        }
        if (onPartyClick != null) {
            PlayerAction(
                description = stringResource(Res.string.party_title),
                icon = Icons.Rounded.Groups,
                onClick = onPartyClick,
                tint = if (partyActive) MaterialTheme.colorScheme.primary else Color.White,
            )
        }
        if (onPcEnhanceClick != null) {
            PcEnhanceHeaderActionButton(
                active = pcEnhanceActive,
                loading = pcEnhanceLoading,
                buttonSize = 48.dp,
                iconSize = 22.dp,
                inactiveContainerColor = Color.Transparent,
                onClick = onPcEnhanceClick,
            )
        }
        if (onContinueOnPcClick != null) {
            PlayerAction(
                description = "Continue on PC",
                icon = Icons.Rounded.Cast,
                onClick = onContinueOnPcClick,
            )
        }
        PlayerAction(
            description = stringResource(
                if (isLocked) Res.string.compose_player_unlock_controls else Res.string.compose_player_lock_controls,
            ),
            icon = if (isLocked) Icons.Rounded.LockOpen else Icons.Rounded.Lock,
            onClick = onLockToggle,
        )
        NuvioBackButton(
            onClick = onBack,
            containerColor = Color.Transparent,
            contentColor = Color.White,
            buttonSize = 48.dp,
            iconSize = 24.dp,
            contentDescription = stringResource(Res.string.compose_player_close),
        )
    }
}

@Composable
internal fun PlayerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    displayedPositionMs: Long,
    showRemainingTime: Boolean,
    onRuntimeClick: () -> Unit,
    metrics: PlayerLayoutMetrics,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    skipFillerOnTap: Boolean = false,
    onHoldNextEpisodeClick: (() -> Unit)? = null,
    onNextEpisodeHoldActiveChanged: (Boolean) -> Unit = {},
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    onSubmitIntroClick: (() -> Unit)?,
    onInteraction: () -> Unit,
) {
    val actions = playerControlActions(
        playbackSnapshot = playbackSnapshot,
        resizeMode = resizeMode,
        onSubtitleClick = onSubtitleClick,
        onAudioClick = onAudioClick,
        onSourcesClick = onSourcesClick,
        onEpisodesClick = onEpisodesClick,
        onChaptersClick = onChaptersClick,
        onNextEpisodeClick = onNextEpisodeClick,
        onSpeedClick = onSpeedClick,
        onResizeModeClick = onResizeModeClick,
        onVideoSettingsClick = onVideoSettingsClick,
        onOpenInExternalPlayer = onOpenInExternalPlayer,
        onStreamInfoClick = onStreamInfoClick,
        onSubmitIntroClick = onSubmitIntroClick,
    )
    val hasOverflow = actions.size > 5
    var expanded by remember(hasOverflow) { mutableStateOf(false) }
    val scrollState = rememberScrollState()
    val startOffset = if (onNextEpisodeClick != null) (-13).dp else (-12).dp
    LaunchedEffect(expanded, scrollState.maxValue) {
        if (expanded) scrollState.animateScrollTo(scrollState.maxValue) else scrollState.scrollTo(0)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = PlayerTimelineContentInset),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).offset(x = startOffset).horizontalScroll(scrollState),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                actions.take(if (expanded) actions.size else 5).forEach { action ->
                    if (action.isNextEpisode) {
                        NextEpisodeActionButton(
                            skipFillerOnTap = skipFillerOnTap,
                            description = action.description,
                            onTap = {
                                onInteraction()
                                action.onClick()
                            },
                            onHoldComplete = onHoldNextEpisodeClick?.let { hold ->
                                {
                                    onInteraction()
                                    hold()
                                }
                            },
                            onHoldActiveChanged = { active ->
                                if (active) onInteraction()
                                onNextEpisodeHoldActiveChanged(active)
                            },
                            iconSize = action.iconSize,
                        )
                    } else {
                        PlayerAction(
                            description = action.description,
                            onClick = {
                                onInteraction()
                                action.onClick()
                            },
                            icon = action.icon,
                            painter = action.painter,
                            iconSize = action.iconSize,
                        )
                    }
                }
                if (hasOverflow) {
                    PlayerAction(
                        description = stringResource(
                            if (expanded) Res.string.compose_player_fewer_actions else Res.string.compose_player_more_actions,
                        ),
                        onClick = {
                            expanded = !expanded
                            onInteraction()
                        },
                        icon = if (expanded) Icons.AutoMirrored.Rounded.KeyboardArrowLeft else Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    )
                }
            }
            Box(
                modifier = Modifier.height(48.dp).widthIn(min = 48.dp).clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(
                        if (showRemainingTime) Res.string.compose_player_show_elapsed_time else Res.string.compose_player_show_remaining_time,
                    ),
                    onClick = {
                        onRuntimeClick()
                        onInteraction()
                    },
                ),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Text(
                    text = formatPlaybackRuntime(displayedPositionMs, playbackSnapshot.durationMs, showRemainingTime),
                    style = MaterialTheme.nuvioTypeScale.bodyMd.copy(fontSize = (metrics.timeSize.value + 2).sp),
                    color = Color.White.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun PcEnhanceHeaderActionButton(
    active: Boolean,
    loading: Boolean,
    buttonSize: Dp,
    iconSize: Dp,
    inactiveContainerColor: Color,
    onClick: () -> Unit,
) {
    val contentDescription = stringResource(
        when {
            loading -> Res.string.player_pc_enhance_connecting
            active -> Res.string.player_pc_enhance_disconnect
            else -> Res.string.player_pc_enhance_action
        },
    )
    val containerSize = if (active) (iconSize + 14.dp).coerceAtMost(buttonSize) else buttonSize
    Box(
        modifier = Modifier
            .size(buttonSize)
            .clip(CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(containerSize)
                .clip(CircleShape)
                .background(
                    when {
                        active -> MaterialTheme.colorScheme.primary
                        else -> inactiveContainerColor
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size((iconSize - 4.dp).coerceAtLeast(16.dp)),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Icon(
                    imageVector = if (active) Icons.Rounded.LinkOff else Icons.Rounded.AutoAwesome,
                    contentDescription = contentDescription,
                    tint = if (active) MaterialTheme.colorScheme.onPrimary else Color.White,
                    modifier = Modifier.size(iconSize),
                )
            }
        }
    }
}

@Composable
internal fun NextEpisodeActionButton(
    description: String,
    skipFillerOnTap: Boolean = false,
    onTap: () -> Unit,
    onHoldComplete: (() -> Unit)?,
    onHoldActiveChanged: (Boolean) -> Unit = {},
    iconSize: Dp = 40.dp,
    shape: Shape = CircleShape,
) {
    val label = if (skipFillerOnTap) stringResource(Res.string.player_next_episode_skip_filler) else description
    val hasHoldAction = onHoldComplete != null
    val holdState = rememberNextEpisodeHoldState(
        enabled = true,
        hasHoldAction = hasHoldAction,
        onHoldComplete = { onHoldComplete?.invoke() },
        onHoldActiveChanged = onHoldActiveChanged,
    )
    val currentOnTap by androidx.compose.runtime.rememberUpdatedState(onTap)

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(shape)
            .pointerInput(hasHoldAction) {
                val touchSlop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.isConsumed) return@awaitEachGesture
                    var totalDx = 0f
                    var totalDy = 0f
                    var movedTooFar = false
                    if (hasHoldAction) {
                        holdState.startPress()
                    }
                    while (true) {
                        val event = awaitPointerEvent()
                        val activeChanges = event.changes.filter { it.pressed }
                        if (activeChanges.isEmpty()) {
                            val completed = holdState.holdCompleted
                            val engaged = holdState.isHoldEngaged
                            holdState.cancelPress()
                            if (!completed && !engaged && !movedTooFar &&
                                event.changes.any { it.changedToUpIgnoreConsumed() }
                            ) {
                                currentOnTap()
                            }
                            break
                        }
                        val primaryChange = event.changes.firstOrNull { it.id == down.id } ?: activeChanges.first()
                        val delta = primaryChange.positionChange()
                        totalDx += delta.x
                        totalDy += delta.y
                        if (abs(totalDx) > touchSlop * 2f || abs(totalDy) > touchSlop * 2f) {
                            movedTooFar = true
                            holdState.cancelPress()
                        }
                    }
                }
            }
            .semantics {
                contentDescription = label
                onClick { currentOnTap(); true }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (holdState.isHoldEngaged) {
            CircularProgressIndicator(
                progress = { holdState.progress.value },
                modifier = Modifier.size(38.dp),
                strokeWidth = 2.5.dp,
                color = MaterialTheme.colorScheme.primary,
                trackColor = Color.White.copy(alpha = 0.2f),
            )
        }
        Icon(
            imageVector = Icons.Rounded.SkipNext,
            contentDescription = label,
            tint = if (hasHoldAction) FILLER_ACCENT_COLOR else Color.White,
            modifier = Modifier.size(iconSize),
        )
    }
}

@Composable
private fun PlayerAction(
    description: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    painter: Painter? = null,
    iconSize: Dp = 24.dp,
    tint: Color = Color.White,
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        if (painter != null) {
            Icon(painter, description, tint = tint, modifier = Modifier.size(iconSize))
        } else if (icon != null) {
            Icon(icon, description, tint = tint, modifier = Modifier.size(iconSize))
        }
    }
}

@Composable
internal fun playerControlActions(
    playbackSnapshot: PlayerPlaybackSnapshot,
    resizeMode: PlayerResizeMode,
    onSubtitleClick: () -> Unit,
    onAudioClick: () -> Unit,
    onSourcesClick: (() -> Unit)?,
    onEpisodesClick: (() -> Unit)?,
    onChaptersClick: (() -> Unit)?,
    onNextEpisodeClick: (() -> Unit)?,
    onHoldNextEpisodeClick: (() -> Unit)? = null,
    onNextEpisodeHoldActiveChanged: (Boolean) -> Unit = {},
    onSpeedClick: () -> Unit,
    onResizeModeClick: () -> Unit,
    onVideoSettingsClick: (() -> Unit)?,
    onOpenInExternalPlayer: (() -> Unit)?,
    onStreamInfoClick: () -> Unit,
    onSubmitIntroClick: (() -> Unit)?,
): List<PlayerControlAction> =
    listOfNotNull(
        onNextEpisodeClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_next_episode), it,
                icon = Icons.Rounded.SkipNext, iconSize = 40.dp,
                isNextEpisode = true,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.compose_player_subtitles), onSubtitleClick,
            painter = appIconPainter(AppIconResource.PlayerSubtitles),
        ),
        PlayerControlAction(
            stringResource(Res.string.compose_player_audio), onAudioClick,
            painter = appIconPainter(AppIconResource.PlayerAudioFilled),
        ),
        onChaptersClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_chapters), it,
                icon = Icons.AutoMirrored.Rounded.Toc,
            )
        },
        onSourcesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_sources), it,
                painter = appIconPainter(AppIconResource.PlayerSource),
            )
        },
        onEpisodesClick?.let {
            PlayerControlAction(
                stringResource(Res.string.compose_player_episodes), it,
                painter = appIconPainter(AppIconResource.PlayerEpisodes),
            )
        },
        PlayerControlAction(
            "${stringResource(Res.string.compose_player_speed)} ${formatPlaybackSpeedLabel(playbackSnapshot.playbackSpeed)}",
            onSpeedClick, icon = Icons.Rounded.Speed,
        ),
        PlayerControlAction(
            stringResource(resizeMode.labelRes), onResizeModeClick,
            painter = appIconPainter(AppIconResource.PlayerAspectRatio),
        ),
        onOpenInExternalPlayer?.let {
            PlayerControlAction(
                stringResource(Res.string.streams_open_external_player), it,
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
            )
        },
        PlayerControlAction(
            stringResource(Res.string.cd_stream_info), onStreamInfoClick,
            icon = Icons.Rounded.Info,
        ),
        onVideoSettingsClick?.let {
            PlayerControlAction(
                stringResource(Res.string.player_action_video_settings), it,
                icon = Icons.Rounded.Build,
            )
        },
        onSubmitIntroClick?.let {
            PlayerControlAction(
                stringResource(Res.string.submit_intro_action), it,
                icon = Icons.Rounded.Flag,
            )
        },
    )

internal data class PlayerControlAction(
    val description: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
    val painter: Painter? = null,
    val iconSize: Dp = 24.dp,
    val isNextEpisode: Boolean = false,
)
