package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.TemporalFieldResolver
import com.novelcharacter.app.util.TemporalFieldResolver.Boundary
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TemporalValueComparison
import java.util.UUID

/** Transaction boundary for new ordinary-field facts. Legacy rows and profile projections have separate lifecycles. */
internal class TemporalRecordRepository(private val db: AppDatabase) {
    data class Target(val characterId: Long, val fieldId: Long)

    sealed interface Time {
        data class Occurrence(val code: String, val phase: Phase = Phase.AT) : Time
        data class NewOccurrence(val code: String, val calendar: String?, val date: Date?, val phase: Phase = Phase.AT) : Time
        data class PeriodEnd(val calendar: String, val date: Date) : Time
    }

    data class Content(val time: Time, val value: Value, val note: String = "")
    data class ConcurrentEdit(val code: String) : IllegalStateException(code)
    data class ConflictReview(
        val proposed: TemporalAttributeRecord,
        val records: Map<String, Long>,
        val field: FieldDefinition,
        val basisRevision: Long
    ) : IllegalStateException()
    data class InvalidOrder(val result: TemporalFieldResolver.Result.Unsupported) : IllegalArgumentException()
    class BackupConflict : IllegalStateException()

    data class BasisDatePlan(
        val original: TemporalBasis,
        val date: Date?,
        val evidence: TimeEvidence,
        val problem: TemporalFieldResolver.Result.Unsupported?
    )

    data class TimeEvidence(
        val bases: Map<String, TemporalBasis>,
        val links: Set<TemporalOrderLink>,
        val records: Set<TemporalAttributeRecord>
    )

    data class BoundaryReference(val basisCode: String, val phase: Phase)

    sealed interface OrderEdit {
        data class ChangeBoundaries(val earlier: BoundaryReference, val later: BoundaryReference) : OrderEdit
        data object Withdraw : OrderEdit
        data object Restore : OrderEdit
    }

    data class OrderPlan(
        val original: TemporalOrderLink,
        val edit: OrderEdit,
        val revised: TemporalOrderLink,
        val evidence: TimeEvidence,
        val problem: TemporalFieldResolver.Result.Unsupported?
    )

    private val dao = db.temporalRecordDao()

    suspend fun registerCalendar(calendar: TemporalCalendar) = db.withTransaction {
        require(calendar.code.isNotBlank() && calendar.name.isNotBlank())
        val current = dao.calendar(calendar.code)
        if (current == null) dao.insertCalendar(calendar) else require(current == calendar)
    }

    suspend fun create(
        code: String,
        target: Target,
        kind: Kind,
        content: Content,
        reviewedConflict: ConflictReview? = null
    ): TemporalAttributeRecord = db.withTransaction {
        require(code.isNotBlank())
        val (character, field) = requireTarget(target)
        val universeCode = field.universeId?.let { checkNotNull(db.universeDao().getUniverseById(it)).code }
        val (basis, phase) = storeTime(content.time)
        val record = TemporalAttributeRecord(
            code, target.characterId, character.code, target.fieldId, field.key, universeCode,
            basis.code, phase, kind, content.value.kind(), (content.value as? Value.Text)?.raw, content.note
        )
        val current = dao.record(code)
        if (current != null) {
            if (current != record) throw ConcurrentEdit(code)
            return@withTransaction current
        }
        requireReviewedConflict(record, target, field, reviewedConflict)
        dao.insertRecord(record)
        record
    }

    suspend fun correct(
        code: String,
        expectedRevision: Long,
        content: Content,
        reviewedConflict: ConflictReview? = null
    ): TemporalAttributeRecord = db.withTransaction {
        val current = requireRevision(code, expectedRevision)
        require(!current.withdrawn)
        val target = current.target()
        val (_, field) = requireTarget(target)
        val (basis, phase) = storeTime(content.time)
        val revised = current.copy(
            basisCode = basis.code, phase = phase, valueKind = content.value.kind(),
            rawText = (content.value as? Value.Text)?.raw, note = content.note
        )
        if (revised == current) return@withTransaction current
        requireReviewedConflict(revised, target, field, reviewedConflict)
        revised.copy(revision = current.revision + 1).also { dao.updateRecord(it) }
    }

