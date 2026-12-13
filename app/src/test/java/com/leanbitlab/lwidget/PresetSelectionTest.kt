package com.leanbitlab.lwidget

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PresetSelectionTest {

    @Before
    fun setUp() {
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
            .edit().clear().putBoolean("is_first_launch", false).commit()
    }

    private fun checkedLabels(activity: MainActivity): List<String> {
        val group = activity.findViewById<ChipGroup>(R.id.preset_chip_group)
        return (0 until group.childCount).map { group.getChildAt(it) as Chip }.filter { it.isChecked }.map { it.text.toString() }
    }

    @Test
    fun aPresetStaysSelectedAfterTheFirstTap() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        repeat(2) { round ->
            val group = controller.get().findViewById<ChipGroup>(R.id.preset_chip_group)
            val chip = group.getChildAt(round + 1) as Chip
            val label = chip.text.toString()
            val before = controller.get()
            chip.performClick() // applies the preset and recreates the activity
            shadowOf(Looper.getMainLooper()).idle()
            assertNotSame("the activity must have been recreated", before, controller.get())
            assertEquals("tap ${round + 1}", listOf(label), checkedLabels(controller.get()))
        }
    }

    @Test
    fun aPresetLeavesNoBoldSettingFromTheLastOne() {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("com.leanbitlab.lwidget.PREFS", Context.MODE_PRIVATE)
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        fun tap(label: Int) {
            val activity = controller.get()
            val group = activity.findViewById<ChipGroup>(R.id.preset_chip_group)
            (0 until group.childCount).map { group.getChildAt(it) as Chip }
                .first { it.text.toString() == activity.getString(label) }.performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }
        tap(R.string.preset_neon)
        assertEquals(true, prefs.getBoolean("bold_temp", false))
        tap(R.string.preset_sunset)
        assertEquals(false, prefs.getBoolean("bold_temp", true))
    }
}
