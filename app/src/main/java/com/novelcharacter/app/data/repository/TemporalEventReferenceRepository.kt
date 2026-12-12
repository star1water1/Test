package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.generateEntityCode

internal class TemporalEventReferenceRepository(private val db: AppDatabase) {
    data class EditSource(val characterId: Long, val recordCode: String, val revision: Long, val reference: TemporalEventReference?)
    data class Choices(val source: EditSource, val currentEvent: TimelineEvent?, val options: List<TimelineEvent>)
    data class EventSelection(val id: Long, val code: String?)

    private val timeDao = db.temporalRecordDao()
    private val eventDao = db.timelineDao()

    suspend fun choices(characterId: Long, recordCode: String, revision: Long): Choices = db.withTransaction {
        requireRecord(characterId, recordCode, revision)
        val character = db.characterDao().getCharacterById(characterId) ?: throw TemporalRecordRepository.ConcurrentEdit(recordCode)
        val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
        val reference = timeDao.eventReference(recordCode)
        val options = eventDao.eventsEligibleForRecordReference(novel?.universeId, novel?.id)
        Choices(EditSource(characterId, recordCode, revision, reference), reference?.eventId?.let { eventDao.getEventById(it) }, options)
    }

    suspend fun change(source: EditSource, selected: EventSelection?) = db.withTransaction {
        requireRecord(source.characterId, source.recordCode, source.revision)
        val current = timeDao.eventReference(source.recordCode)
        if (current != source.reference) throw TemporalRecordRepository.ConcurrentEdit(source.recordCode)
        if (selected == null) {
            if (current != null) timeDao.removeEventReference(source.recordCode)
        } else {
            val event = eventDao.getEventById(selected.id)
                ?.takeIf { it.code == selected.code } ?: throw TemporalRecordRepository.ConcurrentEdit(source.recordCode)
            val character = db.characterDao().getCharacterById(source.characterId)
                ?: throw TemporalRecordRepository.ConcurrentEdit(source.recordCode)
            val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
            if (event.universeId != novel?.universeId && novel?.id !in eventDao.getNovelIdsForEvent(event.id)) {
                throw TemporalRecordRepository.ConcurrentEdit(source.recordCode)
            }
            val code = event.code?.takeIf { it.isNotBlank() } ?: generateEntityCode().also { eventDao.assignEventCode(event.id, it) }
            val revised = TemporalEventReference(source.recordCode, event.id, code)
            if (current != revised) timeDao.putEventReference(revised)
        }
    }

    private suspend fun requireRecord(characterId: Long, recordCode: String, revision: Long) {
        val record = timeDao.record(recordCode)
        if (record?.characterId != characterId || record.revision != revision) throw TemporalRecordRepository.ConcurrentEdit(recordCode)
    }
}
