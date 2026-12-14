package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.dao.TemporalRecordDao
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TemporalOperation
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.util.CharacterRepresentativeImage
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.SqlInChunks
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** What one operation did to the recorded time, row by row. A missing side means the row did not exist then. */
internal data class TemporalChanges(
    val records: List<RecordChange> = emptyList(),
    val bases: List<BasisChange> = emptyList(),
    val orders: List<OrderChange> = emptyList(),
    val owners: List<OwnerChange> = emptyList(),
    val references: List<ReferenceChange> = emptyList(),
    /** The records that stood on each occurrence whose date or event changed. Ones added later must not be carried back. */
    val occupants: Map<String, List<String>> = emptyMap()
) {
    data class RecordChange(val before: TemporalAttributeRecord?, val after: TemporalAttributeRecord?)
    data class BasisChange(val before: TemporalBasis?, val after: TemporalBasis?)
    data class OrderChange(val before: TemporalOrderLink?, val after: TemporalOrderLink?)
    data class OwnerChange(val basisCode: String, val before: TemporalEventBasis?, val after: TemporalEventBasis?)
    data class ReferenceChange(val recordCode: String, val before: TemporalEventReference?, val after: TemporalEventReference?)

    val isEmpty: Boolean
        get() = records.isEmpty() && bases.isEmpty() && orders.isEmpty() && owners.isEmpty() && references.isEmpty()
}

/** Collects the rows written while it is in the coroutine's context: the first state before and the last state after. */
private class TemporalRecording : AbstractCoroutineContextElement(Key) {
    class Touched<T>(val before: T?, var after: T?)

    val records = linkedMapOf<String, Touched<TemporalAttributeRecord>>()
    val bases = linkedMapOf<String, Touched<TemporalBasis>>()
    val orders = linkedMapOf<String, Touched<TemporalOrderLink>>()
    val owners = linkedMapOf<String, Touched<TemporalEventBasis>>()
    val references = linkedMapOf<String, Touched<TemporalEventReference>>()

    companion object Key : CoroutineContext.Key<TemporalRecording>
}

/** The way single edits reach the temporal tables, so that an operation being recorded misses none of them. */
internal class TemporalWriter(private val dao: TemporalRecordDao) {
    suspend fun insert(record: TemporalAttributeRecord) =
        note({ it.records }, record.code, { null }, record) { dao.insertRecord(record) }

    suspend fun update(record: TemporalAttributeRecord) =
        note({ it.records }, record.code, { dao.record(record.code) }, record) { dao.updateRecord(record) }

    suspend fun deleteRecord(code: String) = note({ it.records }, code, { dao.record(code) }, null) { dao.deleteRecord(code) }

    suspend fun insert(basis: TemporalBasis) = note({ it.bases }, basis.code, { null }, basis) { dao.insertBasis(basis) }

    suspend fun update(basis: TemporalBasis) =
        note({ it.bases }, basis.code, { dao.basis(basis.code) }, basis) { dao.updateBasis(basis) }

    suspend fun deleteBasis(code: String) = note({ it.bases }, code, { dao.basis(code) }, null) { dao.deleteBasis(code) }

    suspend fun insert(link: TemporalOrderLink) = note({ it.orders }, link.code, { null }, link) { dao.insertOrder(link) }

    suspend fun update(link: TemporalOrderLink) =
        note({ it.orders }, link.code, { dao.orderLink(link.code) }, link) { dao.updateOrder(link) }

    suspend fun deleteOrder(code: String) = note({ it.orders }, code, { dao.orderLink(code) }, null) { dao.deleteOrder(code) }

    suspend fun put(owner: TemporalEventBasis) =
        note({ it.owners }, owner.basisCode, { dao.eventBasis(owner.basisCode) }, owner) { dao.putEventBasis(owner) }

    suspend fun removeOwner(basisCode: String) =
        note({ it.owners }, basisCode, { dao.eventBasis(basisCode) }, null) { dao.removeEventBasis(basisCode) }

