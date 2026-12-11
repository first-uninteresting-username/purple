package io.github.first_uninteresting_username.purple.core.tools.location

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** One position from the phone. [precise] = fine location granted; otherwise Android's approximate (fuzzed) fix. */
data class LocationFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Double?,
    /** Wall-clock time of the fix. */
    val timeMillis: Long,
    val precise: Boolean,
)

sealed interface LocationReading {
    data class Found(val fix: LocationFix) : LocationReading
    /** Permission denied, location off, no provider, no fix: said to the model as is. */
    data class Unavailable(val message: String) : LocationReading
}

/** The phone's location (Android LocationManager in the app; no Google Play services). */
fun interface LocationSource {
    suspend fun current(): LocationReading
}

/** Coordinates → a readable place name. */
fun interface ReverseGeocoder {
    /** [detailed] = street level, otherwise town level; null when nothing was found or the service failed. */
    suspend fun name(latitude: Double, longitude: Double, detailed: Boolean, language: String): String?
}

/**
 * Public Nominatim (OpenStreetMap; PLAN.md "Location"). Usage policy: at most one request a second
 * and a User-Agent naming the app; answers are cached, so asking again in the same spot costs no
 * request. Only the coordinates and the language leave the phone.
 */
class NominatimClient(
    private val http: OkHttpClient,
    private val userAgent: String,
    private val base: HttpUrl = "https://nominatim.openstreetmap.org/".toHttpUrl(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) : ReverseGeocoder {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private var lastRequestAt: Long? = null
    private val cache = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 32
    }

    override suspend fun name(latitude: Double, longitude: Double, detailed: Boolean, language: String): String? = mutex.withLock {
        // ~10 m cells for street names, ~1 km for towns.
        val key = if (detailed) "%.4f,%.4f,d,%s".format(java.util.Locale.ROOT, latitude, longitude, language)
        else "%.2f,%.2f,t,%s".format(java.util.Locale.ROOT, latitude, longitude, language)
        cache[key]?.let { return it }
        lastRequestAt?.let { last -> (MIN_INTERVAL_MS - (clock() - last)).takeIf { it > 0 }?.let { sleep(it) } }
        lastRequestAt = clock()
        val url = base.newBuilder().addPathSegment("reverse")
            .addQueryParameter("format", "jsonv2")
            .addQueryParameter("lat", latitude.toString())
            .addQueryParameter("lon", longitude.toString())
            .addQueryParameter("zoom", if (detailed) "18" else "10")
            .addQueryParameter("addressdetails", "1")
            .addQueryParameter("accept-language", language)
            .build()
        val body = fetch(url) ?: return null
        val label = label(body, detailed) ?: return null
        cache[key] = label
        label
    }

    private suspend fun fetch(url: HttpUrl): JsonObject? = runInterruptible(Dispatchers.IO) {
        try {
            http.newCall(Request.Builder().url(url).header("User-Agent", userAgent).header("Accept", "application/json").build())
                .execute().use { r -> if (r.isSuccessful) runCatching { json.parseToJsonElement(r.body.string()).jsonObject }.getOrNull() else null }
        } catch (_: IOException) {
            null
        }
    }

    private fun label(o: JsonObject, detailed: Boolean): String? {
        if (o["error"] != null) return null
        val a = (o["address"] as? JsonObject) ?: return (o["display_name"] as? JsonPrimitive)?.content
        fun f(vararg keys: String) = keys.firstNotNullOfOrNull { k -> (a[k] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } }
        val town = f("city", "town", "village", "municipality", "hamlet")
        val parts = if (detailed) listOf(
            f("road", "pedestrian", "footway", "square")?.let { r -> f("house_number")?.let { "$r $it" } ?: r },
            f("quarter", "suburb", "neighbourhood", "city_district"),
            town,
            f("country"),
        ) else listOf(town, f("state", "county"), f("country"))
        return parts.filterNotNull().distinct().joinToString(", ").ifEmpty { (o["display_name"] as? JsonPrimitive)?.content }
    }

    private companion object {
        const val MIN_INTERVAL_MS = 1_000L
    }
}
