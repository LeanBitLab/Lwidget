package com.leanbitlab.lwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Bundle
import android.util.Log
import android.widget.RemoteViews
import com.leanbitlab.lwidget.render.WidgetRenderer
import com.leanbitlab.lwidget.stats.SystemStatsFetcher
import com.leanbitlab.lwidget.tasks.TasksFetcher
import com.leanbitlab.lwidget.weather.BreezyWeatherFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

enum class UpdateMode {
    FULL, TICK, CALENDAR_ONLY, TASKS_ONLY, EVENTS_PAGE, ALARM_ONLY, STEPS_ONLY
}

class AwidgetProvider : AppWidgetProvider() {

    private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        // Safety net for the one-shot refresh alarm: onUpdate also runs on the 30-minute updatePeriodMillis
        scheduleWork(context)
        StepCounterService.startServiceIfEnabled(context)
        runAsync("onUpdate") {
            for (appWidgetId in appWidgetIds) {
                updateAppWidget(context, appWidgetManager, appWidgetId, UpdateMode.FULL)
            }
        }
    }

    /**
     * Runs [block] off the main thread while holding the broadcast open via goAsync().
     * The broadcast is always released within [ASYNC_BUDGET_MS], even if a data source hangs,
     * so a slow calendar/tasks provider can never push the receiver past the system limit.
     */
    private fun runAsync(tag: String, block: suspend () -> Unit) {
        val pendingResult = goAsync()
        val finished = AtomicBoolean(false)
        fun finishOnce() {
            if (finished.compareAndSet(false, true)) pendingResult.finish()
        }
        receiverScope.launch {
            val work = launch {
                try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.e(TAG, "Error during $tag", e)
                }
            }
            if (withTimeoutOrNull(ASYNC_BUDGET_MS) { work.join() } == null) {
                Log.w(TAG, "$tag exceeded ${ASYNC_BUDGET_MS}ms; releasing broadcast")
            }
            finishOnce()
        }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        StepCounterService.startServiceIfEnabled(context)
        runAsync("onAppWidgetOptionsChanged") {
            updateAppWidget(context, appWidgetManager, appWidgetId, UpdateMode.FULL)
        }
    }

    override fun onEnabled(context: Context) {
        super.onEnabled(context)
        scheduleWork(context)
        StepCounterService.startServiceIfEnabled(context)
    }

    override fun onDisabled(context: Context) {
        super.onDisabled(context)
        cancelWork(context)
        val prefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
        val keepAlive = prefs.getBoolean("keep_alive", false)
        if (!keepAlive) {
            try {
                context.stopService(Intent(context, StepCounterService::class.java))
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping StepCounterService onDisabled", e)
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)

        // Weather arrives only through this broadcast: persist it before rendering
        if (intent.action == ACTION_GENERIC_WEATHER) {
            val weatherJson = intent.getStringExtra(EXTRA_WEATHER_JSON)
            if (weatherJson.isNullOrEmpty()) return
            BreezyWeatherFetcher.saveLatestWeatherData(context, weatherJson)
        }

        // Tap on the Events/Tasks switch: flip this widget's page and redraw just that block
        if (intent.action == ACTION_TOGGLE_EVENTS_PAGE) {
            val widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
            runAsync("toggleEventsPage") {
                val widgetPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$widgetId", Context.MODE_PRIVATE)
                val globalPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
                val current = FallbackPreferences(widgetPrefs, globalPrefs).getInt("events_page", 0)
                widgetPrefs.edit().putInt("events_page", if (current == 1) 0 else 1).apply()
                val appWidgetManager = AppWidgetManager.getInstance(context)
                updateAppWidget(context, appWidgetManager, widgetId, UpdateMode.EVENTS_PAGE)
                // Once the switch animation is done, replace the cached setDisplayedChild with a full render
                // (page by visibility); else every later partial update would replay the animation.
                delay(PAGE_SWITCH_SETTLE_MS)
                updateAppWidget(context, appWidgetManager, widgetId, UpdateMode.FULL)
            }
            return
        }

        val isBootOrReplaced = intent.action in listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON",
            "com.htc.intent.action.QUICKBOOT_POWERON"
        )

        // Ensure service is launched immediately while boot FGS exemption is active
        if (isBootOrReplaced) {
            StepCounterService.startServiceIfEnabled(context)
        }

        if (isBootOrReplaced || intent.action in listOf(
                ACTION_BATTERY_UPDATE,
                StepCounterService.ACTION_STEP_UPDATE,
                Intent.ACTION_PROVIDER_CHANGED,
                AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED,
                ACTION_GENERIC_WEATHER
            )) {
            runAsync("broadcast ${intent.action}") {
                val appWidgetManager = AppWidgetManager.getInstance(context)
                val appWidgetIds = appWidgetManager.getAppWidgetIds(ComponentName(context, AwidgetProvider::class.java))
                when {
                    isBootOrReplaced -> {
                        scheduleWork(context)
                        appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.FULL) }
                    }
                    intent.action == ACTION_BATTERY_UPDATE -> {
                        // Re-arm the one-shot refresh (also pushes it back while the service keeps us fresh)
                        if (appWidgetIds.isNotEmpty()) scheduleWork(context)
                        appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.TICK) }
                    }
                    intent.action == StepCounterService.ACTION_STEP_UPDATE -> {
                        appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.STEPS_ONLY) }
                    }
                    intent.action == AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> {
                        appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.ALARM_ONLY) }
                    }
                    intent.action == Intent.ACTION_PROVIDER_CHANGED -> {
                        val uri = intent.data
                        if (uri != null && uri.authority == "org.tasks") {
                            appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.TASKS_ONLY) }
                        } else {
                            appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.CALENDAR_ONLY) }
                        }
                    }
                    intent.action == ACTION_GENERIC_WEATHER -> {
                        appWidgetIds.forEach { updateAppWidget(context, appWidgetManager, it, UpdateMode.FULL) }
                    }
                }
            }
        }
    }

    private fun cancelWork(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.cancel(refreshAlarmIntent(context))
    }

    companion object {

        private const val TAG = "WidgetLife"

        /** goAsync() broadcasts must finish well inside the ~10s system limit. */
        private const val ASYNC_BUDGET_MS = 8_000L

        /** Longer than the Events/Tasks page animation (events_page_in: 150 ms offset + 170 ms). */
        private const val PAGE_SWITCH_SETTLE_MS = 600L

        /** The refresh alarm's intent; scheduleWork and cancelWork must build the same one. */
        private fun refreshAlarmIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
            context,
            500,
            Intent(context, AwidgetProvider::class.java).apply { action = ACTION_BATTERY_UPDATE },
            PendingIntent.FLAG_IMMUTABLE
        )

        const val DEFAULT_INTERVAL_MINUTES = 5f
        private const val CHARGING_INTERVAL_MS = 60_000L
        private const val ALARM_WINDOW_MS = 60_000L

        /** Time to the next refresh: one minute while charging (the level moves fast and power is free), else the user's interval. */
        internal fun refreshIntervalMillis(context: Context): Long {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING) {
                return CHARGING_INTERVAL_MS
            }
            val prefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            val intervalMinutes = prefs.getFloat("update_interval", DEFAULT_INTERVAL_MINUTES)
            return (intervalMinutes * 60f * 1000f).toLong().coerceAtLeast(60_000L)
        }

        /**
         * Arms the next refresh. Without the keep-alive service this timer is the only thing that updates
         * battery, so it is a one-shot alarm re-armed on every battery update: the widget is at most one
         * interval old. An inexact repeating alarm slipped up to 75% of an interval each cycle.
         * RTC never wakes the phone, so the timer costs nothing while it sleeps.
         */
        fun scheduleWork(context: Context) {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            alarmManager.setWindow(
                AlarmManager.RTC,
                System.currentTimeMillis() + refreshIntervalMillis(context),
                ALARM_WINDOW_MS,
                refreshAlarmIntent(context)
            )
        }

        const val ACTION_TOGGLE_EVENTS_PAGE = "com.leanbitlab.lwidget.ACTION_TOGGLE_EVENTS_PAGE"
        const val ACTION_NOOP = "com.leanbitlab.lwidget.ACTION_NOOP"
        /** Gadgetbridge weather broadcast sent by Breezy Weather; payload is the JSON extra. */
        const val ACTION_GENERIC_WEATHER = "nodomain.freeyourgadget.gadgetbridge.ACTION_GENERIC_WEATHER"
        const val EXTRA_WEATHER_JSON = "WeatherJson"
        const val ACTION_BATTERY_UPDATE = SystemStatsFetcher.ACTION_BATTERY_UPDATE
        const val PERMISSION_READ_TASKS_ORG = TasksFetcher.PERMISSION_READ_TASKS_ORG
        const val PERMISSION_READ_TASKS_ASTRID = TasksFetcher.PERMISSION_READ_TASKS_ASTRID

        fun buildAppWidgetRemoteViews(context: Context, appWidgetId: Int, mode: UpdateMode = UpdateMode.FULL): RemoteViews =
            WidgetRenderer.buildRemoteViews(context, appWidgetId, mode)

        fun updateAppWidget(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, mode: UpdateMode = UpdateMode.FULL) =
            WidgetRenderer.updateAppWidget(context, appWidgetManager, appWidgetId, mode)
    }
}
