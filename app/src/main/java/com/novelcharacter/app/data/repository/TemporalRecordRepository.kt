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
import com.novelcharacter.app.data.model.TemporalNovelCalendar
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
import kotlinx.coroutines.flow.map

/** Transaction boundary for new ordinary-field facts. Legacy rows and profile projections have separate lifecycles. */
internal class TemporalRecordRepository(private val db: AppDatabase) {
    data class Target(val characterId: Long, val fieldId: Long)

    sealed interface Time {
        data class Occurrence(val code: String, val phase: Phase = Phase.AT) : Time
        data class NewOccurrence(val code: String, val calendar: String?, val date: Date?, val phase: Phase = Phase.AT) : Time
        data class PeriodEnd(val calendar: String, val date: Date) : Time
    }

    data class Content(val time: Time, val value: Value, val note: String = "")

    data class ChangeScope(
        val characterId: Long,
        val characterCode: String,
        val novelId: Long?,
        val novelCode: String?,
        val universeId: Long?,
        val universeCode: String?,
        val workCalendarBinding: TemporalNovelCalendar?
    )

    data class ChangeContext(
        val scope: ChangeScope,
        val characterName: String,
        val workCalendar: TemporalCalendar?,
        val calendars: List<TemporalCalendar>,
        val fields: List<FieldDefinition>
    )

    data class ChangeDraft(
        val operationId: UUID,
        val scope: ChangeScope,
        val calendarCode: String?,
        val usesWorkCalendar: Boolean,
        val date: Date?,
        val fields: List<ChangeField>
    )

    data class ChangeField(
        val definition: FieldDefinition,
        val after: Value,
        val before: Value? = null,
        val note: String = ""
    )

    data class ChangeFieldPreview(
        val fieldId: Long,
        val previous: TemporalFieldResolver.Result,
        val before: TemporalFieldResolver.Result,
        val after: TemporalFieldResolver.Result,
        val evidence: TimeEvidence
    )

    data class ChangePlan(val draft: ChangeDraft, val fields: List<ChangeFieldPreview>)

    sealed interface CalendarSelection {
        data class Existing(val code: String) : CalendarSelection
        data class Create(val calendar: TemporalCalendar) : CalendarSelection
        data object Unbound : CalendarSelection
    }

