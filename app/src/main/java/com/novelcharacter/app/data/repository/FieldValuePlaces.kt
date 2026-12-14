package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalProfileLink
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.UnassignedHistoryScope

/**
 * 한 필드의 값이 저장되는 곳의 종류 — **새 저장소가 생기면 여기와 [FieldValuePlaces]에만 더한다.**
 *
 * 종전에는 미리보기·전파·백업 대상·사용처·색 칸·색 사전이 저마다 표를 나열했다. 그래서 시점 기록이
 * 생겼을 때 그 전부가 한꺼번에 빠졌다(설계 temporal_workflow 9.2.1).
 */
enum class FieldValuePlace(
    /** 지금 쓰이는 값인가 — 수확과 `usageCount`의 모집단이다(B-60 확정: 이력은 세지 않는다). */
    val current: Boolean,
    val ofCharacter: Boolean
) {
    CHARACTER(current = true, ofCharacter = true),
    EVENT(current = true, ofCharacter = false),
    NOVEL(current = true, ofCharacter = false),
    HISTORY(current = false, ofCharacter = true),
    RECORD(current = false, ofCharacter = true)
}

/** 저장된 값 하나와, 그 자리에서 고치거나 없애는 법. */
internal class StoredFieldValue(
    val place: FieldValuePlace,
    val fieldId: Long,
    val ownerId: Long,
    /**
     * 되돌리기 백업이 이 값을 다시 찾는 이름. 값 행의 id가 아니라 **주인**이다 — 캐릭터 저장은 값 행을
     * 지우고 새 id로 다시 넣으므로 행 id를 쓰면 백업이 영영 복원되지 않는다. 이력·시점 기록은 다시 넣지 않는다.
     */
    val key: String,
    /** 행 id로 적힌 옛 백업을 읽기 위한 이름. */
    val legacyKey: String,
    val text: String,
    /** 이 값을 적은 시점 기록 — [FieldValuePlace.RECORD]에만 있다. */
    val record: TemporalAttributeRecord? = null,
    private val put: suspend (String) -> Unit,
    private val remove: suspend () -> Unit
) {
    val characterId: Long? get() = ownerId.takeIf { place.ofCharacter }
    val withdrawn: Boolean get() = record?.withdrawn == true

    /** 남는 값이 없으면 그 자리의 방식으로 없앤다 — 행은 지우고, 시점 기록은 철회해 원본을 남긴다. */
    suspend fun write(next: String) = if (next.isEmpty()) remove() else put(next)
}

/** 한 필드의 값이 저장된 자리를 나열하는 **유일한 통로**. 읽기와 쓰기가 같은 목록을 써야 둘이 갈리지 않는다. */
internal class FieldValuePlaces(private val db: AppDatabase) {
    private val records = db.temporalRecordDao()
    private val writer = TemporalWriter(records)

    /**
     * @param unattributed 소속 세계관을 가리지 못해 손대지 않는 이력. 유실이 아니라 옛 표기로 남는 몫이며,
     *   그중 이번 조작이 걸리는 것만 고지한다.
     */
    class Scan(val values: List<StoredFieldValue>, private val unattributed: List<CharacterStateChange>) {
        fun unattributedCharacters(matches: (String) -> Boolean): List<Long> =
            UnassignedHistoryScope.notifiable(unattributed.map { it.characterId to it.newValue }, matches)
    }

    suspend fun all(field: FieldDefinition): Scan {
        val history = scanHistory(field)
        return Scan(
            current(listOf(field.id)) + history.changes.map { row ->
                StoredFieldValue(
                    FieldValuePlace.HISTORY, field.id, row.characterId, "history/${row.id}", "history/${row.id}", row.newValue,
                    put = { db.characterStateChangeDao().update(row.copy(newValue = it)) },
                    remove = { db.characterStateChangeDao().delete(row) }
                )
            } + records.fieldRecords(field.id).filter { it.valueKind == TemporalValueKind.TEXT }.map { row ->
                // 명시한 미상·비움은 값이 아니므로 싣지 않는다. 정정이라 코드·시점은 그대로이고 리비전만 오른다.
                StoredFieldValue(
                    FieldValuePlace.RECORD, field.id, checkNotNull(row.characterId), "record/${row.code}", "record/${row.code}",
                    checkNotNull(row.rawText), row,
                    put = { writer.update(row.copy(rawText = it, revision = row.revision + 1)) },
                    remove = { writer.update(row.copy(withdrawn = true, revision = row.revision + 1)) }
                )
            },
            history.unattributed
        )
    }

