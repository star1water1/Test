package com.novelcharacter.app.ui.character

import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.EventFieldValueMerge
import com.novelcharacter.app.databinding.SectionCharacterEventsBinding
import com.novelcharacter.app.ui.adapter.TimelineAdapter
import com.novelcharacter.app.ui.timeline.EventEditDialogFragment
import com.novelcharacter.app.util.DetailListSort
import kotlinx.coroutines.launch

/**
 * 캐릭터의 **관련 사건** 카드 — 캐릭터 상세와 캐릭터 편집이 함께 쓴다.
 *
 * 종전에는 이 카드가 상세 화면에만 있었고, 편집 화면에는 사건을 *추가*하는 버튼 하나만
 * 있었다 — 고치거나 연결을 풀려면 편집을 나가 상세로 가야 했다(사용자 요청 2026.12.01:
 * 캐릭터에 대한 편집이 두 곳에 나뉘어 불편하다). 같은 카드·같은 동작을 두 화면이 쓰도록
 * 상세의 코드를 그대로 옮겨 왔다(R-46 — 복붙하면 한쪽만 낡는다).
 *
 * 사건 편집 창([EventEditDialogFragment])은 부모 조각을 Host로 찾으므로 [fragment]는 그
 * 인터페이스를 구현해야 하고, 구현은 [dataProvider] 하나를 돌려주면 된다.
 *
 * @param canAuthorRecords 참고 기록에서 변화 작성 화면으로 떠날 수 있는가 — 저장 안 한 폼을 든 편집 화면은 아니다
 * @param novelIdForNewEvent 새 사건 창에 미리 골라 둘 작품 — 상세는 저장된 작품, 편집은 폼에서 고른 작품
 */
