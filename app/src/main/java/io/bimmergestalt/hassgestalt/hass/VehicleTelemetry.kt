package io.bimmergestalt.hassgestalt.hass

import io.bimmergestalt.idriveconnectkit.CDSProperty
import io.bimmergestalt.idriveconnectkit.CDSProperty.*
import kotlin.math.round

internal enum class VehicleSensor(
	val title: String, val unit: String?, val deviceClass: String?, val icon: String
) {
	ODOMETER("Kilometerstand", "km", "distance", "counter"),
	FUEL_LEVEL("Tankinhalt", "L", "volume_storage", "gas-station"),
	FUEL_RANGE("Tankreichweite", "km", "distance", "gas-station"),
	TOTAL_RANGE("Gesamtreichweite", "km", "distance", "map-marker-distance"),
	ELECTRIC_RANGE("Elektrische Reichweite", "km", "distance", "ev-station"),
	BATTERY_12V("Batterieladung 12 V", "%", "battery", "car-battery"),
	TRACTION_BATTERY("Ladestand Antriebsbatterie", "%", "battery", "battery-charging"),
	ENGINE_TEMP("Motortemperatur", "°C", "temperature", "thermometer"),
	OIL_TEMP("Öltemperatur", "°C", "temperature", "oil-temperature"),
	OUTSIDE_TEMP("Außentemperatur", "°C", "temperature", "thermometer"),
	RPM("Motordrehzahl", "rpm", null, "engine"),
	SPEED("Geschwindigkeit", "km/h", "speed", "speedometer"),
	TRIP_DISTANCE("Strecke seit Verbindung", "km", "distance", "map-marker-distance"),
	TRIP_DURATION("Dauer seit Verbindung", "min", "duration", "timer-outline"),
	TRIP_CONSUMPTION("Verbrauch seit Verbindung (geschätzt)", "L/100 km", null, "gas-station"),
	AVERAGE_SPEED_1("Durchschnittsgeschwindigkeit 1", "km/h", "speed", "speedometer"),
	AVERAGE_SPEED_2("Durchschnittsgeschwindigkeit 2", "km/h", "speed", "speedometer"),
	TRIP_CONSUMPTION_1("Bordcomputer-Verbrauch 1", "L/100 km", null, "gas-station"),
	TRIP_CONSUMPTION_2("Bordcomputer-Verbrauch 2", "L/100 km", null, "gas-station"),
	FUEL_RATE("Momentanverbrauch pro Stunde (geschätzt)", "L/h", "volume_flow_rate", "gas-station"),
	CURRENT_CONSUMPTION("Momentanverbrauch (geschätzt)", "L/100 km", null, "gas-station"),
	CITY("Standort (Ort)", null, null, "map-marker")
}

internal data class CarPosition(val latitude: Double, val longitude: Double)
internal data class VehicleSnapshot(val sensors: Map<VehicleSensor, Any>, val position: CarPosition? = null)

internal val vehicleProperties = listOf(
	DRIVING_ODOMETER, SENSORS_FUEL, DRIVING_DISPLAYRANGEELECTRICVEHICLE,
	SENSORS_BATTERY, SENSORS_SOCBATTERYHYBRID, ENGINE_TEMPERATURE, SENSORS_TEMPERATUREEXTERIOR,
	ENGINE_INFO, ENGINE_RPMSPEED, DRIVING_SPEEDACTUAL, DRIVING_AVERAGESPEED, DRIVING_AVERAGECONSUMPTION,
	ENGINE_CONSUMPTION, NAVIGATION_GPSPOSITION, NAVIGATION_CURRENTPOSITIONDETAILEDINFO
)

internal fun CDSProperty.requiresPersonalData() =
	this == NAVIGATION_GPSPOSITION || this == NAVIGATION_CURRENTPOSITIONDETAILEDINFO

internal class VehicleTelemetry {
	private val readings = mutableMapOf<VehicleSensor, Any>()
	private val fuelCounter = FuelCounter()
	private var position: CarPosition? = null
	private var startOdometer: Double? = null
	private var startTime = 0L
	private var hasCombustionEngine: Boolean? = null
	private var fuelCounterAtTripStart: Boolean? = null

