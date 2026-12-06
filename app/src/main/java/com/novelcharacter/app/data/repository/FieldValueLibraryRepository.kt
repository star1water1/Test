package com.novelcharacter.app.data.repository

import com.novelcharacter.app.util.color.ColorOverrideMoves
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.room.withTransaction
import com.google.gson.Gson
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.dao.FieldEntryCount
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldStatsConfig
import com.novelcharacter.app.data.model.FieldValueEntry
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.util.InitialFieldValues
import com.novelcharacter.app.util.FieldSuggestionEntries
import com.novelcharacter.app.util.FieldValueResolver
import com.novelcharacter.app.util.FieldValueTokenizer
import com.novelcharacter.app.util.GsonTypes
import com.novelcharacter.app.util.UnassignedHistoryScope
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.color.ColorWordLinks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.novelcharacter.app.util.stringOr

/**
 * 필드 데이터 라이브러리 저장소 — 필드별 정규화 값 카탈로그의 수확·큐레이션·전파.
 *
 * 계약 (적대적 검토 반영):
 * - 수확(harvest*)은 insert-only이며 절대 던지지 않는다(runCatching) — 저장 트랜잭션 커밋 후
 *   호출되고, 수확 실패가 사용자 저장을 실패시키면 안 된다. usageCount는 건드리지 않는다.
 * - usageCount는 최종 일관성 캐시 — [recountUsage]가 diff-only로 변한 행만 UPDATE한다
 *   (무효화 폭풍 방지). 갱신 지점: 라이브러리 화면 진입·엑셀 임포트 후·유지보수 잡.
 * - rename/merge/delete 전파는 SQL 정확일치가 아니라 로드→토큰화(trim)→치환→재조합으로
 *   수행한다 — 미trim 잔여 데이터("서울 ")도 함께 정규화하며 그 건수를 보고한다.
 * - 전파는 character_field_values·event_field_values·novel_field_values에 더해
 *   character_state_changes(이력)와
 *   필드 config의 값 리터럴(SELECT options/GRADE grades/시맨틱 aliveValue·deadValue)까지 포함한다.
 * - deleteEntry(alsoClearData)는 파괴 전 영향 캐릭터를 휴지통에 스냅샷한다.
 */
class FieldValueLibraryRepository(private val db: AppDatabase) {

    private val entryDao get() = db.fieldValueEntryDao()
    private val fieldDao get() = db.fieldDefinitionDao()
    private val charValueDao get() = db.characterFieldValueDao()
    private val eventValueDao get() = db.eventFieldValueDao()
    private val novelValueDao get() = db.novelFieldValueDao()
    private val stateChangeDao get() = db.characterStateChangeDao()

    // ===== 조회 =====

    suspend fun entriesForField(fieldDefId: Long): List<FieldValueEntry> = entryDao.getByField(fieldDefId)

    fun entriesForFieldLive(fieldDefId: Long): LiveData<List<FieldValueEntry>> = entryDao.getByFieldLive(fieldDefId)

    /**
     * 필드별 엔트리 요약(총수·미분류·미사용).
     *
     * `unusedCount`는 `usageCount`에서 나오므로 **예약된 재집계를 먼저 기다린다** —
     * 화면이 '미사용 N'을 말하기 전에 그 N이 맞아야 한다. 읽는 쪽마다 기다리게 하면
     * 언젠가 빠뜨리는 곳이 생기므로(라이브러리 홈·통계 요약이 같은 소스다) 여기 한 곳에서 막는다.
     */
    suspend fun entryCounts(): Map<Long, FieldEntryCount> {
        awaitPendingRecounts()
        return entryDao.countByField().associateBy { it.fieldDefinitionId }
    }

    /**
     * 폼 자동완성용 — **그릴 필드의 엔트리에서 고른다**(B-129 확장, 2026.08.22).
     *
     * 종전에는 `suggestionsForUniverse(universeId, entityType)`가 세계관 단위로 한 번 더
     * 물었다. 그 질의는 `fd.universeId = :universeId`에 묶여 **전역 구역(무소속)에서는
     * 원리적으로 아무것도 돌려주지 못했고** — 필드는 그려지는데 제안만 없어 고장과
     * 구분되지 않았다 — 폼이 허용 목록 판정으로 같은 엔트리를 이미 읽은 뒤라 **두 번째
     * 조회**이기도 했다. 구역을 묻지 않는 것이 요점이다: **필드 id가 곧 구역**이라
     * 세계관을 다시 물을 자리가 없다.
     *
     * 잣대(숨김 제외 · 사용 횟수 내림차순 · 동률은 값 순)는 [FieldSuggestionEntries]가
     * 한 벌로 든다 — 두 벌이면 폼이 권하는 값과 라이브러리가 든 값이 갈리고, 갈렸을 때
     * 어느 쪽이 옳은지 화면에서 알 길이 없다.
     */
    suspend fun suggestionsForFields(fieldDefIds: Collection<Long>): Map<Long, List<FieldValueEntry>> =
        FieldSuggestionEntries.from(entriesForFields(fieldDefIds))

    suspend fun resolverForField(fieldDefId: Long): FieldValueResolver =
        FieldValueResolver(entryDao.getByField(fieldDefId))

    /**
     * 필드 집합의 엔트리 일괄 조회 (IN 청크). 숨김·별칭까지 그대로 준다 —
     * 용도별 필터링(예: AI 용례는 숨김 제외, restricted 검증은 숨김 포함)은 호출측이 판단한다.
     */
    suspend fun entriesForFields(fieldDefIds: Collection<Long>): Map<Long, List<FieldValueEntry>> =
        SqlInChunks.flat(fieldDefIds.distinct()) { entryDao.getForFields(it) }
            .groupBy { it.fieldDefinitionId }

    /**
     * 캐릭터들의 색 짝을 (캐릭터, 필드)로 묶어 한 번에 읽는다 (IN 청크) — 목록 카드 점·통계·검색·정렬이
     * 주인마다 [com.novelcharacter.app.util.color.ColorResolution]을 만들 때 쓴다(설계 color_owner_override 8장).
     */
    suspend fun characterColorOverrides(characterIds: Collection<Long>): Map<Pair<Long, Long>, List<com.novelcharacter.app.data.model.CharacterColorOverride>> =
        com.novelcharacter.app.util.color.ColorResolution.group(
            SqlInChunks.flat(characterIds.distinct()) { db.characterColorOverrideDao().getByOwners(it) }
        )

    /** 필드 하나의 캐릭터 색 짝 전부를 (캐릭터, 필드)로 묶는다 — 쉬는 짝 포함. */
    suspend fun characterColorOverridesForFields(fieldIds: Collection<Long>): Map<Pair<Long, Long>, List<com.novelcharacter.app.data.model.CharacterColorOverride>> =
        com.novelcharacter.app.util.color.ColorResolution.group(
            SqlInChunks.flat(fieldIds.distinct()) { db.characterColorOverrideDao().getByFields(it) }
        )

    /**
     * 편집 폼의 저장 전 짝을 적는다 — '새 색'은 넣기·바꾸기, '되돌림'은 지우기(설계 6-1-1).
     * 폼 저장 트랜잭션 안에서 부른다. '그대로'인 키는 표에 없으므로 다른 화면에서 바꾼 짝이 남는다.
     */
    suspend fun saveCharacterOwnerColors(characterId: Long, edits: List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit>) {
        if (edits.isEmpty()) return
        val dao = db.characterColorOverrideDao()
        val now = System.currentTimeMillis()
        for (edit in edits) {
            val color = edit.color
            if (color == null) dao.delete(characterId, edit.key.fieldId, edit.key.slot, edit.key.wordKey)
            else dao.upsert(
                com.novelcharacter.app.data.model.CharacterColorOverride(
                    characterId = characterId, fieldDefinitionId = edit.key.fieldId, slot = edit.key.slot,
                    wordKey = edit.key.wordKey, word = edit.word, colorCode = color, updatedAt = now
                )
            )
        }
    }

    /**
     * 공통 기본색을 정하기 전에 보이는 범위(설계 6-1) — 같은 기본 필드에서 나온 세계관 수와,
     * 그 말에 따로 색을 붙여 **그대로 남는** 캐릭터 수(이 캐릭터 제외).
     */
    data class CommonColorScope(val universes: Int, val keptOwners: Int, val entry: FieldValueEntry?)

    suspend fun commonColorScope(fd: FieldDefinition, word: String, exceptCharacterId: Long?): CommonColorScope {
        val fields = fieldDao.getAllFieldsAllTypes()
        val linked = ColorWordLinks.linkedFieldIds(fd, fields)
        val universes = fields.filter { it.id in linked }.map { it.universeId }.distinct().size
        val key = com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(word)
        val kept = SqlInChunks.flat(linked) { db.characterColorOverrideDao().getByFields(it) }
            .filter { it.wordKey == key && it.characterId != exceptCharacterId }
            .mapTo(HashSet()) { it.characterId }.size
        val entry = entryDao.getByField(fd.id).firstOrNull { ColorWordLinks.sameWord(it, word) }
        return CommonColorScope(universes.coerceAtLeast(1), kept, entry)
    }

    /** 값 상세의 '캐릭터별 색' 한 줄 — 주인 이름과 그 주인이 이 말에 붙인 색(설계 6-3). */
    data class OwnerColorItem(val ownerId: Long, val ownerName: String, val slot: String, val word: String, val colorCode: String)

    /**
     * 이 필드에서 [word]에 따로 색을 붙인 주인들 — 필드의 주인 종류(캐릭터·사건·작품)를 따라 표를 고른다.
     * 짝은 필드마다 따로라 같은 기본 필드의 다른 필드는 보지 않는다.
     */
    suspend fun ownerColorsForWord(fd: FieldDefinition, word: String): List<OwnerColorItem> {
        val key = com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(word)
        if (key.isEmpty()) return emptyList()
        val rows: List<com.novelcharacter.app.data.model.ColorOverrideRow> = when (fd.entityType) {
            FieldDefinition.ENTITY_EVENT -> db.eventColorOverrideDao().getByField(fd.id)
            FieldDefinition.ENTITY_NOVEL -> db.novelColorOverrideDao().getByField(fd.id)
            else -> db.characterColorOverrideDao().getByField(fd.id)
        }.filter { it.wordKey == key }
        if (rows.isEmpty()) return emptyList()
        val ids = rows.map { it.ownerId }.distinct()
        val names: Map<Long, String> = when (fd.entityType) {
            FieldDefinition.ENTITY_EVENT -> SqlInChunks.flat(ids) { db.timelineDao().getEventsByIds(it) }.associate { it.id to it.description }
            FieldDefinition.ENTITY_NOVEL -> SqlInChunks.flat(ids) { db.novelDao().getNovelsByIds(it) }.associate { it.id to it.title }
            else -> SqlInChunks.flat(ids) { db.characterDao().getCharactersByIds(it) }.associate { it.id to it.name }
        }
        return rows.map { OwnerColorItem(it.ownerId, names[it.ownerId].orEmpty(), it.slot, it.word, it.colorCode) }
            .sortedWith(compareBy({ it.ownerName }, { it.slot }))
    }

    /** 값 상세에서 주인 하나의 짝을 지운다 — 그 주인은 공통 기본색으로 돌아간다. */
    suspend fun deleteOwnerColor(fd: FieldDefinition, item: OwnerColorItem) {
        val key = com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(item.word)
        when (fd.entityType) {
            FieldDefinition.ENTITY_EVENT -> db.eventColorOverrideDao().delete(item.ownerId, fd.id, item.slot, key)
            FieldDefinition.ENTITY_NOVEL -> db.novelColorOverrideDao().delete(item.ownerId, fd.id, item.slot, key)
            else -> db.characterColorOverrideDao().delete(item.ownerId, fd.id, item.slot, key)
        }
    }

    /** 필드 집합의 해석기 일괄 생성 (IN 청크) — 통계 스냅샷·엑셀 임포트용 */
    suspend fun resolversForFields(fieldDefIds: Collection<Long>): Map<Long, FieldValueResolver> {
        val entries = entriesForFields(fieldDefIds)
        return fieldDefIds.associateWith { FieldValueResolver(entries[it].orEmpty()) }
    }

    // ===== 자동 수확 (insert-only, 실패 무해) =====