class CharacterEventsSection(
    private val fragment: Fragment,
    private val section: SectionCharacterEventsBinding,
    private val viewModel: CharacterViewModel,
    private val characterId: Long,
    private val novelIdForNewEvent: () -> Long?,
    private val canAuthorRecords: Boolean
) {
    /** 관련 사건의 보기 정렬(B-85)과 그 원본. 정렬만 바꿀 때 DB를 다시 읽지 않기 위해 들고 있는다. */
    private var sortMode = DetailListSort.EventMode.CHRONO
    private var currentEvents: List<TimelineEvent> = emptyList()
    private var participatingEventIds: Set<Long> = emptySet()
    private lateinit var adapter: TimelineAdapter

    fun setupAndObserve() {
        adapter = TimelineAdapter(
            onClick = { event -> showEventEditDialog(event) },
            onLongClick = { event -> showEventActions(event) },
            coroutineScope = fragment.viewLifecycleOwner.lifecycleScope,
            loadCharactersForEvent = { eventId -> viewModel.getCharactersForEvent(eventId) }
        )
        section.eventsRecyclerView.layoutManager = LinearLayoutManager(fragment.requireContext())
        section.eventsRecyclerView.adapter = adapter

        viewModel.getEventsForCharacter(characterId).observe(fragment.viewLifecycleOwner) { events ->
            currentEvents = events
            render()
        }
        viewModel.observeCharacterEventRoles(characterId).observe(fragment.viewLifecycleOwner) { roles ->
            participatingEventIds = roles.filterNot { it.fromRecord }.mapTo(hashSetOf()) { it.eventId }
            adapter.recordReferenceEventIds = roles.filter { it.fromRecord }.mapTo(hashSetOf()) { it.eventId }
        }

        viewModel.eventReferenceCounts.observe(fragment.viewLifecycleOwner) { adapter.recordReferenceCounts = it }

        section.btnAddEvent.setOnClickListener {
            EventEditDialogFragment.show(
                fragment.childFragmentManager,
                preSelectedCharacterIds = setOf(characterId),
                preSelectedNovelIds = listOfNotNull(novelIdForNewEvent())
            )
        }

        // 보기 정렬(B-85) — 사건에는 저장 순서가 없어 순서 편집과 충돌하지 않는다.
        sortMode = CharacterDetailSortPrefs.eventMode(fragment.requireContext())
        updateSortButton()
        section.btnSortEvents.setOnClickListener { anchor ->
            val modes = DetailListSort.EventMode.values()
            PopupMenu(fragment.requireContext(), anchor).apply {
                modes.forEachIndexed { i, m -> menu.add(0, i, i, sortLabelRes(m)) }
                setOnMenuItemClickListener { item ->
                    sortMode = modes[item.itemId]
                    CharacterDetailSortPrefs.setEventMode(fragment.requireContext(), sortMode)
                    updateSortButton()
                    render()
                    true
                }
                show()
            }
        }
    }

    /** 보이는 순서만 만든다 — 정렬을 바꿔도 DB를 다시 읽지 않는다(원칙 04). */
    private fun render() {
        adapter.submitEventList(currentEvents.sortedWith(DetailListSort.events(sortMode)))
    }

    private fun updateSortButton() {
        section.btnSortEvents.setText(sortLabelRes(sortMode))
    }

    private fun sortLabelRes(mode: DetailListSort.EventMode): Int = when (mode) {
        DetailListSort.EventMode.CHRONO -> R.string.sort_year_asc
        DetailListSort.EventMode.CHRONO_DESC -> R.string.sort_year_desc
        DetailListSort.EventMode.RECENT_ADDED -> R.string.sort_recent_added
    }

    private fun showEventEditDialog(event: TimelineEvent) {
        EventEditDialogFragment.show(fragment.childFragmentManager, event)
    }

    /**
     * 사건 롱프레스 동작 — 편집 / 이 캐릭터에서 연결 해제 / 삭제.
     *
     * '연결 해제'를 '삭제'와 따로 두는 이유는 사건이 여러 캐릭터의 공유물이기 때문이다 —
     * 여기서 지우면 다른 캐릭터의 연표에서도 사라지므로, 그 사실을 확인 창으로 먼저 말한다.
     */
    private fun showEventActions(event: TimelineEvent) {
        val references = adapter.recordReferenceCounts[event.id] ?: 0
        val actions = buildList<Pair<String, () -> Unit>> {
            add(fragment.getString(R.string.edit) to { showEventEditDialog(event) })
            if (references > 0) add(fragment.getString(R.string.temporal_reference_records_open, references) to {
                fragment.openEventReferenceRecords(event, canAuthorRecords)
            })
            if (event.id in participatingEventIds) add(fragment.getString(R.string.event_unlink_from_character) to {
                viewModel.unlinkEventFromCharacter(event.id, characterId)
            })
            add(fragment.getString(R.string.delete) to { confirmDeleteEvent(event) })
        }
        val title = "${fragment.getString(R.string.event_year_format, event.year)} — ${event.description.take(50)}"
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(title)
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            .show()
    }

    private fun confirmDeleteEvent(event: TimelineEvent) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            // 이 사건에 몇 명이 걸려 있는지 먼저 센다 — "나만의 사건"인지 "공유 사건"인지에 따라
            // 삭제의 파급이 다르고, 그 차이를 모르면 동의라고 할 수 없다.
            val others = try {
                viewModel.getCharacterIdsForEvent(event.id).count { it != characterId }
            } catch (_: Exception) {
                0
            }
            if (!fragment.isAdded) return@launch
            val message = if (others > 0) {
                fragment.getString(R.string.event_delete_shared_confirm, event.description, others)
            } else {
                fragment.getString(R.string.event_delete_confirm, event.description)
            }
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.delete)
                .setMessage(message)
                .setPositiveButton(R.string.delete) { _, _ -> viewModel.deleteEvent(event) }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    companion object {
        /**
         * 사건 편집 창의 재료 — 캐릭터 상세와 편집이 **글자 그대로 같은 것**을 두 벌 들고 있었다.
         * 한 자리로 모은다(한쪽에만 새 갈래가 붙으면 두 화면의 사건 창이 갈린다).
         */
        fun dataProvider(viewModel: CharacterViewModel): EventEditDialogFragment.DataProvider =
            object : EventEditDialogFragment.DataProvider {
                override suspend fun getAllNovelsList() = viewModel.getAllNovelsList()
                override suspend fun getAllCharactersList() = viewModel.getAllCharactersList()
                override suspend fun getCharacterIdsForEvent(eventId: Long) = viewModel.getCharacterIdsForEvent(eventId)
                override suspend fun getNovelIdsForEvent(eventId: Long) = viewModel.getNovelIdsForEvent(eventId)
                override suspend fun getEventFieldsForUniverse(universeId: Long?) = viewModel.getEventFieldsForUniverse(universeId)
                override suspend fun getEventFieldValuesForEvent(eventId: Long) = viewModel.getEventFieldValuesForEvent(eventId)
                override suspend fun insertEventField(field: FieldDefinition) = viewModel.insertEventField(field)
                override fun insertEvent(event: TimelineEvent, characterIds: List<Long>, novelIds: List<Long>, fieldSubmission: EventFieldValueMerge.Submission) {
                    viewModel.insertEvent(event, characterIds, novelIds, fieldSubmission)
                }
                override fun updateEvent(event: TimelineEvent, characterIds: List<Long>, novelIds: List<Long>, fieldSubmission: EventFieldValueMerge.Submission) {
                    viewModel.updateEvent(event, characterIds, novelIds, fieldSubmission)
                }
                override suspend fun getEventsInScope(novelIds: List<Long>, universeId: Long?): List<TimelineEvent> = when {
                    novelIds.isNotEmpty() ->
                        novelIds.flatMap { viewModel.getEventsByNovelList(it) }.distinctBy { it.id }
                    universeId != null -> viewModel.getEventsByUniverseList(universeId)
                    else -> viewModel.getAllEventsList()
                }
                override fun updateEventAndShiftOthers(
                    event: TimelineEvent, characterIds: List<Long>, novelIds: List<Long>,
                    shiftDirection: EventEditDialogFragment.ShiftDirection,
                    delta: Int, originalNovelIds: List<Long>, originalUniverseId: Long?,
                    fieldSubmission: EventFieldValueMerge.Submission
                ) {
                    viewModel.updateEventAndShiftOthers(event, characterIds, novelIds, shiftDirection, delta, originalNovelIds, originalUniverseId, fieldSubmission)
                }
            }
    }
}
