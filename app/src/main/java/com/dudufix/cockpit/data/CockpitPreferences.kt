package com.dudufix.cockpit.data

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import java.io.File
import java.io.IOException

enum class ObdConnectionMode(val labelKo: String) {
    AUTO_BLE_THEN_SPP("자동 (BLE 우선 + SPP 폴백)"),
    BLE_GATT("DUDU BLE OBD (GATT)"),
    CLASSIC_SPP("클래식 ELM327 (RFCOMM)"),
    SIMULATION("벤치 테스트 시뮬레이션")
}

enum class SplitRatioPreset(val leftWeight: Float, val label: String) {
    RATIO_35_65(0.35f, "35:65"),
    RATIO_50_50(0.50f, "50:50")
}

enum class PipLaunchMode(val labelKo: String) {
    FREEFORM_PIP("DUDU 자유창 PIP (권장)"),
    SYSTEM_SPLIT("Android 시스템 분할")
}

enum class ThemeMode(val labelKo: String) {
    AUTO_HEADLIGHT("미등 연동 자동"),
    ALWAYS_DARK("항상 야간 다크"),
    ALWAYS_LIGHT("항상 주간 라이트")
}

data class CockpitConfig(
    val leftPackage: String = DEFAULT_LEFT_PACKAGE,
    val rightPackage: String = DEFAULT_RIGHT_PACKAGE,
    val splitRatio: SplitRatioPreset = SplitRatioPreset.RATIO_50_50,
    val pipLaunchMode: PipLaunchMode = PipLaunchMode.FREEFORM_PIP,
    val autoLaunchOnBoot: Boolean = true,
    val autoLaunchOnWake: Boolean = true,
    val autoLaunchOnAppOpen: Boolean = true,
    val hudEnabled: Boolean = true,
    val hudOffsetX: Int = 24,
    val themeMode: ThemeMode = ThemeMode.AUTO_HEADLIGHT,
    val fytBrightnessDetect: Boolean = true,
    val illBrightnessThreshold: Int = 115,
    val syncSystemNightOnBrightness: Boolean = false,
    val nightDimmerPercent: Int = 0,
    val use24Hour: Boolean = true,
    val obdAddress: String = "",
    val obdName: String = "",
    val obdMode: ObdConnectionMode = ObdConnectionMode.AUTO_BLE_THEN_SPP,
    val fallbackCityKey: String = "SEOUL",
    val cachedWeatherTempC: Float? = null,
    val cachedWeatherCode: Int = 0,
    val cachedWeatherCity: String = "서울",
    val cachedWeatherTimestampMillis: Long = 0L
) {
    companion object {
        const val DEFAULT_LEFT_PACKAGE = "com.google.android.apps.youtube.music"
        const val ALT_LEFT_PACKAGE = "app.revanced.android.apps.youtube.music"
        const val DEFAULT_RIGHT_PACKAGE = "com.nhn.android.nmap"
        const val DEFAULT_OTA_URL = "https://github.com/kinorossiuk/dudufix/releases/latest/download/version.json"
    }
}

/**
 * A downloaded APK that matches the installed version and is waiting for the
 * install button. It is persisted because the driver leaves the screen for the
 * Android unknown-sources permission and the activity can be recreated while
 * they are away.
 */
data class OtaReinstallMarker(
    val versionCode: Long,
    val installedVersionCode: Long,
    val serverUrl: String,
    val downloadedAtMillis: Long
)

class CockpitPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val homeFile = AtomicFile(File(context.applicationContext.noBackupFilesDir, "voice-home-coordinates"))

    fun load(): CockpitConfig {
        val ratioOrdinal = prefs.getInt(KEY_SPLIT_RATIO, SplitRatioPreset.RATIO_50_50.ordinal)
            .coerceIn(0, SplitRatioPreset.entries.lastIndex)
        val pipModeOrdinal = prefs.getInt(KEY_PIP_LAUNCH_MODE, PipLaunchMode.FREEFORM_PIP.ordinal)
            .coerceIn(0, PipLaunchMode.entries.lastIndex)
        val obdModeOrdinal = prefs.getInt(KEY_OBD_MODE, ObdConnectionMode.AUTO_BLE_THEN_SPP.ordinal)
            .coerceIn(0, ObdConnectionMode.entries.lastIndex)
        val themeOrdinal = prefs.getInt(KEY_THEME_MODE, ThemeMode.AUTO_HEADLIGHT.ordinal)
            .coerceIn(0, ThemeMode.entries.lastIndex)
        val hasCachedWeather = prefs.contains(KEY_WEATHER_TEMP)

        return CockpitConfig(
            leftPackage = prefs.getString(KEY_LEFT_PKG, CockpitConfig.DEFAULT_LEFT_PACKAGE)
                ?: CockpitConfig.DEFAULT_LEFT_PACKAGE,
            rightPackage = prefs.getString(KEY_RIGHT_PKG, CockpitConfig.DEFAULT_RIGHT_PACKAGE)
                ?: CockpitConfig.DEFAULT_RIGHT_PACKAGE,
            splitRatio = SplitRatioPreset.entries[ratioOrdinal],
            pipLaunchMode = PipLaunchMode.entries[pipModeOrdinal],
            autoLaunchOnBoot = prefs.getBoolean(KEY_AUTO_BOOT, true),
            autoLaunchOnWake = prefs.getBoolean(KEY_AUTO_WAKE, true),
            autoLaunchOnAppOpen = prefs.getBoolean(KEY_AUTO_APP_OPEN, true),
            hudEnabled = prefs.getBoolean(KEY_HUD_ENABLED, true),
            hudOffsetX = prefs.getInt(KEY_HUD_OFFSET_X, 24),
            themeMode = ThemeMode.entries[themeOrdinal],
            fytBrightnessDetect = prefs.getBoolean(KEY_FYT_BRIGHTNESS_DETECT, true),
            illBrightnessThreshold = prefs.getInt(KEY_ILL_BRIGHTNESS_THRESHOLD, 115).coerceIn(20, 230),
            syncSystemNightOnBrightness = prefs.getBoolean(KEY_SYNC_SYS_NIGHT, false),
            nightDimmerPercent = prefs.getInt(KEY_NIGHT_DIMMER_PCT, 0).coerceIn(0, 45),
            use24Hour = prefs.getBoolean(KEY_USE_24H, true),
            obdAddress = prefs.getString(KEY_OBD_ADDR, "") ?: "",
            obdName = prefs.getString(KEY_OBD_NAME, "") ?: "",
            obdMode = ObdConnectionMode.entries[obdModeOrdinal],
            fallbackCityKey = prefs.getString(KEY_CITY_KEY, "SEOUL") ?: "SEOUL",
            cachedWeatherTempC = if (hasCachedWeather) prefs.getFloat(KEY_WEATHER_TEMP, 0f) else null,
            cachedWeatherCode = prefs.getInt(KEY_WEATHER_CODE, 0),
            cachedWeatherCity = prefs.getString(KEY_WEATHER_CITY, "서울") ?: "서울",
            cachedWeatherTimestampMillis = prefs.getLong(KEY_WEATHER_TS, 0L)
        )
    }

    fun updatePackages(leftPackage: String, rightPackage: String) {
        prefs.edit()
            .putString(KEY_LEFT_PKG, leftPackage.trim())
            .putString(KEY_RIGHT_PKG, rightPackage.trim())
            .apply()
    }

    fun swapPackages() {
        val current = load()
        updatePackages(current.rightPackage, current.leftPackage)
    }

    fun setSplitRatio(preset: SplitRatioPreset) {
        prefs.edit().putInt(KEY_SPLIT_RATIO, preset.ordinal).apply()
    }

    fun setPipLaunchMode(mode: PipLaunchMode) {
        prefs.edit().putInt(KEY_PIP_LAUNCH_MODE, mode.ordinal).apply()
    }

    internal fun markFreeformSettingsChanged(bootCount: Int) {
        prefs.edit().putInt(KEY_FREEFORM_SETTINGS_CHANGED_BOOT, bootCount).apply()
    }

    internal fun freeformSettingsChangedOnBoot(bootCount: Int): Boolean =
        prefs.getInt(KEY_FREEFORM_SETTINGS_CHANGED_BOOT, -1) == bootCount

    fun setAutoLaunch(onBoot: Boolean, onWake: Boolean) {
        prefs.edit()
            .putBoolean(KEY_AUTO_BOOT, onBoot)
            .putBoolean(KEY_AUTO_WAKE, onWake)
            .apply()
    }

    fun setAutoLaunchOnAppOpen(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_APP_OPEN, enabled).apply()
    }

    fun setHudEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_HUD_ENABLED, enabled).apply()
    }

    fun setHudOffsetX(x: Int) {
        prefs.edit().putInt(KEY_HUD_OFFSET_X, x).apply()
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putInt(KEY_THEME_MODE, mode.ordinal).apply()
    }

    fun setHeadlightOptions(
        fytBrightnessDetect: Boolean,
        illBrightnessThreshold: Int,
        syncSystemNightOnBrightness: Boolean,
        nightDimmerPercent: Int
    ) {
        prefs.edit()
            .putBoolean(KEY_FYT_BRIGHTNESS_DETECT, fytBrightnessDetect)
            .putInt(KEY_ILL_BRIGHTNESS_THRESHOLD, illBrightnessThreshold.coerceIn(20, 230))
            .putBoolean(KEY_SYNC_SYS_NIGHT, syncSystemNightOnBrightness)
            .putInt(KEY_NIGHT_DIMMER_PCT, nightDimmerPercent.coerceIn(0, 45))
            .apply()
    }

    fun setUse24Hour(use24: Boolean) {
        prefs.edit().putBoolean(KEY_USE_24H, use24).apply()
    }

    fun setObdDevice(address: String, name: String) {
        prefs.edit()
            .putString(KEY_OBD_ADDR, address)
            .putString(KEY_OBD_NAME, name)
            .apply()
    }

    fun setObdMode(mode: ObdConnectionMode) {
        prefs.edit().putInt(KEY_OBD_MODE, mode.ordinal).apply()
    }

    fun setFallbackCityKey(cityKey: String) {
        prefs.edit().putString(KEY_CITY_KEY, cityKey).apply()
    }

    fun isVoiceWakeEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_WAKE, false)

    fun setVoiceWakeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_WAKE, enabled).apply()
    }

    fun loadHomeCoordinates(): String = synchronized(homeLock) {
        val saved = try {
            homeFile.readFully().toString(Charsets.UTF_8)
        } catch (_: IOException) {
            null
        }
        val legacy = prefs.getString(KEY_HOME_COORDINATES, null)
        if (legacy != null && (saved != null || writeHomeCoordinates(legacy))) {
            prefs.edit().remove(KEY_HOME_COORDINATES).apply()
        }
        saved ?: legacy.orEmpty()
    }

    fun setHomeCoordinates(coordinates: String): Boolean = synchronized(homeLock) {
        if (!writeHomeCoordinates(coordinates.trim())) return@synchronized false
        prefs.edit().remove(KEY_HOME_COORDINATES).apply()
        true
    }

    private fun writeHomeCoordinates(coordinates: String): Boolean {
        val output = try {
            homeFile.startWrite()
        } catch (_: IOException) {
            return false
        }
        return try {
            output.write(coordinates.toByteArray(Charsets.UTF_8))
            homeFile.finishWrite(output)
            true
        } catch (_: IOException) {
            homeFile.failWrite(output)
            false
        }
    }

    fun saveWeatherCache(tempC: Float, code: Int, city: String, timestampMillis: Long) {
        prefs.edit()
            .putFloat(KEY_WEATHER_TEMP, tempC)
            .putInt(KEY_WEATHER_CODE, code)
            .putString(KEY_WEATHER_CITY, city)
            .putLong(KEY_WEATHER_TS, timestampMillis)
            .apply()
    }

    fun loadOtaUrl(): String {
        val saved = prefs.getString(KEY_OTA_URL, null)?.trim()
        return if (saved.isNullOrEmpty()) CockpitConfig.DEFAULT_OTA_URL else saved
    }

    fun setOtaUrl(url: String) {
        prefs.edit().putString(KEY_OTA_URL, url.trim()).apply()
    }

    fun otaReinstallMarker(): OtaReinstallMarker? {
        if (!prefs.contains(KEY_OTA_REINSTALL_VERSION)) return null
        val versionCode = prefs.getLong(KEY_OTA_REINSTALL_VERSION, 0L)
        val installedVersionCode = prefs.getLong(KEY_OTA_REINSTALL_INSTALLED, 0L)
        val serverUrl = prefs.getString(KEY_OTA_REINSTALL_URL, "").orEmpty()
        val downloadedAtMillis = prefs.getLong(KEY_OTA_REINSTALL_AT, 0L)
        if (versionCode <= 0L || serverUrl.isBlank() || downloadedAtMillis <= 0L) return null
        return OtaReinstallMarker(
            versionCode = versionCode,
            installedVersionCode = installedVersionCode,
            serverUrl = serverUrl,
            downloadedAtMillis = downloadedAtMillis
        )
    }

    fun setOtaReinstallMarker(marker: OtaReinstallMarker) {
        prefs.edit()
            .putLong(KEY_OTA_REINSTALL_VERSION, marker.versionCode)
            .putLong(KEY_OTA_REINSTALL_INSTALLED, marker.installedVersionCode)
            .putString(KEY_OTA_REINSTALL_URL, marker.serverUrl)
            .putLong(KEY_OTA_REINSTALL_AT, marker.downloadedAtMillis)
            .apply()
    }

    fun clearOtaReinstallMarker() {
        prefs.edit()
            .remove(KEY_OTA_REINSTALL_VERSION)
            .remove(KEY_OTA_REINSTALL_INSTALLED)
            .remove(KEY_OTA_REINSTALL_URL)
            .remove(KEY_OTA_REINSTALL_AT)
            .apply()
    }

    /**
     * Remembers that the last successful PIP launch was an Android system
     * split. It must survive a process restart so wake/boot does not toggle an
     * already-open split closed.
     *
     * A missing value (fresh install or upgrade from a build without this
     * record) is treated as true: an existing split may still be on screen,
     * and wrongly toggling it closes it. A freeform launch or a settings
     * change writes false explicitly.
     */
    fun lastLaunchWasSystemSplit(): Boolean =
        prefs.getBoolean(KEY_LAST_LAUNCH_SYSTEM_SPLIT, true)

    fun setLastLaunchWasSystemSplit(value: Boolean) {
        prefs.edit().putBoolean(KEY_LAST_LAUNCH_SYSTEM_SPLIT, value).apply()
    }

    companion object {
        private val homeLock = Any()
        private const val PREFS_NAME = "dudufix_cockpit_prefs"
        private const val KEY_LEFT_PKG = "left_package"
        private const val KEY_RIGHT_PKG = "right_package"
        private const val KEY_SPLIT_RATIO = "split_ratio"
        private const val KEY_PIP_LAUNCH_MODE = "pip_launch_mode"
        private const val KEY_FREEFORM_SETTINGS_CHANGED_BOOT = "freeform_settings_changed_boot"
        private const val KEY_AUTO_BOOT = "auto_boot"
        private const val KEY_AUTO_WAKE = "auto_wake"
        private const val KEY_AUTO_APP_OPEN = "auto_launch_app_open"
        private const val KEY_HUD_ENABLED = "hud_enabled"
        private const val KEY_HUD_OFFSET_X = "hud_offset_x"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_FYT_BRIGHTNESS_DETECT = "fyt_brightness_detect"
        private const val KEY_ILL_BRIGHTNESS_THRESHOLD = "ill_brightness_threshold"
        private const val KEY_SYNC_SYS_NIGHT = "sync_sys_night"
        private const val KEY_NIGHT_DIMMER_PCT = "night_dimmer_pct"
        private const val KEY_USE_24H = "use24h"
        private const val KEY_OBD_ADDR = "obd_address"
        private const val KEY_OBD_NAME = "obd_name"
        private const val KEY_OBD_MODE = "obd_mode"
        private const val KEY_CITY_KEY = "fallback_city_key"
        private const val KEY_VOICE_WAKE = "voice_wake"
        private const val KEY_HOME_COORDINATES = "home_coordinates"
        private const val KEY_WEATHER_TEMP = "weather_temp"
        private const val KEY_WEATHER_CODE = "weather_code"
        private const val KEY_WEATHER_CITY = "weather_city"
        private const val KEY_WEATHER_TS = "weather_ts"
        private const val KEY_OTA_URL = "ota_manifest_url"
        private const val KEY_OTA_REINSTALL_VERSION = "ota_reinstall_version"
        private const val KEY_OTA_REINSTALL_INSTALLED = "ota_reinstall_installed_version"
        private const val KEY_OTA_REINSTALL_URL = "ota_reinstall_server_url"
        private const val KEY_OTA_REINSTALL_AT = "ota_reinstall_at"
        private const val KEY_LAST_LAUNCH_SYSTEM_SPLIT = "last_launch_system_split"
    }
}
