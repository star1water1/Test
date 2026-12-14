package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.LifeInfoEdit
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.util.LifeEventDates
import com.novelcharacter.app.util.SemanticFieldSyncHelper
import com.novelcharacter.app.util.SingletonStateChanges
import com.novelcharacter.app.util.SqlInChunks

/**
 * 사건의 저장·연쇄 이동·삭제. 연표와 캐릭터 화면이 함께 쓴다.
 *
 * 사건과 당사자의 출생·사망 날짜는 한 트랜잭션에서 함께 바뀌거나 함께 그대로다. 캐릭터 정보는
 * - 당사자([EventParticipant.isSubject])로 정한 인물에게만 쓰고,
 * - 사건 날짜와 다르게 고쳐 둔 값은 사용자가 맞추기로 고른 때([Draft.adoptDates])에만 덮고,
 * - 사용자가 고른 인물([delete]의 retract)이 아니면 지우지 않는다.
 *
 * '이 사건 때 발생'으로 적은 시점 기록도 같은 트랜잭션에서 사건 날짜를 따른다([TemporalEventTimes]).
 */
class TimelineEventWriter(
    private val db: AppDatabase,
    characterRepository: CharacterRepository,
    private val universeRepository: UniverseRepository,
    novelRepository: NovelRepository
) {
    data class Draft(
        val event: TimelineEvent,
        val participants: List<EventParticipant>,
        val novelIds: List<Long> = emptyList(),
        val fieldSubmission: EventFieldValueMerge.Submission? = null,
        /** 기록된 날짜가 사건과 달라도 사건 날짜로 맞추기로 한 인물. */
        val adoptDates: Set<Long> = emptySet(),
        /** 날짜와 파생 값을 이미 새 날짜로 적은 인물 — 이 저장이 다시 쓰지 않는다. */
        val settled: Set<Long> = emptySet()
    )

    /** 같은 범위의 다른 사건을 함께 옮긴다. 범위는 편집 전 사건의 작품, 없으면 세계관이다. */
    data class Shift(val later: Boolean, val delta: Int, val novelIds: List<Long>, val universeId: Long?)

    data class Saved(
        val eventId: Long,
        val preservedFieldValues: Int,
        /** 사건과 다른 날짜가 적혀 있어 그대로 둔 인물. */
        val keptDates: Int,
        /** 더는 당사자가 아니지만 출생·사망 정보가 남아 있는 인물. */
        val leftInfo: Int,
        /** 사건 날짜를 따라 옮긴 시점 기록. */
        val movedRecords: Int = 0
    )

    /** 사건 날짜와 어긋나는 기록 — 저장 전에 무엇을 덮을지 묻는 재료. */
    data class DateConflict(val characterId: Long, val characterName: String, val recorded: CharacterStateChange)

    /** 사건 삭제 때 함께 지울 수 있는 정보. */
    data class LifeInfo(val characterId: Long, val characterName: String, val recorded: CharacterStateChange)

    private data class Follow(val characterId: Long, val key: String, val before: TimelineEvent?, val now: TimelineEvent)

    private val timeline = db.timelineDao()
    private val changes = db.characterStateChangeDao()
    private val times = TemporalEventTimes(db)

    // 이 클래스만 쓰는 인스턴스다. 화면과 나눠 쓰면 잠금을 쥔 화면은 이 트랜잭션을, 이 트랜잭션은
    // 그 잠금을 기다려 둘 다 멈춘다.
    private val semantic = SemanticFieldSyncHelper(characterRepository, universeRepository, novelRepository)

    suspend fun participants(eventId: Long): List<EventParticipant> =
        timeline.getCrossRefsByEventIds(listOf(eventId)).map { EventParticipant(it.characterId, it.isSubject) }

    suspend fun dateConflicts(draft: Draft): List<DateConflict> = db.withTransaction {
        val (before, refs) = stored(draft.event.id)
        val follows = followsOf(before, refs, draft)
        val recorded = recordedDates(follows.map { it.characterId })
        val diverged = follows.filter { follow ->
            recorded[follow.characterId]?.get(follow.key)?.let { !mayFollow(it, follow) } ?: false
        }
        val names = names(diverged.map { it.characterId })
        diverged.map { DateConflict(it.characterId, names[it.characterId].orEmpty(), recorded.getValue(it.characterId).getValue(it.key)) }
    }

    suspend fun save(draft: Draft, shift: Shift? = null): Saved = db.withTransaction {
        write(draft, shift).copy(movedRecords = times.follow())
    }

    /**
     * 여러 사건을 한 번에 저장한다. 앞뒤 순서는 **모두 옮긴 뒤의 날짜로** 견준다 — 하나씩 옮기면 함께
     * 움직여 순서가 그대로인 사건들이 도중의 날짜 때문에 거부된다.
     */
    suspend fun saveTogether(drafts: List<Draft>): List<Saved> = db.withTransaction {
        val saved = drafts.map { write(it, null) }
        times.follow()
        saved
    }

    private suspend fun write(draft: Draft, shift: Shift?): Saved {
        val (before, refs) = stored(draft.event.id)
        val follows = followsOf(before, refs, draft).filterTo(mutableListOf()) { it.characterId !in draft.settled }
        val eventId = if (draft.event.id == 0L) timeline.insert(draft.event) else {
            timeline.update(draft.event)
            draft.event.id
        }
        val life = LifeEventDates.stateKeyOf(draft.event.eventType) != null
        timeline.replaceEventParticipants(eventId, draft.participants.map {
            TimelineCharacterCrossRef(eventId, it.characterId, it.isSubject.takeIf { life })
        })
        timeline.replaceEventNovels(eventId, draft.novelIds)
        val preserved = draft.fieldSubmission?.let {
            EventFieldValueMerge.saveWithinCover(db.eventFieldValueDao(), eventId, it)
        } ?: 0
        if (shift != null && before != null) follows += moveOthers(shifted(eventId, before.year, shift))
        val kept = applyDates(follows, draft.adoptDates)
        return Saved(eventId, preserved, kept, infoLeftBehind(before, refs, draft))
    }

    /**
     * 이 날짜로 옮기면 시점 기록에 적어 둔 앞뒤 순서와 어긋나는 사건. 비어 있지 않으면 [save]가 거부하므로
     * 편집 창은 저장하고 닫기 전에 묻는다.
     */
    suspend fun orderConflicts(draft: Draft, shift: Shift? = null): List<TimelineEvent> = db.withTransaction {
        val before = stored(draft.event.id).first ?: return@withTransaction emptyList()
        val others = shift?.let { shifted(before.id, before.year, it) }.orEmpty().map { it.second }
        times.blocked(others + draft.event)
    }

    /** 이 사건들이 함께 이 날짜로 옮겨질 때 앞뒤 순서와 어긋나는 사건. */
    suspend fun orderConflicts(moved: List<TimelineEvent>): List<TimelineEvent> = times.blocked(moved)

    /** '이 사건 때 발생'으로 적어 사건을 따라 움직이는 시점 기록의 수를 인물별로 센다. */
    suspend fun datedRecordsByCharacter(eventIds: Collection<Long>): Map<Long, Int> = times.liveRecordsByCharacter(eventIds)

    /** 사건을 지워도 그 날짜로 남는 시점 기록의 수. */
    suspend fun datedRecords(eventId: Long): Int = times.liveRecords(eventId)

    /** 사건을 지우면 함께 지울 수 있는 정보. 당사자로 정한 인물만 해당한다. */
    suspend fun lifeInfo(event: TimelineEvent): List<LifeInfo> = db.withTransaction {
        val key = LifeEventDates.stateKeyOf(event.eventType) ?: return@withTransaction emptyList()
        val subjects = timeline.getCrossRefsByEventIds(listOf(event.id)).filter { it.isSubject == true }.map { it.characterId }
        val recorded = recordedDates(subjects)
        val names = names(subjects)
        subjects.mapNotNull { id -> recorded[id]?.get(key)?.let { LifeInfo(id, names[id].orEmpty(), it) } }
    }

    /**
     * 사건을 휴지통에 담고 지운다. [retract]로 고른 인물만 출생·사망 정보를 함께 지우며, 그때 바뀐
     * 값 전부를 같은 휴지통 항목에 담아 복원하면 돌아오게 한다.
     */
    suspend fun delete(event: TimelineEvent, retract: Set<Long> = emptySet()) {
        val trash = TrashRepository(db)
        db.withTransaction {
            val key = LifeEventDates.stateKeyOf(event.eventType)
            val subjects = timeline.getCrossRefsByEventIds(listOf(event.id))
                .filter { it.isSubject == true }.mapTo(HashSet()) { it.characterId }
            val edits = if (key == null) emptyList() else retract.filter { it in subjects }.mapNotNull { id ->
                val before = lifeState(id)
                val universeId = universeOf(listOf(id))[id]
                if (key == CharacterStateChange.KEY_BIRTH) semantic.clearBirthInfo(id, universeId)
                else semantic.clearDeathInfo(id, universeId)
                LifeInfoEdit.between(id, before, lifeState(id))
            }
            trash.snapshotEvent(event, lifeInfoEdits = edits)
            timeline.delete(event)
        }
        trash.pruneIfNeeded()
    }

    private suspend fun lifeState(characterId: Long) = LifeInfoEdit.State(
        db.characterFieldValueDao().getValuesByCharacterList(characterId).associate { it.fieldDefinitionId to it.value },
        changes.getChangesByCharacterList(characterId).filter { it.fieldKey.startsWith("__") }.associateBy { it.fieldKey }
    )

    private suspend fun stored(eventId: Long): Pair<TimelineEvent?, Map<Long, Boolean?>> =
        if (eventId == 0L) null to emptyMap() else timeline.getEventById(eventId) to
            timeline.getCrossRefsByEventIds(listOf(eventId)).associate { it.characterId to it.isSubject }

    /** 이 저장으로 날짜를 새로 맞출 당사자. 날짜도 당사자도 그대로면 캐릭터 정보에 손대지 않는다. */
    private fun followsOf(before: TimelineEvent?, refs: Map<Long, Boolean?>, draft: Draft): List<Follow> {
        val key = LifeEventDates.stateKeyOf(draft.event.eventType) ?: return emptyList()
        return draft.participants.filter { it.isSubject == true }.mapNotNull { person ->
            val already = before != null && before.eventType == draft.event.eventType && refs[person.characterId] == true
            if (already && LifeEventDates.sameDate(before!!, draft.event)) null
            else Follow(person.characterId, key, before.takeIf { already }, draft.event)
        }
    }

    /** 기록이 사건을 따라 움직여도 되는가 — 사건의 옛 날짜(새 당사자면 새 날짜)와 어긋나지 않을 때만. */
    private fun mayFollow(recorded: CharacterStateChange, follow: Follow): Boolean =
        LifeEventDates.agrees(recorded, follow.before ?: follow.now) || LifeEventDates.agrees(recorded, follow.now)

    private suspend fun shifted(eventId: Long, oldYear: Int, shift: Shift): List<Pair<TimelineEvent, TimelineEvent>> {
        val scope = when {
            shift.novelIds.isNotEmpty() -> shift.novelIds.flatMap { timeline.getEventsByNovelList(it) }.distinctBy { it.id }
            shift.universeId != null -> timeline.getEventsByUniverseList(shift.universeId)
            else -> timeline.getAllEventsList()
        }
        return scope.filter { it.id != eventId && if (shift.later) it.year >= oldYear else it.year <= oldYear }
            .mapNotNull { event ->
                val year = event.year.toLong() + shift.delta
                if (year in Int.MIN_VALUE..Int.MAX_VALUE) event to event.copy(year = year.toInt()) else null
            }
    }

    private suspend fun moveOthers(moved: List<Pair<TimelineEvent, TimelineEvent>>): List<Follow> {
        if (moved.isEmpty()) return emptyList()
        timeline.updateAll(moved.map { it.second })
        val life = moved.filter { LifeEventDates.stateKeyOf(it.second.eventType) != null }.associateBy { it.second.id }
        return SqlInChunks.flat(life.keys) { timeline.getCrossRefsByEventIds(it) }.filter { it.isSubject == true }.map { ref ->
            val (old, now) = life.getValue(ref.eventId)
            Follow(ref.characterId, requireNotNull(LifeEventDates.stateKeyOf(now.eventType)), old, now)
        }
    }

    private suspend fun applyDates(follows: List<Follow>, adopt: Set<Long>): Int {
        if (follows.isEmpty()) return 0
        val people = follows.map { it.characterId }
        val recorded = recordedDates(people)
        val universes = universeOf(people)
        val fields = HashMap<Long?, List<FieldDefinition>>()
        var kept = 0
        for (follow in follows.distinctBy { it.characterId to it.key }) {
            val current = recorded[follow.characterId]?.get(follow.key)
            val next = when {
                // 이미 당사자인데 기록이 없으면 사용자가 지운 것이다. 사건을 옮겼다고 되살리지 않는다.
                current == null && follow.before != null -> continue
                current == null -> CharacterStateChange(
                    characterId = follow.characterId, year = follow.now.year, month = follow.now.month, day = follow.now.day,
                    fieldKey = follow.key, newValue = follow.now.year.toString()
                ).also { changes.insert(it) }
                follow.characterId !in adopt && !mayFollow(current, follow) -> { kept++; continue }
                else -> LifeEventDates.moved(current, follow.now).also { if (it != current) changes.update(it) }
            }
            val scope = universes[follow.characterId]
            val definitions = fields.getOrPut(scope) { universeRepository.getFieldsForCharacterScope(scope) }
            // 일이 근거를 잃었으면 프로필의 옛 생일도 함께 비운다. 남기면 다음 프로필 저장이 되돌린다.
            if (current?.day != null && next.day == null && follow.key == CharacterStateChange.KEY_BIRTH) {
                semantic.clearBirthDate(follow.characterId, definitions)
            }
            semantic.syncStateChangeToField(follow.characterId, definitions, next)
        }
        return kept
    }

    private suspend fun infoLeftBehind(before: TimelineEvent?, refs: Map<Long, Boolean?>, draft: Draft): Int {
        val key = before?.let { LifeEventDates.stateKeyOf(it.eventType) } ?: return 0
        val still = if (before.eventType != draft.event.eventType) emptySet() else
            draft.participants.filter { it.isSubject == true }.mapTo(HashSet()) { it.characterId }
        val released = refs.filter { it.value == true && it.key !in still }.keys
        return recordedDates(released).count { it.value[key] != null }
    }

    private suspend fun recordedDates(characterIds: Collection<Long>) = db.recordedLifeDates(characterIds)

    private suspend fun names(characterIds: Collection<Long>): Map<Long, String> =
        SqlInChunks.flat(characterIds.distinct()) { db.characterDao().getCharactersByIds(it) }.associate { it.id to it.name }

    private suspend fun universeOf(characterIds: Collection<Long>): Map<Long, Long?> {
        val characters = SqlInChunks.flat(characterIds.distinct()) { db.characterDao().getCharactersByIds(it) }
        val novels = SqlInChunks.flat(characters.mapNotNull { it.novelId }.distinct()) { db.novelDao().getNovelsByIds(it) }
            .associateBy { it.id }
        return characters.associate { it.id to it.novelId?.let(novels::get)?.universeId }
    }
}

/** 인물마다 적힌 출생·사망 날짜. 같은 키가 여럿이면 정본([SingletonStateChanges.pick])만 낸다. */
internal suspend fun AppDatabase.recordedLifeDates(
    characterIds: Collection<Long>
): Map<Long, Map<String, CharacterStateChange>> =
    SqlInChunks.flat(characterIds.distinct()) { characterStateChangeDao().getChangesByCharacterIds(it) }.groupBy { it.characterId }
        .mapValues { (_, rows) ->
            listOf(CharacterStateChange.KEY_BIRTH, CharacterStateChange.KEY_DEATH)
                .mapNotNull { SingletonStateChanges.pick(rows, it) }.associateBy { it.fieldKey }
        }
