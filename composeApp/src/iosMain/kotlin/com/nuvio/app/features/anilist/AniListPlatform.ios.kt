package com.nuvio.app.features.anilist

import com.nuvio.app.core.storage.ProtectedProfileStorage

internal actual object AniListAuthPersistence {
    private val storage = ProtectedProfileStorage("com.nuvio.media.anilist")

    actual fun read(profileId: Int): String? = storage.read(profileId)
    actual fun write(profileId: Int, value: String?) = storage.write(profileId, value)
}
