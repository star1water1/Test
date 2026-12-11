package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.widget.ArrayAdapter
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeBasis
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeEvidence
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Time bases and direct links reachable from this character's retained records. */
class TemporalEvidenceDialog : DialogFragment() {
    private data class Row(val title: String, val action: (() -> Unit)? = null)

    private val repository by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val adapter = ArrayAdapter<String>(requireContext(), android.R.layout.simple_list_item_1)
        val window = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_evidence_title)
            .setAdapter(adapter, null)
            .setNegativeButton(R.string.close, null)
            .create()
        val args = requireArguments()
        val focus = args.getString(BASIS)
        var focused = false
        var rows: List<Row> = emptyList()

        fun render(entries: List<Row>) {
            rows = entries
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(rows.map { it.title })
            adapter.notifyDataSetChanged()
        }

        render(listOf(Row(getString(R.string.temporal_history_loading))))
        window.setOnShowListener {
            window.listView?.setOnItemClickListener { _, _, index, _ -> rows.getOrNull(index)?.action?.invoke() }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observeHistoryTimeEvidence(args.getLong(CHARACTER))
                    .catch { error ->
                        Log.e(TAG, "Loading time evidence", error)
                        render(listOf(Row(getString(R.string.temporal_history_error))))
                    }
                    .collect { evidence ->
                        render(evidenceRows(evidence))
                        if (!focused && focus != null) {
                            val index = evidence.bases.indexOfFirst { it.basis.code == focus }
                            if (index >= 0) window.listView?.setSelection(index)
                            focused = true
                        }
                    }
            }
        }
        return window
    }

    private fun evidenceRows(evidence: HistoryTimeEvidence): List<Row> {
        if (evidence.bases.isEmpty()) return listOf(Row(getString(R.string.temporal_evidence_empty)))
        val context = requireContext()
        val bases = evidence.bases.associateBy { it.basis.code }
        val calendars = evidence.bases.mapNotNull { it.calendar }.distinctBy { it.code }.groupBy { it.name }
        val occurrenceNumbers = evidence.bases.map { it.basis }.filter { it.kind == TemporalBasisKind.OCCURRENCE }
            .groupBy { it.calendarCode to Triple(it.year, it.month, it.day) }.values.filter { it.size > 1 }
            .flatMap { group -> group.mapIndexed { index, basis -> basis.code to index + 1 } }.toMap()
        fun label(item: HistoryTimeBasis, phase: Phase): String {
            val calendar = item.calendar?.let {
                if (calendars[it.name].orEmpty().size > 1) getString(R.string.temporal_history_calendar_duplicate, it.name, it.code)
                else it.name
            }
            val coordinate = context.temporalBoundaryLabel(item.basis, phase, calendar)
            return occurrenceNumbers[item.basis.code]?.let { getString(R.string.temporal_evidence_same_time, coordinate, it) }
                ?: coordinate
        }
        return buildList {
            for (item in evidence.bases) {
                val coordinate = label(item, Phase.AT)
                val details = if (item.activeRecords + item.withdrawnRecords == 0) getString(R.string.temporal_evidence_reference_only)
                    else getString(R.string.temporal_evidence_own_usage, item.activeRecords, item.withdrawnRecords)
                val usage = if (item.otherRecords == 0) details else "$details\n" +
                    getString(R.string.temporal_evidence_other_usage, item.otherRecords)
                add(Row("$coordinate\n$usage") { showBasis(item, coordinate, usage) })
            }
            for (link in evidence.links) {
                val earlier = bases.getValue(link.earlierBasisCode)
                val later = bases.getValue(link.laterBasisCode)
                val state = getString(if (link.withdrawn) R.string.temporal_evidence_withdrawn_order else R.string.temporal_evidence_order)
                val edge = getString(R.string.temporal_history_constraint, label(earlier, link.earlierPhase), label(later, link.laterPhase))
                val endpoints = listOf(earlier, later).distinctBy { it.basis.code }
                add(Row("$state\n$edge") {
                    MaterialAlertDialogBuilder(context).setTitle(state)
                        .setItems(endpoints.map { label(it, Phase.AT) }.toTypedArray()) { _, index ->
                            val item = endpoints[index]
                            showBasis(item, label(item, Phase.AT))
                        }.setNegativeButton(R.string.close, null).show()
                })
            }
        }
    }

    private fun showBasis(item: HistoryTimeBasis, label: String, details: String? = null) {
        val builder = MaterialAlertDialogBuilder(requireContext()).setTitle(label)
            .setNegativeButton(R.string.close, null)
        val occurrence = item.basis.kind == TemporalBasisKind.OCCURRENCE
        builder.setMessage(listOfNotNull(details, getString(if (occurrence) R.string.temporal_evidence_occurrence
            else R.string.temporal_evidence_fixed_period)).joinToString("\n\n"))
        if (occurrence) builder.setPositiveButton(R.string.temporal_record_correct_date) { _, _ ->
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalBasisEditDialog.TAG) == null) {
                TemporalBasisEditDialog.newInstance(item.basis, label).showNow(manager, TemporalBasisEditDialog.TAG)
            }
        }
        builder.show()
    }

    companion object {
        internal const val TAG = "temporalEvidence"
        private const val CHARACTER = "character"
        private const val BASIS = "basis"

        internal fun newInstance(characterId: Long, basisCode: String?) = TemporalEvidenceDialog().apply {
            arguments = bundleOf(CHARACTER to characterId, BASIS to basisCode)
        }
    }
}
