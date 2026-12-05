package com.leanbitlab.lwidget

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class AwidgetProviderScheduleTest {

    private lateinit var context: Context
    private lateinit var alarmManager: AlarmManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    private fun setIntervalMinutes(minutes: Float) {
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            .edit().putFloat("update_interval", minutes).commit()
    }

    /** Delay from now to the next refresh alarm, which is a one-shot alarm (re-armed on each refresh). */
    private fun scheduledDelayMs(): Long {
        val before = System.currentTimeMillis()
        AwidgetProvider().onEnabled(context)
        val alarm = shadowOf(alarmManager).nextScheduledAlarm!!
        assertEquals(0L, alarm.intervalMs)
        assertEquals(AlarmManager.RTC, alarm.type)
        return alarm.triggerAtMs - before
    }

    private fun assertDelayAbout(expectedMs: Long, actualMs: Long) =
        assertTrue("delay $actualMs, expected about $expectedMs", actualMs in expectedMs..expectedMs + 5_000L)

    @Test
    fun onEnabledSchedulesDefaultFiveMinuteRefresh() {
        assertDelayAbout(5 * 60 * 1000L, scheduledDelayMs())
    }

    @Test
    fun intervalUsesConfiguredValue() {
        setIntervalMinutes(30f)
        assertDelayAbout(30 * 60 * 1000L, scheduledDelayMs())
    }

    @Test
    fun intervalIsNeverBelowOneMinute() {
        setIntervalMinutes(0.1f)
        assertDelayAbout(60_000L, scheduledDelayMs())
    }

    @Test
    fun chargingRefreshesEveryMinute() {
        setIntervalMinutes(30f)
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED).putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING)
        )
        assertDelayAbout(60_000L, scheduledDelayMs())
    }

    @Test
    fun onDisabledCancelsTheAlarm() {
        val provider = AwidgetProvider()
        provider.onEnabled(context)
        assertNotNull(shadowOf(alarmManager).nextScheduledAlarm)

        provider.onDisabled(context)

        assertNull(shadowOf(alarmManager).nextScheduledAlarm)
    }
}
