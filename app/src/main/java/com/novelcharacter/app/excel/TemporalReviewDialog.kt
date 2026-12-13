package com.novelcharacter.app.excel

import android.app.Activity
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.R
import com.novelcharacter.app.util.cappedScrollView
import com.novelcharacter.app.excel.TemporalRecordSheet.Part
import com.novelcharacter.app.excel.TemporalSheetMerge.Conflict

/** Puts what the app holds beside what the file says. Nothing is chosen for the author: the app's value stays until told otherwise. */
internal object TemporalReviewDialog {
    /** [onAnswer] gets null when the author leaves without deciding. */
    fun show(activity: Activity, review: TemporalSheetImport.Review, onAnswer: (TemporalSheetImport.Choices?) -> Unit): AlertDialog {
        val padding = (24 * activity.resources.displayMetrics.density).toInt()
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 3, padding, padding / 3)
        }
        val restore = if (review.restorable == 0) null else CheckBox(activity).apply {
            text = activity.getString(R.string.temporal_import_restore_all, review.restorable)
            isChecked = true
            list.addView(this)
        }
        val fileChoices = linkedMapOf<Conflict, RadioButton>()
        if (review.conflicts.isNotEmpty()) {
            list.addView(activity.line(activity.getString(R.string.temporal_import_conflict_message, review.conflicts.size)))
            val appChoices = mutableListOf<RadioButton>()
            if (review.conflicts.size > 1) list.addView(LinearLayout(activity).apply {
                addView(activity.action(R.string.temporal_import_all_app) { appChoices.forEach { it.isChecked = true } })
                addView(activity.action(R.string.temporal_import_all_file) { fileChoices.values.forEach { it.isChecked = true } })
            })
            for (conflict in review.conflicts) {
                list.addView(activity.line("${conflict.label} · ${conflict.part.label}").apply {
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, padding * 2 / 3, 0, 0)
                })
                if (conflict.part == Part.DATE && conflict.records > 1) {
                    list.addView(activity.line(activity.getString(R.string.temporal_import_shared_date, conflict.records)))
                }
                list.addView(RadioGroup(activity).apply {
                    fun choice(text: String) = RadioButton(activity).also {
                        it.id = View.generateViewId()
                        it.text = text
                        addView(it, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    }
                    appChoices.add(choice(activity.getString(R.string.temporal_import_keep_app, conflict.app)).apply { isChecked = true })
                    fileChoices[conflict] = choice(activity.getString(R.string.temporal_import_use_file, conflict.file))
                })
            }
        }
        return MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.temporal_import_title)
            .setView(cappedScrollView(activity).apply { addView(list) })
            .setPositiveButton(R.string.temporal_import_continue) { _, _ ->
                onAnswer(TemporalSheetImport.Choices(restore?.isChecked == true, fileChoices.filterValues { it.isChecked }.keys.toSet()))
            }
            .setNegativeButton(R.string.cancel) { _, _ -> onAnswer(null) }
            .setOnCancelListener { onAnswer(null) }
            .show()
    }

    private fun Activity.line(content: String) = TextView(this).apply { text = content }

    private fun Activity.action(label: Int, onClick: () -> Unit) =
        MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            setText(label)
            setOnClickListener { onClick() }
        }
}
