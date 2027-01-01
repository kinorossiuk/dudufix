package com.dudufix.cockpit.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import com.dudufix.cockpit.BuildConfig
import com.dudufix.cockpit.domain.obd.EcoDrive
import com.dudufix.cockpit.domain.obd.FuelCalibration
import com.dudufix.cockpit.domain.obd.FuelMethod
import com.dudufix.cockpit.domain.obd.FuelTripPoller
import com.dudufix.cockpit.domain.obd.FuelTripTotals
import com.dudufix.cockpit.domain.obd.GpsComparison
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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
    val gasolineEstimate: Boolean = true,
    val engineCc: Int = FuelTripPoller.DEFAULT_ENGINE_CC,
    val ecoEnabled: Boolean = true,
    val ecoTarget: Int = EcoDrive.DEFAULT_TARGET,
    val gpsDistanceAssist: Boolean = true,
    val fallbackCityKey: String = "SEOUL",
    val cachedWeatherTempC: Float? = null,
    val cachedWeatherCode: Int = -1,
    val cachedWeatherIsDay: Boolean = true,
    val cachedWeatherCity: String = "서울",
    val cachedWeatherTimestampMillis: Long = 0L,
    val cachedWeatherFromLocation: Boolean? = null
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

/**
 * The system night mode Dudufix must put back when headlight sync is disabled.
 * Persisted because UiModeManager keeps the forced mode across a process
 * restart while the in-memory record would be lost.
 */
data class SystemNightRestoreState(
    val previousMode: Int,
    val managedMode: Int,
    val pendingMode: Int? = null
)

class CockpitPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val homeFile = AtomicFile(File(context.applicationContext.noBackupFilesDir, "voice-home-coordinates"))

    fun load(): CockpitConfig {
        val all = prefs.all
        fun intVal(key: String, default: Int): Int = (all[key] as? Number)?.toInt() ?: default
        fun longVal(key: String, default: Long): Long = (all[key] as? Number)?.toLong() ?: default
        fun boolVal(key: String, default: Boolean): Boolean = (all[key] as? Boolean) ?: default
        fun stringVal(key: String): String? = all[key] as? String

        val ratioOrdinal = intVal(KEY_SPLIT_RATIO, SplitRatioPreset.RATIO_50_50.ordinal)
            .coerceIn(0, SplitRatioPreset.entries.lastIndex)
        val pipModeOrdinal = intVal(KEY_PIP_LAUNCH_MODE, PipLaunchMode.FREEFORM_PIP.ordinal)
            .coerceIn(0, PipLaunchMode.entries.lastIndex)
        val obdModeOrdinal = intVal(KEY_OBD_MODE, ObdConnectionMode.AUTO_BLE_THEN_SPP.ordinal)
            .coerceIn(0, ObdConnectionMode.entries.lastIndex)
        val themeOrdinal = intVal(KEY_THEME_MODE, ThemeMode.AUTO_HEADLIGHT.ordinal)
            .coerceIn(0, ThemeMode.entries.lastIndex)
        val cachedTemp = (all[KEY_WEATHER_TEMP] as? Number)?.toFloat()?.takeIf { it.isFinite() }

        return CockpitConfig(
            leftPackage = stringVal(KEY_LEFT_PKG).orEmpty().ifBlank { CockpitConfig.DEFAULT_LEFT_PACKAGE },
            rightPackage = stringVal(KEY_RIGHT_PKG).orEmpty().ifBlank { CockpitConfig.DEFAULT_RIGHT_PACKAGE },
            splitRatio = SplitRatioPreset.entries[ratioOrdinal],
            pipLaunchMode = PipLaunchMode.entries[pipModeOrdinal],
            autoLaunchOnBoot = boolVal(KEY_AUTO_BOOT, true),
            autoLaunchOnWake = boolVal(KEY_AUTO_WAKE, true),
            autoLaunchOnAppOpen = boolVal(KEY_AUTO_APP_OPEN, true),
            hudEnabled = boolVal(KEY_HUD_ENABLED, true),
            hudOffsetX = intVal(KEY_HUD_OFFSET_X, 24),
            themeMode = ThemeMode.entries[themeOrdinal],
            fytBrightnessDetect = boolVal(KEY_FYT_BRIGHTNESS_DETECT, true),
            illBrightnessThreshold = intVal(KEY_ILL_BRIGHTNESS_THRESHOLD, 115).coerceIn(20, 230),
            syncSystemNightOnBrightness = boolVal(KEY_SYNC_SYS_NIGHT, false),
            nightDimmerPercent = intVal(KEY_NIGHT_DIMMER_PCT, 0).coerceIn(0, 45),
            use24Hour = boolVal(KEY_USE_24H, true),
            obdAddress = stringVal(KEY_OBD_ADDR).orEmpty(),
            obdName = stringVal(KEY_OBD_NAME).orEmpty(),
            obdMode = ObdConnectionMode.entries[obdModeOrdinal],
            gasolineEstimate = boolVal(KEY_GASOLINE_ESTIMATE, true),
            engineCc = intVal(KEY_ENGINE_CC, FuelTripPoller.DEFAULT_ENGINE_CC),
            ecoEnabled = boolVal(KEY_ECO_ENABLED, true),
            gpsDistanceAssist = boolVal(KEY_GPS_DISTANCE_ASSIST, true),
            ecoTarget = intVal(KEY_ECO_TARGET, EcoDrive.DEFAULT_TARGET).takeIf { it in EcoDrive.TARGET_RANGE }
                ?: EcoDrive.DEFAULT_TARGET,
            fallbackCityKey = stringVal(KEY_CITY_KEY).orEmpty().ifBlank { "SEOUL" },
            cachedWeatherTempC = cachedTemp,
            cachedWeatherCode = intVal(KEY_WEATHER_CODE, -1),
            cachedWeatherIsDay = boolVal(KEY_WEATHER_IS_DAY, true),
            cachedWeatherCity = stringVal(KEY_WEATHER_CITY).orEmpty().ifBlank { "서울" },
            cachedWeatherTimestampMillis = longVal(KEY_WEATHER_TS, 0L),
            cachedWeatherFromLocation = all[KEY_WEATHER_FROM_LOCATION] as? Boolean
        )
    }

    fun updatePackages(leftPackage: String, rightPackage: String) {
        val left = leftPackage.trim()
        val right = rightPackage.trim()
        if (left.isEmpty() || right.isEmpty() || left == right) return
        prefs.edit()
            .putString(KEY_LEFT_PKG, left)
            .putString(KEY_RIGHT_PKG, right)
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
            .putString(KEY_OBD_ADDR, address.trim().uppercase(Locale.US))
            .putString(KEY_OBD_NAME, name.trim())
            .apply()
    }

    fun setObdMode(mode: ObdConnectionMode) {
        prefs.edit().putInt(KEY_OBD_MODE, mode.ordinal).apply()
    }

    internal fun setTripCalculation(gasoline: Boolean, engineCc: Int) {
        prefs.edit()
            .putBoolean(KEY_GASOLINE_ESTIMATE, gasoline)
            .putInt(KEY_ENGINE_CC, engineCc)
            .apply()
    }

    internal fun setEcoDisplay(enabled: Boolean, target: Int) {
        require(target in EcoDrive.TARGET_RANGE)
        prefs.edit().putBoolean(KEY_ECO_ENABLED, enabled).putInt(KEY_ECO_TARGET, target).apply()
    }

    internal fun setGpsDistanceAssist(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_GPS_DISTANCE_ASSIST, enabled).apply()
    }

    internal fun loadFuelTrip(): FuelTripTotals {
        val all = prefs.all
        val raw = FuelTripTotals(
            startedAtMillis = all[KEY_TRIP_START] as? Long ?: return FuelTripTotals(),
            distanceKm = Double.fromBits(all[KEY_TRIP_KM] as? Long ?: return FuelTripTotals()),
            fuelLiters = Double.fromBits(all[KEY_TRIP_LITERS] as? Long ?: return FuelTripTotals()),
            estimated = all[KEY_TRIP_ESTIMATED] as? Boolean ?: return FuelTripTotals()
        )
        return raw.copy(
            method = if (KEY_TRIP_METHOD in all) FuelMethod.decode(all[KEY_TRIP_METHOD] as? String) else raw.method,
            calibration = FuelCalibration.decode(all[KEY_TRIP_CALIBRATION] as? String),
            gps = GpsComparison.decode(all[KEY_TRIP_GPS] as? String),
            coveredLiters = Double.fromBits(all[KEY_TRIP_COVERED_LITERS] as? Long ?: 0L)
        ).validated()
    }

    // Keep both integrals in the same edit. Float rounding on every poll can add up over a tank.
    internal fun saveFuelTrip(trip: FuelTripTotals) {
        prefs.edit()
            .putLong(KEY_TRIP_START, trip.startedAtMillis)
            .putLong(KEY_TRIP_KM, trip.distanceKm.toBits())
            .putLong(KEY_TRIP_LITERS, trip.fuelLiters.toBits())
            .putBoolean(KEY_TRIP_ESTIMATED, trip.estimated)
            .putString(KEY_TRIP_METHOD, trip.method?.encode().orEmpty())
            .putString(KEY_TRIP_CALIBRATION, trip.calibration?.encode().orEmpty())
            .putString(KEY_TRIP_GPS, trip.gps.encode())
            .putLong(KEY_TRIP_COVERED_LITERS, trip.coveredLiters.toBits())
            .apply()
    }

    fun setFallbackCityKey(cityKey: String) {
        // An explicit selection takes effect immediately if there is no fix.
        prefs.edit().putString(KEY_CITY_KEY, cityKey)
            .putBoolean(KEY_WEATHER_FROM_LOCATION, false).apply()
    }

    fun isVoiceWakeEnabled(): Boolean = prefs.getBoolean(KEY_VOICE_WAKE, false)

    fun setVoiceWakeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_WAKE, enabled).apply()
    }

    fun isVoiceTextEnabled(): Boolean = BuildConfig.VOICE_TRIAL &&
        prefs.getBoolean(KEY_VOICE_TEXT, true)

    fun setVoiceTextEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_VOICE_TEXT, enabled).apply()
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

    fun saveWeatherCache(
        tempC: Float, code: Int, city: String, isDay: Boolean, timestampMillis: Long, fromLocation: Boolean
    ) {
        if (!tempC.isFinite()) return
        prefs.edit()
            .putFloat(KEY_WEATHER_TEMP, tempC)
            .putInt(KEY_WEATHER_CODE, code)
            .putBoolean(KEY_WEATHER_IS_DAY, isDay)
            .putString(KEY_WEATHER_CITY, city)
            .putBoolean(KEY_WEATHER_FROM_LOCATION, fromLocation)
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
        val all = prefs.all
        if (!all.containsKey(KEY_OTA_REINSTALL_VERSION)) return null
        val versionCode = (all[KEY_OTA_REINSTALL_VERSION] as? Number)?.toLong() ?: 0L
        val installedVersionCode = (all[KEY_OTA_REINSTALL_INSTALLED] as? Number)?.toLong() ?: 0L
        val serverUrl = (all[KEY_OTA_REINSTALL_URL] as? String).orEmpty()
        val downloadedAtMillis = (all[KEY_OTA_REINSTALL_AT] as? Number)?.toLong() ?: 0L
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

    @SuppressLint("ApplySharedPref")
    fun setOtaInstallBlocked(blocked: Boolean): Boolean =
        prefs.edit()
            .putBoolean(KEY_OTA_INSTALL_BLOCK, blocked)
            .commit()

    fun isOtaInstallBlocked(): Boolean = prefs.getBoolean(KEY_OTA_INSTALL_BLOCK, false)

    fun systemNightRestoreState(): SystemNightRestoreState? {
        if (!prefs.contains(KEY_SYS_NIGHT_PREVIOUS) || !prefs.contains(KEY_SYS_NIGHT_MANAGED)) {
            return null
        }
        val previous = prefs.getInt(KEY_SYS_NIGHT_PREVIOUS, -1)
        val managed = prefs.getInt(KEY_SYS_NIGHT_MANAGED, -1)
        if (previous < 0 || managed < 0) return null
        val pending = prefs.getInt(KEY_SYS_NIGHT_PENDING, -1).takeIf { it >= 0 }
        return SystemNightRestoreState(previousMode = previous, managedMode = managed, pendingMode = pending)
    }

    // The restore target is written before UiModeManager changes the system
    // theme. commit() is intentional: apply() could leave the record on the
    // in-memory queue and a process death would lose the user's original mode.
    @SuppressLint("ApplySharedPref")
    fun setSystemNightRestoreState(state: SystemNightRestoreState): Boolean =
        prefs.edit()
            .putInt(KEY_SYS_NIGHT_PREVIOUS, state.previousMode)
            .putInt(KEY_SYS_NIGHT_MANAGED, state.managedMode)
            .putInt(KEY_SYS_NIGHT_PENDING, state.pendingMode ?: -1)
            .commit()

    @SuppressLint("ApplySharedPref")
    fun clearSystemNightRestoreState(): Boolean =
        prefs.edit()
            .remove(KEY_SYS_NIGHT_PREVIOUS)
            .remove(KEY_SYS_NIGHT_MANAGED)
            .remove(KEY_SYS_NIGHT_PENDING)
            .commit()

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

    fun observedPrimaryDockOnRight(rotation: Int): Boolean? {
        val key = "$KEY_SYSTEM_SPLIT_PRIMARY_DOCK_RIGHT_PREFIX$rotation"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    fun setObservedPrimaryDockOnRight(rotation: Int, onRight: Boolean) {
        prefs.edit()
            .putBoolean("$KEY_SYSTEM_SPLIT_PRIMARY_DOCK_RIGHT_PREFIX$rotation", onRight)
            .apply()
    }

    fun loadGitHubReportToken(): String = prefs.getString(KEY_GITHUB_REPORT_TOKEN, "")?.trim().orEmpty()

    fun hasGitHubReportToken(): Boolean = loadGitHubReportToken().isNotEmpty()

    fun setGitHubReportToken(rawToken: String) {
        val cleaned = rawToken.trim()
        prefs.edit().apply {
            if (cleaned.isEmpty()) remove(KEY_GITHUB_REPORT_TOKEN)
            else putString(KEY_GITHUB_REPORT_TOKEN, cleaned)
        }.apply()
        _githubTokenVersion.update { it + 1 }
    }

    companion object {
        private val homeLock = Any()
        private const val PREFS_NAME = "dudufix_cockpit_prefs"
        private const val KEY_GASOLINE_ESTIMATE = "trip_gasoline_estimate"
        private const val KEY_ENGINE_CC = "trip_engine_cc"
        private const val KEY_TRIP_START = "trip_started_at"
        private const val KEY_TRIP_KM = "trip_distance_km_bits"
        private const val KEY_TRIP_LITERS = "trip_fuel_liters_bits"
        private const val KEY_TRIP_ESTIMATED = "trip_estimated"
        private const val KEY_TRIP_METHOD = "trip_method"
        private const val KEY_TRIP_CALIBRATION = "trip_calibration"
        private const val KEY_GPS_DISTANCE_ASSIST = "trip_gps_assist"
        private const val KEY_TRIP_GPS = "trip_gps_comparison"
        private const val KEY_TRIP_COVERED_LITERS = "trip_covered_liters_bits"
        private const val KEY_ECO_ENABLED = "trip_eco_enabled"
        private const val KEY_ECO_TARGET = "trip_eco_target"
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
        private const val KEY_VOICE_TEXT = "voice_transcript_logging"
        private const val KEY_HOME_COORDINATES = "home_coordinates"
        private const val KEY_WEATHER_TEMP = "weather_temp"
        private const val KEY_WEATHER_CODE = "weather_code"
        private const val KEY_WEATHER_IS_DAY = "weather_is_day"
        private const val KEY_WEATHER_CITY = "weather_city"
        private const val KEY_WEATHER_TS = "weather_ts"
        private const val KEY_WEATHER_FROM_LOCATION = "weather_from_location"
        private const val KEY_OTA_URL = "ota_manifest_url"
        private const val KEY_OTA_REINSTALL_VERSION = "ota_reinstall_version"
        private const val KEY_OTA_REINSTALL_INSTALLED = "ota_reinstall_installed_version"
        private const val KEY_OTA_REINSTALL_URL = "ota_reinstall_server_url"
        private const val KEY_OTA_REINSTALL_AT = "ota_reinstall_at"
        private const val KEY_LAST_LAUNCH_SYSTEM_SPLIT = "last_launch_system_split"
        private const val KEY_SYS_NIGHT_PREVIOUS = "sys_night_previous_mode"
        private const val KEY_SYS_NIGHT_MANAGED = "sys_night_managed_mode"
        private const val KEY_SYS_NIGHT_PENDING = "sys_night_pending_mode"
        private const val KEY_OTA_INSTALL_BLOCK = "ota_install_overlay_block"
        private const val KEY_SYSTEM_SPLIT_PRIMARY_DOCK_RIGHT_PREFIX = "system_split_primary_dock_right_r"
        private const val KEY_GITHUB_REPORT_TOKEN = "github_report_token"

        private val _githubTokenVersion = MutableStateFlow(0)
        val githubTokenVersion: StateFlow<Int> = _githubTokenVersion.asStateFlow()
    }
}
