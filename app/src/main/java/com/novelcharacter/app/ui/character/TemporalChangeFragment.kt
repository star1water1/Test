package com.novelcharacter.app.ui.character

import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeContext
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeDraft
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangePlan
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeScope
import com.novelcharacter.app.data.repository.TemporalRecordRepository.EventPoint
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.data.repository.recordedDate
import com.novelcharacter.app.databinding.FragmentTemporalChangeBinding
import com.novelcharacter.app.databinding.ItemTemporalChangeFieldBinding
import com.novelcharacter.app.ui.character.TemporalValueMode as Mode
import com.novelcharacter.app.ui.common.separateRows
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.cappedScrollView
import com.novelcharacter.app.util.setValidatedPositiveButton
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class TemporalChangeFragment : Fragment(R.layout.fragment_temporal_change) {
    private data class Input(val mode: Mode, val raw: String = "", val color: String? = null)
    private data class FieldDraft(val subject: TemporalSubject, val before: Input, val after: Input)
    private data class CalendarDraft(val code: String?, val usesWorkCalendar: Boolean)
    private data class EventKey(val id: Long, val code: String?)

    private val repository by lazy {
        TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database)
    }
    private val characterId get() = requireArguments().getLong("characterId")
    private val gson = Gson()
    private val fields = linkedMapOf<String, FieldRow>()
    private var restoredFields = emptyList<FieldDraft>()
    private var available: ChangeContext? = null
    private var scope: ChangeScope? = null
    private var calendar: CalendarDraft? = null
    private var eventKey: EventKey? = null
    private var events = emptyList<EventPoint>()
    private lateinit var operationId: UUID
    private var binding: FragmentTemporalChangeBinding? = null
    private var prompt: AlertDialog? = null
    private var busy = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        operationId = state?.getString(OPERATION)?.let(UUID::fromString) ?: UUID.randomUUID()
        scope = state?.getString(SCOPE)?.let { gson.fromJson(it, ChangeScope::class.java) }
        calendar = state?.getString(CALENDAR)?.let { gson.fromJson(it, CalendarDraft::class.java) }
        eventKey = state?.getString(EVENT)?.let { gson.fromJson(it, EventKey::class.java) }
        restoredFields = state?.getStringArrayList(FIELDS).orEmpty().map { gson.fromJson(it, FieldDraft::class.java) }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val form = FragmentTemporalChangeBinding.bind(view)
        binding = form
        form.changeToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        form.changeUndated.setOnCheckedChangeListener { _, _ -> renderDate() }
        renderDate()
        form.changeEvent.setOnClickListener { chooseEvent() }
        form.changeCalendar.setOnClickListener { chooseCalendar() }
        form.addChangeField.setOnClickListener { chooseField() }
        form.reviewChange.setOnClickListener { review() }
        form.refreshChangeContext.setOnClickListener { loadContext(reload = true) }
        restoredFields.forEach { addField(it) }
        restoredFields = emptyList()
        loadContext()
    }

    private fun loadContext(reload: Boolean = false) = perform {
        val current = repository.changeContext(characterId)
        if (current == null) {
            available = null
            showStatus(R.string.state_change_fields_unavailable)
            return@perform
        }
        available = current
        events = repository.eventPoints(characterId)
        // An event that is gone leaves the date to the author again, with a word about why.
        var eventGone = eventKey != null && chosenEvent() == null
        if (eventGone) eventKey = null
        binding?.changeTarget?.text = current.characterName
        if (scope == null) {
            scope = current.scope
            calendar = current.workCalendar?.let { CalendarDraft(it.code, usesWorkCalendar = true) }
            // Coming from an event, its date is already decided. One that went missing on the way is reported, not ignored.
            val openedAt = arguments?.getLong(EVENT_ID)?.takeIf { it > 0 }
            eventKey = events.firstOrNull { it.event.id == openedAt }?.event?.let { EventKey(it.id, it.code) }
            if (openedAt != null && eventKey == null) eventGone = true
            val preferred = arguments?.getString(SUBJECT)
            current.subjects.firstOrNull { it.id == preferred }?.let {
                addField(FieldDraft(it, Input(Mode.SKIP), Input(Mode.TEXT)))
            }
        } else if (reload) {
            val original = checkNotNull(scope)
            if (original.characterCode != current.scope.characterCode) {
                available = null
                showStatus(R.string.temporal_change_stale)
                return@perform
            }
            if (original.workCalendarBinding != current.scope.workCalendarBinding) {
                calendar = calendar?.copy(usesWorkCalendar = false)
            }
            scope = current.scope
            for (row in fields.values) {
                val replacement = current.subjects.firstOrNull {
                    it.id == row.subject.id && it.key == row.subject.key &&
                        (it.definition == null || original.universeCode == current.scope.universeCode)
                }
                if (replacement != null) row.reload(replacement)
            }
        }
        renderDate()
        showStatus(R.string.temporal_reference_event_missing.takeIf { eventGone })
    }

    private fun chosenEvent(): EventPoint? = eventKey?.let { key -> events.firstOrNull { it.event.id == key.id && it.event.code == key.code } }

    /** An event that already has recorded changes was given its calendar by the first of them. */
    private fun effectiveCalendar(): CalendarDraft? = chosenEvent()?.basis?.let { CalendarDraft(it.calendarCode, usesWorkCalendar = false) } ?: calendar

    private fun chooseEvent() {
        val labels = listOf(getString(R.string.temporal_change_event_none)) + events.map { requireContext().temporalEventLabel(it.event) }
        requireContext().showSearchableChoice(getString(R.string.temporal_reference_event_choose), labels) { index ->
            eventKey = events.getOrNull(index - 1)?.event?.let { EventKey(it.id, it.code) }
            renderDate()
            showStatus()
            renderControls()
        }
    }

    private fun renderDate() {
        val form = binding ?: return
        val free = eventKey == null
        form.changeUndated.isVisible = free
        form.changeDateInputs.root.isVisible = free && !form.changeUndated.isChecked
    }

    private fun chooseCalendar() {
        val context = available ?: return
        val offered = listOfNotNull(context.workCalendar) + context.calendars.filterNot { it.code == context.workCalendar?.code }
        val labels = offered.map { candidate ->
            val label = calendarLabel(candidate, offered)
            if (candidate.code == context.workCalendar?.code) getString(R.string.temporal_change_calendar_default, label)
            else label
        } + getString(R.string.temporal_change_calendar_unresolved)
        offer(R.string.temporal_history_choose_calendar, labels) { index ->
            val chosen = offered.getOrNull(index)?.code
            calendar = CalendarDraft(chosen, chosen != null && chosen == context.workCalendar?.code &&
                scope?.workCalendarBinding == context.scope.workCalendarBinding)
            showStatus()
            renderControls()
        }
    }

    private fun calendarLabel(calendar: TemporalCalendar, options: List<TemporalCalendar>): String =
        if (options.count { it.name == calendar.name } > 1)
            getString(R.string.temporal_history_calendar_duplicate, calendar.name, calendar.code)
        else calendar.name

    private fun chooseField() {
        val choices = available?.subjects.orEmpty().filterNot { it.id in fields }
        if (choices.isEmpty()) return
        offer(R.string.temporal_history_choose_field, choices.map { requireContext().temporalSubjectLabel(it) }) { index ->
            addField(FieldDraft(choices[index], Input(Mode.SKIP), Input(Mode.TEXT)))
            showStatus()
            renderControls()
        }
    }

    private fun addField(draft: FieldDraft) {
        val parent = binding?.changeItems ?: return
        val views = ItemTemporalChangeFieldBinding.inflate(layoutInflater, parent, false)
        parent.addView(views.root)
        fields[draft.subject.id] = FieldRow(views, draft)
    }

    private inner class FieldRow(private val views: ItemTemporalChangeFieldBinding, draft: FieldDraft) {
        var subject = draft.subject
            private set
        private val before = RowInput(draft.before, views.changeBeforeMode, StateChangeValueEditor(views.changeBeforeValue), "before")
        private val after = RowInput(draft.after, views.changeAfterMode, StateChangeValueEditor(views.changeAfterValue), "after")

        init {
            views.changeFieldTitle.text = requireContext().temporalSubjectLabel(subject)
            views.removeChangeField.setOnClickListener {
                fields.remove(subject.id)
                (views.root.parent as? android.view.ViewGroup)?.removeView(views.root)
                renderControls()
            }
            before.render()
            after.render()
        }

        fun reload(current: TemporalSubject) {
            if (subject == current) return
            before.capture()
            after.capture()
            subject = current
            views.changeFieldTitle.text = requireContext().temporalSubjectLabel(subject)
            before.render()
            after.render()
        }

        fun snapshot() = FieldDraft(subject, before.capture(), after.capture())

        fun submission(): ChangeField? {
            val next = after.value() ?: return null
            val prior = before.value()
            return if (prior == null && before.mode != Mode.SKIP) null else ChangeField(subject, next, prior)
        }

        private inner class RowInput(
            private var state: Input,
            private val control: TextView,
            private val editor: StateChangeValueEditor,
            private val phase: String
        ) {
            private val isBefore = phase == "before"
            private val channel = "temporal_change_${subject.id}_$phase"
            val mode get() = state.mode

            init {
                childFragmentManager.setFragmentResultListener(channel, viewLifecycleOwner) { _, result ->
                    result.getString(TemporalImagePicker.RESULT_PATH)?.let { path ->
                        state = state.copy(raw = path)
                        if (mode == Mode.TEXT) editor.acceptImage(path)
                        return@setFragmentResultListener
                    }
                    val value = result.getString(ColorPickerSheet.RESULT_VALUE) ?: return@setFragmentResultListener
                    val snapshot = result.getString(ColorPickerSheet.RESULT_EDITOR)
                    state = state.copy(raw = value, color = snapshot)
                    if (mode == Mode.TEXT) editor.acceptColor(value, snapshot)
                }
                control.setOnClickListener {
                    val modes = if (isBefore) Mode.entries else Mode.entries.filterNot { it == Mode.SKIP }
                    offer(if (isBefore) R.string.temporal_history_before_action else R.string.temporal_history_after_action,
                        modes.map { getString(it.label) }) { index ->
                        state = capture().copy(mode = modes[index])
                        render()
                    }
                }
            }

            fun capture(): Input {
                if (mode == Mode.TEXT) state = state.copy(raw = editor.raw, color = editor.colorSnapshot)
                return state
            }

            fun render() {
                val label = if (isBefore) R.string.temporal_change_before_mode else R.string.temporal_change_after_mode
                control.text = getString(label, getString(mode.label))
                editor.bind(subject, state.raw.takeIf { mode == Mode.TEXT }, viewLifecycleOwner.lifecycleScope, state.color,
                    pickColor = { target ->
                        ColorPickerSheet.open(childFragmentManager, subject.field, editor.raw, allowName = false,
                            initialTarget = target, editorSnapshot = editor.colorSnapshot, resultChannel = channel)
                    },
                    pickImage = { TemporalImagePicker.open(childFragmentManager, characterId, editor.raw, channel) })
            }

            fun value(): Value? {
                val raw = editor.raw
                if (mode == Mode.TEXT && raw.isBlank()) {
                    editor.showValueRequired()
                    return null
                }
                return mode.value(raw)
            }
        }
    }

    private fun review() {
        val draft = submission() ?: return
        perform {
            val plan = repository.planChange(draft)
            if (draft == submission()) showReview(plan)
        }
    }

    private fun submission(): ChangeDraft? {
        val form = binding ?: return null
        val chosen = effectiveCalendar()
        val event = chosenEvent()
        if (event != null && chosen?.code == null) {
            showStatus(R.string.temporal_change_calendar_needed)
            return null
        }
        val date = event?.event?.recordedDate() ?: if (form.changeUndated.isChecked) null else run {
            if (chosen?.code == null) {
                showStatus(R.string.temporal_change_calendar_needed)
                return null
            }
            val input = TemporalDateInput(form.changeDateInputs)
            input.date ?: run {
                showStatus(if (input.year == null) R.string.enter_valid_year else R.string.temporal_history_invalid_date)
                return null
            }
        }
        val changes = fields.values.map { it.submission() ?: return null }
        if (changes.isEmpty()) return null
        return ChangeDraft(operationId, scope ?: return null, chosen?.code, chosen?.usesWorkCalendar == true, date, changes, event)
    }

    private fun showReview(plan: ChangePlan) {
        val context = requireContext()
        val summary = buildString {
            binding?.changeCalendar?.text?.let { appendLine(it) }
            val date = plan.draft.date
            appendLine(when {
                date == null -> getString(R.string.temporal_history_date_unknown)
                date.month == null -> getString(R.string.event_year_format, date.year)
                date.day == null -> getString(R.string.temporal_history_year_month, date.year, date.month)
                else -> getString(R.string.temporal_history_year_month_day, date.year, date.month, date.day)
            })
            plan.draft.event?.let { appendLine(getString(R.string.temporal_change_event_chosen, it.event.description.take(120))) }
            appendLine()
            for ((change, result) in plan.draft.fields.zip(plan.fields)) {
                val aspect = change.subject.aspect
                appendLine(context.temporalSubjectLabel(change.subject))
                if (change.before != null) {
                    if (result.previous != result.before) {
                        appendLine(getString(R.string.temporal_change_existing_before, context.temporalResultLabel(result.previous, aspect)))
                    }
                    if ((result.before as? Result.Determined)?.value != change.before) {
                        appendLine(getString(R.string.temporal_change_saved_before, context.temporalValueLabel(change.before, aspect)))
                    }
                }
                appendLine(getString(R.string.temporal_change_before_mode, context.temporalResultLabel(result.before, aspect)))
                if ((result.after as? Result.Determined)?.value != change.after) {
                    appendLine(getString(R.string.temporal_change_saved_value, context.temporalValueLabel(change.after, aspect)))
                }
                appendLine(getString(R.string.temporal_change_after_mode, context.temporalResultLabel(result.after, aspect)))
                appendLine()
            }
            append(getString(R.string.temporal_change_after_review))
        }
        val scroll = cappedScrollView(context).apply {
            addView(TextView(context).apply {
                text = summary
                val padding = (24 * resources.displayMetrics.density).toInt()
                setPadding(padding, 0, padding, 0)
            })
        }
        prompt = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.temporal_change_review_title)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create().apply {
                setValidatedPositiveButton {
                    perform {
                        val saved = TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database)
                            .record(plan.draft.scope.characterId, TemporalOperationKind.CHANGE) { repository.createChange(plan) }
                        if (binding != null) {
                            val activity = requireActivity()
                            findNavController().popBackStack()
                            TemporalUndo(activity, activity.findViewById(android.R.id.content))
                                .offer(R.string.temporal_change_done, saved.operation)
                        }
                    }
                    true
                }
                show()
            }
    }

    private fun perform(action: suspend () -> Unit) {
        if (busy || binding == null) return
        busy = true
        showStatus()
        renderControls()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                showStatus(R.string.temporal_change_stale, canReload = true)
            } catch (failure: Exception) {
                Log.w(TAG, "Cannot complete temporal change", failure)
                showStatus(R.string.temporal_change_error, canReload = available == null)
            } finally {
                busy = false
                renderControls()
            }
        }
    }

    private fun renderControls() {
        val form = binding ?: return
        val context = available
        val enabled = !busy && context != null
        val point = chosenEvent()
        form.changeCalendar.isEnabled = enabled && point?.basis == null
        form.changeEvent.isEnabled = enabled && events.isNotEmpty()
        form.changeEvent.text = point?.let { getString(R.string.temporal_change_event_chosen, requireContext().temporalEventLabel(it.event)) }
            ?: getString(R.string.temporal_change_event)
        form.addChangeField.isEnabled = enabled && context?.subjects.orEmpty().any { it.id !in fields }
        form.reviewChange.isEnabled = enabled && fields.isNotEmpty()
        form.refreshChangeContext.isEnabled = !busy
        val current = effectiveCalendar()
        val selection = context?.calendars?.firstOrNull { it.code == current?.code }
        form.changeCalendar.text = when {
            current == null -> getString(R.string.temporal_history_choose_calendar)
            current.code == null -> getString(R.string.temporal_history_calendar_unknown)
            selection == null -> current.code
            current.usesWorkCalendar -> getString(R.string.temporal_change_calendar_default, calendarLabel(selection, context.calendars))
            else -> getString(R.string.temporal_history_calendar, calendarLabel(selection, context.calendars))
        }
    }

    private fun offer(title: Int, items: List<String>, select: (Int) -> Unit) {
        prompt = MaterialAlertDialogBuilder(requireContext()).setTitle(title)
            .setItems(items.toTypedArray()) { _, index -> select(index) }
            .setNegativeButton(R.string.cancel, null)
            .show().also { it.separateRows() }
    }

    private fun showStatus(message: Int? = null, canReload: Boolean = false) {
        val form = binding ?: return
        form.changeStatus.isVisible = message != null
        message?.let { form.changeStatus.setText(it) }
        form.refreshChangeContext.isVisible = canReload
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(OPERATION, operationId.toString())
        outState.putString(SCOPE, scope?.let(gson::toJson))
        outState.putString(CALENDAR, calendar?.let(gson::toJson))
        outState.putString(EVENT, eventKey?.let(gson::toJson))
        val drafts = if (binding == null) restoredFields else fields.values.map { it.snapshot() }
        outState.putStringArrayList(FIELDS, ArrayList(drafts.map(gson::toJson)))
    }

    override fun onDestroyView() {
        restoredFields = fields.values.map { it.snapshot() }
        fields.clear()
        prompt?.dismiss()
        prompt = null
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val SUBJECT = "subject"
        private const val EVENT_ID = "eventId"

        /** Opens the form with its time already set to an event. */
        fun atEvent(characterId: Long, eventId: Long) = bundleOf("characterId" to characterId, EVENT_ID to eventId)

        private const val TAG = "TemporalChange"
        private const val OPERATION = "operation"
        private const val SCOPE = "scope"
        private const val CALENDAR = "calendar"
        private const val EVENT = "event"
        private const val FIELDS = "fields"
    }
}
