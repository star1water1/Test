package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.ArrayAdapter
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BoundaryReference
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeBasis
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeEvidence
import com.novelcharacter.app.ui.common.separateRows
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Time bases and direct links reachable from this character's retained records. */
class TemporalEvidenceDialog : DialogFragment() {
    private data class Row(val title: String, val action: (() -> Unit)? = null)

    private val repository by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val adapter = ArrayAdapter<String>(requireContext(), android.R.layout.simple_list_item_1)
        val args = requireArguments()
        val characterId = args.getLong(CHARACTER)
        val window = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_evidence_title)
            .setAdapter(adapter, null)
            .setNegativeButton(R.string.close, null)
            .setPositiveButton(R.string.temporal_order_add, null)
            .create()
        window.separateRows()
        val focus = args.getString(BASIS)
        var focused = false
        var canCreateOrder = false
        var rows: List<Row> = emptyList()

        fun render(entries: List<Row>) {
            rows = entries
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(rows.map { it.title })
            adapter.notifyDataSetChanged()
        }

        childFragmentManager.setFragmentResultListener(TemporalRecordEditDialog.RESULT, this) { _, result ->
            window.findViewById<View>(android.R.id.content)?.let {
                TemporalRecordEditDialog.report(result, TemporalUndo(requireActivity(), it))
            }
        }
        render(listOf(Row(getString(R.string.temporal_history_loading))))
        window.setOnShowListener {
            window.listView?.setOnItemClickListener { _, _, index, _ -> rows.getOrNull(index)?.action?.invoke() }
            window.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isVisible = canCreateOrder
                setOnClickListener { openOrder(characterId, null, TemporalOrderEditDialog.Action.CREATE) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observeHistoryTimeEvidence(args.getLong(CHARACTER))
                    .catch { error ->
                        Log.e(TAG, "Loading time evidence", error)
                        render(listOf(Row(getString(R.string.temporal_history_error))))
                    }
                    .collect { evidence ->
                        render(evidenceRows(characterId, evidence))
                        canCreateOrder = evidence.bases.size >= 2
                        window.getButton(AlertDialog.BUTTON_POSITIVE)?.isVisible = canCreateOrder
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

    private fun evidenceRows(characterId: Long, evidence: HistoryTimeEvidence): List<Row> {
        if (evidence.bases.isEmpty()) return listOf(Row(getString(R.string.temporal_evidence_empty)))
        val context = requireContext()
        val bases = evidence.bases.associateBy { it.basis.code }
        val text = TemporalEvidenceText(context, evidence.bases)
        fun label(item: HistoryTimeBasis): String = text.boundary(BoundaryReference(item.basis.code, Phase.AT))
        return buildList {
            for (item in evidence.bases) {
                val coordinate = label(item)
                val details = if (item.activeRecords + item.withdrawnRecords == 0) getString(R.string.temporal_evidence_reference_only)
                    else getString(R.string.temporal_evidence_own_usage, item.activeRecords, item.withdrawnRecords)
                val usage = if (item.otherRecords == 0) details else "$details\n" +
                    getString(R.string.temporal_evidence_other_usage, item.otherRecords)
                add(Row("$coordinate\n$usage") { showBasis(characterId, item, coordinate, usage) })
            }
            for (link in evidence.links) {
                val earlier = bases.getValue(link.earlierBasisCode)
                val later = bases.getValue(link.laterBasisCode)
                val state = getString(if (link.withdrawn) R.string.temporal_evidence_withdrawn_order else R.string.temporal_evidence_order)
                val edge = text.order(link)
                add(Row("$state\n$edge") {
                    val actions = buildList<Pair<String, () -> Unit>> {
                        for (item in listOf(earlier, later).distinctBy { it.basis.code }) {
                            add(label(item) to { showBasis(characterId, item, label(item)) })
                        }
                        val edits = if (link.withdrawn) listOf(TemporalOrderEditDialog.Action.RESTORE)
                            else listOf(TemporalOrderEditDialog.Action.CHANGE, TemporalOrderEditDialog.Action.WITHDRAW)
                        for (edit in edits) add(getString(edit.title) to { openOrder(characterId, link, edit) })
                    }
                    MaterialAlertDialogBuilder(context).setTitle(edge)
                        .setItems(actions.map { it.first }.toTypedArray()) { _, index -> actions[index].second() }
                        .setNegativeButton(R.string.close, null).show()
                })
            }
        }
    }

    private fun openOrder(characterId: Long, link: TemporalOrderLink?, action: TemporalOrderEditDialog.Action) {
        val manager = childFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(TemporalOrderEditDialog.TAG) == null) {
            TemporalOrderEditDialog.newInstance(characterId, link, action).showNow(manager, TemporalOrderEditDialog.TAG)
        }
    }

    private fun showBasis(characterId: Long, item: HistoryTimeBasis, label: String, details: String? = null) {
        val builder = MaterialAlertDialogBuilder(requireContext()).setTitle(label)
            .setNegativeButton(R.string.close, null)
        val occurrence = item.basis.kind == TemporalBasisKind.OCCURRENCE
        val owner = item.owner?.takeIf { it.eventId != null }
        builder.setMessage(listOfNotNull(details, when {
            owner != null -> getString(R.string.temporal_event_owns_date, owner.description.orEmpty().take(120))
            occurrence -> getString(R.string.temporal_evidence_occurrence)
            else -> getString(R.string.temporal_evidence_fixed_period)
        }).joinToString("\n\n"))
        if (occurrence && owner == null) builder.setPositiveButton(R.string.temporal_record_correct_date) { _, _ ->
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalBasisEditDialog.TAG) == null) {
                TemporalBasisEditDialog.newInstance(characterId, item.basis, label).showNow(manager, TemporalBasisEditDialog.TAG)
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