    /** 캐릭터 저장/복원/이동 후 — 해당 캐릭터의 **현재 값**을 수확 (이력은 대상이 아니다 — B-60) */
    suspend fun harvestForCharacter(characterId: Long) = safely("harvestForCharacter") {
        val values = charValueDao.getValuesByCharacterList(characterId)
        val defsById = supportedDefsById()
        val tokensByField = HashMap<Long, MutableSet<String>>()
        for (v in values) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }
                .addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        // 상태변화 이력은 수확하지 않는다 — 모집단 규약은 [harvestUniversesOrThrow]가 든다 (B-60).
        // 구역 판정은 사건·작품 축과 **같은 모양**이다 (B-203) — 캐릭터를 못 찾은 것과 구역이
        // 전역인 것을 가른다. 종전 `universeOfCharacter`는 셋(캐릭터 없음 · 작품 미배정 ·
        // 작품에 세계관 없음)을 한 값 `null`로 접어 **호출부가 그 구별을 할 수 없었다.**
        val character = db.characterDao().getCharacterById(characterId)
        val targets = if (character != null) {
            val universeId = character.novelId?.let { db.novelDao().getNovelById(it)?.universeId }
            recountTargetsForCharacter(universeId, defsById.values, tokensByField.keys)
        } else {
            tokensByField.keys
        }
        insertNewTokens(tokensByField)
        scheduleRecount(targets)
    }

    /** 사건 저장 후 */
    suspend fun harvestForEvent(eventId: Long) = safely("harvestForEvent") {
        val values = eventValueDao.getValuesByEventList(eventId)
        val defsById = supportedDefsById()
        val tokensByField = HashMap<Long, MutableSet<String>>()
        for (v in values) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }
                .addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        insertNewTokens(tokensByField)
        // 캐릭터 쪽과 **같은 함수**로 구역 전체를 대상에 넣는다 (B-203 · R-29).
        // 사건을 못 찾은 것과 사건의 구역이 전역인 것을 가른다 — 종전 `?.let`은 둘을 같게 다뤄
        // 전역 구역의 사건 필드가 통째로 빠졌다.
        val event = db.timelineDao().getEventById(eventId)
        val targets = if (event != null) {
            FieldValueRules.recountTargets(
                event.universeId, FieldDefinition.ENTITY_EVENT, defsById.values, tokensByField.keys
            )
        } else {
            tokensByField.keys
        }
        scheduleRecount(targets)
    }

    /** 작품 저장 후 (확-3) — 사건판([harvestForEvent])과 같은 규칙 */
    suspend fun harvestForNovel(novelId: Long) = safely("harvestForNovel") {
        val values = novelValueDao.getValuesByNovelList(novelId)
        val defsById = supportedDefsById()
        val tokensByField = HashMap<Long, MutableSet<String>>()
        for (v in values) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }
                .addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        insertNewTokens(tokensByField)
        // 캐릭터·사건 축과 **같은 함수**로 구역 전체의 작품 필드를 넣는다 (B-203 · R-29) —
        // 이 저장이 다른 작품에서 쓰이던 값을 지웠을 수도 있다. 무소속 작품의 구역은 전역이다.
        val novel = db.novelDao().getNovelById(novelId)
        val targets = if (novel != null) {
            FieldValueRules.recountTargets(
                novel.universeId, FieldDefinition.ENTITY_NOVEL, defsById.values, tokensByField.keys
            )
        } else {
            tokensByField.keys
        }
        scheduleRecount(targets)
    }

    /** 일괄 편집 등 필드 단위 쓰기 후 */
    suspend fun harvestField(fieldDefId: Long) = safely("harvestField") {
        val fd = fieldDao.getFieldById(fieldDefId) ?: return@safely
        if (!FieldValueTokenizer.supportsLibrary(fd)) return@safely
        val tokens = linkedSetOf<String>()
        charValueDao.getValuesByFieldDef(fd.id).forEach { tokens.addAll(FieldValueTokenizer.tokenize(fd, it.value)) }
        eventValueDao.getValuesByFieldDef(fd.id).forEach { tokens.addAll(FieldValueTokenizer.tokenize(fd, it.value)) }
        novelValueDao.getValuesByFieldDef(fd.id).forEach { tokens.addAll(FieldValueTokenizer.tokenize(fd, it.value)) }
        insertNewTokens(mapOf(fd.id to tokens))
        scheduleRecount(listOf(fd.id))
    }

    /** 엑셀 임포트 후 — 임포트가 건드린 세계관들 일괄 수확. null이면 전체(백필 시드). */
    suspend fun harvestUniverses(universeIds: Set<Long>?) = safely("harvestUniverses") {
        harvestUniversesOrThrow(universeIds)
    }

    /**
     * 백필·임포트 재시도 플래그 관리자용 throwing 변형 — 실패가 조용히 삼켜지면
     * seeded/harvest_pending 플래그가 잘못 기록되어 재시도 계약이 깨진다 (검토 후속).
     * 훅 경로는 [harvestUniverses]의 안전 래퍼를 그대로 쓴다.
     *
     * ## 수확의 모집단 — **현재 값 세 표뿐이다** (B-60 · 확정 20번 ㄱ1)
     *
     * 캐릭터·사건·작품의 **현재** 필드값만 읽는다. **상태변화 이력은 읽지 않는다.**
     *
     * 종전에는 이력도 토큰화해 엔트리를 만들었는데, 집계([recountUsageForFieldsOrThrow])는
     * 처음부터 현재 값 세 표만 셌다 — **수확과 집계가 서로 다른 모집단을 본 것이다.**
     * 그 비대칭의 증상은 조용하다: 이력에만 있는 값은 엔트리로 들어오고도 `usageCount`가
     * **영원히 0**이라, '미사용 자동수집 정리'가 그것을 지우자고 권한다.
     *
     * 둘 중 어느 쪽에 맞출 것인가는 *집계의 의미*를 정하는 일이라 사용자 판정을 받았고,
     * 답은 **`usageCount` = "지금 쓰이는 횟수"**였다. 그래서 **수확 쪽을 좁혔다** —
     * 집계를 넓히면 라이브러리가 *지금은 아무도 안 쓰는 값*을 쓰이는 것으로 세게 된다.
     *
     * **대가를 적어 둔다:** 이력에만 있던 값은 이제 카탈로그에 자동으로 오르지 않으므로
     * 자동완성 후보에서도 빠진다. 그것이 이 확정이 고른 쪽이다 — 카탈로그는 *쓰이는 값*의
     * 목록이고, 이력의 값이 필요하면 사용자가 직접 등재한다(자율성 우선). **이력 자체는
     * 아무것도 잃지 않는다** — 전파(rename/merge/delete)는 `character_state_changes`를
     * 그대로 대상에 넣으므로 표기를 바꾸면 이력도 함께 따라간다.
     */
    suspend fun harvestUniversesOrThrow(universeIds: Set<Long>?) {
        val defs = fieldDao.getAllFieldsAllTypes()
            .filter { FieldValueTokenizer.supportsLibrary(it) }
            .filter { universeIds == null || it.universeId in universeIds }
        if (defs.isEmpty()) return
        val defsById = defs.associateBy { it.id }
        val tokensByField = HashMap<Long, MutableSet<String>>()

        for (v in charValueDao.getAllValuesList()) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }.addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        for (v in eventValueDao.getAllValuesList()) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }.addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        for (v in novelValueDao.getAllValuesList()) {
            val fd = defsById[v.fieldDefinitionId] ?: continue
            tokensByField.getOrPut(fd.id) { linkedSetOf() }.addAll(FieldValueTokenizer.tokenize(fd, v.value))
        }
        insertNewTokens(tokensByField)
        // 수확 범위 **전체**를 예약한다(토큰이 새로 생긴 필드만이 아니다) — 임포트·복원은
        // 기존 값을 지우거나 다른 기존 값으로 바꾸기도 하고, 그때도 집계는 달라진다.
        scheduleRecount(defs.map { it.id })
    }

    suspend fun harvestAll() = harvestUniverses(null)

    /** 백필/임포트용 throwing 변형 — 플래그 기록 전에 실패를 표면화한다 */
    suspend fun harvestAllOrThrow() = harvestUniversesOrThrow(null)

    private suspend fun insertNewTokens(tokensByField: Map<Long, Set<String>>) {
        val fieldIds = tokensByField.filterValues { it.isNotEmpty() }.keys
        if (fieldIds.isEmpty()) return
        val existingByField = SqlInChunks.flat(fieldIds) { entryDao.getForFields(it) }
            .groupBy { it.fieldDefinitionId }
        val toInsert = mutableListOf<FieldValueEntry>()
        for ((fieldId, tokens) in tokensByField) {
            val known = HashSet<String>()
            existingByField[fieldId].orEmpty().forEach { e ->
                known.add(e.value)
                known.addAll(e.aliases())
            }
            tokens.filter { it.isNotEmpty() && it !in known }.forEach { token ->
                toInsert.add(FieldValueEntry(fieldDefinitionId = fieldId, value = token))
            }
        }
        if (toInsert.isNotEmpty()) entryDao.insertAllIgnore(inheritWordColors(toInsert))
    }

    /**
     * 새로 수확되는 말이 **연결된 필드에서 이미 색을 정한 말이면 그 색을 물려받는다** (2026.12.05).
     *
     * 짝은 같은 기본 필드에서 나온 필드 전체가 한 벌을 쓴다(사용자 확정) — 한 세계관에서 `금발`을
     * 정해 두었는데 다른 세계관에 처음 `금발`이 적히면, 그 세계관에서도 같은 색이어야 한다.
     * 정할 때 퍼뜨리는 것([setWordColor])은 *이미 있는* 말에만 닿으므로 이 자리가 나머지를 덮는다.
     */
    private suspend fun inheritWordColors(entries: List<FieldValueEntry>): List<FieldValueEntry> {
        val fields = fieldDao.getAllFieldsAllTypes()
        val groups = entries.map { it.fieldDefinitionId }.distinct().associateWith { id ->
            fields.firstOrNull { it.id == id }?.let { ColorWordLinks.linkedFieldIds(it, fields) }.orEmpty()
        }
        val linkedIds = groups.values.flatten().distinct()
        if (linkedIds.isEmpty()) return entries
        val colored = SqlInChunks.flat(linkedIds) { entryDao.getForFields(it) }
            .filter { com.novelcharacter.app.util.color.ColorNames.wordColor(it) != null }
        if (colored.isEmpty()) return entries
        return entries.map { entry ->
            val inherited = ColorWordLinks.inheritedColor(entry.value, groups[entry.fieldDefinitionId].orEmpty(), colored)
            if (inherited != null) entry.copy(colorCode = inherited) else entry
        }
    }

    /** [setWordColor]의 결과 — 이 필드 말고도 몇 개 필드(세계관)에 함께 적었는가. */
    data class WordColorResult(val updatedEntries: Int, val otherFields: Int)

    /**
     * **말에 색을 짝짓거나(코드) 짝을 푼다(null)** — 그 필드와, 같은 기본 필드에서 나온 다른 필드의
     * **같은 말**에 함께 적는다(사용자 확정 2026.12.05: 짝은 같은 필드 전체가 한 벌).
     *
     * 캐릭터 값은 건드리지 않는다 — 글자는 그대로이고 읽는 법만 바뀐다. 다른 필드에 아직 그 말이
     * 없으면 새로 만들지 않는다(값 목록과 자동완성을 어지럽히지 않는다) — 나중에 적히면 수확이
     * 물려받는다([inheritWordColors]).
     */
    suspend fun setWordColor(fd: FieldDefinition, entry: FieldValueEntry, colorCode: String?): WordColorResult {
        val code = colorCode?.trim()?.takeIf { it.isNotEmpty() }
        require(code == null || com.novelcharacter.app.util.color.ColorValue.exactRgb(code) != null) { "not a color code: $code" }
        return db.withTransaction {
            val fields = fieldDao.getAllFieldsAllTypes()
            val linked = ColorWordLinks.linkedFieldIds(fd, fields)
            val now = System.currentTimeMillis()
            val targets = SqlInChunks.flat(linked) { entryDao.getForFields(it) }
                .filter { it.id == entry.id || ColorWordLinks.sameWord(it, entry.value) }
                .filter { it.colorCode != code }
                .map { it.copy(colorCode = code, updatedAt = now) }
            if (targets.isNotEmpty()) entryDao.updateAll(targets)
            WordColorResult(targets.size, targets.map { it.fieldDefinitionId }.distinct().count { it != fd.id })
        }
    }

    // ===== usageCount 재계산 (diff-only) =====

    /** 필드의 usageCount를 실제 값 기준으로 재계산. 변한 행만 UPDATE — 무변화면 0건 쓰기. */
    suspend fun recountUsage(fieldDefId: Long) = safely("recountUsage") {
        recountUsageOrThrow(fieldDefId)
    }

    /** 백필/임포트용 throwing 변형 */
    suspend fun recountUsageOrThrow(fieldDefId: Long) = recountUsageForFieldsOrThrow(listOf(fieldDefId))

    /**
     * 여러 필드의 usageCount를 한 번에 재계산 — **집계 구현은 이것 하나**다.
     *
     * 필드마다 [recountUsageOrThrow]를 부르면 필드 수 × 4쿼리가 되므로, 엔트리·필드정의·값을
     * IN 청크로 묶어 읽는다(36필드 세계관에서 144쿼리 → 4쿼리 남짓). 읽는 행 수 자체는 같으므로
     * 이 배치는 쿼리 왕복만 줄인다 — 지연 문제는 [scheduleRecount]가 따로 맡는다.
     */
    suspend fun recountUsageForFieldsOrThrow(fieldDefIds: Collection<Long>) {
        val ids = fieldDefIds.distinct()
        if (ids.isEmpty()) return
        val entriesByField = SqlInChunks.flat(ids) { entryDao.getForFields(it) }
            .groupBy { it.fieldDefinitionId }
        // 엔트리가 없는 필드는 셀 대상이 없다 — 값 조회에서도 빼 불필요한 스캔을 없앤다.
        val targetIds = entriesByField.keys.toList()
        if (targetIds.isEmpty()) return

        val defsById = SqlInChunks.flat(targetIds) { fieldDao.getFieldsByIds(it) }
            .associateBy { it.id }
        val charValuesByField = SqlInChunks.flat(targetIds) { charValueDao.getValuesByFieldDefs(it) }
            .groupBy { it.fieldDefinitionId }
        val eventValuesByField = SqlInChunks.flat(targetIds) { eventValueDao.getValuesByFieldDefs(it) }
            .groupBy { it.fieldDefinitionId }
        // 종류가 셋이므로 세 표를 모두 센다 — 한 표를 빠뜨리면 그 종류의 usageCount가 영원히
        // 0이고 '미사용 정리'가 살아 있는 값을 지우자고 권한다(R-29 · B-60과 같은 부류).
        val novelValuesByField = SqlInChunks.flat(targetIds) { novelValueDao.getValuesByFieldDefs(it) }
            .groupBy { it.fieldDefinitionId }

        val changed = mutableListOf<FieldValueEntry>()
        for (fieldId in targetIds) {
            val fd = defsById[fieldId] ?: continue
            val entries = entriesByField[fieldId] ?: continue
            val raw = charValuesByField[fieldId].orEmpty().map { it.value } +
                eventValuesByField[fieldId].orEmpty().map { it.value } +
                novelValuesByField[fieldId].orEmpty().map { it.value }
            changed.addAll(recountedEntries(fd, entries, raw))
        }
        // 이 자리만 성격이 다르다 — `updateAll`은 `@Update`라 **IN 절이 아니라 문장 묶음**이고,
        // 나누는 이유도 바인드 변수가 아니라 한 번에 실리는 문장 수다. 그럼에도 같은 통로를
        // 지나는 것은 나누는 규칙이 같고(상한 아래로), 한 덩이면 원본을 그대로 넘겨 사본이
        // 아예 없기 때문이다. 이 구별을 적어 두는 것은 다음 사람이 다시 캐지 않게 하기 위함이다.
        if (changed.isNotEmpty()) SqlInChunks.each(changed) { entryDao.updateAll(it) }
    }

    // ===== 재집계 예약 (수확과 같은 축으로 묶는다) =====

    /**
     * 수확이 건드린 필드의 재집계를 **예약**한다.
     *
     * **왜 이 자리에 있나:** 종전에는 수확(캐릭터 저장마다)과 집계(앱 1회 백필·엑셀 임포트·
     * 해당 필드의 라이브러리 화면 진입)가 **서로 다른 축**에서 돌았다. 그래서 저장으로 새로
     * 들어온 값은 `usageCount = 0`인 채 남았고, 실측에서 482엔트리 중 318(66%)이 0인데
     * 그 값이 전부 실제 데이터에 있는 상태가 됐다(U-0). 수확 뒤에 집계가 **반드시** 따라오게 해
     * 축을 하나로 합친다.
     *
     * **왜 즉시 하지 않나:** 수확 훅은 상위 저장 트랜잭션 안에서 불릴 수 있고
     * (`CharacterRepository.saveAllFieldValues`의 주석 참조), 재집계는 필드당 전량 스캔이라
     * 큰 세계관·많은 캐릭터에서 쓰기 트랜잭션을 오래 붙든다.
     * **미루되 건너뛰지 않는다** — 예약은 큐에 남아 반드시 실행되고, 조건부로 생략하지 않는다
     * (조건부 집계가 곧 지금 고치는 결함이다). 지금 정확한 수치가 필요한 읽기 경로는
     * [awaitPendingRecounts]로 큐가 빌 때까지 기다린다.
     */
    private fun scheduleRecount(fieldDefIds: Collection<Long>) {
        if (fieldDefIds.isEmpty()) return
        synchronized(pendingRecountFields) {
            pendingRecountFields.addAll(fieldDefIds)
            if (recountJob?.isActive == true) return
            recountJob = recountScope.launch { drainRecountQueue() }
        }
    }

    private suspend fun drainRecountQueue() {
        while (true) {
            val batch = synchronized(pendingRecountFields) {
                if (pendingRecountFields.isEmpty()) {
                    // 큐를 비운 것과 일꾼을 놓는 것을 **같은 잠금 안에서** 한다 —
                    // 따로 하면 그 사이에 들어온 예약이 "일꾼이 살아 있다"고 오판돼 유실된다.
                    recountJob = null
                    return
                }
                val copy = pendingRecountFields.toList()
                pendingRecountFields.clear()
                copy
            }
            // **트랜잭션 안에서 센다** — 이 배치는 저장 훅이 예약한 것이고, 그 훅은 상위 저장
            // 트랜잭션 **안에서** 불릴 수 있다(`CharacterRepository.saveAllFieldValues`).
            // 트랜잭션 밖에서 그냥 읽으면 아직 커밋되지 않은 저장의 **이전 데이터**를 세어
            // 옛 수치를 그대로 다시 써 넣고, 그 뒤 커밋이 일어나도 재집계를 다시 부르는 것이 없다
            // — 고치려던 결함이 경합의 형태로 되살아난다.
            // Room이 이 블록을 쓰기 트랜잭션 뒤로 직렬화해 주므로 커밋된 데이터만 센다.
            //
            // 불변식: [awaitPendingRecounts]를 **트랜잭션 안에서 부르지 않는다** — 부르면
            // 그 트랜잭션이 자기 뒤에 줄 선 이 블록을 기다려 교착한다. 현재 호출부(라이브러리
            // 화면 요약·정리 다이얼로그)는 모두 트랜잭션 밖의 UI 경로다.
            safely("recountUsageForFields") {
                db.withTransaction { recountUsageForFieldsOrThrow(batch) }
            }
        }
    }

    /**
     * 예약된 재집계가 끝날 때까지 기다린다 — **수치를 읽기 전에** 부른다.
     *
     * 라이브러리 화면의 '미사용 N'이나 정리 대상 건수는 화면이 그 수를 말하기 전에 맞아야 한다.
     * fire-and-forget 갱신에는 happens-before 간선이 없어 화면이 옛 수치를 먼저 보여 줄 수 있다.
     */
    suspend fun awaitPendingRecounts() {
        while (true) {
            val job: Job = synchronized(pendingRecountFields) {
                if (pendingRecountFields.isEmpty() && recountJob == null) return
                recountJob
            } ?: return
            job.join()
        }
    }

    // ===== 큐레이션 =====

    suspend fun previewColorSlotEdit(
        field: FieldDefinition, edits: com.novelcharacter.app.util.color.ColorSlotEdits
    ): com.novelcharacter.app.util.color.ColorSlotEdits.Preview = db.withTransaction {
        val saved = requireNotNull(fieldDao.getFieldById(field.id))
        check(saved == field)
        val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(saved.config)
        val impact = inspectColorSlotValues(saved, edits)
        com.novelcharacter.app.util.color.ColorSlotEdits.Preview(
            edits, mode.slots, impact.renamed, impact.detached, impact.signature
        )
    }

    /** Called inside the transaction that saves the updated field definition. */
    suspend fun propagateColorSlotEdit(
        old: FieldDefinition, updated: FieldDefinition,
        preview: com.novelcharacter.app.util.color.ColorSlotEdits.Preview
    ): Boolean {
        val rewrites = planColorSlotRewrites(old, updated, preview) ?: return false
        // 짝은 값을 다시 쓰기 **전에** 계획한다 — 보이던 키가 바꾸기 전 값에서 나와야 한다(4-1).
        val swap = planColorOverrideSlotSwap(old, preview.edits)
        if (!applyColorSlotRewrites(old, rewrites)) return false
        return swap == null || applyColorOverrideSwap(swap)
    }

    /**
     * 칸 이름 바꿈에 주인의 색이 따라가는 계획(설계 4-1·4-2·4-3) — 바꾸기 **전에**, 같은 트랜잭션 안에서 부를 것.
     * 옮길 짝이 없으면 null. 결과는 [applyColorOverrideSwap]로 쓰고, 백업에는 [ColorOverrideSwap.reversed]를 담는다.
     *
     * - 칸이 바뀐 이름인 짝(쉬는 짝 포함)을 같은 말의 새 칸으로. 지운 칸의 짝은 그대로 쉰다.
     * - 겹치면 보이는 짝, 둘 다 보이면 옮겨 오는 짝이 이긴다. 진 짝은 swap의 remove에 담겨 되돌리기로 돌아온다.
     * - 다시 쓰기가 손대지 않는 이력(가리지 못한 미분류 캐릭터)에 옛 칸이 남는 캐릭터는 옮기지 않고 복사한다.
     */
    internal suspend fun planColorOverrideSlotSwap(
        field: FieldDefinition, edits: com.novelcharacter.app.util.color.ColorSlotEdits
    ): com.novelcharacter.app.data.model.ColorOverrideSwap? {
        if (field.fieldType != com.novelcharacter.app.data.model.FieldType.COLOR || edits.renamed.isEmpty()) return null
        val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
        if (mode != com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS) return null
        val oldSlots = edits.renamed.keys.mapTo(HashSet()) { com.novelcharacter.app.data.model.ColorOverrideKeys.slot(it) }
        val renamed = edits.renamed.entries.associate {
            com.novelcharacter.app.data.model.ColorOverrideKeys.slot(it.key) to it.value
        }
        val charPairs = db.characterColorOverrideDao().getByField(field.id).filter { it.slot in oldSlots }
        val eventPairs = db.eventColorOverrideDao().getByField(field.id).filter { it.slot in oldSlots }
        val novelPairs = db.novelColorOverrideDao().getByField(field.id).filter { it.slot in oldSlots }
        if (charPairs.isEmpty() && eventPairs.isEmpty() && novelPairs.isEmpty()) return null

        val remainsFor: Set<Long> = if (charPairs.isEmpty()) emptySet() else
            scanStateChanges(field).untouched
                .filter { change ->
                    com.novelcharacter.app.util.color.ColorValue.parseList(change.newValue, mode)
                        .any { com.novelcharacter.app.data.model.ColorOverrideKeys.slot(it.slot) in oldSlots }
                }
                .mapTo(HashSet()) { it.characterId }
        val now = System.currentTimeMillis()

        suspend fun <R : com.novelcharacter.app.data.model.ColorOverrideRow> planOwners(
            pairs: List<R>, all: suspend (Long) -> List<R>, value: suspend (Long) -> String?,
            remains: (Long) -> Boolean, copy: (R, ColorOverrideMoves.Key) -> R
        ): Pair<List<R>, List<R>> {
            val remove = ArrayList<R>()
            val put = ArrayList<R>()
            for (ownerId in pairs.map { it.ownerId }.distinct()) {
                val plan = ColorOverrideMoves.plan(
                    all(ownerId).filter { it.fieldDefinitionId == field.id },
                    ColorOverrideMoves.Move.slot(renamed, ColorOverrideMoves.visibleKeys(value(ownerId), mode), remains(ownerId)),
                    copy
                )
                remove.addAll(plan.deletes)
                put.addAll(plan.inserts)
            }
            return remove to put
        }

        val (cRemove, cPut) = planOwners(
            charPairs, { db.characterColorOverrideDao().getByOwner(it) }, { charValueDao.getValue(it, field.id)?.value },
            { it in remainsFor }
        ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, updatedAt = now) }
        val (eRemove, ePut) = planOwners(
            eventPairs, { db.eventColorOverrideDao().getByOwner(it) }, { eventValueDao.getValue(it, field.id)?.value },
            { false }
        ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, updatedAt = now) }
        val (nRemove, nPut) = planOwners(
            novelPairs, { db.novelColorOverrideDao().getByOwner(it) }, { novelValueDao.getValue(it, field.id)?.value },
            { false }
        ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, updatedAt = now) }

        return com.novelcharacter.app.data.model.ColorOverrideSwap(
            remove = com.novelcharacter.app.data.model.ColorOverrideRows(cRemove, eRemove, nRemove),
            put = com.novelcharacter.app.data.model.ColorOverrideRows(cPut, ePut, nPut)
        ).takeIf { !it.isEmpty }
    }

    /** [swap]을 지금 쓸 수 있는가 — remove의 행이 그 색 그대로 있고, put에만 있는 키가 비어 있다. */
    internal suspend fun canApplyColorOverrideSwap(swap: com.novelcharacter.app.data.model.ColorOverrideSwap): Boolean {
        val remove = swap.remove
        val put = swap.put
        val c = db.characterColorOverrideDao()
        val e = db.eventColorOverrideDao()
        val n = db.novelColorOverrideDao()
        @Suppress("SENSELESS_COMPARISON")
        fun bad(r: com.novelcharacter.app.data.model.ColorOverrideRow?) =
            r == null || r.slot == null || r.wordKey == null || r.colorCode == null
        for (r in remove?.characters.orEmpty()) {
            if (bad(r) || c.get(r.characterId, r.fieldDefinitionId, r.slot, r.wordKey)?.colorCode != r.colorCode) return false
        }
        for (r in remove?.events.orEmpty()) {
            if (bad(r) || e.get(r.eventId, r.fieldDefinitionId, r.slot, r.wordKey)?.colorCode != r.colorCode) return false
        }
        for (r in remove?.novels.orEmpty()) {
            if (bad(r) || n.get(r.novelId, r.fieldDefinitionId, r.slot, r.wordKey)?.colorCode != r.colorCode) return false
        }
        val removedChars = remove?.characters.orEmpty().mapTo(HashSet()) { listOf(it.characterId, it.fieldDefinitionId, it.slot, it.wordKey) }
        val removedEvents = remove?.events.orEmpty().mapTo(HashSet()) { listOf(it.eventId, it.fieldDefinitionId, it.slot, it.wordKey) }
        val removedNovels = remove?.novels.orEmpty().mapTo(HashSet()) { listOf(it.novelId, it.fieldDefinitionId, it.slot, it.wordKey) }
        for (r in put?.characters.orEmpty()) {
            if (bad(r)) return false
            if (listOf(r.characterId, r.fieldDefinitionId, r.slot, r.wordKey) !in removedChars &&
                c.get(r.characterId, r.fieldDefinitionId, r.slot, r.wordKey) != null) return false
        }
        for (r in put?.events.orEmpty()) {
            if (bad(r)) return false
            if (listOf(r.eventId, r.fieldDefinitionId, r.slot, r.wordKey) !in removedEvents &&
                e.get(r.eventId, r.fieldDefinitionId, r.slot, r.wordKey) != null) return false
        }
        for (r in put?.novels.orEmpty()) {
            if (bad(r)) return false
            if (listOf(r.novelId, r.fieldDefinitionId, r.slot, r.wordKey) !in removedNovels &&
                n.get(r.novelId, r.fieldDefinitionId, r.slot, r.wordKey) != null) return false
        }
        return true
    }

    /** [swap]을 쓴다 — 낡았으면 아무것도 쓰지 않고 false. 트랜잭션 안에서 부를 것. */
    internal suspend fun applyColorOverrideSwap(swap: com.novelcharacter.app.data.model.ColorOverrideSwap): Boolean {
        if (!canApplyColorOverrideSwap(swap)) return false
        val c = db.characterColorOverrideDao()
        val e = db.eventColorOverrideDao()
        val n = db.novelColorOverrideDao()
        for (rows in listOfNotNull(swap.remove, swap.put)) {
            for (r in rows.characters.orEmpty()) c.delete(r.characterId, r.fieldDefinitionId, r.slot, r.wordKey)
            for (r in rows.events.orEmpty()) e.delete(r.eventId, r.fieldDefinitionId, r.slot, r.wordKey)
            for (r in rows.novels.orEmpty()) n.delete(r.novelId, r.fieldDefinitionId, r.slot, r.wordKey)
        }
        swap.put?.characters?.takeIf { it.isNotEmpty() }?.let { rows -> c.upsertAll(rows.map { it.copy(id = 0) }) }
        swap.put?.events?.takeIf { it.isNotEmpty() }?.let { rows -> e.upsertAll(rows.map { it.copy(id = 0) }) }
        swap.put?.novels?.takeIf { it.isNotEmpty() }?.let { rows -> n.upsertAll(rows.map { it.copy(id = 0) }) }
        return true
    }

    internal suspend fun planColorSlotRewrites(
        old: FieldDefinition, updated: FieldDefinition,
        preview: com.novelcharacter.app.util.color.ColorSlotEdits.Preview
    ): List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>? {
        val before = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(old.config)
        val after = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(updated.config)
        if (before.slots != preview.originalSlots || !before.slots.containsAll(preview.edits.renamed.keys) ||
            !before.slots.containsAll(preview.edits.removed) || !after.slots.containsAll(preview.edits.renamed.values)
        ) return null
        val impact = inspectColorSlotValues(old, preview.edits)
        if (impact.renamed != preview.renamed || impact.detached != preview.detached ||
            impact.signature != preview.valueSignature) return null
        return impact.rewrites
    }

    private data class ColorSlotImpact(
        val renamed: Int, val detached: Int, val signature: String,
        val rewrites: List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>
    )

    private suspend fun inspectColorSlotValues(
        field: FieldDefinition, edits: com.novelcharacter.app.util.color.ColorSlotEdits
    ): ColorSlotImpact {
        var renamed = 0
        var detached = 0
        val affected = sortedMapOf<String, String>()
        val rewrites = ArrayList<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>()
        visitColorValueRows(field) { key, _, value, _ ->
            val result = edits.apply(value)
            renamed += result.renamedCount
            detached += result.detachedCount
            if (result.renamedCount != 0 || result.detachedCount != 0) affected[key] = value
            if (result.value != value) {
                rewrites.add(com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite(key, value, result.value))
            }
        }
        // Keep the preview small enough for FragmentResult even when it affects a large world.
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        for ((key, value) in affected) {
            digest.update(("${key.length}:$key${value.length}:$value").toByteArray(Charsets.UTF_8))
        }
        return ColorSlotImpact(renamed, detached, android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP), rewrites)
    }

    /** Verify every target inside the caller's transaction before touching any row. */
    internal suspend fun applyColorSlotRewrites(
        field: FieldDefinition, rewrites: List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>
    ): Boolean {
        val writes = prepareColorSlotRewrites(field, rewrites) ?: return false
        for (write in writes) write()
        return true
    }

    internal suspend fun canApplyColorSlotRewrites(
        field: FieldDefinition, rewrites: List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>
    ): Boolean = prepareColorSlotRewrites(field, rewrites) != null

    private suspend fun prepareColorSlotRewrites(
        field: FieldDefinition, rewrites: List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>
    ): List<suspend () -> Unit>? {
        if (rewrites.isEmpty()) return emptyList()
        val pending = rewrites.associateBy { it.rowKey }
        if (pending.size != rewrites.size) return null
        val writes = ArrayList<suspend () -> Unit>(pending.size)
        visitColorValueRows(field) { key, legacyKey, value, save ->
            val rewrite = pending[key] ?: pending[legacyKey] ?: return@visitColorValueRows
            if (value == rewrite.before) writes.add { save(rewrite.after) }
        }
        return writes.takeIf { it.size == pending.size }
    }

    /**
     * 키는 값 행의 id가 아니라 "주인"이다. 캐릭터 저장(replaceAllByCharacter)은 값 행을 지우고 새 id로 다시 넣으므로
     * 행 id를 키로 삼으면 이름 바꾸기 백업이 영영 복원 불가(STALE_COLOR_SLOT_VALUES)가 된다. 필드는 호출마다 하나이고
     * (주인, 필드)는 유일 색인이라 주인 id만으로 한 행이 정해진다. 덮어쓰기 전 "before 값 일치" 검사는 그대로 둔다.
     * 두 번째 키(행 id)는 옛 백업을 읽기 위한 것이다. 이력 행은 저장 때 다시 넣지 않으므로 id가 곧 주인이다.
     */
    private suspend fun visitColorValueRows(
        field: FieldDefinition, visit: suspend (String, String, String, suspend (String) -> Unit) -> Unit
    ) {
        for (row in charValueDao.getValuesByFieldDef(field.id)) {
            visit("character-of/${row.characterId}", "character/${row.id}", row.value) { charValueDao.update(row.copy(value = it)) }
        }
        for (row in novelValueDao.getValuesByFieldDef(field.id)) {
            visit("novel-of/${row.novelId}", "novel/${row.id}", row.value) { novelValueDao.update(row.copy(value = it)) }
        }
        for (row in eventValueDao.getValuesByFieldDef(field.id)) {
            visit("event-of/${row.eventId}", "event/${row.id}", row.value) { eventValueDao.update(row.copy(value = it)) }
        }
        for (row in scanStateChanges(field).changes) {
            visit("history/${row.id}", "history/${row.id}", row.newValue) { stateChangeDao.update(row.copy(newValue = it)) }
        }
    }

    /**
     * **자동 색 기억 채우기** — 저장된 색상 값 전부(값 목록·캐릭터·작품·사건·이력)를 훑어, 사전이 답하는 말을
     * 기억하게 한다(설계 `docs/color_name_memory_design_2026-12.md` 3장). 화면에 한 번도 그리지 않은 말도
     * 업데이트로 사전이 바뀌기 **전에** 기억해 두기 위함이다. 앱을 켤 때와 가져오기 뒤에 돈다.
     *
     * 기억은 [dictionary]의 이름 조회가 한다 — 여기는 그 조회를 값마다 한 번씩 부르기만 한다. 말의 색(값 목록의
     * '색')이 붙은 말은 사전에 묻지 않으므로 기억하지 않는다(사용자가 정한 색이 이미 저장돼 있다).
     */
    suspend fun rememberColorNames(dictionary: com.novelcharacter.app.util.color.ColorDictionary) {
        for (field in fieldDao.getAllFieldsAllTypes().filter { it.fieldType == com.novelcharacter.app.data.model.FieldType.COLOR }) {
            val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
            val entries = entryDao.getByField(field.id)
            val ownNames = com.novelcharacter.app.util.color.ColorNames.owned(entries)
            val seen = HashSet<String>()
            fun ask(raw: String) {
                for (token in com.novelcharacter.app.util.color.ColorValue.parseList(raw, mode)) {
                    if (!seen.add(token.raw.trim())) continue
                    com.novelcharacter.app.util.color.ColorValue.parse(token.raw) { name ->
                        ownNames[com.novelcharacter.app.util.color.ColorNames.key(name)] ?: dictionary.named(name)?.entry?.rgb
                    }
                }
            }
            for (entry in entries) ask(entry.value)
            visitColorValueRows(field) { _, _, value, _ -> ask(value) }
        }
    }

    data class ColorPackImpact(val tokenCount: Int, val characterCount: Int, private val signature: List<String>)

    suspend fun colorPackImpact(
        dictionary: com.novelcharacter.app.util.color.ColorDictionary,
        removedId: String
    ): ColorPackImpact = db.withTransaction {
        scanColorPackImpact(dictionary, removedId, apply = false)
    }

    /** Recheck the exact rows shown for confirmation before replacing any color name. */
    suspend fun preserveColorNamesBeforePackRemoval(
        dictionary: com.novelcharacter.app.util.color.ColorDictionary,
        removedId: String,
        expected: ColorPackImpact
    ): Boolean = db.withTransaction {
        if (scanColorPackImpact(dictionary, removedId, apply = false) != expected) return@withTransaction false
        scanColorPackImpact(dictionary, removedId, apply = true)
        true
    }

    private suspend fun scanColorPackImpact(
        dictionary: com.novelcharacter.app.util.color.ColorDictionary, removedId: String, apply: Boolean
    ): ColorPackImpact {
        var total = 0
        val characterIds = HashSet<Long>()
        val signature = ArrayList<String>()
        val replacementsByField = linkedMapOf<Long, MutableSet<String>>()
        val survivingIds = dictionary.packs.asSequence().map { it.id }.filter { it != removedId }.toSet()
        for (field in fieldDao.getAllFieldsAllTypes().filter { it.fieldType == com.novelcharacter.app.data.model.FieldType.COLOR }) {
            val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
            val ownNames = com.novelcharacter.app.util.color.ColorNames.owned(entryDao.getByField(field.id))
            val known = HashMap<String, Int?>()
            fun lookup(raw: String, exclude: Boolean): com.novelcharacter.app.util.color.ColorValue =
                com.novelcharacter.app.util.color.ColorValue.parse(raw) { text ->
                    val mine = ownNames[com.novelcharacter.app.util.color.ColorNames.key(text)]
                    mine ?: dictionary.named(text, if (exclude) survivingIds else null)?.entry?.rgb
                }
            fun replacement(raw: String): Int? {
                if (known.containsKey(raw)) return known[raw]
                val before = lookup(raw, false) as? com.novelcharacter.app.util.color.ColorValue.Approximate
                val after = lookup(raw, true) as? com.novelcharacter.app.util.color.ColorValue.Approximate
                val replace = before?.rgb?.takeIf { it != after?.rgb || before.family != after?.family }
                known[raw] = replace
                return replace
            }
            // 주인의 색(설계 5장 — rev 4): 짝이 있는 토큰은 묶음을 빼도 읽기가 같으므로 말이 그대로 남는다.
            // 코드로 바꾸면 코드가 최우선이라 사용자가 고른 짝이 영영 가려진다. 읽기 규칙은 ColorResolution과 같다
            // (칸 방식이 아니면 칸 이름 붙은 짝은 쉬고, 읽을 수 없는 코드의 짝은 없는 것과 같다).
            fun ownedKeys(rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>): Set<Triple<Long, String, String>> =
                rows.asSequence()
                    .filter { mode == com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS || it.slot.isEmpty() }
                    .filter { com.novelcharacter.app.util.color.ColorValue.exactRgb(it.colorCode) != null }
                    .mapTo(HashSet()) { Triple(it.ownerId, it.slot, it.wordKey) }
            val charOwned = ownedKeys(db.characterColorOverrideDao().getByField(field.id))
            val novelOwned = ownedKeys(db.novelColorOverrideDao().getByField(field.id))
            val eventOwned = ownedKeys(db.eventColorOverrideDao().getByField(field.id))
            fun rewrite(
                raw: String, key: String, characterId: Long? = null, history: Boolean = false,
                owned: Set<Triple<Long, String, String>> = emptySet(), ownerId: Long? = null
            ): String? {
                val parts = com.novelcharacter.app.util.color.ColorValue.parseList(raw, mode)
                val mapped = parts.map { part ->
                    if (ownerId != null) {
                        val slot = if (mode == com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS) {
                            com.novelcharacter.app.data.model.ColorOverrideKeys.slot(part.slot)
                        } else ""
                        val word = com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(part.raw)
                        if (Triple(ownerId, slot, word) in owned) return@map part
                    }
                    val rgb = replacement(part.raw) ?: return@map part
                    total++
                    characterId?.let(characterIds::add)
                    val code = com.novelcharacter.app.util.color.ColorValue.format(rgb)
                    if (apply && !history) replacementsByField.getOrPut(field.id) { linkedSetOf() }.add(code)
                    part.copy(raw = code)
                }
                if (parts == mapped) return null
                val next = com.novelcharacter.app.util.color.ColorValue.joinList(mapped, mode)
                signature.add(field.id.toString() + " " + key + " " + raw.length + " " + raw + next)
                return next
            }
            for (row in charValueDao.getValuesByFieldDef(field.id)) {
                val next = rewrite(row.value, "character " + row.id, row.characterId, owned = charOwned, ownerId = row.characterId)
                if (apply && next != null) charValueDao.update(row.copy(value = next))
            }
            for (row in novelValueDao.getValuesByFieldDef(field.id)) {
                val next = rewrite(row.value, "novel " + row.id, owned = novelOwned, ownerId = row.novelId)
                if (apply && next != null) novelValueDao.update(row.copy(value = next))
            }
            for (row in eventValueDao.getValuesByFieldDef(field.id)) {
                val next = rewrite(row.value, "event " + row.id, owned = eventOwned, ownerId = row.eventId)
                if (apply && next != null) eventValueDao.update(row.copy(value = next))
            }
            for (row in scanStateChanges(field).changes) {
                // 이력은 캐릭터의 짝을 쓴다(11장 ①).
                val next = rewrite(
                    row.newValue, "history " + row.id, row.characterId, history = true,
                    owned = charOwned, ownerId = row.characterId
                )
                if (apply && next != null) stateChangeDao.update(row.copy(newValue = next))
            }
        }
        if (replacementsByField.isNotEmpty()) {
            insertNewTokens(replacementsByField)
            recountUsageForFieldsOrThrow(replacementsByField.keys)
        }
        return ColorPackImpact(total, characterIds.size, signature.sorted())
    }

    /** Save names for colors that actually reached storage in this form transaction. */
    internal suspend fun saveColorNames(characterId: Long, edits: Map<Long, Map<String, String>>) {
        for ((fieldId, labels) in edits) {
            val field = fieldDao.getFieldById(fieldId) ?: continue
            if (field.fieldType != com.novelcharacter.app.data.model.FieldType.COLOR) continue
            val value = charValueDao.getValue(characterId, fieldId)?.value ?: continue
            val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
            val entries = entryDao.getByField(fieldId).toMutableList()
            for (token in com.novelcharacter.app.util.color.ColorValue.parseList(value, mode).map { it.raw.trim() }.distinct()) {
                val rgb = com.novelcharacter.app.util.color.ColorValue.exactRgb(token) ?: continue
                val label = labels[com.novelcharacter.app.util.color.ColorValue.format(rgb)] ?: continue
                // A historical alias can be a different exact color. Names belong to the RGB value.
                val existing = entries.firstOrNull { it.value == token }
                    ?: entries.firstOrNull { com.novelcharacter.app.util.color.ColorValue.exactRgb(it.value) == rgb }
                if (existing == null) {
                    if (label.isBlank()) continue
                    val entry = FieldValueEntry(
                        fieldDefinitionId = fieldId, value = token, displayLabel = label,
                        source = FieldValueEntry.SOURCE_MANUAL
                    )
                    entries.add(entry.copy(id = entryDao.insert(entry)))
                } else if (existing.displayLabel != label) {
                    val updated = existing.copy(displayLabel = label, updatedAt = System.currentTimeMillis())
                    entryDao.update(updated)
                    entries[entries.indexOf(existing)] = updated
                }
            }
        }
    }

    sealed class AddResult {
        data class Added(val entry: FieldValueEntry) : AddResult()
        /** 이미 canonical 또는 별칭으로 존재 */
        data class Duplicate(val conflictWith: FieldValueEntry, val asAlias: Boolean) : AddResult()
        object BlankValue : AddResult()
    }

    suspend fun addEntry(
        fieldDefId: Long,
        value: String,
        displayLabel: String = "",
        category: String = "",
        description: String = "",
        source: String = FieldValueEntry.SOURCE_MANUAL
    ): AddResult {
        val token = value.trim()
        if (token.isEmpty()) return AddResult.BlankValue
        val existing = entryDao.getByField(fieldDefId)
        conflictOf(existing, token, excludeId = null)?.let { (entry, asAlias) ->
            return AddResult.Duplicate(entry, asAlias)
        }
        val entry = FieldValueEntry(
            fieldDefinitionId = fieldDefId,
            value = token,
            displayLabel = displayLabel.trim(),
            category = category.trim(),
            description = description.trim(),
            source = source
        )
        return AddResult.Added(entry.copy(id = entryDao.insert(entry)))
    }

    /**
     * 필드 생성 창의 **값 사전 등록**분을 한 번에 등재한다 — 필드 관리·작품 편집·사건 편집 공용.
     *
     * 종전에는 같은 일을 두 곳이 각자 했고 **실패 처리가 갈렸다**(한쪽은 고지, 한쪽은 무음).
     * 여기로 모으면서 정책을 하나로 정한다: **개별 값의 실패는 전체를 실패로 만들지 않는다.**
     * 필드는 이미 만들어졌으므로 실패로 보고하면 사용자가 필드가 안 생긴 줄 안다.
     * 대신 **등재하지 못한 수를 돌려주어** 호출부가 고지할 수 있게 한다(무음 유실 금지).
     *
     * @return 등재 시도 수와 실패 수. 지원하지 않는 타입이거나 적은 값이 없으면 둘 다 0이다.
     */
    suspend fun registerInitialValues(
        fieldDefId: Long,
        field: FieldDefinition,
        raw: String
    ): InitialValueOutcome {
        val staged = InitialFieldValues.parse(raw, field)
        if (staged.isEmpty()) return InitialValueOutcome(0, 0)
        var failed = 0
        for (value in staged) {
            val ok = runCatching { addEntry(fieldDefId, value) }.getOrNull()
            // Duplicate는 실패가 아니다 — 이미 있는 값을 또 적은 것뿐이다.
            if (ok == null) failed++
        }
        return InitialValueOutcome(staged.size, failed)
    }

    /** [registerInitialValues]의 결과 — 실패분을 고지하려면 호출부가 이 수를 쓴다. */
    data class InitialValueOutcome(val attempted: Int, val failed: Int)

    sealed class UpdateResult {
        object Updated : UpdateResult()
        /** 추가하려는 별칭이 다른 엔트리의 canonical/별칭과 충돌 */
        data class AliasConflict(val alias: String, val conflictWith: FieldValueEntry) : UpdateResult()
    }

    /** 메타데이터(라벨·카테고리·설명·별칭·숨김) 갱신 — value 변경은 renameValue로만. */
    suspend fun updateEntry(entry: FieldValueEntry): UpdateResult {
        val others = entryDao.getByField(entry.fieldDefinitionId).filter { it.id != entry.id }
        val aliases = entry.aliases().filter { it != entry.value }
        for (alias in aliases) {
            conflictOf(others, alias, excludeId = entry.id)?.let { (conflict, _) ->
                return UpdateResult.AliasConflict(alias, conflict)
            }
        }
        entryDao.update(
            entry.copy(
                aliasesJson = FieldValueEntry.aliasesToJson(aliases),
                updatedAt = System.currentTimeMillis()
            )
        )
        return UpdateResult.Updated
    }

    data class PropagationReport(
        val characterValues: Int = 0,
        val eventValues: Int = 0,
        val stateChanges: Int = 0,
        /** 토큰은 같지만 공백 배치가 표준화된 행 수 (별도 고지용) */
        val whitespaceNormalized: Int = 0,
        val configUpdated: Boolean = false,
        val affectedCharacterIds: List<Long> = emptyList(),
        val snapshottedCharacters: Int = 0,
        /** 작품 필드값 행 수 (확-3) — 종류가 늘면 합계에도 함께 들어와야 한다 */
        val novelValues: Int = 0,
        /**
         * **가리지 못해 손대지 않은 미분류 캐릭터** (B-13 · [UnassignedHistoryScope]).
         *
         * 이력 행 하나만으로는 그것이 어느 세계관의 것인지 알 수 없어 옮기지 않은 몫이다.
         * **유실이 아니다** — 그대로 살아 있고 옛 표기를 든다. 다만 조용히 넘기지 않는다.
         * [total]에 넣지 않는 것이 요점이다: 그 수는 *바뀐 것*을 세는 칸이고 이쪽은 *안 바꾼 것*이다.
         *
         * **수가 아니라 id를 든다** — AI 정리는 병합 여럿의 보고를 누적하는데, 한 캐릭터가
         * 두 값을 들고 있으면 수를 더하는 순간 같은 사람을 두 번 센다
         * ([affectedCharacterIds]가 `distinct()`를 쓰는 것과 같은 이유다).
         */
        val unattributedHistoryCharacterIds: List<Long> = emptyList(),
        /**
         * 새 말 키에 이미 짝이 있어 **하나만 남긴** 주인의 색 수(설계 4-2). 진 짝은 캐릭터면 편집 직전 백업에 담긴다.
         * [total]에 넣지 않는다 — 값 행이 아니다.
         */
        val colorOverridesCollapsed: Int = 0
    ) {
        val total: Int get() = characterValues + eventValues + stateChanges + novelValues

        /** 고지에 쓰는 수 — 세는 법이 한 자리에만 있어야 화면마다 다른 답이 나오지 않는다(R-51). */
        val unattributedHistoryCharacters: Int get() = unattributedHistoryCharacterIds.size

        // `plus`는 없앴다(R-24 — 2026.08.23). **부르는 자리가 하나도 없었다.**
        // 있는 줄 믿고 쓰면 조용히 틀린다: 칸마다 더하는 법이 달라야 하는데(수는 합,
        // 캐릭터 id는 `distinct()`) 그 사실이 이 자리에만 적혀 있어, 칸이 늘 때마다
        // *여기도 고쳐야 한다*는 것을 아무도 모른다. AI 정리처럼 실제로 누적하는
        // 자리는 자기가 무엇을 세는지 알고 모은다(`AiOrganizeSheet` — id는 집합으로).
    }

    sealed class RenameResult {
        data class Renamed(val report: PropagationReport, val entry: FieldValueEntry) : RenameResult()
        /** 새 이름이 이미 다른 엔트리로 존재 — 병합을 안내 */
        data class Conflict(val conflictWith: FieldValueEntry, val asAlias: Boolean) : RenameResult()
        object BlankValue : RenameResult()
    }

    /** 값 이름 변경 + 전 데이터 전파. [keepOldAsAlias]면 구 값을 별칭으로 보존(기본 권장). */
    suspend fun renameValue(
        fd: FieldDefinition,
        entry: FieldValueEntry,
        newValue: String,
        keepOldAsAlias: Boolean
    ): RenameResult {
        val newToken = newValue.trim()
        if (newToken.isEmpty()) return RenameResult.BlankValue
        if (newToken == entry.value) {
            return RenameResult.Renamed(PropagationReport(), entry)
        }
        val others = entryDao.getByField(fd.id).filter { it.id != entry.id }
        conflictOf(others, newToken, excludeId = entry.id)?.let { (conflict, asAlias) ->
            return RenameResult.Conflict(conflict, asAlias)
        }
        val trash = TrashRepository(db, com.novelcharacter.app.data.model.TrashSnapshot.KIND_EDIT_BACKUP)
        var backedUp = 0
        val report = db.withTransaction {
            // 짝은 값을 다시 쓰기 **전에** 옮긴다 — 보이던 키·진 짝의 백업이 바뀌기 전 상태를 봐야 한다.
            val colors = moveColorOverrides(fd, setOf(entry.value), newToken, trash)
            backedUp = colors.snapshottedCharacters
            val propagation = rewriteTokens(fd, matchTokens = setOf(entry.value), replacement = newToken)
                .copy(colorOverridesCollapsed = colors.collapsed, snapshottedCharacters = colors.snapshottedCharacters)
            val configChanged = rewriteConfigLiterals(fd, mapOf(entry.value to newToken))
            val newAliases = (entry.aliases() + if (keepOldAsAlias) listOf(entry.value) else emptyList())
                .filter { it != newToken }
            entryDao.update(
                entry.copy(
                    value = newToken,
                    aliasesJson = FieldValueEntry.aliasesToJson(newAliases),
                    updatedAt = System.currentTimeMillis()
                )
            )
            propagation.copy(configUpdated = configChanged)
        }
        if (backedUp > 0) trash.pruneIfNeeded()
        return RenameResult.Renamed(report, entry.copy(value = newToken))
    }

    data class MergeOutcome(val report: PropagationReport, val target: FieldValueEntry)

    /** 값 병합: source들의 canonical·별칭이 전부 target으로 접힌다. 메타데이터는 무손실 이관. */
    suspend fun mergeValues(
        fd: FieldDefinition,
        targetId: Long,
        sourceIds: List<Long>,
        keepSourceAsAlias: Boolean = true
    ): MergeOutcome? {
        val all = entryDao.getByField(fd.id).associateBy { it.id }
        val target = all[targetId] ?: return null
        val sources = sourceIds.mapNotNull { all[it] }.filter { it.id != targetId }
        if (sources.isEmpty()) return MergeOutcome(PropagationReport(), target)

        val matchTokens = buildSet {
            sources.forEach { s ->
                add(s.value)
                addAll(s.aliases())
            }
        }
        var mergedEntry = target
        val trash = TrashRepository(db, com.novelcharacter.app.data.model.TrashSnapshot.KIND_EDIT_BACKUP)
        var backedUp = 0
        val report = db.withTransaction {
            val colors = moveColorOverrides(fd, matchTokens, target.value, trash)
            backedUp = colors.snapshottedCharacters
            val propagation = rewriteTokens(fd, matchTokens, replacement = target.value)
                .copy(colorOverridesCollapsed = colors.collapsed, snapshottedCharacters = colors.snapshottedCharacters)
            val configChanged = rewriteConfigLiterals(fd, matchTokens.associateWith { target.value })

            val mergedAliases = buildList {
                addAll(target.aliases())
                if (keepSourceAsAlias) addAll(sources.map { it.value })
                addAll(sources.flatMap { it.aliases() })
            }.filter { it != target.value }
            // 설명·카테고리·라벨은 절대 조용히 유실하지 않는다 — 빈 곳 채우기 + 설명은 개행 연결
            val mergedDescription = (listOf(target.description) + sources.map { it.description })
                .filter { it.isNotBlank() }.distinct().joinToString("\n")
            val merged = target.copy(
                displayLabel = target.displayLabel.ifBlank { sources.firstNotNullOfOrNull { s -> s.displayLabel.takeIf { it.isNotBlank() } } ?: "" },
                category = target.category.ifBlank { sources.firstNotNullOfOrNull { s -> s.category.takeIf { it.isNotBlank() } } ?: "" },
                // 짝지은 색도 빈 곳 채우기 — 대상에 색이 있으면 대상의 결정이 이긴다.
                colorCode = target.colorCode?.takeIf { it.isNotBlank() }
                    ?: sources.firstNotNullOfOrNull { s -> s.colorCode?.takeIf { it.isNotBlank() } },
                description = mergedDescription,
                aliasesJson = FieldValueEntry.aliasesToJson(mergedAliases),
                source = if (target.source == FieldValueEntry.SOURCE_AUTO) FieldValueEntry.SOURCE_MANUAL else target.source,
                updatedAt = System.currentTimeMillis()
            )
            entryDao.update(merged)
            sources.forEach { entryDao.delete(it) }
            mergedEntry = merged
            propagation.copy(configUpdated = configChanged)
        }
        if (backedUp > 0) trash.pruneIfNeeded()
        return MergeOutcome(report, mergedEntry)
    }

    /**
     * 엔트리 삭제.
     * [alsoClearData]=false: 카탈로그 항목만 삭제(캐릭터 값 유지 — 재수확 시 다시 나타남).
     * [alsoClearData]=true: 캐릭터·사건 값과 상태변화 이력에서도 해당 토큰 제거.
     *   파괴 전 영향 캐릭터를 휴지통에 스냅샷한다 (되돌리기 가능).
     */
    suspend fun deleteEntry(fd: FieldDefinition, entry: FieldValueEntry, alsoClearData: Boolean): PropagationReport {
        if (!alsoClearData) {
            entryDao.delete(entry)
            return PropagationReport()
        }
        val matchTokens = setOf(entry.value) + entry.aliases()
        // 정리는 커밋 이후에 — 종전에는 스냅샷만 남기고 pruneIfNeeded를 부르지 않아
        // 다음 삭제 작업까지 한도를 넘긴 채 쌓였다 (B-15).
        // **편집 직전 백업**이다 — 캐릭터는 지워지지 않고 필드값만 고쳐 쓰인다(B-2).
        val trash = TrashRepository(db, com.novelcharacter.app.data.model.TrashSnapshot.KIND_EDIT_BACKUP)
        val report = db.withTransaction {
            // 파괴 전 스냅샷 — CharacterRepository.deleteCharacter 선례 (IN 절 상한은 통로가 지킨다)
            val affected = collectAffectedCharacterIds(fd, matchTokens)
            var snapshotted = 0
            SqlInChunks.each(affected) { chunk ->
                for (character in db.characterDao().getCharactersByIds(chunk)) {
                    // 이 경로가 파괴하는 것은 필드값과 상태변화뿐이다(rewriteTokens) —
                    // 캐릭터 행·태그·세력 소속은 손대지 않으므로 되돌리기 범위에 넣지 않는다.
                    trash.snapshotCharacter(
                        character,
                        parseImagePathList(character.imagePaths),
                        kind = com.novelcharacter.app.data.model.TrashSnapshot.KIND_EDIT_BACKUP,
                        revertScope = RestoreModes.SCOPE_LIBRARY_ENTRY_DELETE
                    )
                    snapshotted++
                }
            }
            val propagation = rewriteTokens(fd, matchTokens, replacement = null)
            entryDao.delete(entry)
            propagation.copy(snapshottedCharacters = snapshotted)
        }
        trash.pruneIfNeeded()
        return report
    }

    /** 전파 없이 영향 규모만 산출 — 확인 다이얼로그·AI 정리 드라이런용 */
    suspend fun previewPropagation(fd: FieldDefinition, tokens: Set<String>): PropagationReport {
        var charRows = 0
        var eventRows = 0
        var stateRows = 0
        var novelRows = 0
        val affected = mutableListOf<Long>()
        for (row in charValueDao.getValuesByFieldDef(fd.id)) {
            if (FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens }) {
                charRows++; affected.add(row.characterId)
            }
        }
        for (row in eventValueDao.getValuesByFieldDef(fd.id)) {
            if (FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens }) eventRows++
        }
        for (row in novelValueDao.getValuesByFieldDef(fd.id)) {
            if (FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens }) novelRows++
        }
        val stateScan = scanStateChanges(fd)
        for (change in stateScan.changes) {
            if (FieldValueTokenizer.tokenize(fd, change.newValue).any { it in tokens }) stateRows++
        }
        return PropagationReport(
            charRows, eventRows, stateRows,
            affectedCharacterIds = affected.distinct(), novelValues = novelRows,
            unattributedHistoryCharacterIds = stateScan.untouchedCharacters(fd, tokens)
        )
    }

    data class UsageDrilldown(
        val characters: List<Character>,
        val events: List<TimelineEvent>,
        val stateChangeCount: Int,
        /** 이 값을 쓰는 작품 (확-3) — 종류가 늘면 사용처 목록도 함께 늘어야 한다 */
        val novels: List<com.novelcharacter.app.data.model.Novel> = emptyList()
    )

    /** 값 사용처 — 원칙 04: 숨은 데이터 없음 */
    suspend fun usageDrilldown(fd: FieldDefinition, entry: FieldValueEntry): UsageDrilldown {
        val tokens = setOf(entry.value) + entry.aliases()
        val charIds = collectAffectedCharacterIds(fd, tokens)
        val eventIds = eventValueDao.getValuesByFieldDef(fd.id)
            .filter { row -> FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens } }
            .map { it.eventId }.distinct()
        val stateCount = scanStateChanges(fd).changes
            .count { change -> FieldValueTokenizer.tokenize(fd, change.newValue).any { it in tokens } }
        val novelIds = novelValueDao.getValuesByFieldDef(fd.id)
            .filter { row -> FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens } }
            .map { it.novelId }.distinct()
        val characters = SqlInChunks.flat(charIds) { db.characterDao().getCharactersByIds(it) }
        val events = eventIds.mapNotNull { db.timelineDao().getEventById(it) }
        val novels = SqlInChunks.flat(novelIds) { db.novelDao().getNovelsByIds(it) }
        return UsageDrilldown(characters, events, stateCount, novels)
    }

    // ===== 시드 (valueLabels/valueCategories → 라이브러리 이관) =====

    /**
     * 구 FieldStatsConfig.valueLabels/valueCategories를 엔트리로 이관하고 config에서 제거.
     * 필드 단위 단일 트랜잭션: 엔트리 병합이 config 제거보다 반드시 먼저 커밋 대상이 된다.
     * 충돌(이미 수확된 AUTO 엔트리)은 IGNORE가 아니라 "빈 칸만 채우는" 병합 UPDATE — 경합·재실행에도
     * 라벨이 유실되지 않는다. 큐레이션된 비어있지 않은 값은 절대 덮어쓰지 않는다.
     *
     * @return 이관된 (신규 + 병합) 엔트리 수
     */
    suspend fun seedFromStatsConfig(fd: FieldDefinition): Int {
        if (!FieldValueTokenizer.supportsLibrary(fd)) {
            // 미지원 타입(NUMBER 등)의 라벨/카테고리는 통계 폴백 경로가 계속 쓰므로 건드리지 않는다
            return 0
        }
        return db.withTransaction {
            // 스냅샷이 아니라 트랜잭션 안에서 최신 행을 다시 읽는다 — 백그라운드 백필이
            // 동시 편집된 필드를 stale 스냅샷으로 되돌리지 않게 (last-writer-wins 방지)
            val fresh = fieldDao.getFieldById(fd.id) ?: return@withTransaction 0
            val stats = FieldStatsConfig.fromConfig(fresh.config)
            if (stats.valueLabels.isEmpty() && stats.valueCategories.isEmpty()) return@withTransaction 0

            // 라벨 키공간 카테고리도 엔트리로 시드한다: 저장 데이터가 라벨 문자열 그대로일 수 있고
            // (구 통계는 그 경우도 그룹핑했음), 해석기의 라벨 체인이 이 엔트리를 통해 동작한다
            val rawKeys = LinkedHashSet<String>().apply {
                addAll(stats.valueLabels.keys)
                addAll(stats.valueCategories.keys)
            }.map { it.trim() }.filter { it.isNotEmpty() }

            val existing = entryDao.getByField(fd.id).associateBy { it.value }.toMutableMap()
            var migrated = 0
            for (raw in rawKeys) {
                val label = stats.valueLabels[raw].orEmpty().trim()
                val category = (stats.valueCategories[label.ifBlank { raw }] ?: stats.valueCategories[raw])
                    .orEmpty().trim()
                if (label.isEmpty() && category.isEmpty()) continue
                val current = existing[raw]
                if (current == null) {
                    val entry = FieldValueEntry(
                        fieldDefinitionId = fd.id,
                        value = raw,
                        displayLabel = label,
                        category = category,
                        source = FieldValueEntry.SOURCE_MANUAL
                    )
                    existing[raw] = entry.copy(id = entryDao.insert(entry))
                    migrated++
                } else {
                    // 빈 칸만 채운다 — 사용자가 이미 큐레이션한 값은 보존
                    val updated = current.copy(
                        displayLabel = current.displayLabel.ifBlank { label },
                        category = current.category.ifBlank { category },
                        source = if (current.source == FieldValueEntry.SOURCE_AUTO)
                            FieldValueEntry.SOURCE_MANUAL else current.source,
                        updatedAt = System.currentTimeMillis()
                    )
                    if (updated != current) {
                        entryDao.update(updated)
                        migrated++
                    }
                }
            }
            // 엔트리가 라벨을 확보한 뒤에야 config에서 두 맵을 제거 (같은 트랜잭션, 최신 행 기준)
            val stripped = FieldStatsConfig.applyToConfig(
                fresh.config,
                stats.copy(valueLabels = emptyMap(), valueCategories = emptyMap())
            )
            fieldDao.update(fresh.copy(config = stripped))
            migrated
        }
    }

    // ===== 검증 =====

    companion object {
        // ── 재집계 대기열 (프로세스 전역) ──
        // 이 리포지토리는 앱 싱글턴 말고도 여러 곳에서 직접 생성된다(휴지통 복원·월드팩 임포트).
        // 큐를 인스턴스 필드에 두면 생성자마다 큐가 쪼개져 합치는 의미가 사라지고, 어떤 인스턴스의
        // 예약은 아무도 비우지 않는 채로 남는다. DB가 하나이므로 큐도 하나다.
        private val recountScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val pendingRecountFields = LinkedHashSet<Long>()
        private var recountJob: Job? = null

        /** 집계 산수·대상 판정은 [FieldValueRules]가 갖는다(순수 JVM 실행 검증 대상) — 여기서는 위임만 한다. */
        fun recountedEntries(
            fd: FieldDefinition,
            entries: List<FieldValueEntry>,
            rawValues: List<String>
        ): List<FieldValueEntry> = FieldValueRules.recountedEntries(fd, entries, rawValues)

        fun recountTargetsForCharacter(
            universeId: Long?,
            supportedDefs: Collection<FieldDefinition>,
            touchedFieldIds: Set<Long>
        ): Set<Long> = FieldValueRules.recountTargetsForCharacter(universeId, supportedDefs, touchedFieldIds)

        /** RESTRICTED 모드 위반 토큰 — 판정은 [FieldValueRules]에 있다(순수 JVM 실행 검증 대상). */
        fun validateRestricted(
            fd: FieldDefinition,
            raw: String,
            entries: List<FieldValueEntry>
        ): List<String> = FieldValueRules.validateRestricted(fd, raw, entries)

        /** 값/별칭 충돌 검사 — 판정은 [FieldValueRules]에 있다(순수 JVM 실행 검증 대상). */
        fun conflictOf(
            entries: List<FieldValueEntry>,
            token: String,
            excludeId: Long?
        ): Pair<FieldValueEntry, Boolean>? = FieldValueRules.conflictOf(entries, token, excludeId)
    }

    // ===== 내부 =====

    private class ColorMoveResult(val collapsed: Int, val snapshottedCharacters: Int)

    /**
     * 이름 바꾸기·병합에서 주인의 색(짝)을 새 말로 옮긴다 — 설계 4-2·4-3. 트랜잭션 안에서, 값 다시 쓰기 **전에** 부를 것.
     *
     * - 옮기는 짝 = 말 키가 [matchTokens]에 든 짝(쉬는 짝 포함). 같음은 [rewriteTokens]와 같다(trim, 대소문자 가림).
     * - 다시 쓰기가 건드리지 않는 이력(가리지 못한 미분류 캐릭터의 이력)에 옛 말이 남는 캐릭터는 옮기지 않고 복사한다.
     * - 겹치면 보이는 짝이 이기고, 둘 다 보이면 대상 말의 짝([ColorOverrideMoves]).
     * - 진 짝이 있는 캐릭터는 바꾸기 전에 편집 직전 백업을 남긴다(값·이력 갈래 — 되돌리면 짝도 돌아온다).
     *   작품·사건에는 편집 직전 백업 길이 없어 진 짝은 수만 알린다.
     */
    private suspend fun moveColorOverrides(
        fd: FieldDefinition,
        matchTokens: Set<String>,
        replacement: String,
        trash: TrashRepository
    ): ColorMoveResult {
        if (fd.fieldType != com.novelcharacter.app.data.model.FieldType.COLOR) return ColorMoveResult(0, 0)
        val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(fd.config).mode
        val words = matchTokens.mapTo(HashSet()) { com.novelcharacter.app.data.model.ColorOverrideKeys.wordKey(it) }
        val charPairs = db.characterColorOverrideDao().getByField(fd.id).filter { it.wordKey in words }
        val eventPairs = db.eventColorOverrideDao().getByField(fd.id).filter { it.wordKey in words }
        val novelPairs = db.novelColorOverrideDao().getByField(fd.id).filter { it.wordKey in words }
        if (charPairs.isEmpty() && eventPairs.isEmpty() && novelPairs.isEmpty()) return ColorMoveResult(0, 0)

        // 옛 말이 남는 캐릭터 — 다시 쓰기가 손대지 않는 이력에 그 말이 든 캐릭터.
        val remainsFor: Set<Long> = if (charPairs.isEmpty()) emptySet() else
            scanStateChanges(fd).untouched
                .filter { change ->
                    com.novelcharacter.app.util.color.ColorValue.parseList(change.newValue, mode)
                        .any { it.raw.trim() in matchTokens }
                }
                .mapTo(HashSet()) { it.characterId }

        fun move(visible: Set<ColorOverrideMoves.Key>, remains: Boolean) =
            ColorOverrideMoves.Move.word(words, replacement, visible, remains)
        val newWord = replacement.trim()

        var collapsed = 0
        var snapshotted = 0

        if (charPairs.isNotEmpty()) {
            val owners = charPairs.map { it.characterId }.distinct()
            val dao = db.characterColorOverrideDao()
            for (ownerId in owners) {
                val visible = ColorOverrideMoves.visibleKeys(charValueDao.getValue(ownerId, fd.id)?.value, mode)
                val plan = ColorOverrideMoves.plan(
                    dao.getByOwner(ownerId).filter { it.fieldDefinitionId == fd.id },
                    move(visible, ownerId in remainsFor)
                ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, word = newWord, updatedAt = System.currentTimeMillis()) }
                if (plan.isEmpty) continue
                if (plan.losers.isNotEmpty()) {
                    db.characterDao().getCharacterById(ownerId)?.let { character ->
                        trash.snapshotCharacter(
                            character, parseImagePathList(character.imagePaths),
                            kind = com.novelcharacter.app.data.model.TrashSnapshot.KIND_EDIT_BACKUP,
                            revertScope = RestoreModes.SCOPE_LIBRARY_ENTRY_DELETE
                        )
                        snapshotted++
                    }
                    collapsed += plan.losers.size
                }
                for (r in plan.deletes) dao.delete(r.characterId, r.fieldDefinitionId, r.slot, r.wordKey)
                if (plan.inserts.isNotEmpty()) dao.upsertAll(plan.inserts)
            }
        }
        if (eventPairs.isNotEmpty()) {
            val dao = db.eventColorOverrideDao()
            for (ownerId in eventPairs.map { it.eventId }.distinct()) {
                val visible = ColorOverrideMoves.visibleKeys(
                    eventValueDao.getValue(ownerId, fd.id)?.value, mode
                )
                val plan = ColorOverrideMoves.plan(
                    dao.getByOwner(ownerId).filter { it.fieldDefinitionId == fd.id },
                    move(visible, false)
                ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, word = newWord, updatedAt = System.currentTimeMillis()) }
                if (plan.isEmpty) continue
                collapsed += plan.losers.size
                for (r in plan.deletes) dao.delete(r.eventId, r.fieldDefinitionId, r.slot, r.wordKey)
                if (plan.inserts.isNotEmpty()) dao.upsertAll(plan.inserts)
            }
        }
        if (novelPairs.isNotEmpty()) {
            val dao = db.novelColorOverrideDao()
            for (ownerId in novelPairs.map { it.novelId }.distinct()) {
                val visible = ColorOverrideMoves.visibleKeys(
                    novelValueDao.getValue(ownerId, fd.id)?.value, mode
                )
                val plan = ColorOverrideMoves.plan(
                    dao.getByOwner(ownerId).filter { it.fieldDefinitionId == fd.id },
                    move(visible, false)
                ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, word = newWord, updatedAt = System.currentTimeMillis()) }
                if (plan.isEmpty) continue
                collapsed += plan.losers.size
                for (r in plan.deletes) dao.delete(r.novelId, r.fieldDefinitionId, r.slot, r.wordKey)
                if (plan.inserts.isNotEmpty()) dao.upsertAll(plan.inserts)
            }
        }
        return ColorMoveResult(collapsed, snapshotted)
    }

    /** 토큰 치환 전파. [replacement]=null이면 토큰 제거(빈 행은 삭제). 트랜잭션 안에서 호출할 것. */
    private suspend fun rewriteTokens(
        fd: FieldDefinition,
        matchTokens: Set<String>,
        replacement: String?
    ): PropagationReport {
        var charRows = 0
        var eventRows = 0
        var stateRows = 0
        var novelRows = 0
        var whitespaceOnly = 0
        val affected = mutableListOf<Long>()

        val colorMode = if (fd.fieldType == com.novelcharacter.app.data.model.FieldType.COLOR) {
            com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(fd.config).mode
        } else null

        fun rewrite(raw: String): Pair<String, Boolean>? {
            if (colorMode != null) {
                val tokens = com.novelcharacter.app.util.color.ColorValue.parseList(raw, colorMode)
                if (tokens.none { it.raw.trim() in matchTokens }) return null
                val updated = tokens.mapNotNull { token ->
                    if (token.raw.trim() in matchTokens) replacement?.let { token.copy(raw = it) } else token
                }
                return com.novelcharacter.app.util.color.ColorValue.joinList(updated, colorMode) to
                    (com.novelcharacter.app.util.color.ColorValue.joinList(tokens, colorMode) != raw)
            }
            val tokens = FieldValueTokenizer.tokenize(fd, raw)
            if (tokens.none { it in matchTokens }) return null
            val updated = tokens.mapNotNull { if (it in matchTokens) replacement else it }.distinct()
            return FieldValueTokenizer.join(updated) to (FieldValueTokenizer.join(tokens) != raw)
        }

        for (row in charValueDao.getValuesByFieldDef(fd.id)) {
            val (joined, reformatted) = rewrite(row.value) ?: continue
            affected.add(row.characterId)
            if (joined.isEmpty()) {
                charValueDao.deleteValue(row.characterId, row.fieldDefinitionId)
                charRows++
            } else {
                if (joined != row.value) {
                    charValueDao.update(row.copy(value = joined))
                    charRows++
                    if (reformatted) whitespaceOnly++
                }
            }
        }
        for (row in eventValueDao.getValuesByFieldDef(fd.id)) {
            val (joined, reformatted) = rewrite(row.value) ?: continue
            if (joined.isEmpty()) {
                eventValueDao.delete(row)
                eventRows++
            } else {
                if (joined != row.value) {
                    eventValueDao.update(row.copy(value = joined))
                    eventRows++
                    if (reformatted) whitespaceOnly++
                }
            }
        }
        // 작품 필드값도 같은 규칙으로 고쳐 쓴다(확-3) — 빠뜨리면 이름을 바꾼 값이 작품에만
        // 옛 이름으로 남고, '데이터도 함께 삭제'가 작품 값을 남긴 채 지웠다고 말한다.
        for (row in novelValueDao.getValuesByFieldDef(fd.id)) {
            val (joined, reformatted) = rewrite(row.value) ?: continue
            if (joined.isEmpty()) {
                novelValueDao.delete(row)
                novelRows++
            } else {
                if (joined != row.value) {
                    novelValueDao.update(row.copy(value = joined))
                    novelRows++
                    if (reformatted) whitespaceOnly++
                }
            }
        }
        // 상태변화 이력 — 연도 슬라이더·성장 그래프가 읽는 시간축 데이터 (A2: 무통보 이력 파손 방지)
        val stateScan = scanStateChanges(fd)
        for (change in stateScan.changes) {
            val (joined, reformatted) = rewrite(change.newValue) ?: continue
            affected.add(change.characterId)
            if (joined.isEmpty()) {
                stateChangeDao.delete(change)
                stateRows++
            } else {
                if (joined != change.newValue) {
                    stateChangeDao.update(change.copy(newValue = joined))
                    stateRows++
                    if (reformatted) whitespaceOnly++
                }
            }
        }
        return PropagationReport(
            charRows, eventRows, stateRows, whitespaceOnly, false, affected.distinct(),
            novelValues = novelRows,
            unattributedHistoryCharacterIds = stateScan.untouchedCharacters(fd, matchTokens)
        )
    }

    /**
     * 필드 config의 값 리터럴 치환 (A5) — SELECT options / GRADE grades / 시맨틱 aliveValue·deadValue.
     * 저장값과 config가 어긋나면 스피너·등급 해석·생사 동기화가 조용히 깨지므로 같은 트랜잭션에서 갱신한다.
     */
    private suspend fun rewriteConfigLiterals(fd: FieldDefinition, mapping: Map<String, String>): Boolean {
        if (mapping.isEmpty()) return false
        val root = try {
            JSONObject(fd.config)
        } catch (_: Exception) {
            return false
        }
        var changed = false

        // SELECT options
        val options = root.optJSONArray("options")
        if (options != null) {
            val mapped = LinkedHashSet<String>()
            var optionChanged = false
            for (i in 0 until options.length()) {
                val opt = options.stringOr(i)
                val replaced = mapping[opt.trim()] ?: opt
                if (replaced != opt) optionChanged = true
                mapped.add(replaced)
            }
            if (optionChanged) {
                root.put("options", org.json.JSONArray().apply { mapped.forEach { put(it) } })
                changed = true
            }
        }

        // GRADE grades (등급명 → 점수 맵) — 키 치환, 대상 키가 이미 있으면 소스 키 제거
        val grades = root.optJSONObject("grades")
        if (grades != null) {
            val newGrades = JSONObject()
            var gradeChanged = false
            for (key in grades.keys().asSequence().toList()) {
                val replaced = mapping[key.trim()] ?: key
                if (replaced != key) gradeChanged = true
                if (!newGrades.has(replaced)) newGrades.put(replaced, grades.get(key))
            }
            if (gradeChanged) {
                root.put("grades", newGrades)
                changed = true
            }
        }

        // 시맨틱 ALIVE — SemanticFieldSyncHelper가 정확 일치 비교하는 값
        for (key in listOf("aliveValue", "deadValue")) {
            val current = root.stringOr(key, "")
            val replaced = mapping[current.trim()]
            if (current.isNotEmpty() && replaced != null && replaced != current) {
                root.put(key, replaced)
                changed = true
            }
        }

        if (changed) {
            fieldDao.update(fd.copy(config = root.toString()))
        }
        return changed
    }

    /**
     * 이 정의의 **상태변화 이력** — 세계관 캐릭터에 더해 **가릴 수 있는 미분류 캐릭터**까지.
     *
     * `getChangesByFieldKeyForUniverse`의 `JOIN novels`는 `novelId IS NULL`인 캐릭터를
     * **원리적으로 못 만난다**(B-13). 그런데 값 전파의 *값* 갈래는 `getValuesByFieldDef`
     * (필드 id 기준)라 그 캐릭터의 행도 고친다 — 그래서 종전에는 **값은 새 표기로 바뀌고
     * 그 값의 이력만 옛 표기로 남았다.** 연도 슬라이더·성장 그래프가 읽는 시간축이 값과
     * 어긋나는 것이고, 아무도 그 사실을 말하지 않았다.
     *
     * 닿는 길은 정상 조작이다: 캐릭터에서 작품을 '없음'으로 저장하면 짝을 못 찾은 값이
     * **보관 값**으로 세계관 정의를 계속 가리킨 채 남고(N2 · B-128), 이력도 그대로 살아 있다.
     *
     * **귀속 판정은 새로 짜지 않는다** — 필드 키 이름변경이 이미 쓰는 순서를 그대로 쓴다
     * (`getUnassignedCharactersWithFieldKey` → `getValueUniversesForCharacters` →
     * [UnassignedHistoryScope.plan]). 둘째 잣대를 만들면 같은 물음에 두 답이 생긴다(원칙 05).
     *
     * **네 자리가 이 함수를 지나는 것이 요점이다**(미리보기·사용처·전파·영향 캐릭터 수집).
     * 한 자리만 넓히면 미리보기와 실행이 갈리고, 특히 [collectAffectedCharacterIds]가 좁으면
     * **휴지통 스냅샷 없이 이력이 지워지는** 더 나쁜 자리가 된다.
     */
    private suspend fun scanStateChanges(fd: FieldDefinition): StateChangeScan {
        val scope = fd.universeId
        if (fd.entityType != FieldDefinition.ENTITY_CHARACTER) return StateChangeScan(emptyList(), emptyList())
        // 전역 구역 필드(null)도 이력이 있다 — 작품이 없거나 세계관 없는 작품의 캐릭터가 이 구역 필드를 쓰고,
        // 그 이력도 같은 키로 남는다. 종전에는 "이력이 없다"고 건너뛰어 값만 바뀌고 이력은 옛 표기로 남았다
        // (코덱스 검토 2026.12.04). 세계관 조인으로는 못 만나므로 전부 후보로 모아 [UnassignedHistoryScope.planGlobal]로 가린다.
        val inUniverse = if (scope == null) emptyList() else stateChangeDao.getChangesByFieldKeyForUniverse(scope, fd.key)
        val candidates = if (scope == null) stateChangeDao.getGlobalScopeCharactersWithFieldKey(fd.key)
        else stateChangeDao.getUnassignedCharactersWithFieldKey(fd.key)
        if (candidates.isEmpty()) return StateChangeScan(inUniverse, emptyList())
        val attribution = SqlInChunks
            .flat(candidates) { charValueDao.getValueUniversesForCharacters(it) }
            .groupBy({ it.characterId }, { it.universeId })
            .mapValues { (_, ids) -> ids.toSet() }
        val plan = if (scope == null) UnassignedHistoryScope.planGlobal(candidates, attribution)
        else UnassignedHistoryScope.plan(candidates, attribution, scope)
        val extra = SqlInChunks.flat(plan.migrate) {
            stateChangeDao.getChangesByFieldKeyForCharacters(it, fd.key)
        }
        // 가리지 못한 것은 **건드리지 않고 센다** — 조용히 넘기면 사용자는 자기 연표 일부가
        // 옛 표기로 남은 것을 영영 모른다(개발 의도 2번). `FOREIGN`은 세지 않는다 —
        // 남의 세계관 것으로 판명된 것이라, 세면 자기 조작과 무관한 숫자를 받는다.
        //
        // **수가 아니라 행을 들고 나간다.** 고지는 *이번에 손대는 토큰*을 실제로 든 몫만
        // 말해야 하는데(R-51 — 같은 화면의 두 수가 같은 모집단을 세야 한다), 그 판정에는
        // `newValue`가 필요하다. 캐릭터 수만 넘기면 *이 필드에 이력이 있다*는 것만으로
        // 세어, 바뀔 것이 하나도 없는 이름변경에도 경고가 붙는다.
        val untouched = SqlInChunks.flat(plan.reportable) {
            stateChangeDao.getChangesByFieldKeyForCharacters(it, fd.key)
        }
        return StateChangeScan(inUniverse + extra, untouched)
    }

    /** [scanStateChanges]의 답 — 손댈 이력과, 가리지 못해 손대지 않을 이력. */
    private class StateChangeScan(
        val changes: List<CharacterStateChange>,
        val untouched: List<CharacterStateChange>
    ) {
        /**
         * 이번 토큰을 실제로 든 채 **옛 표기로 남을** 캐릭터.
         *
         * 비어 있으면 호출부는 아무 말도 하지 않는다 — 정상 조작에 잔소리를 달지 않는다(원칙 04).
         */
        fun untouchedCharacters(fd: FieldDefinition, tokens: Set<String>): List<Long> =
            UnassignedHistoryScope.notifiable(untouched.map { it.characterId to it.newValue }) { v ->
                FieldValueTokenizer.tokenize(fd, v).any { it in tokens }
            }
    }

    /**
     * 이 토큰이 걸린 캐릭터 — **[rewriteTokens]가 실제로 손대는 모집단과 같아야 한다.**
     *
     * 지금 값(`character_field_values`)**과** 상태변화 이력(`character_state_changes`)을 함께 본다.
     * 종전에는 지금 값만 봤는데, 전파는 이력까지 고쳐 쓰고 토큰이 다 지워지면 **이력 행을
     * 지운다.** 두 모집단이 갈리면 *"지금 값에는 그 토큰이 없고 과거 이력에만 있는 캐릭터"*가
     * **스냅샷 없이** 이력을 잃는다 — 이 경로는 되돌릴 수 있다고 약속한 자리라(R-4),
     * 백업 대상이 파괴 대상보다 좁으면 그 약속이 거짓이 된다.
     *
     * 이력의 범위는 [scanStateChanges]가 든다 — 세계관 캐릭터에 더해 가릴 수 있는 미분류
     * 캐릭터까지다. 그 판정을 여기서 다시 적지 않는다(같은 물음에 두 답을 만들지 않는다).
     */
    private suspend fun collectAffectedCharacterIds(fd: FieldDefinition, tokens: Set<String>): List<Long> {
        val ids = LinkedHashSet<Long>()
        for (row in charValueDao.getValuesByFieldDef(fd.id)) {
            if (FieldValueTokenizer.tokenize(fd, row.value).any { it in tokens }) ids.add(row.characterId)
        }
        for (change in scanStateChanges(fd).changes) {
            if (FieldValueTokenizer.tokenize(fd, change.newValue).any { it in tokens }) {
                ids.add(change.characterId)
            }
        }
        return ids.toList()
    }

    private suspend fun supportedDefsById(): Map<Long, FieldDefinition> =
        fieldDao.getAllFieldsAllTypes()
            .filter { FieldValueTokenizer.supportsLibrary(it) }
            .associateBy { it.id }

    // `universeOfCharacter`는 2026.08.16(B-203)에 없앴다 — **셋을 한 값으로 접는 것이 문제였다.**
    // 캐릭터 없음 · 작품 미배정 · 작품에 세계관 없음이 전부 `null`이라, 뒤의 둘이 *전역 구역*이고
    // 앞의 하나가 *모름*이라는 것을 호출부가 가릴 수 없었다. 지금은 `harvestForCharacter`가
    // 사건·작품 축과 같은 모양으로 직접 가른다.

    private fun parseImagePathList(imagePathsJson: String): List<String> {
        return try {
            val raw: List<String?>? = Gson().fromJson(imagePathsJson, GsonTypes.STRING_LIST)
            raw?.filterNotNull() ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun safely(op: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            // 수확·재계산은 보조 인덱스 작업 — 실패해도 사용자 저장에 영향을 주지 않고,
            // 다음 갱신 지점(화면 진입·임포트·유지보수)에서 자연 복구된다.
            Log.w("FieldValueLibrary", "$op failed", e)
        }
    }
}
