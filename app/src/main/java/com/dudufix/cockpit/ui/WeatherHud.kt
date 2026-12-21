package com.dudufix.cockpit.ui

import androidx.annotation.DrawableRes
import com.dudufix.cockpit.R
import com.dudufix.cockpit.domain.weather.WeatherConditionCategory
import com.dudufix.cockpit.domain.weather.WeatherUiState
import kotlin.math.roundToInt

/** Shared by the Android overlay and the Compose settings header. */
internal data class WeatherHud(
    val city: String,
    val temperature: String,
    @DrawableRes val icon: Int?,
    val description: String
)

internal fun WeatherUiState.toWeatherHud(): WeatherHud {
    val reading = tempC?.takeIf { it.isFinite() }
        ?: return WeatherHud("", "--°C", null, "외기 온도 미수신")
    val icon = when (category) {
        WeatherConditionCategory.CLEAR -> if (isDay) R.drawable.ic_weather_sun else R.drawable.ic_weather_moon
        WeatherConditionCategory.PARTLY_CLOUDY -> if (isDay) R.drawable.ic_weather_cloud_sun else R.drawable.ic_weather_cloud_moon
        WeatherConditionCategory.CLOUDY -> R.drawable.ic_weather_cloud
        WeatherConditionCategory.FOG -> R.drawable.ic_weather_fog
        WeatherConditionCategory.RAIN -> R.drawable.ic_weather_rain
        WeatherConditionCategory.SNOW -> R.drawable.ic_weather_snow
        WeatherConditionCategory.THUNDERSTORM -> R.drawable.ic_weather_storm
        WeatherConditionCategory.UNKNOWN -> null
    }
    val temperature = "${reading.roundToInt()}°C"
    val description = listOfNotNull(
        if (isCached) "마지막 수신" else null, cityLabel, conditionKo.takeIf { icon != null }, "외기 온도 $temperature"
    ).joinToString(" ")
    return WeatherHud(if (isCached) "$cityLabel*" else cityLabel, temperature, icon, description)
}
