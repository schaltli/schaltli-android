package com.schaltli.android.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.schaltli.android.mqtt.BrokerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/**
 * MQTT broker connection details, persisted outside the imported project
 * bundle - same reasoning as the firmware needing separate WiFi/MQTT
 * configuration beyond what `project.json` carries; a design file
 * shouldn't need to know which broker a given phone talks to.
 */
class BrokerConfigStore(private val context: Context) {
    private object Keys {
        val HOST = stringPreferencesKey("broker_host")
        val PORT = intPreferencesKey("broker_port")
        val USERNAME = stringPreferencesKey("broker_username")
        val PASSWORD = stringPreferencesKey("broker_password")
        val DISPLAY_OFF_SECONDS = intPreferencesKey("display_off_seconds")
        val TEST_ON = androidx.datastore.preferences.core.booleanPreferencesKey("test_interface_on")
        val TEST_PASSWORD = stringPreferencesKey("test_interface_password")
        val START_SCREEN = stringPreferencesKey("start_screen_id")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val NIGHT_SCREEN = stringPreferencesKey("night_screen_id")
        val IDLE_BRIGHTNESS = intPreferencesKey("idle_brightness")
    }

    /**
     * The test interface (test/AppTestInterface.kt): off from the factory,
     * on with a password of 4 to 64 characters, kept across restarts - the
     * boards' rule (designer repo, docs/device-contract.md §6). Null while
     * it is off.
     */
    val testInterfacePassword: Flow<String?> = context.settingsDataStore.data.map { prefs ->
        val password = prefs[Keys.TEST_PASSWORD] ?: ""
        if (prefs[Keys.TEST_ON] == true && password.length >= 4) password else null
    }

    /** Off clears the password; on wants one of 4 to 64 characters, and refuses otherwise. */
    suspend fun saveTestInterface(on: Boolean, password: String): Boolean {
        if (on && password.length !in 4..64) return false
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.TEST_ON] = on
            if (on) prefs[Keys.TEST_PASSWORD] = password else prefs.remove(Keys.TEST_PASSWORD)
        }
        return true
    }

    val config: Flow<BrokerConfig> = context.settingsDataStore.data.map { prefs ->
        BrokerConfig(
            host = prefs[Keys.HOST] ?: "",
            port = prefs[Keys.PORT] ?: 1883,
            username = prefs[Keys.USERNAME] ?: "",
            password = prefs[Keys.PASSWORD] ?: "",
        )
    }

    /**
     * Seconds without a touch before the panel goes dark (ScreenSleep.kt); 0
     * keeps it on. A setting of the phone, like its broker, not of the
     * project: the same project may hang in a bright van and a dark one.
     */
    val displayOffSeconds: Flow<Int> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.DISPLAY_OFF_SECONDS] ?: com.schaltli.android.ScreenSleep.DEFAULT_SECONDS
    }

    suspend fun saveDisplayOffSeconds(seconds: Int) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.DISPLAY_OFF_SECONDS] = seconds.coerceAtLeast(0) }
    }

    /**
     * «On wake» (designer docs/2026-12-06-night-screen.md): the screen the
     * panel wakes to and starts on; empty for «Last screen». Kept under its
     * old key, the start screen's, so whoever set one wakes there as
     * before. A setting of the phone: a screen id that the next project
     * does not have is «Last screen».
     */
    val startScreenId: Flow<String> = context.settingsDataStore.data.map { prefs -> prefs[Keys.START_SCREEN] ?: "" }

    suspend fun saveStartScreenId(id: String) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.START_SCREEN] = id }
    }

    /** «Then»: the night screen shown lit after «Idle after»; empty for «Display off». */
    val nightScreenId: Flow<String> = context.settingsDataStore.data.map { prefs -> prefs[Keys.NIGHT_SCREEN] ?: "" }

    suspend fun saveNightScreenId(id: String) {
        context.settingsDataStore.edit { prefs -> if (id.isEmpty()) prefs.remove(Keys.NIGHT_SCREEN) else prefs[Keys.NIGHT_SCREEN] = id }
    }

    /** «Idle brightness»: the night screen's, in percent; 25 until chosen. */
    val idleBrightness: Flow<Int> = context.settingsDataStore.data.map { prefs ->
        prefs[Keys.IDLE_BRIGHTNESS]?.takeIf { it in com.schaltli.android.settings.DeviceStatus.idleBrightnessChoices }
            ?: com.schaltli.android.settings.DeviceStatus.DEFAULT_IDLE_BRIGHTNESS
    }

    suspend fun saveIdleBrightness(percent: Int) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.IDLE_BRIGHTNESS] = percent }
    }

    /**
     * The phone's own name (the designer's
     * docs/2026-12-02-device-name-and-commands.md): empty for none, which
     * means its default (DeviceName.defaultFor). Only a name that passes
     * DeviceName.check is ever stored.
     */
    val deviceName: Flow<String> = context.settingsDataStore.data.map { prefs ->
        val stored = prefs[Keys.DEVICE_NAME] ?: ""
        if (com.schaltli.android.settings.DeviceName.check(stored) == com.schaltli.android.settings.DeviceName.Problem.None) stored else ""
    }

    suspend fun saveDeviceName(name: String) {
        context.settingsDataStore.edit { prefs ->
            if (name.isEmpty()) prefs.remove(Keys.DEVICE_NAME) else prefs[Keys.DEVICE_NAME] = name
        }
    }

    /** No broker any more, as after a fresh install (the test interface's /api/forget). */
    suspend fun forgetBroker() {
        context.settingsDataStore.edit { prefs ->
            prefs.remove(Keys.HOST)
            prefs.remove(Keys.PORT)
            prefs.remove(Keys.USERNAME)
            prefs.remove(Keys.PASSWORD)
        }
    }

    suspend fun save(config: BrokerConfig) {
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.HOST] = config.host
            prefs[Keys.PORT] = config.port
            prefs[Keys.USERNAME] = config.username
            prefs[Keys.PASSWORD] = config.password
        }
    }
}