    suspend fun withdraw(code: String, expectedRevision: Long): TemporalAttributeRecord = db.withTransaction {
        val current = requireRevision(code, expectedRevision)
        require(!current.withdrawn)
        current.copy(withdrawn = true, revision = current.revision + 1).also { dao.updateRecord(it) }
    }

    suspend fun restore(
        code: String,
        expectedRevision: Long,
        reviewedConflict: ConflictReview? = null
    ): TemporalAttributeRecord = db.withTransaction {
        val current = requireRevision(code, expectedRevision)
        require(current.withdrawn)
        val target = current.target()
        val (_, field) = requireTarget(target)
        requireReviewedConflict(current, target, field, reviewedConflict)
        current.copy(withdrawn = false, revision = current.revision + 1).also { dao.updateRecord(it) }
    }

    suspend fun createOrder(code: String, earlier: Time, later: Time): TemporalOrderLink = db.withTransaction {
        require(code.isNotBlank())
        val (from, fromPhase) = storeTime(earlier)
        val (to, toPhase) = storeTime(later)
        val link = TemporalOrderLink(code, from.code, fromPhase, to.code, toPhase)
        val current = dao.orderLink(code)
        if (current != null) {
            if (current != link) throw ConcurrentEdit(code)
            return@withTransaction current
        }
        dao.insertOrder(link)
        loadGraph(setOf(from.code)).orderProblem(from.boundary(fromPhase))?.let { throw InvalidOrder(it) }
        link
    }

    suspend fun planOrder(code: String, edit: OrderEdit): OrderPlan = db.withTransaction {
        orderPlan(requireNotNull(dao.orderLink(code)), edit)
    }

    suspend fun applyOrder(plan: OrderPlan): TemporalOrderLink = db.withTransaction {
        if (dao.orderLink(plan.original.code) != plan.original) throw ConcurrentEdit(plan.original.code)
        val current = orderPlan(plan.original, plan.edit)
        if (current != plan) throw ConcurrentEdit(plan.original.code)
        current.problem?.let { throw InvalidOrder(it) }
        if (current.revised == current.original) return@withTransaction current.original
        current.revised.copy(revision = current.original.revision + 1).also { dao.updateOrder(it) }
    }

    private suspend fun orderPlan(link: TemporalOrderLink, edit: OrderEdit): OrderPlan {
        val revised = when (edit) {
            OrderEdit.Withdraw -> link.copy(withdrawn = true)
            OrderEdit.Restore -> link.copy(withdrawn = false)
            is OrderEdit.ChangeBoundaries -> {
                require(!link.withdrawn)
                link.copy(
                    earlierBasisCode = edit.earlier.basisCode, earlierPhase = edit.earlier.phase,
                    laterBasisCode = edit.later.basisCode, laterPhase = edit.later.phase
                )
            }
        }
        val graph = loadGraph(setOf(link.earlierBasisCode, link.laterBasisCode, revised.earlierBasisCode, revised.laterBasisCode))
        val earlier = graph.bases[revised.earlierBasisCode]
        requirePhase(earlier, revised.earlierPhase)
        requirePhase(graph.bases[revised.laterBasisCode], revised.laterPhase)
        val problem = if (revised.withdrawn) null else {
            graph.withLink(revised).orderProblem(checkNotNull(earlier).boundary(revised.earlierPhase))
        }
        return OrderPlan(link, edit, revised, timeEvidence(graph), problem)
    }

    /** An occurrence can keep its identity even after every record on it has been withdrawn. */
    suspend fun planBasisDate(code: String, date: Date?): BasisDatePlan = db.withTransaction {
        basisDatePlan(code, date)
    }

    suspend fun correctBasisDate(plan: BasisDatePlan): TemporalBasis = db.withTransaction {
        val current = basisDatePlan(plan.original.code, plan.date)
        if (current != plan) throw ConcurrentEdit(plan.original.code)
        current.problem?.let { throw InvalidOrder(it) }
        val revised = current.original.withDate(current.date)
        if (revised == current.original) return@withTransaction current.original
        revised.copy(revision = revised.revision + 1).also { dao.updateBasis(it) }
    }

