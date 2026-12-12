package com.novelcharacter.app.ui.character

import android.util.Log
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Lists the records citing [event] and opens the chosen one in its own history.
 *
 * @param canAuthor whether this screen can leave for the change editor. A screen holding an unsaved form cannot.
 */
internal fun Fragment.openEventReferenceRecords(event: TimelineEvent, canAuthor: Boolean) {
    val app = requireContext().applicationContext as NovelCharacterApp
    viewLifecycleOwner.lifecycleScope.launch {
        val entries = try {
            TemporalRecordRepository(app.database).recordsReferencing(event.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("EventReferenceRecords", "Reading the records citing an event", error)
            null
        }
        if (!isAdded || childFragmentManager.isStateSaved) return@launch
        if (entries.isNullOrEmpty()) {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_reference_records_title)
                .setMessage(if (entries == null) R.string.temporal_history_error else R.string.temporal_reference_records_empty)
                .setPositiveButton(R.string.confirm, null).show()
            return@launch
        }
        requireContext().showSearchableChoice(getString(R.string.temporal_reference_records_title), entries.map(::recordLabel)) { index ->
            val record = entries[index].source.record
            val characterId = record.characterId ?: return@showSearchableChoice
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalHistorySheet.TAG) == null) {
                TemporalHistorySheet.newInstance(characterId, record.code, canAuthor).showNow(manager, TemporalHistorySheet.TAG)
            }
        }
    }
}

/** The record keeps its own date here: citing an event does not place the record at that event. */
private fun Fragment.recordLabel(entry: TimelineEntry): String {
    val source = entry.source
    val kind = getString(if (source.record.kind == Kind.CHANGE) R.string.temporal_history_change else R.string.temporal_history_observation)
    val subject = listOfNotNull(entry.novelTitle, entry.characterName).joinToString(" · ")
    return listOf(
        getString(R.string.timeline_temporal_title, subject,
            requireContext().temporalSubjectLabel(source.record.aspect, entry.fieldName), kind),
        requireContext().temporalBoundaryLabel(source.basis, source.record.phase, source.calendar?.name),
        requireContext().temporalValueLabel(source.value, source.record.aspect)
    ).joinToString("\n")
}
