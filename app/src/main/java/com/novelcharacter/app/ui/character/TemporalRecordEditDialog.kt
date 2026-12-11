package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditPlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordValueChange
import com.novelcharacter.app.databinding.DialogTemporalRecordEditBinding
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalRecordEditDialog : DialogFragment() {
    internal enum class Action(val title: Int, val done: Int) {
        CORRECT(R.string.temporal_record_correct_value, R.string.temporal_record_corrected),
        WITHDRAW(R.string.temporal_record_withdraw, R.string.temporal_record_withdrawn),
        RESTORE(R.string.temporal_record_restore, R.string.temporal_record_restored)
    }

    private val repo by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val gson = Gson()
    private var binding: DialogTemporalRecordEditBinding? = null
    private var input: StateChangeValueEditor? = null
    private var source: RecordEditSource? = null
    private var selectedMode = TemporalValueMode.TEXT
    private var raw = ""
    private var color: String? = null
    private var note = ""
    private var plan: RecordEditPlan? = null
    private var busy = false
    private var chooser: AlertDialog? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val action = Action.valueOf(requireNotNull(args.getString(ACTION)))
        val form = DialogTemporalRecordEditBinding.inflate(layoutInflater)
        binding = form
        form.editRecordNote.isSaveEnabled = false
        val window = MaterialAlertDialogBuilder(requireContext()).setTitle(action.title).setView(form.root)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.temporal_change_review, null).create()
        var expired = false
        var applying = false
        fun renderAction() {
            if (binding !== form) return
            window.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isEnabled = source != null && !busy && !expired
                setText(when {
                    plan == null -> R.string.temporal_change_review
                    plan?.conflictingRecords?.isNotEmpty() == true -> R.string.temporal_record_keep_conflict
                    action == Action.CORRECT -> R.string.save
                    else -> action.title
                })
            }
            form.editRecordValueMode.isEnabled = !busy
            form.editRecordInputs.isVisible = action == Action.CORRECT && source != null && !applying
        }
        fun clearReview() {
            plan = null
            if (!expired) status(null)
            renderAction()
        }
        input = StateChangeValueEditor(form.editRecordValue, ::clearReview)
        form.editRecordNote.doAfterTextChanged { clearReview() }
        fun launchWork(block: suspend () -> Unit) {
            busy = true
            renderAction()
            lifecycleScope.launch {
                try {
                    block()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                    plan = null
                    expired = true
                    status(getString(R.string.temporal_record_stale))
                } catch (failure: Exception) {
                    plan = null
                    Log.w(TAG, "Editing a temporal record", failure)
                    status(getString(R.string.temporal_record_review_error))
                } finally {
                    busy = false
                    applying = false
                    renderAction()
                }
            }
        }
        form.editRecordValueMode.setOnClickListener {
            val choices = TemporalValueMode.entries.filterNot { it == TemporalValueMode.SKIP }
            chooser = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.temporal_record_correct_value)
                .setItems(choices.map { getString(it.label) }.toTypedArray()) { _, index ->
                    retainInput()
                    selectedMode = choices[index]
                    clearReview()
                    renderInput()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        window.setValidatedPositiveButton(onShow = {
            launchWork {
                val loaded = savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, RecordEditSource::class.java) }
                    ?: repo.recordEditSource(args.getLong(CHARACTER), requireNotNull(args.getString(CODE)),
                        args.getLong(REVISION), args.getLong(BASIS_REVISION))
                if (binding !== form) return@launchWork
                source = loaded
                form.editRecordSource.text = getString(R.string.temporal_record_original, requireNotNull(args.getString(LABEL)))
                if (action == Action.CORRECT) {
                    selectedMode = savedInstanceState?.getString(MODE)?.let(TemporalValueMode::valueOf)
                        ?: TemporalValueMode.from(loaded.entry.value)
                    raw = savedInstanceState?.getString(RAW) ?: (loaded.entry.value as? Value.Text)?.raw.orEmpty()
                    color = savedInstanceState?.getString(COLOR)
                    note = savedInstanceState?.getString(NOTE) ?: loaded.entry.record.note
                    form.editRecordNote.setText(note)
                    form.editRecordInputs.isVisible = true
                    renderInput()
                } else {
                    val edit = if (action == Action.WITHDRAW) RecordEdit.Withdraw else RecordEdit.Restore
                    repo.planRecordEdit(loaded, edit).also { plan = it; status(summary(it)) }
                }
            }
        }) {
            val current = source
            if (busy || current == null || expired) return@setValidatedPositiveButton false
            val edit = readEdit(action) ?: return@setValidatedPositiveButton false
            val reviewed = plan
            applying = reviewed != null && reviewed.edit == edit
            launchWork {
                if (reviewed == null || reviewed.edit != edit) {
                    val outcome = repo.planRecordEdit(current, edit)
                    if (binding === form && edit == readEdit(action)) {
                        plan = outcome
                        status(summary(outcome))
                    }
                } else {
                    repo.applyRecordEdit(reviewed, keepConflict = reviewed.conflictingRecords.isNotEmpty())
                    if (isAdded) {
                        parentFragmentManager.setFragmentResult(RESULT, bundleOf(MESSAGE to action.done))
                        dismissAllowingStateLoss()
                    }
                }
            }
            false
        }
        return window
    }

    private fun renderInput() {
        val current = source ?: return
        val form = binding ?: return
        val editor = input ?: return
        val field = current.field
        form.editRecordValueMode.setText(selectedMode.label)
        editor.bind(field.key.takeIf { selectedMode == TemporalValueMode.TEXT }, field.name, field, raw, color) { target ->
            ColorPickerSheet.open(childFragmentManager, field, editor.raw, allowName = false,
                initialTarget = target, editorSnapshot = editor.colorSnapshot)
        }
        childFragmentManager.setFragmentResultListener(ColorPickerSheet.resultKey(field.id), this) { _, result ->
            val value = result.getString(ColorPickerSheet.RESULT_VALUE) ?: return@setFragmentResultListener
            raw = value
            color = result.getString(ColorPickerSheet.RESULT_EDITOR)
            editor.acceptColor(value, color)
        }
    }

    private fun retainInput() {
        if (selectedMode == TemporalValueMode.TEXT) input?.let {
            raw = it.raw
            color = it.colorSnapshot
        }
        binding?.let { note = it.editRecordNote.text?.toString().orEmpty() }
    }

    private fun readEdit(action: Action): RecordEdit? {
        if (action == Action.WITHDRAW) return RecordEdit.Withdraw
        if (action == Action.RESTORE) return RecordEdit.Restore
        retainInput()
        val value = selectedMode.value(raw) ?: return null
        if (value is Value.Text && value.raw.isBlank() && value != source?.entry?.value) {
            input?.showValueRequired()
            return null
        }
        return RecordEdit.CorrectValue(value, note)
    }

    private fun summary(plan: RecordEditPlan): String = buildString {
        val context = requireContext()
        fun showChange(title: String, values: RecordValueChange) {
            appendLine(title)
            appendLine(getString(R.string.temporal_record_before_apply, context.temporalResultLabel(values.before)))
            appendLine(getString(R.string.temporal_record_after_apply, context.temporalResultLabel(values.after)))
        }
        if (plan.edit is RecordEdit.CorrectValue) {
            appendLine(getString(R.string.temporal_record_proposed, context.temporalValueLabel(plan.edit.value)))
        }
        showChange(getString(R.string.temporal_record_at_boundary), plan.boundaryValues)
        plan.workYearValues?.let {
            appendLine()
            showChange(getString(R.string.temporal_record_at_work_year, plan.source.workYear), it)
        }
        if (plan.conflictingRecords.isNotEmpty()) {
            appendLine()
            appendLine(getString(R.string.temporal_record_conflict_claims))
            for (record in plan.conflictingRecords.sortedBy { it.code }) {
                val entry = plan.source.entry.copy(record = record)
                appendLine(context.temporalValueLabel(entry.value))
            }
        }
    }.trimEnd()

    private fun status(message: String?) {
        binding?.editRecordStatus?.let {
            it.isVisible = message != null
            it.text = message
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        retainInput()
        outState.putString(SOURCE, source?.let(gson::toJson))
        outState.putString(MODE, selectedMode.name)
        outState.putString(RAW, raw)
        outState.putString(COLOR, color)
        outState.putString(NOTE, note)
    }

    override fun onDestroyView() {
        chooser?.dismiss()
        chooser = null
        binding = null
        input = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "temporalRecordEdit"
        const val RESULT = "temporalRecordEditResult"
        const val MESSAGE = "message"
        private const val CHARACTER = "character"
        private const val CODE = "code"
        private const val REVISION = "revision"
        private const val BASIS_REVISION = "basisRevision"
        private const val LABEL = "label"
        private const val ACTION = "action"
        private const val SOURCE = "source"
        private const val MODE = "mode"
        private const val RAW = "raw"
        private const val COLOR = "color"
        private const val NOTE = "note"

        internal fun newInstance(characterId: Long, entry: HistoryEntry, label: String, action: Action) =
            TemporalRecordEditDialog().apply {
                arguments = bundleOf(CHARACTER to characterId, CODE to entry.record.code, REVISION to entry.record.revision,
                    BASIS_REVISION to entry.basis.revision, LABEL to label, ACTION to action.name)
            }
    }
}
