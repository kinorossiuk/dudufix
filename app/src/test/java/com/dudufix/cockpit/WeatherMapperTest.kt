package com.dudufix.cockpit

import com.dudufix.cockpit.domain.weather.WeatherCodeMapper
import com.dudufix.cockpit.domain.weather.WeatherConditionCategory
import com.dudufix.cockpit.domain.weather.WeatherUiState
import com.dudufix.cockpit.domain.weather.weatherRegion
import com.dudufix.cockpit.ui.toWeatherHud
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WeatherMapperTest {

    @Test
    fun mapsWmoWeatherCodesToKoreanLabels() {
        assertEquals("맑음" to WeatherConditionCategory.CLEAR, WeatherCodeMapper.mapWmoCode(0))
        assertEquals("구름조금" to WeatherConditionCategory.PARTLY_CLOUDY, WeatherCodeMapper.mapWmoCode(2))
        assertEquals("흐림" to WeatherConditionCategory.CLOUDY, WeatherCodeMapper.mapWmoCode(3))
        assertEquals("안개" to WeatherConditionCategory.FOG, WeatherCodeMapper.mapWmoCode(45))
        assertEquals("비" to WeatherConditionCategory.RAIN, WeatherCodeMapper.mapWmoCode(61))
        assertEquals("눈" to WeatherConditionCategory.SNOW, WeatherCodeMapper.mapWmoCode(73))
        assertEquals("뇌우" to WeatherConditionCategory.THUNDERSTORM, WeatherCodeMapper.mapWmoCode(95))
    }

    @Test
    fun returnsSeoulPresetWhenUnknownCityKey() {
        val preset = WeatherCodeMapper.findPreset("UNKNOWN")
        assertEquals("서울", preset.nameKo)
    }

    private fun region(latitude: Double, longitude: Double) =
        weatherRegion(latitude, longitude, File("src/main/assets/weather/regions.js").inputStream())

    @Test
    fun gpsSeparatesGyeonggiGwangjuFromTheOtherGwangjuAndNearbyCities() {
        assertEquals("경기 광주시", region(37.4294, 127.2550))
        assertEquals("경기 광주시", region(37.3516, 127.3469))
        assertEquals("경기 성남시", region(37.4200, 127.1265))
        assertEquals("경기 하남시", region(37.5393, 127.2148))
        assertEquals("광주 서구", region(35.1595, 126.8526))
        assertEquals("서울 중구", region(37.5665, 126.9780))
        assertEquals("제주 제주시", region(33.4996, 126.5312))
        assertNull(region(35.6762, 139.6503))
        assertNull(region(37.0, 125.0))
    }

    @Test
    fun fallbackPresetsKeepTheOriginalGwangjuKeyAndUseAnIndependentNewKey() {
        val original = WeatherCodeMapper.findPreset("GWANGJU")
        val gyeonggi = WeatherCodeMapper.findPreset("GYEONGGI_GWANGJU")
        assertEquals("광주 서구", region(original.lat, original.lon))
        assertEquals("경기 광주시", gyeonggi.nameKo)
        assertEquals(gyeonggi.nameKo, region(gyeonggi.lat, gyeonggi.lon))
    }

    @Test
    fun hudChangesCityConditionAndDaylightEvenWhenTemperatureIsUnchanged() {
        val weather = WeatherUiState(tempC = 2.7f, weatherCode = 0, cityLabel = "경기 광주시")
        val day = weather.toWeatherHud()
        assertEquals("경기 광주시", day.city)
        assertEquals("3°C", day.temperature)
        assertEquals(R.drawable.ic_weather_sun, day.icon)
        assertEquals(R.drawable.ic_weather_moon, weather.copy(isDay = false).toWeatherHud().icon)
        assertEquals(R.drawable.ic_weather_cloud_moon, weather.copy(weatherCode = 2, isDay = false).toWeatherHud().icon)
        val changed = weather.copy(cityLabel = "경기 성남시", weatherCode = 61).toWeatherHud()
        assertEquals("경기 성남시", changed.city)
        assertEquals(R.drawable.ic_weather_rain, changed.icon)
        assertEquals("경기 성남시 비 외기 온도 3°C", changed.description)
        val cached = weather.copy(isCached = true).toWeatherHud()
        assertEquals("경기 광주시*", cached.city)
        assertTrue(cached.description.startsWith("마지막 수신"))
    }

    @Test
    fun missingAndInvalidReadingsDoNotSuggestClearWeatherOrTheDefaultCity() {
        for (temp in listOf(null, Float.NaN, Float.POSITIVE_INFINITY)) {
            val hud = WeatherUiState(tempC = temp, weatherCode = 0).toWeatherHud()
            assertEquals("", hud.city)
            assertNull(hud.icon)
            assertEquals("--°C", hud.temperature)
        }
        val unknown = WeatherUiState(tempC = -8.2f, weatherCode = -1, cityLabel = "현위치").toWeatherHud()
        assertNull(unknown.icon)
        assertEquals("-8°C", unknown.temperature)
        assertEquals("현위치", unknown.city)
    }
}
