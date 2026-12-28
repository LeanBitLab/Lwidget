package com.leanbitlab.lwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import com.leanbitlab.lwidget.render.WidgetRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class WidgetIconSizeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val widgetId = 11

    private val layouts = listOf(
        R.layout.widget_layout, R.layout.widget_layout_black, R.layout.widget_layout_condensed,
        R.layout.widget_layout_condensed_light, R.layout.widget_layout_cursive, R.layout.widget_layout_light,
        R.layout.widget_layout_medium, R.layout.widget_layout_mono, R.layout.widget_layout_serif,
        R.layout.widget_layout_smallcaps, R.layout.widget_layout_thin
    )

    @Before
    fun setUp() {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getActivity(context, 0, Intent(), PendingIntent.FLAG_IMMUTABLE)
        alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(System.currentTimeMillis() + 3_600_000L, pi), pi)
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS_$widgetId", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun iconHeight(viewId: Int, mode: UpdateMode = UpdateMode.FULL): Int {
        val root = WidgetRenderer.buildRemoteViews(context, widgetId, mode).apply(context, FrameLayout(context))
        return root.findViewById<ImageView>(viewId).drawable.intrinsicHeight
    }

    private fun setSizes(worldClock: Float, alarm: Float) {
        context.getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE).edit().clear()
            .putBoolean("show_world_clock", true)
            .putString("world_clock_zone_str", "UTC")
            .putFloat("size_world_clock", worldClock)
            .putFloat("size_next_alarm", alarm)
            .commit()
    }

    @Test
    fun iconsKeepTheirOldSizeAtTheDefaultTextSize() {
        setSizes(18f, 14f)
        val density = context.resources.displayMetrics.density
        assertEquals(14f * density, iconHeight(R.id.icon_world_clock).toFloat(), 1f)
        assertEquals(14f * density, iconHeight(R.id.icon_next_alarm).toFloat(), 1f)
    }

    @Test
    fun iconsGrowWithTheirText() {
        setSizes(36f, 28f)
        val density = context.resources.displayMetrics.density
        assertEquals(28f * density, iconHeight(R.id.icon_world_clock).toFloat(), 1f)
        assertEquals(28f * density, iconHeight(R.id.icon_next_alarm).toFloat(), 1f)
        // The alarm-only partial update must agree with the full render
        assertEquals(28f * density, iconHeight(R.id.icon_next_alarm, UpdateMode.ALARM_ONLY).toFloat(), 1f)
    }

    @Test
    fun everyFontLayoutLetsIconsGrowAndHidesTheTemperaturePlaceholder() {
        val icons = listOf(R.id.icon_weather, R.id.icon_steps, R.id.icon_screen_time, R.id.icon_world_clock, R.id.icon_next_alarm)
        for (layout in layouts) {
            val name = context.resources.getResourceEntryName(layout)
            val root = LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)
            for (icon in icons) {
                assertEquals(name, ViewGroup.LayoutParams.WRAP_CONTENT, root.findViewById<View>(icon).layoutParams.height)
            }
            assertEquals(name, View.GONE, root.findViewById<View>(R.id.text_temp).visibility)
        }
    }

    @Test
    fun dateRowGapsOnlySeparateVisibleItems() {
        val gap = (8 * context.resources.displayMetrics.density).toInt()
        val unspecified = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        for (layout in layouts) {
            val name = context.resources.getResourceEntryName(layout)
            for (shown in 1..7) {
                val root = LayoutInflater.from(context).inflate(layout, FrameLayout(context), false)
                val row = root.findViewById<ViewGroup>(R.id.date_container)
                val items = listOf(R.id.clock_date, R.id.layout_world_clock, R.id.layout_next_alarm).map { root.findViewById<View>(it) }
                items.forEachIndexed { i, item -> item.visibility = if (shown shr i and 1 == 1) View.VISIBLE else View.GONE }
                row.measure(unspecified, unspecified)
                row.layout(0, 0, row.measuredWidth, row.measuredHeight)

                val visible = items.filter { it.visibility == View.VISIBLE }
                assertEquals("$name $shown start", 0, visible.first().left)
                assertEquals("$name $shown end", row.width, visible.last().right)
                visible.zipWithNext { a, b -> assertEquals("$name $shown gap", gap, b.left - a.right) }
            }
        }
    }

    @Test
    fun pickerPreviewInflatesAsRemoteViews() {
        val views = android.widget.RemoteViews(context.packageName, R.layout.widget_preview)
        assertNotNull(views.apply(context, FrameLayout(context)))
    }
}
