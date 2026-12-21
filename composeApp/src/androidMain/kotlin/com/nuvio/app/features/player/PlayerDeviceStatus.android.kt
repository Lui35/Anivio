package com.nuvio.app.features.player

import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

@Composable
internal actual fun rememberBatteryPercentage(): Int? {
    val context = LocalContext.current
    return produceState<Int?>(null, context) {
        val battery = context.getSystemService(BatteryManager::class.java)
        while (true) {
            value = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            delay(15_000L)
        }
    }.value
}
