package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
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
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.databinding.DialogTemporalPointBinding
import com.novelcharacter.app.util.setValidatedPositiveButton
import kotlinx.coroutines.launch

/** Asks for a date on a chosen calendar. The host receives the boundary on its channel. */
internal class TemporalPointDialog : DialogFragment() {
    private var calendarCode: String? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val args = requireArguments()
        calendarCode = (savedInstanceState ?: args).getString(CALENDAR)
        val form = DialogTemporalPointBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_compare_enter_date).setView(form.root)
            .setNegativeButton(R.string.cancel, null).setPositiveButton(R.string.apply, null).create()
        var calendars = emptyList<TemporalCalendar>()
        fun refresh() {
            val selected = calendars.firstOrNull { it.code == calendarCode }
            form.pointCalendar.isEnabled = calendars.isNotEmpty()
            form.pointCalendar.text = selected?.let { requireContext().temporalCalendarLabel(it, calendars) }
                ?: getString(R.string.temporal_history_choose_calendar)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = selected != null
        }
        form.pointCalendar.setOnClickListener {
            MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_history_choose_calendar)
                .setItems(calendars.map { requireContext().temporalCalendarLabel(it, calendars) }.toTypedArray()) { _, index ->
                    calendarCode = calendars[index].code
                    refresh()
                }.setNegativeButton(R.string.cancel, null).show()
        }
        dialog.setValidatedPositiveButton(onShow = {
            refresh()
            lifecycleScope.launch {
                val database = (requireContext().applicationContext as NovelCharacterApp).database
                calendars = TemporalRecordRepository(database).availableCalendars().sortedBy { it.name }
                if (calendarCode == null) calendarCode = calendars.singleOrNull()?.code
                refresh()
            }
        }) {
            val input = TemporalDateInput(form.pointDate)
            val calendar = calendarCode
            val date = input.date
            form.pointError.isVisible = date == null
            if (date == null || calendar == null) {
                form.pointError.setText(if (input.year == null) R.string.enter_valid_year else R.string.temporal_history_invalid_date)
                return@setValidatedPositiveButton false
            }
            parentFragmentManager.setFragmentResult(requireNotNull(args.getString(CHANNEL)), Time.PeriodEnd(calendar, date).toBundle())
            true
        }
        return dialog
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(CALENDAR, calendarCode)
    }

    companion object {
        const val TAG = "temporalPoint"
        private const val CALENDAR = "selectedCalendar"
        private const val CHANNEL = "channel"

        fun newInstance(calendarCode: String?, channel: String) = TemporalPointDialog().apply {
            arguments = bundleOf(CALENDAR to calendarCode, CHANNEL to channel)
        }
    }
}
