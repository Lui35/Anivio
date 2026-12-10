package com.nuvio.app.features.pccompanion

import android.content.Context
import android.content.SharedPreferences

internal actual object PcCompanionStorage {
    private const val PREFS_NAME = "anivio_pc_companion"
    private const val PAYLOAD_KEY = "anivio_pc_companion_state_v1"

    private var preferences: SharedPreferences? = null

    fun initialize(context: Context) {
        preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    actual fun loadPayload(): String? =
        preferences?.getString(PAYLOAD_KEY, null)

    actual fun savePayload(payload: String?) {
        val editor = preferences?.edit() ?: return
        if (payload == null) {
            editor.remove(PAYLOAD_KEY).apply()
        } else {
            editor.putString(PAYLOAD_KEY, payload).apply()
        }
    }
}
