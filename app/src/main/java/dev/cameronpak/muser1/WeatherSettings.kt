package dev.cameronpak.muser1

import android.content.Context
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** Where the weather comes from: the owner's own ZIP code or city, else this device's location. */
internal data class WeatherPlace(val latitude: Double, val longitude: Double, val label: String)

internal enum class WeatherUnit(val symbol: String) { CELSIUS("°C"), FAHRENHEIT("°F") }

/**
 * The owner's weather choices, kept on this device only: the unit, and an optional ZIP code or
 * city that replaces the device's location. The lookup goes to the same provider as the forecast.
 */
internal object WeatherSettings {
    private const val PREFS = "weather_settings"
    private val client = OkHttpClient.Builder().callTimeout(12, TimeUnit.SECONDS).build()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun unit(context: Context): WeatherUnit =
        if (prefs(context).getString("unit", "c") == "f") WeatherUnit.FAHRENHEIT else WeatherUnit.CELSIUS

    fun zip(context: Context): String = prefs(context).getString("zip", "").orEmpty()

    /** The saved place, or null when the weather should follow the device's own location. */
    fun place(context: Context): WeatherPlace? {
        val stored = prefs(context)
        val query = stored.getString("zip", "").orEmpty()
        if (query.isBlank()) return null
        val lat = stored.getFloat("lat", Float.NaN)
        val lon = stored.getFloat("lon", Float.NaN)
        if (!lat.isFinite() || !lon.isFinite()) return null
        val label = stored.getString("label", "").orEmpty().ifBlank { query }
        return WeatherPlace(lat.toDouble(), lon.toDouble(), label)
    }

    fun save(context: Context, unit: WeatherUnit, query: String, place: WeatherPlace?) {
        val editor = prefs(context).edit().putString("unit", if (unit == WeatherUnit.FAHRENHEIT) "f" else "c")
        if (place == null) {
            editor.remove("zip").remove("lat").remove("lon").remove("label")
        } else {
            editor.putString("zip", query)
                .putFloat("lat", place.latitude.toFloat())
                .putFloat("lon", place.longitude.toFloat())
                .putString("label", place.label)
        }
        editor.apply()
    }

    /** A ZIP code or city name to coordinates. Null when the provider does not know it. */
    suspend fun lookup(context: Context, query: String): WeatherPlace? {
        val text = query.trim()
        if (text.length < 2) return null
        val language = when (UiText.language(context)) {
            DisplayLanguage.KO -> "ko"; DisplayLanguage.JA -> "ja"; DisplayLanguage.EN -> "en"; DisplayLanguage.IT -> "it"
        }
        val url = "https://geocoding-api.open-meteo.com/v1/search?name=" +
            URLEncoder.encode(text, "UTF-8") + "&count=1&language=" + language + "&format=json"
        return suspendCancellableCoroutine { continuation ->
            val call = client.newCall(Request.Builder().url(url).build())
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resume(null)

                override fun onResponse(call: Call, response: Response) {
                    val place = response.use {
                        val body = it.body ?: return@use null
                        if (!it.isSuccessful) return@use null
                        runCatching { parsePlace(body.string(), text) }.getOrNull()
                    }
                    continuation.resume(place)
                }
            })
        }
    }

    private fun parsePlace(json: String, query: String): WeatherPlace? {
        val result = JSONObject(json).optJSONArray("results")?.optJSONObject(0) ?: return null
        val lat = result.optDouble("latitude")
        val lon = result.optDouble("longitude")
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val name = result.optString("name").ifBlank { query }
        val region = result.optString("admin1")
        return WeatherPlace(lat, lon, if (region.isBlank() || region.equals(name, true)) name else "$name, $region")
    }

    /** A temperature from the API, which is always Celsius, in the owner's unit. */
    fun show(celsius: Double, unit: WeatherUnit): Int = when (unit) {
        WeatherUnit.FAHRENHEIT -> (celsius * 9 / 5 + 32).roundToInt()
        WeatherUnit.CELSIUS -> celsius.roundToInt()
    }
}
