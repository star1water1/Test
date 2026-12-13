package com.novelcharacter.app.ui.character

import android.graphics.Rect
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.os.bundleOf
import androidx.core.graphics.drawable.toDrawable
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
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryEntry
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.HistoryRead
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ObservationSource
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileGap
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ProfileReading
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.databinding.BottomSheetTemporalHistoryBinding
import com.novelcharacter.app.util.CharacterImageLoader
import com.novelcharacter.app.util.TemporalFieldResolver
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.loadCharacterThumbnail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Displays saved facts at selected boundaries. The profile changes only for an item the author set to follow its records. */
internal class TemporalHistorySheet : BottomSheetDialogFragment() {
    private sealed interface Query {
        data object WorkYear : Query
        data class Fixed(val time: Time) : Query
    }

    private var _binding: BottomSheetTemporalHistoryBinding? = null
    private val binding get() = checkNotNull(_binding)
    private val characterId get() = requireArguments().getLong(CHARACTER)
    private val canCompare get() = requireArguments().getBoolean(CAN_COMPARE, true)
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
    private var profileReading: ProfileReading? = null
    private var profileJob: Job? = null
    private var savingProfile: Job? = null
    private var focusRecord: String? = null
    private var scrollToRecord: String? = null
    private var openedFromRecord: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedField = savedInstanceState?.getBundle(FIELD)
        selectedExplicitly = savedInstanceState?.getBoolean(FIELD_EXPLICIT) ?: false
        calendarCode = savedInstanceState?.getString(CALENDAR)
        query = if (savedInstanceState == null) requireArguments().getBundle(QUERY)?.readTemporalTime()?.let { Query.Fixed(it) }
            else savedInstanceState.getBundle(QUERY)?.let {
                if (it.getBoolean(WORK_YEAR)) Query.WorkYear else it.readTemporalTime()?.let { time -> Query.Fixed(time) }
            }
        if (savedInstanceState == null) requireArguments().getString(SUBJECT)?.let {
            selectedField = bundleOf(SUBJECT to it)
            selectedExplicitly = true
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
            TemporalRecordEditDialog.report(result, TemporalUndo(requireActivity(), binding.root))
        }
        binding.openTemporalChange.isVisible = requireArguments().getBoolean(CAN_AUTHOR, true)
        binding.openTemporalChange.setOnClickListener {
            val subject = currentField()?.takeIf { it.canResolve && (selectedExplicitly || it.entries.isNotEmpty()) }
                ?.subject?.id.orEmpty()
            parentFragmentManager.setFragmentResult(AUTHOR, bundleOf("characterId" to characterId, TemporalChangeFragment.SUBJECT to subject))
            dismiss()
        }
        binding.chooseHistoryField.setOnClickListener { chooseField() }
        binding.openTemporalComparison.setOnClickListener { defaultComparison()?.let { (left, right) -> openComparison(left, right) } }
        binding.openTemporalEvidence.setOnClickListener { openTimeEvidence() }
        binding.openTemporalOperations.setOnClickListener {
            val manager = childFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(TemporalOperationsDialog.TAG) == null) {
                TemporalOperationsDialog.newInstance(characterId).showNow(manager, TemporalOperationsDialog.TAG)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TemporalJournal((requireContext().applicationContext as NovelCharacterApp).database).observe(characterId)
                    .catch { Log.e(TAG, "Loading recent operations", it) }
                    .collect { binding.openTemporalOperations.isVisible = it.isNotEmpty() }
            }
        }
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
                TemporalRecordEditDialog.observation(source, getString(R.string.temporal_observation_at,
                    requireContext().temporalSubjectLabel(source.subject), label))
                    .showNow(manager, TemporalRecordEditDialog.TAG)
            }
        }
        binding.followRecords.setOnClickListener {
            // The switch shows what is stored, so it moves only after the change is saved.
            val turnOn = binding.followRecords.isChecked
            binding.followRecords.isChecked = !turnOn
            val reading = profileReading ?: return@setOnClickListener
            if (!turnOn) saveProfile { repository.stopFollowing(reading.target, reading.subject) }
            else useRecordedValue(reading)
        }
        binding.useRecordedValue.setOnClickListener { profileReading?.let(::useRecordedValue) }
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
                    val present = it.fields.mapNotNullTo(hashSetOf()) { field -> field.subject?.id }
                    fields = it.fields + it.availableSubjects.filterNot { subject -> subject.id in present }.map { subject ->
                        HistoryField(subject, subject.key, null, emptyList(), canResolve = true)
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
        binding.openTemporalComparison.isVisible = canCompare && defaultComparison() != null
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
        renderProfile()
        renderEntries()
        renderQuery()
    }

    private fun renderProfile() {
        profileJob?.cancel()
        val target = currentField()?.takeIf { it.canResolve && it.entries.isNotEmpty() }?.subject?.let { Target(characterId, it) }
        if (target == null || profileReading?.target != target) showProfile(null)
        if (target == null) return
        profileJob = viewLifecycleOwner.lifecycleScope.launch {
            val reading = try {
                repository.readProfile(target)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Reading profile state", error)
                null
            }
            showProfile(reading)
        }
    }

    private fun showProfile(reading: ProfileReading?) {
        profileReading = reading
        binding.followRecords.isVisible = reading != null
        binding.followStatus.isVisible = reading != null
        binding.useRecordedValue.isVisible = reading?.held == true
        if (reading == null) return
        binding.followRecords.isChecked = reading.follows
        binding.followRecords.isEnabled = reading.follows || reading.recorded != null
        val gap = when (reading.gap) {
            ProfileGap.NO_WORK_YEAR -> getString(R.string.temporal_profile_no_year)
            ProfileGap.UNDETERMINED -> getString(R.string.temporal_profile_undetermined)
            ProfileGap.IMAGE_MISSING -> getString(R.string.temporal_profile_image_missing)
            null -> null
        }
        binding.followStatus.text = when {
            gap != null -> if (reading.follows) getString(R.string.temporal_profile_kept, gap) else gap
            reading.held -> getString(R.string.temporal_profile_held, profileLabel(reading, reading.recorded.orEmpty()),
                profileLabel(reading, reading.profile))
            reading.follows -> getString(R.string.temporal_profile_following, reading.year)
            else -> getString(R.string.temporal_profile_available, reading.year)
        }
    }

    private fun profileLabel(reading: ProfileReading, value: String) = if (value.isEmpty()) {
        getString(R.string.temporal_history_work_year_profile_missing)
    } else requireContext().temporalValueLabel(Value.Text(value), reading.subject.aspect)

    private fun useRecordedValue(reading: ProfileReading) {
        val recorded = reading.recorded ?: return
        val follow = { saveProfile { repository.followRecords(reading) } }
        if (reading.matches) follow()
        else MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.temporal_profile_replace_title)
            .setMessage(getString(R.string.temporal_profile_replace_message, reading.year, profileLabel(reading, recorded),
                profileLabel(reading, reading.profile)))
            .setPositiveButton(R.string.temporal_profile_replace) { _, _ -> follow() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun saveProfile(change: suspend () -> Unit) {
        if (savingProfile?.isActive == true) return
        savingProfile = viewLifecycleOwner.lifecycleScope.launch {
            try {
                change()
            } catch (error: CancellationException) {
                throw error
            } catch (_: TemporalRecordRepository.ConcurrentEdit) {
                Snackbar.make(binding.root, R.string.temporal_profile_changed, Snackbar.LENGTH_LONG).show()
            } catch (error: Exception) {
                Log.e(TAG, "Saving profile reflection", error)
                Snackbar.make(binding.root, R.string.temporal_profile_error, Snackbar.LENGTH_LONG).show()
            }
            renderProfile()
        }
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
                (entry.value as? Value.Text)?.takeIf { entry.record.aspect == TemporalAspect.IMAGE }?.let { showThumbnail(it.raw) }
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

    private fun MaterialButton.showThumbnail(path: String) {
        val filesDir = context.filesDir
        viewLifecycleOwner.lifecycleScope.launch {
            val image = withContext(Dispatchers.IO) { CharacterImageLoader.decodeThumbnail(path, filesDir, ENTRY_IMAGE_PX) }
                ?: return@launch
            iconTint = null
            iconSize = (56 * resources.displayMetrics.density).toInt()
            icon = image.toDrawable(resources)
        }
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
                if (canCompare) add(R.string.temporal_compare_around to {
                    openComparison(Time.Occurrence(basis.code, Phase.BEFORE), Time.Occurrence(basis.code, Phase.AFTER))
                })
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
                val owner = entry.timeOwner?.takeIf { it.eventId != null }
                if (owner != null) {
                    MaterialAlertDialogBuilder(requireContext()).setTitle(R.string.temporal_record_correct_date)
                        .setMessage(getString(R.string.temporal_event_owns_date, owner.description.orEmpty().take(120)))
                        .setPositiveButton(R.string.confirm, null).show()
                } else if (!manager.isStateSaved && manager.findFragmentByTag(TemporalBasisEditDialog.TAG) == null) {
                    val editor = if (basis.kind == TemporalBasisKind.OCCURRENCE) {
                        TemporalBasisEditDialog.newInstance(characterId, basis, boundaryLabel(basis, Phase.AT, entry.calendar?.name))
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

    private fun openComparison(left: Time, right: Time) {
        val manager = childFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(TemporalCompareDialog.TAG) == null) {
            TemporalCompareDialog.newInstance(characterId, left, right).showNow(manager, TemporalCompareDialog.TAG)
        }
    }

    /** Starts at the shown item's latest change. Without a change, the first and last recorded dates are the widest view. */
    private fun defaultComparison(): Pair<Time, Time>? {
        val own = currentField()?.entries.orEmpty().filterNot { it.record.withdrawn }
        val all = fields.flatMap { it.entries }.filterNot { it.record.withdrawn }
        val change = (own + all).firstOrNull { it.basis.kind == TemporalBasisKind.OCCURRENCE }?.basis
        if (change != null) return Time.Occurrence(change.code, Phase.BEFORE) to Time.Occurrence(change.code, Phase.AFTER)
        val dates = all.map { it.basis }.distinctBy { it.code }
            .sortedWith(compareBy({ it.year }, { it.month ?: 0 }, { it.day ?: 0 }))
            .map { Time.PeriodEnd(requireNotNull(it.calendarCode), Date(requireNotNull(it.year), it.month, it.day)) }
        return if (dates.isEmpty()) null else dates.first() to dates.last()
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
        binding.historyImage.isVisible = false
        val selection = query ?: return
        val field = currentField()?.takeIf { it.canResolve } ?: return
        val subject = field.subject ?: return
        binding.historyResult.isVisible = true
        binding.historyResult.setText(R.string.temporal_history_loading)
        queryJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val target = Target(characterId, subject)
                binding.historyResult.text = when (selection) {
                    is Query.Fixed -> {
                        val read = repository.resolveHistory(target, selection.time)
                        observationSource = read.observation
                        showImage(read)
                        describeRead(selection.time, read)
                    }
                    Query.WorkYear -> {
                        val read = repository.readWorkYear(target)
                        if (read == null) getString(R.string.temporal_history_work_year_unavailable)
                        else buildString {
                            observationSource = read.history.observation
                            showImage(read.history)
                            val profileValue = read.profileValue?.let {
                                getString(R.string.temporal_history_work_year_profile, requireContext().temporalValueLabel(Value.Text(it), subject.aspect))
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

    /** Only a determined image is shown. An uncertain boundary keeps its candidates in the text below. */
    private fun showImage(read: HistoryRead) {
        val value = (read.result as? TemporalFieldResolver.Result.Determined)?.value as? Value.Text
        val path = value?.raw?.takeIf { read.observation.subject.aspect == TemporalAspect.IMAGE }
        binding.historyImage.isVisible = path != null
        if (path == null) return
        binding.historyImage.contentDescription = requireContext().temporalImageLabel(path)
        binding.historyImage.loadCharacterThumbnail(path, viewLifecycleOwner.lifecycleScope, RESULT_IMAGE_PX) { _binding != null }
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
        appendLine(requireContext().temporalResultLabel(read.result, read.observation.subject.aspect))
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
        val id = field.subject?.id
        if (id != null) selected.getString(SUBJECT) == id
        else !selected.containsKey(SUBJECT) && selected.getString(FIELD_KEY) == field.keyAtCreation &&
            selected.getString(FIELD_UNIVERSE) == field.universeCodeAtCreation
    }

    private fun HistoryField.selection() = subject?.let { bundleOf(SUBJECT to it.id) }
        ?: bundleOf(FIELD_KEY to keyAtCreation, FIELD_UNIVERSE to universeCodeAtCreation)

    private fun fieldLabel(field: HistoryField): String =
        field.subject?.let { requireContext().temporalSubjectLabel(it) } ?: field.keyAtCreation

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
            requireContext().temporalValueLabel(entry.value, record.aspect))
        return buildList {
            add(label)
            if (record.note.isNotBlank()) add(record.note)
            entry.timeOwner?.let { owner ->
                add(owner.description?.let { getString(R.string.temporal_event_occurs_current, it.take(120)) }
                    ?: getString(R.string.temporal_reference_event_missing))
            }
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
        outState.putBundle(QUERY, if (query == Query.WorkYear) bundleOf(WORK_YEAR to true)
            else (query as? Query.Fixed)?.time?.toBundle())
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
        private const val SUBJECT = "subject"
        private const val RESULT_IMAGE_PX = 512
        private const val ENTRY_IMAGE_PX = 128
        private const val FIELD_KEY = "fieldKey"
        private const val FIELD_UNIVERSE = "fieldUniverse"
        private const val CALENDAR = "calendar"
        private const val QUERY = "query"
        private const val WORK_YEAR = "workYear"
        private const val CAN_COMPARE = "canCompare"
        private const val PAGE_SIZE = "pageSize"
        private const val ENTRY_PAGE_SIZE = 20

        fun newInstance(characterId: Long, recordCode: String? = null, canAuthor: Boolean = true) = TemporalHistorySheet().apply {
            arguments = bundleOf(CHARACTER to characterId, FOCUS_RECORD to recordCode, CAN_AUTHOR to canAuthor)
        }

        /** Opens one judgement and its evidence over the comparison that asked for it, so it does not offer another comparison. */
        fun evidence(characterId: Long, subject: TemporalSubject, time: Time) = TemporalHistorySheet().apply {
            arguments = bundleOf(CHARACTER to characterId, SUBJECT to subject.id, QUERY to time.toBundle(),
                CAN_AUTHOR to false, CAN_COMPARE to false)
        }
    }
}
