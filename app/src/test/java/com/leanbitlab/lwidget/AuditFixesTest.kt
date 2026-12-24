package com.leanbitlab.lwidget

import android.Manifest
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.leanbitlab.lwidget.calendar.CalendarFetcher
import com.leanbitlab.lwidget.render.WidgetColor
import com.leanbitlab.lwidget.weather.BreezyGadgetbridgeData
import com.leanbitlab.lwidget.weather.BreezyWeatherFetcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AuditFixesTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private fun prefs(suffix: String = "") =
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS$suffix", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs().edit().clear().putBoolean("is_first_launch", false).commit()
    }

    @Test
    fun intervalSliderShowsTheGlobalValueForAPlacedWidget() {
        prefs().edit().putFloat("update_interval", 10f).putInt("selected_settings_tab", 3).commit()
        prefs("_7").edit().putFloat("update_interval", 2f).putInt("selected_settings_tab", 3).commit()
        val manager = AppWidgetManager.getInstance(context)
        shadowOf(manager).setAllowedToBindAppWidgets(true)
        manager.bindAppWidgetIdIfAllowed(7, ComponentName(context, AwidgetProvider::class.java))
        val intent = Intent(context, MainActivity::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 7)
        val activity = Robolectric.buildActivity(MainActivity::class.java, intent).setup().get()
        assertEquals(context.getString(R.string.widget_title_numbered, 7), activity.findViewById<TextView>(R.id.title_app).text.toString())
        val slider = activity.findViewById<View>(R.id.row_update_interval).findViewById<Slider>(R.id.row_slider)
        assertEquals(10f, slider.value, 0f)
    }

    private fun setupScreen() = Robolectric.buildActivity(SetupActivity::class.java).setup().get()

    @Test
    fun setupDoesNotTurnStepsOnForAnAlreadyGrantedPermission() {
        shadowOf(context).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION, Manifest.permission.POST_NOTIFICATIONS)
        val activity = setupScreen()
        assertFalse(prefs().getBoolean("show_steps", false))
        activity.findViewById<MaterialButton>(R.id.btn_grant_steps).performClick()
        assertTrue(prefs().getBoolean("show_steps", false))
    }

    @Test
    @Config(sdk = [28])
    fun setupLeavesStepsOptInOnAndroid9() {
        val button = setupScreen().findViewById<MaterialButton>(R.id.btn_grant_steps)
        assertFalse(prefs().getBoolean("show_steps", false))
        assertTrue(button.isEnabled)
        button.performClick()
        assertTrue(prefs().getBoolean("show_steps", false))
    }

    @Test
    fun eachOccurrenceOfARepeatingEventOpensItsOwnDay() {
        val begin = System.currentTimeMillis() + 3_600_000L
        val events = listOf(begin, begin + 86_400_000L).map { CalendarFetcher.EventInfo(5L, "Standup", it, it + 1000L, true) }
        val ids = listOf(R.id.text_event_1, R.id.text_event_2)
        val views = RemoteViews(context.packageName, R.layout.widget_layout)
        CalendarFetcher.bindCalendarEvents(context, views, events, 14f, WidgetColor(0), WidgetColor(0), ids, prefs())
        val root = views.apply(context, FrameLayout(context))
        events.zip(ids).forEach { (event, id) ->
            root.findViewById<View>(id).performClick()
            val started = shadowOf(context).nextStartedActivity
            assertEquals(event.begin, started.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0L))
        }
    }

    @Test
    fun weatherGoesStaleAfterADay() {
        val now = Instant.ofEpochSecond(1_000_000L)
        fun sentAgo(hours: Int) = BreezyGadgetbridgeData(timestamp = (now.epochSecond - hours * 3600L).toInt())
        assertFalse(BreezyWeatherFetcher.isStale(sentAgo(23), now))
        assertTrue(BreezyWeatherFetcher.isStale(sentAgo(25), now))
        assertFalse(BreezyWeatherFetcher.isStale(BreezyGadgetbridgeData(), now))
    }

    private fun weatherVisibility(hoursOld: Int, rainTomorrow: Boolean): Int {
        val sent = Instant.now().epochSecond - hoursOld * 3600L
        val forecasts = if (rainTomorrow) """[{"conditionCode":500},{"conditionCode":500},{"conditionCode":500}]""" else "[]"
        BreezyWeatherFetcher.saveLatestWeatherData(
            context, """{"timestamp":$sent,"currentCondition":"Sunny","currentConditionCode":800,"forecasts":$forecasts}"""
        )
        prefs().edit().putBoolean("show_weather_condition", true).commit()
        val views = AwidgetProvider.buildAppWidgetRemoteViews(context, AppWidgetManager.INVALID_APPWIDGET_ID)
        return views.apply(context, FrameLayout(context)).findViewById<View>(R.id.layout_weather_condition).visibility
    }

    @Test
    fun widgetHidesOldWeatherButKeepsWarnings() {
        assertEquals(View.VISIBLE, weatherVisibility(hoursOld = 1, rainTomorrow = false))
        assertEquals(View.GONE, weatherVisibility(hoursOld = 30, rainTomorrow = false))
        assertEquals(View.VISIBLE, weatherVisibility(hoursOld = 30, rainTomorrow = true))
    }
}
