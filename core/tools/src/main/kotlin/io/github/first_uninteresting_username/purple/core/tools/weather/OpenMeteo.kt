package io.github.first_uninteresting_username.purple.core.tools.weather

import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** A place to get weather for: from geocoding a name, or the phone's location. */
data class WeatherPlace(val label: String, val latitude: Double, val longitude: Double)

/** Units by the device locale: imperial only where it's the everyday system (US, Liberia, Myanmar). */
enum class WeatherUnits(val temperature: String, val wind: String, val precipitation: String, val tempLabel: String, val windLabel: String, val precipLabel: String) {
    Metric("celsius", "kmh", "mm", "°C", "km/h", "mm"),
    Imperial("fahrenheit", "mph", "inch", "°F", "mph", "in");

    companion object {
        fun forLocale(locale: Locale) = if (locale.country.uppercase() in setOf("US", "LR", "MM")) Imperial else Metric
    }
}

class WeatherException(message: String) : Exception(message)

/**
 * Open-Meteo (PLAN.md "Weather"): no key, plain HTTPS GETs. Forecast from `api.open-meteo.com`,
 * place names from `geocoding-api.open-meteo.com`. Only coordinates or the spoken place name leave
 * the phone.
 */
class OpenMeteoClient(
    private val http: OkHttpClient,
    private val forecastBase: HttpUrl = "https://api.open-meteo.com/".toHttpUrl(),
    private val geocodingBase: HttpUrl = "https://geocoding-api.open-meteo.com/".toHttpUrl(),
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** First match for [name] ("Kraków", "Springfield, Illinois"); null if none. */
    suspend fun geocode(name: String, language: String): WeatherPlace? {
        val url = geocodingBase.newBuilder().addPathSegments("v1/search")
            .addQueryParameter("name", name).addQueryParameter("count", "1").addQueryParameter("language", language)
            .build()
        val r = (get(url)["results"] as? JsonArray)?.firstOrNull()?.jsonObject ?: return null
        val lat = r.num("latitude") ?: return null
        val lon = r.num("longitude") ?: return null
        val label = listOfNotNull(r.str("name"), r.str("admin1")?.takeIf { it != r.str("name") }, r.str("country"))
            .filter { it.isNotBlank() }.joinToString(", ")
        return WeatherPlace(label.ifEmpty { name }, lat, lon)
    }

    suspend fun forecast(place: WeatherPlace, units: WeatherUnits, days: Int, hours: Int): JsonObject {
        val url = forecastBase.newBuilder().addPathSegments("v1/forecast")
            .addQueryParameter("latitude", place.latitude.toString())
            .addQueryParameter("longitude", place.longitude.toString())
            .addQueryParameter("current", CURRENT)
            .addQueryParameter("hourly", HOURLY)
            .addQueryParameter("daily", DAILY)
            .addQueryParameter("timezone", "auto")
            .addQueryParameter("forecast_days", days.toString())
            .addQueryParameter("forecast_hours", hours.toString())
            .addQueryParameter("temperature_unit", units.temperature)
            .addQueryParameter("wind_speed_unit", units.wind)
            .addQueryParameter("precipitation_unit", units.precipitation)
            .build()
        return get(url)
    }

    private suspend fun get(url: HttpUrl): JsonObject = runInterruptible(Dispatchers.IO) {
        val body = try {
            http.newCall(Request.Builder().url(url).header("Accept", "application/json").build()).execute().use { it.body.string() }
        } catch (e: IOException) {
            throw WeatherException("The weather service couldn't be reached (${e.message ?: "network error"}).")
        }
        val o = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: throw WeatherException("The weather service sent an unreadable reply.")
        if ((o["error"] as? JsonPrimitive)?.booleanOrNull == true) throw WeatherException("Weather service error: ${o.str("reason") ?: "unknown"}")
        o
    }

    companion object {
        const val CURRENT = "temperature_2m,apparent_temperature,relative_humidity_2m,precipitation,weather_code,wind_speed_10m,is_day"
        const val HOURLY = "temperature_2m,precipitation_probability,weather_code,wind_speed_10m"
        const val DAILY = "weather_code,temperature_2m_max,temperature_2m_min,precipitation_sum,precipitation_probability_max,sunrise,sunset"
    }
}

internal fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.num(key: String) = (this[key] as? JsonPrimitive)?.content?.toDoubleOrNull()

/** WMO weather interpretation codes as Open-Meteo documents them. */
object WeatherCodes {
    fun describe(code: Int): String = when (code) {
        0 -> "clear sky"
        1 -> "mainly clear"
        2 -> "partly cloudy"
        3 -> "overcast"
        45, 48 -> "fog"
        51 -> "light drizzle"
        53 -> "drizzle"
        55 -> "heavy drizzle"
        56, 57 -> "freezing drizzle"
        61 -> "light rain"
        63 -> "rain"
        65 -> "heavy rain"
        66, 67 -> "freezing rain"
        71 -> "light snow"
        73 -> "snow"
        75 -> "heavy snow"
        77 -> "snow grains"
        80 -> "light rain showers"
        81 -> "rain showers"
        82 -> "violent rain showers"
        85 -> "light snow showers"
        86 -> "heavy snow showers"
        95 -> "thunderstorm"
        96, 99 -> "thunderstorm with hail"
        else -> "unknown"
    }
}
