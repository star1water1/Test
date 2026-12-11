package com.novelcharacter.app.ui.novel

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
import com.novelcharacter.app.R
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.NovelCalendarPlan
import com.novelcharacter.app.databinding.DialogNovelCalendarBinding
import com.novelcharacter.app.util.setValidatedPositiveButton
import com.novelcharacter.app.util.showInlineError
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class NovelCalendarDialog : DialogFragment() {
    private var form: DialogNovelCalendarBinding? = null
    private var calendarCode: String? = null
    private var creating = false
    private var loaded = false
    private var creationCode = ""
    private var chooser: AlertDialog? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogNovelCalendarBinding.inflate(layoutInflater)
        form = binding
        val novelId = requireArguments().getLong(NOVEL_ID)
        val repo = TemporalRecordRepository(AppDatabase.getDatabase(requireContext()))
        creationCode = savedInstanceState?.getString(CREATION_CODE) ?: UUID.randomUUID().toString()
        calendarCode = savedInstanceState?.getString(CALENDAR_CODE)
        creating = savedInstanceState?.getBoolean(CREATING) ?: false
        binding.calendarName.setText(savedInstanceState?.getString(DRAFT_NAME).orEmpty())

        var calendars = emptyList<TemporalCalendar>()
        var reviewed: NovelCalendarPlan? = null
        var busy = true
        loaded = false
        val window = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.novel_temporal_calendar_title)
            .setView(binding.root)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.novel_temporal_calendar_review, null)
            .create()

        fun calendarLabel(calendar: TemporalCalendar): String =
            if (calendars.count { it.name == calendar.name } > 1) "${calendar.name} · ${calendar.code}"
            else calendar.name

        fun refreshForm() {
            if (form !== binding) return
            binding.selectCalendar.isEnabled = loaded && !busy
            binding.calendarNameLayout.isVisible = creating
            binding.calendarName.isEnabled = loaded && !busy && reviewed == null
            binding.selectCalendar.text = when {
                creating -> getString(R.string.novel_temporal_calendar_create)
                calendarCode == null -> getString(R.string.novel_temporal_calendar_unbound)
                else -> calendars.firstOrNull { it.code == calendarCode }?.let(::calendarLabel) ?: calendarCode
            }
            window.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
                isEnabled = loaded && !busy
                setText(if (reviewed == null) R.string.novel_temporal_calendar_review else R.string.save)
            }
        }

        fun showStatus(message: String?) {
            if (form !== binding) return
            binding.calendarStatus.text = message
            binding.calendarStatus.isVisible = message != null
        }

        binding.selectCalendar.setOnClickListener {
            val labels = listOf(getString(R.string.novel_temporal_calendar_unbound)) +
                calendars.map(::calendarLabel) + getString(R.string.novel_temporal_calendar_create)
            val selected = if (creating) labels.lastIndex else
                calendars.indexOfFirst { it.code == calendarCode } + 1
            chooser = MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.temporal_history_choose_calendar)
                .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, index ->
                    creating = index == labels.lastIndex
                    calendarCode = calendars.getOrNull(index - 1)?.code
                    reviewed = null
                    showStatus(null)
                    refreshForm()
                    dialog.dismiss()
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
        binding.calendarName.doAfterTextChanged {
            reviewed = null
            showStatus(null)
            refreshForm()
        }
        window.setValidatedPositiveButton(onShow = {
            refreshForm()
            lifecycleScope.launch {
                try {
                    calendars = repo.availableCalendars()
                    if (savedInstanceState?.getBoolean(LOADED) != true) {
                        calendarCode = repo.novelCalendar(novelId)?.code
                    }
                    loaded = true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Log.w(TAG, "Cannot read work calendar", failure)
                    showStatus(getString(R.string.novel_temporal_calendar_error))
                } finally {
                    busy = false
                    refreshForm()
                }
            }
        }) {
            if (busy || !loaded) return@setValidatedPositiveButton false
            val name = binding.calendarName.text.toString().trim()
            if (creating && name.isEmpty()) {
                binding.calendarNameLayout.showInlineError(getString(R.string.novel_temporal_calendar_name_required))
                return@setValidatedPositiveButton false
            }
            val selection = if (creating) CalendarSelection.Create(TemporalCalendar(creationCode, name))
                else calendarCode?.let(CalendarSelection::Existing) ?: CalendarSelection.Unbound
            busy = true
            showStatus(null)
            refreshForm()
            lifecycleScope.launch {
                try {
                    val confirmed = reviewed
                    val plan = confirmed ?: repo.planNovelCalendar(novelId, selection)
                    if (confirmed == null && plan.records.isNotEmpty() &&
                        plan.original?.calendarCode != plan.calendar?.code
                    ) {
                        reviewed = plan
                        showStatus(getString(R.string.novel_temporal_calendar_review_summary,
                            plan.calendar?.let(::calendarLabel) ?: getString(R.string.novel_temporal_calendar_unbound),
                            plan.records.size, plan.incomparableRecords))
                    } else {
                        repo.applyNovelCalendar(plan)
                        if (isAdded && !parentFragmentManager.isStateSaved) dismiss()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                    reviewed = null
                    showStatus(getString(R.string.novel_temporal_calendar_changed))
                } catch (_: IllegalArgumentException) {
                    reviewed = null
                    showStatus(getString(R.string.novel_temporal_calendar_changed))
                } catch (failure: Exception) {
                    reviewed = null
                    Log.w(TAG, "Cannot save work calendar", failure)
                    showStatus(getString(R.string.novel_temporal_calendar_error))
                } finally {
                    busy = false
                    refreshForm()
                }
            }
            false
        }
        return window
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(LOADED, loaded)
        outState.putBoolean(CREATING, creating)
        outState.putString(CALENDAR_CODE, calendarCode)
        outState.putString(CREATION_CODE, creationCode)
        outState.putString(DRAFT_NAME, form?.calendarName?.text?.toString())
    }

    override fun onDestroyView() {
        chooser?.dismiss()
        chooser = null
        form = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "novelCalendar"
        private const val NOVEL_ID = "novelId"
        private const val LOADED = "loaded"
        private const val CREATING = "creating"
        private const val CALENDAR_CODE = "calendarCode"
        private const val CREATION_CODE = "creationCode"
        private const val DRAFT_NAME = "draftName"

        fun newInstance(novelId: Long) = NovelCalendarDialog().apply {
            arguments = bundleOf(NOVEL_ID to novelId)
        }
    }
}
