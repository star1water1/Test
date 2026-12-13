package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ArrayAdapter
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.ui.common.separateRows
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** What the author recently did to this character's records, each of which can be taken back or put on again. */
class TemporalOperationsDialog : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val adapter = ArrayAdapter<String>(requireContext(), android.R.layout.simple_list_item_1)
        val journal = TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database)
        var entries = emptyList<TemporalJournal.Entry>()
        val window = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_operations_title)
            .setAdapter(adapter, null).setNegativeButton(R.string.close, null).create()
        window.separateRows()
        fun render(rows: List<String>) {
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(rows)
            adapter.notifyDataSetChanged()
        }
        render(listOf(getString(R.string.temporal_history_loading)))
        window.setOnShowListener {
            // Replacing the list's own listener keeps the list open behind the question.
            window.listView?.setOnItemClickListener { _, _, index, _ -> entries.getOrNull(index)?.let(::ask) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                journal.observe(requireArguments().getLong(CHARACTER)).catch { error ->
                    Log.e(TAG, "Loading recent operations", error)
                    entries = emptyList()
                    render(listOf(getString(R.string.temporal_history_error)))
                }.collect {
                    entries = it
                    render(it.map(::row).ifEmpty { listOf(getString(R.string.temporal_operations_empty)) })
                }
            }
        }
        return window
    }

    private fun row(entry: TemporalJournal.Entry): String {
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(entry.appliedAt))
        val state = if (entry.undone) getString(R.string.temporal_operation_undone, time) else time
        return "${requireContext().temporalOperationLabel(entry)}\n$state"
    }

    private fun ask(entry: TemporalJournal.Entry) {
        val undo = !entry.undone
        val action = if (undo) R.string.temporal_undo else R.string.temporal_redo
        MaterialAlertDialogBuilder(requireContext()).setTitle(if (undo) R.string.temporal_undo_title else R.string.temporal_redo_title)
            .setMessage(getString(if (undo) R.string.temporal_undo_question else R.string.temporal_redo_question, row(entry)))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(action) { _, _ ->
                dialog?.window?.decorView?.findViewById<View>(android.R.id.content)?.let {
                    TemporalUndo(requireActivity(), it).turn(entry.id, undo)
                }
            }.show()
    }

    companion object {
        internal const val TAG = "temporalOperations"
        private const val CHARACTER = "character"

        internal fun newInstance(characterId: Long) = TemporalOperationsDialog().apply {
            arguments = bundleOf(CHARACTER to characterId)
        }
    }
}
