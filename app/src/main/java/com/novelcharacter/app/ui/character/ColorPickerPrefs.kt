package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.color.ColorFamily

internal class ColorPickerPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("color_picker_ui_state", Context.MODE_PRIVATE)

    fun snap(fieldId: Long, default: Boolean): Boolean = prefs.getBoolean("snap_" + fieldId, default)
    fun setSnap(fieldId: Long, value: Boolean) { prefs.edit().putBoolean("snap_" + fieldId, value).apply() }

    fun family(fieldId: Long): ColorFamily {
        val name = prefs.getString("family_" + fieldId, null)
        return ColorFamily.entries.firstOrNull { it.name == name } ?: ColorFamily.RED
    }

    fun setFamily(fieldId: Long, value: ColorFamily) { prefs.edit().putString("family_" + fieldId, value.name).apply() }
    fun recent(): List<Int> = MultiValueInput.parse(prefs.getString("recent", null)).mapNotNull(String::toIntOrNull)

    fun record(colors: List<Int>) {
        if (colors.isEmpty()) return
        val updated = (colors.asReversed() + recent()).distinct().take(12)
        prefs.edit().putString("recent", MultiValueInput.format(updated, Int::toString)).apply()
    }
}

internal fun colorRangeLabel(context: Context, range: ColorFieldConfig.Range): String = context.getString(when (range) {
    ColorFieldConfig.Range.NATURAL_HAIR -> R.string.color_range_hair
    ColorFieldConfig.Range.NATURAL_EYE -> R.string.color_range_eyes
    ColorFieldConfig.Range.SKIN -> R.string.color_range_skin
    ColorFieldConfig.Range.ALL -> R.string.color_range_all
    ColorFieldConfig.Range.LIBRARY -> R.string.color_range_library
    ColorFieldConfig.Range.CUSTOM -> R.string.color_range_custom
})
