package com.novelcharacter.app.data.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import com.novelcharacter.app.data.model.CharacterRelationshipChange
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FactionMembership
import kotlinx.coroutines.flow.Flow

/**
 * 연표가 사건과 함께 놓는 생애·관계·소속의 원본(설계 4.4). 읽기만 한다 — 고치는 길은 각 원본의 화면이 든다.
 *
 * `ownerEventId`는 그 원본이 일어난 사건이다. 날짜가 서로 어긋나면 사건 아래에 묶지 않고 원본의 날짜에 세운다.
 */
@Dao
interface TimelineFactDao {
    data class LifeRow(
        @Embedded val change: CharacterStateChange, val characterName: String, val novelTitle: String?, val ownerEventId: Long?
    )

    data class RelationshipRow(
        @Embedded val change: CharacterRelationshipChange, val characterId1: Long, val characterId2: Long, val novelId1: Long?,
        val name1: String, val name2: String, val novelTitle1: String?, val novelTitle2: String?, val ownerEventId: Long?
    )

    data class MembershipRow(
        @Embedded val membership: FactionMembership, val factionName: String, val characterName: String, val novelTitle: String?
    )

    // SQL 쌍둥이: TimelineEvent.TYPE_BIRTH
    // SQL 쌍둥이: TimelineEvent.TYPE_DEATH
    // SQL 쌍둥이: CharacterStateChange.KEY_BIRTH
    // SQL 쌍둥이: CharacterStateChange.KEY_DEATH
    @Query("""
        SELECT s.*, c.name AS characterName, n.title AS novelTitle,
               (SELECT e.id FROM timeline_events e JOIN timeline_character_cross_ref p ON p.eventId = e.id
                WHERE p.characterId = s.characterId AND p.isSubject IS NOT 0
                  AND e.eventType = CASE s.fieldKey WHEN '__birth' THEN 'birth' ELSE 'death' END
                  AND e.year = s.year AND s.year != 0
                  AND (e.month IS NULL OR s.month IS NULL OR e.month = s.month)
                  AND (e.day IS NULL OR s.day IS NULL OR e.day = s.day)
                ORDER BY e.id LIMIT 1) AS ownerEventId
        FROM character_state_changes s
        JOIN characters c ON c.id = s.characterId
        LEFT JOIN novels n ON n.id = c.novelId
        WHERE s.fieldKey IN ('__birth', '__death')
          AND (:novelId IS NULL OR c.novelId = :novelId) AND (:characterId IS NULL OR c.id = :characterId)
    """)
    fun observeLife(novelId: Long?, characterId: Long?): Flow<List<LifeRow>>

    /** 두 조건은 관계의 같은 쪽 인물이 함께 만족해야 한다(설계 7.8). */
    @Query("""
        SELECT h.*, r.characterId1, r.characterId2, a.novelId AS novelId1, a.name AS name1, b.name AS name2, na.title AS novelTitle1, nb.title AS novelTitle2,
               e.id AS ownerEventId
        FROM character_relationship_changes h
        JOIN character_relationships r ON r.id = h.relationshipId
        JOIN characters a ON a.id = r.characterId1
        JOIN characters b ON b.id = r.characterId2
        LEFT JOIN novels na ON na.id = a.novelId
        LEFT JOIN novels nb ON nb.id = b.novelId
        LEFT JOIN timeline_events e ON e.id = h.eventId AND e.year = h.year
            AND (e.month IS NULL OR h.month IS NULL OR e.month = h.month) AND (e.day IS NULL OR h.day IS NULL OR e.day = h.day)
        WHERE ((:novelId IS NULL OR a.novelId = :novelId) AND (:characterId IS NULL OR a.id = :characterId))
           OR ((:novelId IS NULL OR b.novelId = :novelId) AND (:characterId IS NULL OR b.id = :characterId))
    """)
    fun observeRelationshipChanges(novelId: Long?, characterId: Long?): Flow<List<RelationshipRow>>

    @Query("""
        SELECT m.*, f.name AS factionName, c.name AS characterName, n.title AS novelTitle
        FROM faction_memberships m
        JOIN factions f ON f.id = m.factionId
        JOIN characters c ON c.id = m.characterId
        LEFT JOIN novels n ON n.id = c.novelId
        WHERE (:novelId IS NULL OR c.novelId = :novelId) AND (:characterId IS NULL OR c.id = :characterId)
    """)
    fun observeMemberships(novelId: Long?, characterId: Long?): Flow<List<MembershipRow>>
}
