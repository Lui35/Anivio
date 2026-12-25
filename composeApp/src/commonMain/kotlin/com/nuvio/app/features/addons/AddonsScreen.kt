package com.nuvio.app.features.addons

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.build.AppFeaturePolicy
import coil3.compose.AsyncImage
import com.nuvio.app.core.ui.LocalNuvioReorderSession
import com.nuvio.app.core.ui.NuvioDragHandle
import com.nuvio.app.core.ui.NuvioIconActionButton
import com.nuvio.app.core.ui.NuvioInfoBadge
import com.nuvio.app.core.ui.NuvioInputField
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioReorderableItem
import com.nuvio.app.core.ui.NuvioScreen
import com.nuvio.app.core.ui.NuvioScreenHeader
import com.nuvio.app.core.ui.NuvioSectionLabel
import com.nuvio.app.core.ui.NuvioStatusModal
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.NuvioToastController
import com.nuvio.app.core.ui.nuvio
import com.nuvio.app.features.pccompanion.PcCompanionRepository
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import com.nuvio.app.features.usenet.UsenetNoticeDialog
import com.nuvio.app.features.usenet.UsenetRepository
import com.nuvio.app.features.usenet.UsenetSourceConfiguration
import org.jetbrains.compose.resources.stringResource
import sh.calvin.reorderable.ReorderableCollectionItemScope

@Composable
fun AddonsScreen(
    modifier: Modifier = Modifier,
    title: String? = null,
    onBack: (() -> Unit)? = null,
) {
    val rows = rememberAddonListRows()
    NuvioScreen(
        modifier = modifier,
        onReorder = ::moveAddonListRow,
    ) {
        stickyHeader {
            NuvioScreenHeader(
                title = title ?: stringResource(Res.string.addon_title),
                onBack = onBack,
            ) {
            }
        }
        addonsPageContent(rows)
    }
}

internal fun LazyListScope.addonsPageContent(rows: List<AddonListRow>) {
    item(key = ADDONS_PAGE_HEADER_KEY) {
        AddonsPageHeader(modifier = Modifier.fillMaxWidth())
    }
    items(rows, key = { it.reorderKey }) { row ->
        AddonListRowItem(row)
    }
}

private const val ADDONS_PAGE_HEADER_KEY = "addons-page-header"
private const val OPEN_SUBTITLES_V3_MANIFEST = "https://opensubtitles-v3.strem.io/manifest.json"
private const val OPEN_SUBTITLES_PLUS_SETUP = "https://opensubtitles.stremio.homes/"
private const val SUBSENSE_SETUP = "https://subsense.nepiraw.com/configure"
private const val OPEN_SUBTITLES_PRO_SETUP = "https://opensubtitlesv3-pro.dexter21767.com/configure/"
private const val ELFHOSTED_SUBMAKER_SETUP = "https://submaker.elfhosted.com/configure"

