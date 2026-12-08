package com.nuvio.app.features.anilist

internal expect object AniListAuthPersistence {
    fun read(profileId: Int): String?
    fun write(profileId: Int, value: String?)
}
