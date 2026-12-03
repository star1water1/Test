package com.novelcharacter.app.ui.character

import android.content.Context
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.color.ColorFamily

internal class ColorPickerPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("color_picker_ui_state", Context.MODE_PRIVATE)

    /**
     * '사전 색에 맞추기'는 **나중에 바꾼 쪽이 이긴다**(설계 3-C v0.23). 창의 기억은 바꾼 시각과 함께 적고,
     * 필드 설정은 기본값을 바꾼 시각(`snapDefaultChangedAt`)을 설정에 함께 적는다. 기억이 그보다 늦을 때만 쓰고,
     * 아니면 **지운다** — 다시 비교하지 않는다. 앞 판은 "기억할 때의 기본값과 같은가"로 순서를 흉내 내어,
     * 기본값이 끔→켬→끔으로 돌아오면 버렸어야 할 기억이 되살아났다(코덱스 검토 2026.12.04).
     * 시각 없이 적힌 옛 기억(`snap_default_`)도 지운다.
     */
    fun snap(fieldId: Long, config: ColorFieldConfig): Boolean {
        val at = prefs.getLong(SNAP_AT + fieldId, 0L)
        if (at > config.snapDefaultChangedAt) return prefs.getBoolean(SNAP + fieldId, config.snapDefault)
        prefs.edit().remove(SNAP + fieldId).remove(SNAP_AT + fieldId).remove(LEGACY_SNAP_DEFAULT + fieldId).apply()
        return config.snapDefault
    }

    fun setSnap(fieldId: Long, value: Boolean, now: Long = System.currentTimeMillis()) {
        prefs.edit().putBoolean(SNAP + fieldId, value).putLong(SNAP_AT + fieldId, now)
            .remove(LEGACY_SNAP_DEFAULT + fieldId).apply()
    }

    private companion object {
        const val SNAP = "snap_"
        const val SNAP_AT = "snap_at_"
        const val LEGACY_SNAP_DEFAULT = "snap_default_"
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
