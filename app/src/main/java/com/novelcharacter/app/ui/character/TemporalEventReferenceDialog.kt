package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.Choices
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EditSource
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.Outcome
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConcurrentEdit
import com.novelcharacter.app.data.repository.recordedDate
import com.novelcharacter.app.data.repository.withDate
import com.novelcharacter.app.databinding.DialogTemporalEventReferenceBinding
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Ties a record to an event, as the time it happened or only as context. The effect on its date is shown before saving. */
class TemporalEventReferenceDialog : DialogFragment() {
    private val gson = Gson()
    private var source: EditSource? = null
    private var selection: EventSelection? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val record = requireNotNull(args.getString(RECORD))
        val repository = TemporalEventReferenceRepository((requireContext().applicationContext as NovelCharacterApp).database)
        val journal = TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database)
        val form = DialogTemporalEventReferenceBinding.inflate(layoutInflater)
        source = savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, EditSource::class.java) }
        selection = savedInstanceState?.getString(SELECTION)?.let { gson.fromJson(it, EventSelection::class.java) }
        // The chosen mode is part of the selection; views restoring themselves would look like the author's taps.
        form.eventLinkModes.isSaveFromParentEnabled = false
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_reference_event_title)
            .setView(form.root).setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.temporal_reference_event_unlink, null).setPositiveButton(R.string.save, null).create()
        var choices: Choices? = null
        var reviewed: Outcome? = null
        var review: Job? = null
        var busy = true
        var expired = false

        fun current(): EventSelection? = choices?.let { loaded -> loaded.currentEvent?.let { EventSelection(it.id, it.code, loaded.occurs) } }

        fun refresh() {
            val loaded = choices
            val chosen = selection
            val event = chosen?.let { point -> loaded?.options?.firstOrNull { it.id == point.id && it.code == point.code } }
            val ready = !busy && !expired
            form.chooseReferenceEvent.isEnabled = ready && loaded?.options?.isNotEmpty() == true
            form.chooseReferenceEvent.text = event?.let(::eventLabel) ?: getString(R.string.temporal_reference_event_choose)
            form.eventLinkModes.isVisible = event != null
            form.eventOccurs.isEnabled = ready && source?.canOccur == true
            form.eventCites.isEnabled = ready
            form.eventLinkCaption.isVisible = event != null
            form.eventLinkCaption.setText(when {
                source?.canOccur == false -> R.string.temporal_event_period_only
                chosen?.occurs == true -> R.string.temporal_event_occurs_caption
                else -> R.string.temporal_reference_event_caption
            })
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = ready && event != null && chosen != current() && reviewed != null
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                isVisible = source?.isLinked == true
                isEnabled = ready
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !busy
            isCancelable = !busy
        }

        fun fail(error: Exception, fallback: Int) {
            form.referenceEventStatus.setText(when (error) {
                is ConcurrentEdit -> R.string.temporal_record_stale.also { expired = true }
                is TemporalEventTimes.CalendarNeeded -> R.string.temporal_event_calendar_needed
                is TemporalEventTimes.OrderBlocked -> R.string.temporal_event_order_blocked
                else -> {
                    Log.w(TAG, "Changing an event link", error)
                    fallback
                }
            })
        }

        fun reviewSelection() {
            review?.cancel()
            reviewed = null
            val loaded = choices ?: return
            val chosen = selection
            if (chosen == null || chosen == current()) {
                form.referenceEventStatus.text = currentLabel(loaded)
                refresh()
                return
            }
            form.referenceEventStatus.text = null
            refresh()
            review = lifecycleScope.launch {
                try {
                    val outcome = repository.preview(loaded.source, chosen)
                    reviewed = outcome
                    form.referenceEventStatus.text = outcomeLabel(loaded, chosen, outcome)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    fail(error, R.string.temporal_record_review_error)
                }
                if (isAdded) refresh()
            }
        }

        fun save(chosen: EventSelection?, agreed: Outcome?) {
            val target = source ?: return
            review?.cancel()
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    val saved = journal.record(target.characterId, TemporalOperationKind.EVENT) { repository.change(target, chosen, agreed) }
                    if (isAdded) {
                        parentFragmentManager.setFragmentResult(TemporalRecordEditDialog.RESULT, TemporalRecordEditDialog.result(
                            if (chosen == null) R.string.temporal_event_unlinked else R.string.temporal_event_linked, saved.operation))
                        dismiss()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    fail(error, R.string.temporal_record_review_error)
                } finally {
                    busy = false
                    if (isAdded) refresh()
                }
            }
        }

        fun showMode() {
            val mode = when {
                selection == null -> View.NO_ID
                selection?.occurs == true -> R.id.eventOccurs
                else -> R.id.eventCites
            }
            if (mode == View.NO_ID) form.eventLinkModes.clearCheck() else form.eventLinkModes.check(mode)
        }

        form.chooseReferenceEvent.setOnClickListener {
            val options = choices?.options.orEmpty()
            requireContext().showSearchableChoice(getString(R.string.temporal_reference_event_choose), options.map(::eventLabel)) { index ->
                val event = options[index]
                val occurs = selection?.occurs ?: agrees(event)
                selection = EventSelection(event.id, event.code, occurs)
                showMode()
                reviewSelection()
            }
        }
        form.eventLinkModes.setOnCheckedChangeListener { _, checked ->
            val occurs = checked == R.id.eventOccurs
            val chosen = selection ?: return@setOnCheckedChangeListener
            if (checked == View.NO_ID || chosen.occurs == occurs) return@setOnCheckedChangeListener
            selection = chosen.copy(occurs = occurs)
            reviewSelection()
        }
        dialog.setValidatedPositiveButton(onShow = {
            refresh()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { save(null, null) }
            form.referenceEventStatus.setText(R.string.temporal_history_loading)
            lifecycleScope.launch {
                try {
                    val loaded = repository.choices(args.getLong(CHARACTER), record, args.getLong(REVISION))
                    if (source != null && source != loaded.source) throw ConcurrentEdit(record)
                    source = loaded.source
                    choices = loaded
                    selection = selection ?: current()
                    busy = false
                    showMode()
                    reviewSelection()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    expired = true
                    fail(error, R.string.temporal_history_error)
                } finally {
                    busy = false
                    refresh()
                }
            }
        }) {
            reviewed?.let { save(selection, it) }
            false
        }
        return dialog
    }

    /** Until the author says otherwise, choosing an event never replaces a different date already written down. */
    private fun agrees(event: TimelineEvent): Boolean {
        val target = source?.takeIf { it.canOccur } ?: return false
        return target.basis.year == null || target.basis == target.basis.withDate(event.recordedDate())
    }

    private fun currentLabel(loaded: Choices): String = when {
        loaded.currentEvent != null -> getString(
            if (loaded.occurs) R.string.temporal_event_occurs_current else R.string.temporal_reference_event_current,
            eventLabel(loaded.currentEvent))
        loaded.source.isLinked -> getString(R.string.temporal_reference_event_missing)
        loaded.options.isEmpty() -> getString(R.string.temporal_reference_event_unavailable)
        else -> getString(R.string.temporal_reference_event_none)
    }

    private fun outcomeLabel(loaded: Choices, chosen: EventSelection, outcome: Outcome): String {
        val context = requireContext()
        val before = context.temporalBoundaryLabel(loaded.source.basis, Phase.AT, loaded.calendarName)
        val after = context.temporalBoundaryLabel(outcome.basis, Phase.AT, outcome.calendarName)
        return buildList {
            when {
                !chosen.occurs -> if (loaded.occurs) add(getString(R.string.temporal_event_result_kept, after))
                before == after -> add(getString(R.string.temporal_event_result_same, after))
                else -> add(getString(R.string.temporal_event_result_moved, before, after))
            }
            if (chosen.occurs) {
                if (outcome.ownRecords > 1) add(getString(R.string.temporal_event_result_shared, outcome.ownRecords))
                if (outcome.otherRecords > 0) add(getString(R.string.temporal_event_result_others, outcome.otherRecords))
                if (outcome.contested > 0) add(getString(R.string.temporal_event_result_contested, outcome.contested))
            }
        }.joinToString("\n\n")
    }

    private fun eventLabel(event: TimelineEvent): String = requireContext().temporalEventLabel(event)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        source?.let { outState.putString(SOURCE, gson.toJson(it)) }
        selection?.let { outState.putString(SELECTION, gson.toJson(it)) }
    }

    companion object {
        internal const val TAG = "temporalEventReference"
        private const val CHARACTER = "character"
        private const val RECORD = "record"
        private const val REVISION = "revision"
        private const val SOURCE = "source"
        private const val SELECTION = "selection"

        internal fun newInstance(characterId: Long, recordCode: String, revision: Long) = TemporalEventReferenceDialog().apply {
            arguments = bundleOf(CHARACTER to characterId, RECORD to recordCode, REVISION to revision)
        }
    }
}
