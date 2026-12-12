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
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.Choices
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EditSource
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConcurrentEdit
import com.novelcharacter.app.databinding.DialogTemporalEventReferenceBinding
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalEventReferenceDialog : DialogFragment() {
    private val gson = Gson()
    private var source: EditSource? = null
    private var selection: EventSelection? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        val record = requireNotNull(args.getString(RECORD))
        val repository = TemporalEventReferenceRepository((requireContext().applicationContext as NovelCharacterApp).database)
        val form = DialogTemporalEventReferenceBinding.inflate(layoutInflater)
        source = savedInstanceState?.getString(SOURCE)?.let { gson.fromJson(it, EditSource::class.java) }
        selection = savedInstanceState?.getString(SELECTION)?.let { gson.fromJson(it, EventSelection::class.java) }
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_reference_event_title)
            .setView(form.root).setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.temporal_reference_event_unlink, null).setPositiveButton(R.string.save, null).create()
        var choices: Choices? = null
        var busy = true
        var expired = false

        fun refresh() {
            val loaded = choices
            val selected = selection
            val event = selected?.let { point -> loaded?.options?.firstOrNull { it.id == point.id && it.code == point.code } }
            form.chooseReferenceEvent.isEnabled = !busy && !expired && loaded?.options?.isNotEmpty() == true
            form.chooseReferenceEvent.text = event?.let(::eventLabel) ?: getString(R.string.temporal_reference_event_choose)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !busy && !expired && event != null && event.id != loaded?.currentEvent?.id
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.apply {
                isVisible = source?.reference != null
                isEnabled = !busy && !expired
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.isEnabled = !busy
            isCancelable = !busy
        }

        fun save(event: EventSelection?) {
            val reviewed = source ?: return
            busy = true
            refresh()
            lifecycleScope.launch {
                try {
                    repository.change(reviewed, event)
                    if (isAdded) dismiss()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ConcurrentEdit) {
                    expired = true
                    form.referenceEventStatus.setText(R.string.temporal_record_stale)
                } catch (error: Exception) {
                    Log.w(TAG, "Saving an event reference", error)
                    form.referenceEventStatus.setText(R.string.temporal_record_review_error)
                } finally {
                    busy = false
                    if (isAdded) refresh()
                }
            }
        }

        form.chooseReferenceEvent.setOnClickListener {
            val options = choices?.options.orEmpty()
            requireContext().showSearchableChoice(getString(R.string.temporal_reference_event_choose), options.map(::eventLabel)) { index ->
                val event = options[index]
                selection = EventSelection(event.id, event.code)
                refresh()
            }
        }
        dialog.setValidatedPositiveButton(onShow = {
            refresh()
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener { save(null) }
            form.referenceEventStatus.setText(R.string.temporal_history_loading)
            lifecycleScope.launch {
                try {
                    val loaded = repository.choices(args.getLong(CHARACTER), record, args.getLong(REVISION))
                    if (source != null && source != loaded.source) throw ConcurrentEdit(record)
                    source = loaded.source
                    choices = loaded
                    form.referenceEventStatus.text = when {
                        loaded.currentEvent != null -> getString(R.string.temporal_reference_event_current, eventLabel(loaded.currentEvent))
                        loaded.source.reference != null -> getString(R.string.temporal_reference_event_missing)
                        loaded.options.isEmpty() -> getString(R.string.temporal_reference_event_unavailable)
                        else -> getString(R.string.temporal_reference_event_none)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: ConcurrentEdit) {
                    expired = true
                    form.referenceEventStatus.setText(R.string.temporal_record_stale)
                } catch (error: Exception) {
                    Log.w(TAG, "Loading event choices", error)
                    expired = true
                    form.referenceEventStatus.setText(R.string.temporal_history_error)
                } finally {
                    busy = false
                    refresh()
                }
            }
        }) {
            selection?.let(::save)
            false
        }
        return dialog
    }

    private fun eventLabel(event: TimelineEvent): String {
        val date = requireContext().temporalDateLabel(event.year, event.month, event.day)
        val coordinate = if (event.calendarType.isBlank()) date else getString(R.string.temporal_history_with_calendar, event.calendarType, date)
        return getString(R.string.temporal_reference_event_option, coordinate, event.description.take(120))
    }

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