    data class NovelCalendarPlan(
        val novelId: Long,
        val novelCode: String,
        val universeId: Long?,
        val standardYear: Int?,
        val original: TemporalNovelCalendar?,
        val selection: CalendarSelection,
        val calendar: TemporalCalendar?,
        val records: Set<TemporalAttributeRecord>,
        val bases: Map<String, TemporalBasis>
    ) {
        val incomparableRecords: Int
            get() = records.count { record ->
                val basis = bases[record.basisCode]
                calendar == null || basis?.calendarCode != calendar.code || basis.year == null
            }
    }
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
        val problem: TemporalFieldResolver.Result.Unsupported?,
        val workYearImpacts: List<BasisDateImpact>
    )

    data class BasisDateImpact(
        val source: RecordEditSource,
        val values: RecordValueChange,
        val evidence: TimeEvidence
    )

    data class TimeEvidence(
        val bases: Map<String, TemporalBasis>,
        val links: Set<TemporalOrderLink>,
        val records: Set<TemporalAttributeRecord>
    )

    data class BoundaryReference(val basisCode: String, val phase: Phase)

    data class HistoryEntry(
        val record: TemporalAttributeRecord,
        val basis: TemporalBasis,
        val calendar: TemporalCalendar?
    ) {
        val value: Value get() = record.value()
    }

    data class HistoryField(
        val definition: FieldDefinition?,
        val keyAtCreation: String,
        val universeCodeAtCreation: String?,
        val entries: List<HistoryEntry>,
        val canResolve: Boolean
    )

    data class CharacterHistory(val fields: List<HistoryField>, val workCalendar: TemporalCalendar?, val workYear: Int?)

    data class HistoryRead(
        val result: TemporalFieldResolver.Result,
        val evidence: TimeEvidence,
        val calendars: Map<String, TemporalCalendar>
    )

    data class WorkYearRead(val time: Time.PeriodEnd, val profileValue: String?, val history: HistoryRead)

    sealed interface RecordEdit {
        data class CorrectValue(val value: Value, val note: String) : RecordEdit
        data object Withdraw : RecordEdit
        data object Restore : RecordEdit
    }

    data class RecordEditSource(
        val entry: HistoryEntry,
        val field: FieldDefinition,
        val owner: ChangeScope,
        val characterName: String,
        val workYear: Int?
    )

    data class RecordValueChange(
        val before: TemporalFieldResolver.Result,
        val after: TemporalFieldResolver.Result
    )

    data class RecordEditPlan(
        val source: RecordEditSource,
        val edit: RecordEdit,
        val revised: TemporalAttributeRecord,
        val boundaryValues: RecordValueChange,
        val workYearValues: RecordValueChange?,
        val conflictingRecords: Set<TemporalAttributeRecord>,
        val evidence: TimeEvidence
    )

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

    suspend fun availableCalendars(): List<TemporalCalendar> = dao.allCalendars()

    suspend fun novelCalendar(novelId: Long): TemporalCalendar? = db.withTransaction {
        dao.novelCalendar(novelId)?.calendarCode?.let { dao.calendar(it) }
    }

    suspend fun planNovelCalendar(novelId: Long, selection: CalendarSelection): NovelCalendarPlan = db.withTransaction {
        readNovelCalendarPlan(novelId, selection)
    }

    suspend fun applyNovelCalendar(plan: NovelCalendarPlan): TemporalNovelCalendar? = db.withTransaction {
        val current = readNovelCalendarPlan(plan.novelId, plan.selection)
        if (current != plan) throw ConcurrentEdit(plan.novelCode)
        if (current.original?.calendarCode == current.calendar?.code) return@withTransaction current.original
        if (current.selection is CalendarSelection.Create) registerCalendar(current.selection.calendar)
        TemporalNovelCalendar(current.novelId, current.calendar?.code, (current.original?.revision ?: -1) + 1)
            .also { dao.putNovelCalendar(it) }
    }

    private suspend fun readNovelCalendarPlan(novelId: Long, selection: CalendarSelection): NovelCalendarPlan {
        val novel = requireNotNull(db.novelDao().getNovelById(novelId))
        val calendar = when (selection) {
            is CalendarSelection.Existing -> requireNotNull(dao.calendar(selection.code))
            is CalendarSelection.Create -> selection.calendar.also { proposed ->
                require(proposed.code.isNotBlank() && proposed.name.isNotBlank())
                val current = dao.calendar(proposed.code)
                require(current == null || current == proposed)
            }
            CalendarSelection.Unbound -> null
        }
        val records = dao.activeRecordsForNovel(novelId)
        val bases = SqlInChunks.flat(records.mapTo(linkedSetOf()) { it.basisCode }, query = dao::bases).associateBy { it.code }
        return NovelCalendarPlan(novel.id, novel.code, novel.universeId, novel.standardYear,
            dao.novelCalendar(novelId), selection, calendar, records.toSet(), bases)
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

    suspend fun changeContext(characterId: Long): ChangeContext? = db.withTransaction {
        val (character, scope) = readChangeScope(characterId) ?: return@withTransaction null
        val calendars = dao.allCalendars()
        val fields = db.fieldDefinitionDao().let { definitions ->
            scope.universeId?.let { definitions.getFieldsByUniverseList(it) } ?: definitions.getGlobalFieldsList()
        }.filter { it.isTemporalFieldIn(scope.universeId) }
        ChangeContext(scope, character.name, calendars.firstOrNull { it.code == scope.workCalendarBinding?.calendarCode },
            calendars, fields)
    }

    private suspend fun readChangeScope(characterId: Long): Pair<Character, ChangeScope>? {
        val character = db.characterDao().getCharacterById(characterId) ?: return null
        val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
        val universe = novel?.universeId?.let { db.universeDao().getUniverseById(it) }
        val binding = novel?.id?.let { dao.novelCalendar(it) }
        return character to ChangeScope(character.id, character.code, novel?.id, novel?.code,
            universe?.id, universe?.code, binding)
    }

    suspend fun planChange(draft: ChangeDraft): ChangePlan = db.withTransaction {
        val basis = validateChange(draft)
        val proposed = changeRecords(draft, basis)
        verifyMatchingChange(basis, proposed)
        readChangePlan(draft, basis, proposed)
    }

    /** Commits all values at the reviewed occurrence and retains the original authored coordinates on retry. */
    suspend fun createChange(plan: ChangePlan): List<TemporalAttributeRecord> = db.withTransaction {
        val draft = plan.draft
        val proposedBasis = validateChange(draft)
        val proposedRecords = changeRecords(draft, proposedBasis)
        if (verifyMatchingChange(proposedBasis, proposedRecords)) return@withTransaction proposedRecords
        if (readChangePlan(draft, proposedBasis, proposedRecords) != plan) throw ConcurrentEdit(proposedBasis.code)
        dao.insertBasis(proposedBasis)
        proposedRecords.onEach { dao.insertRecord(it) }
    }

    private suspend fun verifyMatchingChange(
        basis: TemporalBasis, records: List<TemporalAttributeRecord>
    ): Boolean {
        val stored = dao.basis(basis.code) ?: return false
        val authored = dao.recordsOn(listOf(basis.code)).filter { it.code.startsWith("${basis.code}:") }
        if (stored != basis || authored.toSet() != records.toSet()) throw ConcurrentEdit(basis.code)
        return true
    }

    private suspend fun validateChange(draft: ChangeDraft): TemporalBasis {
        require(draft.fields.isNotEmpty() && draft.fields.distinctBy { it.definition.id }.size == draft.fields.size)
        val operation = draft.operationId.toString()
        val expected = draft.scope
        val current = readChangeScope(expected.characterId)?.second ?: throw ConcurrentEdit(operation)
        if (current.copy(workCalendarBinding = expected.workCalendarBinding) != expected ||
            (draft.usesWorkCalendar && current.workCalendarBinding != expected.workCalendarBinding)
        ) throw ConcurrentEdit(operation)
        if (draft.usesWorkCalendar) {
            require(draft.calendarCode != null && draft.calendarCode == expected.workCalendarBinding?.calendarCode)
        }
        require(draft.date == null || draft.calendarCode != null)
        draft.calendarCode?.let { requireCalendar(it) }

        val storedFields = SqlInChunks.flat(draft.fields.map { it.definition.id }, query = db.fieldDefinitionDao()::getFieldsByIds)
            .associateBy { it.id }
        for (field in draft.fields) {
            if (storedFields[field.definition.id] != field.definition ||
                !field.definition.isTemporalFieldIn(current.universeId)
            ) throw ConcurrentEdit(operation)
        }
        return TemporalBasis(operation, draft.calendarCode, TemporalBasisKind.OCCURRENCE, draft.date?.year,
            draft.date?.month, draft.date?.day, periodKey = null)
    }

    private fun changeRecords(draft: ChangeDraft, basis: TemporalBasis): List<TemporalAttributeRecord> = buildList {
        for (field in draft.fields) {
            fun record(value: Value, phase: Phase, kind: Kind, suffix: String, note: String = ""): TemporalAttributeRecord =
                TemporalAttributeRecord("${basis.code}:${field.definition.id}:$suffix", draft.scope.characterId,
                    draft.scope.characterCode, field.definition.id, field.definition.key, draft.scope.universeCode,
                    basis.code, phase, kind, value.kind(), (value as? Value.Text)?.raw, note)
            field.before?.let { add(record(it, Phase.BEFORE, Kind.OBSERVATION, "before")) }
            add(record(field.after, Phase.AFTER, Kind.CHANGE, "after", field.note))
        }
    }

    private suspend fun readChangePlan(
        draft: ChangeDraft, basis: TemporalBasis, proposedRecords: List<TemporalAttributeRecord>
    ): ChangePlan {
        val fields = draft.fields.map { field ->
            val records = dao.activeRecords(draft.scope.characterId, field.definition.id)
                .filterNot { it.basisCode == basis.code && it.code.startsWith("${basis.code}:") }
            val graph = loadGraph(records.mapTo(linkedSetOf()) { it.basisCode }).withBasis(basis)
            val additions = proposedRecords.filter { it.fieldDefinitionId == field.definition.id }
            val before = basis.boundary(Phase.BEFORE)
            val compare = TemporalValueComparison(field.definition)::key
            val previous = graph.resolve(before, records, compare)
            val revisedBefore = if (field.before == null) previous else graph.resolve(before, records + additions, compare)
            ChangeFieldPreview(
                field.definition.id, previous, revisedBefore,
                graph.resolve(basis.boundary(Phase.AFTER), records + additions, compare),
                TimeEvidence(graph.bases, graph.links, records.toSet())
            )
        }
        return ChangePlan(draft, fields)
    }

    suspend fun recordEditSource(
        characterId: Long, code: String, expectedRevision: Long, basisRevision: Long
    ): RecordEditSource = db.withTransaction {
        val record = requireRevision(code, expectedRevision)
        if (characterId != record.characterId) throw ConcurrentEdit(code)
        readRecordEditSource(record).also {
            if (it.entry.basis.revision != basisRevision) throw ConcurrentEdit(code)
        }
    }

    suspend fun planRecordEdit(source: RecordEditSource, edit: RecordEdit): RecordEditPlan = db.withTransaction {
        val record = requireRevision(source.entry.record.code, source.entry.record.revision)
        if (readRecordEditSource(record) != source) throw ConcurrentEdit(record.code)
        readRecordEditPlan(source, edit)
    }

    suspend fun applyRecordEdit(plan: RecordEditPlan, keepConflict: Boolean = false): TemporalAttributeRecord = db.withTransaction {
        val source = plan.source
        val original = source.entry.record
        val code = original.code
        val current = dao.record(code) ?: throw ConcurrentEdit(code)
        val applied = if (plan.revised == original) original else plan.revised.copy(revision = original.revision + 1)
        if (current == applied && current != original) {
            val live = readRecordEditSource(current)
            if (live.copy(entry = live.entry.copy(record = original)) == source) return@withTransaction current
        }
        if (current != original || readRecordEditSource(current) != source || readRecordEditPlan(source, plan.edit) != plan) {
            throw ConcurrentEdit(code)
        }
        require(plan.conflictingRecords.isEmpty() || keepConflict)
        if (applied != original) dao.updateRecord(applied)
        applied
    }

    private suspend fun readRecordEditSource(record: TemporalAttributeRecord): RecordEditSource =
        readAttachedRecordSource(record) ?: throw ConcurrentEdit(record.code)

    private suspend fun readAttachedRecordSource(record: TemporalAttributeRecord): RecordEditSource? {
        val characterId = record.characterId ?: return null
        val (character, owner) = readChangeScope(characterId) ?: return null
        val field = record.fieldDefinitionId?.let { db.fieldDefinitionDao().getFieldById(it) }
        if (owner.characterCode != record.characterCode || field == null || !field.isTemporalFieldIn(owner.universeId)) {
            return null
        }
        val basis = checkNotNull(dao.basis(record.basisCode))
        val calendar = basis.calendarCode?.let { dao.calendar(it) }
        val workYear = owner.novelId?.let { db.novelDao().getNovelById(it)?.standardYear }
        return RecordEditSource(HistoryEntry(record, basis, calendar), field, owner, character.name, workYear)
    }

    private suspend fun readRecordEditPlan(source: RecordEditSource, edit: RecordEdit): RecordEditPlan {
        val original = source.entry.record
        val revised = when (edit) {
            is RecordEdit.CorrectValue -> {
                require(!original.withdrawn)
                original.copy(valueKind = edit.value.kind(), rawText = (edit.value as? Value.Text)?.raw, note = edit.note)
            }
            RecordEdit.Withdraw -> {
                require(!original.withdrawn)
                original.copy(withdrawn = true)
            }
            RecordEdit.Restore -> {
                require(original.withdrawn)
                original.copy(withdrawn = false)
            }
        }
        val target = original.target()
        val records = dao.activeRecords(target.characterId, target.fieldId)
        val remaining = records.filterNot { it.code == original.code }
        val updated = if (revised.withdrawn) remaining else remaining + revised
        val boundary = source.entry.basis.boundary(original.phase)
        val workBoundary = source.workYearBoundary()
        val roots = records.mapTo(linkedSetOf(original.basisCode)) { it.basisCode }
        workBoundary?.let { dao.periodEnd(it.calendar, it.date.key())?.let { basis -> roots.add(basis.code) } }
        val graph = loadGraph(roots)
        val compare = TemporalValueComparison(source.field)::key
        val conflicts = if (revised.withdrawn || revised == original) emptySet() else
            conflictingRecords(revised, remaining, compare).toSet()
        fun valuesAt(query: Boundary) = RecordValueChange(
            graph.resolve(query, records, compare),
            graph.resolve(query, updated, compare)
        )
        return RecordEditPlan(source, edit, revised, valuesAt(boundary), workBoundary?.let(::valuesAt), conflicts,
            TimeEvidence(graph.bases, graph.links, records.toSet()))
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
    suspend fun planBasisDate(code: String, date: Date?, expectedRevision: Long? = null): BasisDatePlan = db.withTransaction {
        val basis = dao.basis(code) ?: throw ConcurrentEdit(code)
        if (expectedRevision != null && basis.revision != expectedRevision) throw ConcurrentEdit(code)
        basisDatePlan(basis, date)
    }

    suspend fun correctBasisDate(plan: BasisDatePlan): TemporalBasis = db.withTransaction {
        val basis = dao.basis(plan.original.code) ?: throw ConcurrentEdit(plan.original.code)
        val current = basisDatePlan(basis, plan.date)
        if (current != plan) throw ConcurrentEdit(plan.original.code)
        current.problem?.let { throw InvalidOrder(it) }
        val revised = current.original.withDate(current.date)
        if (revised == current.original) return@withTransaction current.original
        revised.copy(revision = revised.revision + 1).also { dao.updateBasis(it) }
    }

    private suspend fun basisDatePlan(basis: TemporalBasis, date: Date?): BasisDatePlan {
        require(basis.kind == TemporalBasisKind.OCCURRENCE)
        val graph = loadGraph(setOf(basis.code))
        val revised = basis.withDate(date)
        val problem = graph.withBasis(revised).orderProblem(revised.boundary(Phase.AT))
        val evidence = timeEvidence(graph)
        val impacts = if (problem == null && revised != basis) evidence.records.asSequence()
            .filter { !it.withdrawn && it.characterId != null && it.fieldDefinitionId != null }
            .sortedBy { it.code }
            .distinctBy { it.characterId to it.fieldDefinitionId }
            .toList().mapNotNull { record -> readBasisDateImpact(record, revised) } else emptyList()
        return BasisDatePlan(basis, date, evidence, problem, impacts)
    }

    private suspend fun readBasisDateImpact(record: TemporalAttributeRecord, revised: TemporalBasis): BasisDateImpact? {
        val source = readAttachedRecordSource(record) ?: return null
        val workBoundary = source.workYearBoundary() ?: return null
        val target = record.target()
        val facts = dao.activeRecords(target.characterId, target.fieldId)
        val roots = facts.mapTo(linkedSetOf(revised.code)) { it.basisCode }
        dao.periodEnd(workBoundary.calendar, workBoundary.date.key())?.let { roots.add(it.code) }
        val graph = loadGraph(roots)
        val compare = TemporalValueComparison(source.field)::key
        val values = RecordValueChange(graph.resolve(workBoundary, facts, compare),
            graph.withBasis(revised).resolve(workBoundary, facts, compare))
        return BasisDateImpact(source, values, TimeEvidence(graph.bases, graph.links, facts.toSet()))
    }

    private fun RecordEditSource.workYearBoundary(): Boundary.PeriodEnd? =
        workYear?.let { year -> owner.workCalendarBinding?.calendarCode?.let { Boundary.PeriodEnd(it, Date(year)) } }

    private suspend fun timeEvidence(graph: Graph): TimeEvidence = TimeEvidence(
        graph.bases, graph.links, SqlInChunks.flat(graph.basisCodes, query = dao::recordsOn).toSet()
    )

    fun observeHistory(characterId: Long) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "temporal_attribute_records", "temporal_bases",
        "temporal_calendars", "temporal_order_links", "temporal_novel_calendars", "character_field_values"
    ).map { historyAndWorkCalendar(characterId) }

    suspend fun history(characterId: Long): List<HistoryField> = historyAndWorkCalendar(characterId).fields

    private suspend fun historyAndWorkCalendar(characterId: Long): CharacterHistory = db.withTransaction {
        val character = db.characterDao().getCharacterById(characterId)
            ?: return@withTransaction CharacterHistory(emptyList(), null, null)
        val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
        val universeId = novel?.universeId
        val workCalendar = character.novelId?.let { dao.novelCalendar(it) }?.calendarCode?.let { dao.calendar(it) }
        val records = dao.characterRecords(characterId)
        val fieldIds = records.mapNotNull { it.fieldDefinitionId }.distinct()
        val definitions = SqlInChunks.flat(fieldIds, query = db.fieldDefinitionDao()::getFieldsByIds)
            .associateBy { it.id }
        val bases = SqlInChunks.flat(records.mapTo(linkedSetOf()) { it.basisCode }, query = dao::bases)
            .associateBy { it.code }
        val calendars = SqlInChunks.flat(bases.values.mapNotNull { it.calendarCode }.distinct(), query = dao::calendars)
            .associateBy { it.code }

        val fields = records.groupBy { record ->
            val fieldId = record.fieldDefinitionId
            if (fieldId != null) Triple(fieldId, null, null)
            else Triple(null, record.fieldKeyAtCreation, record.fieldUniverseCode)
        }.values.map { group ->
            val first = group.first()
            val definition = first.fieldDefinitionId?.let(definitions::get)
            HistoryField(
                definition,
                first.fieldKeyAtCreation,
                first.fieldUniverseCode,
                group.map { record ->
                    val basis = bases.getValue(record.basisCode)
                    HistoryEntry(record, basis, basis.calendarCode?.let(calendars::get))
                }.sortedWith(compareByDescending<HistoryEntry> { it.basis.year }
                    .thenByDescending { it.basis.month }.thenByDescending { it.basis.day }
                    .thenBy { it.record.code }),
                definition != null && definition.isTemporalFieldIn(universeId)
            )
        }.sortedBy { it.definition?.displayOrder ?: Int.MAX_VALUE }
        CharacterHistory(fields, workCalendar, novel?.standardYear)
    }

    suspend fun resolve(target: Target, time: Time): TemporalFieldResolver.Result = resolveHistory(target, time).result

    suspend fun resolveHistory(target: Target, time: Time): HistoryRead = db.withTransaction {
        val (_, field) = requireTarget(target)
        readHistory(target, field, time)
    }

    suspend fun readWorkYear(target: Target): WorkYearRead? = db.withTransaction {
        val (character, field) = requireTarget(target)
        val novelId = character.novelId ?: return@withTransaction null
        val year = db.novelDao().getNovelById(novelId)?.standardYear ?: return@withTransaction null
        val calendar = dao.novelCalendar(novelId)?.calendarCode ?: return@withTransaction null
        val time = Time.PeriodEnd(calendar, Date(year))
        val profileValue = db.characterFieldValueDao().getValue(target.characterId, target.fieldId)?.value
        WorkYearRead(time, profileValue, readHistory(target, field, time))
    }

    private suspend fun readHistory(target: Target, field: FieldDefinition, time: Time): HistoryRead {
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
        val graph = loadGraph(codes)
        val result = graph.resolve(query, records, TemporalValueComparison(field)::key)
        val claims = when (result) {
            is TemporalFieldResolver.Result.Determined -> result.records
            is TemporalFieldResolver.Result.OrderUnknown -> result.alternatives.flatMapTo(linkedSetOf()) { it.records }
            is TemporalFieldResolver.Result.Conflict -> (result.claims.values.flatten() + result.possibleValues)
                .flatMapTo(linkedSetOf()) { it.records }
            is TemporalFieldResolver.Result.Unsupported -> records.mapTo(linkedSetOf()) { it.code }
        }
        val calendarCodes = graph.bases.values.mapNotNullTo(linkedSetOf()) { it.calendarCode }
        if (time is Time.PeriodEnd) calendarCodes.add(time.calendar)
        return HistoryRead(
            result,
            TimeEvidence(
                bases = graph.bases,
                links = graph.links.filterTo(linkedSetOf()) { it.code in result.constraints },
                records = records.filterTo(linkedSetOf()) { it.code in claims }
            ),
            SqlInChunks.flat(calendarCodes, query = dao::calendars).associateBy { it.code }
        )
    }

    suspend fun backupSnapshot(): TemporalBackupSnapshot = db.withTransaction { readBackupSnapshot() }

    /** Whole-snapshot restore for an empty temporal store. An identical retry does not mutate the store. */
    suspend fun restoreBackup(snapshot: TemporalBackupSnapshot) = db.withTransaction {
        val incoming = snapshot.copy(
            calendars = snapshot.calendars.sortedBy { it.code },
            bases = snapshot.bases.sortedBy { it.code },
            order = snapshot.order.sortedBy { it.code },
            records = snapshot.records.sortedBy { it.fact.code },
            novelCalendars = snapshot.novelCalendars?.takeIf { it.isNotEmpty() }?.sortedBy { it.novelCode }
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
        val bindings = incoming.novelCalendars.orEmpty()
        require(bindings.map { it.novelCode }.distinct().size == bindings.size)
        val novels = SqlInChunks.flat(bindings.map { it.novelCode }, query = db.novelDao()::getNovelsByCodes)
            .associateBy { it.code }
        for (binding in bindings) {
            require(binding.revision >= 0)
            val novel = requireNotNull(novels[binding.novelCode])
            dao.putNovelCalendar(TemporalNovelCalendar(novel.id, binding.calendarCode, binding.revision))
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
            },
            dao.novelCalendarReferences().takeIf { it.isNotEmpty() }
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
        require(field.isTemporalFieldIn(universeId))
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
        val conflicts = conflictingRecords(record, dao.activeRecords(target.characterId, target.fieldId),
            TemporalValueComparison(field)::key).associate { it.code to it.revision }
        if (conflicts.isEmpty() && reviewed == null) return
        val basisRevision = checkNotNull(dao.basis(record.basisCode)).revision
        val expected = ConflictReview(record, conflicts, field, basisRevision)
        if (reviewed != expected) throw expected
    }

    private fun conflictingRecords(
        record: TemporalAttributeRecord, records: List<TemporalAttributeRecord>, key: (Value) -> Any
    ): List<TemporalAttributeRecord> {
        val proposed = key(record.value())
        return records.filter {
            it.code != record.code && it.basisCode == record.basisCode && it.phase == record.phase &&
                key(it.value()) != proposed
        }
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

private fun FieldDefinition.isTemporalFieldIn(universeId: Long?): Boolean =
    this.universeId == universeId && entityType == FieldDefinition.ENTITY_CHARACTER &&
        fieldType != null && fieldType != FieldType.CALCULATED && !key.startsWith("__") &&
        SemanticRole.fromConfig(config)?.linkedKey.isNullOrEmpty()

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