    suspend fun put(reference: TemporalEventReference) =
        note({ it.references }, reference.recordCode, { dao.eventReference(reference.recordCode) }, reference) {
            dao.putEventReference(reference)
        }

    suspend fun removeReference(recordCode: String) =
        note({ it.references }, recordCode, { dao.eventReference(recordCode) }, null) { dao.removeEventReference(recordCode) }

    private suspend fun <T : Any> note(
        table: (TemporalRecording) -> MutableMap<String, TemporalRecording.Touched<T>>, key: String,
        stored: suspend () -> T?, after: T?, write: suspend () -> Unit
    ) {
        coroutineContext[TemporalRecording]?.let(table)?.let { rows ->
            val known = rows[key]
            if (known == null) rows[key] = TemporalRecording.Touched(stored(), after) else known.after = after
        }
        write()
    }
}

/**
 * Keeps what an operation replaced, in the operation's own transaction, and puts it back on request.
 *
 * Taking an operation back never touches what was written after it: every row must still say what the operation left
 * there. Revisions are not compared, because undoing a later edit returns the statement but not its number.
 */
internal class TemporalJournal(private val db: AppDatabase) {
    /** @param operation the entry to undo, or null when nothing was changed. */
    data class Recorded<T>(val value: T, val operation: Long?)

    data class Subject(val characterName: String, val aspect: TemporalAspect, val fieldName: String)

    data class Entry(
        val id: Long, val kind: TemporalOperationKind, val undone: Boolean, val appliedAt: Long,
        val subjects: List<Subject>,
        /** The occurrence that moved, for an operation about a date. */
        val moved: Pair<TemporalBasis, TemporalBasis>?
    )

    enum class Reason { EDITED, JOINED, EVENT, IMAGE, ORDER }

    sealed interface Outcome {
        data object Done : Outcome
        /** The entry is no longer kept, or already is as asked. */
        data object Settled : Outcome
        data class Blocked(val reasons: Map<Reason, List<Subject>>) : Outcome
    }

    private class Contradiction : RuntimeException()

    private val dao = db.temporalRecordDao()
    private val writer = TemporalWriter(dao)
    private val gson = Gson()

    suspend fun <T> record(characterId: Long, kind: TemporalOperationKind, action: suspend () -> T): Recorded<T> = db.withTransaction {
        val (value, changes) = watch(action)
        if (changes.isEmpty) return@withTransaction Recorded(value, null)
        val id = dao.insertOperation(TemporalOperation(characterId = characterId, kind = kind, changes = gson.toJson(changes)))
        dao.dropOldOperations(characterId, KEPT)
        Recorded(value, id)
    }

    fun observe(characterId: Long) = dao.observeOperations(characterId).map { rows -> rows.map { entry(it) } }

    /** Takes the operation back ([undo]) or applies it again. */
    suspend fun turn(id: Long, undo: Boolean): Outcome = try {
        db.withTransaction {
            val stored = dao.operation(id)?.takeIf { it.undone != undo } ?: return@withTransaction Outcome.Settled
            val changes = read(stored)
            val blocked = blockers(changes)
            if (blocked.isNotEmpty()) return@withTransaction Outcome.Blocked(blocked)
            val (_, reversed) = watch { reverse(changes) }
            dao.updateOperation(stored.copy(undone = undo, changes = gson.toJson(reversed)))
            Outcome.Done
        }
    } catch (_: Contradiction) {
        Outcome.Blocked(mapOf(Reason.ORDER to emptyList()))
    }

    /** A moved image file is the same statement, so what is kept for undoing follows it. */
    suspend fun followRenames(moved: (String) -> String?) = db.withTransaction {
        rewriteKept(dao.allOperations()) { record -> record.rawText?.takeIf { record.aspect == TemporalAspect.IMAGE }?.let(moved) }
    }

