package com.leanbitlab.lwidget.render

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap
import com.leanbitlab.lwidget.AwidgetProvider
import com.leanbitlab.lwidget.ColorResolver
import com.leanbitlab.lwidget.FallbackPreferences
import com.leanbitlab.lwidget.MainActivity
import com.leanbitlab.lwidget.R
import com.leanbitlab.lwidget.UpdateMode
import com.leanbitlab.lwidget.calendar.CalendarFetcher
import com.leanbitlab.lwidget.stats.SystemStatsFetcher
import com.leanbitlab.lwidget.tasks.TasksFetcher
import com.leanbitlab.lwidget.weather.BreezyWeatherFetcher
import java.util.concurrent.ConcurrentHashMap

object WidgetRenderer {

    private const val TAG = "WidgetRenderer"

    /** Bolt height relative to the battery text size (roughly the digit cap height). */
    private const val CHARGING_ICON_SCALE = 0.68f

    // Icon height relative to its text size: 16dp beside 18sp weather, 14dp beside 18sp world clock; the other rows use their text size
    private const val WEATHER_ICON_SCALE = 16f / 18f
    private const val WORLD_CLOCK_ICON_SCALE = 14f / 18f

    /** Bitmap sized from the text, so the icon scales with it on all API levels. Full renders and alarm updates only. */
    fun setTextSizedIcon(context: Context, views: RemoteViews, viewId: Int, drawableRes: Int, heightSp: Float) {
        val icon = androidx.core.content.ContextCompat.getDrawable(context, drawableRes) ?: return
        val heightPx = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP, heightSp, context.resources.displayMetrics
        ).toInt().coerceAtLeast(1)
        val widthPx = (heightPx * icon.intrinsicWidth / icon.intrinsicHeight.toFloat()).toInt().coerceAtLeast(1)
        views.setImageViewBitmap(viewId, icon.toBitmap(widthPx, heightPx))
    }

    private data class CacheEntry(val intent: Intent?, val timestamp: Long)
    private val intentCache = ConcurrentHashMap<String, CacheEntry>()
    private const val CACHE_TTL_MS = 60000L // 60 seconds TTL

    fun getLaunchIntent(context: Context, packageName: String): Intent? {
        val cached = intentCache[packageName]
        val now = SystemClock.elapsedRealtime()
        if (cached != null && (now - cached.timestamp < CACHE_TTL_MS)) {
            return cached.intent?.let { Intent(it) }
        }

        val pm = context.packageManager
        val intent = pm.getLaunchIntentForPackage(packageName)
        intentCache[packageName] = CacheEntry(intent?.let { Intent(it) }, now)
        return intent
    }

    fun getBestIntent(context: Context, packages: List<String>, fallback: Intent): Intent {
        val cacheKey = packages.joinToString(",") + "|" + fallback.action
        val cached = intentCache[cacheKey]
        val now = SystemClock.elapsedRealtime()
        if (cached != null && (now - cached.timestamp < CACHE_TTL_MS)) {
            return cached.intent?.let { Intent(it) } ?: fallback
        }

        for (pkg in packages) {
            val intent = getLaunchIntent(context, pkg)
            if (intent != null) {
                intentCache[cacheKey] = CacheEntry(Intent(intent), now)
                return intent
            }
        }
        intentCache[cacheKey] = CacheEntry(Intent(fallback), now)
        return fallback
    }

    /**
     * Which of the shared Events/Tasks block to show. With both on, [page] 0 shows events and 1 shows tasks;
     * with only one on, that one always shows.
     */
    internal fun eventsTasksSelection(showEvents: Boolean, showTasks: Boolean, page: Int): Pair<Boolean, Boolean> =
        Pair(showEvents && (!showTasks || page != 1), showTasks && (!showEvents || page == 1))

    /** Fills both pages of the Events/Tasks block, picks the visible one, and wires the switch and tap action. */
    private fun applyEventsBlock(
        context: Context, views: RemoteViews, appWidgetId: Int,
        showEvents: Boolean, showTasks: Boolean, showEventsNow: Boolean, canSwitch: Boolean,
        sizeEvents: Float, sizeTasks: Float,
        primaryColor: WidgetColor, secondaryColor: WidgetColor, prefs: SharedPreferences
    ) {
        views.setViewVisibility(R.id.events_container, if (showEvents || showTasks) View.VISIBLE else View.GONE)
        if (showEvents) CalendarFetcher.loadCalendarEvents(context, views, sizeEvents, primaryColor, secondaryColor, prefs)
        if (showTasks) TasksFetcher.loadTasks(context, views, sizeTasks, primaryColor)
        showEventsPage(views, showEventsNow)

        // One button pinned to the bottom of the widget; its arrow follows the page.
        val showSwitch = canSwitch && appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID
        views.setViewVisibility(R.id.button_events_switch, if (showSwitch) View.VISIBLE else View.GONE)
        if (showSwitch) {
            applyEventsSwitchArrow(views, showEventsNow)
            secondaryColor.applyColorFilter(views, R.id.button_events_switch)
            val switchIntent = Intent(context, AwidgetProvider::class.java).apply {
                action = AwidgetProvider.ACTION_TOGGLE_EVENTS_PAGE
                data = android.net.Uri.parse("lwidget://widget/$appWidgetId/events_page")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            }
            views.setOnClickPendingIntent(
                R.id.button_events_switch,
                PendingIntent.getBroadcast(context, 12, switchIntent, PendingIntent.FLAG_IMMUTABLE)
            )
        }
        applyEventsTap(context, views, prefs, showEventsNow.not() && showTasks)
    }

    /**
     * Picks the visible page by visibility, never setDisplayedChild: the launcher re-applies every cached
     * action on each partial update (battery, steps, alarm), and ViewFlipper replays its page animation on
     * every setDisplayedChild call, even for the page already showing. Only the tap switch animates
     * (UpdateMode.EVENTS_PAGE); the provider then sends a full update so the cache holds this instead.
     */
    private fun showEventsPage(views: RemoteViews, eventsShowing: Boolean) {
        views.setViewVisibility(R.id.events_page, if (eventsShowing) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.tasks_page, if (eventsShowing) View.GONE else View.VISIBLE)
    }

    /** Down arrow while Events show (Tasks are next), up arrow while Tasks show (back to Events). */
    private fun applyEventsSwitchArrow(views: RemoteViews, eventsShowing: Boolean) {
        views.setImageViewResource(
            R.id.button_events_switch,
            if (eventsShowing) R.drawable.ic_chevron_down else R.drawable.ic_chevron_up
        )
    }

    /** Tapping the block opens Tasks.org while the tasks page is showing, otherwise it fully redraws this widget. */
    /** A tap anywhere on the block opens the Tasks app on the tasks page, else the calendar app (as the date does). */
    private fun applyEventsTap(context: Context, views: RemoteViews, prefs: SharedPreferences, tasksPageShowing: Boolean) {
        val tasksIntent = if (tasksPageShowing) getLaunchIntent(context, "org.tasks") else null
        val tapIntent = if (tasksIntent != null) {
            PendingIntent.getActivity(context, 11, tasksIntent, PendingIntent.FLAG_IMMUTABLE)
        } else {
            calendarPendingIntent(context, prefs)
        }
        views.setOnClickPendingIntent(R.id.events_container, tapIntent)
    }

    // Calendar Click Action (Issue #55)
    private fun calendarPendingIntent(context: Context, prefs: SharedPreferences): PendingIntent {
        val selectedCalPkg = prefs.getString("calendar_app_package", "default") ?: "default"
        val calendarPackages = listOf("org.fossify.calendar", "com.simplemobiletools.calendar", "com.google.android.calendar", "com.android.calendar")
        val baseCalIntent = Intent(Intent.ACTION_VIEW).apply {
            data = android.net.Uri.parse("content://com.android.calendar/time")
            flags = Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val calendarIntent = if (selectedCalPkg != "default") {
            getLaunchIntent(context, selectedCalPkg)
                ?: getBestIntent(context, calendarPackages, baseCalIntent)
        } else {
            getBestIntent(context, calendarPackages, baseCalIntent)
        }
        return PendingIntent.getActivity(context, 1, calendarIntent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun getLayout(fontIdx: Int): Int {
        return when (fontIdx) {
            1 -> R.layout.widget_layout_serif
            2 -> R.layout.widget_layout_mono
            3 -> R.layout.widget_layout_cursive
            4 -> R.layout.widget_layout_condensed
            5 -> R.layout.widget_layout_condensed_light
            6 -> R.layout.widget_layout_light
            7 -> R.layout.widget_layout_medium
            8 -> R.layout.widget_layout_black
            9 -> R.layout.widget_layout_thin
            10 -> R.layout.widget_layout_smallcaps
            else -> R.layout.widget_layout
        }
    }

    fun buildRemoteViews(context: Context, appWidgetId: Int, mode: UpdateMode = UpdateMode.FULL): RemoteViews {
        val globalPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
        val prefs = if (appWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            val wPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$appWidgetId", Context.MODE_PRIVATE)
            FallbackPreferences(wPrefs, globalPrefs)
        } else {
            globalPrefs
        }

        val showTime = prefs.getBoolean("show_time", true)
        val sizeTime = prefs.getFloat("size_time", 56f)

        val showDate = prefs.getBoolean("show_date", true)
        val sizeDate = prefs.getFloat("size_date", 16f)

        val showBattery = prefs.getBoolean("show_battery", true)
        val sizeBattery = prefs.getFloat("size_battery", 32f)

        val showTemp = prefs.getBoolean("show_temp", false)
        val sizeTemp = prefs.getFloat("size_temp", 18f)

        val showWeatherCondition = prefs.getBoolean("show_weather_condition", false)
        val sizeWeather = prefs.getFloat("size_weather", 18f)
        val boldWeather = prefs.getBoolean("bold_weather", false)

        var showEvents = prefs.getBoolean("show_events", false)
        if (showEvents && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            showEvents = false
        }
        val sizeEvents = prefs.getFloat("size_events", 14f)

        val showWeatherIconOnly = prefs.getBoolean("show_weather_icon_only", false)

        val useDynamicColors = prefs.getBoolean("use_dynamic_colors", true)

        val isSystemInNightMode = (android.content.res.Resources.getSystem().configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        val themeMode = prefs.getInt("theme_mode", if (prefs.getBoolean("use_system_theme", true)) 0 else 2)

        val isS = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val dynamic = useDynamicColors && isS
        val bgColorIdx = prefs.getInt("bg_color_idx", 0)
        val bgOpacity = prefs.getFloat("bg_opacity", 85f)
        fun rgbPref(prefix: String) =
            Color.rgb(prefs.getInt("${prefix}_r", 255), prefs.getInt("${prefix}_g", 255), prefs.getInt("${prefix}_b", 255))

        // A custom background decides between the light and dark text set itself, whatever the theme says.
        // Above 0.179 luminance black text has the better contrast; a mostly clear one shows the wallpaper instead.
        val customBgIsLight = if (!dynamic && bgColorIdx == 2 && bgOpacity >= 50f) {
            androidx.core.graphics.ColorUtils.calculateLuminance(rgbPref("bg_color")) > 0.179
        } else null

        val useLightTheme = customBgIsLight ?: when (themeMode) {
            0 -> !isSystemInNightMode
            1 -> true
            2 -> false
            else -> !isSystemInNightMode
        }
        // Follow-system colors use night-qualified resources the launcher resolves at draw time
        val followSystem = customBgIsLight == null && themeMode != 1 && themeMode != 2

        val timeFormatIdx = prefs.getInt("time_format_idx", 0)
        val dateFormatIdx = prefs.getInt("date_format_idx", 0)

        var showData = prefs.getBoolean("show_data_usage", false)
        if (showData && !SystemStatsFetcher.hasUsageStatsPermission(context)) {
            showData = false
        }
        val sizeData = prefs.getFloat("size_data", 14f)

        val showWorldClock = prefs.getBoolean("show_world_clock", false)
        val sizeWorldClock = prefs.getFloat("size_world_clock", 18f)
        val worldClockZoneStr = prefs.getString("world_clock_zone_str", "UTC") ?: "UTC"

        val showNextAlarm = prefs.getBoolean("show_next_alarm", true)
        val sizeNextAlarm = prefs.getFloat("size_next_alarm", 14f)

        val showStorage = prefs.getBoolean("show_storage", false)
        val sizeStorage = prefs.getFloat("size_storage", 14f)

        val showRam = prefs.getBoolean("show_ram", false)
        val sizeRam = prefs.getFloat("size_ram", 14f)

        var showScreenTime = prefs.getBoolean("show_screen_time", false)
        if (showScreenTime && !SystemStatsFetcher.hasUsageStatsPermission(context)) {
            showScreenTime = false
        }
        val sizeScreenTime = prefs.getFloat("size_screen_time", 14f)

        var showSteps = prefs.getBoolean("show_steps", false)
        if (showSteps && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val actPerm = androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACTIVITY_RECOGNITION)
            if (actPerm != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                showSteps = false
            }
        }
        val sizeSteps = prefs.getFloat("size_steps", 14f)

        var showTasks = prefs.getBoolean("show_tasks", false)
        if (showTasks) {
            val hasPerm = context.checkSelfPermission(TasksFetcher.PERMISSION_READ_TASKS_ORG) == android.content.pm.PackageManager.PERMISSION_GRANTED ||
                    context.checkSelfPermission(TasksFetcher.PERMISSION_READ_TASKS_ASTRID) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!hasPerm) {
                showTasks = false
            }
        }
        val sizeTasks = prefs.getFloat("size_tasks", 14f)

        // Events and Tasks share one block. When both are on, the saved page decides which one shows.
        val (showEventsNow, showTasksNow) = eventsTasksSelection(showEvents, showTasks, prefs.getInt("events_page", 0))
        val canSwitchEventsTasks = showEvents && showTasks

        val fontStyle = prefs.getInt("font_style", 0)
        val textColorPrimaryIdx = prefs.getInt("text_color_primary_idx", 0)
        val textColorSecondaryIdx = prefs.getInt("text_color_secondary_idx", 0)

        val layoutId = getLayout(fontStyle)

        /** A light/dark color role; "follow system" hands the launcher the night-qualified resource. */
        fun role(light: Int, dark: Int, auto: Int) = WidgetColor(
            context.getColor(if (useLightTheme) light else dark),
            ColorResolver.themed(light, dark, auto, useLightTheme, followSystem)
        )
        fun systemColor(res: Int) = WidgetColor(context.getColor(res), res)
        fun prefRgb(prefix: String) = WidgetColor(rgbPref(prefix))

        val dateColorIdx = prefs.getInt("date_color_idx", 0)
        val dateColor = when {
            dynamic -> role(R.color.widget_dyn_date_light, R.color.widget_dyn_date_dark, R.color.widget_dyn_date_auto)
            dateColorIdx == 2 -> prefRgb("date_color")
            dateColorIdx == 1 -> if (isS) systemColor(android.R.color.system_accent2_500) else WidgetColor(context.getColor(R.color.widget_fallback_yellow))
            else -> role(R.color.widget_date_light, R.color.widget_date_dark, R.color.widget_date_auto)
        }

        // The next alarm sits on the date line: a chosen date color colors it too, else it keeps its own tint.
        val alarmColor = when {
            dynamic -> role(R.color.widget_dyn_alarm_light, R.color.widget_dyn_alarm_dark, R.color.widget_dyn_alarm_auto)
            dateColorIdx == 1 || dateColorIdx == 2 -> dateColor
            else -> role(R.color.widget_alarm_light, R.color.widget_alarm_dark, R.color.widget_alarm_auto)
        }

        // Branching for partial TICK/event updates
        if (mode == UpdateMode.STEPS_ONLY) {
            val stepViews = RemoteViews(context.packageName, layoutId)
            if (showSteps) SystemStatsFetcher.loadStepCount(context, stepViews, prefs)
            return stepViews
        } else if (mode == UpdateMode.TICK) {
            val tickViews = RemoteViews(context.packageName, layoutId)
            SystemStatsFetcher.updateBatteryAndTemp(context, tickViews, prefs, showBattery, showTemp)
            if (showSteps) SystemStatsFetcher.loadStepCount(context, tickViews, prefs)
            if (showScreenTime) SystemStatsFetcher.updateScreenTime(context, tickViews, prefs)
            if (showData) SystemStatsFetcher.updateDataUsage(context, tickViews, prefs)
            if (showStorage) SystemStatsFetcher.updateStorageStats(context, tickViews, prefs)
            if (showRam) SystemStatsFetcher.updateRamStats(context, tickViews, prefs)
            return tickViews
        } else if (mode == UpdateMode.CALENDAR_ONLY) {
            val calViews = RemoteViews(context.packageName, layoutId)
            val primaryColor = ColorResolver.resolveWidgetColor(context, prefs, useDynamicColors, textColorPrimaryIdx, isPrimary = true, isLight = useLightTheme, followSystem = followSystem)
            val secondaryColor = ColorResolver.resolveWidgetColor(context, prefs, useDynamicColors, textColorSecondaryIdx, isPrimary = false, isLight = useLightTheme, followSystem = followSystem)
            if (showEvents) CalendarFetcher.loadCalendarEvents(context, calViews, sizeEvents, primaryColor, secondaryColor, prefs)
            return calViews
        } else if (mode == UpdateMode.TASKS_ONLY) {
            val taskViews = RemoteViews(context.packageName, layoutId)
            val primaryColor = ColorResolver.resolveWidgetColor(context, prefs, useDynamicColors, textColorPrimaryIdx, isPrimary = true, isLight = useLightTheme, followSystem = followSystem)
            if (showTasks) TasksFetcher.loadTasks(context, taskViews, sizeTasks, primaryColor)
            return taskViews
        } else if (mode == UpdateMode.EVENTS_PAGE) {
            // Only the page changes: both pages already hold their own lines. setDisplayedChild plays the
            // switch animation; the provider follows up with a full update so ticks do not replay it.
            val pageViews = RemoteViews(context.packageName, layoutId)
            pageViews.setDisplayedChild(R.id.events_flipper, if (showEventsNow) 0 else 1)
            applyEventsSwitchArrow(pageViews, showEventsNow)
            applyEventsTap(context, pageViews, prefs, showTasksNow)
            return pageViews
        } else if (mode == UpdateMode.ALARM_ONLY) {
            val alarmViews = RemoteViews(context.packageName, layoutId)
            if (showNextAlarm) SystemStatsFetcher.loadNextAlarm(context, alarmViews, sizeNextAlarm, alarmColor, prefs, showDate || showWorldClock)
            return alarmViews
        }

        // Full render only: partial updates above never touch weather, so skip the JSON parse
        val bweather = if (showWeatherCondition) {
            com.leanbitlab.lwidget.weather.BreezyWeatherFetcher.fetchLocalWeather(context)
        } else null

        val views = RemoteViews(context.packageName, layoutId)

        // Background & Outline
        views.setImageViewResource(R.id.widget_background, R.drawable.widget_bg_fill)

        val bgColor = when {
            dynamic -> role(R.color.widget_dyn_bg_light, R.color.widget_dyn_bg_dark, R.color.widget_dyn_bg_auto)
            bgColorIdx == 1 -> if (isS) systemColor(android.R.color.system_accent1_500) else WidgetColor(context.getColor(R.color.widget_fallback_cyan))
            bgColorIdx == 2 -> prefRgb("bg_color")
            else -> role(R.color.widget_bg_light, R.color.widget_bg_dark, R.color.widget_bg_auto)
        }
        bgColor.applyImageTint(views, R.id.widget_background)

        val alpha255 = (bgOpacity * 255 / 100).toInt().coerceIn(0, 255)
        views.setInt(R.id.widget_background, "setImageAlpha", alpha255)

        val outlineColorIdx = prefs.getInt("outline_color_idx", 0)
        val showOutline = prefs.getBoolean("show_outline", false)
        val outlineColor = when {
            dynamic -> role(R.color.widget_dyn_outline_light, R.color.widget_dyn_outline_dark, R.color.widget_dyn_outline_auto)
            outlineColorIdx == 1 -> if (isS) systemColor(android.R.color.system_accent1_500) else WidgetColor(context.getColor(R.color.widget_fallback_cyan))
            outlineColorIdx == 2 -> prefRgb("outline_color")
            else -> role(R.color.widget_outline_light, R.color.widget_outline, R.color.widget_outline_auto)
        }
        views.setImageViewResource(R.id.widget_outline, R.drawable.widget_bg_outline)
        views.setViewVisibility(R.id.widget_outline, if (showOutline) View.VISIBLE else View.GONE)
        outlineColor.applyImageTint(views, R.id.widget_outline)
        views.setInt(R.id.widget_outline, "setImageAlpha", 255)

        val primaryColor = ColorResolver.resolveWidgetColor(context, prefs, useDynamicColors, textColorPrimaryIdx, true, useLightTheme, followSystem)
        val secondaryColor = ColorResolver.resolveWidgetColor(context, prefs, useDynamicColors, textColorSecondaryIdx, false, useLightTheme, followSystem)



        // Apply Time
        val timeVisible = showTime || showWorldClock
        views.setViewVisibility(R.id.time_container, if (timeVisible) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.clock_time, if (showTime) View.VISIBLE else View.GONE)
        views.setTextViewTextSize(R.id.clock_time, android.util.TypedValue.COMPLEX_UNIT_SP, sizeTime)
        primaryColor.applyTextColor(views, R.id.clock_time)

        val (timeFormat12, timeFormat24) = when (timeFormatIdx) {
            0 -> "h:mm" to "H:mm"
            1 -> "H:mm" to "H:mm"
            else -> "h:mm" to "h:mm"
        }
        views.setCharSequence(R.id.clock_time, "setFormat12Hour", timeFormat12)
        views.setCharSequence(R.id.clock_time, "setFormat24Hour", timeFormat24)

        if (showWorldClock) {
            setTextSizedIcon(context, views, R.id.icon_world_clock, R.drawable.ic_world, sizeWorldClock * WORLD_CLOCK_ICON_SCALE)
            SystemStatsFetcher.loadWorldClock(views, sizeWorldClock, secondaryColor, worldClockZoneStr, timeFormatIdx)
        } else {
            views.setViewVisibility(R.id.layout_world_clock, View.GONE)
        }

        // Apply Date
        val dateVisible = showDate || showNextAlarm || showWorldClock
        views.setViewVisibility(R.id.date_container, if (dateVisible) View.VISIBLE else View.GONE)
        views.setViewVisibility(R.id.clock_date, if (showDate) View.VISIBLE else View.GONE)
        views.setTextViewTextSize(R.id.clock_date, android.util.TypedValue.COMPLEX_UNIT_SP, sizeDate)
        dateColor.applyTextColor(views, R.id.clock_date)

        val (dateFormat12, dateFormat24) = when (dateFormatIdx) {
            0 -> "EEEE, MMMM dd" to "EEEE, MMMM dd"
            1 -> "EEE, MMM dd" to "EEE, MMM dd"
            2 -> "dd/MM/yyyy" to "dd/MM/yyyy"
            else -> "EEEE, MMMM dd" to "EEEE, MMMM dd"
        }
        views.setCharSequence(R.id.clock_date, "setFormat12Hour", dateFormat12)
        views.setCharSequence(R.id.clock_date, "setFormat24Hour", dateFormat24)

        // Apply Battery & Temp
        views.setViewVisibility(R.id.layout_battery, if (showBattery) View.VISIBLE else View.GONE)
        views.setTextViewTextSize(R.id.text_battery, android.util.TypedValue.COMPLEX_UNIT_SP, sizeBattery)
        if (showBattery) {
            setTextSizedIcon(context, views, R.id.icon_charging, R.drawable.ic_charging, sizeBattery * CHARGING_ICON_SCALE)
            secondaryColor.applyColorFilter(views, R.id.icon_charging)
        }
        views.setViewVisibility(R.id.text_temp, if (showTemp) View.VISIBLE else View.GONE)
        views.setTextViewTextSize(R.id.text_temp, android.util.TypedValue.COMPLEX_UNIT_SP, sizeTemp)
        secondaryColor.applyTextColor(views, R.id.text_battery)
        secondaryColor.applyTextColor(views, R.id.text_temp)

        SystemStatsFetcher.updateBatteryAndTemp(context, views, prefs, showBattery, showTemp)

        // Weather Condition
        val warning = bweather?.let { BreezyWeatherFetcher.firstWarning(it) }
        val showWeather = bweather != null && (warning != null || !BreezyWeatherFetcher.isStale(bweather))
        views.setViewVisibility(R.id.layout_weather_condition, if (showWeather) View.VISIBLE else View.GONE)
        if (showWeather && bweather != null) {
            var weatherCode = bweather.currentConditionCode
            var weatherText = bweather.currentCondition
            var hasWarning = false

            warning?.let { (forecast, dayOffset) ->
                val fCode = forecast.conditionCode ?: return@let
                hasWarning = true
                weatherCode = fCode
                val dayName = java.time.LocalDate.now().plusDays(dayOffset.toLong())
                    .dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
                fun dayRes(todayRes: Int, tomorrowRes: Int, onRes: Int) = when (dayOffset) {
                    0 -> context.getString(todayRes)
                    1 -> context.getString(tomorrowRes)
                    else -> context.getString(onRes, dayName)
                }
                val precipString = if (forecast.precipProbability != null && forecast.precipProbability > 0) "${forecast.precipProbability}% " else ""
                val conditionWarning = when (fCode) {
                    in BreezyWeatherFetcher.RAIN_CODES -> dayRes(R.string.weather_rain_today, R.string.weather_rain_tomorrow, R.string.weather_rain_on)
                    in BreezyWeatherFetcher.SNOW_CODES -> dayRes(R.string.weather_snow_today, R.string.weather_snow_tomorrow, R.string.weather_snow_on)
                    else -> dayRes(R.string.weather_storm_today, R.string.weather_storm_tomorrow, R.string.weather_storm_on)
                }
                weatherText = "$precipString$conditionWarning"
            }

            var conditionText = weatherText
            if (conditionText.isNullOrEmpty()) {
                conditionText = context.getString(R.string.weather_unknown)
            }

            val weatherDrawableRes = when (weatherCode) {
                800 -> R.drawable.ic_weather_sunny
                801, 802 -> R.drawable.ic_weather_partly_cloudy
                803, 804 -> R.drawable.ic_weather_cloudy
                in BreezyWeatherFetcher.RAIN_CODES -> R.drawable.ic_weather_rainy
                in BreezyWeatherFetcher.SNOW_CODES -> R.drawable.ic_weather_snowy
                771 -> R.drawable.ic_weather_windy
                741 -> R.drawable.ic_weather_foggy
                751 -> R.drawable.ic_weather_mist
                in BreezyWeatherFetcher.STORM_CODES -> R.drawable.ic_weather_thunderstorm
                else -> R.drawable.ic_weather_cloudy
            }

            setTextSizedIcon(context, views, R.id.icon_weather, weatherDrawableRes, sizeWeather * WEATHER_ICON_SCALE)
            secondaryColor.applyColorFilter(views, R.id.icon_weather)
            views.setViewVisibility(R.id.icon_weather, View.VISIBLE)

            if (showWeatherIconOnly && !hasWarning) {
                views.setViewVisibility(R.id.text_weather_condition, View.GONE)
            } else {
                views.setViewVisibility(R.id.text_weather_condition, View.VISIBLE)
                val weatherSpan = android.text.SpannableString(conditionText)
                if (hasWarning) {
                    val lastSpaceIdx = conditionText.lastIndexOf(' ')
                    val onSpaceIdx = conditionText.lastIndexOf(" on ")
                    val shrinkStartIndex = if (onSpaceIdx != -1) onSpaceIdx else lastSpaceIdx
                    if (shrinkStartIndex != -1 && shrinkStartIndex < weatherSpan.length) {
                        weatherSpan.setSpan(android.text.style.RelativeSizeSpan(0.75f), shrinkStartIndex, weatherSpan.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                }
                if (boldWeather) weatherSpan.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, weatherSpan.length, android.text.Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                views.setTextViewText(R.id.text_weather_condition, weatherSpan)
                views.setTextViewTextSize(R.id.text_weather_condition, android.util.TypedValue.COMPLEX_UNIT_SP, sizeWeather)
                secondaryColor.applyTextColor(views, R.id.text_weather_condition)
            }

            val launchIntent = getLaunchIntent(context, "org.breezyweather")
            if (launchIntent != null) {
                val pendingIntent = PendingIntent.getActivity(context, 0, launchIntent, PendingIntent.FLAG_IMMUTABLE)
                views.setOnClickPendingIntent(R.id.layout_weather_condition, pendingIntent)
                views.setOnClickPendingIntent(R.id.text_weather_condition, pendingIntent)
            }
        }

        // Data Usage
        views.setViewVisibility(R.id.text_data_usage, if (showData) View.VISIBLE else View.GONE)
        if (showData) {
            views.setTextViewTextSize(R.id.text_data_usage, android.util.TypedValue.COMPLEX_UNIT_SP, sizeData)
            secondaryColor.applyTextColor(views, R.id.text_data_usage)
            SystemStatsFetcher.updateDataUsage(context, views, prefs)
        }

        // Storage
        views.setViewVisibility(R.id.text_storage, if (showStorage) View.VISIBLE else View.GONE)
        if (showStorage) {
            views.setTextViewTextSize(R.id.text_storage, android.util.TypedValue.COMPLEX_UNIT_SP, sizeStorage)
            secondaryColor.applyTextColor(views, R.id.text_storage)
            SystemStatsFetcher.updateStorageStats(context, views, prefs)
        }

        // RAM
        views.setViewVisibility(R.id.text_ram, if (showRam) View.VISIBLE else View.GONE)
        if (showRam) {
            views.setTextViewTextSize(R.id.text_ram, android.util.TypedValue.COMPLEX_UNIT_SP, sizeRam)
            secondaryColor.applyTextColor(views, R.id.text_ram)
            SystemStatsFetcher.updateRamStats(context, views, prefs)
        }

        // Step Counter
        views.setViewVisibility(R.id.layout_steps, if (showSteps) View.VISIBLE else View.GONE)
        if (showSteps) {
            views.setTextViewTextSize(R.id.text_steps, android.util.TypedValue.COMPLEX_UNIT_SP, sizeSteps)
            secondaryColor.applyTextColor(views, R.id.text_steps)
            setTextSizedIcon(context, views, R.id.icon_steps, R.drawable.ic_steps, sizeSteps)
            secondaryColor.applyColorFilter(views, R.id.icon_steps)
            SystemStatsFetcher.loadStepCount(context, views, prefs)
        }

        // Screen Time
        views.setViewVisibility(R.id.layout_screen_time, if (showScreenTime) View.VISIBLE else View.GONE)
        if (showScreenTime) {
            views.setTextViewTextSize(R.id.text_screen_time, android.util.TypedValue.COMPLEX_UNIT_SP, sizeScreenTime)
            secondaryColor.applyTextColor(views, R.id.text_screen_time)
            setTextSizedIcon(context, views, R.id.icon_screen_time, R.drawable.ic_time, sizeScreenTime)
            secondaryColor.applyColorFilter(views, R.id.icon_screen_time)
            SystemStatsFetcher.updateScreenTime(context, views, prefs)
        }

        // Dynamic Spacing Logic for Both Sides
        fun dpToPx(dp: Float): Int = (dp * context.resources.displayMetrics.density).toInt()

        val paddingVal = prefs.getFloat("widget_padding", 24f)
        val basePadding = dpToPx(paddingVal)
        views.setViewPadding(R.id.inner_container, basePadding, 0, basePadding, basePadding)

        // Left Side Padding
        if (showTime || showWorldClock) {
            val size = if (showTime) sizeTime else sizeWorldClock
            val intrinsicGap = size * 0.18f
            views.setViewPadding(R.id.time_container, 0, maxOf(0, dpToPx(paddingVal - intrinsicGap)), 0, 0)
            views.setViewPadding(R.id.date_container, 0, 0, 0, 0)
        } else if (showDate || showNextAlarm) {
            views.setViewPadding(R.id.time_container, 0, 0, 0, 0)
            val size = if (showDate) sizeDate else sizeNextAlarm
            val intrinsicGap = size * 0.18f
            views.setViewPadding(R.id.date_container, 0, maxOf(0, dpToPx(paddingVal - intrinsicGap)), 0, 0)
        } else {
            views.setViewPadding(R.id.time_container, 0, 0, 0, 0)
            views.setViewPadding(R.id.date_container, 0, 0, 0, 0)
        }

        val eventsVisible = showEvents || showTasks
        val leftHasContent = (showTime || showWorldClock || showDate || showNextAlarm)
        if (eventsVisible) {
            val topMargin = if (leftHasContent) dpToPx(8f) else {
                val size = if (showEventsNow) sizeEvents else sizeTasks
                val intrinsicGap = size * 0.18f
                maxOf(0, dpToPx(paddingVal - intrinsicGap))
            }
            views.setViewPadding(R.id.events_container, 0, topMargin, 0, 0)
        }

        // Right Side Stack
        data class StackEntry(val viewId: Int, val isVisible: Boolean, val size: Float, val key: String)

        val allRightItems = listOf(
            StackEntry(R.id.layout_battery, showBattery, sizeBattery, "show_battery"),
            StackEntry(R.id.text_temp, showTemp, sizeTemp, "show_temp"),
            StackEntry(R.id.layout_weather_condition, showWeather, sizeWeather, "show_weather_condition"),
            StackEntry(R.id.text_data_usage, showData, sizeData, "show_data_usage"),
            StackEntry(R.id.text_storage, showStorage, sizeStorage, "show_storage"),
            StackEntry(R.id.text_ram, showRam, sizeRam, "show_ram"),
            StackEntry(R.id.layout_steps, showSteps, sizeSteps, "show_steps"),
            StackEntry(R.id.layout_screen_time, showScreenTime, sizeScreenTime, "show_screen_time")
        )

        val savedOrder = prefs.getString("widget_right_column_order", "")
        val rightStack = if (savedOrder.isNullOrEmpty()) {
            allRightItems
        } else {
            val orderKeys = savedOrder.split(",")
            val ordered = orderKeys.mapNotNull { k -> allRightItems.find { it.key == k } }
            val remaining = allRightItems.filter { item -> item.key !in orderKeys }
            ordered + remaining
        }

        val rightDp = context.resources.displayMetrics.density
        var currentTextY = paddingVal
        var isFirstVisible = true
        for (entry in rightStack) {
            if (entry.isVisible) {
                val itemHeight = when {
                    entry.size >= 40f -> entry.size * 1.15f
                    entry.size >= 18f -> entry.size * 1.25f
                    else -> entry.size * 1.32f
                }
                val intrinsicTopTrim = if (isFirstVisible) entry.size * 0.15f else 0f
                val topPaddingDp = maxOf(0f, currentTextY - intrinsicTopTrim)
                if (isFirstVisible) {
                    isFirstVisible = false
                }
                val topPaddingPx = (topPaddingDp * rightDp).toInt()
                views.setViewPadding(entry.viewId, 0, topPaddingPx, 0, 0)
                currentTextY += itemHeight + 3f
            }
        }

        // Clock Click Action
        val selectedClockPkg = prefs.getString("clock_app_package", "default") ?: "default"
        val alarmIntent = if (selectedClockPkg != "default") {
            getLaunchIntent(context, selectedClockPkg)
                ?: getBestIntent(context, listOf("com.android.deskclock", "com.google.android.deskclock", "com.simplemobiletools.clock", "org.fossify.clock"), Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
        } else {
            val clockPackages = listOf("com.android.deskclock", "com.google.android.deskclock", "com.simplemobiletools.clock", "org.fossify.clock")
            getBestIntent(context, clockPackages, Intent(android.provider.AlarmClock.ACTION_SHOW_ALARMS))
        }
        val alarmPendingIntent = PendingIntent.getActivity(context, 0, alarmIntent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.clock_time, alarmPendingIntent)

        views.setOnClickPendingIntent(R.id.clock_date, calendarPendingIntent(context, prefs))

        val batteryIntent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
        val batteryPendingIntent = PendingIntent.getActivity(context, 2, batteryIntent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.layout_battery, batteryPendingIntent)
        views.setOnClickPendingIntent(R.id.text_temp, batteryPendingIntent)

        val storageIntent = Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
        val storagePendingIntent = PendingIntent.getActivity(context, 3, storageIntent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.text_storage, storagePendingIntent)

        val ramPendingIntent = PendingIntent.getActivity(context, 10, Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS), PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.text_ram, ramPendingIntent)

        val dataIntent = Intent(android.provider.Settings.ACTION_DATA_USAGE_SETTINGS)
        val dataPendingIntent = PendingIntent.getActivity(context, 4, dataIntent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.text_data_usage, dataPendingIntent)

        // Events or Tasks (one block; a small switch flips between them when both are on)
        applyEventsBlock(context, views, appWidgetId, showEvents, showTasks, showEventsNow, canSwitchEventsTasks, sizeEvents, sizeTasks, primaryColor, secondaryColor, prefs)

        // Next Alarm
        views.setViewVisibility(R.id.layout_next_alarm, if (showNextAlarm) View.VISIBLE else View.GONE)
        if (showNextAlarm) {
            SystemStatsFetcher.loadNextAlarm(context, views, sizeNextAlarm, alarmColor, prefs, showDate || showWorldClock)
        }
        views.setOnClickPendingIntent(R.id.layout_next_alarm, alarmPendingIntent)

        val settingsIntent = Intent(context, MainActivity::class.java).apply {
            putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
            data = android.net.Uri.parse("lwidget://widget/$appWidgetId")
        }
        val settingsPendingIntent = PendingIntent.getActivity(context, appWidgetId, settingsIntent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.widget_root, settingsPendingIntent)

        return views
    }

    fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, mode: UpdateMode = UpdateMode.FULL) {
        val views = buildRemoteViews(context, appWidgetId, mode)
        if (mode == UpdateMode.FULL) {
            appWidgetManager.updateAppWidget(appWidgetId, views)
        } else {
            appWidgetManager.partiallyUpdateAppWidget(appWidgetId, views)
        }
    }
}
