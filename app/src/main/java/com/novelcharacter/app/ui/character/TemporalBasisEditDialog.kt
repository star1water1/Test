package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.widget.Toast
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
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BasisDatePlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditPlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEditSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordValueChange
import com.novelcharacter.app.data.repository.TemporalRecordRepository.SeparationPlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.WorkYearImpact
import com.novelcharacter.app.data.repository.date
import com.novelcharacter.app.databinding.DialogTemporalBasisEditBinding
import com.novelcharacter.app.ui.common.separateRows
import com.novelcharacter.app.util.TemporalFieldResolver
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.setValidatedPositiveButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalBasisEditDialog : DialogFragment() {
    private data class Review(
        val date: Date?,
        val summary: String,
        val blocked: Boolean,
        val hasConflict: Boolean,
        val apply: suspend () -> TemporalJournal.Recorded<*>
    )

    private val repo by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val gson = Gson()
    private var binding: DialogTemporalBasisEditBinding? = null
    private val journal by lazy { TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database) }
    private val characterId get() = requireArguments().getLong(CHARACTER)
    private var periodSource: RecordEditSource? = null

    /** The records that share the date. Without [chosen] all of them move, which corrects the shared occurrence itself. */
    private var sharing: List<RecordEditSource> = emptyList()
    private var chosen: Set<String>? = null
    private var statedOrders = 0
    private var separatedCode = UUID.randomUUID().toString()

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
        form.editBasisKeepOrders.isSaveEnabled = false
        form.editBasisKeepOrders.isChecked = savedInstanceState?.getBoolean(KEEP_ORDERS) ?: true
        chosen = savedInstanceState?.getStringArrayList(CHOSEN)?.toSet()
        savedInstanceState?.getString(SEPARATED)?.let { separatedCode = it }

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
            val picked = chosen
            form.editBasisRecords.isVisible = sharing.size > 1
            form.editBasisRecords.isEnabled = !busy && !expired
            form.editBasisRecords.text = if (picked == null) getString(R.string.temporal_separate_all, sharing.size)
                else getString(R.string.temporal_separate_some, picked.size, sharing.size)
            form.editBasisKeepOrders.isVisible = picked != null && statedOrders > 0
            form.editBasisKeepOrders.isEnabled = !busy && !expired
            form.editBasisKeepOrders.text = getString(R.string.temporal_separate_keep_orders, statedOrders)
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
        form.editBasisKeepOrders.setOnCheckedChangeListener { _, _ -> forgetReview() }
        form.editBasisRecords.setOnClickListener {
            chooseRecords {
                chosen = it
                forgetReview()
            }
        }
        listOf(date.changeYear, date.changeMonth, date.changeDay).forEach { it.doAfterTextChanged { forgetReview() } }
        window.setValidatedPositiveButton(onShow = {
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    if (recordCode != null) {
                        periodSource = savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, RecordEditSource::class.java) }
                            ?: repo.recordEditSource(characterId, recordCode, args.getLong(REVISION), basis.revision)
                    } else {
                        statedOrders = repo.statedOrders(basis.code)
                        sharing = repo.recordsAt(basis.code)
                        val present = sharing.mapTo(hashSetOf()) { it.entry.record.code }
                        chosen = chosen?.intersect(present)?.takeUnless { it.isEmpty() || it.size == present.size }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                    expired = true
                    status(getString(R.string.temporal_record_stale))
                } catch (failure: Exception) {
                    Log.w(TAG, "Reading what a date applies to", failure)
                    status(getString(R.string.temporal_record_review_error))
                } finally {
                    busy = false
                    refresh()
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
            val moving = chosen
            val keepOrders = form.editBasisKeepOrders.isChecked
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    if (plan == null) {
                        val preview = if (isPeriod) {
                            val command = RecordEdit.CorrectPeriodDate(checkNotNull(proposed))
                            periodReview(repo.planRecordEdit(checkNotNull(periodSource), command), command.date)
                        } else if (moving != null) {
                            separationReview(repo.planSeparation(basis, separatedCode, moving, proposed, keepOrders))
                        } else {
                            basisReview(repo.planBasisDate(basis.code, proposed, basis.revision))
                        }
                        val now = if (form.editBasisUndated.isChecked) null else TemporalDateInput(date).date
                        if (binding === form && now == proposed && form.editBasisUndated.isChecked == undated) {
                            reviewed = preview
                            status(preview.summary)
                        }
                    } else {
                        val saved = plan.apply()
                        if (isAdded) {
                            parentFragmentManager.setFragmentResult(TemporalRecordEditDialog.RESULT,
                                TemporalRecordEditDialog.result(if (moving == null) R.string.temporal_record_date_corrected
                                    else R.string.temporal_separate_done, saved.operation))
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
        return Review(plan.date, (listOfNotNull(summary, detail) + describeImpacts(plan.workYearImpacts)).joinToString("\n\n"),
            blocked = plan.problem != null, hasConflict = false) {
            journal.record(characterId, TemporalOperationKind.DATE) { repo.correctBasisDate(plan) }
        }
    }

    private fun separationReview(plan: SeparationPlan): Review {
        fun TemporalAttributeRecord.subject() = Triple(characterCode, aspect, fieldKeyAtCreation)
        val moving = plan.moving.mapTo(hashSetOf()) { it.subject() }
        val left = plan.staying.count { it.subject() in moving }
        val parts = buildList {
            add(getString(R.string.temporal_separate_scope, plan.moving.size, plan.staying.size))
            if (left > 0) add(getString(R.string.temporal_separate_left_behind, left))
            if (!plan.keepOrders && statedOrders > 0) add(getString(R.string.temporal_separate_orders_left))
            if (plan.separated.date() == plan.original.date()) add(getString(R.string.temporal_separate_same_date))
            plan.problem?.let { add(requireContext().temporalProblemLabel(it)) }
            addAll(describeImpacts(plan.workYearImpacts))
        }
        return Review(plan.separated.date(), parts.joinToString("\n\n"), blocked = plan.problem != null, hasConflict = false) {
            journal.record(characterId, TemporalOperationKind.SEPARATION) { repo.applySeparation(plan) }
        }
    }

    private fun describeImpacts(impacts: List<WorkYearImpact>): List<String> =
        impacts.filter { impact ->
            // The grounds of a judgement can change without its answer, which is not worth the author's attention here.
            fun label(result: TemporalFieldResolver.Result) = requireContext().temporalResultLabel(result, impact.source.subject.aspect)
            label(impact.values.before) != label(impact.values.after)
        }.map {
            val title = getString(R.string.temporal_record_date_impact_field, it.source.characterName,
                requireContext().temporalSubjectLabel(it.source.subject), it.source.workYear)
            describeValues(title, it.values, it.source.subject.aspect)
        }

    private fun chooseRecords(select: (Set<String>?) -> Unit) {
        val context = requireContext()
        val codes = sharing.map { it.entry.record.code }
        val labels = sharing.map { source ->
            val record = source.entry.record
            val kind = getString(if (record.kind == Kind.CHANGE) R.string.temporal_history_change else R.string.temporal_history_observation)
            getString(R.string.temporal_separate_record, source.characterName, context.temporalSubjectLabel(source.subject),
                if (record.withdrawn) getString(R.string.temporal_history_withdrawn, kind) else kind,
                context.temporalValueLabel(source.entry.value, record.aspect))
        }
        val checked = BooleanArray(codes.size) { chosen?.contains(codes[it]) ?: true }
        val picker = MaterialAlertDialogBuilder(context).setTitle(R.string.temporal_separate_choose)
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, index, on -> checked[index] = on }
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.confirm, null).create()
        picker.separateRows()
        picker.setValidatedPositiveButton {
            val picked = codes.filterIndexedTo(linkedSetOf()) { index, _ -> checked[index] }
            if (picked.isEmpty()) Toast.makeText(context, R.string.temporal_separate_none, Toast.LENGTH_SHORT).show()
            else select(picked.takeUnless { it.size == codes.size })
            picked.isNotEmpty()
        }
        picker.show()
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
            journal.record(characterId, TemporalOperationKind.DATE) { repo.applyRecordEdit(plan, keepConflict = conflict) }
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
        outState.putStringArrayList(CHOSEN, chosen?.let { ArrayList(it) })
        outState.putString(SEPARATED, separatedCode)
        binding?.let { form ->
            outState.putString(YEAR, form.editBasisDate.changeYear.text.toString())
            outState.putString(MONTH, form.editBasisDate.changeMonth.text.toString())
            outState.putString(DAY, form.editBasisDate.changeDay.text.toString())
            outState.putBoolean(UNDATED, form.editBasisUndated.isChecked)
            outState.putBoolean(KEEP_ORDERS, form.editBasisKeepOrders.isChecked)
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
        private const val CHOSEN = "chosen"
        private const val SEPARATED = "separated"
        private const val KEEP_ORDERS = "keepOrders"

        internal fun newInstance(characterId: Long, basis: TemporalBasis, label: String) = TemporalBasisEditDialog().apply {
            arguments = bundleOf(BASIS to Gson().toJson(basis), LABEL to label, CHARACTER to characterId)
        }

        internal fun periodRecord(characterId: Long, entry: HistoryEntry, label: String) = TemporalBasisEditDialog().apply {
            arguments = bundleOf(BASIS to Gson().toJson(entry.basis), LABEL to label, RECORD to entry.record.code,
                CHARACTER to characterId, REVISION to entry.record.revision)
        }
    }
}
