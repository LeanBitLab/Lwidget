package com.leanbitlab.lwidget

import android.Manifest
import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.ViewFlipper
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import com.leanbitlab.lwidget.calendar.CalendarFetcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** Tests for bug hunt round 1 and the visual improvements after it; each one fails on the code before its change. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BugHuntFixesTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private fun prefs(suffix: String = "") =
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS$suffix", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs().edit().clear().putBoolean("is_first_launch", false).commit()
    }

    private val opened = mutableListOf<ActivityController<*>>()

    /** An open screen stays in memory for the rest of the test run (~15 MB each), so close them all. */
    @After
    fun closeScreens() = opened.forEach { it.pause().stop().destroy() }

    private fun launch(widgetId: Int? = null): ActivityController<MainActivity> {
        val intent = Intent(context, MainActivity::class.java)
        widgetId?.let { intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, it) }
        return Robolectric.buildActivity(MainActivity::class.java, intent).setup().also { opened += it }
    }

    private fun MainActivity.switchIn(rowId: Int): SwitchMaterial = findViewById<View>(rowId).findViewById(R.id.row_switch)
    private fun MainActivity.visibilityOf(id: Int) = findViewById<View>(id).visibility

    private fun install(name: String) =
        shadowOf(context.packageManager).installPackage(PackageInfo().apply { packageName = name })

    private fun place(vararg ids: Int) {
        val manager = AppWidgetManager.getInstance(context)
        shadowOf(manager).setAllowedToBindAppWidgets(true)
        val provider = ComponentName(context, AwidgetProvider::class.java)
        ids.forEach { manager.bindAppWidgetIdIfAllowed(it, provider) }
        assertEquals(ids.toList(), manager.getAppWidgetIds(provider).sorted())
    }

    private fun MainActivity.answer(requestCode: Int, permission: String, granted: Boolean) {
        if (granted) shadowOf(context).grantPermissions(permission)
        val result = if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        onRequestPermissionsResult(requestCode, arrayOf(permission), intArrayOf(result))
    }

    @Test
    fun grantingTheCalendarTurnsEventsOn() {
        val activity = launch().get()
        activity.answer(100, Manifest.permission.READ_CALENDAR, granted = false)
        assertFalse(prefs().getBoolean("show_events", false))
        activity.answer(100, Manifest.permission.READ_CALENDAR, granted = true)
        assertTrue(prefs().getBoolean("show_events", false))
        assertTrue(activity.switchIn(R.id.row_events_toggle).isChecked)
        assertEquals(View.VISIBLE, activity.visibilityOf(R.id.row_events_day_abbr))
    }

    @Test
    fun grantingTasksTurnsTasksOn() {
        install("org.tasks")
        val activity = launch().get()
        activity.answer(101, AwidgetProvider.PERMISSION_READ_TASKS_ORG, granted = true)
        assertTrue(prefs().getBoolean("show_tasks", false))
        assertTrue(activity.switchIn(R.id.row_tasks_toggle).isChecked)
    }

    @Test
    fun theWeatherPermissionRowTurnsWeatherOn() {
        install("org.breezyweather")
        val activity = launch().get()
        activity.ensureAllTabsReady()
        activity.checkAllPermissions()
        activity.findViewById<View>(R.id.row_perm_weather).performClick()
        val code = shadowOf(activity).lastRequestedPermission.requestCode
        activity.answer(code, "org.breezyweather.READ_PROVIDER", granted = true)
        assertTrue(prefs().getBoolean("show_weather_condition", false))
    }

    @Test
    fun colourSlidersShowOnlyForCustomColours() {
        prefs().edit().putBoolean("use_dynamic_colors", false).putInt("bg_color_idx", 0).putInt("text_color_primary_idx", 2).commit()
        val activity = launch().get()
        activity.ensureAllTabsReady()
        assertEquals(View.VISIBLE, activity.visibilityOf(R.id.row_bg_color))
        assertEquals(View.GONE, activity.visibilityOf(R.id.row_bg_color_custom))
        assertEquals(View.VISIBLE, activity.visibilityOf(R.id.row_text_color_primary_custom))
    }

    @Test
    fun dynamicColoursKeepTheCustomChoice() {
        prefs().edit().putBoolean("use_dynamic_colors", false).putInt("bg_color_idx", 2).commit()
        val activity = launch().get()
        activity.ensureAllTabsReady()
        val dynamic = activity.switchIn(R.id.row_dynamic_colors_toggle)
        dynamic.isChecked = true
        assertEquals(View.GONE, activity.visibilityOf(R.id.row_bg_color_custom))
        dynamic.isChecked = false
        assertEquals(2, prefs().getInt("bg_color_idx", 0))
        assertEquals(View.VISIBLE, activity.visibilityOf(R.id.row_bg_color_custom))
    }

    @Test
    fun aPresetLeavesNoOutlineColourFromTheLastOne() {
        val controller = launch()
        fun tap(label: Int) {
            val activity = controller.get()
            val group = activity.findViewById<ChipGroup>(R.id.preset_chip_group)
            (0 until group.childCount).map { group.getChildAt(it) as Chip }
                .first { it.text.toString() == activity.getString(label) }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        tap(R.string.preset_neon)
        assertEquals(2, prefs().getInt("outline_color_idx", 0))
        tap(R.string.preset_sunset)
        assertEquals(0, prefs().getInt("outline_color_idx", 0))
    }

    @Test
    fun anEnabledWidgetCopyOfKeepAliveBecomesTheGlobalSetting() {
        place(7, 8)
        prefs("_7").edit().putBoolean("keep_alive", true).commit()
        prefs("_8").edit().putBoolean("keep_alive", false).commit()
        StepCounterService.startServiceIfEnabled(context)
        assertTrue(prefs().getBoolean("keep_alive", false))
        assertFalse(prefs("_7").contains("keep_alive"))
        assertFalse(prefs("_8").contains("keep_alive"))
    }

    @Test
    fun openingSettingsAsksForNoKeepAlivePermission() {
        prefs().edit().putBoolean("keep_alive", true).commit()
        val activity = launch().get()
        activity.ensureAllTabsReady()
        assertTrue(activity.switchIn(R.id.row_keep_alive_toggle).isChecked)
        assertNull(shadowOf(activity).lastRequestedPermission)
        // Positive control: turning it on by hand does ask
        activity.switchIn(R.id.row_keep_alive_toggle).isChecked = false
        activity.switchIn(R.id.row_keep_alive_toggle).isChecked = true
        assertNotNull(shadowOf(activity).lastRequestedPermission)
    }

    @Test
    fun pickingDefaultSettingsOpensThemWithOneWidgetPlaced() {
        place(7)
        fun title(id: Int?) = launch(id).get().findViewById<TextView>(R.id.title_app).text.toString()
        val widgetTitle = context.getString(R.string.widget_title_numbered, 7)
        assertEquals(widgetTitle, title(null))
        assertEquals(context.getString(R.string.app_name), title(AppWidgetManager.INVALID_APPWIDGET_ID))
        assertEquals("a removed widget falls back to the only one left", widgetTitle, title(99))
    }

    @Test
    fun rotationKeepsTheSetupPage() {
        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup().also { opened += it }
        controller.get().findViewById<View>(R.id.btn_setup_next).performClick()
        controller.recreate()
        assertEquals(1, controller.get().findViewById<ViewFlipper>(R.id.setup_view_flipper).displayedChild)
    }

    @Test
    fun rotationClosesTheSettingsSearch() {
        val controller = launch()
        controller.get().findViewById<EditText>(R.id.search_settings_input).setText("battery")
        controller.recreate()
        assertEquals("", controller.get().findViewById<EditText>(R.id.search_settings_input).text.toString())
    }

    @Test
    fun aTimedEventFromYesterdayReadsToday() {
        val today = LocalDate.of(2026, 12, 25)
        fun at(date: LocalDate, hour: Int) = date.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val event = CalendarFetcher.EventInfo(1L, "Trip", at(today.minusDays(1), 9), at(today.plusDays(1), 9), true)
        assertEquals(context.getString(R.string.label_today), CalendarFetcher.formatEventTimeText(context, event, today))
    }

    @Test
    fun theReorderListHasOneDragHelper() {
        val activity = launch().get()
        activity.ensureAllTabsReady()
        activity.bindReorderSection()
        assertEquals(1, activity.findViewById<RecyclerView>(R.id.reorder_recycler).itemDecorationCount)
    }

    private fun clockFormats24(index: Int): List<String> {
        Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
        prefs().edit().putInt("time_format_idx", index).putBoolean("show_world_clock", true).commit()
        val root = AwidgetProvider.buildAppWidgetRemoteViews(context, AppWidgetManager.INVALID_APPWIDGET_ID)
            .apply(context, FrameLayout(context))
        return listOf(R.id.clock_time, R.id.text_world_clock).map { root.findViewById<TextClock>(it).format24Hour.toString() }
    }

    @Test
    fun the12HourChoiceWorksOnA24HourPhone() {
        assertEquals(listOf("H:mm", "H:mm"), clockFormats24(0))
        assertEquals(listOf("H:mm", "H:mm"), clockFormats24(1))
        assertEquals(listOf("h:mm", "h:mm a"), clockFormats24(2))
    }

    private fun timeColour(themeMode: Int, bg: Int, opacity: Float): Int {
        prefs().edit().putBoolean("use_dynamic_colors", false).putInt("theme_mode", themeMode).putInt("bg_color_idx", 2)
            .putInt("bg_color_r", bg).putInt("bg_color_g", bg).putInt("bg_color_b", bg).putFloat("bg_opacity", opacity).commit()
        return AwidgetProvider.buildAppWidgetRemoteViews(context, AppWidgetManager.INVALID_APPWIDGET_ID)
            .apply(context, FrameLayout(context)).findViewById<TextClock>(R.id.clock_time).currentTextColor
    }

    @Test
    fun aCustomBackgroundPicksReadableText() {
        val light = 1
        val dark = 2
        val darkText = context.getColor(R.color.widget_text_light)
        val whiteText = context.getColor(R.color.widget_text_dark)
        assertEquals(darkText, timeColour(dark, bg = 255, opacity = 85f))
        assertEquals(whiteText, timeColour(light, bg = 0, opacity = 85f))
        assertEquals("a mostly clear background keeps the theme's choice", whiteText, timeColour(dark, bg = 255, opacity = 49f))
    }

    @Test
    fun presetChipsShowTheirColours() {
        val group = launch().get().findViewById<ChipGroup>(R.id.preset_chip_group)
        val chips = (0 until group.childCount).map { group.getChildAt(it) as Chip }
        assertTrue(chips.isNotEmpty())
        assertTrue(chips.all { it.isChipIconVisible && it.chipIcon != null })
    }
}
