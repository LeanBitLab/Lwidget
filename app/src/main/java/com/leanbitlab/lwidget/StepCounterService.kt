package com.leanbitlab.lwidget

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

class StepCounterService : Service(), SensorEventListener {

    private lateinit var sensorManager: SensorManager
    private var stepSensor: Sensor? = null
    
    private lateinit var prefs: SharedPreferences
    private var lastTotalSteps: Float = 0f
    private var baselineSteps: Float = 0f
    private var stepDate: String = ""
    private var isReceiverRegistered = false

    private var lastBroadcastSteps: Float = 0f
    private var lastBroadcastTimeMs: Long = 0L
    private var hasPendingUpdate: Boolean = false
    private var lastPersistMs: Long = 0L
    private var lastBatteryPct: Int = -1
    private var lastBatteryTemp: Int = -1
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val flushRunnable = Runnable {
        flushStepUpdate()
    }

    private val updateReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val level = intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
                    val pct = if (scale > 0) (level * 100 / scale.toFloat()).toInt() else -1
                    val temp = intent.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -1)
                    val tempTenths = if (temp != -1) temp / 10 else -1

                    // Only broadcast if battery percentage or integer temperature actually changed
                    if (pct != lastBatteryPct || tempTenths != lastBatteryTemp) {
                        lastBatteryPct = pct
                        lastBatteryTemp = tempTenths
                        val updateIntent = Intent(context, AwidgetProvider::class.java).apply {
                            this.action = AwidgetProvider.ACTION_BATTERY_UPDATE
                        }
                        context.sendBroadcast(updateIntent)
                    }
                }
                Intent.ACTION_TIME_TICK -> {
                    val updateIntent = Intent(context, AwidgetProvider::class.java).apply {
                        this.action = AwidgetProvider.ACTION_BATTERY_UPDATE
                    }
                    context.sendBroadcast(updateIntent)
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Instantly sync step count when user turns on the screen
                    if (hasPendingUpdate || lastBroadcastSteps != lastTotalSteps) {
                        flushStepUpdate()
                    }
                }
            }
        }
    }
    
    companion object {
        const val CHANNEL_ID = "StepCounterChannel"
        const val NOTIFICATION_ID = 42100
        const val ACTION_STEP_UPDATE = "com.leanbitlab.lwidget.ACTION_STEP_UPDATE"
        private const val PERSIST_INTERVAL_MS = 60_000L

        /**
         * Keep-alive used to be saved per widget too. An enabled copy counts as "on" globally;
         * then the copies go, so a stale one can no longer override the switch.
         */
        private fun mergeKeepAliveCopies(context: Context) {
            val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, AwidgetProvider::class.java))
            for (id in ids) {
                val widgetPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$id", Context.MODE_PRIVATE)
                if (!widgetPrefs.contains("keep_alive")) continue
                if (widgetPrefs.getBoolean("keep_alive", false)) {
                    context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
                        .edit().putBoolean("keep_alive", true).apply()
                }
                widgetPrefs.edit().remove("keep_alive").apply()
            }
        }

        /**
         * The prefs each placed widget renders with (its own file, falling back to global),
         * or just global when no widget is placed (the settings screen then edits global).
         */
        private fun renderedPrefs(context: Context): List<SharedPreferences> {
            val globalPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            val ids = AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, AwidgetProvider::class.java))
            if (ids.isEmpty()) return listOf(globalPrefs)
            return ids.map { id ->
                FallbackPreferences(context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$id", Context.MODE_PRIVATE), globalPrefs)
            }
        }

        fun isStepOrKeepAliveEnabled(context: Context): Boolean {
            val globalPrefs = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            return globalPrefs.getBoolean("keep_alive", false) ||
                isStepsVisibleAnywhere(context)
        }

        fun isStepsVisibleAnywhere(context: Context): Boolean =
            renderedPrefs(context).any { it.getBoolean("show_steps", false) }

        private fun hasActivityPermission(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACTIVITY_RECOGNITION) == android.content.pm.PackageManager.PERMISSION_GRANTED

        /**
         * Whether the foreground service may run. It uses the health FGS type, which Android 14+
         * refuses without ACTIVITY_RECOGNITION (SecurityException), even for keep-alive alone.
         * Before 14, keep-alive can run without it; steps never can.
         */
        fun canStart(context: Context): Boolean {
            if (!isStepOrKeepAliveEnabled(context)) return false
            if (hasActivityPermission(context)) return true
            val keepAlive = context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
                .getBoolean("keep_alive", false)
            return keepAlive && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        }

        /** Runtime permissions still missing for keep-alive's foreground service. */
        fun missingKeepAlivePermissions(context: Context): Array<String> = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !hasActivityPermission(context)) {
                add(android.Manifest.permission.ACTIVITY_RECOGNITION)
            }
        }.toTypedArray()

        fun startServiceIfEnabled(context: Context) {
            mergeKeepAliveCopies(context)
            if (!canStart(context)) return

            try {
                val serviceIntent = Intent(context, StepCounterService::class.java)
                ContextCompat.startForegroundService(context, serviceIntent)
            } catch (e: Exception) {
                android.util.Log.e("StepCounterService", "Failed to start StepCounterService", e)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()

        prefs = getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
        lastTotalSteps = prefs.getFloat("last_total_steps", 0f)
        baselineSteps = prefs.getFloat("step_baseline", 0f)
        stepDate = prefs.getString("step_date", "") ?: ""

        createNotificationChannel()

        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, createNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
            } else {
                startForeground(NOTIFICATION_ID, createNotification())
            }
        } catch (e: Exception) {
            android.util.Log.e("LWidget", "Cannot start foreground service", e)
            stopSelf()
            return
        }
        
        if (!canStart(this)) {
            stopSelf()
            return
        }
        val hasActivityPerm = hasActivityPermission(this)

        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        stepSensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)
        
        // Always register the step sensor if available and permission is granted
        if (hasActivityPerm) {
            stepSensor?.let {
                sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
        
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_BATTERY_CHANGED)
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            isReceiverRegistered = true
        } else {
            registerReceiver(updateReceiver, filter)
            isReceiverRegistered = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, createNotification(), android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH)
            } else {
                startForeground(NOTIFICATION_ID, createNotification())
            }
        } catch (e: Exception) {
            android.util.Log.e("StepCounterService", "Cannot start foreground in onStartCommand", e)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(flushRunnable)
        if (hasPendingUpdate || lastBroadcastSteps != lastTotalSteps) {
            // Notifying here would leave a notification behind that no service removes
            flushStepUpdate(updateNotification = false)
        }
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(updateReceiver)
                isReceiverRegistered = false
            } catch (e: Exception) {
                android.util.Log.e("LWidget", "Error unregistering receiver", e)
            }
        }
        if (::sensorManager.isInitialized) {
            sensorManager.unregisterListener(this)
        }
        super.onDestroy()
    }

    private fun flushStepUpdate(updateNotification: Boolean = true) {
        mainHandler.removeCallbacks(flushRunnable)
        hasPendingUpdate = false
        lastBroadcastSteps = lastTotalSteps
        lastBroadcastTimeMs = android.os.SystemClock.elapsedRealtime()

        persistSteps()
        val updateIntent = Intent(this, AwidgetProvider::class.java).apply {
            action = ACTION_STEP_UPDATE
        }
        sendBroadcast(updateIntent)

        if (!updateNotification) return
        // Update notification with live step count if steps are shown
        try {
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            notificationManager?.notify(NOTIFICATION_ID, createNotification())
        } catch (e: Exception) {
            android.util.Log.w("StepCounterService", "Could not update notification", e)
        }
    }

    /** Saves the step state. Called on flush (already throttled), not per sensor event: each save rewrites the whole prefs file. */
    private fun persistSteps() {
        lastPersistMs = android.os.SystemClock.elapsedRealtime()
        prefs.edit()
            .putString("step_date", stepDate)
            .putFloat("step_baseline", baselineSteps)
            .putFloat("last_total_steps", lastTotalSteps)
            .apply()
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        
        val totalSteps = event.values[0]

        // Daily reset and reboot handling
        val today = java.time.LocalDate.now().toString()
        val isNewDay = stepDate != today
        var isHardwareReboot = false

        if (isNewDay) {
            stepDate = today
            baselineSteps = totalSteps
            lastTotalSteps = totalSteps
        } else {
            // Hardware rebooted and reset the total steps counter
            isHardwareReboot = totalSteps < lastTotalSteps
            if (isHardwareReboot) {
                val stepsWalkedTodayBeforeReboot = (lastTotalSteps - baselineSteps).coerceAtLeast(0f)
                baselineSteps = totalSteps - stepsWalkedTodayBeforeReboot
            }
            lastTotalSteps = totalSteps
        }

        hasPendingUpdate = true

        // If daily reset or reboot happened, notify widget immediately
        if (isHardwareReboot || isNewDay) {
            flushStepUpdate()
            return
        }

        // Screen-off check (Pocket mode): do not wake up system/widget if screen is off
        val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val isInteractive = powerManager?.isInteractive != false
        if (!isInteractive) {
            // Keep pending update; will flush immediately on ACTION_SCREEN_ON.
            // Still save once a minute, so a shutdown in the pocket loses at most a minute of steps.
            if (android.os.SystemClock.elapsedRealtime() - lastPersistMs >= PERSIST_INTERVAL_MS) persistSteps()
            return
        }

        // Screen is on: throttle to at most once per 10 seconds or 15 steps
        val now = android.os.SystemClock.elapsedRealtime()
        val timeSinceLast = now - lastBroadcastTimeMs
        val stepsSinceLast = totalSteps - lastBroadcastSteps
        val THROTTLE_MS = 10_000L
        val STEP_THRESHOLD = 15f

        if (timeSinceLast >= THROTTLE_MS || stepsSinceLast >= STEP_THRESHOLD) {
            flushStepUpdate()
        } else {
            // Guarantee trailing edge update so steps are never lost when user stops walking
            mainHandler.removeCallbacks(flushRunnable)
            mainHandler.postDelayed(flushRunnable, THROTTLE_MS - timeSinceLast)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // Not used
    }

    private fun createNotification(): Notification {
        val settingsIntent = Intent(this, MainActivity::class.java)
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            settingsIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val showSteps = isStepsVisibleAnywhere(this)
        
        val title = getString(if (showSteps) R.string.notif_title_steps else R.string.notif_title_keepalive)
        val text = if (showSteps) {
            val stepsToday = com.leanbitlab.lwidget.stats.SystemStatsFetcher.calculateDailySteps(lastTotalSteps, baselineSteps, stepDate)
            if (stepsToday > 0) {
                val formatted = java.text.NumberFormat.getIntegerInstance().format(stepsToday)
                getString(R.string.notif_text_steps_today, formatted)
            } else {
                getString(R.string.notif_text_counting)
            }
        } else {
            getString(R.string.notif_text_keepalive)
        }

        val iconRes = if (showSteps) R.drawable.ic_steps else R.drawable.ic_shield

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(iconRes) 
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setSilent(true)
            
        return builder.build()
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = getString(R.string.notif_channel_desc)
            setShowBadge(false)
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
    }
}
