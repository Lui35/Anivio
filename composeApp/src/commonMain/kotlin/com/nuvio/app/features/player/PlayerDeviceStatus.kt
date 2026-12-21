package com.nuvio.app.features.player

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.app.core.format.formatLocalTime
import com.nuvio.app.core.ui.nuvioTypeScale
import kotlinx.coroutines.delay
import kotlin.time.Clock

@Composable
internal expect fun rememberBatteryReader(): () -> Int?

@Composable
internal fun PlayerDeviceStatus(modifier: Modifier = Modifier) {
    val readBattery = rememberBatteryReader()
    val status by produceState("", readBattery) {
        while (true) {
            val now = Clock.System.now().toEpochMilliseconds()
            val time = formatLocalTime(now)
            value = readBattery()?.let { "$time   ·   $it%" } ?: time
            delay(minOf(15_000L, 60_000L - now % 60_000L))
        }
    }
    Text(
        text = status,
        modifier = modifier,
        style = MaterialTheme.nuvioTypeScale.bodyMd.copy(shadow = Shadow(Color.Black, blurRadius = 4f)),
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        maxLines = 1,
    )
}
