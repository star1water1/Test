package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.dao.TemporalRecordDao.EventReferenceDisplay
import com.novelcharacter.app.data.model.TemporalNovelCalendar
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalTimelineRow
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
        val workYearImpacts: List<WorkYearImpact>
    )

    data class WorkYearImpact(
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
        val calendar: TemporalCalendar?,
        val relatedEvent: EventReferenceDisplay? = null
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

    data class CharacterHistory(
        val fields: List<HistoryField>,
        val workCalendar: TemporalCalendar?,
        val workYear: Int?,
        val availableFields: List<FieldDefinition>,
        val availableCalendars: List<TemporalCalendar>
    )

    data class HistoryRead(
        val result: TemporalFieldResolver.Result,
        val evidence: TimeEvidence,
        val calendars: Map<String, TemporalCalendar>,
        val observation: ObservationSource
    )

    data class HistoryTimeBasis(
        val basis: TemporalBasis,
        val calendar: TemporalCalendar?,
        val activeRecords: Int,
        val withdrawnRecords: Int,
        val otherRecords: Int
    )

    data class HistoryTimeEvidence(val bases: List<HistoryTimeBasis>, val links: List<TemporalOrderLink>)

    data class TimelineEntry(val source: HistoryEntry, val characterName: String, val novelTitle: String?, val fieldName: String)

    data class TimelineFilter(
        val novelId: Long?, val characterId: Long?, val kind: Kind?, val years: IntRange, val search: String = "",
        val calendarCode: String? = null, val includeUndated: Boolean = true
    )

    data class WorkYearRead(val time: Time.PeriodEnd, val profileValue: String?, val history: HistoryRead)

    data class ObservationPoint(
        val occurrence: TemporalBasis?,
        val calendar: TemporalCalendar?,
        val date: Date?,
        val phase: Phase
    ) {
        fun time(): Time = occurrence?.let { Time.Occurrence(it.code, phase) }
            ?: Time.PeriodEnd(checkNotNull(calendar).code, checkNotNull(date))
    }

    data class ObservationSource(
        val owner: ChangeScope,
        val field: FieldDefinition,
        val point: ObservationPoint,
        val atWorkYear: Boolean,
        val savedProfile: CharacterFieldValue?
    )

    data class ObservationPlan(
        val operationId: UUID,
        val source: ObservationSource,
        val value: Value,
        val note: String,
        val record: TemporalAttributeRecord,
        val basis: TemporalBasis,
        val values: RecordValueChange,
        val conflictingRecords: Set<TemporalAttributeRecord>,
        val evidence: TimeEvidence,
        val alreadySaved: Boolean
    )

    sealed interface RecordEdit {
        data class CorrectValue(val value: Value, val note: String) : RecordEdit
        data class CorrectPeriodDate(val date: Date) : RecordEdit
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
        val destination: PeriodDateDestination?,
        val workYearValues: RecordValueChange?,
        val conflictingRecords: Set<TemporalAttributeRecord>,
        val evidence: TimeEvidence
    )

    data class PeriodDateDestination(val basis: TemporalBasis, val values: RecordValueChange)

    sealed interface OrderEdit {
        data class ChangeBoundaries(val earlier: BoundaryReference, val later: BoundaryReference) : OrderEdit
        data object Withdraw : OrderEdit
        data object Restore : OrderEdit
    }

    data class OrderPlan(
        val original: TemporalOrderLink?,
        val revised: TemporalOrderLink,
        val characterId: Long?,
        val evidence: TimeEvidence,
        val problem: TemporalFieldResolver.Result.Unsupported?,
        val workYearImpacts: List<WorkYearImpact>,
        val remainingOrderProof: List<TemporalOrderLink>?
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
        ChangeContext(scope, character.name, calendars.firstOrNull { it.code == scope.workCalendarBinding?.calendarCode },
            calendars, editableFields(scope.universeId))
    }

    private suspend fun editableFields(universeId: Long?): List<FieldDefinition> =
        db.fieldDefinitionDao().let { definitions ->
            universeId?.let { definitions.getFieldsByUniverseList(it) } ?: definitions.getGlobalFieldsList()
        }.filter { it.isTemporalFieldIn(universeId) }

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

    suspend fun planObservation(
        operationId: UUID, source: ObservationSource, value: Value, note: String = ""
    ): ObservationPlan = db.withTransaction {
        validateObservation(source)
        readObservationPlan(operationId, source, value, note)
    }

    suspend fun createObservation(plan: ObservationPlan, keepConflict: Boolean = false): TemporalAttributeRecord = db.withTransaction {
        validateObservation(plan.source)
        val current = readObservationPlan(plan.operationId, plan.source, plan.value, plan.note)
        if (current.alreadySaved) return@withTransaction current.record
        if (current != plan) throw ConcurrentEdit(plan.record.code)
        require(plan.conflictingRecords.isEmpty() || keepConflict)
        if (dao.basis(plan.basis.code) == null) dao.insertBasis(plan.basis)
        dao.insertRecord(plan.record)
        plan.record
    }

    private suspend fun validateObservation(source: ObservationSource) {
        val target = Target(source.owner.characterId, source.field.id)
        val code = source.point.occurrence?.code ?: source.owner.characterCode
        val live = readObservationSource(target, source.point.time(), source.atWorkYear) ?: throw ConcurrentEdit(code)
        val current = if (source.atWorkYear) live else live.copy(
            owner = live.owner.copy(workCalendarBinding = source.owner.workCalendarBinding)
        )
        if (current != source) throw ConcurrentEdit(code)
    }

    private suspend fun readObservationSource(target: Target, time: Time, atWorkYear: Boolean): ObservationSource? {
        val (_, owner) = readChangeScope(target.characterId) ?: return null
        val field = db.fieldDefinitionDao().getFieldById(target.fieldId)?.takeIf { it.isTemporalFieldIn(owner.universeId) }
            ?: return null
        val point = when (time) {
            is Time.Occurrence -> {
                val basis = dao.basis(time.code)?.takeIf { it.kind == TemporalBasisKind.OCCURRENCE } ?: return null
                ObservationPoint(basis, basis.calendarCode?.let { dao.calendar(it) }, basis.date(), time.phase)
            }
            is Time.PeriodEnd -> ObservationPoint(null, dao.calendar(time.calendar) ?: return null, time.date, Phase.AT)
            is Time.NewOccurrence -> return null
        }
        if (atWorkYear && currentWorkYearTime(owner) != time) return null
        val profile = if (atWorkYear) db.characterFieldValueDao().getValue(target.characterId, target.fieldId) else null
        return ObservationSource(owner, field, point, atWorkYear, profile)
    }

    private suspend fun currentWorkYearTime(owner: ChangeScope): Time.PeriodEnd? {
        val calendar = owner.workCalendarBinding?.calendarCode ?: return null
        val novelId = owner.novelId ?: return null
        val year = db.novelDao().getNovelById(novelId)?.standardYear ?: return null
        return Time.PeriodEnd(calendar, Date(year))
    }

    private suspend fun readObservationPlan(
        operationId: UUID, source: ObservationSource, value: Value, note: String
    ): ObservationPlan {
        val point = source.point
        val code = operationId.toString()
        val basis = point.occurrence ?: plannedPeriodEnd(checkNotNull(point.calendar).code, checkNotNull(point.date), "$code:period")
        val record = TemporalAttributeRecord(code, source.owner.characterId, source.owner.characterCode, source.field.id,
            source.field.key, source.owner.universeCode, basis.code, point.phase, Kind.OBSERVATION, value.kind(),
            (value as? Value.Text)?.raw, note)
        val stored = dao.record(code)
        if (stored != null && stored != record) throw ConcurrentEdit(code)
        val records = dao.activeRecords(source.owner.characterId, source.field.id).filterNot { it.code == code }
        val graph = loadGraph(records.mapTo(linkedSetOf(basis.code)) { it.basisCode }).withBasis(basis)
        val query = basis.boundary(point.phase)
        val compare = TemporalValueComparison(source.field)::key
        val values = RecordValueChange(graph.resolve(query, records, compare), graph.resolve(query, records + record, compare))
        val conflicts = conflictingRecords(record, records, compare).toSet()
        return ObservationPlan(operationId, source, value, note, record, basis, values, conflicts,
            TimeEvidence(graph.bases, graph.links, records.toSet()), stored != null)
    }

    private suspend fun plannedPeriodEnd(calendar: String, date: Date, code: String): TemporalBasis {
        val key = date.periodKey()
        dao.periodEnd(calendar, key)?.let { return it }
        if (dao.basis(code) != null) throw ConcurrentEdit(code)
        return TemporalBasis(code, calendar, TemporalBasisKind.PERIOD_END, date.year, date.month, date.day, key)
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
            val expectedBasis = plan.destination?.basis ?: source.entry.basis
            if (live.entry.basis == expectedBasis && live.entry.calendar == source.entry.calendar &&
                live.copy(entry = source.entry) == source && dao.basis(original.basisCode) == source.entry.basis
            ) return@withTransaction current
        }
        if (current != original || readRecordEditSource(current) != source || readRecordEditPlan(source, plan.edit) != plan) {
            throw ConcurrentEdit(code)
        }
        require(plan.conflictingRecords.isEmpty() || keepConflict)
        plan.destination?.basis?.let { if (dao.basis(it.code) == null) dao.insertBasis(it) }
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
        val originalBasis = source.entry.basis
        val destination = if (edit is RecordEdit.CorrectPeriodDate) {
            require(!original.withdrawn && originalBasis.kind == TemporalBasisKind.PERIOD_END)
            plannedPeriodEnd(checkNotNull(originalBasis.calendarCode), edit.date, "${original.code}:date:${original.revision + 1}")
                .takeUnless { it.code == originalBasis.code }
        } else null
        val revised = when (edit) {
            is RecordEdit.CorrectValue -> {
                require(!original.withdrawn)
                original.copy(valueKind = edit.value.kind(), rawText = (edit.value as? Value.Text)?.raw, note = edit.note)
            }
            is RecordEdit.CorrectPeriodDate -> destination?.let { original.copy(basisCode = it.code) } ?: original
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
        val boundary = originalBasis.boundary(original.phase)
        val workBoundary = source.workYearBoundary()
        val roots = records.mapTo(linkedSetOf(original.basisCode)) { it.basisCode }
        destination?.let { roots.add(it.code) }
        workBoundary?.let { dao.periodEnd(it.calendar, it.date.periodKey())?.let { basis -> roots.add(basis.code) } }
        val storedGraph = loadGraph(roots)
        val graph = destination?.let(storedGraph::withBasis) ?: storedGraph
        val compare = TemporalValueComparison(source.field)::key
        val conflicts = if (revised.withdrawn || revised == original) emptySet() else
            conflictingRecords(revised, remaining, compare).toSet()
        fun valuesAt(query: Boundary) = RecordValueChange(
            graph.resolve(query, records, compare),
            graph.resolve(query, updated, compare)
        )
        val movement = destination?.let { PeriodDateDestination(it, valuesAt(it.boundary(Phase.AT))) }
        return RecordEditPlan(source, edit, revised, valuesAt(boundary), movement, workBoundary?.let(::valuesAt), conflicts,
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

    suspend fun planNewOrder(characterId: Long, code: String, endpoints: OrderEdit.ChangeBoundaries): OrderPlan = db.withTransaction {
        require(code.isNotBlank())
        val proposed = TemporalOrderLink(code, endpoints.earlier.basisCode, endpoints.earlier.phase,
            endpoints.later.basisCode, endpoints.later.phase)
        val live = dao.orderLink(code)
        if (live != null && live != proposed) throw ConcurrentEdit(code)
        orderPlan(live, proposed, characterId)
    }

    suspend fun planOrder(
        code: String, edit: OrderEdit, expectedRevision: Long? = null, characterId: Long? = null
    ): OrderPlan = db.withTransaction {
        val link = dao.orderLink(code) ?: throw ConcurrentEdit(code)
        if (expectedRevision != null && expectedRevision != link.revision) throw ConcurrentEdit(code)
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
        orderPlan(link, revised, characterId)
    }

    suspend fun applyOrder(plan: OrderPlan): TemporalOrderLink = db.withTransaction {
        val code = plan.revised.code
        val live = dao.orderLink(code)
        if (plan.original == null && live == plan.revised) return@withTransaction live
        if (live != plan.original) throw ConcurrentEdit(code)
        val current = orderPlan(plan.original, plan.revised, plan.characterId)
        if (current != plan) throw ConcurrentEdit(code)
        current.problem?.let { throw InvalidOrder(it) }
        if (live == null) return@withTransaction plan.revised.also { dao.insertOrder(it) }
        if (plan.revised == live) return@withTransaction live
        plan.revised.copy(revision = live.revision + 1).also { dao.updateOrder(it) }
    }

    private suspend fun orderPlan(original: TemporalOrderLink?, revised: TemporalOrderLink, characterId: Long?): OrderPlan {
        val roots = setOfNotNull(original?.earlierBasisCode, original?.laterBasisCode, revised.earlierBasisCode, revised.laterBasisCode)
        if (characterId != null) {
            val characterRoots = dao.characterRecords(characterId).mapTo(hashSetOf()) { it.basisCode }
            if (!loadGraph(characterRoots, includeWithdrawn = true).basisCodes.containsAll(roots)) throw ConcurrentEdit(revised.code)
        }
        val graph = loadGraph(roots)
        val earlier = graph.bases[revised.earlierBasisCode] ?: throw ConcurrentEdit(revised.code)
        requirePhase(earlier, revised.earlierPhase)
        requirePhase(graph.bases[revised.laterBasisCode], revised.laterPhase)
        val after = graph.withLink(revised)
        val problem = if (revised.withdrawn) null else after.orderProblem(earlier.boundary(revised.earlierPhase))
        val evidence = timeEvidence(graph)
        val impacts = if (problem == null && original != revised) {
            workYearImpacts(evidence.records, roots) { it.withLink(revised) }
        } else emptyList()
        val remainingProof = if (problem == null && original != null && !original.withdrawn && original != revised) {
            after.orderProof(original)
        } else null
        return OrderPlan(original, revised, characterId, evidence, problem, impacts, remainingProof)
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
        val impacts = if (problem == null && revised != basis) {
            workYearImpacts(evidence.records, setOf(revised.code)) { it.withBasis(revised) }
        } else emptyList()
        return BasisDatePlan(basis, date, evidence, problem, impacts)
    }

    private suspend fun workYearImpacts(
        records: Set<TemporalAttributeRecord>, editedRoots: Set<String>, revise: (Graph) -> Graph
    ): List<WorkYearImpact> = records.asSequence().filter { !it.withdrawn && it.characterId != null && it.fieldDefinitionId != null }
        .sortedBy { it.code }.distinctBy { it.characterId to it.fieldDefinitionId }.toList()
        .mapNotNull { record -> readWorkYearImpact(record, editedRoots, revise) }

    private suspend fun readWorkYearImpact(
        record: TemporalAttributeRecord, editedRoots: Set<String>, revise: (Graph) -> Graph
    ): WorkYearImpact? {
        val source = readAttachedRecordSource(record) ?: return null
        val workBoundary = source.workYearBoundary() ?: return null
        val target = record.target()
        val facts = dao.activeRecords(target.characterId, target.fieldId)
        val roots = facts.mapTo(editedRoots.toMutableSet()) { it.basisCode }
        dao.periodEnd(workBoundary.calendar, workBoundary.date.periodKey())?.let { roots.add(it.code) }
        val graph = loadGraph(roots)
        val compare = TemporalValueComparison(source.field)::key
        val values = RecordValueChange(graph.resolve(workBoundary, facts, compare),
            revise(graph).resolve(workBoundary, facts, compare))
        return WorkYearImpact(source, values, TimeEvidence(graph.bases, graph.links, facts.toSet()))
    }

    private fun RecordEditSource.workYearBoundary(): Boundary.PeriodEnd? =
        workYear?.let { year -> owner.workCalendarBinding?.calendarCode?.let { Boundary.PeriodEnd(it, Date(year)) } }

    private suspend fun timeEvidence(graph: Graph): TimeEvidence = TimeEvidence(
        graph.bases, graph.links, SqlInChunks.flat(graph.basisCodes, query = dao::recordsOn).toSet()
    )

    fun observeHistoryTimeEvidence(characterId: Long) = db.invalidationTracker.createFlow(
        "temporal_attribute_records", "temporal_bases", "temporal_order_links", "temporal_calendars"
    ).map { historyTimeEvidence(characterId) }

    fun observeTimelineRecords(filter: TimelineFilter) = dao.observeTimelineRows(
        filter.novelId, filter.characterId, filter.kind?.name, filter.years.first, filter.years.last,
        filter.calendarCode, filter.includeUndated
    ).map { rows ->
        val query = filter.search.trim()
        rows.asSequence().filter {
            query.isEmpty() || listOfNotNull(it.characterName, it.novelTitle, it.fieldName, it.record.rawText, it.record.note)
                .any { value -> value.contains(query, ignoreCase = true) }
        }.map { it.toTimelineEntry() }.toList()
    }

    /** Live records citing the event, whoever they belong to. The event's own filters do not narrow this list. */
    suspend fun recordsReferencing(eventId: Long): List<TimelineEntry> = dao.recordsReferencing(eventId).map { it.toTimelineEntry() }

    private fun TemporalTimelineRow.toTimelineEntry() =
        TimelineEntry(HistoryEntry(record, basis, calendar), characterName, novelTitle, fieldName)

    suspend fun historyTimeEvidence(characterId: Long): HistoryTimeEvidence = db.withTransaction {
        val ownRecords = dao.characterRecords(characterId).groupBy { it.basisCode }
        val graph = loadGraph(ownRecords.keys, includeWithdrawn = true)
        val recordsByBasis = SqlInChunks.flat(graph.basisCodes, query = dao::basisUsage)
            .associate { it.basisCode to it.recordCount }
        val calendars = SqlInChunks.flat(graph.bases.values.mapNotNullTo(linkedSetOf()) { it.calendarCode }, query = dao::calendars)
            .associateBy { it.code }
        val bases = graph.bases.values.map { basis ->
            val own = ownRecords[basis.code].orEmpty()
            HistoryTimeBasis(basis, calendars[basis.calendarCode], own.count { !it.withdrawn },
                own.count { it.withdrawn }, recordsByBasis.getOrDefault(basis.code, 0) - own.size)
        }.sortedWith(compareBy<HistoryTimeBasis> { it.calendar?.name }.thenBy { it.basis.year == null }
            .thenBy { it.basis.year }.thenBy { it.basis.month }.thenBy { it.basis.day }.thenBy { it.basis.code })
        HistoryTimeEvidence(bases, graph.links.sortedWith(compareBy<TemporalOrderLink> { it.withdrawn }.thenBy { it.code }))
    }

    fun observeHistory(characterId: Long) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "temporal_attribute_records", "temporal_bases",
        "temporal_calendars", "temporal_order_links", "temporal_novel_calendars", "character_field_values",
        "temporal_event_references", "timeline_events"
    ).map { historyAndWorkCalendar(characterId) }

    suspend fun history(characterId: Long): List<HistoryField> = historyAndWorkCalendar(characterId).fields

    private suspend fun historyAndWorkCalendar(characterId: Long): CharacterHistory = db.withTransaction {
        val character = db.characterDao().getCharacterById(characterId)
            ?: return@withTransaction CharacterHistory(emptyList(), null, null, emptyList(), emptyList())
        val novel = character.novelId?.let { db.novelDao().getNovelById(it) }
        val universeId = novel?.universeId
        val availableCalendars = dao.allCalendars()
        val calendars = availableCalendars.associateBy { it.code }
        val workCalendar = novel?.id?.let { dao.novelCalendar(it) }?.calendarCode?.let(calendars::get)
        val records = dao.characterRecords(characterId)
        val relatedEvents = SqlInChunks.flat(records.map { it.code }, query = dao::eventReferenceDisplays).associateBy { it.recordCode }
        val fieldIds = records.mapNotNull { it.fieldDefinitionId }.distinct()
        val definitions = SqlInChunks.flat(fieldIds, query = db.fieldDefinitionDao()::getFieldsByIds)
            .associateBy { it.id }
        val bases = SqlInChunks.flat(records.mapTo(linkedSetOf()) { it.basisCode }, query = dao::bases)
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
                    HistoryEntry(record, basis, basis.calendarCode?.let(calendars::get), relatedEvents[record.code])
                }.sortedWith(compareByDescending<HistoryEntry> { it.basis.year }
                    .thenByDescending { it.basis.month }.thenByDescending { it.basis.day }
                    .thenBy { it.record.code }),
                definition != null && definition.isTemporalFieldIn(universeId)
            )
        }.sortedBy { it.definition?.displayOrder ?: Int.MAX_VALUE }
        CharacterHistory(fields, workCalendar, novel?.standardYear, editableFields(universeId), availableCalendars)
    }

    suspend fun resolve(target: Target, time: Time): TemporalFieldResolver.Result = resolveHistory(target, time).result

    suspend fun resolveHistory(target: Target, time: Time): HistoryRead = db.withTransaction {
        readHistory(requireNotNull(readObservationSource(target, time, atWorkYear = false)))
    }

    suspend fun readWorkYear(target: Target): WorkYearRead? = db.withTransaction {
        val (_, owner) = readChangeScope(target.characterId) ?: return@withTransaction null
        val time = currentWorkYearTime(owner) ?: return@withTransaction null
        val source = readObservationSource(target, time, atWorkYear = true) ?: return@withTransaction null
        WorkYearRead(time, source.savedProfile?.value, readHistory(source))
    }

    private suspend fun readHistory(source: ObservationSource): HistoryRead {
        val time = source.point.time()
        val records = dao.activeRecords(source.owner.characterId, source.field.id)
        val codes = records.mapTo(linkedSetOf()) { it.basisCode }
        val query = when (time) {
            is Time.Occurrence -> {
                val basis = checkNotNull(source.point.occurrence)
                codes.add(basis.code)
                basis.boundary(time.phase)
            }
            is Time.PeriodEnd -> {
                dao.periodEnd(time.calendar, time.date.periodKey())?.let { codes.add(it.code) }
                Boundary.PeriodEnd(time.calendar, time.date)
            }
            is Time.NewOccurrence -> error("An occurrence must exist before it can be queried")
        }
        val graph = loadGraph(codes)
        val result = graph.resolve(query, records, TemporalValueComparison(source.field)::key)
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
            SqlInChunks.flat(calendarCodes, query = dao::calendars).associateBy { it.code },
            source
        )
    }

    suspend fun backupSnapshot(): TemporalBackupSnapshot = db.withTransaction { readBackupSnapshot() }

    data class ScopedSnapshot(val snapshot: TemporalBackupSnapshot, val detachedFieldLinks: Int)

    suspend fun worldSnapshot(
        characterIds: List<Long>, novelIds: List<Long>, fieldIds: Set<Long>, universeCode: String, eventIds: Set<Long>
    ): ScopedSnapshot = db.withTransaction {
        val records = SqlInChunks.flat(characterIds, query = dao::recordsForCharacters).sortedBy { it.code }
        val bindings = SqlInChunks.flat(novelIds, query = dao::novelCalendarReferencesFor).sortedBy { it.novelCode }
        val roots = records.mapTo(linkedSetOf()) { it.basisCode }
        val graph = loadGraph(roots, includeWithdrawn = true)
        val calendarCodes = graph.bases.values.mapNotNullTo(linkedSetOf()) { it.calendarCode }
        bindings.mapNotNullTo(calendarCodes) { it.calendarCode }
        val calendars = SqlInChunks.flat(calendarCodes, query = dao::calendars).sortedBy { it.code }
        val usedFieldIds = records.mapNotNull { it.fieldDefinitionId }.distinct().filter { it in fieldIds }
        val includedFields = SqlInChunks.flat(usedFieldIds, query = db.fieldDefinitionDao()::getFieldsByIds)
            .associate { it.id to TemporalBackupSnapshot.FieldReference(universeCode, it.key) }
        val portable = records.map { it.toSnapshotRecord(includedFields[it.fieldDefinitionId]) }
        val references = SqlInChunks.flat(records.map { it.code }, query = dao::eventReferences)
        ScopedSnapshot(
            TemporalBackupSnapshot(calendars, graph.bases.values.sortedBy { it.code }, graph.links.sortedBy { it.code },
                portable, bindings.takeIf { it.isNotEmpty() }, snapshotEventReferences(references, eventIds)),
            records.count { it.fieldDefinitionId != null && it.fieldDefinitionId !in includedFields }
        )
    }

    data class SnapshotTargets(
        val characters: Map<String, Long>,
        val fields: Map<TemporalBackupSnapshot.FieldReference, Long>,
        val novels: Map<String, Long>,
        val events: Map<String, Long> = emptyMap()
    )

    /** Whole-snapshot restore for an empty temporal store. An identical retry does not mutate the store. */
    suspend fun restoreBackup(snapshot: TemporalBackupSnapshot) = db.withTransaction {
        val incoming = snapshot.copy(
            calendars = snapshot.calendars.sortedBy { it.code },
            bases = snapshot.bases.sortedBy { it.code },
            order = snapshot.order.sortedBy { it.code },
            records = snapshot.records.sortedBy { it.fact.code },
            novelCalendars = snapshot.novelCalendars?.takeIf { it.isNotEmpty() }?.sortedBy { it.novelCode },
            eventReferences = snapshot.eventReferences?.takeIf { it.isNotEmpty() }?.sortedBy { it.recordCode }
        )
        val current = readBackupSnapshot()
        if (incoming == current) return@withTransaction
        if (!current.isEmpty) throw BackupConflict()

        val characters = SqlInChunks.flat(
            incoming.records.filter { it.hasCharacterReference }.map { it.fact.characterCode }.distinct(),
            query = db.characterDao()::getCharactersByCodes
        ).associate { it.code to it.id }
        val universes = db.universeDao().getAllUniversesList().associate { it.id to it.code }
        val fields = db.fieldDefinitionDao().getAllFieldsList().groupBy { it.reference(universes) }
            .mapNotNull { (reference, matches) -> matches.singleOrNull()?.let { reference to it.id } }.toMap()
        val novels = SqlInChunks.flat(incoming.novelCalendars.orEmpty().map { it.novelCode }.distinct(),
            query = db.novelDao()::getNovelsByCodes).associate { it.code to it.id }
        val events = SqlInChunks.flat(incoming.eventReferences.orEmpty().filter { it.attached }.map { it.eventCode }.distinct(),
            query = db.timelineDao()::getEventsByCodes).associate { requireNotNull(it.code) to it.id }
        writeTemporalSnapshot(incoming, SnapshotTargets(characters, fields, novels, events))
    }

    internal suspend fun restoreWorldSnapshot(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets) =
        db.withTransaction { writeTemporalSnapshot(snapshot, targets) }

    private suspend fun writeTemporalSnapshot(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets) {
        snapshot.requireValid()
        val bases = snapshot.bases.associateBy { it.code }
        for (calendar in snapshot.calendars) dao.insertCalendar(calendar)
        val bindings = snapshot.novelCalendars.orEmpty()
        for (binding in bindings) {
            val novelId = requireNotNull(targets.novels[binding.novelCode])
            dao.putNovelCalendar(TemporalNovelCalendar(novelId, binding.calendarCode, binding.revision))
        }
        for (basis in snapshot.bases) dao.insertBasis(basis)
        for (link in snapshot.order) dao.insertOrder(link)
        val checkedBases = hashSetOf<String>()
        for (link in snapshot.order) {
            if (link.withdrawn || link.earlierBasisCode in checkedBases) continue
            val graph = loadGraph(setOf(link.earlierBasisCode))
            val boundary = bases.getValue(link.earlierBasisCode).boundary(link.earlierPhase)
            graph.orderProblem(boundary)?.let { throw InvalidOrder(it) }
            checkedBases.addAll(graph.basisCodes)
        }
        for ((record, hasCharacterReference, fieldReference) in snapshot.records) {
            val characterId = if (hasCharacterReference) requireNotNull(targets.characters[record.characterCode]) else null
            val fieldId = fieldReference?.let { requireNotNull(targets.fields[it]) }
            dao.insertRecord(record.copy(characterId = characterId, fieldDefinitionId = fieldId))
        }
        for (reference in snapshot.eventReferences.orEmpty()) {
            val eventId = if (reference.attached) requireNotNull(targets.events[reference.eventCode]) else null
            dao.putEventReference(TemporalEventReference(reference.recordCode, eventId, reference.eventCode))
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
            records.map { record -> record.toSnapshotRecord(record.fieldDefinitionId?.let { fields.getValue(it).reference(universes) }) },
            dao.novelCalendarReferences().takeIf { it.isNotEmpty() }, snapshotEventReferences(dao.allEventReferences())
        )
    }

    private suspend fun snapshotEventReferences(
        references: List<TemporalEventReference>, eventScope: Set<Long>? = null
    ): List<TemporalBackupSnapshot.EventReference>? {
        if (references.isEmpty()) return null
        val eventIds = references.mapNotNullTo(linkedSetOf()) { it.eventId }
        val events = SqlInChunks.flat(eventIds, query = db.timelineDao()::getEventsByIds).associateBy { it.id }
        return references.sortedBy { it.recordCode }.map { reference ->
            val event = events[reference.eventId]
            val code = event?.code?.takeIf { it.isNotBlank() } ?: reference.eventCode
            val attached = event != null && (eventScope == null || event.id in eventScope)
            TemporalBackupSnapshot.EventReference(reference.recordCode, code, attached)
        }
    }

    private fun TemporalAttributeRecord.toSnapshotRecord(field: TemporalBackupSnapshot.FieldReference?) =
        TemporalBackupSnapshot.Record(copy(characterId = null, fieldDefinitionId = null), characterId != null, field)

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
            val key = time.date.periodKey()
            val basis = dao.periodEnd(time.calendar, key) ?: TemporalBasis(
                UUID.randomUUID().toString(), time.calendar, TemporalBasisKind.PERIOD_END,
                time.date.year, time.date.month, time.date.day, key
            ).also { dao.insertBasis(it) }
            basis to Phase.AT
        }
    }

    private suspend fun loadGraph(roots: Set<String>, includeWithdrawn: Boolean = false): Graph {
        val visited = linkedSetOf<String>()
        val links = linkedSetOf<TemporalOrderLink>()
        var frontier = roots
        while (frontier.isNotEmpty()) {
            visited.addAll(frontier)
            val found = if (includeWithdrawn) {
                SqlInChunks.flat(frontier, query = dao::retainedLinksFrom) +
                    SqlInChunks.flat(frontier, query = dao::retainedLinksTo)
            } else {
                SqlInChunks.flat(frontier, query = dao::linksFrom) +
                    SqlInChunks.flat(frontier, query = dao::linksTo)
            }
            links.addAll(found)
            frontier = found.flatMap { listOf(it.earlierBasisCode, it.laterBasisCode) }
                .filterTo(linkedSetOf()) { it !in visited }
        }
        return Graph(SqlInChunks.flat(visited, query = dao::bases).associateBy { it.code }, links)
    }

    private class Graph(val bases: Map<String, TemporalBasis>, val links: Set<TemporalOrderLink>) {
        val basisCodes: Set<String> get() = bases.keys

        fun withBasis(basis: TemporalBasis) = Graph(bases + (basis.code to basis), links)

        fun withLink(link: TemporalOrderLink) = Graph(bases, buildSet {
            links.filterTo(this) { it.code != link.code }
            if (!link.withdrawn) add(link)
        })

        fun orderProblem(query: Boundary): TemporalFieldResolver.Result.Unsupported? =
            resolve(query, emptyList()) as? TemporalFieldResolver.Result.Unsupported

        fun orderProof(previous: TemporalOrderLink): List<TemporalOrderLink>? {
            val edges = links.associateBy { it.code }
            val boundary = previous.toRelation()
            return TemporalFieldResolver.orderProof(boundary.earlier, boundary.later, anchors(),
                links.sortedBy { it.code }.map { it.toRelation() })?.map(edges::getValue)
        }

        fun resolve(
            query: Boundary,
            records: List<TemporalAttributeRecord>,
            valueKey: (Value) -> Any = { it }
        ): TemporalFieldResolver.Result =
            TemporalFieldResolver.resolve(
                query,
                records.map { TemporalFieldResolver.Fact(it.code, it.kind, bases.getValue(it.basisCode).boundary(it.phase), it.value()) },
                anchors(),
                links.map { it.toRelation() },
                valueKey
            )

        private fun anchors(): Map<String, TemporalFieldResolver.Anchor> =
            bases.values.filter { it.kind == TemporalBasisKind.OCCURRENCE }
                .associate { it.code to TemporalFieldResolver.Anchor(it.calendarCode, it.date()) }

        private fun TemporalOrderLink.toRelation() = TemporalFieldResolver.Before(
            code, bases.getValue(earlierBasisCode).boundary(earlierPhase), bases.getValue(laterBasisCode).boundary(laterPhase)
        )
    }
}

private fun FieldDefinition.isTemporalFieldIn(universeId: Long?): Boolean =
    this.universeId == universeId && entityType == FieldDefinition.ENTITY_CHARACTER &&
        fieldType != null && fieldType != FieldType.CALCULATED && !key.startsWith("__") &&
        SemanticRole.fromConfig(config)?.linkedKey.isNullOrEmpty()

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
