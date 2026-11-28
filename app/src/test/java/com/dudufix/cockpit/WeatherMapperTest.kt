package com.dudufix.cockpit

import com.dudufix.cockpit.domain.weather.WeatherCodeMapper
import com.dudufix.cockpit.domain.weather.WeatherConditionCategory
import org.junit.Assert.assertEquals
import org.junit.Test

class WeatherMapperTest {

    @Test
    fun mapsWmoWeatherCodesToKoreanLabels() {
        assertEquals("맑음" to WeatherConditionCategory.CLEAR, WeatherCodeMapper.mapWmoCode(0))
        assertEquals("구름조금" to WeatherConditionCategory.PARTLY_CLOUDY, WeatherCodeMapper.mapWmoCode(2))
        assertEquals("흐림" to WeatherConditionCategory.CLOUDY, WeatherCodeMapper.mapWmoCode(45))
        assertEquals("비" to WeatherConditionCategory.RAIN, WeatherCodeMapper.mapWmoCode(61))
        assertEquals("눈" to WeatherConditionCategory.SNOW, WeatherCodeMapper.mapWmoCode(73))
        assertEquals("뇌우" to WeatherConditionCategory.THUNDERSTORM, WeatherCodeMapper.mapWmoCode(95))
    }

    @Test
    fun returnsSeoulPresetWhenUnknownCityKey() {
        val preset = WeatherCodeMapper.findPreset("UNKNOWN")
        assertEquals("서울", preset.nameKo)
    }
}
