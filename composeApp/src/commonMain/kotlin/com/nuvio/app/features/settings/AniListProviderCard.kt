package com.nuvio.app.features.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.core.ui.NuvioTokens
import com.nuvio.app.features.anilist.ANILIST_PIN_REDIRECT_URI
import com.nuvio.app.features.anilist.ANILIST_REDIRECT_URI
import com.nuvio.app.features.anilist.AniListAuth
import com.nuvio.app.features.anilist.AniListSetupMode
import com.nuvio.app.features.anilist.AniListSync
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.settings_anilist_app_setup
import nuvio.composeapp.generated.resources.settings_anilist_approval_livecontainer
import nuvio.composeapp.generated.resources.settings_anilist_approval_standard
import nuvio.composeapp.generated.resources.settings_anilist_client_id
import nuvio.composeapp.generated.resources.settings_anilist_connected_as
import nuvio.composeapp.generated.resources.settings_anilist_connected_description
import nuvio.composeapp.generated.resources.settings_anilist_connecting
import nuvio.composeapp.generated.resources.settings_anilist_connection_failed
import nuvio.composeapp.generated.resources.settings_anilist_disconnect
import nuvio.composeapp.generated.resources.settings_anilist_finish_sign_in
import nuvio.composeapp.generated.resources.settings_anilist_link
import nuvio.composeapp.generated.resources.settings_anilist_manual_invalid
import nuvio.composeapp.generated.resources.settings_anilist_manual_label
import nuvio.composeapp.generated.resources.settings_anilist_manual_placeholder
import nuvio.composeapp.generated.resources.settings_anilist_manual_submit
import nuvio.composeapp.generated.resources.settings_anilist_mode_livecontainer
import nuvio.composeapp.generated.resources.settings_anilist_mode_standard
import nuvio.composeapp.generated.resources.settings_anilist_open_login
import nuvio.composeapp.generated.resources.settings_anilist_pin_redirect_uri_label
import nuvio.composeapp.generated.resources.settings_anilist_redirect_uri_copied
import nuvio.composeapp.generated.resources.settings_anilist_redirect_uri_label
import nuvio.composeapp.generated.resources.settings_anilist_setup_livecontainer
import nuvio.composeapp.generated.resources.settings_anilist_setup_standard
import nuvio.composeapp.generated.resources.settings_anilist_sign_in_description
import nuvio.composeapp.generated.resources.settings_anilist_sync_failed
import nuvio.composeapp.generated.resources.settings_anilist_sync_now
import nuvio.composeapp.generated.resources.settings_anilist_use_sources
import nuvio.composeapp.generated.resources.settings_anilist_visit
import org.jetbrains.compose.resources.stringResource

private const val ANILIST_WEBSITE_URL = "https://anilist.co"
private const val ANILIST_DEVELOPER_URL = "https://anilist.co/settings/developer"

