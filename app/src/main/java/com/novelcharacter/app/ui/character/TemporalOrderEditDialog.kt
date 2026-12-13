package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BoundaryReference
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryTimeBasis
import com.novelcharacter.app.data.repository.TemporalRecordRepository.OrderEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.OrderPlan
import com.novelcharacter.app.databinding.DialogTemporalOrderEditBinding
import com.novelcharacter.app.ui.common.separateRows
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.setValidatedPositiveButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalOrderEditDialog : DialogFragment() {
    internal enum class Action(val title: Int) {
        CREATE(R.string.temporal_order_add), CHANGE(R.string.temporal_order_change),
        WITHDRAW(R.string.temporal_order_withdraw), RESTORE(R.string.temporal_order_restore)
    }

    private val repository by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }
    private val gson = Gson()
    private var requestCode = UUID.randomUUID().toString()
    private var earlier: BoundaryReference? = null
    private var later: BoundaryReference? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val characterId = args.getLong(CHARACTER)
        val action = Action.valueOf(requireNotNull(args.getString(ACTION)))
        val original = args.getString(LINK)?.let { gson.fromJson(it, TemporalOrderLink::class.java) }
        val pickEndpoints = action == Action.CREATE || action == Action.CHANGE
        requestCode = savedInstanceState?.getString(REQUEST_CODE) ?: requestCode
        earlier = savedInstanceState?.getString(EARLIER)?.let { gson.fromJson(it, BoundaryReference::class.java) }
            ?: original?.let { BoundaryReference(it.earlierBasisCode, it.earlierPhase) }
        later = savedInstanceState?.getString(LATER)?.let { gson.fromJson(it, BoundaryReference::class.java) }
            ?: original?.let { BoundaryReference(it.laterBasisCode, it.laterPhase) }
        val form = DialogTemporalOrderEditBinding.inflate(layoutInflater)
        val window = MaterialAlertDialogBuilder(requireContext()).setTitle(action.title).setView(form.root)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.temporal_change_review, null).create()
        var options = emptyList<HistoryTimeBasis>()
        var reviewed: OrderPlan? = null
        var busy = true
        fun refresh() {
            val labels = TemporalEvidenceText(requireContext(), options)
            fun available(reference: BoundaryReference?): Boolean = options.any { it.basis.code == reference?.basisCode }
            fun describe(reference: BoundaryReference?): String = reference?.takeIf(::available)?.let(labels::boundary)
                ?: getString(R.string.temporal_order_pick_basis)
            form.earlierBoundary.text = getString(R.string.temporal_order_earlier, describe(earlier))
            form.laterBoundary.text = getString(R.string.temporal_order_later, describe(later))
            form.earlierBoundary.isVisible = pickEndpoints
            form.laterBoundary.isVisible = pickEndpoints
            form.earlierBoundary.isEnabled = !busy && options.isNotEmpty()
            form.laterBoundary.isEnabled = !busy && options.isNotEmpty()
            window.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isEnabled = !busy && available(earlier) && available(later) && reviewed?.problem == null
                setText(if (reviewed == null) R.string.temporal_change_review else when (action) {
                    Action.WITHDRAW, Action.RESTORE -> action.title
                    Action.CREATE, Action.CHANGE -> R.string.save
                })
            }
            window.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !busy
            isCancelable = !busy
        }

        fun clearReview() {
            reviewed = null
            form.orderReview.text = ""
            refresh()
        }

        form.earlierBoundary.setOnClickListener { chooseEndpoint(options) { earlier = it; clearReview() } }
        form.laterBoundary.setOnClickListener { chooseEndpoint(options) { later = it; clearReview() } }
        window.setValidatedPositiveButton(onShow = {
            form.orderReview.setText(R.string.temporal_history_loading)
            refresh()
            lifecycleScope.launch {
                try {
                    options = repository.historyTimeEvidence(characterId).bases
                    val labels = TemporalEvidenceText(requireContext(), options)
                    val stored = original?.takeIf { link ->
                        options.any { it.basis.code == link.earlierBasisCode } && options.any { it.basis.code == link.laterBasisCode }
                    }
                    form.orderReview.text = when {
                        options.isEmpty() || original != null && stored == null -> getString(R.string.temporal_record_stale)
                        stored != null && !pickEndpoints -> labels.order(stored)
                        else -> ""
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Reading order choices", failure)
                    form.orderReview.setText(R.string.temporal_record_review_error)
                } finally {
                    busy = false
                    refresh()
                }
            }
        }) {
            if (busy) return@setValidatedPositiveButton false
            val endpoints = OrderEdit.ChangeBoundaries(checkNotNull(earlier), checkNotNull(later))
            if (pickEndpoints && endpoints.earlier.basisCode == endpoints.later.basisCode) {
                form.orderReview.setText(R.string.temporal_order_choose_distinct)
                return@setValidatedPositiveButton false
            }
            val reviewedPlan = reviewed
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    if (reviewedPlan != null) {
                        val saved = TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database)
                            .record(characterId, TemporalOperationKind.ORDER) { repository.applyOrder(reviewedPlan) }
                        if (isAdded) {
                            parentFragmentManager.setFragmentResult(TemporalRecordEditDialog.RESULT,
                                TemporalRecordEditDialog.result(R.string.temporal_order_saved, saved.operation))
                            dismiss()
                        }
                    } else {
                        val preview = if (action == Action.CREATE) repository.planNewOrder(characterId, requestCode, endpoints)
                        else {
                            val saved = checkNotNull(original)
                            val edit = when (action) {
                                Action.CHANGE -> endpoints
                                Action.WITHDRAW -> OrderEdit.Withdraw
                                Action.RESTORE -> OrderEdit.Restore
                                Action.CREATE -> error("Creation was handled before editing")
                            }
                            repository.planOrder(saved.code, edit, saved.revision, characterId)
                        }
                        reviewed = preview
                        val labels = TemporalEvidenceText(requireContext(), options.map { item ->
                            preview.evidence.bases[item.basis.code]?.let { item.copy(basis = it) } ?: item
                        })
                        form.orderReview.text = describePlan(preview, labels)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                    reviewed = null
                    form.orderReview.setText(R.string.temporal_record_stale)
                } catch (failure: Exception) {
                    reviewed = null
                    Log.w(TAG, "Reviewing direct order", failure)
                    form.orderReview.setText(R.string.temporal_record_review_error)
                } finally {
                    busy = false
                    if (isAdded) refresh()
                }
            }
            false
        }
        return window
    }

    private fun chooseEndpoint(options: List<HistoryTimeBasis>, select: (BoundaryReference) -> Unit) {
        val context = requireContext()
        val labels = TemporalEvidenceText(context, options)
        val titles = options.map { labels.boundary(BoundaryReference(it.basis.code, Phase.AT)) }
        MaterialAlertDialogBuilder(context).setTitle(R.string.temporal_order_pick_basis)
            .setItems(titles.toTypedArray()) { _, index ->
                val basis = options[index].basis
                if (basis.kind == TemporalBasisKind.PERIOD_END) select(BoundaryReference(basis.code, Phase.AT))
                else {
                    val phases = Phase.entries.map { BoundaryReference(basis.code, it) }
                    MaterialAlertDialogBuilder(context).setTitle(R.string.temporal_order_pick_boundary)
                        .setItems(phases.map(labels::boundary).toTypedArray()) { _, phase -> select(phases[phase]) }
                        .setNegativeButton(R.string.cancel, null).show()
                }
            }.setNegativeButton(R.string.cancel, null).show().separateRows()
    }

    private fun describePlan(plan: OrderPlan, labels: TemporalEvidenceText): String = buildList {
        val context = requireContext()
        val title = if (plan.revised.withdrawn) R.string.temporal_order_review_withdraw else R.string.temporal_order_review_apply
        add(getString(title, labels.order(plan.revised)))
        add(getString(R.string.temporal_order_review_scope, plan.evidence.records.size, plan.evidence.bases.size))
        plan.problem?.let { add(context.temporalProblemLabel(it)) }
        plan.remainingOrderProof?.let { path ->
            add(if (path.isEmpty()) getString(R.string.temporal_order_review_calendar_proof) else
                (listOf(getString(R.string.temporal_order_review_remaining_path)) + path.map(labels::order)).joinToString("\n"))
        }
        val changed = plan.workYearImpacts.mapNotNull { impact ->
            val before = context.temporalResultLabel(impact.values.before, impact.source.subject.aspect)
            val after = context.temporalResultLabel(impact.values.after, impact.source.subject.aspect)
            if (before == after) return@mapNotNull null
            val source = impact.source
            val heading = getString(R.string.temporal_record_date_impact_field, source.characterName, context.temporalSubjectLabel(source.subject), source.workYear)
            listOf(heading, getString(R.string.temporal_record_before_apply, before),
                getString(R.string.temporal_record_after_apply, after)).joinToString("\n")
        }
        if (changed.isEmpty() && plan.workYearImpacts.isNotEmpty()) add(getString(R.string.temporal_order_review_same_values))
        addAll(changed)
    }.joinToString("\n\n")

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(REQUEST_CODE, requestCode)
        earlier?.let { outState.putString(EARLIER, gson.toJson(it)) }
        later?.let { outState.putString(LATER, gson.toJson(it)) }
    }

    companion object {
        internal const val TAG = "temporalOrderEdit"
        private const val CHARACTER = "character"
        private const val ACTION = "action"
        private const val LINK = "link"
        private const val REQUEST_CODE = "requestCode"
        private const val EARLIER = "earlier"
        private const val LATER = "later"

        internal fun newInstance(characterId: Long, link: TemporalOrderLink?, action: Action) = TemporalOrderEditDialog().apply {
            arguments = bundleOf(CHARACTER to characterId, LINK to link?.let { Gson().toJson(it) }, ACTION to action.name)
        }
    }
}
