package io.github.first_uninteresting_username.purple.core.tools.weather

import com.google.common.truth.Truth.assertThat
import io.github.first_uninteresting_username.purple.core.tools.ToolResult
import java.util.Locale
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import org.junit.Test

class WeatherToolsTest {
    private val server = MockWebServer()
    private var located: WeatherPlace? = null
    private var locale: Locale = Locale.forLanguageTag("pl-PL")
    private lateinit var tools: WeatherTools

    @Before fun setUp() {
        server.start()
        val client = OpenMeteoClient(OkHttpClient(), forecastBase = server.url("/forecast/"), geocodingBase = server.url("/geo/"))
        tools = WeatherTools(client, locate = { located?.let { Result.success(it) } ?: Result.failure(IllegalStateException("Location is turned off on the phone.")) }, locale = { locale })
    }

    @After fun tearDown() = server.close()

    private fun json(body: String, code: Int = 200) =
        MockResponse.Builder().code(code).addHeader("Content-Type", "application/json").body(body).build()

    private fun args(vararg kv: Pair<String, Any>) = JsonObject(kv.associate { (k, v) -> k to (if (v is Number) JsonPrimitive(v) else JsonPrimitive(v.toString())) })

    private val krakow = """{"results":[{"name":"Kraków","latitude":50.06,"longitude":19.94,"country":"Poland","admin1":"Lesser Poland","timezone":"Europe/Warsaw"}]}"""
    private val forecast = """{
      "timezone":"Europe/Warsaw",
      "current_units":{"temperature_2m":"°C","wind_speed_10m":"km/h","precipitation":"mm"},
      "current":{"time":"2026-12-10T14:00","temperature_2m":3.4,"apparent_temperature":0.1,"relative_humidity_2m":87,"precipitation":0.2,"weather_code":61,"wind_speed_10m":14.2,"is_day":1},
      "hourly":{"time":["2026-12-10T14:00","2026-12-10T15:00","2026-12-10T16:00"],"temperature_2m":[3.4,3.1,2.5],"precipitation_probability":[80,60,20],"weather_code":[61,3,2],"wind_speed_10m":[14.2,12.0,9.5]},
      "daily":{"time":["2026-12-10","2026-12-11"],"weather_code":[61,0],"temperature_2m_max":[4.0,2.0],"temperature_2m_min":[-1.0,-4.5],"precipitation_sum":[3.1,0.0],"precipitation_probability_max":[85,5],"sunrise":["2026-12-10T07:32","2026-12-11T07:33"],"sunset":["2026-12-10T15:24","2026-12-11T15:24"]}
    }"""

    @Test fun `works on the lock screen without asking`() {
        assertThat(tools.weather.spec.lockScreenAllowed).isTrue()
        assertThat(tools.weather.spec.sideEffect.needsConfirmation).isFalse()
    }

    @Test fun `a named place is geocoded, then forecast in metric for a Polish locale`() = runTest {
        server.enqueue(json(krakow))
        server.enqueue(json(forecast))
        val r = tools.weather.invoke(args("place" to "Kraków", "days" to 2, "hours" to 3)) as ToolResult.Ok

        val geo = server.takeRequest().url
        assertThat(geo.encodedPath).isEqualTo("/geo/v1/search")
        assertThat(geo.queryParameter("name")).isEqualTo("Kraków")
        assertThat(geo.queryParameter("count")).isEqualTo("1")
        assertThat(geo.queryParameter("language")).isEqualTo("pl")
        val fc = server.takeRequest().url
        assertThat(fc.encodedPath).isEqualTo("/forecast/v1/forecast")
        assertThat(fc.queryParameter("latitude")).isEqualTo("50.06")
        assertThat(fc.queryParameter("longitude")).isEqualTo("19.94")
        assertThat(fc.queryParameter("timezone")).isEqualTo("auto")
        assertThat(fc.queryParameter("forecast_days")).isEqualTo("2")
        assertThat(fc.queryParameter("forecast_hours")).isEqualTo("3")
        assertThat(fc.queryParameter("temperature_unit")).isEqualTo("celsius")
        assertThat(fc.queryParameter("wind_speed_unit")).isEqualTo("kmh")
        assertThat(fc.queryParameter("precipitation_unit")).isEqualTo("mm")
        assertThat(fc.queryParameter("current")).contains("weather_code")
        assertThat(fc.queryParameter("daily")).contains("temperature_2m_max")

        val v = r.value
        assertThat(v["place"]!!.jsonPrimitive.content).isEqualTo("Kraków, Lesser Poland, Poland")
        val now = v["current"]!!.jsonObject
        assertThat(now["temperature"]!!.jsonPrimitive.content).isEqualTo("3.4 °C")
        assertThat(now["feels_like"]!!.jsonPrimitive.content).isEqualTo("0.1 °C")
        assertThat(now["conditions"]!!.jsonPrimitive.content).isEqualTo("light rain")
        assertThat(now["wind"]!!.jsonPrimitive.content).isEqualTo("14.2 km/h")
        val hourly = v["hourly"]!!.jsonArray
        assertThat(hourly).hasSize(3)
        assertThat(hourly[1].jsonObject["time"]!!.jsonPrimitive.content).isEqualTo("15:00")
        assertThat(hourly[1].jsonObject["conditions"]!!.jsonPrimitive.content).isEqualTo("overcast")
        assertThat(hourly[1].jsonObject["precipitation_chance"]!!.jsonPrimitive.content).isEqualTo("60%")
        val daily = v["daily"]!!.jsonArray
        assertThat(daily[1].jsonObject["date"]!!.jsonPrimitive.content).isEqualTo("Friday 11 December")
        assertThat(daily[1].jsonObject["low"]!!.jsonPrimitive.content).isEqualTo("-4.5 °C")
        assertThat(daily[1].jsonObject["conditions"]!!.jsonPrimitive.content).isEqualTo("clear sky")
        assertThat(daily[0].jsonObject["sunset"]!!.jsonPrimitive.content).isEqualTo("15:24")
    }

