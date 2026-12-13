package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.generateEntityCode

/** Ties a record to an event, either as the time it happened or as context that leaves the record's own date alone. */
internal class TemporalEventReferenceRepository(private val db: AppDatabase) {
    data class EditSource(
        val characterId: Long, val recordCode: String, val revision: Long,
        val basis: TemporalBasis, val owner: TemporalEventBasis?, val reference: TemporalEventReference?
    ) {
        val isLinked: Boolean get() = owner != null || reference != null
        /** A confirmation at the end of a year or month is about that period, not about something that happened. */
        val canOccur: Boolean get() = basis.kind == TemporalBasisKind.OCCURRENCE
    }

    data class Choices(val source: EditSource, val currentEvent: TimelineEvent?, val occurs: Boolean, val options: List<TimelineEvent>,
        val calendarName: String?)

    /** @param occurs the event gives the record its date; otherwise the event is only cited. */
    data class EventSelection(val id: Long, val code: String?, val occurs: Boolean = false)

    /** What a change to the link does to the recorded time, read from the result of actually making it. */
    data class Outcome(
        val basis: TemporalBasis,
        val calendarName: String?,
        /** Live records of this character that share the resulting date. */
        val ownRecords: Int,
        val otherRecords: Int,
        /** Items of this character left with more than one value at the same moment. */
        val contested: Int
    )

    private class Rollback : RuntimeException()

    private val timeDao = db.temporalRecordDao()
    private val eventDao = db.timelineDao()
    private val times = TemporalEventTimes(db)
    private val writer = TemporalWriter(timeDao)

    suspend fun choices(characterId: Long, recordCode: String, revision: Long): Choices = db.withTransaction {
        val source = readSource(characterId, recordCode, revision)
        val current = (source.owner?.eventId ?: source.reference?.eventId)?.let { eventDao.getEventById(it) }
        Choices(source, current, source.owner?.eventId != null, eligibleEvents(characterId),
            source.basis.calendarCode?.let { timeDao.calendar(it) }?.name)
    }

    /** Events offered to a character, most recent first. */
    private suspend fun eligibleEvents(characterId: Long): List<TimelineEvent> {
        val novel = db.characterDao().getCharacterById(characterId)?.novelId?.let { db.novelDao().getNovelById(it) }
        return eventDao.eventsEligibleForRecordReference(novel?.universeId, novel?.id)
    }

    suspend fun preview(source: EditSource, selected: EventSelection?): Outcome {
        var outcome: Outcome? = null
        try {
            db.withTransaction {
                outcome = apply(source, selected)
                throw Rollback()
            }
        } catch (_: Rollback) {
            // The trial run is over; its result is all that leaves the transaction.
        }
        return checkNotNull(outcome)
    }

    /** @param reviewed the preview the author agreed to. A different result means something changed since. */
    suspend fun change(source: EditSource, selected: EventSelection?, reviewed: Outcome? = null) {
        db.withTransaction {
            val outcome = apply(source, selected)
            if (reviewed != null && outcome.comparable() != reviewed.comparable()) {
                throw TemporalRecordRepository.ConcurrentEdit(source.recordCode)
            }
        }
    }

    /** A basis separated from its event gets a new code on every run. */
    private fun Outcome.comparable() = copy(basis = basis.copy(code = "", revision = 0))

    private suspend fun apply(source: EditSource, selected: EventSelection?): Outcome {
        val stale = TemporalRecordRepository.ConcurrentEdit(source.recordCode)
        if (readSource(source.characterId, source.recordCode, source.revision) != source) throw stale
        val owner = source.owner
        val staysAtEvent = selected?.occurs == true && owner?.eventId == selected.id
        var basis = if (staysAtEvent || owner == null) source.basis else times.release(source.basis, source.characterId)
        if (source.reference != null) writer.removeReference(source.recordCode)
        if (selected != null) {
            val event = eventDao.getEventById(selected.id)?.takeIf { it.code == selected.code } ?: throw stale
            val character = db.characterDao().getCharacterById(source.characterId) ?: throw stale
            val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
            if (!db.canRecordUse(event, novel?.universeId, novel?.id)) throw stale
            val code = event.code?.takeIf { it.isNotBlank() } ?: generateEntityCode().also { eventDao.assignEventCode(event.id, it) }
            if (!selected.occurs) writer.put(TemporalEventReference(source.recordCode, event.id, code))
            else if (!staysAtEvent) {
                basis = times.occurAt(basis, event, code, novel?.id?.let { timeDao.novelCalendar(it) }?.calendarCode)
            }
        }
        return outcome(basis, source.characterId)
    }

    private suspend fun outcome(basis: TemporalBasis, characterId: Long): Outcome {
        val live = timeDao.recordsOn(listOf(basis.code)).filter { !it.withdrawn && it.characterId != null }
        val (own, others) = live.partition { it.characterId == characterId }
        val contested = own.groupBy { Triple(it.aspect, it.fieldDefinitionId, it.phase) }.values
            .count { claims -> claims.distinctBy { it.valueKind to it.rawText }.size > 1 }
        return Outcome(basis, basis.calendarCode?.let { timeDao.calendar(it) }?.name, own.size, others.size, contested)
    }

    private suspend fun readSource(characterId: Long, recordCode: String, revision: Long): EditSource {
        val record = timeDao.record(recordCode)
        if (record?.characterId != characterId || record.revision != revision) throw TemporalRecordRepository.ConcurrentEdit(recordCode)
        return EditSource(characterId, recordCode, revision, checkNotNull(timeDao.basis(record.basisCode)),
            timeDao.eventBasis(record.basisCode), timeDao.eventReference(recordCode))
    }
}