@Composable
internal fun AniListProviderCard(modifier: Modifier = Modifier) {
    val state by remember { AniListAuth.ensureLoaded(); AniListAuth.state }.collectAsStateWithLifecycle()
    val sync by AniListSync.changes.collectAsStateWithLifecycle()
    val profileId = ProfileRepository.activeProfileId
    var clientId by rememberSaveable(profileId, state.clientId) { mutableStateOf(state.clientId) }
    val setupMode = state.setupMode
    val isLiveContainerMode = setupMode == AniListSetupMode.LIVECONTAINER
    val activeRedirectUri = if (isLiveContainerMode) ANILIST_PIN_REDIRECT_URI else ANILIST_REDIRECT_URI
    val uriHandler = LocalUriHandler.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var copiedUri by remember(profileId) { mutableStateOf<String?>(null) }
    var manualTokenInput by rememberSaveable(profileId) { mutableStateOf("") }
    var manualTokenError by remember(profileId) { mutableStateOf(false) }

    val username = state.username
    val mode = when {
        username != null -> TrackingConnectionCardMode.CONNECTED
        state.awaitingApproval -> TrackingConnectionCardMode.AWAITING_APPROVAL
        else -> TrackingConnectionCardMode.DISCONNECTED
    }
    val hasValidClientId = clientId.toIntOrNull()?.let { it > 0 } == true
    val errorMessage = when {
        username != null && sync.generation == AniListAuth.accountGeneration && sync.failed ->
            stringResource(Res.string.settings_anilist_sync_failed)
        username == null && manualTokenError ->
            stringResource(Res.string.settings_anilist_manual_invalid)
        username == null && state.failed ->
            stringResource(Res.string.settings_anilist_connection_failed)
        else -> null
    }
    val submitManualToken: () -> Unit = {
        if (AniListAuth.submitManualToken(manualTokenInput, clientId)) {
            manualTokenInput = ""
            manualTokenError = false
        } else {
            manualTokenError = true
        }
    }

    TrackingProviderCard(
        brand = TrackingBrand.ANILIST,
        mode = mode,
        credentialsConfigured = hasValidClientId,
        isLoading = state.connecting,
        connectedLabel = stringResource(
            Res.string.settings_anilist_connected_as,
            username.orEmpty(),
        ),
        connectedDescription = stringResource(Res.string.settings_anilist_connected_description),
        signInDescription = stringResource(Res.string.settings_anilist_sign_in_description),
        finishSignInLabel = stringResource(Res.string.settings_anilist_finish_sign_in),
        approvalDescription = stringResource(
            if (isLiveContainerMode) Res.string.settings_anilist_approval_livecontainer
            else Res.string.settings_anilist_approval_standard,
        ),
        connectLabel = stringResource(Res.string.settings_anilist_link),
        openLoginLabel = stringResource(Res.string.settings_anilist_open_login),
        disconnectLabel = stringResource(Res.string.settings_anilist_disconnect),
        missingCredentialsMessage = "",
        showMissingCredentialsError = false,
        syncLabel = stringResource(Res.string.settings_anilist_sync_now),
        isSyncing = sync.loading,
        statusMessage = if (state.connecting) stringResource(Res.string.settings_anilist_connecting) else null,
        errorMessage = errorMessage,
        websiteLabel = stringResource(Res.string.settings_anilist_visit),
        websiteUrl = ANILIST_WEBSITE_URL,
        connectedSecondaryAction = {
            OutlinedButton(
                onClick = {
                    TrackingSettingsRepository.setLibrarySourceMode(LibrarySourceMode.ANILIST)
                    scope.launch { WatchProgressSourceCoordinator.selectSource(profileId, WatchProgressSource.ANILIST) }
                },
                enabled = !state.connecting && !sync.loading,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.44f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Color.White,
                    disabledContentColor = Color.White.copy(alpha = 0.45f),
                ),
            ) {
                Text(stringResource(Res.string.settings_anilist_use_sources))
            }
        },
        approvalExtraContent = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CopyableRedirectUriRow(
                    label = stringResource(
                        if (isLiveContainerMode) Res.string.settings_anilist_pin_redirect_uri_label
                        else Res.string.settings_anilist_redirect_uri_label,
                    ),
                    copiedLabel = stringResource(Res.string.settings_anilist_redirect_uri_copied),
                    uri = activeRedirectUri,
                    copied = copiedUri == activeRedirectUri,
                    onCopy = {
                        clipboardManager.setText(AnnotatedString(activeRedirectUri))
                        copiedUri = activeRedirectUri
                    },
                )
                AniListManualTokenEntry(
                    value = manualTokenInput,
                    onValueChange = {
                        manualTokenInput = it
                        manualTokenError = false
                    },
                    enabled = !state.connecting,
                    isError = manualTokenError,
                    onSubmit = submitManualToken,
                )
            }
        },
        disconnectedSetupContent = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                AniListSetupModeSelector(
                    selected = setupMode,
                    enabled = !state.connecting,
                    onSelect = AniListAuth::setSetupMode,
                )
                Text(
                    text = stringResource(
                        if (isLiveContainerMode) Res.string.settings_anilist_setup_livecontainer
                        else Res.string.settings_anilist_setup_standard,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                )
                CopyableRedirectUriRow(
                    label = stringResource(
                        if (isLiveContainerMode) Res.string.settings_anilist_pin_redirect_uri_label
                        else Res.string.settings_anilist_redirect_uri_label,
                    ),
                    copiedLabel = stringResource(Res.string.settings_anilist_redirect_uri_copied),
                    uri = activeRedirectUri,
                    copied = copiedUri == activeRedirectUri,
                    onCopy = {
                        clipboardManager.setText(AnnotatedString(activeRedirectUri))
                        copiedUri = activeRedirectUri
                    },
                )
                TextButton(
                    onClick = { runCatching { uriHandler.openUri(ANILIST_DEVELOPER_URL) } },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = Color(0xFF7CE8FF)),
                ) {
                    Text(
                        text = stringResource(Res.string.settings_anilist_app_setup),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { value ->
                        val sanitized = value.filter { it in '0'..'9' }.take(10)
                        clientId = sanitized
                        AniListAuth.saveClientId(sanitized)
                    },
                    label = { Text(stringResource(Res.string.settings_anilist_client_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !state.connecting,
                    colors = aniListTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (isLiveContainerMode) {
                    AniListManualTokenEntry(
                        value = manualTokenInput,
                        onValueChange = {
                            manualTokenInput = it
                            manualTokenError = false
                        },
                        enabled = !state.connecting,
                        isError = manualTokenError,
                        onSubmit = submitManualToken,
                    )
                }
            }
        },
        onConnectRequested = { AniListAuth.connect(clientId) },
        onResumeAuthorization = {
            AniListAuth.pendingAuthorizationUrl() ?: AniListAuth.connect(clientId)
        },
        onCancelAuthorization = AniListAuth::cancel,
        onSyncRequested = {
            scope.launch {
                WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                    profileId, TrackingProviderId.ANILIST,
                ) { AniListSync.refresh(force = true) }
            }
        },
        onDisconnect = AniListAuth::disconnect,
        modifier = modifier,
    )
}

