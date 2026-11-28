package com.dudufix.cockpit.domain.weather

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.dudufix.cockpit.data.CockpitPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

enum class WeatherConditionCategory {
    CLEAR,
    PARTLY_CLOUDY,
    CLOUDY,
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
    val weatherCode: Int = 0,
    val conditionKo: String = "대기",
    val category: WeatherConditionCategory = WeatherConditionCategory.CLEAR,
    val cityLabel: String = "서울",
    val isCached: Boolean = false,
    val isLoading: Boolean = false,
    val errorMessage: String? = null
)

object WeatherCodeMapper {
    val KOREAN_CITIES = listOf(
        CityPreset("SEOUL", "서울", 37.5665, 126.9780),
        CityPreset("INCHEON", "인천", 37.4563, 126.7052),
        CityPreset("BUSAN", "부산", 35.1796, 129.0756),
        CityPreset("DAEGU", "대구", 35.8714, 128.6014),
        CityPreset("DAEJEON", "대전", 36.3504, 127.3845),
        CityPreset("GWANGJU", "광주", 35.1595, 126.8526),
        CityPreset("ULSAN", "울산", 35.5384, 129.3114),
        CityPreset("JEJU", "제주", 33.4996, 126.5312)
    )

    fun findPreset(key: String): CityPreset =
        KOREAN_CITIES.firstOrNull { it.key == key } ?: KOREAN_CITIES.first()

    fun mapWmoCode(code: Int): Pair<String, WeatherConditionCategory> {
        return when (code) {
            0 -> "맑음" to WeatherConditionCategory.CLEAR
            1, 2 -> "구름조금" to WeatherConditionCategory.PARTLY_CLOUDY
            3, 45, 48 -> "흐림" to WeatherConditionCategory.CLOUDY
            in 51..67, in 80..82 -> "비" to WeatherConditionCategory.RAIN
            in 71..77, 85, 86 -> "눈" to WeatherConditionCategory.SNOW
            95, 96, 99 -> "뇌우" to WeatherConditionCategory.THUNDERSTORM
            else -> "흐림" to WeatherConditionCategory.CLOUDY
        }
    }

    fun parseOpenMeteoResponse(jsonText: String): Pair<Float, Int>? {
        val root = JSONObject(jsonText)
        val current = root.optJSONObject("current") ?: return null
        if (!current.has("temperature_2m")) return null
        val temp = current.getDouble("temperature_2m").toFloat()
        val code = current.optInt("weather_code", 0)
        return temp to code
    }
}

class WeatherRepository(private val context: Context) {
    private val prefs = CockpitPreferences(context)

    fun loadCachedState(): WeatherUiState {
        val cfg = prefs.load()
        val (condKo, cat) = WeatherCodeMapper.mapWmoCode(cfg.cachedWeatherCode)
        return WeatherUiState(
            tempC = cfg.cachedWeatherTempC,
            weatherCode = cfg.cachedWeatherCode,
            conditionKo = if (cfg.cachedWeatherTempC != null) condKo else "미수신",
            category = cat,
            cityLabel = cfg.cachedWeatherCity,
            isCached = cfg.cachedWeatherTempC != null
        )
    }

    suspend fun fetchCurrentWeather(fallbackCityKey: String): WeatherUiState = withContext(Dispatchers.IO) {
        val preset = WeatherCodeMapper.findPreset(fallbackCityKey)
        val location = resolveBestLocation()
        val lat = location?.latitude ?: preset.lat
        val lon = location?.longitude ?: preset.lon
        val cityLabel = if (location != null) "현위치" else preset.nameKo

        val endpoint = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f&current=temperature_2m,weather_code&timezone=auto",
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
            val body = BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
            val parsed = WeatherCodeMapper.parseOpenMeteoResponse(body)
                ?: throw IllegalStateException("날씨 JSON 파싱 실패")

            val (tempC, code) = parsed
            val (condKo, cat) = WeatherCodeMapper.mapWmoCode(code)
            prefs.saveWeatherCache(tempC, code, cityLabel, System.currentTimeMillis())

            WeatherUiState(
                tempC = tempC,
                weatherCode = code,
                conditionKo = condKo,
                category = cat,
                cityLabel = cityLabel,
                isCached = false,
                isLoading = false,
                errorMessage = null
            )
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

    @SuppressLint("MissingPermission")
    private fun resolveBestLocation(): Location? {
        val fineGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!fineGranted && !coarseGranted) return null

        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val gps = if (fineGranted) runCatching { lm.getLastKnownLocation(LocationManager.GPS_PROVIDER) }.getOrNull() else null
        val net = runCatching { lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) }.getOrNull()
        return when {
            gps != null && net != null -> if (gps.time >= net.time) gps else net
            gps != null -> gps
            else -> net
        }
    }
}
