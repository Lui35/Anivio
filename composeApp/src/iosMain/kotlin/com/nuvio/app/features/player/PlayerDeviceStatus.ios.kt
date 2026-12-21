package com.nuvio.app.features.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIDeviceBatteryLevelDidChangeNotification
import platform.UIKit.UIDeviceBatteryStateDidChangeNotification
import kotlin.math.roundToInt

@Composable
internal actual fun rememberBatteryPercentage(): Int? = produceState<Int?>(null) {
    val device = UIDevice.currentDevice
    val wasEnabled = device.batteryMonitoringEnabled
    device.batteryMonitoringEnabled = true

    fun refresh() {
        value = device.batteryLevel.takeIf { it in 0f..1f }?.let { (it * 100).roundToInt() }
    }

    val center = NSNotificationCenter.defaultCenter
    val observers = listOf(
        UIDeviceBatteryLevelDidChangeNotification,
        UIDeviceBatteryStateDidChangeNotification,
        UIApplicationDidBecomeActiveNotification,
    ).map { name ->
        center.addObserverForName(name, null, NSOperationQueue.mainQueue) { refresh() }
    }
    try {
        // iOS rate-limits battery notifications. Recheck while controls stay visible.
        while (true) {
            refresh()
            delay(5_000L)
        }
    } finally {
        observers.forEach { center.removeObserver(it) }
        device.batteryMonitoringEnabled = wasEnabled
    }
}.value