    @Test fun `US locale asks for imperial units`() = runTest {
        locale = Locale.US
        server.enqueue(json(krakow))
        server.enqueue(json(forecast))
        tools.weather.invoke(args("place" to "Kraków"))
        assertThat(server.takeRequest().url.queryParameter("language")).isEqualTo("en")
        val fc = server.takeRequest().url
        assertThat(fc.queryParameter("temperature_unit")).isEqualTo("fahrenheit")
        assertThat(fc.queryParameter("wind_speed_unit")).isEqualTo("mph")
        assertThat(fc.queryParameter("precipitation_unit")).isEqualTo("inch")
        assertThat(fc.queryParameter("forecast_days")).isEqualTo("3")
        assertThat(fc.queryParameter("forecast_hours")).isEqualTo("12")
    }

    @Test fun `no place uses the phone's location`() = runTest {
        located = WeatherPlace("Nowa Huta, Kraków", 50.07, 20.04)
        server.enqueue(json(forecast))
        val r = tools.weather.invoke(args()) as ToolResult.Ok
        val fc = server.takeRequest().url
        assertThat(fc.encodedPath).isEqualTo("/forecast/v1/forecast")
        assertThat(fc.queryParameter("latitude")).isEqualTo("50.07")
        assertThat(r.value["place"]!!.jsonPrimitive.content).isEqualTo("Nowa Huta, Kraków")
    }

    @Test fun `no place and no location is a clear error`() = runTest {
        val r = tools.weather.invoke(args()) as ToolResult.Error
        assertThat(r.message).isEqualTo("Location is turned off on the phone. Ask which place they mean.")
        assertThat(server.requestCount).isEqualTo(0)
    }

    @Test fun `unknown places and server errors are tool errors`() = runTest {
        server.enqueue(json("""{"generationtime_ms":0.1}"""))
        assertThat((tools.weather.invoke(args("place" to "Atlantis")) as ToolResult.Error).message).contains("Atlantis")
        server.enqueue(json(krakow))
        server.enqueue(json("""{"error":true,"reason":"Parameter forecast_days must be between 0 and 16"}""", code = 400))
        assertThat((tools.weather.invoke(args("place" to "Kraków")) as ToolResult.Error).message).contains("forecast_days")
    }

    @Test fun `days and hours are clamped`() = runTest {
        server.enqueue(json(krakow))
        server.enqueue(json(forecast))
        tools.weather.invoke(args("place" to "Kraków", "days" to 40, "hours" to 500))
        server.takeRequest()
        val fc = server.takeRequest().url
        assertThat(fc.queryParameter("forecast_days")).isEqualTo("16")
        assertThat(fc.queryParameter("forecast_hours")).isEqualTo("48")
    }

    @Test fun `weather codes read as words`() {
        assertThat(WeatherCodes.describe(0)).isEqualTo("clear sky")
        assertThat(WeatherCodes.describe(95)).isEqualTo("thunderstorm")
        assertThat(WeatherCodes.describe(75)).isEqualTo("heavy snow")
        assertThat(WeatherCodes.describe(12345)).isEqualTo("unknown")
    }
}
