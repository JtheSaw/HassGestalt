package io.bimmergestalt.hassgestalt

import android.graphics.Color
import io.bimmergestalt.hassgestalt.hass.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class LovelaceDashboardTest {
	@Test
	fun testFormatStateTextRoundsTwoDecimals() {
		assertEquals("123,32 W", DisplayValueFormatter.formatStateText("123.321", "W", Locale.GERMANY))
		assertEquals("123,32 W", DisplayValueFormatter.formatStateText("123,321", "W", Locale.GERMANY))
		assertEquals("on", DisplayValueFormatter.formatStateText("on", locale = Locale.GERMANY))
	}

	@Test
	fun testEntityStateTextFormatsRawStateText() {
		val entityState = EntityState(
			"sensor.temperature",
			"123.321",
			mapOf("raw_state_text" to "123.321", "unit_of_measurement" to "W"),
			java.time.OffsetDateTime.MIN
		)

		val previousLocale = Locale.getDefault()
		Locale.setDefault(Locale.GERMANY)
		try {
			assertEquals("123,32 W", entityState.stateText)
		} finally {
			Locale.setDefault(previousLocale)
		}
	}

	@Test
	fun testDashboard() {
		val json = JSONObject("""{"views":[{"title":"Home","cards":[
			{"type":"entity","entity":"lock.front_door_lock"}
		]}]}
		""".trimIndent())
		val lovelace = LovelaceDashboard.parse(json)
		assertNotEquals(0, lovelace.cards.size)
	}

	@Test
	fun testDashboardSections() {
		val json = JSONObject("""{"views":[{"title":"Home","sections":[
			{"type":"grid","cards":[
			{"type":"entity","entity":"lock.front_door_lock"}
		]}
		]}]}
		""".trimIndent())
		val lovelace = LovelaceDashboard.parse(json)
		assertNotEquals(0, lovelace.cards.size)
	}

	@Test
	fun testHiddenEntity() {
		val json = JSONObject("""
			{"type":"entity","entity":"lock.front_door_lock","hass_gestalt":false}
		""".trimIndent())
		val lovelace = LovelaceCard.parse(json)
		assertNull(lovelace)
	}
	@Test
	fun testHiddenEntities() {
		val json = JSONObject("""
			{"type":"entities","entities":[
			  {"entity":"lock.front_door_lock","hass_gestalt":false},
			  {"entity":"lock.garage_door_lock"}
			]}
		""".trimIndent())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardEntities)
		lovelace as LovelaceCardEntities
		assertEquals(1, lovelace.entities.size)
		assertEquals("lock.garage_door_lock", lovelace.entities[0].entityId)
	}

	@Test
	fun testAutoEntitiesCardParse() {
		val json = JSONObject("""{
			"type": "custom:auto-entities",
			"card": {
			  "type": "entities",
			  "title": "Auto"
			},
			"filter": {
			  "include": [
			    {"domain": "light"}
			  ]
			}
		}""".trimIndent())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardAutoEntities)
	}

	@Test
	fun testAutoEntitiesResolveMvpFilters() {
		val json = JSONObject("""{
			"type": "custom:auto-entities",
			"card": {
			  "type": "entities",
			  "title": "Auto"
			},
			"entities": [
			  {"entity": "switch.fan", "name": "Static fan"}
			],
			"filter": {
			  "include": [
			    {"domain": "light", "entity_id": "light.*", "options": {"name": "Auto Light"}},
			    {"attributes": {"device_class": "motion"}}
			  ],
			  "exclude": [
			    {"entity_id": "light.garage"}
			  ]
			}
		}""".trimIndent())

		val lovelace = LovelaceCard.parse(json) as? LovelaceCardAutoEntities
		assertNotNull(lovelace)

		val states = listOf(
			EntityState("light.kitchen", "on", mapOf("friendly_name" to "Kitchen Light"), java.time.OffsetDateTime.MIN),
			EntityState("light.garage", "off", mapOf("friendly_name" to "Garage Light"), java.time.OffsetDateTime.MIN),
			EntityState("binary_sensor.hall_motion", "on", mapOf("friendly_name" to "Hall Motion", "device_class" to "motion"), java.time.OffsetDateTime.MIN)
		).associateBy { it.entityId }

		val resolved = lovelace!!.resolve(states)
		assertEquals(listOf("switch.fan", "light.kitchen", "binary_sensor.hall_motion"), resolved.entities.map { it.entityId })
		assertEquals("Static fan", resolved.entities[0].attributes["name"])
		assertEquals("Auto Light", resolved.entities[1].attributes["name"])
		assertEquals("entities", resolved.entities[1].attributes["type"])
	}

	@Test
	fun testAutoEntitiesExcludeByFriendlyNameRegex() {
		val json = JSONObject("""{
			"type": "custom:auto-entities",
			"card": {
			  "type": "entities"
			},
			"filter": {
			  "include": [
			    {"domain": "sensor"}
			  ],
			  "exclude": [
			    {"attributes": {"friendly_name": "/.*(ae504|Mi Note 10).*/"}}
			  ]
			}
		}""".trimIndent())

		val lovelace = LovelaceCard.parse(json) as? LovelaceCardAutoEntities
		assertNotNull(lovelace)

		val states = listOf(
			EntityState("sensor.keep", "10", mapOf("friendly_name" to "Boiler Temp"), java.time.OffsetDateTime.MIN),
			EntityState("sensor.hide1", "20", mapOf("friendly_name" to "Phone ae504 Battery"), java.time.OffsetDateTime.MIN),
			EntityState("sensor.hide2", "30", mapOf("friendly_name" to "Mi Note 10 Charge"), java.time.OffsetDateTime.MIN)
		).associateBy { it.entityId }

		val resolved = lovelace!!.resolve(states)
		assertEquals(listOf("sensor.keep"), resolved.entities.map { it.entityId })
	}

	@Test
	fun testAutoEntitiesResolveNumericStateFilter() {
		val json = JSONObject("""{
			"type": "custom:auto-entities",
			"card": {
			  "type": "entities"
			},
			"filter": {
			  "include": [
			    {"state": "> 20"}
			  ]
			}
		}""".trimIndent())

		val lovelace = LovelaceCard.parse(json) as? LovelaceCardAutoEntities
		assertNotNull(lovelace)

		val states = listOf(
			EntityState("sensor.coolant", "21.4", mapOf("friendly_name" to "Coolant"), java.time.OffsetDateTime.MIN),
			EntityState("sensor.outside", "19.9", mapOf("friendly_name" to "Outside"), java.time.OffsetDateTime.MIN)
		).associateBy { it.entityId }

		val resolved = lovelace!!.resolve(states)
		assertEquals(listOf("sensor.coolant"), resolved.entities.map { it.entityId })
	}

	@Test
	fun testButtonCardSimple() {
		val json = JSONObject("""{
			"type": "button",
			"entity": "light.living_room"
		}""".trimIndent())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardEntity)
		lovelace as LovelaceCardEntity
		assertEquals("light.living_room", lovelace.entityId)
	}

	@Test
	fun testButtonCardService() {
		// doesn't have an entity_id because it just triggers a service
		val json = JSONObject("""{
			"type": "button",
			"name": "Turn Off Lights",
			"show_state": false,
			"tap_action": {
			  "action": "call-service",
			  "service": "script.turn_on",
			  "data": {
			    "entity_id": "script.turn_off_lights"
			  }
			}
		}""".trimIndent())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardEntity)
		lovelace as LovelaceCardEntity
		assertEquals("", lovelace.entityId)
	}

	@Test
	fun testGaugeSeverity() {
		// a gauge with colored severity bands
		val json = JSONObject("""{
			"type": "gauge",
			"name": "With Severity",
			"unit": "%",
			"entity": "sensor.cpu_usage",
			"severity": {
			  "green": 0,
			  "yellow": 45,
			  "red": 85
			}
		}""".trimMargin())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardGauge)
		lovelace as LovelaceCardGauge
		assertEquals("sensor.cpu_usage", lovelace.entityId)

		val source = EntityRepresentation("", 0, "sensor.cpu_usage", "", "28.0", "28.0", null)
		val previousLocale = Locale.getDefault()
		Locale.setDefault(Locale.GERMANY)
		try {
			val green = lovelace.apply(source)
			assertEquals(EntityColor.GAUGE_COLORS["green"], green.color)
			assertEquals("28,00 %", green.stateText)
			val yellow = lovelace.apply(source.copy(state="67.5", stateText = "67.5"))
			assertEquals(EntityColor.GAUGE_COLORS["yellow"], yellow.color)
			assertEquals("67,50 %", yellow.stateText)
			val red = lovelace.apply(source.copy(state="85.0", stateText = "85.0"))
			assertEquals(EntityColor.GAUGE_COLORS["red"], red.color)
			assertEquals("85,00 %", red.stateText)
		} finally {
			Locale.setDefault(previousLocale)
		}
	}

	@Test
	fun testGaugeSegments() {
		val json = JSONObject("""{
			"type": "gauge",
			"entity": "sensor.kitchen_humidity",
			"needle": true,
			"min": 20,
			"max": 80,
			"segments": [{
			  "from": 0,
			  "color": "#db4437"
			}, {
			  "from": 35,
			  "color": "#ffa600"
			}, {
			  "from": 40,
			  "color": "#43a047"
			}, {
			  "from": 60,
			  "color": "#ffa601"
			}, {
			  "from": 65,
			  "color": "#db4438"
			}]
		}""".trimMargin())
		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardGauge)
		lovelace as LovelaceCardGauge
		assertEquals("sensor.kitchen_humidity", lovelace.entityId)

		val source = EntityRepresentation("", 0, "sensor.kitchen_humidity", "", "42", "42 %", null)
		val green = lovelace.apply(source)
		assertEquals(Color.parseColor("#43a047"), green.color)
		val redLow = lovelace.apply(source.copy(state = "10", stateText = "10 %"))
		assertEquals(Color.parseColor("#db4437"), redLow.color)
		val yellowLow = lovelace.apply(source.copy(state = "35", stateText = "35 %"))
		assertEquals(Color.parseColor("#ffa600"), yellowLow.color)
		val yellowHigh = lovelace.apply(source.copy(state = "64", stateText = "64 %"))
		assertEquals(Color.parseColor("#ffa601"), yellowHigh.color)
		val redHigh = lovelace.apply(source.copy(state = "65", stateText = "65 %"))
		assertEquals(Color.parseColor("#db4438"), redHigh.color)
	}

	@Test
	fun testPowerFlow() {
		val json = JSONObject("""{"type":"custom:power-flow-card-plus","entities":{
			"battery":{"entity":"","state_of_charge":"sensor.grid_fossil_fuel_percentage"},
			"grid":{"entity":"sensor.eagle_200_meter_power_demand","secondary_info":{}},
			"solar":{"display_zero_state":true,"secondary_info":{},"entity":"sensor.tesla_solar_grid_power"},
			"individual":[{"entity":"sensor.juicebox_power","secondary_info":{},"name":"EV"},{"entity":"sensor.chillcat_inverter_energy","secondary_info":{},"name":"HVAC"}],
			"home":{"secondary_info":{}}}
		}""")

		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardEntities)
		lovelace as LovelaceCardEntities
		assertEquals(4, lovelace.entities.size)
	}
	@Test
	fun testPowerPartialFlow() {
		val json = JSONObject("""{"type":"custom:power-flow-card-plus","entities":{
			"battery":{"entity":"","state_of_charge":"sensor.grid_fossil_fuel_percentage"},
			"grid":{"entity":"sensor.eagle_200_meter_power_demand","secondary_info":{}, "hass_gestalt": false},
			"solar":{"display_zero_state":true,"secondary_info":{},"entity":"sensor.tesla_solar_grid_power"},
			"individual":[{"entity":"sensor.juicebox_power","secondary_info":{},"name":"EV"},{"entity":"sensor.chillcat_inverter_energy","secondary_info":{},"name":"HVAC"}],
			"home":{"secondary_info":{}}}
		}""")

		val lovelace = LovelaceCard.parse(json)
		assertTrue(lovelace is LovelaceCardEntities)
		lovelace as LovelaceCardEntities
		assertEquals(3, lovelace.entities.size)
	}
	@Test
	fun testPowerFlowHidden() {
		val json = JSONObject("""{"type":"custom:power-flow-card-plus","entities":{
			"battery":{"entity":"","state_of_charge":"sensor.grid_fossil_fuel_percentage"},
			"grid":{"entity":"sensor.eagle_200_meter_power_demand","secondary_info":{}},
			"solar":{"display_zero_state":true,"secondary_info":{},"entity":"sensor.tesla_solar_grid_power"},
			"individual":[{"entity":"sensor.juicebox_power","secondary_info":{},"name":"EV"},{"entity":"sensor.chillcat_inverter_energy","secondary_info":{},"name":"HVAC"}],
			"home":{"secondary_info":{}},
			},
			"hass_gestalt": false
		}""")

		val lovelace = LovelaceCard.parse(json)
		assertNull(lovelace)
	}
}