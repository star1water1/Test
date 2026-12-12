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
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BasisDatePlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditPlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordValueChange
import com.novelcharacter.app.databinding.DialogTemporalBasisEditBinding
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalBasisEditDialog : DialogFragment() {
    private data class Review(
        val date: Date?,
        val summary: String,
        val blocked: Boolean,
        val hasConflict: Boolean,
        val apply: suspend () -> Unit
    )

    private val repo by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val gson = Gson()
    private var binding: DialogTemporalBasisEditBinding? = null
    private var periodSource: RecordEditSource? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val basis = gson.fromJson(requireNotNull(args.getString(BASIS)), TemporalBasis::class.java)
        val recordCode = args.getString(RECORD)
        val isPeriod = recordCode != null
        val form = DialogTemporalBasisEditBinding.inflate(layoutInflater)
        binding = form
        val date = form.editBasisDate
        date.changeYear.setText(savedInstanceState?.getString(YEAR) ?: basis.year?.toString().orEmpty())
        date.changeMonth.setText(savedInstanceState?.getString(MONTH) ?: basis.month?.toString().orEmpty())
        date.changeDay.setText(savedInstanceState?.getString(DAY) ?: basis.day?.toString().orEmpty())
        form.editBasisUndated.isChecked = !isPeriod && (savedInstanceState?.getBoolean(UNDATED) ?: (basis.year == null))
        form.editBasisUndated.isVisible = !isPeriod
        form.editBasisSource.text = args.getString(LABEL)
        form.editBasisUndated.isSaveEnabled = false
        date.root.isSaveFromParentEnabled = false

        var reviewed: Review? = null
        var busy = false
        var expired = false
        val window = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (isPeriod) R.string.temporal_record_move_period else R.string.temporal_record_correct_date).setView(form.root)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.temporal_change_review, null).create()
        fun status(message: String?) {
            if (binding === form) {
                form.editBasisStatus.text = message
                form.editBasisStatus.isVisible = message != null
            }
        }
        fun refresh() {
            if (binding !== form) return
            date.root.isVisible = !form.editBasisUndated.isChecked
            form.editBasisUndated.isEnabled = !busy && !expired
            listOf(date.changeYear, date.changeMonth, date.changeDay).forEach { it.isEnabled = !busy && !expired }
            window.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isEnabled = !busy && !expired && reviewed?.blocked != true && (!isPeriod || periodSource != null)
                setText(when {
                    reviewed == null -> R.string.temporal_change_review
                    reviewed?.hasConflict == true -> R.string.temporal_record_keep_conflict
                    else -> R.string.save
                })
            }
        }
        fun forgetReview() {
            reviewed = null
            if (!expired) status(null)
            refresh()
        }
        form.editBasisUndated.setOnCheckedChangeListener { _, _ -> forgetReview() }
        listOf(date.changeYear, date.changeMonth, date.changeDay).forEach { it.doAfterTextChanged { forgetReview() } }
        window.setValidatedPositiveButton(onShow = {
            refresh()
            if (recordCode != null) {
                busy = true
                refresh()
                lifecycleScope.launch {
                    try {
                        periodSource = savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, RecordEditSource::class.java) }
                            ?: repo.recordEditSource(args.getLong(CHARACTER), recordCode, args.getLong(REVISION), basis.revision)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                        expired = true
                        status(getString(R.string.temporal_record_stale))
                    } catch (failure: Exception) {
                        Log.w(TAG, "Reading a period-end claim", failure)
                        status(getString(R.string.temporal_record_review_error))
                    } finally {
                        busy = false
                        refresh()
                    }
                }
            }
        }) {
            if (busy || expired) return@setValidatedPositiveButton false
            val input = TemporalDateInput(date)
            val undated = form.editBasisUndated.isChecked
            if (!undated && input.date == null) {
                status(getString(if (input.year == null) R.string.enter_valid_year else R.string.temporal_history_invalid_date))
                return@setValidatedPositiveButton false
            }
            val proposed = input.date.takeUnless { undated }
            val plan = reviewed?.takeIf { it.date == proposed }
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    if (plan == null) {
                        val preview = if (isPeriod) {
                            val command = RecordEdit.CorrectPeriodDate(checkNotNull(proposed))
                            periodReview(repo.planRecordEdit(checkNotNull(periodSource), command), command.date)
                        } else {
                            basisReview(repo.planBasisDate(basis.code, proposed, basis.revision))
                        }
                        val now = if (form.editBasisUndated.isChecked) null else TemporalDateInput(date).date
                        if (binding === form && now == proposed && form.editBasisUndated.isChecked == undated) {
                            reviewed = preview
                            status(preview.summary)
                        }
                    } else {
                        plan.apply()
                        if (isAdded) {
                            parentFragmentManager.setFragmentResult(TemporalRecordEditDialog.RESULT,
                                bundleOf(TemporalRecordEditDialog.MESSAGE to R.string.temporal_record_date_corrected))
                            dismissAllowingStateLoss()
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                    reviewed = null
                    expired = true
                    status(getString(R.string.temporal_record_stale))
                } catch (failure: Exception) {
                    reviewed = null
                    Log.w(TAG, "Editing a temporal date", failure)
                    status(getString(R.string.temporal_record_review_error))
                } finally {
                    busy = false
                    refresh()
                }
            }
            false
        }
        return window
    }

    private fun basisReview(plan: BasisDatePlan): Review {
        val affected = plan.evidence.records.filter { it.basisCode == plan.original.code }
        val summary = getString(R.string.temporal_record_date_impact, affected.size,
            affected.count { it.withdrawn }, plan.evidence.links.size)
        val detail = plan.problem?.let { requireContext().temporalProblemLabel(it) }
        val impacts = plan.workYearImpacts.filter { it.values.before != it.values.after }.map {
            val title = getString(R.string.temporal_record_date_impact_field, it.source.characterName,
                requireContext().temporalSubjectLabel(it.source.subject), it.source.workYear)
            describeValues(title, it.values, it.source.subject.aspect)
        }
        return Review(plan.date, (listOfNotNull(summary, detail) + impacts).joinToString("\n\n"),
            blocked = plan.problem != null, hasConflict = false) { repo.correctBasisDate(plan) }
    }

    private fun periodReview(plan: RecordEditPlan, date: Date): Review {
        val conflict = plan.conflictingRecords.isNotEmpty()
        val aspect = plan.source.subject.aspect
        val summary = buildList {
            add(getString(R.string.temporal_record_move_period_scope, requireContext().temporalSubjectLabel(plan.source.subject)))
            add(describeValues(getString(R.string.temporal_record_move_start), plan.boundaryValues, aspect))
            plan.destination?.let { add(describeValues(getString(R.string.temporal_record_move_destination), it.values, aspect)) }
            plan.workYearValues?.let { add(describeValues(getString(R.string.temporal_record_at_work_year, plan.source.workYear), it, aspect)) }
            if (conflict) {
                val basis = checkNotNull(plan.destination).basis
                val context = requireContext()
                val values = plan.conflictingRecords.sortedBy { it.code }.map {
                    context.temporalValueLabel(HistoryEntry(it, basis, plan.source.entry.calendar).value, it.aspect)
                }
                add((listOf(getString(R.string.temporal_record_conflict_claims)) + values).joinToString("\n"))
            }
        }.joinToString("\n\n")
        return Review(date, summary, blocked = false, hasConflict = conflict) {
            repo.applyRecordEdit(plan, keepConflict = conflict)
        }
    }

    private fun describeValues(title: String, change: RecordValueChange, aspect: TemporalAspect): String {
        val context = requireContext()
        val before = getString(R.string.temporal_record_before_apply, context.temporalResultLabel(change.before, aspect))
        val after = getString(R.string.temporal_record_after_apply, context.temporalResultLabel(change.after, aspect))
        return listOf(title, before, after).joinToString("\n")
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(SOURCE, periodSource?.let(gson::toJson))
        binding?.let { form ->
            outState.putString(YEAR, form.editBasisDate.changeYear.text.toString())
            outState.putString(MONTH, form.editBasisDate.changeMonth.text.toString())
            outState.putString(DAY, form.editBasisDate.changeDay.text.toString())
            outState.putBoolean(UNDATED, form.editBasisUndated.isChecked)
        }
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "temporalBasisEdit"
        private const val BASIS = "basis"
        private const val LABEL = "label"
        private const val YEAR = "year"
        private const val MONTH = "month"
        private const val DAY = "day"
        private const val UNDATED = "undated"
        private const val RECORD = "record"
        private const val CHARACTER = "character"
        private const val REVISION = "revision"
        private const val SOURCE = "source"

        internal fun newInstance(basis: TemporalBasis, label: String) = TemporalBasisEditDialog().apply {
            arguments = bundleOf(BASIS to Gson().toJson(basis), LABEL to label)
        }

        internal fun periodRecord(characterId: Long, entry: HistoryEntry, label: String) = TemporalBasisEditDialog().apply {
            arguments = bundleOf(BASIS to Gson().toJson(entry.basis), LABEL to label, RECORD to entry.record.code,
                CHARACTER to characterId, REVISION to entry.record.revision)
        }
    }
}
