package com.novelcharacter.app.ui.common

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.InsetDrawable
import androidx.appcompat.app.AlertDialog
import com.google.android.material.color.MaterialColors
import kotlin.math.roundToInt

/**
 * Draws a line between the rows of a list dialog. Platform rows have no vertical padding, so once a row wraps onto a
 * second line (long names, large text) nothing else tells where one choice ends and the next begins.
 */
fun AlertDialog.separateRows() {
    val list = listView ?: return
    fun px(dp: Int) = (dp * list.resources.displayMetrics.density).roundToInt()
    val line = ColorDrawable(MaterialColors.getColor(list, com.google.android.material.R.attr.colorOutline))
    list.divider = InsetDrawable(line, px(24), px(8), px(24), px(8))
    list.dividerHeight = px(17)
}
