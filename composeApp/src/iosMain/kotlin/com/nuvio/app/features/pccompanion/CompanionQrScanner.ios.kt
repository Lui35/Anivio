package com.nuvio.app.features.pccompanion

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

interface CompanionQrBridge {
    fun presentScanner(onScanned: (String) -> Unit, onDismiss: () -> Unit)
}

object CompanionQrBridgeRegistry {
    private var registered: CompanionQrBridge? = null

    fun register(bridge: CompanionQrBridge) {
        registered = bridge
    }

    internal fun get(): CompanionQrBridge? = registered
}

@Composable
internal actual fun CompanionQrScannerDialog(
    visible: Boolean,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return

    val currentOnScanned by rememberUpdatedState(onScanned)
    val currentOnDismiss by rememberUpdatedState(onDismiss)

    LaunchedEffect(visible) {
        val bridge = CompanionQrBridgeRegistry.get()
        if (bridge != null) {
            bridge.presentScanner(
                onScanned = { code -> currentOnScanned(code) },
                onDismiss = { currentOnDismiss() },
            )
        } else {
            currentOnDismiss()
        }
    }
}
