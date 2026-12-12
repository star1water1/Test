package com.novelcharacter.app.ui.timeline

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.view.updatePaddingRelative
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.EventDetails
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.databinding.BottomSheetEventDetailBinding
import com.novelcharacter.app.databinding.ItemTimelineTemporalRecordBinding
import com.novelcharacter.app.ui.character.CharacterDetailFragment
import com.novelcharacter.app.ui.character.TemporalChangeFragment
import com.novelcharacter.app.ui.character.TemporalCompareDialog
import com.novelcharacter.app.ui.character.TemporalEvidenceDialog
import com.novelcharacter.app.ui.character.TemporalHistorySheet
import com.novelcharacter.app.ui.character.temporalDateLabel
import com.novelcharacter.app.ui.common.showSearchableChoice
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.launch

/**
 * 사건 하나를 읽는 화면(설계 4.4) — 설명, 관련 인물, 이 사건에서 일어난 기록, 참고하는 기록, 전후 비교의 차례다.
 *
 * 띄우는 화면은 [EventEditDialogFragment.Host]여야 하고, 다른 화면으로 떠날 수 있으면 [TemporalHistorySheet.AUTHOR]와
 * [OPEN_ORIGINAL]을 받는다. 떠났다가 돌아오면 이 화면이 다시 보인다.
 */
internal class EventDetailSheet : BottomSheetDialogFragment() {
    private val eventId get() = requireArguments().getLong(EVENT)
    private val canLeave get() = requireArguments().getBoolean(CAN_LEAVE)
    private val scope by lazy {
        fun id(key: String) = requireArguments().getLong(key).takeIf { requireArguments().containsKey(key) }
        EventDetails.Scope(id(NOVEL), id(CHARACTER))
    }
    private var binding: BottomSheetEventDetailBinding? = null
    private var shown: EventDetails? = null
    private var othersShown = false
    private var pages = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        othersShown = savedInstanceState?.getBoolean(OTHERS) ?: false
        pages = savedInstanceState?.getInt(PAGES) ?: 1
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        BottomSheetEventDetailBinding.inflate(inflater, container, false).also { binding = it }.root

