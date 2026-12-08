package com.nuvio.app.features.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.anilist.ANILIST_REDIRECT_URI
import com.nuvio.app.features.anilist.AniListAuth
import com.nuvio.app.features.anilist.AniListSync
import com.nuvio.app.features.library.LibrarySourceMode
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.tracking.TrackingSettingsRepository
import com.nuvio.app.features.tracking.WatchProgressSource
import com.nuvio.app.features.watchprogress.WatchProgressSourceCoordinator
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun AniListProviderCard(modifier: Modifier = Modifier) {
    val state by remember { AniListAuth.ensureLoaded(); AniListAuth.state }.collectAsStateWithLifecycle()
    val sync by AniListSync.changes.collectAsStateWithLifecycle()
    val profileId = ProfileRepository.activeProfileId
    var clientId by rememberSaveable(profileId, state.clientId) { mutableStateOf(state.clientId) }
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var couldNotOpen by remember { mutableStateOf(false) }

    Card(modifier = modifier) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(Res.string.tracking_source_anilist), style = MaterialTheme.typography.titleMedium)
            val username = state.username
            if (username != null) {
                Text(stringResource(Res.string.settings_anilist_connected_as, username))
                TextButton(
                    onClick = {
                        scope.launch {
                            WatchProgressSourceCoordinator.refreshProviderAndActiveSource(
                                profileId, TrackingProviderId.ANILIST,
                            ) { AniListSync.refresh(force = true) }
                        }
                    },
                    enabled = !sync.loading,
                ) { Text(stringResource(Res.string.settings_anilist_sync_now)) }
                TextButton(onClick = {
                    TrackingSettingsRepository.setLibrarySourceMode(LibrarySourceMode.ANILIST)
                    scope.launch { WatchProgressSourceCoordinator.selectSource(profileId, WatchProgressSource.ANILIST) }
                }) { Text(stringResource(Res.string.settings_anilist_use_sources)) }
                TextButton(onClick = AniListAuth::disconnect) {
                    Text(stringResource(Res.string.settings_anilist_disconnect))
                }
                if (sync.generation == AniListAuth.accountGeneration && sync.failed) Text(stringResource(Res.string.settings_anilist_sync_failed), color = MaterialTheme.colorScheme.error)
            } else {
                if ((state.clientId.isBlank() || state.failed) && !state.awaitingApproval) {
                    Text(stringResource(Res.string.settings_anilist_setup_description))
                    Text(ANILIST_REDIRECT_URI, style = MaterialTheme.typography.labelLarge)
                    TextButton(onClick = { uriHandler.openUri("https://anilist.co/settings/developer") }) {
                        Text(stringResource(Res.string.settings_anilist_app_setup))
                    }
                }
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { value -> clientId = value.filter { it in '0'..'9' }.take(10) },
                    label = { Text(stringResource(Res.string.settings_anilist_client_id)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = !state.connecting,
                    modifier = Modifier.fillMaxWidth(),
                )
                Button(
                    onClick = {
                        couldNotOpen = runCatching {
                            AniListAuth.connect(clientId)?.let(uriHandler::openUri)
                        }.isFailure
                    },
                    enabled = !state.connecting && clientId.toIntOrNull()?.let { it > 0 } == true,
                ) { Text(stringResource(Res.string.settings_anilist_link)) }
                if (state.connecting) Text(stringResource(Res.string.settings_anilist_connecting))
                if (state.awaitingApproval) {
                    Text(stringResource(Res.string.settings_anilist_approval))
                    TextButton(onClick = AniListAuth::cancel) { Text(stringResource(Res.string.action_cancel)) }
                }
                if (state.failed || couldNotOpen) {
                    Text(stringResource(Res.string.settings_anilist_connection_failed), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}
