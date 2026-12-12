package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineEntry
import com.novelcharacter.app.util.CardFieldSummary
import com.novelcharacter.app.util.SqlInChunks
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * 사건 하나를 읽는 데 필요한 것 한 벌(설계 4.4의 사건 상세). 읽기만 한다.
 *
 * @property basisCode 이 사건의 때에 일어난 기록이 쓰는 시간 기준. 없으면 사건의 직전과 직후를 나눌 수 없다.
 * @property records 이 사건에서 일어났거나 이 사건을 참고하는 시점 기록. 누구의 것인지 가리지 않는다.
 * @property facts 위와 같은 생애·관계의 원본.
 * @property inScope [facts] 중 보고 있던 범위에 드는 것의 [TimelineFact.origin].
 */
internal data class EventDetails(
    val event: TimelineEvent, val novels: List<String>, val fields: List<CardFieldSummary.Line>, val people: List<Person>,
    val basisCode: String?, val records: List<TimelineEntry>, val facts: List<TimelineFact>, val inScope: Set<String>
) {
    /** 사건에 연결한 인물. [isSubject]는 탄생·사망의 당사자인지이며 null은 미확인이다. */
    data class Person(val id: Long, val name: String, val isSubject: Boolean?)

    /** 사건을 열 때 보고 있던 작품과 인물. */
    data class Scope(val novelId: Long? = null, val characterId: Long? = null) {
        fun holds(entry: TimelineEntry) = (novelId == null || novelId == entry.novelId) &&
            (characterId == null || characterId == entry.source.record.characterId)
    }

    companion object {
        private val KINDS = setOf(TimelineFact.Kind.LIFE, TimelineFact.Kind.RELATIONSHIP)

        /** 사건이 없으면 null을 낸다. */
        fun observe(db: AppDatabase, eventId: Long, scope: Scope): Flow<EventDetails?> = combine(
            db.invalidationTracker.createFlow(
                "timeline_events", "timeline_character_cross_ref", "timeline_event_novel_cross_ref", "event_field_values",
                "field_definitions", "characters", "novels", "temporal_attribute_records", "temporal_bases", "temporal_calendars",
                "temporal_event_references", "temporal_event_bases"
            ).map { read(db, eventId) },
            db.timelineFactDao().observeFacts(TimelineFactFilter(KINDS, null, null)),
            db.timelineFactDao().observeFacts(TimelineFactFilter(KINDS, scope.novelId, scope.characterId))
        ) { read, all, scoped ->
            // 범위에 드는 원본은 범위 안의 인물에서 열어야 하므로 그쪽에서 읽은 것을 쓴다.
            val mine = scoped.filter { it.concerns(eventId) }.associateBy { it.origin }
            read?.copy(facts = all.filter { it.concerns(eventId) }.map { mine[it.origin] ?: it }, inScope = mine.keys)
        }.distinctUntilChanged()

        private fun TimelineFact.concerns(eventId: Long) = ownerEventId == eventId || citedEventId == eventId

        private suspend fun read(db: AppDatabase, eventId: Long): EventDetails? = db.withTransaction {
            val event = db.timelineDao().getEventById(eventId) ?: return@withTransaction null
            val novelIds = db.timelineDao().getNovelIdsForEvent(eventId).toSet()
            val links = db.timelineDao().getCrossRefsByEventIds(listOf(eventId)).associateBy { it.characterId }
            val values = db.eventFieldValueDao().getValuesByEventList(eventId).map { it.fieldDefinitionId to it.value }
            val fields = if (values.isEmpty()) null else CardFieldSummary.build(
                db.fieldDefinitionDao().getAllFieldsList(FieldDefinition.ENTITY_EVENT), mapOf(eventId to values), listOf(eventId),
                limit = Int.MAX_VALUE, onlyOnCard = false)[eventId]
            EventDetails(
                event, db.novelDao().getAllNovelsList().filter { it.id in novelIds }.map { it.title }, fields?.lines.orEmpty(),
                SqlInChunks.flat(links.keys, query = db.characterDao()::getCharactersByIds)
                    .map { Person(it.id, it.name, links.getValue(it.id).isSubject) }
                    .sortedWith(compareByDescending<Person> { it.isSubject == true }.thenBy { it.name }),
                db.temporalRecordDao().eventBasisOf(eventId)?.basisCode,
                TemporalRecordRepository(db).recordsReferencing(eventId), emptyList(), emptySet()
            )
        }
    }
}