	private fun set(sensor: VehicleSensor, value: Any?) {
		if (value != null || sensor in readings) readings[sensor] = value ?: "unavailable"
	}

	fun update(property: CDSProperty, fields: Map<String, Any>?, now: Long) {
		if (fields == null) return
		fun number(key: String, min: Double, max: Double): Double? =
			fields[key]?.toString()?.toDoubleOrNull()?.takeIf { it in min..max }

		when (property) {
			DRIVING_ODOMETER -> {
				val km = number("odometer", 0.0, 9_999_999.0)
				set(VehicleSensor.ODOMETER, km)
				if (km != null) {
					val start = startOdometer
					if (start == null || km < start) {
						startOdometer = km
						startTime = now
					}
					set(VehicleSensor.TRIP_DISTANCE, km - startOdometer!!)
				}
			}
			SENSORS_FUEL -> {
				val litres = number("tanklevel", 0.0, 250.0)
				set(VehicleSensor.FUEL_LEVEL, litres)
				set(VehicleSensor.TOTAL_RANGE, number("range", 0.0, 4092.0))
				if (litres != null) fuelCounter.tankLevel(litres)
			}
			DRIVING_DISPLAYRANGEELECTRICVEHICLE -> set(VehicleSensor.ELECTRIC_RANGE, number("displayRangeElectricVehicle", 0.0, 4092.0))
			SENSORS_BATTERY -> set(VehicleSensor.BATTERY_12V, number("battery", 0.0, 100.0))
			SENSORS_SOCBATTERYHYBRID -> set(VehicleSensor.TRACTION_BATTERY, number("SOCBatteryHybrid", 0.0, 100.0))
			ENGINE_TEMPERATURE -> {
				set(VehicleSensor.ENGINE_TEMP, number("engine", -60.0, 220.0))
				set(VehicleSensor.OIL_TEMP, number("oil", -60.0, 220.0))
			}
			SENSORS_TEMPERATUREEXTERIOR -> set(VehicleSensor.OUTSIDE_TEMP, number("temperatureExterior", -80.0, 85.0))
			ENGINE_RPMSPEED -> set(VehicleSensor.RPM, number("RPMSpeed", 0.0, 15_000.0))
			DRIVING_SPEEDACTUAL -> set(VehicleSensor.SPEED, number("speedActual", 0.0, 450.0))
			DRIVING_AVERAGESPEED -> {
				val factor = when (number("unit", 1.0, 2.0)) {
					1.0 -> 1.0
					2.0 -> 1.609344
					else -> null
				}
				fun speed(key: String) = number(key, 0.0, 450.0)?.let { factor?.times(it)?.rounded() }
				set(VehicleSensor.AVERAGE_SPEED_1, speed("averageSpeed1"))
				set(VehicleSensor.AVERAGE_SPEED_2, speed("averageSpeed2"))
			}
			DRIVING_AVERAGECONSUMPTION -> {
				val unit = number("unit", 1.0, 4.0)
				fun consumption(key: String) = number(key, 0.0, 2092.9)?.let { value ->
					when (unit) {
						1.0 -> value
						2.0 -> 282.480936 / value
						3.0 -> 235.214583 / value
						4.0 -> 100 / value
						else -> null
					}?.takeIf { it.isFinite() }?.rounded()
				}
				set(VehicleSensor.TRIP_CONSUMPTION_1, consumption("averageConsumption1"))
				set(VehicleSensor.TRIP_CONSUMPTION_2, consumption("averageConsumption2"))
			}
			ENGINE_INFO -> number("numberOfCylinders", 0.0, 12.0)?.let { hasCombustionEngine = it > 0 }
			ENGINE_CONSUMPTION -> number("consumption", 0.0, 65535.0)?.takeIf { it % 1 == 0.0 }?.let {
				if (fuelCounterAtTripStart == null) fuelCounterAtTripStart = readings[VehicleSensor.ODOMETER] == startOdometer
				fuelCounter.sample(it.toInt(), now)
			}
			NAVIGATION_GPSPOSITION -> {
				val lat = number("latitude", -90.0, 90.0)
				val lon = number("longitude", -180.0, 180.0)
				position = if (lat != null && lon != null && (lat != 0.0 || lon != 0.0)) CarPosition(lat, lon) else null
			}
			NAVIGATION_CURRENTPOSITIONDETAILEDINFO -> set(VehicleSensor.CITY, (fields["city"] as? String)?.trim()?.takeIf { it.isNotEmpty() }?.take(255))
			else -> Unit
		}
	}

