package com.nuvio.app.features.player.skip

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.PlatformBackHandler
import kotlinx.coroutines.delay
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.compose_player_episode_title_format
import nuvio.composeapp.generated.resources.detail_btn_play
import nuvio.composeapp.generated.resources.player_next_episode
import nuvio.composeapp.generated.resources.player_next_episode_filler_tag
import nuvio.composeapp.generated.resources.player_next_episode_skip_filler
import nuvio.composeapp.generated.resources.player_next_episode_recap_tag
import nuvio.composeapp.generated.resources.player_next_episode_hold_for_recap
import nuvio.composeapp.generated.resources.player_next_episode_hold_countdown
import nuvio.composeapp.generated.resources.player_next_episode_finding_source
import nuvio.composeapp.generated.resources.player_loading_preparing
import nuvio.composeapp.generated.resources.player_next_episode_hold_for_filler
import nuvio.composeapp.generated.resources.player_next_episode_hold_to_skip_filler
import nuvio.composeapp.generated.resources.player_next_episode_holding_play_filler
import nuvio.composeapp.generated.resources.player_next_episode_holding_skip_filler
import nuvio.composeapp.generated.resources.player_next_episode_playing_via_countdown
import nuvio.composeapp.generated.resources.player_next_episode_skips_filler_many
import nuvio.composeapp.generated.resources.player_next_episode_skips_filler_one
import nuvio.composeapp.generated.resources.player_next_episode_thumbnail
import nuvio.composeapp.generated.resources.player_next_episode_unaired
import nuvio.composeapp.generated.resources.player_still_watching_countdown
import nuvio.composeapp.generated.resources.player_still_watching_exit
import nuvio.composeapp.generated.resources.player_still_watching_title
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.ceil

internal const val NEXT_EPISODE_HOLD_DURATION_MS = 3_000
private const val NEXT_EPISODE_HOLD_GRACE_MS = 450L
private const val NEXT_EPISODE_HOLD_ACTIVE_MS = NEXT_EPISODE_HOLD_DURATION_MS - NEXT_EPISODE_HOLD_GRACE_MS.toInt()
internal val FILLER_ACCENT_COLOR = Color(0xFFF5C518)

@Stable
internal class NextEpisodeHoldState {
    var sessionToken by mutableIntStateOf(0)
    var isPressed by mutableStateOf(false)
    var isHoldEngaged by mutableStateOf(false)
    var holdCompleted by mutableStateOf(false)
    val progress = Animatable(0f)

    val remainingSeconds: Int
        get() = ceil(((1f - progress.value) * NEXT_EPISODE_HOLD_DURATION_MS) / 1000f)
            .toInt()
            .coerceIn(1, 3)

    fun startPress() {
        holdCompleted = false
        isHoldEngaged = false
        isPressed = true
        sessionToken += 1
    }

    fun cancelPress() {
        isPressed = false
        isHoldEngaged = false
    }
}

@Composable
internal fun rememberNextEpisodeHoldState(
    enabled: Boolean,
    hasHoldAction: Boolean,
    onHoldComplete: () -> Unit,
    onHoldActiveChanged: (Boolean) -> Unit = {},
): NextEpisodeHoldState {
    val state = remember { NextEpisodeHoldState() }
    val hapticFeedback = LocalHapticFeedback.current
    val currentOnHoldComplete by rememberUpdatedState(onHoldComplete)
    val currentOnHoldActiveChanged by rememberUpdatedState(onHoldActiveChanged)

    DisposableEffect(Unit) {
        onDispose { currentOnHoldActiveChanged(false) }
    }

    LaunchedEffect(state.isPressed, state.sessionToken, enabled, hasHoldAction) {
        if (!state.isPressed || !enabled || !hasHoldAction) {
            state.isHoldEngaged = false
            state.progress.snapTo(0f)
            currentOnHoldActiveChanged(false)
            return@LaunchedEffect
        }
        delay(NEXT_EPISODE_HOLD_GRACE_MS)
        state.isHoldEngaged = true
        currentOnHoldActiveChanged(true)
        state.progress.animateTo(
            targetValue = 1f,
            animationSpec = tween(
                durationMillis = NEXT_EPISODE_HOLD_ACTIVE_MS,
                easing = LinearEasing,
            ),
        )
        state.holdCompleted = true
        state.isHoldEngaged = false
        state.isPressed = false
        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        currentOnHoldActiveChanged(false)
        currentOnHoldComplete()
    }

    return state
}

