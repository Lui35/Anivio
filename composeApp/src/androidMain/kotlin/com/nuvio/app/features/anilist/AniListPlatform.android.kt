package com.nuvio.app.features.anilist

import com.nuvio.app.core.storage.ProtectedProfileStorage

internal actual object AniListAuthPersistence {
    private val storage = ProtectedProfileStorage("nuvio_anilist_auth", "com.nuvio.media.anilist.credentials.v1")

    fun initialize(context: android.content.Context) = storage.initialize(context)
    actual fun read(profileId: Int): String? = storage.read(profileId)
    actual fun write(profileId: Int, value: String?) = storage.write(profileId, value)
}