    private suspend fun basisDatePlan(code: String, date: Date?): BasisDatePlan {
        val basis = requireNotNull(dao.basis(code))
        require(basis.kind == TemporalBasisKind.OCCURRENCE)
        val graph = loadGraph(setOf(code))
        val revised = basis.withDate(date)
        val problem = graph.withBasis(revised).orderProblem(revised.boundary(Phase.AT))
        return BasisDatePlan(basis, date, timeEvidence(graph), problem)
    }

    private suspend fun timeEvidence(graph: Graph): TimeEvidence = TimeEvidence(
        graph.bases, graph.links, SqlInChunks.flat(graph.basisCodes, query = dao::recordsOn).toSet()
    )

    suspend fun resolve(target: Target, time: Time): TemporalFieldResolver.Result = db.withTransaction {
        val (_, field) = requireTarget(target)
        val records = dao.activeRecords(target.characterId, target.fieldId)
        val codes = records.mapTo(linkedSetOf()) { it.basisCode }
        val query = when (time) {
            is Time.Occurrence -> {
                val basis = requireNotNull(dao.basis(time.code))
                require(basis.kind == TemporalBasisKind.OCCURRENCE)
                codes.add(basis.code)
                basis.boundary(time.phase)
            }
            is Time.PeriodEnd -> {
                requireCalendar(time.calendar)
                dao.periodEnd(time.calendar, time.date.key())?.let { codes.add(it.code) }
                Boundary.PeriodEnd(time.calendar, time.date)
            }
            is Time.NewOccurrence -> error("An occurrence must exist before it can be queried")
        }
        loadGraph(codes).resolve(query, records, TemporalValueComparison(field)::key)
    }

    suspend fun backupSnapshot(): TemporalBackupSnapshot = db.withTransaction { readBackupSnapshot() }

    /** Whole-snapshot restore for an empty temporal store. An identical retry does not mutate the store. */
    suspend fun restoreBackup(snapshot: TemporalBackupSnapshot) = db.withTransaction {
        val incoming = snapshot.copy(
            calendars = snapshot.calendars.sortedBy { it.code },
            bases = snapshot.bases.sortedBy { it.code },
            order = snapshot.order.sortedBy { it.code },
            records = snapshot.records.sortedBy { it.fact.code }
        )
        val current = readBackupSnapshot()
        if (incoming == current) return@withTransaction
        if (!current.isEmpty) throw BackupConflict()

        val characters = SqlInChunks.flat(
            incoming.records.filter { it.hasCharacterReference }.map { it.fact.characterCode }.distinct(),
            query = db.characterDao()::getCharactersByCodes
        ).associateBy { it.code }
        val universes = db.universeDao().getAllUniversesList().associate { it.id to it.code }
        val fields = db.fieldDefinitionDao().getAllFieldsList().groupBy { it.reference(universes) }
        val bases = incoming.bases.associateBy { it.code }
        for (calendar in incoming.calendars) {
            require(calendar.code.isNotBlank() && calendar.name.isNotBlank())
            dao.insertCalendar(calendar)
        }
        for (basis in incoming.bases) {
            require(basis.code.isNotBlank() && basis.revision >= 0)
            require(basis.year != null || (basis.month == null && basis.day == null))
            val date = basis.date()
            when (basis.kind) {
                TemporalBasisKind.OCCURRENCE -> require(basis.periodKey == null)
                TemporalBasisKind.PERIOD_END -> require(basis.calendarCode != null && date != null && basis.periodKey == date.key())
            }
            dao.insertBasis(basis)
        }
        for (link in incoming.order) {
            require(link.code.isNotBlank() && link.revision >= 0)
            requirePhase(bases[link.earlierBasisCode], link.earlierPhase)
            requirePhase(bases[link.laterBasisCode], link.laterPhase)
            dao.insertOrder(link)
        }
        val checkedBases = hashSetOf<String>()
        for (link in incoming.order) {
            if (link.withdrawn || link.earlierBasisCode in checkedBases) continue
            val graph = loadGraph(setOf(link.earlierBasisCode))
            val boundary = bases.getValue(link.earlierBasisCode).boundary(link.earlierPhase)
            graph.orderProblem(boundary)?.let { throw InvalidOrder(it) }
            checkedBases.addAll(graph.basisCodes)
        }
        for ((record, hasCharacterReference, fieldReference) in incoming.records) {
            require(record.code.isNotBlank() && record.characterCode.isNotBlank() && record.fieldKeyAtCreation.isNotBlank())
            require(record.revision >= 0 && (record.rawText != null) == (record.valueKind == TemporalValueKind.TEXT))
            requirePhase(bases[record.basisCode], record.phase)
            val characterId = if (hasCharacterReference) requireNotNull(characters[record.characterCode]).id else null
            val fieldId = fieldReference?.let { requireNotNull(fields[it]?.singleOrNull()).id }
            dao.insertRecord(record.copy(characterId = characterId, fieldDefinitionId = fieldId))
        }
    }