@Composable
private fun AddonsPageHeader(
    modifier: Modifier = Modifier,
) {
    val uiState by AddonRepository.uiState.collectAsStateWithLifecycle()
    val pcState by remember { PcCompanionRepository.ensureLoaded(); PcCompanionRepository.uiState }.collectAsStateWithLifecycle()
    val pendingTrackingConsent by AddonRepository.pendingTrackingConsent.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    var addonUrl by rememberSaveable { mutableStateOf("") }
    var formMessage by rememberSaveable { mutableStateOf<String?>(null) }
    var installModalState by remember { mutableStateOf<AddonInstallModalState?>(null) }
    var showImportBundleDialog by rememberSaveable { mutableStateOf(false) }
    var importBundleInput by rememberSaveable { mutableStateOf("") }
    var importMode by rememberSaveable { mutableStateOf(AddonImportMode.MERGE) }
    val enterAddonUrlMessage = stringResource(Res.string.addons_error_enter_url)
    val emptyExportMessage = stringResource(Res.string.addons_bundle_empty_export)
    val usePersonalMediaCopy = AppFeaturePolicy.personalMediaAddonCopyEnabled
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current

    fun installAddon(requestedUrl: String) {
        if (installModalState == AddonInstallModalState.Checking) return
        formMessage = null
        installModalState = AddonInstallModalState.Checking
        coroutineScope.launch {
            installModalState = when (val result = AddonRepository.addAddon(requestedUrl)) {
                is AddAddonResult.Success -> {
                    if (addonUrl.trim() == requestedUrl) addonUrl = ""
                    AddonInstallModalState.Success(result.manifest.name)
                }

                is AddAddonResult.TrackingConsentRequired -> {
                    AddonRepository.requestTrackingConsent(result.manifest)
                    null
                }

                is AddAddonResult.Error -> AddonInstallModalState.Error(result.message)
            }
        }
    }

    val overview = remember(uiState.addons) { uiState.addons.toOverview() }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionHeader(stringResource(Res.string.addons_section_overview))
        OverviewCard(
            overview = overview,
            onExportAll = {
                if (uiState.addons.isEmpty()) {
                    NuvioToastController.show(emptyExportMessage)
                } else {
                    val bundle = AddonRepository.exportAddonBundle()
                    clipboardManager.setText(AnnotatedString(bundle))
                    NuvioToastController.show("Copied ${uiState.addons.size} add-ons to clipboard")
                }
            },
            onImportBundle = {
                importBundleInput = ""
                importMode = AddonImportMode.MERGE
                showImportBundleDialog = true
            },
            onSendToPc = if (pcState.isPaired && uiState.addons.isNotEmpty()) {
                {
                    val bundle = AddonRepository.exportAddonBundle()
                    coroutineScope.launch {
                        val res = PcCompanionRepository.sendAddonsToPc(bundle, mode = "merge")
                        NuvioToastController.show(res.getOrElse { it.message ?: "Failed to send to PC" })
                    }
                }
            } else {
                null
            },
        )

        SectionHeader(stringResource(Res.string.addons_section_add_addon))
        AddAddonCard(
            addonUrl = addonUrl,
            formMessage = formMessage,
            usePersonalMediaCopy = usePersonalMediaCopy,
            onAddonUrlChange = {
                addonUrl = it
                formMessage = null
            },
            onAddClick = {
                val requestedUrl = addonUrl.trim()
                if (requestedUrl.isBlank()) {
                    formMessage = enterAddonUrlMessage
                    return@AddAddonCard
                }
                if (isLikelyAddonBundleInput(requestedUrl)) {
                    importBundleInput = requestedUrl
                    importMode = AddonImportMode.MERGE
                    showImportBundleDialog = true
                    addonUrl = ""
                    return@AddAddonCard
                }

                installAddon(requestedUrl)
            },
        )

        if (!usePersonalMediaCopy) {
            SectionHeader(stringResource(Res.string.subtitle_addon_presets))
            NuvioSurfaceCard {
                Text(
                    text = stringResource(Res.string.subtitle_addon_configure_description),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val openSubtitles = uiState.addons.firstOrNull { it.manifestUrl == OPEN_SUBTITLES_V3_MANIFEST }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (openSubtitles == null) installAddon(OPEN_SUBTITLES_V3_MANIFEST)
                            else AddonRepository.setAddonEnabled(OPEN_SUBTITLES_V3_MANIFEST, true)
                        },
                        enabled = openSubtitles?.enabled != true && installModalState != AddonInstallModalState.Checking,
                    ) {
                        Text("OpenSubtitles v3")
                    }
                    mapOf(
                        "SubSense" to SUBSENSE_SETUP,
                        "OpenSubtitles v3 Plus" to OPEN_SUBTITLES_PLUS_SETUP,
                        "OpenSubtitles Pro" to OPEN_SUBTITLES_PRO_SETUP,
                        "SubMaker (ElfHosted)" to ELFHOSTED_SUBMAKER_SETUP,
                    ).forEach { (name, url) ->
                        OutlinedButton(onClick = { runCatching { uriHandler.openUri(url) } }) {
                            Text(name)
                        }
                    }
                }
            }
        }

        SectionHeader(stringResource(Res.string.addons_section_installed))
        if (uiState.addons.isEmpty()) {
            EmptyStateCard(usePersonalMediaCopy = usePersonalMediaCopy)
        }
    }

    if (showImportBundleDialog) {
        val parsed = remember(importBundleInput) { parseAddonBundleInput(importBundleInput) }
        val existingUrls = remember(uiState.addons) { uiState.addons.map(ManagedAddon::manifestUrl).toSet() }
        val newCount = remember(parsed, existingUrls) {
            parsed.entries.count { it.url !in existingUrls }
        }
        val alreadyInstalledCount = parsed.entries.size - newCount
        AlertDialog(
            onDismissRequest = { showImportBundleDialog = false },
            title = { Text(stringResource(Res.string.addons_bundle_title_import)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = importBundleInput,
                        onValueChange = { importBundleInput = it },
                        placeholder = { Text(stringResource(Res.string.addons_bundle_paste_hint)) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (importBundleInput.isNotBlank()) {
                        if (parsed.isValid) {
                            val summary = buildString {
                                append("Found ${parsed.entries.size} add-ons")
                                append(" ($newCount new")
                                if (alreadyInstalledCount > 0) append(", $alreadyInstalledCount already installed")
                                if (parsed.skippedCount > 0) append(", ${parsed.skippedCount} invalid skipped")
                                append(")")
                            }
                            Text(
                                text = summary,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        } else {
                            Text(
                                text = parsed.errorMessage ?: "Invalid add-on bundle.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RadioButton(
                                selected = importMode == AddonImportMode.MERGE,
                                onClick = { importMode = AddonImportMode.MERGE },
                            )
                            Text(
                                text = stringResource(Res.string.addons_bundle_mode_merge),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            RadioButton(
                                selected = importMode == AddonImportMode.REPLACE,
                                onClick = { importMode = AddonImportMode.REPLACE },
                            )
                            Text(
                                text = stringResource(Res.string.addons_bundle_mode_replace),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = parsed.isValid,
                    onClick = {
                        val entriesToImport = parsed.entries
                        val selectedMode = importMode
                        showImportBundleDialog = false
                        coroutineScope.launch {
                            val summary = AddonRepository.importAddonBundle(entriesToImport, selectedMode)
                            if (summary.errorMessage != null) {
                                NuvioToastController.show(summary.errorMessage)
                            } else {
                                val msg = if (selectedMode == AddonImportMode.REPLACE) {
                                    "Replaced list: ${summary.totalAfterImport} add-ons (${summary.addedCount} new)"
                                } else {
                                    "Imported ${summary.addedCount} new add-ons (${summary.skippedExistingCount} skipped)"
                                }
                                NuvioToastController.show(msg)
                            }
                        }
                    },
                ) {
                    Text(stringResource(Res.string.addons_bundle_import))
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportBundleDialog = false }) {
                    Text(stringResource(Res.string.action_cancel))
                }
            },
        )
    }

    val trackingConsentManifest = pendingTrackingConsent
    if (trackingConsentManifest != null) {
        TrackingAddonConsentDialog(
            manifest = trackingConsentManifest,
            onInstall = {
                installModalState = AddonInstallModalState.Checking
                coroutineScope.launch {
                    installModalState = when (val result = AddonRepository.installWithTrackingConsent(trackingConsentManifest)) {
                        is AddAddonResult.Success -> {
                            addonUrl = ""
                            AddonInstallModalState.Success(result.manifest.name)
                        }

                        is AddAddonResult.TrackingConsentRequired -> null

                        is AddAddonResult.Error -> AddonInstallModalState.Error(result.message)
                    }
                }
            },
            onDismiss = AddonRepository::dismissTrackingConsent,
        )
    }

    val modalState = installModalState
    if (modalState != null) {
        val modalTitle = when (modalState) {
            AddonInstallModalState.Checking -> stringResource(Res.string.addons_modal_checking_title)
            is AddonInstallModalState.Success -> stringResource(Res.string.addons_modal_success_title)
            is AddonInstallModalState.Error -> stringResource(Res.string.addons_modal_failure_title)
        }
        val modalMessage = when (modalState) {
            AddonInstallModalState.Checking -> stringResource(Res.string.addons_modal_checking_message)
            is AddonInstallModalState.Success -> stringResource(
                Res.string.addons_modal_success_message,
                modalState.addonName,
            )
            is AddonInstallModalState.Error -> modalState.reason
        }
        val modalConfirmText = when (modalState) {
            AddonInstallModalState.Checking -> stringResource(Res.string.addon_installing)
            is AddonInstallModalState.Success -> stringResource(Res.string.action_done)
            is AddonInstallModalState.Error -> stringResource(Res.string.action_close)
        }
        NuvioStatusModal(
            title = modalTitle,
            message = modalMessage,
            isVisible = true,
            isBusy = modalState.isBusy,
            confirmText = modalConfirmText,
            onConfirm = {
                if (!modalState.isBusy) {
                    installModalState = null
                }
            },
        )
    }
}


@Composable
private fun LazyItemScope.AddonListRowItem(row: AddonListRow) {
    NuvioReorderableItem(key = row.reorderKey) { dragHandleScope, isDragging ->
        AddonListRowCard(row = row, dragHandleScope = dragHandleScope, isDragging = isDragging)
    }
}

@Composable
private fun AddonListRowCard(
    row: AddonListRow,
    dragHandleScope: ReorderableCollectionItemScope?,
    isDragging: Boolean,
) {
    val compact = LocalNuvioReorderSession.current?.isCompact == true
    val cardModifier = Modifier.shadow(
        elevation = if (isDragging) 8.dp else 0.dp,
        shape = MaterialTheme.nuvio.shapes.card,
        clip = false,
    )
    when (row) {
        is AddonListRow.Installed -> InstalledAddonRow(
            addon = row.addon,
            dragHandleScope = dragHandleScope,
            modifier = cardModifier,
            compact = compact,
        )
        is AddonListRow.BuiltInUsenet -> BuiltInUsenetAddonRow(
            sources = row.sources,
            dragHandleScope = dragHandleScope,
            modifier = cardModifier,
            compact = compact,
        )
    }
}

@Composable
private fun InstalledAddonRow(
    addon: ManagedAddon,
    dragHandleScope: ReorderableCollectionItemScope?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val uriHandler = LocalUriHandler.current
    var confirmDeletion by rememberSaveable(addon.manifestUrl) { mutableStateOf(false) }
    val behaviorHints = addon.manifest?.behaviorHints
    val showConfigureAction = behaviorHints?.configurable == true || behaviorHints?.configurationRequired == true
    val configureUrl = addon.manifestUrl.toConfigureUrl()
    InstalledAddonCard(
        addon = addon,
        dragHandleScope = dragHandleScope,
        modifier = modifier,
        compact = compact,
        onRefreshClick = {
            AddonRepository.refreshAddon(
                manifestUrl = addon.manifestUrl,
                forceRefresh = true,
            )
        },
        onEnabledChange = { enabled ->
            AddonRepository.setAddonEnabled(addon.manifestUrl, enabled)
        },
        onConfigureClick = if (showConfigureAction && !configureUrl.isNullOrBlank()) {
            {
                runCatching {
                    uriHandler.openUri(configureUrl)
                }
            }
        } else {
            null
        },
        onDeleteClick = { confirmDeletion = true },
    )

    if (confirmDeletion) {
        NuvioStatusModal(
            title = stringResource(Res.string.addons_delete_confirm_title),
            message = stringResource(Res.string.action_delete_confirm_message),
            isVisible = true,
            destructive = true,
            confirmText = stringResource(Res.string.action_yes),
            dismissText = stringResource(Res.string.action_no),
            onConfirm = {
                AddonRepository.removeAddon(addon.manifestUrl)
                confirmDeletion = false
            },
            onDismiss = { confirmDeletion = false },
        )
    }
}

@Composable
private fun BuiltInUsenetAddonRow(
    sources: UsenetSourceConfiguration,
    dragHandleScope: ReorderableCollectionItemScope?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    var showUsenetNotice by remember { mutableStateOf(false) }
    BuiltInUsenetAddonCard(
        enabled = sources.enabled,
        dragHandleScope = dragHandleScope,
        modifier = modifier,
        compact = compact,
        onEnabledChange = { enabled ->
            if (enabled && !sources.firstUseAccepted) {
                showUsenetNotice = true
            } else {
                UsenetRepository.updateSources { it.copy(enabled = enabled) }
            }
        },
    )

    if (showUsenetNotice) {
        UsenetNoticeDialog(
            onTurnOn = {
                showUsenetNotice = false
                UsenetRepository.updateSources { it.copy(enabled = true, firstUseAccepted = true) }
            },
            onDismiss = { showUsenetNotice = false },
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    NuvioSectionLabel(text = text)
}

@Composable
private fun OverviewCard(
    overview: AddonOverview,
    onExportAll: () -> Unit,
    onImportBundle: () -> Unit,
    onSendToPc: (() -> Unit)? = null,
) {
    NuvioSurfaceCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OverviewStat(
                value = overview.totalAddons.toString(),
                label = stringResource(Res.string.addons_overview_addons),
                modifier = Modifier.weight(1f),
            )
            VerticalSeparator()
            OverviewStat(
                value = overview.activeAddons.toString(),
                label = stringResource(Res.string.addons_overview_active),
                modifier = Modifier.weight(1f),
            )
            VerticalSeparator()
            OverviewStat(
                value = overview.totalCatalogs.toString(),
                label = stringResource(Res.string.addons_overview_catalogs),
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(modifier = Modifier.height(14.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline)
        Spacer(modifier = Modifier.height(12.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(onClick = onExportAll) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(Res.string.addons_bundle_export_all))
            }
            OutlinedButton(onClick = onImportBundle) {
                Icon(
                    imageVector = Icons.Rounded.ContentPaste,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(Res.string.addons_bundle_import))
            }
            if (onSendToPc != null) {
                OutlinedButton(onClick = onSendToPc) {
                    Icon(
                        imageVector = Icons.Rounded.Computer,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(stringResource(Res.string.addons_bundle_send_to_pc))
                }
            }
        }
    }
}

@Composable
private fun OverviewStat(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VerticalSeparator() {
    Box(
        modifier = Modifier
            .padding(horizontal = 10.dp)
            .width(1.dp)
            .height(64.dp)
            .background(MaterialTheme.colorScheme.outline),
    )
}

@Composable
private fun AddAddonCard(
    addonUrl: String,
    formMessage: String?,
    usePersonalMediaCopy: Boolean,
    onAddonUrlChange: (String) -> Unit,
    onAddClick: () -> Unit,
) {
    NuvioSurfaceCard {
        NuvioInputField(
            value = addonUrl,
            onValueChange = onAddonUrlChange,
            placeholder = stringResource(
                if (usePersonalMediaCopy) {
                    Res.string.addons_appstore_input_placeholder
                } else {
                    Res.string.addons_input_placeholder
                },
            ),
        )
        Spacer(modifier = Modifier.height(18.dp))
        NuvioPrimaryButton(
            text = stringResource(
                if (usePersonalMediaCopy) {
                    Res.string.addons_appstore_install_button
                } else {
                    Res.string.addons_install_button
                },
            ),
            enabled = addonUrl.isNotBlank(),
            onClick = onAddClick,
        )
        if (usePersonalMediaCopy) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = stringResource(Res.string.addons_appstore_add_description),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        formMessage?.let { message ->
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

private sealed interface AddonInstallModalState {
    val isBusy: Boolean

    data object Checking : AddonInstallModalState {
        override val isBusy: Boolean = true
    }

    data class Success(
        val addonName: String,
    ) : AddonInstallModalState {
        override val isBusy: Boolean = false
    }

    data class Error(
        val reason: String,
    ) : AddonInstallModalState {
        override val isBusy: Boolean = false
    }
}

@Composable
private fun EmptyStateCard(
    usePersonalMediaCopy: Boolean,
) {
    NuvioSurfaceCard {
        Text(
            text = stringResource(
                if (usePersonalMediaCopy) {
                    Res.string.addons_appstore_empty_title
                } else {
                    Res.string.addons_empty_title
                },
            ),
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(
                if (usePersonalMediaCopy) {
                    Res.string.addons_appstore_empty_subtitle
                } else {
                    Res.string.addons_empty_subtitle
                },
            ),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun InstalledAddonCard(
    addon: ManagedAddon,
    dragHandleScope: ReorderableCollectionItemScope?,
    onRefreshClick: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onConfigureClick: (() -> Unit)?,
    onDeleteClick: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val manifest = addon.manifest

    NuvioSurfaceCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            AddonIconBadge(
                imageUrl = manifest?.logoUrl,
                icon = Icons.Rounded.Extension,
                tint = if (manifest != null) Color(0xFF71BDE8) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = addon.displayTitle,
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                manifest?.version?.let { version ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(Res.string.addons_version_format, version),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = addon.enabled,
                onCheckedChange = onEnabledChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AddonDragHandle(dragHandleScope)
            NuvioIconActionButton(
                icon = Icons.Rounded.Refresh,
                contentDescription = stringResource(Res.string.addons_refresh),
                tint = MaterialTheme.colorScheme.primary,
                onClick = onRefreshClick,
            )
            onConfigureClick?.let { onConfigure ->
                NuvioIconActionButton(
                    icon = Icons.Rounded.Settings,
                    contentDescription = stringResource(Res.string.addons_configure),
                    tint = MaterialTheme.colorScheme.tertiary,
                    onClick = onConfigure,
                )
            }
            NuvioIconActionButton(
                icon = Icons.Rounded.Delete,
                contentDescription = stringResource(Res.string.addons_delete),
                tint = MaterialTheme.colorScheme.error,
                onClick = onDeleteClick,
            )
        }

        if (!compact) {
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(18.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                NuvioInfoBadge(
                    text = when {
                        !addon.enabled -> stringResource(Res.string.addons_badge_disabled)
                        addon.isRefreshing -> stringResource(Res.string.addons_badge_refreshing)
                        manifest != null -> stringResource(Res.string.addons_badge_active)
                        else -> stringResource(Res.string.addons_badge_unavailable)
                    },
                )
                manifest?.let {
                    NuvioInfoBadge(text = stringResource(Res.string.addons_badge_resources, it.resources.size))
                    NuvioInfoBadge(text = stringResource(Res.string.addons_badge_catalogs, it.catalogs.size))
                    if (it.behaviorHints.configurable) {
                        NuvioInfoBadge(text = stringResource(Res.string.addons_badge_configurable))
                    }
                }
            }

            when {
                addon.isRefreshing -> {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = stringResource(Res.string.addons_loading_manifest_details),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                addon.errorMessage != null && manifest == null -> {
                    Spacer(modifier = Modifier.height(16.dp))
                    Text(
                        text = addon.errorMessage,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                }

                manifest != null -> {
                    Spacer(modifier = Modifier.height(16.dp))
                    manifest.description.takeIf { it.isNotBlank() }?.let { description ->
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        Spacer(modifier = Modifier.height(14.dp))
                    }

                    Text(
                        text = manifestSummary(manifest),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    addon.errorMessage?.let { staleError ->
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(
                            text = staleError,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }
        }
    }
}

/** Built-in Usenet among the addons: its place sets where its results are listed. It has nothing to remove. */
@Composable
private fun BuiltInUsenetAddonCard(
    enabled: Boolean,
    dragHandleScope: ReorderableCollectionItemScope?,
    onEnabledChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    NuvioSurfaceCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
        ) {
            AddonIconBadge(imageUrl = null, icon = Icons.Rounded.Dns, tint = Color(0xFF71BDE8))
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(Res.string.usenet_builtin_addon_title),
                    style = MaterialTheme.typography.headlineLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = stringResource(Res.string.usenet_builtin_addon_desc),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = onEnabledChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    uncheckedTrackColor = MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }
        if (dragHandleScope != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AddonDragHandle(dragHandleScope)
            }
        }
        if (!compact) {
            Spacer(modifier = Modifier.height(12.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline)
            Spacer(modifier = Modifier.height(18.dp))
            NuvioInfoBadge(
                text = stringResource(if (enabled) Res.string.addons_badge_active else Res.string.addons_badge_disabled),
            )
        }
    }
}

@Composable
private fun AddonDragHandle(dragHandleScope: ReorderableCollectionItemScope?) {
    if (dragHandleScope == null) return
    with(dragHandleScope) {
        NuvioDragHandle(
            contentDescription = stringResource(Res.string.settings_homescreen_reorder),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun AddonIconBadge(
    imageUrl: String?,
    icon: ImageVector,
    tint: Color,
) {
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        if (!imageUrl.isNullOrBlank()) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(34.dp),
            )
        }
    }
}

@Composable
private fun manifestSummary(manifest: AddonManifest): String {
    val resources = manifest.resources.joinToString(separator = ", ") { it.name }
    val types = manifest.types.joinToString(separator = " / ") { it.replaceFirstChar(Char::uppercase) }
    return buildString {
        append(types)
        append(" • ")
        append(resources)
        if (manifest.idPrefixes.isNotEmpty()) {
            append(" • ")
            append(stringResource(Res.string.addons_summary_id_rules, manifest.idPrefixes.size))
        }
        if (manifest.behaviorHints.p2p) {
            append(" • P2P")
        }
    }
}

private fun String.toConfigureUrl(): String {
    val base = substringBefore("?").trimEnd('/')
    return if (base.endsWith("/manifest.json")) {
        base.removeSuffix("/manifest.json") + "/configure"
    } else {
        "$base/configure"
    }
}
