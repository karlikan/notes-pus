package com.radionanny.zametki.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class Role { SENDER, RECEIVER }
enum class Quality(val title: String, val maxBps: Int, val dtx: Boolean) {
    ECONOMY("Экономичный (≈20 кбит/с)", 20_000, true),
    STANDARD("Стандартный (≈32 кбит/с)", 32_000, false),
    HIGH("Высокое (≈64 кбит/с)", 64_000, false)
}

/** Все пользовательские настройки приложения. Значения по умолчанию безопасны и экономны. */
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val notesLocked: Boolean = false,
    val showMonitorMenu: Boolean = true,
    val deviceName: String = "",
    val role: Role? = null,
    val serverUrl: String = "",
    val listenPort: Int = 47831,
    val manualHost: String = "",
    val quality: Quality = Quality.STANDARD,
    val agc: Boolean = true,
    val autoReconnect: Boolean = true,
    val maxReconnectAttempts: Int = 10,
    val retentionDays: Int = 30,
    val locationIntervalSec: Int = 30,
    val lowBatteryWarnPct: Int = 15,
    val stopAtBatteryPct: Int = 0,
    val volume: Float = 1.0f
)

class SettingsRepository(private val context: Context) {
    private object K {
        val theme = stringPreferencesKey("theme")
        val notesLocked = booleanPreferencesKey("notes_locked")
        val showMenu = booleanPreferencesKey("show_menu")
        val deviceName = stringPreferencesKey("device_name")
        val role = stringPreferencesKey("role")
        val serverUrl = stringPreferencesKey("server_url")
        val listenPort = intPreferencesKey("listen_port")
        val manualHost = stringPreferencesKey("manual_host")
        val quality = stringPreferencesKey("quality")
        val agc = booleanPreferencesKey("agc")
        val autoReconnect = booleanPreferencesKey("auto_reconnect")
        val maxAttempts = intPreferencesKey("max_attempts")
        val retention = intPreferencesKey("retention_days")
        val locInterval = intPreferencesKey("loc_interval")
        val lowBattery = intPreferencesKey("low_battery")
        val stopBattery = intPreferencesKey("stop_battery")
        val volume = intPreferencesKey("volume_pct")
    }

    val flow: Flow<AppSettings> = context.dataStore.data.map { p -> parse(p) }

    suspend fun current(): AppSettings = flow.first()

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val s = transform(parse(p))
            p[K.theme] = s.theme.name
            p[K.notesLocked] = s.notesLocked
            p[K.showMenu] = s.showMonitorMenu
            p[K.deviceName] = s.deviceName
            if (s.role == null) p.remove(K.role) else p[K.role] = s.role.name
            p[K.serverUrl] = s.serverUrl
            p[K.listenPort] = s.listenPort
            p[K.manualHost] = s.manualHost
            p[K.quality] = s.quality.name
            p[K.agc] = s.agc
            p[K.autoReconnect] = s.autoReconnect
            p[K.maxAttempts] = s.maxReconnectAttempts
            p[K.retention] = s.retentionDays
            p[K.locInterval] = s.locationIntervalSec
            p[K.lowBattery] = s.lowBatteryWarnPct
            p[K.stopBattery] = s.stopAtBatteryPct
            p[K.volume] = (s.volume * 100).toInt()
        }
    }

    private fun parse(p: Preferences): AppSettings {
        val d = AppSettings()
        return AppSettings(
            theme = p[K.theme]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: d.theme,
            notesLocked = p[K.notesLocked] ?: d.notesLocked,
            showMonitorMenu = p[K.showMenu] ?: d.showMonitorMenu,
            deviceName = p[K.deviceName] ?: d.deviceName,
            role = p[K.role]?.let { runCatching { Role.valueOf(it) }.getOrNull() },
            serverUrl = p[K.serverUrl] ?: d.serverUrl,
            listenPort = p[K.listenPort] ?: d.listenPort,
            manualHost = p[K.manualHost] ?: d.manualHost,
            quality = p[K.quality]?.let { runCatching { Quality.valueOf(it) }.getOrNull() } ?: d.quality,
            agc = p[K.agc] ?: d.agc,
            autoReconnect = p[K.autoReconnect] ?: d.autoReconnect,
            maxReconnectAttempts = p[K.maxAttempts] ?: d.maxReconnectAttempts,
            retentionDays = p[K.retention] ?: d.retentionDays,
            locationIntervalSec = p[K.locInterval] ?: d.locationIntervalSec,
            lowBatteryWarnPct = p[K.lowBattery] ?: d.lowBatteryWarnPct,
            stopAtBatteryPct = p[K.stopBattery] ?: d.stopAtBatteryPct,
            volume = (p[K.volume] ?: 100) / 100f
        )
    }
}
