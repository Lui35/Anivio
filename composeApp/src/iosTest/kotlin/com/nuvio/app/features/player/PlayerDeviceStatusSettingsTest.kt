package com.nuvio.app.features.player

import kotlinx.serialization.json.buildJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlayerDeviceStatusSettingsTest {
    @Test
    fun clockAndBatterySyncIndependentlyAndDefaultToVisible() {
        val original = PlayerSettingsStorage.exportToSyncPayload()
        try {
            PlayerSettingsStorage.saveShowPlayerBattery(false)
            PlayerSettingsStorage.saveShowPlayerClock(true)
            val payload = PlayerSettingsStorage.exportToSyncPayload()
            PlayerSettingsStorage.saveShowPlayerBattery(true)
            PlayerSettingsStorage.saveShowPlayerClock(false)
            PlayerSettingsStorage.replaceFromSyncPayload(payload)
            assertEquals(true, PlayerSettingsStorage.loadShowPlayerClock())
            assertEquals(false, PlayerSettingsStorage.loadShowPlayerBattery())

            PlayerSettingsStorage.replaceFromSyncPayload(buildJsonObject {})
            assertNull(PlayerSettingsStorage.loadShowPlayerClock())
            assertNull(PlayerSettingsStorage.loadShowPlayerBattery())
            assertTrue(PlayerSettingsUiState().showPlayerClock)
            assertTrue(PlayerSettingsUiState().showPlayerBattery)
        } finally {
            PlayerSettingsStorage.replaceFromSyncPayload(original)
        }
    }
}