	fun snapshot(now: Long): VehicleSnapshot {
		if (startOdometer != null) set(VehicleSensor.TRIP_DURATION, (now - startTime) / 60_000)
		val total = readings[VehicleSensor.TOTAL_RANGE] as? Double
		val electric = readings[VehicleSensor.ELECTRIC_RANGE] as? Double
		val level = readings[VehicleSensor.FUEL_LEVEL] as? Double
		val fuelRange = when {
			total == null || hasCombustionEngine == false || (level == null && hasCombustionEngine != true) -> null
			electric != null -> (total - electric).coerceAtLeast(0.0)
			VehicleSensor.TRACTION_BATTERY in readings -> null
			else -> total
		}
		set(VehicleSensor.FUEL_RANGE, fuelRange)
		val rate = fuelCounter.litresPerHour(now)?.takeUnless { hasCombustionEngine == false }
		val speed = readings[VehicleSensor.SPEED] as? Double
		set(VehicleSensor.FUEL_RATE, rate?.rounded())
		set(VehicleSensor.CURRENT_CONSUMPTION, if (rate != null && speed != null && speed >= 5) (rate * 100 / speed).rounded() else null)
		val distance = readings[VehicleSensor.TRIP_DISTANCE] as? Double
		val tripLitres = fuelCounter.tripLitres(now)
		val tripConsumption = if (fuelCounterAtTripStart == true && hasCombustionEngine != false && tripLitres != null && distance != null && distance >= 1) {
			(tripLitres * 100 / distance).rounded()
		} else null
		set(VehicleSensor.TRIP_CONSUMPTION, tripConsumption)
		return VehicleSnapshot(readings.toMap(), position)
	}
}

private fun Double.rounded() = round(this * 100) / 100

// engine.consumption is a wrapping 16-bit injection counter. The scale is undocumented.
// Start at 1 µL/tick and refine it after a continuous measured tank drop of at least 5 L.
private class FuelCounter {
	private var previous: Int? = null
	private var lastSample = 0L
	private var ticks = 0L
	private var windowTicks = 0L
	private var windowTime = 0L
	private var baselineLitres: Double? = null
	private var baselineTicks = 0L
	private var previousLitres: Double? = null
	private var litresPerTick = 0.000001
	private var ticksPerMs: Double? = null
	private var continuousTrip = true

	fun sample(raw: Int, now: Long) {
		val last = previous
		if (last == null || now - lastSample > 5_000 || (raw < last && (last < 49152 || raw > 16384))) {
			if (last != null) continuousTrip = false
			windowTime = now
			windowTicks = ticks
			ticksPerMs = null
			baselineLitres = null
		} else {
			ticks += (raw - last + 65536) % 65536
			val elapsed = now - windowTime
			if (elapsed >= 1000) {
				ticksPerMs = (ticks - windowTicks).toDouble() / elapsed
				windowTicks = ticks
				windowTime = now
			}
		}
		previous = raw
		lastSample = now
	}

	fun tankLevel(litres: Double) {
		if (previous == null) return
		val start = baselineLitres
		val refuelled = previousLitres?.let { litres > it } == true
		previousLitres = litres
		if (start == null || refuelled) {
			baselineLitres = litres
			baselineTicks = ticks
		} else if (start - litres >= 5 && ticks > baselineTicks) {
			litresPerTick = (start - litres) / (ticks - baselineTicks)
			baselineLitres = litres
			baselineTicks = ticks
		}
	}

	fun litresPerHour(now: Long): Double? =
		ticksPerMs?.takeIf { now - lastSample <= 5_000 }?.let { it * 3_600_000 * litresPerTick }

	fun tripLitres(now: Long): Double? =
		if (continuousTrip && litresPerHour(now) != null) ticks * litresPerTick else null
}
