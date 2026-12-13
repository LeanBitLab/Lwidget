package com.leanbitlab.lwidget.weather

import android.content.Context
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

object BreezyWeatherFetcher {

    private const val PREFS_NAME = "lwidget_breezy_weather_data"
    private const val KEY_WEATHER_JSON = "weather_json"

    val RAIN_CODES = setOf(500, 501, 502, 503, 504, 511, 520, 521, 522, 531)
    val SNOW_CODES = setOf(600, 601, 602, 611, 612, 615, 616, 620, 621, 622)
    val STORM_CODES = setOf(210, 211, 212, 221, 230, 231, 232)

    /**
     * The first rain/snow/storm day within the coming week, with its offset from [today] (0 = today).
     * Gadgetbridge forecasts start the day after the payload's timestamp (Breezy drops today),
     * so an old payload is shifted and days already past are skipped.
     */
    fun firstWarning(
        data: BreezyGadgetbridgeData,
        today: LocalDate = LocalDate.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Pair<BreezyGadgetbridgeDailyForecast, Int>? {
        val forecasts = data.forecasts ?: return null
        val sentOn = data.timestamp?.let { Instant.ofEpochSecond(it.toLong()).atZone(zone).toLocalDate() } ?: today
        val daysOld = ChronoUnit.DAYS.between(sentOn, today).toInt()
        for ((index, forecast) in forecasts.withIndex()) {
            val offset = index + 1 - daysOld
            if (offset < 0) continue
            if (offset > 6) break
            val code = forecast.conditionCode ?: continue
            if (code in RAIN_CODES || code in SNOW_CODES || code in STORM_CODES) return forecast to offset
        }
        return null
    }

    private const val MAX_AGE_SECONDS = 24 * 60 * 60L

    /** Whether the current condition is too old to show. A payload without a timestamp counts as fresh. */
    fun isStale(data: BreezyGadgetbridgeData, now: Instant = Instant.now()): Boolean =
        data.timestamp?.let { now.epochSecond - it > MAX_AGE_SECONDS } ?: false

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    /**
     * Saves the weather JSON string received from the Breezy Weather broadcast.
     */
    fun saveLatestWeatherData(context: Context, weatherJson: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_WEATHER_JSON, weatherJson)
            .apply()
    }

    /**
     * Reads the cached weather data from SharedPreferences.
     */
    fun fetchLocalWeather(context: Context): BreezyGadgetbridgeData? {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val jsonString = prefs.getString(KEY_WEATHER_JSON, null)
        
        if (jsonString.isNullOrEmpty()) return null
        
        return try {
            json.decodeFromString<BreezyGadgetbridgeData>(jsonString)
        } catch (e: Exception) {
            android.util.Log.w("BreezyWeatherFetcher", "Failed to parse Breezy weather JSON", e)
            null
        }
    }
}
