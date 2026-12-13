package com.novelcharacter.app.ui.timeline

import android.app.Dialog
import android.os.Bundle
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.databinding.DialogTimelineRecordDatesBinding
import com.novelcharacter.app.ui.timeline.TimelineViewModel.RecordWindow
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TimelineRecordDateDialog : DialogFragment() {
    private var form: DialogTimelineRecordDatesBinding? = null
    private var calendarCode: String? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val arguments = requireArguments()
        val initial = readWindow(arguments)
        val byCalendar = arguments.getBoolean(BY_CALENDAR)
        calendarCode = savedInstanceState?.getString(CALENDAR) ?: initial?.calendar?.code
        val view = DialogTimelineRecordDatesBinding.inflate(layoutInflater)
        form = view
        view.recordWindowCalendar.isVisible = byCalendar
        if (!byCalendar) view.recordWindowUndated.setText(R.string.timeline_fact_include_undated)
        view.root.isSaveFromParentEnabled = false
        view.recordWindowStart.setText(savedInstanceState?.getString(START_TEXT) ?: initial?.years?.first?.toString().orEmpty())
        view.recordWindowEnd.setText(savedInstanceState?.getString(END_TEXT) ?: initial?.years?.last?.toString().orEmpty())
        view.recordWindowUndated.isChecked = savedInstanceState?.getBoolean(UNDATED) ?: initial?.includeUndated ?: true
        val builder = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.timeline_records_dates).setView(view.root)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.apply, null)
        if (initial != null) builder.setNeutralButton(if (byCalendar) R.string.timeline_records_clear_dates else R.string.timeline_fact_clear_dates) { _, _ ->
            parentFragmentManager.setFragmentResult(RESULT, Bundle())
        }
        val dialog = builder.create()
        var calendars = emptyList<TemporalCalendar>()
        fun label(calendar: TemporalCalendar): String = if (calendars.count { it.name == calendar.name } > 1)
            getString(R.string.temporal_history_calendar_duplicate, calendar.name, calendar.code) else calendar.name
        fun refresh() {
            val selected = calendars.firstOrNull { it.code == calendarCode }
            view.recordWindowCalendar.isEnabled = calendars.isNotEmpty()
            view.recordWindowCalendar.text = selected?.let(::label) ?: getString(R.string.temporal_history_choose_calendar)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = selected != null || !byCalendar
        }
        view.recordWindowCalendar.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_history_choose_calendar)
                .setItems(calendars.map(::label).toTypedArray()) { _, index ->
                    calendarCode = calendars[index].code
                    refresh()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        dialog.setValidatedPositiveButton(onShow = {
            refresh()
            if (byCalendar) lifecycleScope.launch {
                try {
                    val database = (requireContext().applicationContext as NovelCharacterApp).database
                    calendars = TemporalRecordRepository(database).availableCalendars().sortedBy { it.name }
                    if (calendarCode == null) calendarCode = calendars.singleOrNull()?.code
                    refresh()
                    if (calendars.isEmpty()) view.recordWindowCalendar.setText(R.string.timeline_records_no_calendars)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Reading timeline calendars", failure)
                    view.recordWindowCalendar.setText(R.string.temporal_history_error)
                }
            }
        }) {
            val calendar = calendars.firstOrNull { it.code == calendarCode } 
            if (calendar == null && byCalendar) return@setValidatedPositiveButton false
            val start = view.recordWindowStart.text.toString().trim().toIntOrNull()
            val end = view.recordWindowEnd.text.toString().trim().toIntOrNull()
            view.recordWindowStartLayout.error = if (start == null) getString(R.string.enter_valid_year) else null
            view.recordWindowEndLayout.error = when {
                end == null -> getString(R.string.enter_valid_year)
                start != null && start > end -> getString(R.string.timeline_records_year_order)
                else -> null
            }
            if (start == null || end == null || start > end) return@setValidatedPositiveButton false
            val window = RecordWindow(calendar, start..end, view.recordWindowUndated.isChecked)
            parentFragmentManager.setFragmentResult(RESULT, bundle(window))
            true
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(CALENDAR, calendarCode)
        form?.let {
            outState.putString(START_TEXT, it.recordWindowStart.text.toString())
            outState.putString(END_TEXT, it.recordWindowEnd.text.toString())
            outState.putBoolean(UNDATED, it.recordWindowUndated.isChecked)
        }
    }

    override fun onDestroyView() {
        form = null
        super.onDestroyView()
    }

    companion object {
        internal const val TAG = "timelineRecordDates"
        internal const val RESULT = "timelineRecordDatesResult"
        private const val CALENDAR = "calendar"
        private const val NAME = "name"
        private const val BY_CALENDAR = "byCalendar"
        private const val START = "start"
        private const val END = "end"
        private const val UNDATED = "undated"
        private const val START_TEXT = "startText"
        private const val END_TEXT = "endText"

        internal fun bundle(window: RecordWindow) = bundleOf(CALENDAR to window.calendar?.code, NAME to window.calendar?.name,
            START to window.years.first, END to window.years.last, UNDATED to window.includeUndated)

        internal fun readWindow(bundle: Bundle): RecordWindow? {
            if (!bundle.containsKey(START)) return null
            val calendar = bundle.getString(CALENDAR)?.let { TemporalCalendar(it, bundle.getString(NAME).orEmpty()) }
            return RecordWindow(calendar, bundle.getInt(START)..bundle.getInt(END), bundle.getBoolean(UNDATED))
        }

        /** @param byCalendar 끄면 사건과 같은 연도의 범위만 묻는다. */
        internal fun newInstance(window: RecordWindow?, byCalendar: Boolean) = TimelineRecordDateDialog().apply {
            arguments = (window?.let(::bundle) ?: Bundle()).apply { putBoolean(BY_CALENDAR, byCalendar) }
        }
    }
}
