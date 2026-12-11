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
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BasisDatePlan
import com.novelcharacter.app.databinding.DialogTemporalBasisEditBinding
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalBasisEditDialog : DialogFragment() {
    private val repo by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private var binding: DialogTemporalBasisEditBinding? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val basis = Gson().fromJson(requireNotNull(args.getString(BASIS)), TemporalBasis::class.java)
        val form = DialogTemporalBasisEditBinding.inflate(layoutInflater)
        binding = form
        val date = form.editBasisDate
        date.changeYear.setText(savedInstanceState?.getString(YEAR) ?: basis.year?.toString().orEmpty())
        date.changeMonth.setText(savedInstanceState?.getString(MONTH) ?: basis.month?.toString().orEmpty())
        date.changeDay.setText(savedInstanceState?.getString(DAY) ?: basis.day?.toString().orEmpty())
        form.editBasisUndated.isChecked = savedInstanceState?.getBoolean(UNDATED) ?: (basis.year == null)
        form.editBasisSource.text = args.getString(LABEL)
        form.editBasisUndated.isSaveEnabled = false
        date.root.isSaveFromParentEnabled = false

        var reviewed: BasisDatePlan? = null
        var busy = false
        var expired = false
        val window = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_record_correct_date).setView(form.root)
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
                isEnabled = !busy && !expired && reviewed?.problem == null
                setText(if (reviewed == null) R.string.temporal_change_review else R.string.save)
            }
        }
        fun forgetReview() {
            reviewed = null
            if (!expired) status(null)
            refresh()
        }
        form.editBasisUndated.setOnCheckedChangeListener { _, _ -> forgetReview() }
        listOf(date.changeYear, date.changeMonth, date.changeDay).forEach { it.doAfterTextChanged { forgetReview() } }
        window.setValidatedPositiveButton(onShow = { refresh() }) {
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
                        val preview = repo.planBasisDate(basis.code, proposed, basis.revision)
                        val now = if (form.editBasisUndated.isChecked) null else TemporalDateInput(date).date
                        if (binding === form && now == proposed && form.editBasisUndated.isChecked == undated) {
                            reviewed = preview
                            val affected = preview.evidence.records.filter { it.basisCode == basis.code }
                            val summary = getString(R.string.temporal_record_date_impact, affected.size,
                                affected.count { it.withdrawn }, preview.evidence.links.size)
                            val detail = preview.problem?.let { requireContext().temporalResultLabel(it) }
                            val impacts = preview.workYearImpacts.filter { it.values.before != it.values.after }.map {
                                val context = requireContext()
                                val title = getString(R.string.temporal_record_date_impact_field, it.source.characterName,
                                    it.source.field.name, it.source.workYear)
                                val before = getString(R.string.temporal_record_before_apply, context.temporalResultLabel(it.values.before))
                                val after = getString(R.string.temporal_record_after_apply, context.temporalResultLabel(it.values.after))
                                listOf(title, before, after).joinToString("\n")
                            }
                            status((listOfNotNull(summary, detail) + impacts).joinToString("\n\n"))
                        }
                    } else {
                        repo.correctBasisDate(plan)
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
                    Log.w(TAG, "Editing a temporal basis", failure)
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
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

        internal fun newInstance(basis: TemporalBasis, label: String) = TemporalBasisEditDialog().apply {
            arguments = bundleOf(BASIS to Gson().toJson(basis), LABEL to label)
        }
    }
}
