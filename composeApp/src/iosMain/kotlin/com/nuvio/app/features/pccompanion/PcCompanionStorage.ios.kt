package com.nuvio.app.features.pccompanion

import platform.Foundation.NSUserDefaults

internal actual object PcCompanionStorage {
    private const val PAYLOAD_KEY = "anivio_pc_companion_state_v1"

    actual fun loadPayload(): String? =
        NSUserDefaults.standardUserDefaults.stringForKey(PAYLOAD_KEY)

    actual fun savePayload(payload: String?) {
        val defaults = NSUserDefaults.standardUserDefaults
        if (payload == null) {
            defaults.removeObjectForKey(PAYLOAD_KEY)
        } else {
            defaults.setObject(payload, forKey = PAYLOAD_KEY)
        }
    }
}
