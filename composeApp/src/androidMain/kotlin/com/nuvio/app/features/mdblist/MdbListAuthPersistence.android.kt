package com.nuvio.app.features.mdblist

import com.nuvio.app.core.storage.ProtectedProfileStorage

internal actual object PlatformMdbListAuthPersistence : MdbListAuthPersistence {
    private val storage = ProtectedProfileStorage("nuvio_mdblist_auth", "com.nuvio.media.mdblist.credentials.v1")

    fun initialize(context: android.content.Context) = storage.initialize(context)
    actual override fun read(profileId: Int): String? = storage.read(profileId)
    actual override fun write(profileId: Int, value: String?) = storage.write(profileId, value)
    actual override fun clear() = storage.clear()
}