    override fun onStart() {
        super.onStart()
        (dialog as? BottomSheetDialog)?.behavior?.state = BottomSheetBehavior.STATE_EXPANDED
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val form = checkNotNull(binding)
        form.closeEvent.setOnClickListener { dismiss() }
        form.editEvent.setOnClickListener {
            val event = shown?.event ?: return@setOnClickListener
            val manager = parentFragmentManager
            if (!manager.isStateSaved && manager.findFragmentByTag(EventEditDialogFragment.TAG) == null) {
                EventEditDialogFragment.show(manager, event)
            }
        }
        form.recordEventChange.setOnClickListener {
            shown?.let { recordChangeAt(it.event, scope.characterId, parentFragmentManager) }
        }
        form.compareAroundEvent.setOnClickListener {
            val details = shown ?: return@setOnClickListener
            val basis = details.basisCode ?: return@setOnClickListener
            choosePerson(recorded(details) + details.people.map { it.id to it.name }) {
                open(TemporalCompareDialog.TAG) {
                    TemporalCompareDialog.newInstance(it, Time.Occurrence(basis, Phase.BEFORE), Time.Occurrence(basis, Phase.AFTER))
                }
            }
        }
        form.openEventEvidence.setOnClickListener {
            val details = shown ?: return@setOnClickListener
            choosePerson(recorded(details)) {
                open(TemporalEvidenceDialog.TAG) { TemporalEvidenceDialog.newInstance(it, details.basisCode) }
            }
        }
        val db = (requireContext().applicationContext as NovelCharacterApp).database
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                EventDetails.observe(db, eventId, scope).catch { error ->
                    Log.w(TAG, "Reading an event", error)
                    binding?.run {
                        eventStatus.setText(R.string.event_detail_error)
                        eventStatus.isVisible = true
                        eventContent.isVisible = false
                    }
                }.collect { details ->
                    if (details != null) {
                        shown = details
                        render(details)
                    } else {
                        Toast.makeText(requireContext(), R.string.event_detail_gone, Toast.LENGTH_LONG).show()
                        dismiss()
                    }
                }
            }
        }
    }

    private fun render(details: EventDetails) {
        val form = binding ?: return
        val event = details.event
        form.eventStatus.isVisible = false
        form.eventContent.isVisible = true
        val date = requireContext().temporalDateLabel(event.year, event.month, event.day)
        form.eventDate.text = if (event.calendarType.isBlank()) date
            else getString(R.string.temporal_history_with_calendar, event.calendarType, date)
        form.eventText.text = event.description
        form.eventNovels.text = details.novels.joinToString(", ")
        form.eventNovels.isVisible = details.novels.isNotEmpty()
        form.eventFields.text = details.fields.joinToString("\n") { getString(R.string.card_field_line_format, it.label, it.value) }
        form.eventFields.isVisible = details.fields.isNotEmpty()
        form.recordEventChange.isVisible = canLeave
        form.eventPeople.text = details.people.joinToString("\n") { personLabel(event, it) }
            .ifEmpty { getString(R.string.event_detail_people_empty) }

        val sections = EventDetailSections.of(details, scope)
        renderSection(form.eventRecords, sections.occurring)
        form.eventRecordsEmpty.isVisible = sections.occurring.shown.isEmpty()
        form.eventRecordsEmpty.setText(
            if (sections.occurring.isEmpty) R.string.event_detail_records_empty else R.string.event_detail_records_others_only)
        form.eventCitationsSection.isVisible = !sections.citing.isEmpty
        renderSection(form.eventCitations, sections.citing)

        val comparable = details.basisCode != null && (details.people.isNotEmpty() || recorded(details).isNotEmpty())
        form.compareAroundEvent.isVisible = comparable
        form.compareUnavailable.isVisible = !comparable
        form.openEventEvidence.isVisible = recorded(details).isNotEmpty()
    }

    private fun personLabel(event: TimelineEvent, person: EventDetails.Person): String {
        val subject = when (event.eventType) {
            TimelineEvent.TYPE_BIRTH -> R.string.event_subject_birth
            TimelineEvent.TYPE_DEATH -> R.string.event_subject_death
            else -> return person.name
        }
        return when (person.isSubject) {
            true -> getString(R.string.event_detail_person, person.name, getString(subject))
            false -> person.name
            null -> getString(R.string.event_subject_undecided, person.name)
        }
    }

    private fun renderSection(list: LinearLayout, section: EventDetailSections.Section) {
        list.removeAllViews()
        fun row(bind: (TimelineRecordAdapter.Holder) -> Unit): View {
            val row = ItemTimelineTemporalRecordBinding.inflate(layoutInflater, list, true)
            bind(TimelineRecordAdapter.Holder(row, viewLifecycleOwner.lifecycleScope, ::openMark))
            row.root.updatePaddingRelative(start = 0, end = 0)
            return row.root
        }
        fun toggle(text: String, change: () -> Unit) {
            row { holder ->
                holder.bindMore(text, nested = false) {
                    change()
                    shown?.let(::render)
                }
            }
        }
        fun rows(marks: List<TimelineMark>) {
            for (mark in marks.take(pages * PAGE)) {
                val view = row { holder ->
                    holder.bind(when (mark) {
                        is TimelineMark.Record -> TimelineRecordAdapter.Row.Record(mark.entry, mark.entry.source.calendar?.name)
                        is TimelineMark.Fact -> TimelineRecordAdapter.Row.Fact(mark.fact)
                    })
                }
                // 원본의 편집 창은 캐릭터 상세에 있다. 저장하지 않은 내용을 든 화면에서는 떠날 수 없다.
                if (mark is TimelineMark.Fact && !canLeave) {
                    view.setOnClickListener(null)
                    view.isClickable = false
                    view.isFocusable = false
                }
            }
            val rest = marks.size - pages * PAGE
            if (rest > 0) toggle(getString(R.string.timeline_records_more, rest)) { pages++ }
        }
        rows(section.shown)
        if (section.others.isEmpty()) return
        val label = if (othersShown) R.string.event_detail_others_hide else R.string.event_detail_others_show
        toggle(getString(label, section.others.size)) { othersShown = !othersShown }
        if (othersShown) rows(section.others)
    }

    /** 이 사건에서 일어난 시점 기록의 주인. */
    private fun recorded(details: EventDetails): List<Pair<Long, String>> = details.records.filter { it.ownerEventId == eventId }
        .mapNotNull { entry -> entry.source.record.characterId?.let { it to entry.characterName } }.distinct()

    private fun choosePerson(people: List<Pair<Long, String>>, then: (Long) -> Unit) {
        val choices = people.distinctBy { it.first }
        val only = choices.singleOrNull() ?: choices.firstOrNull { it.first == scope.characterId }
        if (only != null) return then(only.first)
        requireContext().showSearchableChoice(getString(R.string.event_detail_who), choices.map { it.second }) { then(choices[it].first) }
    }

    private fun openMark(mark: TimelineMark) {
        when (mark) {
            is TimelineMark.Fact -> parentFragmentManager.setFragmentResult(OPEN_ORIGINAL, CharacterDetailFragment.openOriginal(mark.fact))
            is TimelineMark.Record -> {
                val record = mark.entry.source.record
                val characterId = record.characterId ?: return
                open(TemporalHistorySheet.TAG) { TemporalHistorySheet.newInstance(characterId, record.code, canLeave) }
            }
        }
    }

    /** 띄운 화면에 얹는다 — 거기서 변화 작성으로 가는 요청을 받는다. */
    private fun open(tag: String, dialog: () -> DialogFragment) {
        val manager = parentFragmentManager
        if (!manager.isStateSaved && manager.findFragmentByTag(tag) == null) dialog().showNow(manager, tag)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(OTHERS, othersShown)
        outState.putInt(PAGES, pages)
    }

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "EventDetailSheet"
        /** 생애·관계 원본의 편집 창을 열어 달라는 요청. 내용은 [CharacterDetailFragment.openOriginal]의 인자다. */
        const val OPEN_ORIGINAL = "eventDetailOpenOriginal"
        private const val EVENT = "event"
        private const val NOVEL = "novel"
        private const val CHARACTER = "character"
        private const val CAN_LEAVE = "canLeave"
        private const val OTHERS = "others"
        private const val PAGES = "pages"
        private const val PAGE = 20

        /** @param canLeave 띄운 화면이 다른 화면으로 떠날 수 있는가. 저장하지 않은 내용을 든 화면은 아니다. */
        fun show(manager: FragmentManager, eventId: Long, scope: EventDetails.Scope, canLeave: Boolean) {
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            EventDetailSheet().apply {
                arguments = bundleOf(EVENT to eventId, CAN_LEAVE to canLeave).apply {
                    scope.novelId?.let { putLong(NOVEL, it) }
                    scope.characterId?.let { putLong(CHARACTER, it) }
                }
            }.showNow(manager, TAG)
        }
    }
}

