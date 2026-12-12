package com.novelcharacter.app.ui.character

import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryRead
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ObservationSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.databinding.BottomSheetTemporalHistoryBinding
import com.novelcharacter.app.util.TemporalFieldResolver
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/** Displays saved facts and explicitly selected boundaries without changing the profile. */
internal class TemporalHistorySheet : BottomSheetDialogFragment() {
    private sealed interface Query {
        data object WorkYear : Query
        data class Fixed(val time: Time) : Query
    }

    private var _binding: BottomSheetTemporalHistoryBinding? = null
    private val binding get() = checkNotNull(_binding)
    private val characterId get() = requireArguments().getLong(CHARACTER)
    private val repository by lazy { TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database) }

    private var fields = emptyList<HistoryField>()
    private var workCalendar: TemporalCalendar? = null
    private var workYear: Int? = null
    private var availableCalendars = emptyList<TemporalCalendar>()
    private var selectedField: Bundle? = null
    private var selectedExplicitly = false
    private var calendarCode: String? = null
    private var query: Query? = null
    private var observationSource: ObservationSource? = null
    private var pageSize = ENTRY_PAGE_SIZE
    private var queryJob: Job? = null
    private var focusRecord: String? = null
    private var scrollToRecord: String? = null
    private var openedFromRecord: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedField = savedInstanceState?.getBundle(FIELD)
        selectedExplicitly = savedInstanceState?.getBoolean(FIELD_EXPLICIT) ?: false
        calendarCode = savedInstanceState?.getString(CALENDAR)
        query = savedInstanceState?.getBundle(QUERY)?.let {
            if (it.getBoolean(WORK_YEAR)) Query.WorkYear else it.readTime()?.let { time -> Query.Fixed(time) }
        }
        pageSize = savedInstanceState?.getInt(PAGE_SIZE, ENTRY_PAGE_SIZE) ?: ENTRY_PAGE_SIZE
        focusRecord = if (savedInstanceState == null) requireArguments().getString(FOCUS_RECORD)
            else savedInstanceState.getString(FOCUS_RECORD)
        openedFromRecord = savedInstanceState?.getString(OPENED_FROM_RECORD)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = BottomSheetTemporalHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        binding.closeHistory.setOnClickListener { dismiss() }
        childFragmentManager.setFragmentResultListener(TemporalRecordEditDialog.RESULT, viewLifecycleOwner) { _, result ->
            result.getInt(TemporalRecordEditDialog.MESSAGE).takeIf { it != 0 }?.let {
                Snackbar.make(binding.root, it, Snackbar.LENGTH_SHORT).show()
            }
        }
        binding.openTemporalChange.isVisible = requireArguments().getBoolean(CAN_AUTHOR, true)
        binding.openTemporalChange.setOnClickListener {
            val fieldId = currentField()?.takeIf { it.canResolve && (selectedExplicitly || it.entries.isNotEmpty()) }
                ?.definition?.id ?: 0L
            parentFragmentManager.setFragmentResult(AUTHOR, bundleOf("characterId" to characterId, TemporalChangeFragment.FIELD_ID to fieldId))
            dismiss()
        }
        binding.chooseHistoryField.setOnClickListener { chooseField() }
        binding.openTemporalEvidence.setOnClickListener { openTimeEvidence() }
        binding.chooseHistoryCalendar.setOnClickListener { currentField()?.let { chooseCalendar(calendars(it)) } }
        binding.resolveHistoryDate.setOnClickListener { resolveDate() }
        binding.resolveHistoryWorkYear.setOnClickListener {
            query = Query.WorkYear
            renderQuery()
        }
        binding.confirmHistoryValue.setOnClickListener {
            val source = observationSource ?: return@setOnClickListener
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalRecordEditDialog.TAG) == null) {
                val point = source.point
                val label = point.occurrence?.let { boundaryLabel(it, point.phase, point.calendar?.name) }
                    ?: getString(R.string.temporal_history_end, getString(R.string.temporal_history_with_calendar,
                        point.calendar?.name, dateLabel(point.date?.year, point.date?.month, point.date?.day)))
                TemporalRecordEditDialog.observation(source, getString(R.string.temporal_observation_at, source.field.name, label))
                    .showNow(manager, TemporalRecordEditDialog.TAG)
            }
        }
        binding.moreHistory.setOnClickListener { pageSize += ENTRY_PAGE_SIZE; renderEntries() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                repository.observeHistory(characterId).catch { error ->
                    Log.e(TAG, "Loading character history", error)
                    fields = emptyList()
                    workCalendar = null
                    workYear = null
                    availableCalendars = emptyList()
                    renderSelection()
                    showStatus(R.string.temporal_history_error)
                }.collect {
                    val present = it.fields.mapNotNullTo(hashSetOf()) { field -> field.definition?.id }
                    fields = it.fields + it.availableFields.filterNot { definition -> definition.id in present }.map { definition ->
                        HistoryField(definition, definition.key, null, emptyList(), canResolve = true)
                    }
                    workCalendar = it.workCalendar
                    workYear = it.workYear
                    availableCalendars = it.availableCalendars
                    val requested = focusRecord
                    if (requested != null) {
                        val target = fields.firstOrNull { field -> field.entries.any { entry -> entry.record.code == requested } }
                        if (target != null) {
                            selectedField = target.selection()
                            selectedExplicitly = true
                            openedFromRecord = requested
                            scrollToRecord = requested
                        }
                        focusRecord = null
                    }
                    if (currentField() == null) {
                        selectedField = fields.firstOrNull()?.selection()
                        selectedExplicitly = false
                    }
                    renderSelection()
                }
            }
        }
    }

    private fun chooseField() {
        val choices = fields
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_history_choose_field)
            .setItems(choices.map(::fieldLabel).toTypedArray()) { _, index ->
                selectedField = choices[index].selection()
                selectedExplicitly = true
                calendarCode = null
                query = query?.takeIf { it == Query.WorkYear }
                pageSize = ENTRY_PAGE_SIZE
                renderSelection()
            }.show()
    }

    private fun chooseCalendar(choices: List<TemporalCalendar>) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_history_choose_calendar)
            .setItems(choices.map { calendarLabel(it, choices) }.toTypedArray()) { _, index ->
                calendarCode = choices[index].code
                renderSelection()
            }.show()
    }

    private fun renderSelection() {
        val field = currentField()
        binding.chooseHistoryField.isVisible = fields.isNotEmpty()
        binding.chooseHistoryField.text = if (field == null) getString(R.string.temporal_history_choose_field)
            else getString(R.string.temporal_history_field, fieldLabel(field))
        binding.historyStatus.isVisible = false
        binding.openTemporalEvidence.isVisible = fields.any { it.entries.isNotEmpty() }
        if (field?.canResolve == false) showStatus(R.string.temporal_history_unavailable_field)
        else if (field == null || field.entries.isEmpty()) showStatus(R.string.temporal_history_empty)

        val year = workYear
        binding.resolveHistoryWorkYear.isVisible = field?.canResolve == true && year != null && workCalendar != null
        year?.let { binding.resolveHistoryWorkYear.text = getString(R.string.temporal_history_work_year, it) }
        val calendars = field?.let(::calendars).orEmpty()
        if (calendarCode == null) calendarCode = workCalendar?.code ?: field?.entries?.mapNotNull { it.calendar?.code }
            ?.distinct()?.singleOrNull()
        val currentCalendar = calendars.firstOrNull { it.code == calendarCode }
        binding.dateQueryControls.isVisible = field?.canResolve == true && calendars.isNotEmpty()
        binding.chooseHistoryCalendar.text = if (currentCalendar == null) getString(R.string.temporal_history_choose_calendar)
            else getString(R.string.temporal_history_calendar, calendarLabel(currentCalendar, calendars))
        binding.resolveHistoryDate.isEnabled = currentCalendar != null
        renderEntries()
        renderQuery()
    }

    private fun resolveDate() {
        val input = TemporalDateInput(binding.historyYear.text.toString(), binding.historyMonth.text.toString(),
            binding.historyDay.text.toString())
        binding.historyYearLayout.error = if (input.year == null) getString(R.string.enter_valid_year) else null
        val dateError = getString(R.string.temporal_history_invalid_date)
        binding.historyMonthLayout.error = if (input.invalidMonth) dateError else null
        binding.historyDayLayout.error = if (input.invalidDay) dateError else null
        val date = input.date ?: return
        val calendar = calendarCode ?: return
        query = Query.Fixed(Time.PeriodEnd(calendar, date))
        renderQuery()
    }

    private fun renderEntries() {
        val field = currentField()
        val entries = field?.entries.orEmpty()
        val page = entries.take(pageSize)
        val pinned = entries.firstOrNull { it.record.code == openedFromRecord }?.takeUnless { it in page }
        binding.historyEntries.removeAllViews()
        for (entry in listOfNotNull(pinned) + page) {
            val label = if (entry == pinned) getString(R.string.temporal_history_selected_record, entryLabel(entry)) else entryLabel(entry)
            val row = if (field?.canResolve == true) MaterialButton(
                requireContext(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = label
                isAllCaps = false
                setOnClickListener { openRecord(entry) }
            } else TextView(requireContext()).apply {
                text = label
                TextViewCompat.setTextAppearance(this, R.style.TextAppearance_App_Body)
            }
            binding.historyEntries.addView(row, ViewGroup.LayoutParams(-1, -2))
            if (entry.record.code == scrollToRecord) {
                scrollToRecord = null
                row.post { row.requestRectangleOnScreen(Rect(0, 0, row.width, row.height), true) }
            }
        }
        binding.moreHistory.isVisible = entries.size > pageSize
    }

    private fun openRecord(entry: HistoryEntry) {
        val basis = entry.basis
        val actions = buildList<Pair<Int, () -> Unit>> {
            if (basis.kind == TemporalBasisKind.PERIOD_END) {
                add(R.string.temporal_history_resolve_date to {
                    query = Query.Fixed(Time.PeriodEnd(requireNotNull(basis.calendarCode),
                        Date(requireNotNull(basis.year), basis.month, basis.day)))
                    renderQuery()
                })
            } else {
                add(R.string.temporal_history_before_action to { openOccurrence(basis, Phase.BEFORE) })
                add(R.string.temporal_history_after_action to { openOccurrence(basis, Phase.AFTER) })
            }
            val edits = if (entry.record.withdrawn) listOf(TemporalRecordEditDialog.Action.RESTORE)
                else listOf(TemporalRecordEditDialog.Action.CORRECT, TemporalRecordEditDialog.Action.WITHDRAW)
            for (edit in edits) {
                add(edit.title to {
                    val manager = childFragmentManager
                    if (!manager.isStateSaved && manager.findFragmentByTag(TemporalRecordEditDialog.TAG) == null) {
                        TemporalRecordEditDialog.newInstance(characterId, entry, entryLabel(entry), edit)
                            .showNow(manager, TemporalRecordEditDialog.TAG)
                    }
                })
            }
            val dateAction = when {
                basis.kind == TemporalBasisKind.OCCURRENCE -> R.string.temporal_record_correct_date
                !entry.record.withdrawn -> R.string.temporal_record_move_period
                else -> null
            }
            if (dateAction != null) add(dateAction to {
                val manager = childFragmentManager
                if (!manager.isStateSaved && manager.findFragmentByTag(TemporalBasisEditDialog.TAG) == null) {
                    val editor = if (basis.kind == TemporalBasisKind.OCCURRENCE) {
                        TemporalBasisEditDialog.newInstance(basis, boundaryLabel(basis, Phase.AT, entry.calendar?.name))
                    } else TemporalBasisEditDialog.periodRecord(characterId, entry, entryLabel(entry))
                    editor.showNow(manager, TemporalBasisEditDialog.TAG)
                }
            })
            add(R.string.temporal_evidence_title to { openTimeEvidence(basis.code) })
            add(R.string.temporal_reference_event_title to {
                val manager = childFragmentManager
                if (!manager.isStateSaved && manager.findFragmentByTag(TemporalEventReferenceDialog.TAG) == null) {
                    TemporalEventReferenceDialog.newInstance(characterId, entry.record.code, entry.record.revision)
                        .showNow(manager, TemporalEventReferenceDialog.TAG)
                }
            })
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(boundaryLabel(basis, entry.record.phase, entry.calendar?.name))
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, index -> actions[index].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun openTimeEvidence(basisCode: String? = null) {
        val manager = childFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(TemporalEvidenceDialog.TAG) == null) {
            TemporalEvidenceDialog.newInstance(characterId, basisCode).showNow(manager, TemporalEvidenceDialog.TAG)
        }
    }

    private fun openOccurrence(basis: TemporalBasis, phase: Phase) {
        query = Query.Fixed(Time.Occurrence(basis.code, phase))
        renderQuery()
    }

    private fun renderQuery() {
        queryJob?.cancel()
        observationSource = null
        binding.confirmHistoryValue.isVisible = false
        binding.historyResult.isVisible = false
        val selection = query ?: return
        val field = currentField()?.takeIf { it.canResolve } ?: return
        val fieldId = field.definition?.id ?: return
        binding.historyResult.isVisible = true
        binding.historyResult.setText(R.string.temporal_history_loading)
        queryJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val target = Target(characterId, fieldId)
                binding.historyResult.text = when (selection) {
                    is Query.Fixed -> {
                        val read = repository.resolveHistory(target, selection.time)
                        observationSource = read.observation
                        describeRead(selection.time, read)
                    }
                    Query.WorkYear -> {
                        val read = repository.readWorkYear(target)
                        if (read == null) getString(R.string.temporal_history_work_year_unavailable)
                        else buildString {
                            observationSource = read.history.observation
                            val profileValue = read.profileValue?.let {
                                getString(R.string.temporal_history_work_year_profile, requireContext().temporalValueLabel(Value.Text(it)))
                            } ?: getString(R.string.temporal_history_work_year_profile_missing)
                            appendLine(profileValue)
                            appendLine()
                            appendLine(getString(R.string.temporal_history_work_year_result))
                            append(describeRead(read.time, read.history))
                        }
                    }
                }
                binding.confirmHistoryValue.isVisible = observationSource != null
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalArgumentException) {
                binding.historyResult.setText(R.string.temporal_history_unavailable_boundary)
            } catch (error: Exception) {
                Log.e(TAG, "Reading temporal evidence", error)
                binding.historyResult.setText(R.string.temporal_history_error)
            }
        }
    }

    private fun describeRead(time: Time, read: HistoryRead): String = buildString {
        val knownCalendars = read.calendars.values.toList()
        val names = knownCalendars.associate { it.code to calendarLabel(it, knownCalendars) }
        val bases = read.evidence.bases
        val title = when (time) {
            is Time.PeriodEnd -> getString(R.string.temporal_history_end,
                getString(R.string.temporal_history_with_calendar, names[time.calendar] ?: time.calendar,
                    dateLabel(time.date.year, time.date.month, time.date.day)))
            is Time.Occurrence -> bases.getValue(time.code).let { boundaryLabel(it, time.phase, names[it.calendarCode]) }
            is Time.NewOccurrence -> error("Cannot display an unsaved boundary")
        }
        appendLine(title)
        appendLine(requireContext().temporalResultLabel(read.result))
        if (read.evidence.records.isNotEmpty()) {
            appendLine()
            appendLine(getString(R.string.temporal_history_evidence))
            for (record in read.evidence.records.sortedBy { it.code }) {
                val basis = bases.getValue(record.basisCode)
                appendLine(entryLabel(HistoryEntry(record, basis, read.calendars[basis.calendarCode])))
            }
        }
        if (read.evidence.links.isNotEmpty()) {
            appendLine()
            appendLine(getString(R.string.temporal_history_constraints))
            for (link in read.evidence.links.sortedBy { it.code }) {
                val from = bases.getValue(link.earlierBasisCode)
                val to = bases.getValue(link.laterBasisCode)
                appendLine(getString(R.string.temporal_history_constraint,
                    boundaryLabel(from, link.earlierPhase, names[from.calendarCode]),
                    boundaryLabel(to, link.laterPhase, names[to.calendarCode])))
            }
        }
    }.trimEnd()

    private fun showStatus(resource: Int) {
        binding.historyStatus.setText(resource)
        binding.historyStatus.isVisible = true
    }

    private fun currentField() = fields.firstOrNull { field ->
        val selected = selectedField ?: return@firstOrNull false
        val id = field.definition?.id
        if (id != null) selected.containsKey(FIELD_ID) && selected.getLong(FIELD_ID) == id
        else !selected.containsKey(FIELD_ID) && selected.getString(FIELD_KEY) == field.keyAtCreation &&
            selected.getString(FIELD_UNIVERSE) == field.universeCodeAtCreation
    }

    private fun HistoryField.selection() = definition?.let { bundleOf(FIELD_ID to it.id) }
        ?: bundleOf(FIELD_KEY to keyAtCreation, FIELD_UNIVERSE to universeCodeAtCreation)

    private fun fieldLabel(field: HistoryField): String = field.definition?.name ?: field.keyAtCreation

    private fun calendars(field: HistoryField) = (listOfNotNull(workCalendar) + field.entries.mapNotNull { it.calendar } + availableCalendars)
        .distinctBy { it.code }

    private fun calendarLabel(calendar: TemporalCalendar, calendars: List<TemporalCalendar>): String =
        if (calendars.count { it.name == calendar.name } > 1) {
            getString(R.string.temporal_history_calendar_duplicate, calendar.name, calendar.code)
        } else calendar.name

    private fun entryLabel(entry: HistoryEntry): String {
        val record = entry.record
        val kind = getString(if (record.kind == TemporalFieldResolver.Kind.CHANGE) R.string.temporal_history_change
            else R.string.temporal_history_observation)
        val state = if (record.withdrawn) getString(R.string.temporal_history_withdrawn, kind) else kind
        val label = getString(R.string.temporal_history_entry, state, boundaryLabel(entry.basis, record.phase, entry.calendar?.name),
            requireContext().temporalValueLabel(entry.value))
        return buildList {
            add(label)
            if (record.note.isNotBlank()) add(record.note)
            entry.relatedEvent?.let { event ->
                add(event.description?.let { getString(R.string.temporal_reference_event_current, it.take(120)) }
                    ?: getString(R.string.temporal_reference_event_missing))
            }
        }.joinToString("\n")
    }

    private fun boundaryLabel(basis: TemporalBasis, phase: Phase, calendarName: String?): String =
        requireContext().temporalBoundaryLabel(basis, phase, calendarName)

    private fun dateLabel(year: Int?, month: Int?, day: Int?): String = requireContext().temporalDateLabel(year, month, day)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBundle(FIELD, selectedField)
        outState.putBoolean(FIELD_EXPLICIT, selectedExplicitly)
        outState.putString(CALENDAR, calendarCode)
        outState.putInt(PAGE_SIZE, pageSize)
        outState.putString(FOCUS_RECORD, focusRecord)
        outState.putString(OPENED_FROM_RECORD, openedFromRecord)
        val saved = if (query == Query.WorkYear) bundleOf(WORK_YEAR to true) else when (val time = (query as? Query.Fixed)?.time) {
            is Time.PeriodEnd -> bundleOf(CALENDAR to time.calendar, YEAR to time.date.year,
                MONTH to time.date.month, DAY to time.date.day)
            is Time.Occurrence -> bundleOf(BASIS to time.code, PHASE to time.phase.name)
            else -> null
        }
        outState.putBundle(QUERY, saved)
    }

    private fun Bundle.readTime(): Time? {
        getString(BASIS)?.let { return Time.Occurrence(it, Phase.valueOf(getString(PHASE) ?: Phase.AT.name)) }
        val calendar = getString(CALENDAR) ?: return null
        val month = getInt(MONTH).takeIf { it > 0 }
        val day = getInt(DAY).takeIf { it > 0 }
        return Time.PeriodEnd(calendar, Date(getInt(YEAR), month, day))
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val AUTHOR = "temporalHistoryAuthor"
        const val TAG = "TemporalHistorySheet"
        private const val CHARACTER = "character"
        private const val FOCUS_RECORD = "focusRecord"
        private const val CAN_AUTHOR = "canAuthor"
        private const val OPENED_FROM_RECORD = "openedFromRecord"
        private const val FIELD = "field"
        private const val FIELD_EXPLICIT = "fieldExplicit"
        private const val FIELD_ID = "fieldId"
        private const val FIELD_KEY = "fieldKey"
        private const val FIELD_UNIVERSE = "fieldUniverse"
        private const val CALENDAR = "calendar"
        private const val QUERY = "query"
        private const val WORK_YEAR = "workYear"
        private const val BASIS = "basis"
        private const val PHASE = "phase"
        private const val YEAR = "year"
        private const val MONTH = "month"
        private const val DAY = "day"
        private const val PAGE_SIZE = "pageSize"
        private const val ENTRY_PAGE_SIZE = 20

        fun newInstance(characterId: Long, recordCode: String? = null, canAuthor: Boolean = true) = TemporalHistorySheet().apply {
            arguments = bundleOf(CHARACTER to characterId, FOCUS_RECORD to recordCode, CAN_AUTHOR to canAuthor)
        }
    }
}
