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
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ObservationSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordValueChange
import com.novelcharacter.app.databinding.DialogTemporalRecordEditBinding
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.setValidatedPositiveButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalRecordEditDialog : DialogFragment() {
    internal enum class Action(val title: Int, val done: Int) {
        CORRECT(R.string.temporal_record_correct_value, R.string.temporal_record_corrected),
        WITHDRAW(R.string.temporal_record_withdraw, R.string.temporal_record_withdrawn),
        RESTORE(R.string.temporal_record_restore, R.string.temporal_record_restored),
        OBSERVE(R.string.temporal_observation_add, R.string.temporal_observation_saved);

        val hasInput: Boolean get() = this == CORRECT || this == OBSERVE
    }

    private sealed interface Submission {
        data class Edit(val command: RecordEdit) : Submission
        data class Observe(val value: Value, val note: String) : Submission
    }

    private data class Review(
        val submission: Submission,
        val summary: String,
        val hasConflict: Boolean,
        val apply: suspend () -> Long?
    )

    private val repo by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val journal by lazy { TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database) }
    private val gson = Gson()
    private val observation by lazy {
        arguments?.getString(OBSERVATION)?.let { gson.fromJson(it, ObservationSource::class.java) }
    }
    private var binding: DialogTemporalRecordEditBinding? = null
    private var input: StateChangeValueEditor? = null
    private var source: RecordEditSource? = null
    private var selectedMode = TemporalValueMode.TEXT
    private var raw = ""
    private var color: String? = null
    private var note = ""
    private var review: Review? = null
    private var copiedProfile = false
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
                isEnabled = (source != null || observation != null) && !busy && !expired
                setText(when {
                    review == null -> R.string.temporal_change_review
                    review?.hasConflict == true -> R.string.temporal_record_keep_conflict
                    action.hasInput -> R.string.save
                    else -> action.title
                })
            }
            form.editRecordValueMode.isEnabled = !busy
            form.editRecordInputs.isVisible = action.hasInput && (source != null || observation != null) && !applying
        }
        fun clearReview() {
            review = null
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
                    review = null
                    expired = true
                    status(getString(R.string.temporal_record_stale))
                } catch (failure: Exception) {
                    review = null
                    Log.w(TAG, "Editing a temporal record", failure)
                    status(getString(R.string.temporal_record_review_error))
                } finally {
                    busy = false
                    applying = false
                    renderAction()
                }
            }
        }
        val profile = observation?.savedProfile
        form.useProfileValue.isVisible = profile != null
        form.useProfileValue.setOnClickListener {
            if (profile == null) return@setOnClickListener
            copiedProfile = true
            selectedMode = TemporalValueMode.TEXT
            raw = profile
            color = null
            clearReview()
            renderInput()
        }
        form.editRecordValueMode.setOnClickListener {
            val choices = TemporalValueMode.entries.filterNot { it == TemporalValueMode.SKIP }
            chooser = MaterialAlertDialogBuilder(requireContext())
                .setTitle(action.title)
                .setItems(choices.map { getString(it.label) }.toTypedArray()) { _, index ->
                    retainInput()
                    selectedMode = choices[index]
                    copiedProfile = false
                    clearReview()
                    renderInput()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        window.setValidatedPositiveButton(onShow = {
            launchWork {
                val label = requireNotNull(args.getString(LABEL))
                val loaded = if (action == Action.OBSERVE) null else
                    savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, RecordEditSource::class.java) }
                        ?: repo.recordEditSource(args.getLong(CHARACTER), requireNotNull(args.getString(CODE)),
                            args.getLong(REVISION), args.getLong(BASIS_REVISION))
                if (binding !== form) return@launchWork
                source = loaded
                form.editRecordSource.text = if (loaded == null) label else getString(R.string.temporal_record_original, label)
                if (action.hasInput) {
                    val value = loaded?.entry?.value
                    selectedMode = savedInstanceState?.getString(MODE)?.let(TemporalValueMode::valueOf)
                        ?: value?.let { TemporalValueMode.from(it) } ?: TemporalValueMode.TEXT
                    raw = savedInstanceState?.getString(RAW) ?: (value as? Value.Text)?.raw.orEmpty()
                    color = savedInstanceState?.getString(COLOR)
                    note = savedInstanceState?.getString(NOTE) ?: loaded?.entry?.record?.note.orEmpty()
                    copiedProfile = savedInstanceState?.getBoolean(COPIED_PROFILE) ?: false
                    form.editRecordNote.setText(note)
                    form.editRecordInputs.isVisible = true
                    renderInput()
                } else {
                    prepareReview(checkNotNull(readSubmission(action))).also { review = it; status(it.summary) }
                }
            }
        }) {
            if (busy || (source == null && observation == null) || expired) return@setValidatedPositiveButton false
            val entered = readSubmission(action) ?: return@setValidatedPositiveButton false
            val reviewed = review
            applying = reviewed?.submission == entered
            launchWork {
                if (reviewed == null || reviewed.submission != entered) {
                    val outcome = prepareReview(entered)
                    if (binding === form && entered == readSubmission(action)) {
                        review = outcome
                        status(outcome.summary)
                    }
                } else {
                    val operation = reviewed.apply()
                    if (isAdded) {
                        parentFragmentManager.setFragmentResult(RESULT, result(action.done, operation))
                        dismissAllowingStateLoss()
                    }
                }
            }
            false
        }
        return window
    }

    private fun renderInput() {
        val subject = source?.subject ?: observation?.subject ?: return
        val characterId = source?.owner?.characterId ?: observation?.owner?.characterId ?: return
        val form = binding ?: return
        val editor = input ?: return
        form.editRecordValueMode.setText(selectedMode.label)
        editor.bind(subject, raw.takeIf { selectedMode == TemporalValueMode.TEXT }, lifecycleScope, color,
            pickColor = { target ->
                ColorPickerSheet.open(childFragmentManager, subject.field, editor.raw, allowName = false,
                    initialTarget = target, editorSnapshot = editor.colorSnapshot, resultChannel = PICKER)
            },
            pickImage = { TemporalImagePicker.open(childFragmentManager, characterId, editor.raw, PICKER) })
        childFragmentManager.setFragmentResultListener(PICKER, this) { _, result ->
            result.getString(TemporalImagePicker.RESULT_PATH)?.let { path ->
                raw = path
                editor.acceptImage(path)
                return@setFragmentResultListener
            }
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

    private fun readSubmission(action: Action): Submission? {
        if (action == Action.WITHDRAW) return Submission.Edit(RecordEdit.Withdraw)
        if (action == Action.RESTORE) return Submission.Edit(RecordEdit.Restore)
        retainInput()
        val value = selectedMode.value(raw) ?: return null
        val storedText = observation?.savedProfile
        val keepsExistingBlank = value == source?.entry?.value ||
            (copiedProfile && storedText != null && value == Value.Text(storedText))
        if (value is Value.Text && value.raw.isBlank() && !keepsExistingBlank) {
            input?.showValueRequired()
            return null
        }
        return if (action == Action.OBSERVE) Submission.Observe(value, note)
            else Submission.Edit(RecordEdit.CorrectValue(value, note))
    }

    private suspend fun prepareReview(submission: Submission): Review = when (submission) {
        is Submission.Edit -> {
            val loaded = checkNotNull(source)
            val plan = repo.planRecordEdit(loaded, submission.command)
            val conflicts = plan.conflictingRecords.sortedBy { it.code }.map { loaded.entry.copy(record = it).value }
            Review(submission, summary(loaded.subject.aspect, (submission.command as? RecordEdit.CorrectValue)?.value, plan.boundaryValues,
                plan.workYearValues, loaded.workYear, conflicts), conflicts.isNotEmpty()) {
                val kind = when (submission.command) {
                    RecordEdit.Withdraw -> TemporalOperationKind.WITHDRAWAL
                    RecordEdit.Restore -> TemporalOperationKind.RESTORATION
                    else -> TemporalOperationKind.CORRECTION
                }
                journal.record(loaded.owner.characterId, kind) {
                    repo.applyRecordEdit(plan, keepConflict = conflicts.isNotEmpty())
                }.operation
            }
        }
        is Submission.Observe -> {
            val operationId = UUID.fromString(requireArguments().getString(OPERATION))
            val plan = repo.planObservation(operationId, checkNotNull(observation), submission.value, submission.note)
            val conflicts = plan.conflictingRecords.sortedBy { it.code }.map { HistoryEntry(it, plan.basis, plan.source.point.calendar).value }
            Review(submission, summary(plan.source.subject.aspect, submission.value, plan.values, null, null, conflicts), conflicts.isNotEmpty()) {
                journal.record(plan.source.owner.characterId, TemporalOperationKind.OBSERVATION) {
                    repo.createObservation(plan, keepConflict = conflicts.isNotEmpty())
                }.operation
            }
        }
    }

    private fun summary(
        aspect: TemporalAspect, proposed: Value?, boundary: RecordValueChange, work: RecordValueChange?, workYear: Int?, conflicts: List<Value>
    ): String = buildString {
        val context = requireContext()
        fun showChange(title: String, values: RecordValueChange) {
            appendLine(title)
            appendLine(getString(R.string.temporal_record_before_apply, context.temporalResultLabel(values.before, aspect)))
            appendLine(getString(R.string.temporal_record_after_apply, context.temporalResultLabel(values.after, aspect)))
        }
        if (proposed != null) {
            appendLine(getString(R.string.temporal_record_proposed, context.temporalValueLabel(proposed, aspect)))
        }
        showChange(getString(R.string.temporal_record_at_boundary), boundary)
        work?.let {
            appendLine()
            showChange(getString(R.string.temporal_record_at_work_year, workYear), it)
        }
        if (conflicts.isNotEmpty()) {
            appendLine()
            appendLine(getString(R.string.temporal_record_conflict_claims))
            conflicts.forEach { appendLine(context.temporalValueLabel(it, aspect)) }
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
        outState.putBoolean(COPIED_PROFILE, copiedProfile)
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
        private const val MESSAGE = "message"
        private const val SAVED = "savedOperation"

        internal fun result(message: Int, operation: Long?) = bundleOf(MESSAGE to message, SAVED to (operation ?: 0L))

        /** Shows a saved edit reported through [RESULT], with the way back when something changed. */
        internal fun report(result: Bundle, undo: TemporalUndo) =
            undo.offer(result.getInt(MESSAGE), result.getLong(SAVED).takeIf { it != 0L })
        private const val PICKER = "temporalRecordPicker"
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
        private const val OBSERVATION = "observation"
        private const val OPERATION = "operation"
        private const val COPIED_PROFILE = "copiedProfile"

        internal fun newInstance(characterId: Long, entry: HistoryEntry, label: String, action: Action) =
            TemporalRecordEditDialog().apply {
                arguments = bundleOf(CHARACTER to characterId, CODE to entry.record.code, REVISION to entry.record.revision,
                    BASIS_REVISION to entry.basis.revision, LABEL to label, ACTION to action.name)
            }

        internal fun observation(source: ObservationSource, label: String) = TemporalRecordEditDialog().apply {
            arguments = bundleOf(OBSERVATION to Gson().toJson(source), OPERATION to UUID.randomUUID().toString(),
                LABEL to label, ACTION to Action.OBSERVE.name)
        }
    }
}