    /** A respelled term is the same statement too. Otherwise undoing an earlier edit would bring the retired spelling back. */
    suspend fun followTerms(fieldId: Long, respelled: (characterId: Long, text: String) -> String?) = db.withTransaction {
        // The stored rows name their field, so the pattern leaves out the operations of other items. It may let in a few more.
        rewriteKept(dao.operationsLike("%\"fieldDefinitionId\":$fieldId%")) { record ->
            val characterId = record.characterId?.takeIf { record.fieldDefinitionId == fieldId } ?: return@rewriteKept null
            record.rawText?.let { respelled(characterId, it) }
        }
    }

    private suspend fun rewriteKept(operations: List<TemporalOperation>, text: (TemporalAttributeRecord) -> String?) {
        fun TemporalAttributeRecord.rewritten() = text(this)?.let { copy(rawText = it) } ?: this
        for (stored in operations) {
            val changes = read(stored)
            val records = changes.records.map { TemporalChanges.RecordChange(it.before?.rewritten(), it.after?.rewritten()) }
            if (records != changes.records) dao.updateOperation(stored.copy(changes = gson.toJson(changes.copy(records = records))))
        }
    }

    private suspend fun <T> watch(action: suspend () -> T): Pair<T, TemporalChanges> {
        val recording = TemporalRecording()
        val value = withContext(recording) { action() }
        val bases = recording.bases.values.filter { it.before != it.after }
        val owners = recording.owners.filterValues { it.before != it.after }
        val watched = bases.mapNotNull { row -> row.after?.takeIf { row.before != null }?.code } + owners.keys
        return value to TemporalChanges(
            recording.records.values.filter { it.before != it.after }.map { TemporalChanges.RecordChange(it.before, it.after) },
            bases.map { TemporalChanges.BasisChange(it.before, it.after) },
            recording.orders.values.filter { it.before != it.after }.map { TemporalChanges.OrderChange(it.before, it.after) },
            owners.map { (code, row) -> TemporalChanges.OwnerChange(code, row.before, row.after) },
            recording.references.filterValues { it.before != it.after }
                .map { (code, row) -> TemporalChanges.ReferenceChange(code, row.before, row.after) },
            watched.distinct().associateWith { code -> dao.recordsOn(listOf(code)).map { it.code }.sorted() }
        )
    }

    private suspend fun blockers(changes: TemporalChanges): Map<Reason, List<Subject>> {
        val found = linkedMapOf<Reason, MutableList<TemporalAttributeRecord>>()
        fun block(reason: Reason, record: TemporalAttributeRecord? = null) {
            found.getOrPut(reason) { mutableListOf() }.apply { record?.let(::add) }
        }
        val newBases = changes.bases.filter { it.before == null }.mapNotNullTo(hashSetOf()) { it.after?.code }
        val returning = changes.bases.filter { it.after == null }.mapNotNullTo(hashSetOf()) { it.before?.code }
        val owners = changes.owners.associateBy { it.basisCode }
        val references = changes.references.associateBy { it.recordCode }

        for ((before, after) in changes.records) {
            val subject = checkNotNull(after ?: before)
            val current = dao.record(subject.code)
            val intact = if (after == null) current == null else current != null && current.states(after)
            // A record waiting in the trash is found again by its revision, so it is left exactly as it is.
            val attached = current?.let { it.characterId != null && (it.aspect != TemporalAspect.FIELD || it.fieldDefinitionId != null) }
                ?: subject.fieldDefinitionId?.let { db.fieldDefinitionDao().getFieldById(it) != null } ?: (subject.aspect != TemporalAspect.FIELD)
            val citedLater = before == null && subject.code !in references && dao.eventReference(subject.code) != null
            if (!intact || !attached || citedLater) block(Reason.EDITED, subject)
            else if (before != null) {
                if (before.basisCode !in returning && dao.basis(before.basisCode) == null) block(Reason.EDITED, subject)
                val image = before.rawText?.takeIf { before.aspect == TemporalAspect.IMAGE && !before.withdrawn && it != after?.rawText }
                if (image != null && !imageRemains(before, image)) block(Reason.IMAGE, before)
            }
        }
        for ((before, after) in changes.bases) {
            val code = checkNotNull(after ?: before).code
            val current = dao.basis(code)
            val intact = if (after == null) current == null else current?.copy(revision = after.revision) == after
            // A date that an event has taken over since is the event's to move.
            val ownedLater = code !in owners && dao.eventBasis(code)?.eventId != null
            if (!intact || ownedLater) block(Reason.EDITED)
        }
        for ((before, after) in changes.orders) {
            val link = checkNotNull(after ?: before)
            val current = dao.orderLink(link.code)
            if (if (after == null) current != null else current?.copy(revision = after.revision) != after) block(Reason.EDITED)
            if (before != null && listOf(before.earlierBasisCode, before.laterBasisCode).any { it !in returning && dao.basis(it) == null }) {
                block(Reason.EDITED)
            }
        }
        for ((code, before, after) in changes.owners) {
            val current = dao.eventBasis(code)
            if (if (after == null) current != null else current?.says(after) != true) block(Reason.EVENT)
            val eventId = before?.eventId ?: continue
            val event = db.timelineDao().getEventById(eventId)
            val basis = changes.bases.firstOrNull { (it.after ?: it.before)?.code == code }?.before ?: dao.basis(code)
            val holder = dao.eventBasisOf(eventId)?.basisCode?.takeIf { it != code }
            val taken = holder != null && (holder !in owners || owners[holder]?.before?.eventId == eventId)
            if (event == null || basis == null || taken || basis != basis.withDate(event.recordedDate())) block(Reason.EVENT)
        }
        for ((code, before, after) in changes.references) {
            val current = dao.eventReference(code)
            val intact = if (after == null) current == null else current != null && current.eventId == after.eventId && current.eventCode == after.eventCode
            val eventId = before?.eventId
            if (!intact || (eventId != null && db.timelineDao().getEventById(eventId) == null)) block(Reason.EVENT)
        }
        for ((basisCode, known) in changes.occupants) {
            if (basisCode in newBases) continue
            dao.recordsOn(listOf(basisCode)).filter { it.code !in known }.forEach { block(Reason.JOINED, it) }
        }
        return found.mapValues { (_, records) -> subjects(records) }
    }

