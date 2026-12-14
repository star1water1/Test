package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import java.util.UUID

/**
 * Keeps the basis of each event ([TemporalEventBasis]) at the event's date, and puts records on it or takes them off.
 * Every path that writes event dates calls [follow] or [followOrRevert] in its own transaction, so an event and the
 * records of what happened then are never committed apart.
 */
internal class TemporalEventTimes(private val db: AppDatabase) {
    /** These events cannot take their new dates without contradicting an order the author stated. */
    class OrderBlocked(val events: List<TimelineEvent>) : IllegalStateException()

    /** The record has no calendar and neither does the novel, so the event's numbers cannot be read yet. */
    class CalendarNeeded : IllegalStateException()

    private data class Shifted(val event: TimelineEvent, val from: TemporalBasis, val to: TemporalBasis)

    private val dao = db.temporalRecordDao()
    private val timeline = db.timelineDao()
    private val records = TemporalRecordRepository(db)
    private val writer = TemporalWriter(dao)

    /** Which of these events, given the dates they carry here, would contradict a stated order. Nothing is written. */
    suspend fun blocked(proposed: Collection<TimelineEvent>): List<TimelineEvent> = db.withTransaction {
        blockedAmong(shifted(proposed.associateBy { it.id })).map { it.event }
    }

    /** Brings every basis to its event's stored date and returns how many live records moved. */
    suspend fun follow(): Int = db.withTransaction {
        val shifted = shifted()
        val blocked = blockedAmong(shifted)
        if (blocked.isNotEmpty()) throw OrderBlocked(blocked.map { it.event })
        move(shifted)
    }

    /** For a file whose other rows should still arrive: a contradicting event returns to its earlier date instead. */
    suspend fun followOrRevert(): List<TimelineEvent> = db.withTransaction {
        val shifted = shifted()
        val blocked = blockedAmong(shifted)
        move(shifted - blocked.toSet())
        for ((event, from) in blocked) {
            timeline.update(event.copy(year = requireNotNull(from.year), month = from.month, day = from.day))
        }
        blocked.map { it.event }
    }

    suspend fun liveRecords(eventId: Long): Int = dao.eventBasisOf(eventId)?.let { live(setOf(it.basisCode)).size } ?: 0

    /** Live records that move with these events, counted per character. */
    suspend fun liveRecordsByCharacter(eventIds: Collection<Long>): Map<Long, Int> {
        val wanted = eventIds.toSet()
        val codes = dao.allEventBases().filter { it.eventId in wanted }.mapTo(hashSetOf()) { it.basisCode }
        return live(codes).groupingBy { requireNotNull(it.characterId) }.eachCount()
    }

    /**
     * Makes everything recorded on [source] happen at [event]. The first such basis becomes the event's own; later ones
     * are merged into it with their stated orders, so all that happened then shares one before and one after.
     */
    suspend fun occurAt(source: TemporalBasis, event: TimelineEvent, eventCode: String, workCalendar: String?): TemporalBasis {
        require(source.kind == TemporalBasisKind.OCCURRENCE)
        val owned = dao.eventBasisOf(event.id)
        val target = if (owned == null) {
            val calendar = source.calendarCode ?: workCalendar ?: throw CalendarNeeded()
            val revised = source.copy(calendarCode = calendar).withDate(event.recordedDate())
            val stored = if (revised == source) source else revised.copy(revision = source.revision + 1).also { writer.update(it) }
            writer.put(TemporalEventBasis(source.code, event.id, eventCode))
            stored
        } else {
            val basis = checkNotNull(dao.basis(owned.basisCode))
            if (basis.code != source.code) merge(source.code, basis.code)
            basis
        }
        if (records.contradicted(listOf(target)).isNotEmpty()) throw OrderBlocked(listOf(event))
        // Citing an event says less than happening at it, so the weaker link is not kept beside the stronger one.
        for (reference in SqlInChunks.flat(dao.recordsOn(listOf(target.code)).map { it.code }, query = dao::eventReferences)) {
            if (reference.eventId == event.id) writer.removeReference(reference.recordCode)
        }
        return target
    }

    /**
     * Gives this character's records a date of their own again: the one they had at the event. Records of others stay
     * with the event. Orders stated against the event are copied, so what was known before and after stays known.
     */
    suspend fun release(basis: TemporalBasis, characterId: Long): TemporalBasis {
        val link = dao.eventBasis(basis.code) ?: return basis
        val all = dao.recordsOn(listOf(basis.code))
        val own = all.filter { it.characterId == characterId }
        if (link.eventId == null || own.size == all.size) {
            writer.removeOwner(basis.code)
            return basis
        }
        return basis.copy(code = UUID.randomUUID().toString(), revision = 0).also {
            records.separate(own, it, records.ordersFor(basis.code, it.code))
        }
    }

    private suspend fun merge(source: String, target: String) {
        records.rebind(dao.recordsOn(listOf(source)), target)
        val links = dao.retainedLinksFrom(listOf(source)) + dao.retainedLinksTo(listOf(source))
        for (link in links.distinctBy { it.code }) writer.update(link.onto(source, target).copy(revision = link.revision + 1))
        writer.removeOwner(source)
    }

    private suspend fun shifted(proposed: Map<Long, TimelineEvent> = emptyMap()): List<Shifted> {
        val owners = dao.allEventBases().mapNotNull { link -> link.eventId?.let { it to link.basisCode } }
        if (owners.isEmpty()) return emptyList()
        val bases = SqlInChunks.flat(owners.map { it.second }, query = dao::bases).associateBy { it.code }
        val events = SqlInChunks.flat(owners.map { it.first }, query = timeline::getEventsByIds).associateBy { it.id } + proposed
        return owners.mapNotNull { (eventId, code) ->
            val event = events[eventId] ?: return@mapNotNull null
            val basis = bases.getValue(code)
            val next = basis.withDate(event.recordedDate())
            if (next == basis) null else Shifted(event, basis, next.copy(revision = basis.revision + 1))
        }
    }

    private suspend fun blockedAmong(shifted: List<Shifted>): List<Shifted> {
        if (shifted.isEmpty()) return emptyList()
        val codes = records.contradicted(shifted.map { it.to })
        return shifted.filter { it.to.code in codes }
    }

    private suspend fun move(shifted: List<Shifted>): Int {
        for (item in shifted) writer.update(item.to)
        return live(shifted.mapTo(hashSetOf()) { it.to.code }).size
    }

    private suspend fun live(basisCodes: Set<String>): List<TemporalAttributeRecord> =
        SqlInChunks.flat(basisCodes, query = dao::recordsOn).filter { !it.withdrawn && it.characterId != null }
}

internal fun TemporalOrderLink.onto(from: String, to: String) = copy(
    earlierBasisCode = if (earlierBasisCode == from) to else earlierBasisCode,
    laterBasisCode = if (laterBasisCode == from) to else laterBasisCode
)

/** An event always has a year. A day without a month says nothing about the date and is left out. */
internal fun TimelineEvent.recordedDate(): Date {
    val known = month?.takeIf { it > 0 }
    return Date(year, known, day?.takeIf { known != null && it > 0 })
}

/** The events a character's records can be tied to: those of the same universe or of the character's novel. */
internal suspend fun AppDatabase.canRecordUse(event: TimelineEvent, universeId: Long?, novelId: Long?): Boolean =
    event.universeId == universeId || (novelId != null && novelId in timelineDao().getNovelIdsForEvent(event.id))
