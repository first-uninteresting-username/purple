package io.github.first_uninteresting_username.purple.core.tools.weather

import io.github.first_uninteresting_username.purple.core.tools.ResultScheduling
import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolPresentation
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `weather` (PLAN.md "Weather"): current conditions plus hourly and daily forecast from Open-Meteo,
 * for a named place or, without one, the phone's location ([locate]: the place, or why it isn't available).
 * Units follow the device locale. Works on the lock screen; nothing to confirm.
 */
class WeatherTools(
    private val client: OpenMeteoClient,
    private val locate: suspend () -> Result<WeatherPlace>,
    private val locale: () -> Locale = Locale::getDefault,
) {
    val weather: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "weather",
            description = "Current weather and forecast (hourly for the next hours, daily for the next days). " +
                "Leave out 'place' for where the user is now.",
            parameters = ToolSchema.obj(mapOf(
                "place" to ToolSchema.string("City or place name, optionally with region or country (\"Springfield, Illinois\"). Omit for the user's location."),
                "days" to ToolSchema.integer("Days of daily forecast, 1–16 (default 3)."),
                "hours" to ToolSchema.integer("Hours of hourly forecast from now, 1–48 (default 12)."),
            ), required = emptyList()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
            presentation = ToolPresentation.Search,
            scheduling = ResultScheduling.WhenIdle,
        )

        override suspend fun invoke(args: JsonObject): ToolResult = try {
            run(args)
        } catch (e: CancellationException) {
            throw e
        } catch (e: WeatherException) {
            ToolResult.Error(e.message ?: "Weather isn't available right now.")
        }
    }

    val all: List<Tool> = listOf(weather)

    private suspend fun run(args: JsonObject): ToolResult {
        val loc = locale()
        val units = WeatherUnits.forLocale(loc)
        val days = args.int("days")?.coerceIn(1, 16) ?: 3
        val hours = args.int("hours")?.coerceIn(1, 48) ?: 12
        val name = (args["place"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() }
        val place = if (name != null) {
            client.geocode(name, loc.language.ifEmpty { "en" }.lowercase()) ?: return ToolResult.Error("No place called “$name” was found.")
        } else {
            locate().getOrElse { e ->
                return ToolResult.Error("${e.message ?: "The user's location isn't available."} Ask which place they mean.")
            }
        }
        val f = client.forecast(place, units, days, hours)
        return ToolResult.Ok(summary(place, f, units))
    }

    private fun summary(place: WeatherPlace, f: JsonObject, u: WeatherUnits) = buildJsonObject {
        put("place", place.label)
        (f["timezone"] as? JsonPrimitive)?.content?.let { put("timezone", it) }
        (f["current"] as? JsonObject)?.let { c ->
            put("current", buildJsonObject {
                c.num("temperature_2m")?.let { put("temperature", fmt(it, u.tempLabel)) }
                c.num("apparent_temperature")?.let { put("feels_like", fmt(it, u.tempLabel)) }
                c.num("weather_code")?.let { put("conditions", WeatherCodes.describe(it.toInt())) }
                c.num("wind_speed_10m")?.let { put("wind", fmt(it, u.windLabel)) }
                c.num("relative_humidity_2m")?.let { put("humidity", "${n(it)}%") }
                c.num("precipitation")?.let { put("precipitation", fmt(it, u.precipLabel)) }
                c.num("is_day")?.let { put("daylight", it > 0) }
            })
        }
        (f["hourly"] as? JsonObject)?.let { h ->
            val times = h.list("time")
            put("hourly", buildJsonArray {
                times.forEachIndexed { i, t ->
                    add(buildJsonObject {
                        put("time", clock(t))
                        h.at("temperature_2m", i)?.let { put("temperature", fmt(it, u.tempLabel)) }
                        h.at("weather_code", i)?.let { put("conditions", WeatherCodes.describe(it.toInt())) }
                        h.at("precipitation_probability", i)?.let { put("precipitation_chance", "${n(it)}%") }
                        h.at("wind_speed_10m", i)?.let { put("wind", fmt(it, u.windLabel)) }
                    })
                }
            })
        }
        (f["daily"] as? JsonObject)?.let { d ->
            put("daily", buildJsonArray {
                d.list("time").forEachIndexed { i, t ->
                    add(buildJsonObject {
                        put("date", runCatching { LocalDate.parse(t).format(DAY) }.getOrDefault(t))
                        d.at("weather_code", i)?.let { put("conditions", WeatherCodes.describe(it.toInt())) }
                        d.at("temperature_2m_max", i)?.let { put("high", fmt(it, u.tempLabel)) }
                        d.at("temperature_2m_min", i)?.let { put("low", fmt(it, u.tempLabel)) }
                        d.at("precipitation_sum", i)?.let { put("precipitation", fmt(it, u.precipLabel)) }
                        d.at("precipitation_probability_max", i)?.let { put("precipitation_chance", "${n(it)}%") }
                        d.list("sunrise").getOrNull(i)?.let { put("sunrise", clock(it)) }
                        d.list("sunset").getOrNull(i)?.let { put("sunset", clock(it)) }
                    })
                }
            })
        }
    }

    private fun JsonObject.list(key: String): List<String> =
        (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }

    private fun JsonObject.at(key: String, i: Int): Double? =
        ((this[key] as? JsonArray)?.getOrNull(i) as? JsonPrimitive)?.content?.toDoubleOrNull()

    private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.content?.toDoubleOrNull()?.toInt()

    private fun clock(t: String) = runCatching { LocalDateTime.parse(t).format(CLOCK) }.getOrDefault(t)

    private companion object {
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.ENGLISH)
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

        /** 3.4 → "3.4", 4.0 → "4". */
        fun n(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else String.format(Locale.ROOT, "%.1f", v)
        fun fmt(v: Double, unit: String) = "${n(v)} $unit"
    }
}
