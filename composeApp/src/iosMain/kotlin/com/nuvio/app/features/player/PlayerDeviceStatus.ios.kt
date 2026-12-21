package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import platform.UIKit.UIDevice
import kotlin.math.roundToInt

@Composable
internal actual fun rememberBatteryReader(): () -> Int? {
    val device = UIDevice.currentDevice
    DisposableEffect(device) {
        val wasEnabled = device.batteryMonitoringEnabled
        device.batteryMonitoringEnabled = true
        onDispose { device.batteryMonitoringEnabled = wasEnabled }
    }
    return remember(device) {
        { device.batteryLevel.takeIf { it in 0f..1f }?.let { (it * 100).roundToInt() } }
    }
}