    private suspend fun reverse(changes: TemporalChanges) {
        val added = changes.bases.filter { it.before == null }.map { checkNotNull(it.after) }
        val addedCodes = added.mapTo(hashSetOf()) { it.code }
        for ((before, after) in changes.bases) if (before != null) {
            if (after == null) writer.insert(before.copy(revision = before.revision + 1))
            else writer.update(before.copy(revision = checkNotNull(dao.basis(before.code)).revision + 1))
        }
        for ((before, after) in changes.records) {
            val current = after?.let { checkNotNull(dao.record(it.code)) }
            when {
                before == null -> writer.deleteRecord(checkNotNull(current).code)
                current == null -> writer.insert(before.copy(revision = before.revision + 1))
                else -> writer.update(current.copy(basisCode = before.basisCode, phase = before.phase, valueKind = before.valueKind,
                    rawText = before.rawText, note = before.note, withdrawn = before.withdrawn, revision = current.revision + 1))
            }
        }
        val addedOrders = changes.orders.filter { it.before == null }.map { checkNotNull(it.after) }
        for ((before, after) in changes.orders) {
            if (before != null) {
                if (after == null) writer.insert(before.copy(revision = before.revision + 1))
                else writer.update(before.copy(revision = checkNotNull(dao.orderLink(before.code)).revision + 1))
            } else if (checkNotNull(after).ends.none { it in addedCodes }) writer.deleteOrder(after.code)
        }
        // An event stands for one occurrence at a time, so the old place is cleared before another is taken.
        for ((code, before) in changes.owners) if (before == null && code !in addedCodes) writer.removeOwner(code)
        for ((_, before) in changes.owners) if (before != null) writer.put(before.copy(deletionSnapshotId = inTrash(before.deletionSnapshotId)))
        for ((code, before) in changes.references) {
            if (before != null) writer.put(before.copy(deletionSnapshotId = inTrash(before.deletionSnapshotId)))
            else if (dao.record(code) != null) writer.removeReference(code)
        }
        dropUnused(added, addedOrders.map { it.code }.toSet())
        requireConsistent(changes)
    }

