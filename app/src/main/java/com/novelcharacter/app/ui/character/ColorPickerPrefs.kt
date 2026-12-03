package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.color.ColorFamily

internal class ColorPickerPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("color_picker_ui_state", Context.MODE_PRIVATE)

    /**
     * 창에서 바꾼 '사전 색에 맞추기'는 **그때의 필드 기본값과 함께** 적는다. 필드 설정의 기본값이 그 뒤에 바뀌면
     * 창의 기억은 버리고 새 기본값을 따른다 — 설정에서 방금 바꾼 것이 무시되지 않는다(설계 3-C v0.22).
     * 기본값이 함께 적히지 않은 옛 기억도 같은 이유로 버린다.
     */
    fun snap(fieldId: Long, default: Boolean): Boolean {
        val overridden = "snap_default_" + fieldId
        if (!prefs.contains(overridden) || prefs.getBoolean(overridden, default) != default) return default
        return prefs.getBoolean("snap_" + fieldId, default)
    }

    fun setSnap(fieldId: Long, value: Boolean, default: Boolean) {
        prefs.edit().putBoolean("snap_" + fieldId, value).putBoolean("snap_default_" + fieldId, default).apply()
    }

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