    private suspend fun readBackupSnapshot(): TemporalBackupSnapshot {
        val records = dao.allRecords()
        val fieldIds = records.mapNotNull { it.fieldDefinitionId }.distinct()
        val fields = SqlInChunks.flat(fieldIds, query = db.fieldDefinitionDao()::getFieldsByIds).associateBy { it.id }
        val universes = if (fields.values.any { it.universeId != null }) {
            db.universeDao().getAllUniversesList().associate { it.id to it.code }
        } else emptyMap()
        return TemporalBackupSnapshot(
            dao.allCalendars(), dao.allBases(), dao.allOrderLinks(),
            records.map { record ->
                TemporalBackupSnapshot.Record(
                    record.copy(characterId = null, fieldDefinitionId = null),
                    record.characterId != null,
                    record.fieldDefinitionId?.let { fields.getValue(it).reference(universes) }
                )
            }
        )
    }

    private fun requirePhase(basis: TemporalBasis?, phase: Phase) {
        requireNotNull(basis)
        require(basis.kind == TemporalBasisKind.OCCURRENCE || phase == Phase.AT)
    }

    private fun FieldDefinition.reference(universes: Map<Long, String>) =
        TemporalBackupSnapshot.FieldReference(universeId?.let(universes::getValue), key)

    private suspend fun requireTarget(target: Target): Pair<Character, FieldDefinition> {
        val character = requireNotNull(db.characterDao().getCharacterById(target.characterId))
        val field = requireNotNull(db.fieldDefinitionDao().getFieldById(target.fieldId))
        val universeId = character.novelId?.let { db.novelDao().getNovelById(it)?.universeId }
        require(field.universeId == universeId && field.entityType == FieldDefinition.ENTITY_CHARACTER)
        require(field.fieldType != null && field.fieldType != FieldType.CALCULATED && !field.key.startsWith("__"))
        require(SemanticRole.fromConfig(field.config)?.linkedKey.isNullOrEmpty())
        return character to field
    }

    private fun TemporalAttributeRecord.target() = Target(requireNotNull(characterId), requireNotNull(fieldDefinitionId))

    private suspend fun requireRevision(code: String, expectedRevision: Long): TemporalAttributeRecord {
        val current = dao.record(code)
        if (current?.revision != expectedRevision) throw ConcurrentEdit(code)
        return current
    }

    private suspend fun requireReviewedConflict(
        record: TemporalAttributeRecord,
        target: Target,
        field: FieldDefinition,
        reviewed: ConflictReview?
    ) {
        val comparison = TemporalValueComparison(field)
        val proposedKey = comparison.key(record.value())
        val conflicts = dao.activeRecords(target.characterId, target.fieldId).filter {
            it.code != record.code && it.basisCode == record.basisCode && it.phase == record.phase &&
                comparison.key(it.value()) != proposedKey
        }.associate { it.code to it.revision }
        if (conflicts.isEmpty() && reviewed == null) return
        val basisRevision = checkNotNull(dao.basis(record.basisCode)).revision
        val expected = ConflictReview(record, conflicts, field, basisRevision)
        if (reviewed != expected) throw expected
    }

    private suspend fun requireCalendar(code: String) {
        requireNotNull(dao.calendar(code))
    }

