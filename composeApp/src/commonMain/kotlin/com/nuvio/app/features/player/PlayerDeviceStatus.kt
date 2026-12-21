package com.nuvio.app.features.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.core.ui.nuvioTypeScale
import kotlinx.coroutines.delay
import kotlin.time.Clock

@Composable
internal expect fun rememberBatteryPercentage(): Int?

@Composable
internal fun PlayerDeviceStatus(modifier: Modifier = Modifier) {
    val settings by PlayerSettingsRepository.uiState.collectAsStateWithLifecycle()
    val battery = if (settings.showPlayerBattery) rememberBatteryPercentage() else null
    if (!settings.showPlayerClock && battery == null) return

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (settings.showPlayerClock) PlayerClock()
        if (battery != null) BatteryIcon(battery)
    }
}

@Composable
private fun PlayerClock() {
    val time by produceState("") {
        while (true) {
            val now = Clock.System.now().toEpochMilliseconds()
            value = formatLocalTime(now)
            delay(60_000L - now % 60_000L)
        }
    }
    Text(
        text = time,
        style = MaterialTheme.nuvioTypeScale.bodyMd.copy(shadow = Shadow(Color.Black, blurRadius = 4f)),
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        maxLines = 1,
    )
}

@Composable
private fun BatteryIcon(percent: Int) {
    Row(
        modifier = Modifier.clearAndSetSemantics { contentDescription = "$percent%" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Box(
            modifier = Modifier
                .background(Color.White, RoundedCornerShape(4.dp))
                .sizeIn(minWidth = 28.dp, minHeight = 15.dp)
                .padding(horizontal = 3.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = percent.toString(),
                color = Color.Black,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                maxLines = 1,
            )
        }
        Spacer(Modifier.size(2.dp, 6.dp).background(Color.White, RoundedCornerShape(1.dp)))
    }
}
