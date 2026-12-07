package com.nuvio.app.features.library

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ListAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.app.features.mdblist.mdbListMessageResource
import com.nuvio.app.features.tracking.TrackingProviderId
import com.nuvio.app.features.profiles.ProfileRepository
import com.nuvio.app.features.tracking.TrackingProviderRegistry
import com.nuvio.app.features.tracking.providerId
import nuvio.composeapp.generated.resources.library_manage_lists
import kotlinx.coroutines.launch
import nuvio.composeapp.generated.resources.Res
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun LibraryListManagementButton() {
    val profile by ProfileRepository.state.collectAsStateWithLifecycle()
    val connections by TrackingProviderRegistry.connectedProviderIds.collectAsStateWithLifecycle()
    val library by LibraryRepository.uiState.collectAsStateWithLifecycle()
    val context = remember(profile, connections, library) { LibraryRepository.listManagementContext() }
    val controller = remember { LibraryListManagementController(LibraryRepository::listManagementContext, LibraryRepository::listManager) }
    val state by controller.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    LaunchedEffect(context) { controller.reconcileContext() }
    if (context == null) return
    val provider = context.source.providerId?.let(TrackingProviderRegistry::libraryProvider)
    val capabilities = provider?.listManager?.capabilities ?: localListCapabilities
    IconButton(onClick = controller::open) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ListAlt,
            contentDescription = stringResource(Res.string.library_manage_lists),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    state?.let { dialog ->
        LibraryListManagementDialog(
            state = dialog,
            errorMessage = dialog.error?.takeIf { provider?.providerId == TrackingProviderId.MDBLIST }
                ?.let { stringResource(it.mdbListMessageResource()) },
            tabs = provider?.snapshot()?.tabs ?: library.localListTabs,
            capabilities = capabilities,
            onCreate = controller::create,
            onEdit = controller::edit,
            onDelete = controller::requestDelete,
            onNameChange = controller::setName,
            onDescriptionChange = controller::setDescription,
            onPrivacyChange = controller::setPrivacy,
            onSubmit = { scope.launch { controller.submit() } },
            onBack = controller::open,
            onDismiss = controller::dismiss,
        )
    }
}