@Composable
private fun AniListSetupModeSelector(
    selected: AniListSetupMode,
    enabled: Boolean,
    onSelect: (AniListSetupMode) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        AniListSetupModeChip(
            label = stringResource(Res.string.settings_anilist_mode_standard),
            selected = selected == AniListSetupMode.STANDARD,
            enabled = enabled,
            onClick = { onSelect(AniListSetupMode.STANDARD) },
            modifier = Modifier.weight(1f),
        )
        AniListSetupModeChip(
            label = stringResource(Res.string.settings_anilist_mode_livecontainer),
            selected = selected == AniListSetupMode.LIVECONTAINER,
            enabled = enabled,
            onClick = { onSelect(AniListSetupMode.LIVECONTAINER) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun AniListSetupModeChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .heightIn(min = 40.dp)
            .clip(RoundedCornerShape(NuvioTokens.Radius.md))
            .clickable(enabled = enabled, onClick = onClick),
        shape = RoundedCornerShape(NuvioTokens.Radius.md),
        color = if (selected) Color(0xFF7CE8FF).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f),
        border = BorderStroke(
            width = 1.dp,
            color = if (selected) Color(0xFF7CE8FF) else Color.White.copy(alpha = 0.24f),
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) Color.White else Color.White.copy(alpha = 0.78f),
            )
        }
    }
}

@Composable
private fun CopyableRedirectUriRow(
    label: String,
    copiedLabel: String,
    uri: String,
    copied: Boolean,
    onCopy: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(NuvioTokens.Radius.md))
            .clickable(onClick = onCopy),
        shape = RoundedCornerShape(NuvioTokens.Radius.md),
        color = Color.White.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (copied) copiedLabel else label,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (copied) Color(0xFF7CE8FF) else Color.White.copy(alpha = 0.72f),
                )
                Text(
                    text = uri,
                    style = MaterialTheme.typography.labelLarge,
                    fontFamily = FontFamily.Monospace,
                    color = Color.White,
                )
            }
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = label,
                tint = if (copied) Color(0xFF7CE8FF) else Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@Composable
private fun AniListManualTokenEntry(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    isError: Boolean,
    onSubmit: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(stringResource(Res.string.settings_anilist_manual_label)) },
            placeholder = {
                Text(
                    text = stringResource(Res.string.settings_anilist_manual_placeholder),
                    color = Color.White.copy(alpha = 0.45f),
                )
            },
            singleLine = true,
            enabled = enabled,
            isError = isError,
            colors = aniListTextFieldColors(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(
            onClick = onSubmit,
            enabled = enabled && value.isNotBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.44f)),
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = Color.White,
                disabledContentColor = Color.White.copy(alpha = 0.45f),
            ),
        ) {
            Text(stringResource(Res.string.settings_anilist_manual_submit))
        }
    }
}

@Composable
private fun aniListTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White,
    unfocusedTextColor = Color.White,
    disabledTextColor = Color.White.copy(alpha = 0.55f),
    errorTextColor = Color.White,
    focusedContainerColor = Color.White.copy(alpha = 0.08f),
    unfocusedContainerColor = Color.White.copy(alpha = 0.06f),
    focusedBorderColor = Color.White,
    unfocusedBorderColor = Color.White.copy(alpha = 0.44f),
    disabledBorderColor = Color.White.copy(alpha = 0.24f),
    errorBorderColor = Color(0xFFFF8A80),
    focusedLabelColor = Color.White,
    unfocusedLabelColor = Color.White.copy(alpha = 0.72f),
    errorLabelColor = Color(0xFFFF8A80),
    cursorColor = Color.White,
    errorCursorColor = Color(0xFFFF8A80),
)
