package com.nuvio.app.features.player

import android.app.Application
import android.content.Context
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlayerBrightnessTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val playerVisible = mutableStateOf(true)
    private var controller: PlayerGestureController? = null

    @Before
    fun initialize() {
        val context = compose.activity
        context.getSharedPreferences("nuvio_player_settings", Context.MODE_PRIVATE).edit().clear().commit()
        PlayerSettingsStorage.initialize(context)
        ShadowSettings.setCanWrite(true)
        compose.runOnUiThread {
            context.window.attributes = context.window.attributes.apply { screenBrightness = -1f }
            Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 77)
        }
    }

    @Test
    fun systemBrightnessUpdatesSystemSettingAndDoesNotRememberOldLevel() {
        showPlayer(useSystemBrightness = true)
        compose.runOnIdle {
            assertEquals(77f / 255f, assertNotNull(controller).currentBrightness())
            assertEquals(0.6f, assertNotNull(controller).setBrightness(0.6f))
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            assertEquals(
                (0.6f * 255f).roundToInt(),
                Settings.System.getInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS),
            )
            playerVisible.value = false
        }
        compose.runOnIdle {
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            assertEquals(
                153,
                Settings.System.getInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS),
            )
            Settings.System.putInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 26)
            playerVisible.value = true
        }
        compose.runOnIdle {
            assertEquals(26f / 255f, assertNotNull(controller).currentBrightness())
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
        }
    }

    @Test
    fun windowBrightnessModeRevertsOnExitAndDoesNotRememberAcrossSessions() {
        showPlayer(useSystemBrightness = false)
        compose.runOnIdle {
            assertEquals(77f / 255f, assertNotNull(controller).currentBrightness())
            assertEquals(0.6f, assertNotNull(controller).setBrightness(0.6f))
            assertEquals(0.6f, compose.activity.window.attributes.screenBrightness)
            assertEquals(77, Settings.System.getInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS))
            playerVisible.value = false
        }
        compose.runOnIdle {
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            assertEquals(77, Settings.System.getInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS))
            Settings.System.putInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 102)
            playerVisible.value = true
        }
        compose.runOnIdle {
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            assertEquals(102f / 255f, assertNotNull(controller).currentBrightness())
        }
    }

    @Test
    fun systemBrightnessFallsBackToWindowWhenWritePermissionMissing() {
        ShadowSettings.setCanWrite(false)
        showPlayer(useSystemBrightness = true)
        compose.runOnIdle {
            assertEquals(0.4f, assertNotNull(controller).setBrightness(0.4f))
            assertEquals(0.4f, compose.activity.window.attributes.screenBrightness)
            assertEquals(77, Settings.System.getInt(compose.activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS))
            playerVisible.value = false
        }
        compose.runOnIdle {
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            playerVisible.value = true
        }
        compose.runOnIdle {
            assertEquals(-1f, compose.activity.window.attributes.screenBrightness)
            assertEquals(77f / 255f, assertNotNull(controller).currentBrightness())
        }
    }

    @Test
    fun useSystemBrightnessSettingRoundTripsThroughStorageAndSync() {
        PlayerSettingsStorage.saveUseSystemBrightness(false)
        assertEquals(false, PlayerSettingsStorage.loadUseSystemBrightness())
        val payload = PlayerSettingsStorage.exportToSyncPayload()
        assertTrue(payload.containsKey("use_system_brightness"))
        PlayerSettingsStorage.saveUseSystemBrightness(true)
        PlayerSettingsStorage.replaceFromSyncPayload(payload)
        assertEquals(false, PlayerSettingsStorage.loadUseSystemBrightness())
        assertFalse(PlayerSettingsStorage.loadUseSystemBrightness()!!)
    }

    private fun showPlayer(useSystemBrightness: Boolean) {
        compose.setContent {
            if (playerVisible.value) {
                val activeController = rememberPlayerGestureController(useSystemBrightness)
                SideEffect { controller = activeController }
            }
        }
        compose.waitForIdle()
    }
}
