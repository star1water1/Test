package com.novelcharacter.app.ui.character

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.radiobutton.MaterialRadioButton
import com.novelcharacter.app.R
import com.novelcharacter.app.util.FormMerge
import com.novelcharacter.app.util.cappedScrollView

/**
 * 폼과 다른 곳에서 서로 다르게 고친 항목을 고르는 창. 처음에는 어느 쪽도 고르지 않은 상태이고, 모두 골라야
 * 저장할 수 있다(설계 D-6). 넣을 칸이 없는 값은 고를 수 없지만 무엇이었는지는 보인다.
 */
class FormConflictDialog(
    private val context: Context,
    private val conflicts: List<FormMerge.Conflict>,
    private val onChosen: (List<FormMerge.Answer>) -> Unit,
    private val onCancel: () -> Unit
) {
    private val picks = arrayOfNulls<Boolean>(conflicts.size)

    fun builder(): MaterialAlertDialogBuilder = MaterialAlertDialogBuilder(context)
        .setTitle(R.string.form_conflict_title)
        .setView(view())
        .setPositiveButton(R.string.form_conflict_save) { _, _ ->
            onChosen(conflicts.mapIndexed { index, c -> FormMerge.Answer(c.key, c.now, c.sent, useSent = picks[index] == true) })
        }
        .setNegativeButton(R.string.form_conflict_keep_editing) { _, _ -> onCancel() }
        .setOnCancelListener { onCancel() }

    /** 창을 띄운 직후 부른다 — 저장 버튼은 모두 고를 때까지 꺼져 있다. */
    fun bind(dialog: AlertDialog) {
        this.dialog = dialog
        refresh()
    }

    private var dialog: AlertDialog? = null

    private fun refresh() {
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = picks.none { it == null }
    }

    private fun view(): View {
        val side = context.resources.getDimensionPixelSize(R.dimen.form_conflict_side)
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(side, side / 3, side, side / 3)
        }
        list.addView(TextView(context).apply { setText(R.string.form_conflict_message) })
        val inflater = LayoutInflater.from(context)
        conflicts.forEachIndexed { index, conflict ->
            val row = inflater.inflate(R.layout.item_form_conflict, list, false)
            row.findViewById<TextView>(R.id.conflictLabel).text = conflict.label
            fun text(value: String) = value.ifBlank { context.getString(R.string.form_conflict_blank) }
            row.findViewById<MaterialRadioButton>(R.id.conflictKeepNow).text =
                context.getString(R.string.form_conflict_now, text(conflict.now))
            row.findViewById<MaterialRadioButton>(R.id.conflictUseForm).apply {
                text = context.getString(R.string.form_conflict_form, text(conflict.sent))
                isEnabled = conflict.placeable
            }
            row.findViewById<View>(R.id.conflictNoPlace).visibility = if (conflict.placeable) View.GONE else View.VISIBLE
            row.findViewById<RadioGroup>(R.id.conflictChoices).setOnCheckedChangeListener { _, checked ->
                picks[index] = checked == R.id.conflictUseForm
                refresh()
            }
            list.addView(row)
        }
        return cappedScrollView(context).apply { addView(list) }
    }
}
