/*
 * Copyright (C) 2026 LeanBitLab
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */


package com.leanbitlab.lwidget

import com.google.android.material.textfield.MaterialAutoCompleteTextView
import android.view.View
import android.widget.TextView
import android.view.ViewGroup
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager

internal fun MainActivity.bindToggle(
    viewId: Int, title: String, prefShowKey: String, defShow: Boolean,
    isContent: Boolean = false,
    store: android.content.SharedPreferences = prefs,
    onChanged: ((Boolean) -> Unit)? = null
) {
    val row = findViewById<View>(viewId)
    val tvTitle = row.findViewById<TextView>(R.id.row_label)
    val switch = row.findViewById<SwitchMaterial>(R.id.row_switch)

    tvTitle.text = title
    switch.tag = prefShowKey
    if (isContent) contentSwitches.add(switch)

    val isShown = store.getBoolean(prefShowKey, defShow)
    switch.isChecked = isShown
    onChanged?.invoke(isShown)

    switch.setOnCheckedChangeListener { buttonView, isChecked ->
        if (buttonView.isPressed) {
            buttonView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
        store.edit().putBoolean(prefShowKey, isChecked).apply()
        onChanged?.invoke(isChecked)
        updateWidget()
        if (isContent) updateToggleAvailability()
    }
}

internal fun MainActivity.bindSlider(
    viewId: Int, title: String, prefKey: String, defValue: Float,
    minValue: Float, maxValue: Float, suffix: String = "%",
    store: android.content.SharedPreferences = prefs,
    onValueChanged: ((Float) -> Unit)? = null
) {
    val row = findViewById<View>(viewId)
    val tvTitle = row.findViewById<TextView>(R.id.row_label)
    val slider = row.findViewById<Slider>(R.id.row_slider)
    val tvValue = row.findViewById<TextView>(R.id.row_value)

    tvTitle.text = title

    val currentValue = store.getFloat(prefKey, defValue)
    slider.valueFrom = minValue
    slider.valueTo = maxValue
    slider.value = currentValue.coerceIn(minValue, maxValue)
    tvValue.text = "${currentValue.toInt()}$suffix"

    slider.addOnChangeListener { _, value, fromUser ->
        if (fromUser) {
            tvValue.text = "${value.toInt()}$suffix"
            store.edit().putFloat(prefKey, value).apply()
            onValueChanged?.invoke(value)
            scheduleWidgetUpdate()
        }
    }
}

internal fun MainActivity.bindSelector(
    viewId: Int, title: String, prefKey: String, options: List<String>,
    defaultIdx: Int, onSelectionChanged: ((Int) -> Unit)? = null
) {
    val row = findViewById<View>(viewId)
    val tvTitle = row.findViewById<TextView>(R.id.row_label)
    val autoCompleteTextView = row.findViewById<MaterialAutoCompleteTextView>(R.id.row_value)

    tvTitle.text = title

    autoCompleteTextView.setSimpleItems(options.toTypedArray())

    if (prefKey == "clock_app_package" || prefKey == "calendar_app_package") {
        val appPackages = if (prefKey == "clock_app_package") clockAppPackages else calendarAppPackages
        val currentVal = prefs.getString(prefKey, "default") ?: "default"
        val currentIdx = appPackages.indexOf(currentVal).coerceAtLeast(0)
        autoCompleteTextView.setText(options.getOrElse(currentIdx) { options[0] }, false)
        autoCompleteTextView.setOnItemClickListener { _, _, position, _ ->
            val selected = appPackages.getOrElse(position) { "default" }
            prefs.edit().putString(prefKey, selected).apply()
            updateWidget()
            onSelectionChanged?.invoke(position)
            row.requestFocus()
            autoCompleteTextView.clearFocus()
        }
    } else {
        val currentIdx = prefs.getInt(prefKey, defaultIdx)
        autoCompleteTextView.setText(options.getOrElse(currentIdx) { options[defaultIdx] }, false)
        autoCompleteTextView.setOnItemClickListener { _, _, position, _ ->
            prefs.edit().putInt(prefKey, position).apply()
            updateWidget()
            onSelectionChanged?.invoke(position)
            row.requestFocus()
            autoCompleteTextView.clearFocus()
        }
    }
}

internal fun MainActivity.bindColorSliders(viewId: Int, prefPrefix: String): View {
    val row = findViewById<View>(viewId)
    val sliderRed = row.findViewById<Slider>(R.id.slider_red)
    val sliderGreen = row.findViewById<Slider>(R.id.slider_green)
    val sliderBlue = row.findViewById<Slider>(R.id.slider_blue)
    val valRed = row.findViewById<TextView>(R.id.val_red)
    val valGreen = row.findViewById<TextView>(R.id.val_green)
    val valBlue = row.findViewById<TextView>(R.id.val_blue)
    val preview = row.findViewById<View>(R.id.color_preview)

    val r = prefs.getInt("${prefPrefix}_r", 255)
    val g = prefs.getInt("${prefPrefix}_g", 255)
    val b = prefs.getInt("${prefPrefix}_b", 255)

    fun updatePreview() {
        val color = android.graphics.Color.rgb(sliderRed.value.toInt(), sliderGreen.value.toInt(), sliderBlue.value.toInt())
        preview.backgroundTintList = android.content.res.ColorStateList.valueOf(color)
        valRed.text = sliderRed.value.toInt().toString()
        valGreen.text = sliderGreen.value.toInt().toString()
        valBlue.text = sliderBlue.value.toInt().toString()
    }

    sliderRed.value = r.toFloat()
    sliderGreen.value = g.toFloat()
    sliderBlue.value = b.toFloat()
    updatePreview()

    val listener = Slider.OnChangeListener { _, _, fromUser ->
        if (fromUser) {
            updatePreview()
            prefs.edit()
                .putInt("${prefPrefix}_r", sliderRed.value.toInt())
                .putInt("${prefPrefix}_g", sliderGreen.value.toInt())
                .putInt("${prefPrefix}_b", sliderBlue.value.toInt())
                .apply()
            scheduleWidgetUpdate()
        }
    }

    sliderRed.addOnChangeListener(listener)
    sliderGreen.addOnChangeListener(listener)
    sliderBlue.addOnChangeListener(listener)

    return row
}

internal fun MainActivity.updateColorVisibility(useDynamicColors: Boolean) {
    fun show(id: Int, visible: Boolean) {
        findViewById<View>(id).visibility = if (visible) View.VISIBLE else View.GONE
    }
    listOf(
        Triple(R.id.row_bg_color, R.id.row_bg_color_custom, "bg_color_idx"),
        Triple(R.id.row_text_color_primary, R.id.row_text_color_primary_custom, "text_color_primary_idx"),
        Triple(R.id.row_text_color_secondary, R.id.row_text_color_secondary_custom, "text_color_secondary_idx"),
        Triple(R.id.row_date_color, R.id.row_date_color_custom, "date_color_idx"),
        Triple(R.id.row_outline_color, R.id.row_outline_color_custom, "outline_color_idx")
    ).forEach { (selectorId, slidersId, idxKey) ->
        show(selectorId, !useDynamicColors)
        // The RGB sliders belong to the "Custom" choice only
        show(slidersId, !useDynamicColors && prefs.getInt(idxKey, 0) == 2)
    }
}

// Helper for callers who override the toggle listener to update row visibility
internal fun MainActivity.updateFeatureRowVisibility(switch: SwitchMaterial, isChecked: Boolean, vararg rowIds: Int) {
    // Animate the rows' own container (the switch itself may sit in the section header)
    val parentViewGroup = rowIds.firstOrNull()?.let { findViewById<View>(it)?.parent as? ViewGroup }
    if (parentViewGroup != null) {
        TransitionManager.beginDelayedTransition(
            parentViewGroup,
            AutoTransition().apply {
                duration = 180L
            }
        )
    }

    rowIds.forEach { id ->
        findViewById<View>(id)?.visibility = if (isChecked) View.VISIBLE else View.GONE
    }
}

internal fun MainActivity.updateToggleAvailability() {
    // Limit removed
    // Ensure all are enabled
    for (switch in contentSwitches) {
        switch.isEnabled = true
        switch.alpha = 1.0f
    }
}
