package com.novelcharacter.app.ui.common

import android.content.Context
import android.view.LayoutInflater
import android.widget.ArrayAdapter
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.R
import com.novelcharacter.app.databinding.DialogSearchableChoiceBinding

private const val SEARCH_THRESHOLD = 8

/** A single choice from a list that may hold hundreds of rows. [onPick] receives the index in [labels]. */
internal fun Context.showSearchableChoice(title: String, labels: List<String>, onPick: (Int) -> Unit) {
    val form = DialogSearchableChoiceBinding.inflate(LayoutInflater.from(this))
    var shown = labels.indices.toList()
    val rows = ArrayAdapter<String>(this, R.layout.item_searchable_choice, labels.toMutableList())
    form.choiceSearchLayout.isVisible = labels.size > SEARCH_THRESHOLD
    form.choiceList.adapter = rows
    val dialog = MaterialAlertDialogBuilder(this).setTitle(title).setView(form.root)
        .setNegativeButton(R.string.cancel, null).create()
    form.choiceSearch.doAfterTextChanged { text ->
        val words = text?.toString().orEmpty().split(' ').filter { it.isNotBlank() }
        shown = labels.indices.filter { index -> words.all { labels[index].contains(it, ignoreCase = true) } }
        rows.setNotifyOnChange(false)
        rows.clear()
        rows.addAll(shown.map(labels::get))
        rows.notifyDataSetChanged()
        form.choiceEmpty.isVisible = shown.isEmpty()
    }
    form.choiceList.setOnItemClickListener { _, _, position, _ ->
        dialog.dismiss()
        onPick(shown[position])
    }
    dialog.show()
}
