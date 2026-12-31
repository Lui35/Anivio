package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.Chip
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.addons.AddonImportMode
import com.nuvio.app.features.addons.AddonRepository
import com.nuvio.app.features.addons.parseAddonBundleInput
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.action_cancel
import nuvio.composeapp.generated.resources.addons_bundle_empty_export
import nuvio.composeapp.generated.resources.addons_bundle_exported_count
import nuvio.composeapp.generated.resources.addons_bundle_mode_merge
import nuvio.composeapp.generated.resources.addons_bundle_mode_replace
import nuvio.composeapp.generated.resources.addons_bundle_paste_hint
import nuvio.composeapp.generated.resources.backup_addons_description
import nuvio.composeapp.generated.resources.backup_addons_export
import nuvio.composeapp.generated.resources.backup_addons_import
import nuvio.composeapp.generated.resources.backup_addons_import_title
import nuvio.composeapp.generated.resources.backup_full_copied
import nuvio.composeapp.generated.resources.backup_full_description
import nuvio.composeapp.generated.resources.backup_full_export
import nuvio.composeapp.generated.resources.backup_full_import
import nuvio.composeapp.generated.resources.backup_full_import_hint
import nuvio.composeapp.generated.resources.backup_full_import_title
import nuvio.composeapp.generated.resources.backup_include_secrets_description
import nuvio.composeapp.generated.resources.backup_include_secrets_title
import nuvio.composeapp.generated.resources.backup_section_addons
import nuvio.composeapp.generated.resources.backup_section_full
import org.jetbrains.compose.resources.stringResource

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.backupTransferSettingsContent(
    isTablet: Boolean,
) {
    item {
        val tokens = MaterialTheme.nuvio
        val clipboardManager = LocalClipboardManager.current
        val scope = rememberCoroutineScope()
        val addonsState by AddonRepository.uiState.collectAsStateWithLifecycle()

        var showFullImportDialog by remember { mutableStateOf(false) }
        var fullImportInput by remember { mutableStateOf("") }
        var fullAddonMode by remember { mutableStateOf(AddonImportMode.MERGE) }
        var includeSecrets by remember { mutableStateOf(true) }

        var showAddonsImportDialog by remember { mutableStateOf(false) }
        var addonsImportInput by remember { mutableStateOf("") }
        var addonsImportMode by remember { mutableStateOf(AddonImportMode.MERGE) }

        val fullCopiedMessage = stringResource(Res.string.backup_full_copied)
        val emptyAddonsMessage = stringResource(Res.string.addons_bundle_empty_export)
        val addonsExportedTemplate = stringResource(Res.string.addons_bundle_exported_count, addonsState.addons.size)

        if (showFullImportDialog) {
            AlertDialog(
                onDismissRequest = { showFullImportDialog = false },
                title = { Text(stringResource(Res.string.backup_full_import_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = fullImportInput,
                            onValueChange = { fullImportInput = it },
                            placeholder = { Text(stringResource(Res.string.backup_full_import_hint)) },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Chip(
                                label = stringResource(Res.string.addons_bundle_mode_merge),
                                selected = fullAddonMode == AddonImportMode.MERGE,
                                onClick = { fullAddonMode = AddonImportMode.MERGE },
                            )
                            Chip(
                                label = stringResource(Res.string.addons_bundle_mode_replace),
                                selected = fullAddonMode == AddonImportMode.REPLACE,
                                onClick = { fullAddonMode = AddonImportMode.REPLACE },
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = fullImportInput.isNotBlank(),
                        onClick = {
                            val raw = fullImportInput.trim()
                            val mode = fullAddonMode
                            showFullImportDialog = false
                            scope.launch {
                                parseAnivioBackup(raw)
                                    .onSuccess { bundle ->
                                        val summary = applyAnivioBackup(bundle, mode)
                                        NuvioToastController.show(
                                            "Restored ${summary.addonsImported} add-ons + settings",
                                        )
                                    }
                                    .onFailure { err ->
                                        NuvioToastController.show(err.message ?: "Invalid backup")
                                    }
                            }
                        },
                    ) {
                        Text(stringResource(Res.string.backup_full_import))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showFullImportDialog = false }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                },
            )
        }

        if (showAddonsImportDialog) {
            AlertDialog(
                onDismissRequest = { showAddonsImportDialog = false },
                title = { Text(stringResource(Res.string.backup_addons_import_title)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(
                            value = addonsImportInput,
                            onValueChange = { addonsImportInput = it },
                            placeholder = { Text(stringResource(Res.string.addons_bundle_paste_hint)) },
                            minLines = 3,
                            maxLines = 6,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Chip(
                                label = stringResource(Res.string.addons_bundle_mode_merge),
                                selected = addonsImportMode == AddonImportMode.MERGE,
                                onClick = { addonsImportMode = AddonImportMode.MERGE },
                            )
                            Chip(
                                label = stringResource(Res.string.addons_bundle_mode_replace),
                                selected = addonsImportMode == AddonImportMode.REPLACE,
                                onClick = { addonsImportMode = AddonImportMode.REPLACE },
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = addonsImportInput.isNotBlank(),
                        onClick = {
                            val raw = addonsImportInput.trim()
                            val mode = addonsImportMode
                            showAddonsImportDialog = false
                            scope.launch {
                                val parsed = parseAddonBundleInput(raw)
                                if (!parsed.isValid) {
                                    NuvioToastController.show(parsed.errorMessage ?: "Invalid add-ons bundle")
                                    return@launch
                                }
                                val res = AddonRepository.importAddonBundle(parsed.entries, mode)
                                val count = if (mode == AddonImportMode.REPLACE) res.totalAfterImport else res.addedCount
                                NuvioToastController.show(
                                    if (mode == AddonImportMode.REPLACE) {
                                        "Replaced with $count add-ons"
                                    } else {
                                        "Imported $count new add-ons (${res.totalAfterImport} total)"
                                    },
                                )
                            }
                        },
                    ) {
                        Text(stringResource(Res.string.backup_addons_import))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showAddonsImportDialog = false }) {
                        Text(stringResource(Res.string.action_cancel))
                    }
                },
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(if (isTablet) 18.dp else 12.dp)) {
            SettingsSection(
                title = stringResource(Res.string.backup_section_full),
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
                            text = stringResource(Res.string.backup_full_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                onClick = {
                                    val encoded = exportAnivioBackup(includeAniListToken = includeSecrets)
                                    clipboardManager.setText(AnnotatedString(encoded))
                                    NuvioToastController.show(fullCopiedMessage)
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = tokens.colors.accent,
                                    contentColor = tokens.colors.onAccent,
                                ),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Upload,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(Res.string.backup_full_export))
                            }
                            OutlinedButton(
                                onClick = {
                                    fullImportInput = ""
                                    fullAddonMode = AddonImportMode.MERGE
                                    showFullImportDialog = true
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(Res.string.backup_full_import))
                            }
                        }
                    }
                    SettingsGroupDivider(isTablet = isTablet)
                    SettingsSwitchRow(
                        title = stringResource(Res.string.backup_include_secrets_title),
                        description = stringResource(Res.string.backup_include_secrets_description),
                        checked = includeSecrets,
                        isTablet = isTablet,
                        onCheckedChange = { includeSecrets = it },
                    )
                }
            }

            SettingsSection(
                title = stringResource(Res.string.backup_section_addons),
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
                            text = stringResource(Res.string.backup_addons_description),
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.colors.textMuted,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                onClick = {
                                    if (addonsState.addons.isEmpty()) {
                                        NuvioToastController.show(emptyAddonsMessage)
                                    } else {
                                        val bundle = AddonRepository.exportAddonBundle()
                                        clipboardManager.setText(AnnotatedString(bundle))
                                        NuvioToastController.show(addonsExportedTemplate)
                                    }
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(Res.string.backup_addons_export))
                            }
                            OutlinedButton(
                                onClick = {
                                    addonsImportInput = ""
                                    addonsImportMode = AddonImportMode.MERGE
                                    showAddonsImportDialog = true
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPaste,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(Res.string.backup_addons_import))
                            }
                        }
                    }
                }
            }
        }
    }
}