    private suspend fun storeTime(time: Time): Pair<TemporalBasis, Phase> = when (time) {
        is Time.Occurrence -> {
            val basis = requireNotNull(dao.basis(time.code))
            require(basis.kind == TemporalBasisKind.OCCURRENCE)
            basis to time.phase
        }
        is Time.NewOccurrence -> {
            require(time.code.isNotBlank())
            time.calendar?.let { requireCalendar(it) }
            val basis = TemporalBasis(
                time.code, time.calendar, TemporalBasisKind.OCCURRENCE,
                time.date?.year, time.date?.month, time.date?.day, periodKey = null
            )
            val current = dao.basis(time.code)
            if (current == null) dao.insertBasis(basis) else require(current == basis)
            basis to time.phase
        }
        is Time.PeriodEnd -> {
            requireCalendar(time.calendar)
            val key = time.date.key()
            val basis = dao.periodEnd(time.calendar, key) ?: TemporalBasis(
                UUID.randomUUID().toString(), time.calendar, TemporalBasisKind.PERIOD_END,
                time.date.year, time.date.month, time.date.day, key
            ).also { dao.insertBasis(it) }
            basis to Phase.AT
        }
    }

    private suspend fun loadGraph(roots: Set<String>): Graph {
        val visited = linkedSetOf<String>()
        val links = linkedSetOf<TemporalOrderLink>()
        var frontier = roots
        while (frontier.isNotEmpty()) {
            visited.addAll(frontier)
            val found = SqlInChunks.flat(frontier, query = dao::linksFrom) +
                SqlInChunks.flat(frontier, query = dao::linksTo)
            links.addAll(found)
            frontier = found.flatMap { listOf(it.earlierBasisCode, it.laterBasisCode) }
                .filterTo(linkedSetOf()) { it !in visited }
        }
        return Graph(SqlInChunks.flat(visited, query = dao::bases).associateBy { it.code }, links)
    }

    private class Graph(val bases: Map<String, TemporalBasis>, val links: Set<TemporalOrderLink>) {
        val basisCodes: Set<String> get() = bases.keys

        fun withBasis(basis: TemporalBasis) = Graph(bases + (basis.code to basis), links)

        fun withLink(link: TemporalOrderLink) = Graph(bases, links.filterTo(linkedSetOf()) { it.code != link.code } + link)

        fun orderProblem(query: Boundary): TemporalFieldResolver.Result.Unsupported? =
            resolve(query, emptyList()) as? TemporalFieldResolver.Result.Unsupported

        fun resolve(
            query: Boundary,
            records: List<TemporalAttributeRecord>,
            valueKey: (Value) -> Any = { it }
        ): TemporalFieldResolver.Result =
            TemporalFieldResolver.resolve(
                query,
                records.map { TemporalFieldResolver.Fact(it.code, it.kind, bases.getValue(it.basisCode).boundary(it.phase), it.value()) },
                bases.values.filter { it.kind == TemporalBasisKind.OCCURRENCE }
                    .associate { it.code to TemporalFieldResolver.Anchor(it.calendarCode, it.date()) },
                links.map {
                    TemporalFieldResolver.Before(
                        it.code, bases.getValue(it.earlierBasisCode).boundary(it.earlierPhase),
                        bases.getValue(it.laterBasisCode).boundary(it.laterPhase)
                    )
                },
                valueKey
            )
    }
}

private fun Date.key(): String = listOf(year, month, day).joinToString("/") { it?.toString().orEmpty() }

private fun TemporalBasis.date(): Date? = year?.let { Date(it, month, day) }

private fun TemporalBasis.withDate(date: Date?) = copy(year = date?.year, month = date?.month, day = date?.day)

private fun TemporalBasis.boundary(phase: Phase): Boundary = when (kind) {
    TemporalBasisKind.OCCURRENCE -> Boundary.Around(code, phase)
    TemporalBasisKind.PERIOD_END -> Boundary.PeriodEnd(requireNotNull(calendarCode), requireNotNull(date()))
}

private fun TemporalAttributeRecord.value(): Value = when (valueKind) {
    TemporalValueKind.TEXT -> Value.Text(requireNotNull(rawText))
    TemporalValueKind.UNKNOWN -> Value.Unknown
    TemporalValueKind.CLEAR -> Value.Clear
}

private fun Value.kind(): TemporalValueKind = when (this) {
    is Value.Text -> TemporalValueKind.TEXT
    Value.Unknown -> TemporalValueKind.UNKNOWN
    Value.Clear -> TemporalValueKind.CLEAR
    Value.NoRecord -> error("No record is a query result")
}
