package com.nuvio.app.features.player.skip

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_skip
import nuvio.composeapp.generated.resources.player_skip_intro
import nuvio.composeapp.generated.resources.player_skip_preview
import nuvio.composeapp.generated.resources.player_skip_mixed_intro
import nuvio.composeapp.generated.resources.player_skip_mixed_outro
import nuvio.composeapp.generated.resources.player_skip_outro
import nuvio.composeapp.generated.resources.player_skip_recap
import nuvio.composeapp.generated.resources.player_skip_movie_credits
import nuvio.composeapp.generated.resources.player_skip_to_post_credits
import org.jetbrains.compose.resources.stringResource

@Composable
fun SkipIntroButton(
    interval: SkipInterval?,
    dismissed: Boolean,
    controlsVisible: Boolean,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    skipsToPostCredits: Boolean = false,
) {
    var lastType by remember { mutableStateOf(interval?.type) }
    var lastSkipsToPostCredits by remember { mutableStateOf(skipsToPostCredits) }
    val canSkip = interval?.internalSkipAction(emptyList()) != null
    if (canSkip) {
        lastType = interval?.type
        lastSkipsToPostCredits = skipsToPostCredits
    }
    val shouldShow = canSkip && (!dismissed || controlsVisible)

    AnimatedVisibility(
        visible = shouldShow,
        enter = fadeIn(tween(300)) + scaleIn(tween(300), initialScale = 0.8f),
        exit = fadeOut(tween(200)) + scaleOut(tween(200), targetScale = 0.8f),
        modifier = modifier,
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .clip(shape)
                .background(Color(0xFF1E1E1E).copy(alpha = 0.85f))
                .clickable(enabled = canSkip) { onSkip() },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = skipLabel(lastType, lastSkipsToPostCredits),
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            Box(
                Modifier.fillMaxWidth().height(3.dp).background(segmentColor(lastType.orEmpty())),
            )
        }
    }
}

@Composable
private fun skipLabel(type: String?, skipsToPostCredits: Boolean): String =
    when (type?.lowercase()) {
        "intro", "op" -> stringResource(Res.string.player_skip_intro)
        "mixed-op" -> stringResource(Res.string.player_skip_mixed_intro)
        "mixed-ed" -> stringResource(Res.string.player_skip_mixed_outro)
        "preview" -> stringResource(Res.string.player_skip_preview)
        "outro", "ed", "credits" -> stringResource(
            if (skipsToPostCredits) Res.string.player_skip_to_post_credits else Res.string.player_skip_outro,
        )
        "recap" -> stringResource(Res.string.player_skip_recap)
        "movie-credits" -> stringResource(
            if (skipsToPostCredits) Res.string.player_skip_to_post_credits else Res.string.player_skip_movie_credits,
        )
        else -> stringResource(Res.string.player_skip)
    }

internal fun segmentColor(type: String): Color = when (segmentCategory(type)) {
    "opening" -> Color(0xFF53D8FF)
    "recap" -> Color(0xFFFFC65C)
    "ending", "movie-credits" -> Color(0xFFBA98FF)
    "preview" -> Color(0xFFFF8699)
    "post-credits" -> Color(0xFF56E3AD)
    else -> Color.Transparent
}
