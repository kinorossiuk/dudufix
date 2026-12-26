package com.dudufix.cockpit.domain.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.dudufix.cockpit.data.CockpitConfig
import com.dudufix.cockpit.data.CockpitPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.abs

enum class WeatherConditionCategory {
    UNKNOWN,
    CLEAR,
    PARTLY_CLOUDY,
    CLOUDY,
    FOG,
    RAIN,
    SNOW,
    THUNDERSTORM
}

data class CityPreset(
    val key: String,
    val nameKo: String,
    val lat: Double,
    val lon: Double
)

data class WeatherUiState(
    val tempC: Float? = null,
    val weatherCode: Int = -1,
    val isDay: Boolean = true,
    val cityLabel: String = "서울",
    val isCached: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val fromLocation: Boolean = false,
    val retryLocation: Boolean = false
) {
    private val condition = WeatherCodeMapper.mapWmoCode(weatherCode)
    val conditionKo get() = condition.first
    val category get() = condition.second
}

object WeatherCodeMapper {
    val KOREAN_CITIES = listOf(
        CityPreset("SEOUL", "서울", 37.5665, 126.9780),
        CityPreset("INCHEON", "인천", 37.4563, 126.7052),
        CityPreset("BUSAN", "부산", 35.1796, 129.0756),
        CityPreset("DAEGU", "대구", 35.8714, 128.6014),
        CityPreset("DAEJEON", "대전", 36.3504, 127.3845),
        CityPreset("GWANGJU", "광주", 35.1595, 126.8526),
        CityPreset("GYEONGGI_GWANGJU", "경기 광주시", 37.4294, 127.2550),
        CityPreset("ULSAN", "울산", 35.5384, 129.3114),
        CityPreset("JEJU", "제주", 33.4996, 126.5312)
    )

    fun findPreset(key: String): CityPreset =
        KOREAN_CITIES.firstOrNull { it.key == key } ?: KOREAN_CITIES.first()

    fun mapWmoCode(code: Int): Pair<String, WeatherConditionCategory> {
        return when (code) {
            0 -> "맑음" to WeatherConditionCategory.CLEAR
            1, 2 -> "구름조금" to WeatherConditionCategory.PARTLY_CLOUDY
            3 -> "흐림" to WeatherConditionCategory.CLOUDY
            45, 48 -> "안개" to WeatherConditionCategory.FOG
            in 51..67, in 80..82 -> "비" to WeatherConditionCategory.RAIN
            in 71..77, 85, 86 -> "눈" to WeatherConditionCategory.SNOW
            95, 96, 99 -> "뇌우" to WeatherConditionCategory.THUNDERSTORM
            else -> "미수신" to WeatherConditionCategory.UNKNOWN
        }
    }

    fun parseOpenMeteoResponse(jsonText: String, cityLabel: String): WeatherUiState? = runCatching {
        val root = JSONObject(jsonText)
        val current = root.optJSONObject("current") ?: return@runCatching null
        if (current.isNull("temperature_2m")) return@runCatching null
        val temp = current.getDouble("temperature_2m").toFloat()
        if (!temp.isFinite()) return@runCatching null
        val code = if (current.isNull("weather_code")) -1 else current.optInt("weather_code", -1)
        WeatherUiState(tempC = temp, weatherCode = code, isDay = current.optInt("is_day", 1) != 0, cityLabel = cityLabel)
    }.getOrNull()
}

internal const val WEATHER_CACHE_TTL_MILLIS = 6L * 60L * 60L * 1000L
internal const val WEATHER_LOCATION_MAX_AGE_MILLIS = 2L * 60L * 60L * 1000L
private const val MAX_WEATHER_RESPONSE_BYTES = 64 * 1024
private const val RECENT_FIX_MILLIS = 2 * 60_000L
private const val LOCATION_WAIT_MILLIS = 5_000L

internal fun isWeatherCacheFresh(
    timestampMillis: Long,
    nowMillis: Long,
    maxAgeMillis: Long = WEATHER_CACHE_TTL_MILLIS
): Boolean {
    if (timestampMillis <= 0L) return false
    val age = nowMillis - timestampMillis
    return age in 0L..maxAgeMillis
}

internal const val WEATHER_LOCATION_MAX_FUTURE_SKEW_MILLIS = 5L * 60L * 1000L

internal fun isUsableLocation(
    latitude: Double,
    longitude: Double,
    fixTimeMillis: Long,
    nowMillis: Long,
    maxAgeMillis: Long = WEATHER_LOCATION_MAX_AGE_MILLIS
): Boolean {
    if (!latitude.isFinite() || !longitude.isFinite()) return false
    if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return false
    if (abs(latitude) < 0.0001 && abs(longitude) < 0.0001) return false
    if (fixTimeMillis <= 0L) return false
    val age = nowMillis - fixTimeMillis
    if (age > maxAgeMillis || age < -WEATHER_LOCATION_MAX_FUTURE_SKEW_MILLIS) return false
    return true
}

