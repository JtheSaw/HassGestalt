package io.bimmergestalt.hassgestalt.hass

import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.asFlow
import io.bimmergestalt.hassgestalt.BuildConfig
import io.bimmergestalt.hassgestalt.data.ServerConfig
import io.bimmergestalt.idriveconnectkit.android.CDSLiveData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.openid.appauth.AuthState
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

private const val DEVICE_NAME = "HASS Gestalt"
internal const val PERSONAL_CAR_DATA = "io.bimmergestalt.permission.CDS_personal"

internal fun Context.canReadCarLocation() =
	ContextCompat.checkSelfPermission(this, PERSONAL_CAR_DATA) == PackageManager.PERMISSION_GRANTED

internal suspend fun Context.syncVehicleSensors(config: ServerConfig, refreshToken: (AuthState) -> Unit) {
	config.flow.map {
		val auth = it.authState
		val login = auth?.refreshToken
		if (auth?.isAuthorized != true || auth.accessToken == null || login == null || it.serverName == HassApiDemo.DEMO_URL) {
			return@map null
		}
		// A new login must authenticate its own registration, even at the same URL.
		val key = UUID.nameUUIDFromBytes("${it.serverName}|$login".toByteArray())
		VehiclePublisher.Session(it.serverName, key.toString())
	}.distinctUntilChanged().collectLatest { session ->
		if (session == null) return@collectLatest
		coroutineScope {
			val telemetry = VehicleTelemetry()
			val publisher = VehiclePublisher(getSharedPreferences("MobileAppRegistrations", Context.MODE_PRIVATE), session)
			for (property in vehicleProperties) launch {
				while (property.requiresPersonalData() && !canReadCarLocation()) delay(1000)
				CDSLiveData(contentResolver, property.ident).asFlow().collect {
					telemetry.update(property, it, SystemClock.elapsedRealtime())
				}
			}
			var retryDelay = 5_000L
			while (isActive) {
				val snapshot = telemetry.snapshot(SystemClock.elapsedRealtime())
				val token = config.authState?.takeIf { it.isAuthorized && config.serverName == session.server }?.accessToken ?: break
				try {
					withContext(Dispatchers.IO) { publisher.publish(snapshot, token) }
					retryDelay = 5_000L
				} catch (error: Exception) {
					if (error !is IOException && error !is JSONException) throw error
					Log.w("VehicleSensorSync", "Sending vehicle data failed (${error.javaClass.simpleName})")
					retryDelay = (retryDelay * 2).coerceAtMost(60_000L)
					config.authState?.takeIf { it.needsTokenRefresh }?.let(refreshToken)
				}
				delay(retryDelay)
			}
		}
	}
}

internal class VehiclePublisher(private val prefs: SharedPreferences, private val session: Session) {
	data class Session(val server: String, val registrationKey: String)
	private val sent = mutableMapOf<VehicleSensor, Any>()
	private var sentPosition: CarPosition? = null

	fun publish(snapshot: VehicleSnapshot, token: String) {
		val changes = snapshot.sensors.filter { (sensor, value) -> sent[sensor] != value }
		val position = snapshot.position?.takeIf { it != sentPosition }
		if (changes.isEmpty() && position == null) return
		val savedHook = prefs.getString(session.registrationKey, null)
		val hook = savedHook ?: registerApp(token)
		val url = URL(URL(session.server), "/api/webhook/$hook")

		fun webhook(type: String, data: Any): JSONObject =
			post(url, JSONObject().put("type", type).put("data", data)) ?: run {
				prefs.edit().remove(session.registrationKey).apply()
				sent.clear()
				sentPosition = null
				throw IOException("Unknown mobile app registration")
			}

		if (position != null) {
			val gps = JSONArray().put(position.latitude).put(position.longitude)
			val reply = webhook("update_location", JSONObject().put("gps", gps).put("gps_accuracy", 50))
			if (reply.length() == 0 || reply.optBoolean("success")) sentPosition = position
		}
		if (changes.isEmpty()) return
		val updates = changes.mapValues { (sensor, value) ->
			JSONObject().put("type", "sensor").put("unique_id", sensor.name.lowercase())
				.put("state", value).put("icon", "mdi:${sensor.icon}")
		}
		val results = if (savedHook == null) null else webhook("update_sensor_states", JSONArray(updates.values))
		for ((sensor, data) in updates) {
			val result = results?.optJSONObject(sensor.name.lowercase())
			val accepted = when {
				result?.optBoolean("success") == true -> true
				results == null || result?.optJSONObject("error")?.optString("code") == "not_registered" -> {
					if (changes[sensor] == "unavailable") continue
					data.put("name", sensor.title).put("unit_of_measurement", sensor.unit).put("device_class", sensor.deviceClass)
					if (sensor.unit != null) data.put("state_class", if (sensor == VehicleSensor.ODOMETER) "total" else "measurement")
					webhook("register_sensor", data).optBoolean("success")
				}
				else -> false
			}
			if (accepted) sent[sensor] = changes.getValue(sensor)
			else Log.w("VehicleSensorSync", "Home Assistant rejected sensor ${sensor.name}")
		}
	}

	private fun registerApp(token: String): String {
		val deviceId = prefs.getString("deviceId", null) ?: UUID.randomUUID().toString().also {
			prefs.edit().putString("deviceId", it).apply()
		}
		val data = JSONObject().apply {
			put("app_id", BuildConfig.APPLICATION_ID)
			put("app_name", DEVICE_NAME)
			put("app_version", BuildConfig.VERSION_NAME)
			put("device_id", deviceId)
			put("device_name", DEVICE_NAME)
			put("manufacturer", Build.MANUFACTURER)
			put("model", Build.MODEL)
			put("os_name", "Android")
			put("os_version", Build.VERSION.RELEASE)
			put("supports_encryption", false)
		}
		val url = URL(URL(session.server), "/api/mobile_app/registrations")
		val hook = post(url, data, token)?.getString("webhook_id")
		if (hook.isNullOrBlank()) throw IOException("Missing webhook ID")
		prefs.edit().putString(session.registrationKey, hook).apply()
		return hook
	}

	private fun post(url: URL, body: JSONObject, token: String? = null): JSONObject? {
		val connection = url.openConnection() as HttpURLConnection
		try {
			connection.requestMethod = "POST"
			connection.instanceFollowRedirects = false
			connection.connectTimeout = 10_000
			connection.readTimeout = 10_000
			connection.doOutput = true
			connection.setRequestProperty("Content-Type", "application/json")
			if (token != null) connection.setRequestProperty("Authorization", "Bearer $token")
			connection.outputStream.use { it.write(body.toString().toByteArray()) }
			val status = connection.responseCode
			if (status == HttpURLConnection.HTTP_GONE) return null
			// A rejected optional sensor or location must not block other readings.
			if (token == null && (status == 400 || status == 422)) return JSONObject().put("success", false)
			if (status !in 200..299) throw IOException("HTTP $status")
			val response = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
			return if (response.isBlank()) null else JSONObject(response)
		} finally {
			connection.disconnect()
		}
	}
}
