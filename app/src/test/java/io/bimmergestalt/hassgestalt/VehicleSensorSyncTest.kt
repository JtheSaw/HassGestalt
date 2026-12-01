package io.bimmergestalt.hassgestalt

import android.content.SharedPreferences
import com.nhaarman.mockito_kotlin.*
import io.bimmergestalt.hassgestalt.hass.*
import io.bimmergestalt.hassgestalt.hass.VehicleSensor.*
import io.bimmergestalt.idriveconnectkit.CDSProperty.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VehicleSensorSyncTest {
	@Test
	fun readsOnlyValidOdometerValues() {
		fun read(data: Map<String, Any>?): Any? = VehicleTelemetry().run {
			update(DRIVING_ODOMETER, data, 0)
			snapshot(0).sensors[ODOMETER]
		}
		assertEquals(12345.5, read(mapOf("odometer" to 12345.5)))
		assertEquals(0.0, read(mapOf("odometer" to "0")))
		assertNull(read(null))
		assertNull(read(mapOf("tripDistance" to 13)))
		for (invalid in listOf(-1, "unknown", "NaN", "Infinity")) {
			assertNull(read(mapOf("odometer" to invalid)))
		}
	}

	@Test
	fun registersDeviceOnceAndPublishesSubsequentReadingsToItsWebhook() {
		val values = mutableMapOf<String, String>()
		val editor = mock<SharedPreferences.Editor>()
		whenever(editor.putString(any(), any())).thenAnswer {
			values[it.getArgument(0)] = it.getArgument(1)
			editor
		}
		val prefs = mock<SharedPreferences> {
			on { getString(any(), isNull()) } doAnswer { values[it.getArgument<String>(0)] }
			on { edit() } doReturn editor
		}
		MockWebServer().use { server ->
			server.enqueue(MockResponse().setResponseCode(201).setBody("""{"webhook_id":"car-hook"}"""))
			server.enqueue(MockResponse().setResponseCode(201).setBody("""{"success":true}"""))
			server.enqueue(MockResponse().setBody("""{"odometer":{"success":true}}"""))
			val session = VehiclePublisher.Session(server.url("/").toString(), "login")
			VehiclePublisher(prefs, session).publish(VehicleSnapshot(mapOf(ODOMETER to 12345.0)), "test-token")
			val publisher = VehiclePublisher(prefs, session)
			val snapshot = VehicleSnapshot(mapOf(ODOMETER to 12346.0))
			publisher.publish(snapshot, "test-token")
			publisher.publish(snapshot, "test-token")
			assertEquals(3, server.requestCount)
			val requests = List(3) { server.takeRequest() }
			assertEquals(listOf("/api/mobile_app/registrations", "/api/webhook/car-hook", "/api/webhook/car-hook"), requests.map { it.path })
			assertEquals(listOf("Bearer test-token", null, null), requests.map { it.getHeader("Authorization") })
			val bodies = requests.map { JSONObject(it.body.readUtf8()) }
			assertEquals("register_sensor", bodies[1].getString("type"))
			assertEquals("update_sensor_states", bodies[2].getString("type"))
			val registration = bodies[1].getJSONObject("data")
			assertEquals("distance", registration.getString("device_class"))
			assertEquals("total", registration.getString("state_class"))
			assertEquals("km", registration.getString("unit_of_measurement"))
			assertEquals(12345.0, registration.getDouble("state"), 0.0)
			val update = bodies[2].getJSONArray("data").getJSONObject(0)
			assertEquals(registration.getString("unique_id"), update.getString("unique_id"))
			assertEquals(12346.0, update.getDouble("state"), 0.0)
		}
	}

	@Test
	fun convertsBoardComputerUnitsAndIgnoresMissingProperties() {
		val data = VehicleTelemetry()
		data.update(DRIVING_AVERAGECONSUMPTION, mapOf("unit" to 3, "averageConsumption1" to 25, "averageConsumption2" to 4093), 0)
		data.update(DRIVING_AVERAGESPEED, mapOf("unit" to 2, "averageSpeed1" to 50), 0)
		data.update(ENGINE_TEMPERATURE, mapOf("engine" to 92, "oil" to 255), 0)
		data.update(SENSORS_BATTERY, mapOf("battery" to 255), 0)
		data.update(SENSORS_SOCBATTERYHYBRID, mapOf("SOCBatteryHybrid" to 0), 0)
		with(data.snapshot(0).sensors) {
			assertEquals(9.41, get(TRIP_CONSUMPTION_1))
			assertEquals(80.47, get(AVERAGE_SPEED_1))
			assertEquals(92.0, get(ENGINE_TEMP))
			assertEquals(0.0, get(TRACTION_BATTERY))
			assertNull(get(BATTERY_12V))
			assertNull(get(TRIP_CONSUMPTION_2))
			assertNull(get(OIL_TEMP))
		}
	}

	@Test
	fun tracksConnectedTripAndSeparatesHybridRanges() {
		val data = VehicleTelemetry()
		data.update(DRIVING_ODOMETER, mapOf("odometer" to 1000), 0)
		data.update(DRIVING_ODOMETER, mapOf("odometer" to 1012), 120_000)
		data.update(SENSORS_FUEL, mapOf("tanklevel" to 30, "range" to 450), 120_000)
		data.update(DRIVING_DISPLAYRANGEELECTRICVEHICLE, mapOf("displayRangeElectricVehicle" to 45), 120_000)
		with(data.snapshot(120_000).sensors) {
			assertEquals(12.0, get(TRIP_DISTANCE))
			assertEquals(2L, get(TRIP_DURATION))
			assertEquals(405.0, get(FUEL_RANGE))
			assertEquals(450.0, get(TOTAL_RANGE))
			assertEquals(30.0, get(FUEL_LEVEL))
		}
	}

	@Test
	fun estimatesCounterRateAcrossRolloverAndDropsStaleReadings() {
		val data = VehicleTelemetry()
		data.update(DRIVING_ODOMETER, mapOf("odometer" to 1000), 0)
		data.update(DRIVING_SPEEDACTUAL, mapOf("speedActual" to 50), 0)
		data.update(ENGINE_CONSUMPTION, mapOf("consumption" to 65530), 0)
		data.update(ENGINE_CONSUMPTION, mapOf("consumption" to 994), 1000)
		data.update(DRIVING_ODOMETER, mapOf("odometer" to 1001), 1000)
		assertEquals(0.1, data.snapshot(1000).sensors[TRIP_CONSUMPTION])
		assertEquals(3.6, data.snapshot(1000).sensors[FUEL_RATE])
		assertEquals(7.2, data.snapshot(1000).sensors[CURRENT_CONSUMPTION])
		data.update(DRIVING_SPEEDACTUAL, mapOf("speedActual" to 0), 2000)
		assertEquals("unavailable", data.snapshot(2000).sensors[CURRENT_CONSUMPTION])
		assertEquals("unavailable", data.snapshot(7000).sensors[FUEL_RATE])
		data.update(ENGINE_CONSUMPTION, mapOf("consumption" to 1994), 8000)
		data.update(ENGINE_CONSUMPTION, mapOf("consumption" to 2994), 9000)
		assertEquals("unavailable", data.snapshot(9000).sensors[TRIP_CONSUMPTION])
	}

	@Test
	fun refuellingStartsANewCalibrationWindow() {
		val data = VehicleTelemetry()
		data.update(ENGINE_CONSUMPTION, mapOf("consumption" to 0), 0)
		data.update(SENSORS_FUEL, mapOf("tanklevel" to 40), 0)
		for (second in 1..3000) {
			val now = second * 1000L
			data.update(ENGINE_CONSUMPTION, mapOf("consumption" to (second * 1000 % 65536)), now)
			if (second == 500) data.update(SENSORS_FUEL, mapOf("tanklevel" to 50), now)
		}
		data.update(SENSORS_FUEL, mapOf("tanklevel" to 45), 3_000_000)
		assertEquals(7.2, data.snapshot(3_000_000).sensors[FUEL_RATE])
	}

	@Test
	fun sendsVehiclePositionAndRegistersNewSensorsAlongsideExistingOnes() {
		val data = VehicleTelemetry()
		data.update(NAVIGATION_GPSPOSITION, mapOf("latitude" to -596.52, "longitude" to 0), 0)
		assertNull(data.snapshot(0).position)
		data.update(NAVIGATION_GPSPOSITION, mapOf("latitude" to 51.2, "longitude" to 7.3), 0)
		val prefs = mock<SharedPreferences> { on { getString("login", null) } doReturn "car-hook" }
		MockWebServer().use { server ->
			server.enqueue(MockResponse().setBody("{}"))
			server.enqueue(MockResponse().setBody("""{"odometer":{"success":true},"speed":{"success":false,"error":{"code":"not_registered"}}}"""))
			server.enqueue(MockResponse().setResponseCode(201).setBody("""{"success":true}"""))
			val publisher = VehiclePublisher(prefs, VehiclePublisher.Session(server.url("/").toString(), "login"))
			val snapshot = VehicleSnapshot(mapOf(ODOMETER to 12346, SPEED to 75), data.snapshot(0).position)
			publisher.publish(snapshot, "token")
			publisher.publish(snapshot, "token")
			assertEquals(3, server.requestCount)
			val location = JSONObject(server.takeRequest().body.readUtf8())
			assertEquals("update_location", location.getString("type"))
			assertEquals("[51.2,7.3]", location.getJSONObject("data").getJSONArray("gps").toString())
			assertEquals(2, JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("data").length())
			val registration = JSONObject(server.takeRequest().body.readUtf8()).getJSONObject("data")
			assertEquals("speed", registration.getString("unique_id"))
			assertEquals("km/h", registration.getString("unit_of_measurement"))
		}
	}
}
