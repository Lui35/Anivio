package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.pccompanion.CompanionQrScannerDialog
import com.nuvio.app.features.pccompanion.PcCompanionBitrateOption
import com.nuvio.app.features.pccompanion.PcCompanionPreset
import com.nuvio.app.features.pccompanion.PcCompanionRepository
import com.nuvio.app.features.pccompanion.PcCompanionResolution
import com.nuvio.app.features.pccompanion.PcCompanionUiState
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.settings_pc_companion_apply_recommended
import nuvio.composeapp.generated.resources.settings_pc_companion_auto_enhance_description
import nuvio.composeapp.generated.resources.settings_pc_companion_auto_enhance_title
import nuvio.composeapp.generated.resources.settings_pc_companion_bitrate_description
import nuvio.composeapp.generated.resources.settings_pc_companion_bitrate_title
import nuvio.composeapp.generated.resources.settings_pc_companion_endpoints
import nuvio.composeapp.generated.resources.settings_pc_companion_manual_confirm
import nuvio.composeapp.generated.resources.settings_pc_companion_manual_hint
import nuvio.composeapp.generated.resources.settings_pc_companion_manual_title
import nuvio.composeapp.generated.resources.settings_pc_companion_not_paired
import nuvio.composeapp.generated.resources.settings_pc_companion_not_paired_description
import nuvio.composeapp.generated.resources.settings_pc_companion_paired_with
import nuvio.composeapp.generated.resources.settings_pc_companion_paste_link
import nuvio.composeapp.generated.resources.settings_pc_companion_preset_title
import nuvio.composeapp.generated.resources.settings_pc_companion_resolution_description
import nuvio.composeapp.generated.resources.settings_pc_companion_resolution_title
import nuvio.composeapp.generated.resources.settings_pc_companion_scan_qr
import nuvio.composeapp.generated.resources.settings_pc_companion_section_connection
import nuvio.composeapp.generated.resources.settings_pc_companion_section_quality
import nuvio.composeapp.generated.resources.settings_pc_companion_section_speed
import nuvio.composeapp.generated.resources.settings_pc_companion_test_button
import nuvio.composeapp.generated.resources.settings_pc_companion_test_description
import nuvio.composeapp.generated.resources.settings_pc_companion_testing_button
import nuvio.composeapp.generated.resources.settings_pc_companion_unpair
import org.jetbrains.compose.resources.stringResource
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.pcCompanionSettingsContent(
    isTablet: Boolean,
    uiState: PcCompanionUiState,
) {
    item {
        val tokens = MaterialTheme.nuvio
        val scope = rememberCoroutineScope()
        var showScanner by remember { mutableStateOf(false) }
        var showManualDialog by remember { mutableStateOf(false) }
        var manualInput by remember { mutableStateOf("") }
        var manualPin by remember { mutableStateOf("") }
        var pairingInFlight by remember { mutableStateOf(false) }
        var lastPairingError by remember { mutableStateOf<String?>(null) }

        fun submitPairingInput(raw: String, pin: String = "") {
            if (pairingInFlight) return
            pairingInFlight = true
            lastPairingError = null
            scope.launch {
                val result = PcCompanionRepository.pairFromRawInput(rawInput = raw, pinOrToken = pin)
                pairingInFlight = false
                result
                    .onSuccess { message ->
                        lastPairingError = null
                        NuvioToastController.show(message)
                    }
                    .onFailure { err ->
                        val msg = err.message ?: "Pairing failed"
                        lastPairingError = msg
                        NuvioToastController.show(msg)
                    }
            }
        }

        CompanionQrScannerDialog(
            visible = showScanner,
            onScanned = { raw ->
                showScanner = false
                submitPairingInput(raw)
            },
            onDismiss = { showScanner = false },
        )

        if (showManualDialog) {
            val isUri = manualInput.trim().startsWith("anivio-pc://", ignoreCase = true)
            AlertDialog(
                onDismissRequest = { showManualDialog = false },
                title = { Text(stringResource(Res.string.settings_pc_companion_manual_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = manualInput,
                            onValueChange = { manualInput = it },
                            label = { Text("PC Link or IP (e.g. 192.168.137.1)") },
                            placeholder = { Text(stringResource(Res.string.settings_pc_companion_manual_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!isUri) {
                            OutlinedTextField(
                                value = manualPin,
                                onValueChange = { manualPin = it },
                                label = {
                                    Text(
                                        if (uiState.isPaired) {
                                            "Pairing PIN (optional — already paired)"
                                        } else {
                                            "6-digit Pairing PIN (shown on PC)"
                                        },
                                    )
                                },
                                placeholder = { Text("123456") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = manualInput.isNotBlank() && !pairingInFlight,
                        onClick = {
                            val raw = manualInput.trim()
                            val pin = manualPin.trim()
                            showManualDialog = false
                            submitPairingInput(raw, pin)
                        },
                    ) {
                        Text(stringResource(Res.string.settings_pc_companion_manual_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showManualDialog = false }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                },
            )
        }

        SettingsSection(
            title = stringResource(Res.string.settings_pc_companion_section_connection),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isTablet) 20.dp else 16.dp,
                            vertical = if (isTablet) 18.dp else 16.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Computer,
                            contentDescription = null,
                            tint = tokens.colors.accent,
                            modifier = Modifier.size(28.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (uiState.isPaired) {
                                    stringResource(
                                        Res.string.settings_pc_companion_paired_with,
                                        uiState.serverName.ifBlank { "Home PC" },
                                    )
                                } else {
                                    stringResource(Res.string.settings_pc_companion_not_paired)
                                },
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.colors.textPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = if (uiState.isPaired) {
                                    stringResource(
                                        Res.string.settings_pc_companion_endpoints,
                                        uiState.endpoints.joinToString(", "),
                                    )
                                } else {
                                    stringResource(Res.string.settings_pc_companion_not_paired_description)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.textMuted,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            enabled = !pairingInFlight,
                            onClick = { showScanner = true },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.colors.accent,
                                contentColor = tokens.colors.onAccent,
                            ),
                        ) {
                            if (pairingInFlight) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.colors.onAccent,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.QrCodeScanner,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(Res.string.settings_pc_companion_scan_qr))
                        }
                        OutlinedButton(
                            enabled = !pairingInFlight,
                            onClick = {
                                manualInput = uiState.lastReachableUrl.orEmpty()
                                manualPin = ""
                                showManualDialog = true
                            },
                        ) {
                            Text(stringResource(Res.string.settings_pc_companion_paste_link))
                        }
                        if (uiState.isPaired) {
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        val bundle = AddonRepository.exportAddonBundle()
                                        val res = PcCompanionRepository.sendAddonsToPc(bundle, mode = "merge")
                                        NuvioToastController.show(res.getOrElse { it.message ?: "Failed to send add-ons" })
                                    }
                                },
                            ) {
                                Text("Send Add-ons to PC")
                            }
                            OutlinedButton(
                                onClick = {
                                    PcCompanionRepository.unpair()
                                    lastPairingError = null
                                    NuvioToastController.show("Unpaired from PC")
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.LinkOff,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(Res.string.settings_pc_companion_unpair))
                            }
                        }
                    }

                    if (uiState.isPaired && !uiState.lastReachableUrl.isNullOrBlank()) {
                        Text(
                            text = "PC Web App: ${uiState.lastReachableUrl.trimEnd('/')}/app  (or http://127.0.0.1:8765/app on your PC)",
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.colors.accent,
                        )
                    }

                    lastPairingError?.let { errorMsg ->
                        Text(
                            text = errorMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }

    item {
        val tokens = MaterialTheme.nuvio
        val testResult = uiState.lastTestResult
        SettingsSection(
            title = stringResource(Res.string.settings_pc_companion_section_speed),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isTablet) 20.dp else 16.dp,
                            vertical = if (isTablet) 18.dp else 16.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(Res.string.settings_pc_companion_test_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textMuted,
                    )

                    if (testResult != null) {
                        if (testResult.isHealthy) {
                            val mbpsText = testResult.throughputMbps?.let { ((it * 10.0).roundToInt() / 10.0).toString() } ?: "-"
                            val rttText = testResult.latencyMs?.toString() ?: "-"
                            Text(
                                text = "Connected: ${testResult.reachableUrl} • Latency ${rttText} ms • Speed ${mbpsText} Mbps",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.colors.accent,
                                fontWeight = FontWeight.Medium,
                            )
                            val gpuLine = listOfNotNull(
                                testResult.gpuName?.takeIf { it.isNotBlank() },
                                if (testResult.shadersReady) "Anime4K Shaders Ready" else "Shaders Downloading",
                            ).joinToString(" • ")
                            if (gpuLine.isNotBlank()) {
                                Text(
                                    text = gpuLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.colors.textMuted,
                                )
                            }
                            Text(
                                text = "Recommended: ${testResult.recommendedPreset.label} • ${testResult.recommendedResolution.label} • ${testResult.recommendedBitrate.label}",
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.colors.textPrimary,
                            )
                        } else {
                            Text(
                                text = testResult.errorMessage ?: "PC unreachable on saved endpoints.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            enabled = uiState.endpoints.isNotEmpty() && !uiState.isTestingConnection,
                            onClick = { PcCompanionRepository.testConnection() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.colors.accent,
                                contentColor = tokens.colors.onAccent,
                            ),
                        ) {
                            if (uiState.isTestingConnection) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = tokens.colors.onAccent,
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Speed,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                stringResource(
                                    if (uiState.isTestingConnection) {
                                        Res.string.settings_pc_companion_testing_button
                                    } else {
                                        Res.string.settings_pc_companion_test_button
                                    },
                                ),
                            )
                        }

                        if (testResult?.isHealthy == true) {
                            OutlinedButton(
                                onClick = {
                                    PcCompanionRepository.applyRecommendedFromTest()
                                    NuvioToastController.show("Applied recommended Anime4K profile")
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.AutoAwesome,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(Res.string.settings_pc_companion_apply_recommended))
                            }
                        }
                    }
                }
            }
        }
    }

    item {
        val tokens = MaterialTheme.nuvio
        val clipboardManager = LocalClipboardManager.current
        val scope = rememberCoroutineScope()
        var showBackupImport by remember { mutableStateOf(false) }
        var backupInput by remember { mutableStateOf("") }
        var includeToken by remember { mutableStateOf(true) }

        if (showBackupImport) {
            AlertDialog(
                onDismissRequest = { showBackupImport = false },
                title = { Text("Import Anivio Backup") },
                text = {
                    OutlinedTextField(
                        value = backupInput,
                        onValueChange = { backupInput = it },
                        placeholder = { Text("Paste anivio-backup://v1:… or add-ons bundle") },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = backupInput.isNotBlank(),
                        onClick = {
                            val raw = backupInput.trim()
                            showBackupImport = false
                            scope.launch {
                                val parsed = parseAnivioBackup(raw)
                                parsed.onSuccess { bundle ->
                                    val summary = applyAnivioBackup(bundle)
                                    NuvioToastController.show(
                                        "Restored ${summary.addonsImported} add-ons + settings",
                                    )
                                }.onFailure { err ->
                                    NuvioToastController.show(err.message ?: "Invalid backup")
                                }
                            }
                        },
                    ) {
                        Text("Import")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBackupImport = false }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                },
            )
        }

        SettingsSection(
            title = "BACKUP & TRANSFER",
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            horizontal = if (isTablet) 20.dp else 16.dp,
                            vertical = if (isTablet) 18.dp else 16.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = "Copy all add-ons, theme, AMOLED, Anime4K preset, IntroDB/Anime-Skip keys, and AniList setup in one string to paste into Anivio PC.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.colors.textMuted,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                val encoded = exportAnivioBackup(includeAniListToken = includeToken)
                                clipboardManager.setText(AnnotatedString(encoded))
                                NuvioToastController.show("Copied full Anivio backup to clipboard")
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = tokens.colors.accent,
                                contentColor = tokens.colors.onAccent,
                            ),
                        ) {
                            Text("Export Everything")
                        }
                        OutlinedButton(
                            onClick = {
                                backupInput = ""
                                showBackupImport = true
                            },
                        ) {
                            Text("Import Backup")
                        }
                    }
                    SettingsSwitchRow(
                        title = "Include API keys & AniList token",
                        description = "Includes IntroDB API key, Anime-Skip Client ID, and AniList token. Keep this string private.",
                        checked = includeToken,
                        isTablet = isTablet,
                        onCheckedChange = { includeToken = it },
                    )
                }
            }
        }
    }

    item {
        SettingsSection(
            title = stringResource(Res.string.settings_pc_companion_section_quality),
            isTablet = isTablet,
        ) {
            SettingsGroup(isTablet = isTablet) {
                SettingsSwitchRow(
                    title = stringResource(Res.string.settings_pc_companion_auto_enhance_title),
                    description = stringResource(Res.string.settings_pc_companion_auto_enhance_description),
                    checked = uiState.autoEnhanceAnime,
                    enabled = uiState.isPaired,
                    isTablet = isTablet,
                    onCheckedChange = PcCompanionRepository::setAutoEnhanceAnime,
                )
                SettingsGroupDivider(isTablet = isTablet)
                SettingsChipRow(
                    title = stringResource(Res.string.settings_pc_companion_preset_title),
                    description = uiState.preset.description,
                    isTablet = isTablet,
                ) {
                    PcCompanionPreset.entries.forEach { preset ->
                        Chip(
                            label = preset.label,
                            selected = uiState.preset == preset,
                            onClick = { PcCompanionRepository.setPreset(preset) },
                        )
                    }
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsChipRow(
                    title = stringResource(Res.string.settings_pc_companion_resolution_title),
                    description = stringResource(Res.string.settings_pc_companion_resolution_description),
                    isTablet = isTablet,
                ) {
                    PcCompanionResolution.entries.forEach { resolution ->
                        Chip(
                            label = resolution.label,
                            selected = uiState.resolution == resolution,
                            onClick = { PcCompanionRepository.setResolution(resolution) },
                        )
                    }
                }
                SettingsGroupDivider(isTablet = isTablet)
                SettingsChipRow(
                    title = stringResource(Res.string.settings_pc_companion_bitrate_title),
                    description = stringResource(Res.string.settings_pc_companion_bitrate_description),
                    isTablet = isTablet,
                ) {
                    PcCompanionBitrateOption.entries.forEach { option ->
                        Chip(
                            label = option.label,
                            selected = uiState.bitrate == option,
                            onClick = { PcCompanionRepository.setBitrate(option) },
                        )
                    }
                }
            }
        }
    }
}
