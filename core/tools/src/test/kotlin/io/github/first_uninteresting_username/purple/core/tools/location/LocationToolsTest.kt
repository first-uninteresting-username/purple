package io.github.first_uninteresting_username.purple.core.tools.location

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class LocationToolsTest {
    private val server = MockWebServer()
    private var now = 1_000_000_000L
    private val waits = mutableListOf<Long>()
    private var reading: LocationReading = LocationReading.Unavailable("unset")
    private lateinit var nominatim: NominatimClient
    private lateinit var tools: LocationTools

    @Before fun setUp() {
        server.start()
        nominatim = NominatimClient(
            OkHttpClient(), userAgent = "Purple/1.0 (Android assistant)", base = server.url("/"),
            clock = { now }, sleep = { ms -> waits += ms; now += ms },
        )
        tools = LocationTools(source = { reading }, places = nominatim, clock = { now }, locale = { Locale.forLanguageTag("pl-PL") })
    }

    @After fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private val street = """{"display_name":"12, Floriańska, Stare Miasto, Kraków, małopolskie, 31-019, Polska",
        "address":{"house_number":"12","road":"Floriańska","quarter":"Stare Miasto","city":"Kraków","state":"województwo małopolskie","postcode":"31-019","country":"Polska","country_code":"pl"}}"""
    private val city = """{"display_name":"Kraków, małopolskie, Polska","address":{"city":"Kraków","state":"województwo małopolskie","country":"Polska","country_code":"pl"}}"""

    private fun JsonObject.s(k: String) = this[k]?.jsonPrimitive?.content

    @Test fun `allowed on the lock screen by default and needs no confirmation`() {
        assertThat(tools.getLocation.spec.name).isEqualTo("get_location")
        assertThat(tools.getLocation.spec.lockScreenAllowed).isTrue()
        assertThat(tools.getLocation.spec.sideEffect.needsConfirmation).isFalse()
    }

    @Test fun `a precise fix gives coordinates, accuracy, age and the street address`() = runTest {
        reading = LocationReading.Found(LocationFix(50.0617123, 19.9393456, accuracyMeters = 8.4, timeMillis = now - 20_000, precise = true))
        server.enqueue(json(street))
        val r = (tools.getLocation.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value

        assertThat(r.s("latitude")).isEqualTo("50.06171")
        assertThat(r.s("longitude")).isEqualTo("19.93935")
        assertThat(r.s("precision")).isEqualTo("precise")
        assertThat(r.s("accuracy")).isEqualTo("about 8 m")
        assertThat(r.s("age")).isEqualTo("just now")
        assertThat(r.s("place")).isEqualTo("Floriańska 12, Stare Miasto, Kraków, Polska")

        val req = server.takeRequest()
        assertThat(req.url.encodedPath).isEqualTo("/reverse")
        assertThat(req.url.queryParameter("format")).isEqualTo("jsonv2")
        assertThat(req.url.queryParameter("zoom")).isEqualTo("18")
        assertThat(req.url.queryParameter("accept-language")).isEqualTo("pl")
        assertThat(req.headers["User-Agent"]).isEqualTo("Purple/1.0 (Android assistant)")
    }

    @Test fun `an approximate fix is rounded and named only down to the town`() = runTest {
        reading = LocationReading.Found(LocationFix(50.0617123, 19.9393456, accuracyMeters = 2000.0, timeMillis = now - 7 * 60_000, precise = false))
        server.enqueue(json(city))
        val r = (tools.getLocation.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value

        assertThat(r.s("latitude")).isEqualTo("50.06")
        assertThat(r.s("longitude")).isEqualTo("19.94")
        assertThat(r.s("precision")).isEqualTo("approximate")
        assertThat(r.s("accuracy")).isEqualTo("about 2 km")
        assertThat(r.s("age")).isEqualTo("7 minutes old")
        assertThat(r.s("place")).isEqualTo("Kraków, województwo małopolskie, Polska")
        assertThat(server.takeRequest().url.queryParameter("zoom")).isEqualTo("10")
    }

    @Test fun `no location is a clear error for the model`() = runTest {
        reading = LocationReading.Unavailable("Location is turned off on the phone.")
        val r = tools.getLocation.invoke(JsonObject(emptyMap()))
        assertThat(r).isEqualTo(ToolResult.Error("Location is turned off on the phone."))
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun `when the place name fails the coordinates still come back`() = runTest {
        reading = LocationReading.Found(LocationFix(50.06, 19.94, accuracyMeters = null, timeMillis = now - 3 * 3_600_000, precise = true))
        server.enqueue(json("""{"error":"Unable to geocode"}"""))
        val r = (tools.getLocation.invoke(JsonObject(emptyMap())) as ToolResult.Ok).value
        assertThat(r.s("latitude")).isEqualTo("50.06")
        assertThat(r.s("place")).isNull()
        assertThat(r.s("age")).isEqualTo("3 hours old")
        assertThat(r.s("accuracy")).isNull()
        assertThat(r.s("place_note")).contains("couldn't")
    }

    @Test fun `requests are at least a second apart and repeats come from the cache`() = runTest {
        reading = LocationReading.Found(LocationFix(50.0617, 19.9393, 8.0, now, true))
        server.enqueue(json(street))
        tools.getLocation.invoke(JsonObject(emptyMap()))
        tools.getLocation.invoke(JsonObject(emptyMap()))
        assertThat(server.requestCount).isEqualTo(1)

        reading = LocationReading.Found(LocationFix(50.07, 19.95, 8.0, now, true))
        server.enqueue(json(street))
        tools.getLocation.invoke(JsonObject(emptyMap()))
        assertThat(server.requestCount).isEqualTo(2)
        assertThat(waits.sum()).isAtLeast(1_000L)
    }

    @Test fun `locate gives weather a labelled place or the error`() = runTest {
        reading = LocationReading.Found(LocationFix(50.0617, 19.9393, 2000.0, now, false))
        server.enqueue(json(city))
        val place = tools.locate().getOrThrow()
        assertThat(place.label).isEqualTo("Kraków, województwo małopolskie, Polska")
        assertThat(place.latitude).isWithin(0.001).of(50.06)

        reading = LocationReading.Unavailable("Location permission was denied.")
        assertThat(tools.locate().exceptionOrNull()?.message).isEqualTo("Location permission was denied.")
    }
}