    /**
     * An occurrence made by the operation goes with it unless something written since still refers to it. Then the
     * orders copied for it stay too, because the later record is read with them. Period ends are coordinates, not statements.
     */
    private suspend fun dropUnused(added: List<TemporalBasis>, ownOrders: Set<String>) {
        for (basis in added) {
            if (basis.kind != TemporalBasisKind.OCCURRENCE || dao.recordsOn(listOf(basis.code)).isNotEmpty()) continue
            val links = dao.retainedLinksFrom(listOf(basis.code)) + dao.retainedLinksTo(listOf(basis.code))
            if (links.any { it.code !in ownOrders }) continue
            for (link in links.distinctBy { it.code }) writer.deleteOrder(link.code)
            if (dao.eventBasis(basis.code) != null) writer.removeOwner(basis.code)
            writer.deleteBasis(basis.code)
        }
    }

    private suspend fun inTrash(snapshotId: Long?) = snapshotId?.takeIf { db.trashSnapshotDao().getImagesById(it) != null }

    private suspend fun requireConsistent(changes: TemporalChanges) {
        val codes = changes.bases.mapNotNullTo(hashSetOf()) { (it.before ?: it.after)?.code }
        changes.orders.mapNotNull { it.before }.flatMapTo(codes) { it.ends }
        val bases = SqlInChunks.flat(codes, query = dao::bases)
        if (TemporalRecordRepository(db).contradicted(bases).isNotEmpty()) throw Contradiction()
    }

    private suspend fun imageRemains(record: TemporalAttributeRecord, path: String): Boolean {
        val character = record.characterId?.let { db.characterDao().getCharacterById(it) } ?: return false
        val wanted = ImagePathMatch.canonical(path)
        return CharacterRepresentativeImage.paths(character.imagePaths).any { ImagePathMatch.canonical(it) == wanted } || File(path).exists()
    }

    private fun read(stored: TemporalOperation): TemporalChanges = gson.fromJson(stored.changes, TemporalChanges::class.java)

    private suspend fun entry(stored: TemporalOperation): Entry {
        val changes = read(stored)
        val basis = changes.bases.firstOrNull { it.before != null && it.after != null }
        // An order or an event link touches no record itself, so it is named after the records that stand on those times.
        val touched = changes.records.map { checkNotNull(it.after ?: it.before) }.ifEmpty {
            val times = changes.occupants.keys + changes.orders.flatMap { checkNotNull(it.after ?: it.before).ends }
            SqlInChunks.flat(times, query = dao::recordsOn).filter { it.characterId == stored.characterId }
        }
        return Entry(stored.id, stored.kind, stored.undone, stored.appliedAt, subjects(touched),
            basis?.let { checkNotNull(it.before) to checkNotNull(it.after) }?.let { if (stored.undone) it.second to it.first else it })
    }

    private suspend fun subjects(records: List<TemporalAttributeRecord>): List<Subject> = records
        .distinctBy { Triple(it.characterCode, it.aspect, it.fieldKeyAtCreation) }
        .map { record ->
            val field = record.fieldDefinitionId?.let { db.fieldDefinitionDao().getFieldById(it) }
            Subject(record.characterId?.let { db.characterDao().getCharacterById(it) }?.name.orEmpty(), record.aspect,
                field?.name ?: record.fieldKeyAtCreation)
        }

    private fun TemporalAttributeRecord.states(other: TemporalAttributeRecord) =
        basisCode == other.basisCode && phase == other.phase && valueKind == other.valueKind && rawText == other.rawText &&
            note == other.note && withdrawn == other.withdrawn

    private fun TemporalEventBasis.says(other: TemporalEventBasis?) =
        other != null && eventId == other.eventId && eventCode == other.eventCode

    private val TemporalOrderLink.ends get() = listOf(earlierBasisCode, laterBasisCode)

    private companion object {
        /** Enough to reach back through a sitting. Older edits are corrected like any other record. */
        const val KEPT = 50
    }
}
