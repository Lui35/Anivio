package com.nuvio.app.features.pccompanion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.DialogSurface

@Composable
internal actual fun CompanionQrScannerDialog(
    visible: Boolean,
    onScanned: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var pastedLink by remember { mutableStateOf("") }
    DialogSurface(
        onDismissRequest = onDismiss,
        title = "Pair with PC",
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Paste the anivio-pc:// pairing link copied from your PC Companion dashboard:",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = pastedLink,
                onValueChange = { pastedLink = it },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("anivio-pc://pair?...") },
            )
            Button(
                onClick = { if (pastedLink.isNotBlank()) onScanned(pastedLink.trim()) },
                modifier = Modifier.fillMaxWidth(),
                enabled = pastedLink.isNotBlank(),
            ) {
                Text("Pair")
            }
        }
    }
}
