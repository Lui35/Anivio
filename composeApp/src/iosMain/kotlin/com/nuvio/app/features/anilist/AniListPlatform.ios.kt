package com.nuvio.app.features.anilist

import com.nuvio.app.core.storage.ProfileScopedKey
import com.nuvio.app.core.storage.ProtectedProfileStorage
import platform.Foundation.NSUserDefaults

internal actual object AniListAuthPersistence {
    private const val FALLBACK_KEY = "anilist_auth_payload"
    private val storage = ProtectedProfileStorage("com.nuvio.media.anilist")

    actual fun read(profileId: Int): String? =
        runCatching { storage.read(profileId) }.getOrNull()
            ?: NSUserDefaults.standardUserDefaults.stringForKey(ProfileScopedKey.of(FALLBACK_KEY, profileId))

    actual fun write(profileId: Int, value: String?) {
        val defaults = NSUserDefaults.standardUserDefaults
        val key = ProfileScopedKey.of(FALLBACK_KEY, profileId)
        if (value == null) defaults.removeObjectForKey(key) else defaults.setObject(value, forKey = key)
        // Mirror to UserDefaults so LiveContainer guest restarts do not lose pending or session state.
        runCatching { storage.write(profileId, value) }
    }
}
