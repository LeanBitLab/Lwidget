package com.leanbitlab.lwidget.weather

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

class BreezyWeatherFetcherTest {

    private lateinit var mockContext: Context
    private lateinit var mockPrefs: SharedPreferences

    private val prefsName = "lwidget_breezy_weather_data"
    private val keyWeatherJson = "weather_json"

    private lateinit var mockEditor: SharedPreferences.Editor

    @Before
    fun setup() {
        mockEditor = mock {
            on { putString(org.mockito.kotlin.any(), org.mockito.kotlin.any()) } doReturn it
        }
        mockPrefs = mock {
            on { edit() } doReturn mockEditor
        }
        mockContext = mock {
            on { getSharedPreferences(prefsName, Context.MODE_PRIVATE) } doReturn mockPrefs
        }
    }

    @Test
    fun `saveLatestWeatherData saves json string to preferences`() {
        val validJson = """{"temp": 20}"""

        BreezyWeatherFetcher.saveLatestWeatherData(mockContext, validJson)

        org.mockito.kotlin.verify(mockEditor).putString(keyWeatherJson, validJson)
        org.mockito.kotlin.verify(mockEditor).apply()
    }

    @Test
    fun `saveLatestWeatherData with empty string saves empty string`() {
        BreezyWeatherFetcher.saveLatestWeatherData(mockContext, "")

        org.mockito.kotlin.verify(mockEditor).putString(keyWeatherJson, "")
        org.mockito.kotlin.verify(mockEditor).apply()
    }

    @Test
    fun `fetchLocalWeather with valid json returns parsed data`() {
        val validJson = """
            {
                "timestamp": 1678886400,
                "location": "Berlin",
                "currentTemp": 15
            }
        """.trimIndent()

        whenever(mockPrefs.getString(keyWeatherJson, null)).thenReturn(validJson)

        val result = BreezyWeatherFetcher.fetchLocalWeather(mockContext)

        assertEquals(1678886400, result?.timestamp)
        assertEquals("Berlin", result?.location)
        assertEquals(15, result?.currentTemp)
    }

    @Test
    fun `fetchLocalWeather with null json returns null`() {
        whenever(mockPrefs.getString(keyWeatherJson, null)).thenReturn(null)

        val result = BreezyWeatherFetcher.fetchLocalWeather(mockContext)

        assertNull(result)
    }

    @Test
    fun `fetchLocalWeather with empty json returns null`() {
        whenever(mockPrefs.getString(keyWeatherJson, null)).thenReturn("")

        val result = BreezyWeatherFetcher.fetchLocalWeather(mockContext)

        assertNull(result)
    }

    @Test
    fun `fetchLocalWeather with malformed json returns null`() {
        val malformedJson = """{ "timestamp": 1678886400, "location": """

        whenever(mockPrefs.getString(keyWeatherJson, null)).thenReturn(malformedJson)

        val result = BreezyWeatherFetcher.fetchLocalWeather(mockContext)

        assertNull(result)
    }

    // Gadgetbridge forecasts start the day after the payload's timestamp (Breezy drops today).
    private val utc = java.time.ZoneOffset.UTC
    private val today = java.time.LocalDate.of(2026, 12, 5)
    private fun sentDaysAgo(days: Long) = today.minusDays(days).atTime(9, 0).toEpochSecond(utc).toInt()
    private fun day(code: Int) = BreezyGadgetbridgeDailyForecast(conditionCode = code)
    private val clear = 800
    private val rain = 500
    private val snow = 600

    @Test
    fun `first forecast of a fresh payload is tomorrow`() {
        val data = BreezyGadgetbridgeData(timestamp = sentDaysAgo(0), forecasts = listOf(day(rain)))
        assertEquals(1, BreezyWeatherFetcher.firstWarning(data, today, utc)?.second)
    }

    @Test
    fun `payload from yesterday shifts its first forecast to today`() {
        val data = BreezyGadgetbridgeData(timestamp = sentDaysAgo(1), forecasts = listOf(day(rain)))
        assertEquals(0, BreezyWeatherFetcher.firstWarning(data, today, utc)?.second)
    }

    @Test
    fun `days already past are skipped`() {
        val data = BreezyGadgetbridgeData(timestamp = sentDaysAgo(3), forecasts = listOf(day(rain), day(clear), day(snow)))
        val warning = BreezyWeatherFetcher.firstWarning(data, today, utc)
        assertEquals(snow, warning?.first?.conditionCode)
        assertEquals(0, warning?.second)
    }

    @Test
    fun `no warning beyond six days or without bad weather`() {
        val sixClear = List(6) { day(clear) }
        assertNull(BreezyWeatherFetcher.firstWarning(BreezyGadgetbridgeData(timestamp = sentDaysAgo(0), forecasts = sixClear + day(rain)), today, utc))
        assertEquals(6, BreezyWeatherFetcher.firstWarning(BreezyGadgetbridgeData(timestamp = sentDaysAgo(0), forecasts = List(5) { day(clear) } + day(rain)), today, utc)?.second)
    }

    @Test
    fun `missing timestamp counts as sent today`() {
        val data = BreezyGadgetbridgeData(forecasts = listOf(day(clear), day(rain)))
        assertEquals(2, BreezyWeatherFetcher.firstWarning(data, today, utc)?.second)
    }
}
