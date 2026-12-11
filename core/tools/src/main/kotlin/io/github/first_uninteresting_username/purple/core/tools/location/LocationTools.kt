package io.github.first_uninteresting_username.purple.core.tools.location

import io.github.first_uninteresting_username.purple.core.tools.SideEffect
import io.github.first_uninteresting_username.purple.core.tools.Tool
import io.github.first_uninteresting_username.purple.core.tools.ToolBehavior
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import io.github.first_uninteresting_username.purple.core.tools.ToolSchema
import io.github.first_uninteresting_username.purple.core.tools.ToolSpec
import io.github.first_uninteresting_username.purple.core.tools.weather.WeatherPlace
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * `get_location` (PLAN.md "Location"): where the phone is, as precise as the user's permission
 * choice (precise or approximate), with the fix's accuracy and age and a place name from [places].
 * Lock-screen use follows the user's setting (the app wraps the tool when it's off).
 */
class LocationTools(
    private val source: LocationSource,
    private val places: ReverseGeocoder,
    private val clock: () -> Long = System::currentTimeMillis,
    private val locale: () -> Locale = Locale::getDefault,
) {
    val getLocation: Tool = object : Tool {
        override val spec = ToolSpec(
            name = "get_location",
            description = "Where the user is now: coordinates, how accurate and how old the fix is, and the place name " +
                "(street address when location is precise, town when approximate). Use for \"where am I\", nearby " +
                "searches and directions; the weather tool finds the location itself.",
            parameters = ToolSchema.obj(emptyMap(), required = emptyList()),
            behavior = ToolBehavior.Blocking,
            sideEffect = SideEffect.None,
            lockScreenAllowed = true,
        )

        override suspend fun invoke(args: JsonObject): ToolResult = when (val r = source.current()) {
            is LocationReading.Unavailable -> ToolResult.Error(r.message)
            is LocationReading.Found -> ToolResult.Ok(describe(r.fix, placeName(r.fix)))
        }
    }

    val all: List<Tool> = listOf(getLocation)

    /** For the weather tool: the phone's location as a labelled place, or why there is none. */
    suspend fun locate(): Result<WeatherPlace> = when (val r = source.current()) {
        is LocationReading.Unavailable -> Result.failure(IllegalStateException(r.message))
        is LocationReading.Found -> {
            val f = r.fix
            Result.success(WeatherPlace(placeName(f) ?: "the user's location", round(f.latitude, f.precise), round(f.longitude, f.precise)))
        }
    }

    private suspend fun placeName(f: LocationFix): String? =
        places.name(f.latitude, f.longitude, detailed = f.precise, language = locale().language.ifEmpty { "en" }.lowercase())

    private fun describe(f: LocationFix, place: String?) = buildJsonObject {
        put("latitude", fmt(round(f.latitude, f.precise)))
        put("longitude", fmt(round(f.longitude, f.precise)))
        put("precision", if (f.precise) "precise" else "approximate")
        f.accuracyMeters?.let { put("accuracy", accuracy(it)) }
        put("age", age(clock() - f.timeMillis))
        if (place != null) put("place", place)
        else put("place_note", "The place name couldn't be looked up; give the coordinates or a rough description.")
    }

    private companion object {
        /** ~1 m for precise fixes; ~1 km for approximate ones (Android already blurs those). */
        fun round(v: Double, precise: Boolean): Double {
            val scale = if (precise) 100_000.0 else 100.0
            return (v * scale).roundToLong() / scale
        }

        fun fmt(v: Double): String = java.math.BigDecimal.valueOf(v).stripTrailingZeros().toPlainString()

        fun accuracy(m: Double): String = when {
            m < 1_000 -> "about ${m.roundToLong()} m"
            else -> "about ${fmt(Math.round(m / 100.0) / 10.0)} km"
        }

        fun age(ms: Long): String {
            val s = ms.coerceAtLeast(0) / 1_000
            return when {
                s < 60 -> "just now"
                s < 3_600 -> (s / 60).let { if (it == 1L) "1 minute old" else "$it minutes old" }
                s < 86_400 -> (s / 3_600).let { if (it == 1L) "1 hour old" else "$it hours old" }
                else -> (s / 86_400).let { if (it == 1L) "1 day old" else "$it days old" }
            }
        }
    }
}
