package com.nuvio.app.features.player

import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberBatteryReader(): () -> Int? {
    val context = LocalContext.current
    return remember(context) {
        val battery = context.getSystemService(BatteryManager::class.java)
        return@remember {
            battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
        }
    }
}