@Composable
fun NextEpisodeCard(
    nextEpisode: NextEpisodeInfo?,
    visible: Boolean,
    isAutoPlaySearching: Boolean,
    autoPlaySourceName: String?,
    autoPlayCountdownSec: Int?,
    stillWatchingCountdownSec: Int?,
    blurred: Boolean,
    onPlayNext: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    alternateEpisode: NextEpisodeInfo? = null,
    onPlayAlternate: (() -> Unit)? = null,
    onHoldActiveChanged: (Boolean) -> Unit = {},
) {
    if (nextEpisode == null) return

    PlatformBackHandler(enabled = visible, onBack = onDismiss)
    val isPlayable = nextEpisode.hasAired
    val skipping = stillWatchingCountdownSec == null && nextEpisode.skippedFillerCount > 0
    val highlight = stillWatchingCountdownSec == null && (nextEpisode.isFiller || skipping)
    val immediate = if (skipping) alternateEpisode else nextEpisode
    val actionColor = if (highlight && isPlayable) FILLER_ACCENT_COLOR else Color.White
    var pressed by remember(nextEpisode.videoId, visible) { mutableStateOf(false) }
    val pressScale by animateFloatAsState(
        if (pressed) 0.96f else 1f,
        animationSpec = tween(if (pressed) 70 else 160),
        label = "nextEpisodePress",
    )
    val isAlternatePlayable = alternateEpisode != null &&
        alternateEpisode.hasAired &&
        stillWatchingCountdownSec == null &&
        onPlayAlternate != null
    var dragOffsetX by remember(nextEpisode.videoId) { mutableFloatStateOf(0f) }
    var dragging by remember(nextEpisode.videoId) { mutableStateOf(false) }
    val animatedOffsetX by animateFloatAsState(
        targetValue = dragOffsetX,
        animationSpec = if (dragging) snap() else tween(160),
        label = "next_episode_swipe",
    )
    val dismissThreshold = with(LocalDensity.current) { 60.dp.toPx() }
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    val currentOnPlayNext by rememberUpdatedState(onPlayNext)
    val currentIsPlayable by rememberUpdatedState(isPlayable)
    val currentIsAlternatePlayable by rememberUpdatedState(isAlternatePlayable)
    val holdState = rememberNextEpisodeHoldState(
        enabled = visible && isAlternatePlayable,
        hasHoldAction = isAlternatePlayable,
        onHoldComplete = { onPlayAlternate?.invoke() },
        onHoldActiveChanged = onHoldActiveChanged,
    )

    LaunchedEffect(nextEpisode.videoId, visible) {
        if (visible) {
            dragging = false
            dragOffsetX = 0f
        } else {
            holdState.cancelPress()
        }
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(animationSpec = tween(260), initialOffsetX = { it / 2 }) +
            fadeIn(animationSpec = tween(220)),
        exit = slideOutHorizontally(animationSpec = tween(200), targetOffsetX = { it / 2 }) +
            fadeOut(animationSpec = tween(160)),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(16.dp)
        val borderColor = when {
            holdState.isHoldEngaged -> MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
            highlight -> FILLER_ACCENT_COLOR.copy(alpha = 0.45f)
            else -> Color.White.copy(alpha = 0.12f)
        }
        Column(
            modifier = Modifier
                .widthIn(max = if (stillWatchingCountdownSec != null) 360.dp else if (highlight) 352.dp else 304.dp)
                .graphicsLayer {
                    translationX = animatedOffsetX
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(shape)
                .background(Color(0xFF191919).copy(alpha = 0.89f))
                .border(1.dp, borderColor, shape)
                .pointerInput(nextEpisode.videoId, visible, dismissThreshold, isAlternatePlayable) {
                    if (!visible) return@pointerInput
                    val touchSlop = viewConfiguration.touchSlop
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        if (down.isConsumed) return@awaitEachGesture
                        down.consume()
                        pressed = currentIsPlayable
                        var totalDx = 0f
                        var totalDy = 0f
                        var horizontalDragging = false
                        var movedTooFar = false
                        if (currentIsAlternatePlayable) {
                            holdState.startPress()
                        }
                        while (true) {
                            val event = awaitPointerEvent()
                            val activeChanges = event.changes.filter { it.pressed }
                            if (activeChanges.isEmpty()) {
                                pressed = false
                                val allConsumed = event.changes.all { it.isConsumed }
                                if (horizontalDragging) {
                                    dragging = false
                                    val wasCancelled = event.changes.none { it.changedToUpIgnoreConsumed() }
                                    if (!wasCancelled && dragOffsetX >= dismissThreshold) {
                                        currentOnDismiss()
                                    } else {
                                        dragOffsetX = 0f
                                    }
                                } else {
                                    val completed = holdState.holdCompleted
                                    val engaged = holdState.isHoldEngaged
                                    holdState.cancelPress()
                                    if (!completed && !engaged && !movedTooFar && !allConsumed) {
                                        if (event.changes.any { it.changedToUpIgnoreConsumed() } && currentIsPlayable) {
                                            event.changes.forEach { it.consume() }
                                            currentOnPlayNext()
                                        }
                                    }
                                }
                                break
                            }
                            val primaryChange = event.changes.firstOrNull { it.id == down.id } ?: activeChanges.first()
                            val delta = primaryChange.positionChange()
                            if (horizontalDragging) {
                                primaryChange.consume()
                                dragOffsetX = (dragOffsetX + delta.x).coerceAtLeast(0f)
                            } else {
                                totalDx += delta.x
                                totalDy += delta.y
                                if (abs(totalDx) > touchSlop && abs(totalDx) > abs(totalDy)) {
                                    horizontalDragging = true
                                    holdState.cancelPress()
                                    dragOffsetX = animatedOffsetX
                                    dragging = true
                                    primaryChange.consume()
                                    dragOffsetX = (dragOffsetX + totalDx).coerceAtLeast(0f)
                                } else if (abs(totalDy) > touchSlop * 2f) {
                                    movedTooFar = true
                                    holdState.cancelPress()
                                }
                            }
                        }
                    }
                }
                .semantics {
                    if (visible) {
                        dismiss { currentOnDismiss(); true }
                        if (isPlayable) {
                            onClick { currentOnPlayNext(); true }
                        }
                    }
                },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Thumbnail
                Box(
                    modifier = Modifier
                        .size(width = 78.dp, height = 44.dp)
                        .clip(RoundedCornerShape(9.dp)),
                ) {
                    AsyncImage(
                        model = nextEpisode.thumbnail,
                        contentDescription = stringResource(Res.string.player_next_episode_thumbnail),
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (blurred) Modifier.blur(18.dp) else Modifier),
                        contentScale = ContentScale.Crop,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.32f),
                                    ),
                                ),
                            ),
                    )
                }

                Spacer(modifier = Modifier.width(8.dp))

                // Info
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    val headerText = when {
                        stillWatchingCountdownSec != null ->
                            stringResource(Res.string.player_still_watching_title)
                        immediate?.isRecap == true ->
                            stringResource(Res.string.player_next_episode_recap_tag, immediate.episode)
                        nextEpisode.skippedFillerCount == 1 ->
                            stringResource(Res.string.player_next_episode_skips_filler_one)
                        nextEpisode.skippedFillerCount > 1 ->
                            stringResource(Res.string.player_next_episode_skips_filler_many, nextEpisode.skippedFillerCount)
                        nextEpisode.isFiller ->
                            stringResource(Res.string.player_next_episode_filler_tag)
                        else ->
                            stringResource(Res.string.player_next_episode)
                    }
                    val headerColor = if (highlight) {
                        FILLER_ACCENT_COLOR
                    } else {
                        Color.White.copy(alpha = 0.8f)
                    }
                    Text(
                        text = headerText,
                        color = headerColor,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = stringResource(
                            Res.string.compose_player_episode_title_format,
                            nextEpisode.season,
                            nextEpisode.episode,
                            nextEpisode.title,
                        ),
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val holdStatus = if (holdState.isHoldEngaged && alternateEpisode != null) {
                        val remaining = holdState.remainingSeconds
                        if (alternateEpisode.isFiller) {
                            stringResource(
                                Res.string.player_next_episode_holding_play_filler,
                                alternateEpisode.episode,
                                remaining,
                            )
                        } else {
                            stringResource(
                                Res.string.player_next_episode_holding_skip_filler,
                                alternateEpisode.episode,
                                remaining,
                            )
                        }
                    } else null
                    val holdHint = if (isAlternatePlayable) {
                        if (alternateEpisode.isFiller) {
                            stringResource(
                                if (alternateEpisode.isRecap) Res.string.player_next_episode_hold_for_recap
                                else Res.string.player_next_episode_hold_for_filler,
                                alternateEpisode.episode,
                            )
                        } else {
                            stringResource(Res.string.player_next_episode_hold_to_skip_filler, alternateEpisode.episode)
                        }
                    } else null
                    val autoPlayStatus = when {
                        holdStatus != null -> holdStatus
                        stillWatchingCountdownSec != null ->
                            stringResource(Res.string.player_still_watching_countdown, stillWatchingCountdownSec)
                        !isPlayable && !nextEpisode.unairedMessage.isNullOrBlank() -> nextEpisode.unairedMessage
                        holdHint != null && autoPlayCountdownSec != null ->
                            stringResource(Res.string.player_next_episode_hold_countdown, holdHint, autoPlayCountdownSec)
                        holdHint != null -> holdHint
                        isAutoPlaySearching && autoPlaySourceName != null -> stringResource(Res.string.player_loading_preparing)
                        isAutoPlaySearching -> stringResource(Res.string.player_next_episode_finding_source)
                        !autoPlaySourceName.isNullOrBlank() && autoPlayCountdownSec != null ->
                            stringResource(
                                Res.string.player_next_episode_playing_via_countdown,
                                autoPlaySourceName,
                                autoPlayCountdownSec,
                            )
                        else -> null
                    }
                    // Reserve the status line so the tap target stays still during lookup.
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = autoPlayStatus.orEmpty(),
                        color = if (holdStatus != null) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.78f),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = if (holdStatus != null) FontWeight.Medium else FontWeight.Normal,
                    )
                }

                // Play badge
                Row(
                    modifier = Modifier
                        .padding(start = 4.dp)
                        .clip(CircleShape)
                        .border(1.dp, actionColor.copy(alpha = if (highlight) 0.65f else 0.2f), CircleShape)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isAutoPlaySearching) {
                        CircularProgressIndicator(Modifier.size(13.dp), color = Color.White, strokeWidth = 1.5.dp)
                    } else Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = if (isPlayable) actionColor else Color.White.copy(alpha = 0.65f),
                        modifier = Modifier.size(13.dp),
                    )
                    Text(
                        text = if (isPlayable) {
                            stringResource(if (skipping) Res.string.player_next_episode_skip_filler else Res.string.detail_btn_play)
                        } else {
                            stringResource(Res.string.player_next_episode_unaired)
                        },
                        color = if (isPlayable) actionColor else Color.White.copy(alpha = 0.72f),
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 3.dp),
                    )
                }

                // Exit badge
                if (stillWatchingCountdownSec != null) {
                    Row(
                        modifier = Modifier
                            .padding(start = 6.dp)
                            .clip(CircleShape)
                            .border(1.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            .clickable(onClick = onDismiss)
                            .padding(horizontal = 8.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.65f),
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = stringResource(Res.string.player_still_watching_exit),
                            color = Color.White.copy(alpha = 0.72f),
                            fontSize = 11.sp,
                            modifier = Modifier.padding(start = 3.dp),
                        )
                    }
                }
            }

            if (holdState.isHoldEngaged) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(Color.White.copy(alpha = 0.14f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(holdState.progress.value)
                            .height(3.dp)
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}
