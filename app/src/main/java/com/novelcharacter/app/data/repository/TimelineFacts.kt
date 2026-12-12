package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.dao.TimelineFactDao
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.util.SingletonStateChanges
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/**
 * 연표에 놓을 생애·관계·소속의 원본 한 자리(설계 4.4). 사건과 같은 연도를 쓰며 달력을 따로 갖지 않는다.
 *
 * 소속 하나는 가입과 탈퇴 두 자리에 놓이지만 원본은 하나다 — 세는 쪽은 [origin]으로 센다.
 *
 * @property year null이면 날짜를 모른다. 생애의 0년은 '모름'이다(설계 6.4).
 */
internal data class TimelineFact(
    val kind: Kind, val point: Point, val id: Long, val characterId: Long,
    val subject: String, val year: Int?, val month: Int? = null, val day: Int? = null,
    /** 관계 유형이나 세력 이름. 생애는 날짜가 곧 내용이라 비어 있다. */
    val name: String = "",
    val intensity: Int? = null, val membership: FactionMembership? = null,
    val note: String = "", val ownerEventId: Long? = null
) {
    enum class Kind { LIFE, RELATIONSHIP, FACTION }
    /** [MEMBER]는 가입도 탈퇴도 시점을 모르는 소속이다. */
    enum class Point { BIRTH, DEATH, RELATIONSHIP, JOIN, LEAVE, MEMBER }

    val origin: String get() = "$kind:$id"

    companion object {
        fun life(rows: List<TimelineFactDao.LifeRow>): List<TimelineFact> =
            rows.groupBy { it.change.characterId to it.change.fieldKey }.map { (key, same) ->
                // 캐릭터마다 한 행이 정본이다. 어긋난 자료에서도 상세와 같은 행을 고른다.
                val canonical = SingletonStateChanges.pick(same.map { it.change }, key.second)
                val row = same.first { it.change == canonical }
                val known = row.change.year != 0
                TimelineFact(Kind.LIFE, if (key.second == CharacterStateChange.KEY_BIRTH) Point.BIRTH else Point.DEATH,
                    row.change.id, row.change.characterId, subject(row.novelTitle, row.characterName),
                    row.change.year.takeIf { known }, row.change.month.takeIf { known }, row.change.day.takeIf { known },
                    note = row.change.description, ownerEventId = row.ownerEventId)
            }

        /** @param characterId 보고 있는 인물. 관계의 어느 쪽에서 원본을 열지 정한다. */
        fun relationships(rows: List<TimelineFactDao.RelationshipRow>, characterId: Long?): List<TimelineFact> = rows.map { row ->
            val arrow = if (row.change.isBidirectional) "↔" else "→"
            val novels = listOfNotNull(row.novelTitle1, row.novelTitle2).distinct().joinToString("/").ifEmpty { null }
            TimelineFact(Kind.RELATIONSHIP, Point.RELATIONSHIP, row.change.id,
                if (characterId == row.characterId2) row.characterId2 else row.characterId1,
                subject(novels, "${row.name1} $arrow ${row.name2}"), row.change.year, row.change.month, row.change.day,
                row.change.relationshipType, row.change.intensity, note = row.change.description, ownerEventId = row.ownerEventId)
        }

        fun memberships(rows: List<TimelineFactDao.MembershipRow>): List<TimelineFact> = rows.flatMap { row ->
            val span = row.membership
            fun at(point: Point, year: Int?) = TimelineFact(Kind.FACTION, point, span.id, span.characterId,
                subject(row.novelTitle, row.characterName), year, name = row.factionName, membership = span)
            listOfNotNull(span.joinYear?.let { at(Point.JOIN, it) }, span.leaveYear?.let { at(Point.LEAVE, it) })
                .ifEmpty { listOf(at(Point.MEMBER, null)) }
        }

        private fun subject(novel: String?, name: String) = listOfNotNull(novel, name).joinToString(" · ")
    }
}

internal data class TimelineFactFilter(val kinds: Set<TimelineFact.Kind>, val novelId: Long?, val characterId: Long?)

internal fun TimelineFactDao.observeFacts(filter: TimelineFactFilter): Flow<List<TimelineFact>> {
    val (novel, character) = filter.novelId to filter.characterId
    fun only(kind: TimelineFact.Kind, read: () -> Flow<List<TimelineFact>>) = if (kind in filter.kinds) read() else flowOf(emptyList())
    return combine(
        only(TimelineFact.Kind.LIFE) { observeLife(novel, character).map(TimelineFact::life) },
        only(TimelineFact.Kind.RELATIONSHIP) { observeRelationshipChanges(novel, character).map { TimelineFact.relationships(it, character) } },
        only(TimelineFact.Kind.FACTION) { observeMemberships(novel, character).map(TimelineFact::memberships) }
    ) { life, relationships, memberships -> life + relationships + memberships }
}
