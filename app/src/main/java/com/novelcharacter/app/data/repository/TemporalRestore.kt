package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import java.io.File

/**
 * Puts a chosen backup back over whatever time the app has recorded since. What the backup holds returns to what it
 * says; what only the app holds stays, as with every other category of a merging restore. A replacing restore calls
 * [clear] first, so nothing of the app's is left to stay.
 */
internal class TemporalRestore(private val db: AppDatabase) {
    /** [released] counts the app's own stated orders that the returning dates contradict. They are kept as withdrawn. */
    data class Outcome(val added: Int = 0, val updated: Int = 0, val unchanged: Int = 0, val released: Int = 0)

    private val dao = db.temporalRecordDao()
    private val records = TemporalRecordRepository(db)

    suspend fun restore(snapshot: TemporalBackupSnapshot): Outcome = db.withTransaction {
        val current = records.backupSnapshot()
        if (current.isEmpty || current.withoutImageLocations().sameHistory(snapshot.withoutImageLocations())) {
            records.restoreBackup(snapshot)
            return@withTransaction if (current.isEmpty) Outcome(added = snapshot.records.size) else Outcome(unchanged = snapshot.records.size)
        }
        snapshot.requireValid()
        merge(snapshot, snapshot.over(current) { File(it).exists() }, current)
    }

    /**
     * Empties the recorded time that a replacing restore is about to bring back. Records the trash still points to stay
     * detached from the result, because they return with what was deleted.
     */
    suspend fun clear() = db.withTransaction {
        val kept = dao.trashedRecordCodes().toHashSet()
        val current = records.backupSnapshot()
        dao.deleteAllProfileLinks()
        dao.deleteAllNovelCalendars()
        val (staying, leaving) = dao.allRecords().partition { it.code in kept }
        for (record in leaving) dao.deleteRecord(record.code)
        val bases = staying.mapTo(hashSetOf()) { it.basisCode }
        for (link in current.order) {
            if (link.earlierBasisCode !in bases || link.laterBasisCode !in bases) dao.deleteOrder(link.code)
        }
        for (basis in current.bases) if (basis.code !in bases) dao.deleteBasis(basis.code)
        val calendars = current.bases.filter { it.code in bases }.mapNotNullTo(hashSetOf()) { it.calendarCode }
        for (calendar in current.calendars) if (calendar.code !in calendars) dao.deleteCalendar(calendar.code)
    }

    private suspend fun merge(
        file: TemporalBackupSnapshot, rows: TemporalBackupSnapshot, current: TemporalBackupSnapshot
    ): Outcome {
        val targets = records.snapshotTargets(rows)
        val bases = rows.bases.mapTo(hashSetOf()) { it.code }

        // Both sides may have written down the end of the same year or day on their own. There is only one such moment.
        val ends = rows.bases.filter { it.kind == TemporalBasisKind.PERIOD_END }.associate { (it.calendarCode to it.periodKey) to it.code }
        val sameEnds = current.bases.filter { it.kind == TemporalBasisKind.PERIOD_END && it.code !in bases }
            .mapNotNull { basis -> ends[basis.calendarCode to basis.periodKey]?.let { basis.code to it } }.toMap()
        for (basis in current.bases) {
            if (basis.kind == TemporalBasisKind.PERIOD_END && (basis.code in bases || basis.code in sameEnds)) {
                dao.updateBasis(basis.copy(periodKey = basis.code))
            }
        }

        // Orders only the app knows wait until the returning dates stand, then come back where they still hold.
        val fileOrders = rows.order.mapTo(hashSetOf()) { it.code }
        val ownOrders = current.order.filter { it.code !in fileOrders }
        for (link in ownOrders) if (!link.withdrawn) dao.updateOrder(link.copy(withdrawn = true))
        releaseLinks(file, rows, targets)

        records.writeTimes(rows, targets, replacing = true)
        for ((old, new) in sameEnds) records.rebind(dao.recordsOn(listOf(old)), new)
        val moved = ownOrders.map { link ->
            val onto = sameEnds.entries.fold(link) { changed, (old, new) -> changed.onto(old, new) }
            if (onto == link) link else onto.copy(revision = link.revision + 1)
        }
        for (link in moved) dao.updateOrder(link.copy(withdrawn = true))
        records.writeFacts(rows, targets, replacing = true)
        for (old in sameEnds.keys) dao.deleteBasis(old)

        var released = 0
        for (link in moved) {
            if (link.withdrawn) continue
            dao.updateOrder(link)
            val basis = checkNotNull(dao.basis(link.earlierBasisCode))
            if (records.contradicted(listOf(basis)).isEmpty()) continue
            dao.updateOrder(link.copy(withdrawn = true, revision = link.revision + 1))
            released++
        }

        val before = current.records.associateBy { it.fact.code }
        val (known, added) = rows.records.partition { it.fact.code in before }
        val unchanged = known.count { it == before[it.fact.code] }
        return Outcome(added.size, known.size - unchanged, unchanged, released)
    }

    /** Takes off the app's links that the backup speaks for: whose date an event decides, what is cited, what follows. */
    private suspend fun releaseLinks(
        file: TemporalBackupSnapshot, rows: TemporalBackupSnapshot, targets: TemporalRecordRepository.SnapshotTargets
    ) {
        val bases = file.bases.mapTo(hashSetOf()) { it.code }
        val events = file.eventBases.orEmpty().filter { it.attached }.mapTo(hashSetOf()) { it.eventCode }
        // A link waiting for its event in the trash is written the same way on both sides and keeps waiting.
        val waitingBases = file.eventBases.orEmpty().filter { !it.attached }.associate { it.basisCode to it.eventCode }
        for (link in dao.allEventBases()) {
            val waiting = link.eventId == null && waitingBases[link.basisCode] == link.eventCode
            if (!waiting && (link.basisCode in bases || (link.eventId != null && link.eventCode in events))) dao.removeEventBasis(link.basisCode)
        }
        val recorded = file.records.mapTo(hashSetOf()) { it.fact.code }
        val waitingRecords = file.eventReferences.orEmpty().filter { !it.attached }.associate { it.recordCode to it.eventCode }
        for (link in dao.allEventReferences()) {
            val waiting = link.eventId == null && waitingRecords[link.recordCode] == link.eventCode
            if (!waiting && link.recordCode in recorded) dao.removeEventReference(link.recordCode)
        }
        val items = file.records.filter { it.hasCharacterReference }.mapNotNullTo(hashSetOf()) { row ->
            val subject = if (row.fact.aspect == TemporalAspect.FIELD) row.fieldReference?.let { targets.fields[it] }?.toString()
            else row.fact.aspect.name.lowercase()
            val character = targets.characters[row.fact.characterCode]
            if (subject == null || character == null) null else character to subject
        }
        for (link in dao.profileLinks()) {
            if (link.characterId to link.subject in items) dao.removeProfileLink(link.characterId, link.subject)
        }
    }
}
