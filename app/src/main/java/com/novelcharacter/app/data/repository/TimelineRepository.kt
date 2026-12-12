package com.novelcharacter.app.data.repository

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.dao.TimelineDao
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.EventNovelName
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import kotlinx.coroutines.flow.map

class TimelineRepository(
    private val db: AppDatabase,
    private val timelineDao: TimelineDao = db.timelineDao()
) {
    val allEvents: LiveData<List<TimelineEvent>> = timelineDao.getAllEvents()

    suspend fun getAllEventsList(): List<TimelineEvent> = timelineDao.getAllEventsList()
    fun getEventsByNovel(novelId: Long): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsByNovel(novelId)
    suspend fun getEventsByNovelList(novelId: Long): List<TimelineEvent> =
        timelineDao.getEventsByNovelList(novelId)
    suspend fun getEventById(id: Long): TimelineEvent? = timelineDao.getEventById(id)
    fun getEventsByYearRange(startYear: Int, endYear: Int): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsByYearRange(startYear, endYear)
    fun searchEvents(query: String): LiveData<List<TimelineEvent>> =
        timelineDao.searchEvents(sanitizeLikeQuery(query))
    suspend fun insertAllEvents(events: List<TimelineEvent>) = timelineDao.insertAll(events)
    fun getEventsByUniverse(universeId: Long): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsByUniverse(universeId)
    suspend fun getEventsByUniverseList(universeId: Long): List<TimelineEvent> =
        timelineDao.getEventsByUniverseList(universeId)
    fun getEventsByYearMonthDay(year: Int, month: Int?, day: Int?): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsByYearMonthDay(year, month, day)
    fun getEventsForCharacterInRange(characterId: Long, startYear: Int, endYear: Int): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsForCharacterInRange(characterId, startYear, endYear)
    fun getEventsByNovelInRange(novelId: Long, startYear: Int, endYear: Int): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsByNovelInRange(novelId, startYear, endYear)

    fun getEventsForCharacterAndNovelInRange(
        characterId: Long, novelId: Long, startYear: Int, endYear: Int
    ): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsForCharacterAndNovelInRange(characterId, novelId, startYear, endYear)

    suspend fun getEventDensity() = timelineDao.getEventDensity()

    // ===== Timeline-Character linkage =====
    suspend fun linkCharacterToEvent(eventId: Long, characterId: Long) {
        timelineDao.insertCrossRef(TimelineCharacterCrossRef(eventId, characterId))
    }

    suspend fun unlinkCharacterFromEvent(eventId: Long, characterId: Long) {
        timelineDao.deleteCrossRef(TimelineCharacterCrossRef(eventId, characterId))
    }

    suspend fun getCharacterIdsForEvent(eventId: Long): List<Long> =
        timelineDao.getCharacterIdsForEvent(eventId)

    /**
     * 여러 사건의 참여 캐릭터를 **한 번에** 읽는다 (R-54 — 900개씩 쪼갠다).
     * 사건마다 [getCharacterIdsForEvent]를 치면 질의 수가 사건 수만큼이 된다.
     */
    suspend fun getCrossRefsByEventIds(eventIds: List<Long>): List<TimelineCharacterCrossRef> =
        com.novelcharacter.app.util.SqlInChunks.flat(eventIds) { timelineDao.getCrossRefsByEventIds(it) }

    fun getEventsForCharacter(characterId: Long): LiveData<List<TimelineEvent>> =
        timelineDao.getEventsForCharacter(characterId)

    suspend fun getEventsForCharacterList(characterId: Long): List<TimelineEvent> =
        timelineDao.getEventsForCharacterList(characterId)

    suspend fun getCharactersForEvent(eventId: Long): List<Character> =
        timelineDao.getCharactersForEvent(eventId)

    /**
     * 여러 사건의 등장 캐릭터 — 사건 id → 캐릭터 목록. 등장이 없는 사건은 **키가 없다**.
     *
     * 호출부는 *"키가 없다 = 등장 없음"*으로 읽어야 하고, 그래서 이 표를 쓰는 화면은
     * 표 자체의 유무로 *"아직 못 받았다"*를 가른다(연표 카드가 그렇게 쓴다).
     */
    suspend fun getCharactersForEvents(eventIds: List<Long>): Map<Long, List<Character>> {
        if (eventIds.isEmpty()) return emptyMap()
        val rows = com.novelcharacter.app.util.SqlInChunks.flat(eventIds.distinct()) { chunk ->
            timelineDao.getCharactersForEvents(chunk)
        }
        return rows.groupBy({ it.eventId }, { it.character })
    }

    // ===== Timeline-Novel linkage (다대다: 사건 ↔ 작품) =====
    suspend fun getNovelIdsForEvent(eventId: Long): List<Long> =
        timelineDao.getNovelIdsForEvent(eventId)

    suspend fun getEventIdsByNovel(novelId: Long): List<Long> =
        timelineDao.getEventIdsByNovel(novelId)

    /** 사건 id → 그 사건을 참고한 살아 있는 시점 기록 수. 참고가 없는 사건은 담지 않는다. */
    val eventReferenceCounts: LiveData<Map<Long, Int>> = db.temporalRecordDao().observeEventReferenceCounts()
        .map { rows -> rows.associate { it.eventId to it.recordCount } }.asLiveData()

    fun observeCharacterEventRoles(characterId: Long) = timelineDao.observeCharacterEventRoles(characterId)

    suspend fun getAllEventNovelCrossRefs(): List<TimelineEventNovelCrossRef> =
        timelineDao.getAllEventNovelCrossRefs()

    suspend fun getAllEventNovelNames(): List<EventNovelName> =
        timelineDao.getAllEventNovelNames()

    suspend fun getEventByNaturalKey(year: Int, description: String): TimelineEvent? =
        timelineDao.getEventByNaturalKey(year, description)
}