    /** 지금 쓰이는 값만 — 수확·재집계·타입 검사의 모집단. */
    suspend fun current(fieldIds: Collection<Long>): List<StoredFieldValue> {
        val ids = fieldIds.distinct()
        val characters = db.characterFieldValueDao()
        val novels = db.novelFieldValueDao()
        val events = db.eventFieldValueDao()
        return SqlInChunks.flat(ids) { characters.getValuesByFieldDefs(it) }.map { row ->
            StoredFieldValue(
                FieldValuePlace.CHARACTER, row.fieldDefinitionId, row.characterId, "character-of/${row.characterId}",
                "character/${row.id}", row.value,
                put = { characters.update(row.copy(value = it)) },
                remove = { characters.deleteValue(row.characterId, row.fieldDefinitionId) }
            )
        } + SqlInChunks.flat(ids) { novels.getValuesByFieldDefs(it) }.map { row ->
            StoredFieldValue(
                FieldValuePlace.NOVEL, row.fieldDefinitionId, row.novelId, "novel-of/${row.novelId}", "novel/${row.id}", row.value,
                put = { novels.update(row.copy(value = it)) },
                remove = { novels.delete(row) }
            )
        } + SqlInChunks.flat(ids) { events.getValuesByFieldDefs(it) }.map { row ->
            StoredFieldValue(
                FieldValuePlace.EVENT, row.fieldDefinitionId, row.eventId, "event-of/${row.eventId}", "event/${row.id}", row.value,
                put = { events.update(row.copy(value = it)) },
                remove = { events.delete(row) }
            )
        }
    }

    /** 기록을 따르는 프로필에 앱이 마지막으로 넣은 값. */
    suspend fun followedProfiles(fieldId: Long): List<TemporalProfileLink> = records.profileLinksOf(fieldId)

    /**
     * 값을 베껴 둔 자리를 같은 변환으로 옮긴다. 사용자가 적은 값이 아니라서 건수에는 들지 않는다.
     *
     * - 프로필이 따르던 값: 남겨 두면 방금 바뀐 프로필을 **사용자가 직접 고친 것으로 오인해** 자동 반영이 멈춘다.
     * - [operations]: 작업 되돌리기가 보관한 기록. 남겨 두면 되돌리기가 없어진 표기를 다시 들여온다.
     *   값을 지우는 정리에는 넘기지 않는다 — 되돌린 기록은 그때 적혀 있던 값을 돌려줘야 한다.
     */
    suspend fun follow(fieldId: Long, operations: Boolean, rewritten: (characterId: Long, text: String) -> String?) {
        for (link in followedProfiles(fieldId)) {
            val next = rewritten(link.characterId, link.applied) ?: continue
            if (next != link.applied) records.putProfileLink(link.copy(applied = next))
        }
        if (operations) TemporalJournal(db).followTerms(fieldId, rewritten)
    }

    private class History(val changes: List<CharacterStateChange>, val unattributed: List<CharacterStateChange>)

    /**
     * 이 정의의 **상태변화 이력** — 세계관 캐릭터에 더해 **가릴 수 있는 미분류 캐릭터**까지.
     *
     * `getChangesByFieldKeyForUniverse`의 `JOIN novels`는 `novelId IS NULL`인 캐릭터를 원리적으로 못
     * 만난다(B-13). 값은 필드 id로 찾으므로 그 캐릭터의 행도 고쳐지고, 이력만 옛 표기로 남는다.
     * 작품을 '없음'으로 저장한 캐릭터가 보관 값(N2 · B-128)과 이력을 함께 든 채 여기 닿는다.
     *
     * 귀속 판정은 필드 키 이름변경이 쓰는 순서를 그대로 쓴다([UnassignedHistoryScope]) — 둘째 잣대를
     * 만들면 같은 물음에 두 답이 생긴다(원칙 05).
     */
    private suspend fun scanHistory(field: FieldDefinition): History {
        if (field.entityType != FieldDefinition.ENTITY_CHARACTER) return History(emptyList(), emptyList())
        val dao = db.characterStateChangeDao()
        val scope = field.universeId
        // 전역 구역 필드(null)도 이력이 있다 — 세계관 조인으로는 못 만나므로 전부 후보로 모아 가린다(코덱스 검토 2026.12.04).
        val inUniverse = if (scope == null) emptyList() else dao.getChangesByFieldKeyForUniverse(scope, field.key)
        val candidates = if (scope == null) dao.getGlobalScopeCharactersWithFieldKey(field.key)
        else dao.getUnassignedCharactersWithFieldKey(field.key)
        if (candidates.isEmpty()) return History(inUniverse, emptyList())
        val attribution = SqlInChunks
            .flat(candidates) { db.characterFieldValueDao().getValueUniversesForCharacters(it) }
            .groupBy({ it.characterId }, { it.universeId })
            .mapValues { (_, ids) -> ids.toSet() }
        val plan = if (scope == null) UnassignedHistoryScope.planGlobal(candidates, attribution)
        else UnassignedHistoryScope.plan(candidates, attribution, scope)
        val extra = SqlInChunks.flat(plan.migrate) { dao.getChangesByFieldKeyForCharacters(it, field.key) }
        // 가리지 못한 것은 건드리지 않고 **행째로** 들고 나간다. 고지는 이번에 걸리는 값을 실제로 든 몫만 말하며(R-51),
        // 남의 세계관 것으로 판명된 이력은 자기 조작과 무관한 숫자라 여기 들지 않는다.
        val unattributed = SqlInChunks.flat(plan.reportable) { dao.getChangesByFieldKeyForCharacters(it, field.key) }
        return History(inUniverse + extra, unattributed)
    }
}
