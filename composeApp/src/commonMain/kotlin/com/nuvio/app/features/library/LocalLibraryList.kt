package com.nuvio.app.features.library

import com.nuvio.app.features.tracking.LibraryListPrivacy
import com.nuvio.app.features.tracking.TrackingLibraryTab
import com.nuvio.app.features.tracking.TrackingLibraryTabKind
import com.nuvio.app.features.tracking.TrackingListManagementCapabilities
import kotlinx.serialization.Serializable

internal const val LOCAL_LIST_PREFIX = "local-list:"
internal val localListCapabilities = TrackingListManagementCapabilities(listOf(LibraryListPrivacy.PRIVATE))

@Serializable
internal data class LocalLibraryList(
    val key: String,
    val name: String,
    val items: List<LibraryItem> = emptyList(),
) {
    fun toTab() = TrackingLibraryTab(
        key = key,
        title = name,
        providerId = null,
        kind = TrackingLibraryTabKind.PERSONAL,
        privacy = LibraryListPrivacy.PRIVATE,
    )

    fun toSection() = LibrarySection(key, name, items)

    fun contains(item: LibraryItem): Boolean = items.any { it.id == item.id && it.type == item.type }

    fun withMembership(item: LibraryItem, included: Boolean): LocalLibraryList {
        val matchingItem = contains(item)
        return when {
            matchingItem == included -> this
            included -> copy(items = listOf(item.copy(savedAtEpochMs = LibraryClock.nowEpochMs())) + items)
            else -> copy(items = items.filterNot { it.id == item.id && it.type == item.type })
        }
    }
}
