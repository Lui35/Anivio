package com.nuvio.app.features.pccompanion

import androidx.compose.runtime.Composable

@Composable
internal expect fun CompanionQrScannerDialog(
    visible: Boolean,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
)