/**
 * 사건에서 바로 변화를 적으러 간다. 날짜는 사건이 정하므로 누구의 변화인지만 묻는다.
 *
 * @param preferred 보고 있던 인물. 이 사건에 변화를 적을 수 있으면 묻지 않는다.
 * @param manager [TemporalHistorySheet.AUTHOR]를 듣는 화면의 것.
 */
internal fun Fragment.recordChangeAt(event: TimelineEvent, preferred: Long?, manager: FragmentManager) {
    val records = TemporalRecordRepository((requireContext().applicationContext as NovelCharacterApp).database)
    viewLifecycleOwner.lifecycleScope.launch {
        val people = records.charactersFor(event)
        if (!isAdded || view == null) return@launch
        fun open(characterId: Long) =
            manager.setFragmentResult(TemporalHistorySheet.AUTHOR, TemporalChangeFragment.atEvent(characterId, event.id))
        when {
            people.isEmpty() -> Toast.makeText(requireContext(), R.string.timeline_record_change_nobody, Toast.LENGTH_LONG).show()
            people.any { it.character.id == preferred } -> open(checkNotNull(preferred))
            else -> requireContext().showSearchableChoice(getString(R.string.timeline_record_change_who), people.map {
                val name = listOfNotNull(it.character.name, it.novelTitle).joinToString(" · ")
                if (it.related) getString(R.string.timeline_record_change_related, name) else name
            }) { index -> open(people[index].character.id) }
        }
    }
}
