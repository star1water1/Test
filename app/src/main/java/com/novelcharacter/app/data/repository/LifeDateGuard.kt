package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.EventParticipant
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.util.LifeEventDates
import com.novelcharacter.app.util.SemanticFieldSyncHelper
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.StandardYearLink
import com.novelcharacter.app.util.StandardYearSyncHelper

/** 인물의 출생·사망 날짜와 그 사건이 어긋날 때 고를 수 있는 길. 취소는 답이 아니라 저장하지 않는 것이다. */
enum class LifeDateChoice {
    /** 사건도 새 날짜로 옮긴다. */
    MOVE_EVENT,
    /** 사건은 두고 이 인물만 당사자에서 뺀다(관련 인물로 남는다). */
    RELEASE,
    /** 인물의 날짜를 사건에 맞춰 둔다. */
    KEEP_DATE
}

data class LifeDate(val year: Int, val month: Int?, val day: Int?) {
    companion object {
        fun of(event: TimelineEvent) = LifeDate(event.year, event.month, event.day)
        fun of(change: CharacterStateChange) = LifeDate(change.year, change.month, change.day)
    }
}

/**
 * 한 번에 답해야 하는 어긋남. 같은 사건으로 이어진 인물은 따로 움직일 수 없으므로 한 질문에 담는다.
 *
 * [key]는 무엇이 어떤 날짜로 바뀌는지에서 나온다. 답하는 사이 자료가 바뀌면 키가 달라져 옛 답이 쓰이지 않는다.
 */
data class LifeDateQuestion(
    val birth: Boolean,
    val people: List<Person>,
    val events: List<Event>,
    /** 사건이 움직이면 같은 날짜로 함께 움직일 다른 당사자. */
    val followers: List<String>,
    /** 사건이 움직이면 날짜가 따라갈 시점 기록의 수와 그 인물들. */
    val records: Int,
    val recordPeople: List<String>,
    val moveBlocked: Blocked?
) {
    data class Person(
        val characterId: Long, val name: String,
        val before: LifeDate?, val after: LifeDate, val kept: LifeDate,
        /** 사건에 맞춰 둘 때의 나이. 나이가 표준연도를 따르지 않으면 null이다. */
        val keptAge: Int?,
        /** 사건에 맞춰 두면 이 인물의 표준연도 연동을 끈다. */
        val unlinks: Boolean
    )

    data class Event(val id: Long, val title: String, val from: LifeDate, val to: LifeDate)

    /** 사건을 옮길 수 없는 까닭. */
    enum class Blocked { DIFFERENT_DATES, ORDER }

    val key: String = buildString {
        append(if (birth) "birth" else "death")
        people.sortedBy { it.characterId }.forEach { append("|p").append(it.copy(name = "")) }
        events.sortedBy { it.id }.forEach { append("|e").append(it.copy(title = "")) }
        append("|f").append(followers.sorted()).append("|r").append(records)
    }
}

/** 표준연도를 바꿀 때 나이 대신 출생연도를 지키도록 규칙 자체를 바꾸는 길. [cast]·[others]는 영향을 받는 인원이다. */
data class BirthRuleOffer(val scope: String?, val cast: Int, val others: Int)

data class LifeDateAnswers(
    val choices: Map<String, LifeDateChoice> = emptyMap(),
    /** [BirthRuleOffer]를 골랐다. */
    val keepBirthRule: Boolean = false
)

/** 답이 없는 어긋남이 있어 아무것도 저장하지 않았다. */
class LifeDateUnresolved(
    val questions: List<LifeDateQuestion>,
    val ruleOffer: BirthRuleOffer?
) : IllegalStateException("인물의 출생·사망 날짜가 그 사건과 어긋나 저장하지 않았습니다")

