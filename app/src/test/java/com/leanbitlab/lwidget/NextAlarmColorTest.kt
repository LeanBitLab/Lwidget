package com.leanbitlab.lwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.leanbitlab.lwidget.render.WidgetRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class NextAlarmColorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val widgetId = 9
    private val custom = Color.rgb(10, 200, 30)

    @Before
    fun setUp() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 3_600_000L, pi), pi)
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$widgetId", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun setDateColor(idx: Int) {
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE).edit().clear()
            .putBoolean("use_dynamic_colors", false)
            .putBoolean("show_next_alarm", true)
            .putInt("date_color_idx", idx)
            .putInt("date_color_r", Color.red(custom))
            .putInt("date_color_g", Color.green(custom))
            .putInt("date_color_b", Color.blue(custom))
            .commit()
    }

    private fun alarmTextColor(mode: UpdateMode): Int {
        val root = WidgetRenderer.buildRemoteViews(context, widgetId, mode).apply(context, FrameLayout(context))
        return root.findViewById<TextView>(R.id.text_next_alarm).currentTextColor
    }

    @Test
    fun customDateColorAlsoColorsTheNextAlarm() {
        setDateColor(2)
        assertEquals(custom, alarmTextColor(UpdateMode.FULL))
        // The alarm-only partial update must agree with the full render
        assertEquals(custom, alarmTextColor(UpdateMode.ALARM_ONLY))
    }

    @Test
    fun defaultDateColorKeepsTheAlarmTint() {
        setDateColor(0)
        assertNotEquals(custom, alarmTextColor(UpdateMode.FULL))
    }
}