internal fun cachedWeather(cfg: CockpitConfig, nowMillis: Long): WeatherUiState {
    val cachedTemp = cfg.cachedWeatherTempC?.takeIf {
        it.isFinite() && isWeatherCacheFresh(cfg.cachedWeatherTimestampMillis, nowMillis)
    }
    val fallback = WeatherCodeMapper.findPreset(cfg.fallbackCityKey).nameKo
    // Older builds persisted the label but did not distinguish a preset from a fix.
    val fromLocation = cfg.cachedWeatherFromLocation ?: (cfg.cachedWeatherCity != fallback)
    return WeatherUiState(
        tempC = cachedTemp,
        weatherCode = if (cachedTemp != null) cfg.cachedWeatherCode else -1,
        isDay = cfg.cachedWeatherIsDay,
        cityLabel = if (cachedTemp != null) cfg.cachedWeatherCity else fallback,
        isCached = cachedTemp != null,
        fromLocation = cachedTemp != null && fromLocation
    )
}

internal fun WeatherUiState.whileWaitingForLocation(): WeatherUiState? =
    takeIf { it.isCached && it.fromLocation }?.copy(retryLocation = true)

class WeatherRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = CockpitPreferences(appContext)

    fun loadCachedState(nowMillis: Long = System.currentTimeMillis()): WeatherUiState =
        cachedWeather(prefs.load(), nowMillis)

    suspend fun fetchCurrentWeather(fallbackCityKey: String): WeatherUiState = withContext(Dispatchers.IO) {
        val preset = WeatherCodeMapper.findPreset(fallbackCityKey)
        val location = resolveBestLocation()
        val awaitingFix = location == null && hasLocationPermission(appContext)
        if (awaitingFix) {
            loadCachedState().whileWaitingForLocation()?.let { return@withContext it }
        }
        val lat = location?.latitude ?: preset.lat
        val lon = location?.longitude ?: preset.lon
        val cityLabel = if (location == null) preset.nameKo else {
            // Region lookup is optional. A missing map must not suppress GPS weather.
            runCatching {
                weatherRegion(lat, lon, appContext.assets.open("weather/regions.js"))
            }.getOrNull() ?: "현위치"
        }

        val endpoint = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code,is_day&timezone=auto",
            lat,
            lon
        )

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                requestMethod = "GET"
            }
            val statusCode = conn.responseCode
            if (statusCode != HttpURLConnection.HTTP_OK) {
                throw IllegalStateException("HTTP $statusCode")
            }
            val body = conn.inputStream.use { stream ->
                val chunk = ByteArray(4096)
                val out = ByteArrayOutputStream()
                while (true) {
                    val read = stream.read(chunk)
                    if (read == -1) break
                    if (out.size() + read > MAX_WEATHER_RESPONSE_BYTES) {
                        throw IllegalStateException("날씨 응답 크기 초과")
                    }
                    out.write(chunk, 0, read)
                }
                out.toString(Charsets.UTF_8.name())
            }
            WeatherCodeMapper.parseOpenMeteoResponse(body, cityLabel)?.copy(
                fromLocation = location != null,
                retryLocation = awaitingFix || (location != null && System.currentTimeMillis() - location.time > RECENT_FIX_MILLIS)
            )
                ?: throw IllegalStateException("날씨 JSON 파싱 실패")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            val cached = loadCachedState()
            cached.copy(
                isCached = cached.tempC != null,
                isLoading = false,
                errorMessage = "오프라인/지하주차장 캐시 사용 (${e.message ?: "네트워크 오류"})"
            )
        } finally {
            conn?.disconnect()
        }
    }

    fun saveFreshState(state: WeatherUiState) {
        require(!state.isCached && state.errorMessage == null && state.tempC?.isFinite() == true)
        prefs.saveWeatherCache(requireNotNull(state.tempC), state.weatherCode, state.cityLabel,
            state.isDay, System.currentTimeMillis(), state.fromLocation)
    }

    @SuppressLint("MissingPermission")
    private suspend fun resolveBestLocation(): Location? {
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) return null

        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val nowMillis = System.currentTimeMillis()
        val gps = if (fineGranted) {
            runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull()
                ?.takeIf { isUsableLocation(it.latitude, it.longitude, it.time, nowMillis) }
        } else null
        val net = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
            ?.takeIf { isUsableLocation(it.latitude, it.longitude, it.time, nowMillis) }
        if (gps != null && nowMillis - gps.time <= RECENT_FIX_MILLIS) return gps
        val last = listOfNotNull(gps, net).maxByOrNull { it.time }
        if (last != null && nowMillis - last.time <= RECENT_FIX_MILLIS) return last

        // At cold boot the navigation app may not have requested a fix yet.
        val provider = if (fineGranted && runCatching { lm.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrDefault(false)) {
            LocationManager.GPS_PROVIDER
        } else {
            LocationManager.NETWORK_PROVIDER
        }
        val current = withTimeoutOrNull(LOCATION_WAIT_MILLIS) {
            suspendCancellableCoroutine<Location?> { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                try {
                    LocationManagerCompat.getCurrentLocation(lm, provider, signal, appContext.mainExecutor) {
                        continuation.resume(it)
                    }
                } catch (_: SecurityException) {
                    continuation.resume(null)
                } catch (_: IllegalArgumentException) {
                    // A number of FYT builds have no network provider.
                    continuation.resume(null)
                }
            }
        }
        return current?.takeIf {
            isUsableLocation(it.latitude, it.longitude, it.time, System.currentTimeMillis(), RECENT_FIX_MILLIS)
        } ?: last
    }

    companion object {
        fun hasLocationPermission(context: Context): Boolean {
            val fine = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            val coarse = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_COARSE_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
            return fine || coarse
        }
    }
}