/**
 * 출생·사망 날짜를 바꾸는 모든 쓰기가 지나는 한 자리(설계 5.4.1).
 *
 * 탄생·사망 사건의 당사자는 사건이 날짜를 정한다. 나이·표준연도·출생연도·이력·파일 어느 길로 들어와도
 * 인물의 날짜만 움직이면 주인이 둘이 된다. 그래서 무엇이 바뀔지 길마다 미리 셈하지 않고, 쓰기를 실제로
 * 해 본 뒤 **같은 트랜잭션에서** 사건과 견준다. 새로 어긋났는데 답이 없으면 [LifeDateUnresolved]를 던져
 * 요청 전체를 되돌린다.
 *
 * 쓰기 전부터 사건과 다르게 적혀 있던 인물은 묻지 않는다 — 사용자가 이미 그렇게 두기로 한 것이다(설계 7.5).
 */
class LifeDateGuard(
    private val db: AppDatabase,
    private val characters: CharacterRepository,
    private val universes: UniverseRepository,
    private val novels: NovelRepository
) {
    private data class Edge(val characterId: Long, val eventId: Long, val key: String)

    /** 쓰기 전에 사건과 맞던 당사자와 그때의 날짜. */
    private class Agreed(val edges: Set<Edge>, val dates: Map<Long, Map<String, CharacterStateChange>>)

    private val timeline = db.timelineDao()
    private val events = TimelineEventWriter(db, characters, universes, novels)

    /**
     * @param characterIds 이 쓰기가 날짜를 바꿀 수 있는 인물. null이면 모두다.
     * @param unlinksWhenKept 사건에 맞춰 두는 답이 이 인물의 표준연도 연동도 끄는가. 나이가 아니라 표준연도를
     *   바꾼 쓰기에서 연동을 켜 두면 다음 변경이 같은 어긋남을 되풀이한다.
     */
    suspend fun <T> run(
        characterIds: Collection<Long>?,
        answers: LifeDateAnswers,
        unlinksWhenKept: (Long) -> Boolean = { false },
        ruleOffer: suspend () -> BirthRuleOffer? = { null },
        write: suspend () -> T
    ): T = db.withTransaction {
        val agreed = agreed(characterIds)
        val result = write()
        val questions = questions(agreed, unlinksWhenKept)
        if (questions.isNotEmpty()) {
            val unanswered = questions.any { question ->
                val choice = answers.choices[question.key]
                choice == null || (choice == LifeDateChoice.MOVE_EVENT && question.moveBlocked != null)
            }
            if (unanswered) throw LifeDateUnresolved(questions, ruleOffer())
            try {
                settle(questions, answers)
            } catch (e: TemporalEventTimes.OrderBlocked) {
                val stuck = e.events.mapTo(HashSet()) { it.id }
                throw LifeDateUnresolved(questions.map { question ->
                    if (question.events.none { it.id in stuck }) question
                    else question.copy(moveBlocked = LifeDateQuestion.Blocked.ORDER)
                }, ruleOffer())
            }
            check(questions(agreed, unlinksWhenKept).isEmpty()) { "Life dates still differ from their events" }
        }
        result
    }

    private suspend fun agreed(characterIds: Collection<Long>?): Agreed {
        val refs = if (characterIds == null) timeline.getSubjectRefs()
        else SqlInChunks.flat(characterIds.distinct()) { timeline.getSubjectRefsOf(it) }
        if (refs.isEmpty()) return Agreed(emptySet(), emptyMap())
        val byId = eventsOf(refs.map { it.eventId })
        val dates = db.recordedLifeDates(refs.map { it.characterId })
        return Agreed(refs.mapNotNullTo(HashSet()) { ref ->
            val event = byId[ref.eventId] ?: return@mapNotNullTo null
            edge(ref, event)?.takeIf { e -> dates[e.characterId]?.get(e.key)?.let { LifeEventDates.agrees(it, event) } ?: true }
        }, dates)
    }

    private fun edge(ref: TimelineCharacterCrossRef, event: TimelineEvent): Edge? =
        LifeEventDates.stateKeyOf(event.eventType)?.let { Edge(ref.characterId, event.id, it) }

    private suspend fun eventsOf(ids: Collection<Long>): Map<Long, TimelineEvent> =
        SqlInChunks.flat(ids.distinct()) { timeline.getEventsByIds(it) }.associateBy { it.id }

    /** 지금 저장된 모습에서 새로 어긋난 것을 이어진 묶음마다 하나의 질문으로 만든다. */
    private suspend fun questions(agreed: Agreed, unlinksWhenKept: (Long) -> Boolean): List<LifeDateQuestion> {
        if (agreed.edges.isEmpty()) return emptyList()
        val changed = broken(agreed.edges)
        if (changed.isEmpty()) return emptyList()
        val groups = changed.keys.groupBy { it.key }.flatMap { (key, edges) -> grouped(key, edges) }
        val people = names(groups.flatMap { g -> g.edges.map { it.characterId } + g.followers })
        val drafts = groups.map { it to move(it, changed) }
        val possible = drafts.mapNotNull { it.second }.flatten()
        val stuckTogether = if (possible.isEmpty()) emptySet() else events.orderConflicts(possible).mapTo(HashSet()) { it.id }
        return drafts.map { (group, moved) ->
            val ids = group.events.map { it.id }
            val blocked = when {
                moved == null -> LifeDateQuestion.Blocked.DIFFERENT_DATES
                ids.any { it in stuckTogether } && events.orderConflicts(moved).isNotEmpty() -> LifeDateQuestion.Blocked.ORDER
                else -> null
            }
            val records = events.datedRecordsByCharacter(ids)
            val recordNames = names(records.keys)
            val targets = moved?.associateBy { it.id }.orEmpty()
            LifeDateQuestion(
                birth = group.key == CharacterStateChange.KEY_BIRTH,
                people = group.edges.distinctBy { it.characterId }.map { edge ->
                    val after = changed.getValue(edge)
                    val event = group.events.first { it.id == edge.eventId }
                    val before = agreed.dates[edge.characterId]?.get(edge.key)
                    val kept = kept(before, after, event)
                    LifeDateQuestion.Person(
                        edge.characterId, people[edge.characterId].orEmpty(), before?.let(LifeDate::of),
                        LifeDate.of(after), LifeDate.of(kept),
                        if (edge.key == CharacterStateChange.KEY_BIRTH) linkedAge(edge.characterId, kept.year) else null,
                        edge.key == CharacterStateChange.KEY_BIRTH && unlinksWhenKept(edge.characterId)
                    )
                },
                events = group.events.map {
                    LifeDateQuestion.Event(it.id, it.description, LifeDate.of(it), LifeDate.of(targets[it.id] ?: it))
                },
                followers = group.followers.mapNotNull(people::get),
                records = records.values.sum(),
                recordPeople = records.keys.mapNotNull(recordNames::get),
                moveBlocked = blocked
            )
        }
    }

    /** 맞던 짝 가운데 이제 어긋난 것과 인물의 지금 날짜. 지운 날짜와 '연도 모름'은 어긋난 것이 아니다. */
    private suspend fun broken(edges: Set<Edge>): Map<Edge, CharacterStateChange> {
        val byId = eventsOf(edges.map { it.eventId })
        val subjects = SqlInChunks.flat(byId.keys) { timeline.getCrossRefsByEventIds(it) }
            .filter { it.isSubject == true }.mapNotNullTo(HashSet()) { ref -> edge(ref, byId.getValue(ref.eventId)) }
        val alive = edges.filter { it in subjects }
        val dates = db.recordedLifeDates(alive.map { it.characterId })
        return alive.mapNotNull { edge ->
            val recorded = dates[edge.characterId]?.get(edge.key) ?: return@mapNotNull null
            if (LifeEventDates.agrees(recorded, byId.getValue(edge.eventId))) null else edge to recorded
        }.toMap()
    }

    private class Group(val key: String, val edges: List<Edge>, val events: List<TimelineEvent>, val followers: List<Long>)

    /** 어긋난 인물의 사건에서 시작해, 그 사건에 날짜를 맞춘 다른 당사자와 그들의 다른 사건까지 잇는다. */
    private suspend fun grouped(key: String, edges: List<Edge>): List<Group> {
        val left = edges.toMutableList()
        val groups = mutableListOf<Group>()
        while (left.isNotEmpty()) {
            val mine = mutableListOf<Edge>()
            val found = LinkedHashMap<Long, TimelineEvent>()
            val followers = LinkedHashSet<Long>()
            var next = setOf(left.first().eventId)
            while (next.isNotEmpty()) {
                val reached = eventsOf(next).filter { LifeEventDates.stateKeyOf(it.value.eventType) == key }
                found += reached
                val refs = SqlInChunks.flat(reached.keys) { timeline.getCrossRefsByEventIds(it) }.filter { it.isSubject == true }
                val here = left.filter { it.eventId in reached }
                mine += here
                left -= here.toSet()
                val changedPeople = mine.mapTo(HashSet()) { it.characterId }
                val dates = db.recordedLifeDates(refs.map { it.characterId })
                val moving = refs.filter { ref ->
                    ref.characterId !in changedPeople && ref.characterId !in followers &&
                        dates[ref.characterId]?.get(key)?.let { LifeEventDates.agrees(it, reached.getValue(ref.eventId)) } == true
                }.map { it.characterId }
                followers += moving
                // 그 당사자의 날짜와 원래 다르던 사건은 날짜를 정하지 않으므로 끌고 가지 않는다(설계 7.5).
                val others = SqlInChunks.flat(moving.distinct()) { timeline.getSubjectRefsOf(it) }
                val otherEvents = eventsOf(others.map { it.eventId })
                val following = others.filter { ref ->
                    val event = otherEvents[ref.eventId]
                    event != null && dates[ref.characterId]?.get(key)?.let { LifeEventDates.agrees(it, event) } == true
                }.map { it.eventId }
                val sameChange = left.filter { it.characterId in changedPeople }.map { it.eventId }
                next = (following + sameChange).filterTo(HashSet()) { it !in found }
            }
            val changedPeople = mine.mapTo(HashSet()) { it.characterId }
            groups += Group(key, mine, found.values.toList(), followers.filter { it !in changedPeople })
        }
        return groups
    }

    /** 묶음의 사건이 모두 새 날짜로 간 모습. 인물마다 다른 날짜를 말하면 null이다. */
    private fun move(group: Group, changed: Map<Edge, CharacterStateChange>): List<TimelineEvent>? {
        val dates = group.edges.map(changed::getValue)
        val moved = group.events.map { target(it, dates.first()) }
        return moved.takeIf { events -> dates.all { date -> events.all { LifeEventDates.agrees(date, it) } } }
    }

    /** 사건이 말하던 자리(월·일)만 새 날짜에서 가져온다. 월이 달라졌는데 새 일을 모르면 옛 일은 근거를 잃는다. */
    private fun target(event: TimelineEvent, date: CharacterStateChange): TimelineEvent {
        val month = event.month?.let { date.month ?: it }
        val day = event.day?.let { date.day ?: it.takeIf { month == event.month } }
        return event.copy(year = date.year, month = month, day = day)
    }

    /** 사건에 맞춘 날짜. 이번 쓰기가 사건과 어긋나지 않게 더 자세히 적은 월·일은 남긴다. */
    private fun kept(before: CharacterStateChange?, after: CharacterStateChange, event: TimelineEvent): CharacterStateChange {
        val usable = before?.takeIf { it.year != 0 && LifeEventDates.agrees(it, event) }
        val detailFits = LifeEventDates.agrees(after.copy(year = event.year), event)
        return if (usable == null || detailFits) LifeEventDates.moved(after, event)
        else after.copy(year = usable.year, month = usable.month, day = usable.day, newValue = usable.year.toString())
    }

    private suspend fun settle(questions: List<LifeDateQuestion>, answers: LifeDateAnswers) {
        val drafts = mutableListOf<TimelineEventWriter.Draft>()
        for (question in questions) {
            val people = question.people.mapTo(HashSet()) { it.characterId }
            when (answers.choices.getValue(question.key)) {
                LifeDateChoice.KEEP_DATE -> question.people.forEach { keep(it, question.birth) }
                LifeDateChoice.RELEASE -> drafts += drafts(question) { event, participants ->
                    TimelineEventWriter.Draft(event, participants.map {
                        if (it.characterId in people) it.copy(isSubject = false) else it
                    })
                }
                LifeDateChoice.MOVE_EVENT -> drafts += drafts(question) { event, participants ->
                    val to = question.events.first { it.id == event.id }.to
                    TimelineEventWriter.Draft(
                        event.copy(year = to.year, month = to.month, day = to.day), participants, settled = people
                    )
                }
            }
        }
        if (drafts.isNotEmpty()) events.saveTogether(drafts)
    }

    private suspend fun drafts(
        question: LifeDateQuestion,
        draft: (TimelineEvent, List<EventParticipant>) -> TimelineEventWriter.Draft
    ): List<TimelineEventWriter.Draft> = eventsOf(question.events.map { it.id }).values.map { event ->
        draft(event, events.participants(event.id)).copy(novelIds = timeline.getNovelIdsForEvent(event.id))
    }

    private suspend fun keep(person: LifeDateQuestion.Person, birth: Boolean) {
        val id = person.characterId
        val key = if (birth) CharacterStateChange.KEY_BIRTH else CharacterStateChange.KEY_DEATH
        val now = db.recordedLifeDates(listOf(id)).getValue(id).getValue(key)
        val kept = now.copy(
            year = person.kept.year, month = person.kept.month, day = person.kept.day, newValue = person.kept.year.toString()
        )
        characters.updateStateChange(kept)
        val fields = universes.getFieldsForCharacterScope(universeOf(id))
        // 이 트랜잭션만 쓰는 인스턴스다 — 화면과 나눠 쓰면 서로의 잠금을 기다린다.
        val semantic = SemanticFieldSyncHelper(characters, universes, novels)
        if (birth) {
            if (now.day != null && kept.day == null) semantic.clearBirthDate(id, fields)
            semantic.syncStateChangeToField(id, fields, kept)
            if (person.unlinks) StandardYearSyncHelper(characters, universes).setLinked(id, false)
        } else {
            // 생존 여부는 이번 쓰기가 정한 대로 둔다. 되돌리는 것은 날짜뿐이다.
            semantic.syncLifeYearToField(id, fields, key, kept.year)
        }
    }

    /** 나이가 표준연도를 따르는 인물이 이 해에 태어났다면 몇 살인가. */
    private suspend fun linkedAge(characterId: Long, birthYear: Int): Int? {
        val novel = characters.getCharacterById(characterId)?.novelId?.let { novels.getNovelById(it) } ?: return null
        val standardYear = novel.standardYear ?: return null
        if (StandardYearLink.isUnlinkedIn(characters.getChangesByCharacterList(characterId))) return null
        val hasAge = universes.getFieldsForCharacterScope(novel.universeId)
            .any { SemanticRole.fromConfig(it.config) == SemanticRole.AGE }
        return (standardYear - birthYear).takeIf { hasAge && it >= 0 }
    }

    private suspend fun universeOf(characterId: Long): Long? =
        characters.getCharacterById(characterId)?.novelId?.let { novels.getNovelById(it)?.universeId }

    private suspend fun names(ids: Collection<Long>): Map<Long, String> =
        SqlInChunks.flat(ids.distinct()) { db.characterDao().getCharactersByIds(it) }.associate { it.id to it.name }
}
