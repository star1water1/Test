package com.novelcharacter.app.data.repository

import androidx.room.withTransaction
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TemporalEventReference
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.generateEntityCode
import com.novelcharacter.app.data.dao.TemporalRecordDao.EventReferenceDisplay
import com.novelcharacter.app.data.dao.TemporalRecordDao.TimeOwner
import com.novelcharacter.app.data.model.TemporalNovelCalendar
import com.novelcharacter.app.data.model.TemporalProfileLink
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.TemporalOrderLink
import com.novelcharacter.app.data.model.TemporalTimelineRow
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.util.CharacterRepresentativeImage
import com.novelcharacter.app.util.ImagePathMatch
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.TemporalFieldResolver
import com.novelcharacter.app.util.TemporalFieldResolver.Boundary
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.valueKey
import java.util.UUID
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Transaction boundary for a character's dated field, name and image facts. Legacy rows and profile projections have separate lifecycles. */
internal class TemporalRecordRepository(private val db: AppDatabase) {
    data class Target(val characterId: Long, val fieldId: Long, val aspect: TemporalAspect = TemporalAspect.FIELD) {
        constructor(characterId: Long, subject: TemporalSubject) : this(characterId, subject.fieldId, subject.aspect)
    }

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
        val subjects: List<TemporalSubject>
    )

    data class ChangeDraft(
        val operationId: UUID,
        val scope: ChangeScope,
        val calendarCode: String?,
        val usesWorkCalendar: Boolean,
        val date: Date?,
        val fields: List<ChangeField>,
        /** What happened at an event takes the event's date and shares the event's basis. */
        val event: EventPoint? = null
    )

    /** [basis] is null until the first record of the event gives it a calendar. */
    data class EventPoint(val event: TimelineEvent, val basis: TemporalBasis?)

    data class ChangeField(
        val subject: TemporalSubject,
        val after: Value,
        val before: Value? = null,
        val note: String = ""
    ) {
        constructor(definition: FieldDefinition, after: Value, before: Value? = null, note: String = "") :
            this(TemporalSubject.of(definition), after, before, note)
    }

    data class ChangeFieldPreview(
        val subject: TemporalSubject,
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
        val subject: TemporalSubject,
        val basisRevision: Long
    ) : IllegalStateException()
    data class InvalidOrder(val result: TemporalFieldResolver.Result.Unsupported) : IllegalArgumentException()
    /** The date belongs to an event. Moving the event or ending the link changes it. */
    class OwnedByEvent : IllegalStateException()

    data class BasisDatePlan(
        val original: TemporalBasis,
        val date: Date?,
        val evidence: TimeEvidence,
        val problem: TemporalFieldResolver.Result.Unsupported?,
        val workYearImpacts: List<WorkYearImpact>
    )

    /** Some of the records on an occurrence given one of their own. [orders] are copies; the originals stay where they are. */
    data class SeparationPlan(
        val original: TemporalBasis,
        val separated: TemporalBasis,
        val moving: Set<TemporalAttributeRecord>,
        val keepOrders: Boolean,
        val orders: List<TemporalOrderLink>,
        val evidence: TimeEvidence,
        val problem: TemporalFieldResolver.Result.Unsupported?,
        val workYearImpacts: List<WorkYearImpact>
    ) {
        val staying: List<TemporalAttributeRecord> get() = evidence.records.filter { it.basisCode == original.code && it !in moving }
    }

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
        val relatedEvent: EventReferenceDisplay? = null,
        val timeOwner: TimeOwner? = null
    ) {
        val value: Value get() = record.value()
    }

    /** [subject] is missing when the recorded field's definition is no longer attached. */
    data class HistoryField(
        val subject: TemporalSubject?,
        val keyAtCreation: String,
        val universeCodeAtCreation: String?,
        val entries: List<HistoryEntry>,
        val canResolve: Boolean
    ) {
        val definition: FieldDefinition? get() = subject?.definition
    }

    data class CharacterHistory(
        val fields: List<HistoryField>,
        val workCalendar: TemporalCalendar?,
        val workYear: Int?,
        val availableSubjects: List<TemporalSubject>,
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
        val otherRecords: Int,
        val owner: TimeOwner? = null
    )

    data class HistoryTimeEvidence(val bases: List<HistoryTimeBasis>, val links: List<TemporalOrderLink>)

    /** [fieldName] is null for a record about the character's name or image. */
    data class TimelineEntry(
        val source: HistoryEntry, val characterName: String, val novelTitle: String?, val fieldName: String?, val ownerEventId: Long? = null,
        val novelId: Long? = null
    )

    /** Someone a change at an event can be recorded for. [related] when the event already names them. */
    data class EventCharacter(val character: Character, val novelTitle: String?, val related: Boolean)

    data class TimelineFilter(
        val novelId: Long?, val characterId: Long?, val kind: Kind?, val years: IntRange, val search: String = "",
        val calendarCode: String? = null, val includeUndated: Boolean = true
    )

    /** One side of a comparison. [calendar] is null for an occurrence whose calendar is undecided. */
    data class ComparedPoint(val time: Time, val basis: TemporalBasis?, val calendar: TemporalCalendar?)

    data class ComparedSubject(
        val subject: TemporalSubject,
        val left: TemporalFieldResolver.Result,
        val right: TemporalFieldResolver.Result,
        val differs: Boolean
    )

    /** Both sides are judged from the same revision of the records. [fields] lists the fields that have a record. */
    data class Comparison(
        val characterName: String,
        val left: ComparedPoint,
        val right: ComparedPoint,
        val name: ComparedSubject,
        val image: ComparedSubject,
        val fields: List<ComparedSubject>,
        val recordedPoints: List<ComparedPoint>,
        val calendars: List<TemporalCalendar>
    )

    data class WorkYearRead(val time: Time.PeriodEnd, val profileValue: String?, val history: HistoryRead)

    enum class ProfileGap { NO_WORK_YEAR, UNDETERMINED, IMAGE_MISSING }

    /** An item's profile value beside what its records say at the end of the novel's standard year. */
    data class ProfileReading(
        val target: Target,
        val subject: TemporalSubject,
        val year: Int?,
        /** In the stored form of a record; empty when the profile holds nothing. */
        val profile: String,
        /** What the profile would receive, or null while [gap] leaves nothing definite to place there. */
        val recorded: String?,
        val gap: ProfileGap?,
        /** The value last placed on the profile, or null when this item does not follow its records. */
        val applied: String?,
        /** Why nothing definite is recorded at [year], for readers that pass the reason on. Null once [recorded] is known. */
        val result: TemporalFieldResolver.Result? = null
    ) {
        val follows: Boolean get() = applied != null
        val matches: Boolean get() = recorded != null && same(recorded, profile)
        /** The author changed the profile directly, so a differing record waits for a decision. */
        val held: Boolean get() = applied != null && recorded != null && !matches && !same(applied, profile)

        private fun same(left: String, right: String): Boolean {
            val key = subject.valueKey()
            fun of(text: String) = key(if (text.isEmpty()) Value.Clear else Value.Text(text))
            return of(left) == of(right)
        }
    }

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
        val subject: TemporalSubject,
        val point: ObservationPoint,
        val atWorkYear: Boolean,
        val savedProfile: String?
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
        val subject: TemporalSubject,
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
    private val writer = TemporalWriter(dao)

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
        reviewedConflict: ConflictReview? = null,
        keepConflict: Boolean = false
    ): TemporalAttributeRecord = db.withTransaction {
        require(code.isNotBlank())
        val (character, subject) = requireTarget(target)
        require(subject.accepts(content.value))
        val universeCode = subject.definition?.universeId?.let { checkNotNull(db.universeDao().getUniverseById(it)).code }
        val (basis, phase) = storeTime(content.time)
        val record = newRecord(code, target.characterId, character.code, subject, universeCode, basis.code, phase, kind,
            content.value, content.note)
        val current = dao.record(code)
        if (current != null) {
            if (current != record) throw ConcurrentEdit(code)
            return@withTransaction current
        }
        if (!keepConflict) requireReviewedConflict(record, target, subject, reviewedConflict)
        writer.insert(record)
        record
    }

    suspend fun changeContext(characterId: Long): ChangeContext? = db.withTransaction {
        val (character, scope) = readChangeScope(characterId) ?: return@withTransaction null
        val calendars = dao.allCalendars()
        ChangeContext(scope, character.name, calendars.firstOrNull { it.code == scope.workCalendarBinding?.calendarCode },
            calendars, editableSubjects(scope.universeId))
    }

    private suspend fun editableSubjects(universeId: Long?): List<TemporalSubject> {
        val definitions = db.fieldDefinitionDao().let { dao ->
            universeId?.let { dao.getFieldsByUniverseList(it) } ?: dao.getGlobalFieldsList()
        }
        return listOf(TemporalSubject.NAME, TemporalSubject.IMAGE) +
            definitions.filter { it.isTemporalFieldIn(universeId) }.map(TemporalSubject::of)
    }

    private fun newRecord(
        code: String, characterId: Long, characterCode: String, subject: TemporalSubject, universeCode: String?,
        basisCode: String, phase: Phase, kind: Kind, value: Value, note: String
    ) = TemporalAttributeRecord(
        code, characterId, characterCode, subject.definition?.id, subject.key,
        universeCode.takeIf { subject.aspect == TemporalAspect.FIELD }, basisCode, phase, kind,
        value.kind(), (value as? Value.Text)?.raw, note, aspect = subject.aspect
    )

    /** Current images first, then images that only earlier records still show. */
    suspend fun imageChoices(characterId: Long): List<String> = db.withTransaction {
        val character = db.characterDao().getCharacterById(characterId) ?: return@withTransaction emptyList()
        val recorded = dao.characterRecords(characterId).filter { it.aspect == TemporalAspect.IMAGE }.mapNotNull { it.rawText }
        (CharacterRepresentativeImage.paths(character.imagePaths) + recorded).distinctBy(ImagePathMatch::canonical)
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
        verifyMatchingChange(draft, basis, proposed)
        readChangePlan(draft, basis, proposed)
    }

    /** Commits all values at the reviewed occurrence and retains the original authored coordinates on retry. */
    suspend fun createChange(plan: ChangePlan): List<TemporalAttributeRecord> = db.withTransaction {
        val draft = plan.draft
        val proposedBasis = validateChange(draft)
        val proposedRecords = changeRecords(draft, proposedBasis)
        if (verifyMatchingChange(draft, proposedBasis, proposedRecords)) return@withTransaction proposedRecords
        if (readChangePlan(draft, proposedBasis, proposedRecords) != plan) throw ConcurrentEdit(proposedBasis.code)
        if (draft.event?.basis == null) writer.insert(proposedBasis)
        draft.event?.takeIf { it.basis == null }?.event?.let { event ->
            val code = event.code?.takeIf { it.isNotBlank() } ?: generateEntityCode().also { db.timelineDao().assignEventCode(event.id, it) }
            writer.put(TemporalEventBasis(proposedBasis.code, event.id, code))
        }
        proposedRecords.onEach { writer.insert(it) }
    }

    /** The events a change of this character can happen at, most recent first. */
    suspend fun eventPoints(characterId: Long): List<EventPoint> = db.withTransaction {
        val scope = readChangeScope(characterId)?.second ?: return@withTransaction emptyList()
        val events = db.timelineDao().eventsEligibleForRecordReference(scope.universeId, scope.novelId)
        val owned = dao.allEventBases().associate { it.eventId to it.basisCode }
        val bases = SqlInChunks.flat(events.mapNotNull { owned[it.id] }, query = dao::bases).associateBy { it.code }
        events.map { EventPoint(it, owned[it.id]?.let(bases::getValue)) }
    }

    /** Those the event already names come first; the rest share its universe or one of its novels. */
    suspend fun charactersFor(event: TimelineEvent): List<EventCharacter> = db.withTransaction {
        val novels = db.novelDao().getAllNovelsList().associateBy { it.id }
        val eventNovels = db.timelineDao().getNovelIdsForEvent(event.id).toSet()
        val related = db.timelineDao().getCharacterIdsForEvent(event.id).toSet()
        db.characterDao().getAllCharactersList().filter {
            novels[it.novelId]?.universeId == event.universeId || it.novelId in eventNovels
        }.map { EventCharacter(it, novels[it.novelId]?.title, it.id in related) }
            .sortedWith(compareByDescending<EventCharacter> { it.related }.thenBy { it.character.name })
    }

    fun observeNovelCalendar(novelId: Long) = db.invalidationTracker.createFlow("temporal_novel_calendars", "temporal_calendars")
        .map { novelCalendar(novelId) }

    private suspend fun verifyMatchingChange(
        draft: ChangeDraft, basis: TemporalBasis, records: List<TemporalAttributeRecord>
    ): Boolean {
        val stored = dao.basis(basis.code) ?: return false
        val authored = dao.recordsOn(listOf(basis.code)).filter { it.code.startsWith("${draft.operationId}:") }
        if (authored.isEmpty() && draft.event != null) return false
        if (stored != basis || authored.toSet() != records.toSet()) throw ConcurrentEdit(basis.code)
        return true
    }

    private suspend fun validateChange(draft: ChangeDraft): TemporalBasis {
        require(draft.fields.isNotEmpty() && draft.fields.distinctBy { it.subject.id }.size == draft.fields.size)
        require(draft.fields.all { it.subject.accepts(it.after) && (it.before == null || it.subject.accepts(it.before)) })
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

        val definitions = draft.fields.mapNotNull { it.subject.definition }
        val storedFields = SqlInChunks.flat(definitions.map { it.id }, query = db.fieldDefinitionDao()::getFieldsByIds)
            .associateBy { it.id }
        for (definition in definitions) {
            if (storedFields[definition.id] != definition || !definition.isTemporalFieldIn(current.universeId)) {
                throw ConcurrentEdit(operation)
            }
        }
        val basis = TemporalBasis(operation, draft.calendarCode, TemporalBasisKind.OCCURRENCE, draft.date?.year,
            draft.date?.month, draft.date?.day, periodKey = null)
        val point = draft.event ?: return basis
        require(draft.date == point.event.recordedDate() && draft.calendarCode != null)
        val event = db.timelineDao().getEventById(point.event.id)
        if (event == null || event.recordedDate() != draft.date || !db.canRecordUse(event, current.universeId, current.novelId)) {
            throw ConcurrentEdit(operation)
        }
        val owned = dao.eventBasisOf(event.id)?.let { checkNotNull(dao.basis(it.basisCode)) }
        // A retry after its own success finds the basis it created.
        if (owned != point.basis && owned != basis) throw ConcurrentEdit(operation)
        if (owned != null && owned.calendarCode != draft.calendarCode) throw ConcurrentEdit(operation)
        return owned ?: basis
    }

    private fun changeRecords(draft: ChangeDraft, basis: TemporalBasis): List<TemporalAttributeRecord> = buildList {
        for (field in draft.fields) {
            fun record(value: Value, phase: Phase, kind: Kind, suffix: String, note: String = ""): TemporalAttributeRecord =
                newRecord("${draft.operationId}:${field.subject.id}:$suffix", draft.scope.characterId, draft.scope.characterCode,
                    field.subject, draft.scope.universeCode, basis.code, phase, kind, value, note)
            field.before?.let { add(record(it, Phase.BEFORE, Kind.OBSERVATION, "before")) }
            add(record(field.after, Phase.AFTER, Kind.CHANGE, "after", field.note))
        }
    }

    private suspend fun readChangePlan(
        draft: ChangeDraft, basis: TemporalBasis, proposedRecords: List<TemporalAttributeRecord>
    ): ChangePlan {
        val fields = draft.fields.map { field ->
            val subject = field.subject
            val records = activeRecords(draft.scope.characterId, subject)
                .filterNot { it.basisCode == basis.code && it.code.startsWith("${draft.operationId}:") }
            val graph = loadGraph(records.mapTo(linkedSetOf()) { it.basisCode }).withBasis(basis)
            val additions = proposedRecords.filter { it.aspect == subject.aspect && it.fieldDefinitionId == subject.definition?.id }
            val before = basis.boundary(Phase.BEFORE)
            val compare = subject.valueKey()
            val previous = graph.resolve(before, records, compare)
            val revisedBefore = if (field.before == null) previous else graph.resolve(before, records + additions, compare)
            ChangeFieldPreview(
                subject, previous, revisedBefore,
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
        if (dao.basis(plan.basis.code) == null) writer.insert(plan.basis)
        writer.insert(plan.record)
        plan.record
    }

    private suspend fun validateObservation(source: ObservationSource) {
        val target = Target(source.owner.characterId, source.subject)
        val code = source.point.occurrence?.code ?: source.owner.characterCode
        val live = readObservationSource(target, source.point.time(), source.atWorkYear) ?: throw ConcurrentEdit(code)
        val current = if (source.atWorkYear) live else live.copy(
            owner = live.owner.copy(workCalendarBinding = source.owner.workCalendarBinding)
        )
        if (current != source) throw ConcurrentEdit(code)
    }

    private suspend fun readObservationSource(target: Target, time: Time, atWorkYear: Boolean): ObservationSource? {
        val (character, owner) = readChangeScope(target.characterId) ?: return null
        val subject = readSubject(target.aspect, target.fieldId, owner.universeId) ?: return null
        val point = when (time) {
            is Time.Occurrence -> {
                val basis = dao.basis(time.code)?.takeIf { it.kind == TemporalBasisKind.OCCURRENCE } ?: return null
                ObservationPoint(basis, basis.calendarCode?.let { dao.calendar(it) }, basis.date(), time.phase)
            }
            is Time.PeriodEnd -> ObservationPoint(null, dao.calendar(time.calendar) ?: return null, time.date, Phase.AT)
            is Time.NewOccurrence -> return null
        }
        if (atWorkYear && currentWorkYearTime(owner) != time) return null
        return ObservationSource(owner, subject, point, atWorkYear, if (atWorkYear) profileValue(character, subject) else null)
    }

    /** The value the author currently keeps on the profile, in the stored form of a record. */
    private suspend fun profileValue(character: Character, subject: TemporalSubject): String? = when (subject.aspect) {
        TemporalAspect.FIELD -> db.characterFieldValueDao().getValue(character.id, subject.fieldId)?.value
        TemporalAspect.NAME -> TemporalName.of(character).encode().ifEmpty { null }
        TemporalAspect.IMAGE -> character.representativeImagePath.ifBlank { null }
    }

    private suspend fun readSubject(aspect: TemporalAspect, fieldId: Long, universeId: Long?): TemporalSubject? = when (aspect) {
        TemporalAspect.FIELD -> db.fieldDefinitionDao().getFieldById(fieldId)
            ?.takeIf { it.isTemporalFieldIn(universeId) }?.let(TemporalSubject::of)
        TemporalAspect.NAME -> TemporalSubject.NAME
        TemporalAspect.IMAGE -> TemporalSubject.IMAGE
    }

    private suspend fun activeRecords(characterId: Long, subject: TemporalSubject) =
        dao.activeRecords(characterId, subject.aspect, subject.fieldId)

    private suspend fun currentWorkYearTime(owner: ChangeScope): Time.PeriodEnd? {
        val calendar = owner.workCalendarBinding?.calendarCode ?: return null
        val novelId = owner.novelId ?: return null
        val year = db.novelDao().getNovelById(novelId)?.standardYear ?: return null
        return Time.PeriodEnd(calendar, Date(year))
    }

    private suspend fun readObservationPlan(
        operationId: UUID, source: ObservationSource, value: Value, note: String
    ): ObservationPlan {
        require(source.subject.accepts(value))
        val point = source.point
        val code = operationId.toString()
        val basis = point.occurrence ?: plannedPeriodEnd(checkNotNull(point.calendar).code, checkNotNull(point.date), "$code:period")
        val record = newRecord(code, source.owner.characterId, source.owner.characterCode, source.subject,
            source.owner.universeCode, basis.code, point.phase, Kind.OBSERVATION, value, note)
        val stored = dao.record(code)
        if (stored != null && stored != record) throw ConcurrentEdit(code)
        val records = activeRecords(source.owner.characterId, source.subject).filterNot { it.code == code }
        val graph = loadGraph(records.mapTo(linkedSetOf(basis.code)) { it.basisCode }).withBasis(basis)
        val query = basis.boundary(point.phase)
        val compare = source.subject.valueKey()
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
        plan.destination?.basis?.let { if (dao.basis(it.code) == null) writer.insert(it) }
        if (applied != original) writer.update(applied)
        applied
    }

    /** The stored record as something an author can correct, or null when its character or item is out of reach. */
    internal suspend fun editSource(code: String): RecordEditSource? = db.withTransaction {
        dao.record(code)?.let { readAttachedRecordSource(it) }
    }

    /** How many of these records state another value than a record beside them at the same boundary. */
    internal suspend fun disagreeing(codes: Collection<String>): Int = db.withTransaction {
        codes.count { code ->
            val source = editSource(code)?.takeUnless { it.entry.record.withdrawn } ?: return@count false
            conflictingRecords(source.entry.record, activeRecords(source.owner.characterId, source.subject),
                source.subject.valueKey()).isNotEmpty()
        }
    }

    private suspend fun readRecordEditSource(record: TemporalAttributeRecord): RecordEditSource =
        readAttachedRecordSource(record) ?: throw ConcurrentEdit(record.code)

    private suspend fun readAttachedRecordSource(record: TemporalAttributeRecord): RecordEditSource? {
        val characterId = record.characterId ?: return null
        val (character, owner) = readChangeScope(characterId) ?: return null
        if (owner.characterCode != record.characterCode) return null
        val subject = readSubject(record.aspect, record.fieldDefinitionId ?: 0L, owner.universeId) ?: return null
        val basis = checkNotNull(dao.basis(record.basisCode))
        val calendar = basis.calendarCode?.let { dao.calendar(it) }
        val workYear = owner.novelId?.let { db.novelDao().getNovelById(it)?.standardYear }
        return RecordEditSource(HistoryEntry(record, basis, calendar), subject, owner, character.name, workYear)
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
                require(!original.withdrawn && source.subject.accepts(edit.value))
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
        val records = activeRecords(source.owner.characterId, source.subject)
        val remaining = records.filterNot { it.code == original.code }
        val updated = if (revised.withdrawn) remaining else remaining + revised
        val boundary = originalBasis.boundary(original.phase)
        val workBoundary = source.workYearBoundary()
        val roots = records.mapTo(linkedSetOf(original.basisCode)) { it.basisCode }
        destination?.let { roots.add(it.code) }
        workBoundary?.let { dao.periodEnd(it.calendar, it.date.periodKey())?.let { basis -> roots.add(basis.code) } }
        val storedGraph = loadGraph(roots)
        val graph = destination?.let(storedGraph::withBasis) ?: storedGraph
        val compare = source.subject.valueKey()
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
        val (_, subject) = requireTarget(target)
        require(subject.accepts(content.value))
        val (basis, phase) = storeTime(content.time)
        val revised = current.copy(
            basisCode = basis.code, phase = phase, valueKind = content.value.kind(),
            rawText = (content.value as? Value.Text)?.raw, note = content.note
        )
        if (revised == current) return@withTransaction current
        requireReviewedConflict(revised, target, subject, reviewedConflict)
        revised.copy(revision = current.revision + 1).also { writer.update(it) }
    }

    suspend fun withdraw(code: String, expectedRevision: Long): TemporalAttributeRecord = db.withTransaction {
        val current = requireRevision(code, expectedRevision)
        require(!current.withdrawn)
        current.copy(withdrawn = true, revision = current.revision + 1).also { writer.update(it) }
    }

    suspend fun restore(
        code: String,
        expectedRevision: Long,
        reviewedConflict: ConflictReview? = null
    ): TemporalAttributeRecord = db.withTransaction {
        val current = requireRevision(code, expectedRevision)
        require(current.withdrawn)
        val target = current.target()
        val (_, subject) = requireTarget(target)
        requireReviewedConflict(current, target, subject, reviewedConflict)
        current.copy(withdrawn = false, revision = current.revision + 1).also { writer.update(it) }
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
        writer.insert(link)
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
        if (live == null) return@withTransaction plan.revised.also { writer.insert(it) }
        if (plan.revised == live) return@withTransaction live
        plan.revised.copy(revision = live.revision + 1).also { writer.update(it) }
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
        // A deleted event brought back later must not take over a date corrected in the meantime.
        writer.removeOwner(basis.code)
        revised.copy(revision = revised.revision + 1).also { writer.update(it) }
    }

    /** How many orders are stated directly about an occurrence. */
    suspend fun statedOrders(basisCode: String): Int = db.withTransaction { ordersFor(basisCode, basisCode).size }

    /** The records that share an occurrence, with the names an author knows them by. */
    suspend fun recordsAt(basisCode: String): List<RecordEditSource> = db.withTransaction {
        dao.recordsOn(listOf(basisCode)).mapNotNull { readAttachedRecordSource(it) }
            .sortedWith(compareBy({ it.characterName }, { it.entry.record.characterCode }, { it.entry.record.fieldKeyAtCreation },
                { it.entry.record.phase }, { it.entry.record.code }))
    }

    /**
     * @param separatedCode names the new occurrence, so that a reviewed plan and its application mean the same one.
     * @param keepOrders whether what was stated about the shared occurrence is also true of the records that leave it.
     */
    suspend fun planSeparation(
        basis: TemporalBasis, separatedCode: String, recordCodes: Set<String>, date: Date?, keepOrders: Boolean
    ): SeparationPlan = db.withTransaction {
        if (dao.basis(basis.code) != basis || dao.basis(separatedCode) != null) throw ConcurrentEdit(basis.code)
        separationPlan(basis, separatedCode, recordCodes, date, keepOrders)
    }

    suspend fun applySeparation(plan: SeparationPlan): TemporalBasis = db.withTransaction {
        val original = plan.original
        if (dao.basis(original.code) != original || dao.basis(plan.separated.code) != null) throw ConcurrentEdit(original.code)
        val current = separationPlan(original, plan.separated.code, plan.moving.mapTo(hashSetOf()) { it.code },
            plan.separated.date(), plan.keepOrders)
        if (current != plan) throw ConcurrentEdit(original.code)
        current.problem?.let { throw InvalidOrder(it) }
        separate(current.moving, current.separated, current.orders)
        current.separated
    }

    private suspend fun separationPlan(
        basis: TemporalBasis, separatedCode: String, recordCodes: Set<String>, date: Date?, keepOrders: Boolean
    ): SeparationPlan {
        require(basis.kind == TemporalBasisKind.OCCURRENCE)
        if (dao.eventBasis(basis.code)?.eventId != null) throw OwnedByEvent()
        val shared = dao.recordsOn(listOf(basis.code))
        val moving = shared.filterTo(linkedSetOf()) { it.code in recordCodes }
        if (moving.size != recordCodes.size) throw ConcurrentEdit(basis.code)
        require(moving.isNotEmpty() && moving.size < shared.size)
        val separated = basis.copy(code = separatedCode, revision = 0).withDate(date)
        val orders = if (keepOrders) ordersFor(basis.code, separatedCode) else emptyList()
        val graph = loadGraph(setOf(basis.code))
        fun Graph.separated() = orders.fold(withBasis(separated)) { next, link -> next.withLink(link) }
        val problem = graph.separated().orderProblem(separated.boundary(Phase.AT))
        val evidence = timeEvidence(graph)
        val impacts = if (problem == null) {
            workYearImpacts(evidence.records, setOf(basis.code),
                { if (it.code in recordCodes) it.copy(basisCode = separatedCode) else it }) { it.separated() }
        } else emptyList()
        return SeparationPlan(basis, separated, moving, keepOrders, orders, evidence, problem, impacts)
    }

    /** What is stated about one occurrence, restated about another. The codes follow from both, so a retry names the same links. */
    internal suspend fun ordersFor(basisCode: String, separatedCode: String): List<TemporalOrderLink> =
        (dao.linksFrom(listOf(basisCode)) + dao.linksTo(listOf(basisCode))).distinctBy { it.code }.sortedBy { it.code }
            .mapIndexed { index, link -> link.onto(basisCode, separatedCode).copy(code = "$separatedCode:order:$index", revision = 0) }

    internal suspend fun separate(moving: Collection<TemporalAttributeRecord>, separated: TemporalBasis, orders: List<TemporalOrderLink>) {
        writer.insert(separated)
        rebind(moving, separated.code)
        for (link in orders) writer.insert(link)
    }

    internal suspend fun rebind(moving: Collection<TemporalAttributeRecord>, basisCode: String) {
        for (record in moving) writer.update(record.copy(basisCode = basisCode, revision = record.revision + 1))
    }

    /** Which of these occurrences cannot take these dates. They are judged together, since they may move past one another. */
    internal suspend fun blockedMoves(dates: Map<String, Date?>): Set<String> = db.withTransaction {
        contradicted(SqlInChunks.flat(dates.keys, query = dao::bases).map { it.withDate(dates.getValue(it.code)) })
    }

    internal suspend fun moveOccurrences(dates: Map<String, Date?>) = db.withTransaction {
        for (basis in SqlInChunks.flat(dates.keys, query = dao::bases)) {
            if (dao.eventBasis(basis.code)?.eventId != null) throw OwnedByEvent()
            val revised = basis.withDate(dates.getValue(basis.code))
            if (revised == basis) continue
            writer.removeOwner(basis.code)
            writer.update(revised.copy(revision = basis.revision + 1))
        }
    }

    /** Which of these occurrences, at the dates given here, take part in a contradiction. */
    internal suspend fun contradicted(revised: Collection<TemporalBasis>): Set<String> = db.withTransaction {
        val proposed = revised.associateBy { it.code }
        val checked = hashSetOf<String>()
        val found = linkedSetOf<String>()
        for (basis in revised) {
            if (basis.code in checked) continue
            val stored = loadGraph(setOf(basis.code))
            val connected = stored.basisCodes.mapNotNull(proposed::get)
            checked.addAll(stored.basisCodes)
            val graph = connected.fold(stored) { graph, item -> graph.withBasis(item) }
            if (graph.orderProblem(basis.boundary(Phase.AT)) != null) connected.mapTo(found) { it.code }
        }
        found
    }

    private suspend fun basisDatePlan(basis: TemporalBasis, date: Date?): BasisDatePlan {
        require(basis.kind == TemporalBasisKind.OCCURRENCE)
        if (dao.eventBasis(basis.code)?.eventId != null) throw OwnedByEvent()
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
        records: Set<TemporalAttributeRecord>, editedRoots: Set<String>,
        move: (TemporalAttributeRecord) -> TemporalAttributeRecord = { it }, revise: (Graph) -> Graph
    ): List<WorkYearImpact> = records.asSequence().filter { !it.withdrawn && it.characterId != null }
        .sortedBy { it.code }.distinctBy { Triple(it.characterId, it.aspect, it.fieldDefinitionId) }.toList()
        .mapNotNull { record -> readWorkYearImpact(record, editedRoots, move, revise) }

    private suspend fun readWorkYearImpact(
        record: TemporalAttributeRecord, editedRoots: Set<String>,
        move: (TemporalAttributeRecord) -> TemporalAttributeRecord, revise: (Graph) -> Graph
    ): WorkYearImpact? {
        val source = readAttachedRecordSource(record) ?: return null
        val workBoundary = source.workYearBoundary() ?: return null
        val facts = activeRecords(source.owner.characterId, source.subject)
        val roots = facts.mapTo(editedRoots.toMutableSet()) { it.basisCode }
        dao.periodEnd(workBoundary.calendar, workBoundary.date.periodKey())?.let { roots.add(it.code) }
        val graph = loadGraph(roots)
        val compare = source.subject.valueKey()
        val values = RecordValueChange(graph.resolve(workBoundary, facts, compare),
            revise(graph).resolve(workBoundary, facts.map(move), compare))
        return WorkYearImpact(source, values, TimeEvidence(graph.bases, graph.links, facts.toSet()))
    }

    private fun RecordEditSource.workYearBoundary(): Boundary.PeriodEnd? =
        workYear?.let { year -> owner.workCalendarBinding?.calendarCode?.let { Boundary.PeriodEnd(it, Date(year)) } }

    private suspend fun timeEvidence(graph: Graph): TimeEvidence = TimeEvidence(
        graph.bases, graph.links, SqlInChunks.flat(graph.basisCodes, query = dao::recordsOn).toSet()
    )

    fun observeHistoryTimeEvidence(characterId: Long) = db.invalidationTracker.createFlow(
        "temporal_attribute_records", "temporal_bases", "temporal_order_links", "temporal_calendars",
        "temporal_event_bases", "timeline_events"
    ).map { historyTimeEvidence(characterId) }

    /** @param aspectNames what the screen calls a record that has no field name, so that word can be searched. */
    fun observeTimelineRecords(filter: TimelineFilter, aspectNames: Map<TemporalAspect, String> = emptyMap()) = dao.observeTimelineRows(
        filter.novelId, filter.characterId, filter.kind?.name, filter.years.first, filter.years.last,
        filter.calendarCode, filter.includeUndated
    ).map { rows ->
        val query = filter.search.trim()
        rows.asSequence().filter {
            query.isEmpty() || (listOfNotNull(it.characterName, it.novelTitle, aspectNames[it.record.aspect] ?: it.fieldName, it.record.note) +
                it.record.searchableValue())
                .any { value -> value.contains(query, ignoreCase = true) }
        }.map { it.toTimelineEntry() }.toList()
    }

    /** Live records citing the event, whoever they belong to. The event's own filters do not narrow this list. */
    suspend fun recordsReferencing(eventId: Long): List<TimelineEntry> = dao.recordsReferencing(eventId).map { it.toTimelineEntry() }

    private fun TemporalTimelineRow.toTimelineEntry() =
        TimelineEntry(HistoryEntry(record, basis, calendar), characterName, novelTitle,
            fieldName.takeIf { record.aspect == TemporalAspect.FIELD }, ownerEventId, novelId)

    suspend fun historyTimeEvidence(characterId: Long): HistoryTimeEvidence = db.withTransaction {
        val ownRecords = dao.characterRecords(characterId).groupBy { it.basisCode }
        val graph = loadGraph(ownRecords.keys, includeWithdrawn = true)
        val recordsByBasis = SqlInChunks.flat(graph.basisCodes, query = dao::basisUsage)
            .associate { it.basisCode to it.recordCount }
        val calendars = SqlInChunks.flat(graph.bases.values.mapNotNullTo(linkedSetOf()) { it.calendarCode }, query = dao::calendars)
            .associateBy { it.code }
        val owners = SqlInChunks.flat(graph.basisCodes, query = dao::timeOwners).associateBy { it.basisCode }
        val bases = graph.bases.values.map { basis ->
            val own = ownRecords[basis.code].orEmpty()
            HistoryTimeBasis(basis, calendars[basis.calendarCode], own.count { !it.withdrawn },
                own.count { it.withdrawn }, recordsByBasis.getOrDefault(basis.code, 0) - own.size, owners[basis.code])
        }.sortedWith(compareBy<HistoryTimeBasis> { it.calendar?.name }.thenBy { it.basis.year == null }
            .thenBy { it.basis.year }.thenBy { it.basis.month }.thenBy { it.basis.day }.thenBy { it.basis.code })
        HistoryTimeEvidence(bases, graph.links.sortedWith(compareBy<TemporalOrderLink> { it.withdrawn }.thenBy { it.code }))
    }

    fun observeHistory(characterId: Long) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "temporal_attribute_records", "temporal_bases",
        "temporal_calendars", "temporal_order_links", "temporal_novel_calendars", "character_field_values",
        "temporal_event_references", "temporal_event_bases", "timeline_events", "temporal_profile_links"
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
        val owners = SqlInChunks.flat(bases.keys, query = dao::timeOwners).associateBy { it.basisCode }

        val fields = records.groupBy { record ->
            val fieldId = record.fieldDefinitionId
            if (fieldId != null) Triple(fieldId, null, null)
            else Triple(record.aspect, record.fieldKeyAtCreation, record.fieldUniverseCode)
        }.values.map { group ->
            val first = group.first()
            val subject = when (first.aspect) {
                TemporalAspect.FIELD -> first.fieldDefinitionId?.let(definitions::get)?.let(TemporalSubject::of)
                TemporalAspect.NAME -> TemporalSubject.NAME
                TemporalAspect.IMAGE -> TemporalSubject.IMAGE
            }
            HistoryField(
                subject,
                first.fieldKeyAtCreation,
                first.fieldUniverseCode,
                group.map { record ->
                    val basis = bases.getValue(record.basisCode)
                    HistoryEntry(record, basis, basis.calendarCode?.let(calendars::get), relatedEvents[record.code],
                        owners[basis.code])
                }.sortedWith(compareByDescending<HistoryEntry> { it.basis.year }
                    .thenByDescending { it.basis.month }.thenByDescending { it.basis.day }
                    .thenBy { it.record.code }),
                subject != null && subject.definition?.isTemporalFieldIn(universeId) != false
            )
        }.sortedWith(compareBy<HistoryField> { it.subject == null || it.subject.aspect == TemporalAspect.FIELD }
            .thenBy { it.subject?.aspect }.thenBy { it.definition?.displayOrder ?: Int.MAX_VALUE })
        CharacterHistory(fields, workCalendar, novel?.standardYear, editableSubjects(universeId), availableCalendars)
    }

    suspend fun resolve(target: Target, time: Time): TemporalFieldResolver.Result = resolveHistory(target, time).result

    suspend fun resolveHistory(target: Target, time: Time): HistoryRead = db.withTransaction {
        readHistory(requireNotNull(readObservationSource(target, time, atWorkYear = false)))
    }

    suspend fun readWorkYear(target: Target): WorkYearRead? = db.withTransaction {
        val (_, owner) = readChangeScope(target.characterId) ?: return@withTransaction null
        val time = currentWorkYearTime(owner) ?: return@withTransaction null
        val source = readObservationSource(target, time, atWorkYear = true) ?: return@withTransaction null
        WorkYearRead(time, source.savedProfile, readHistory(source))
    }

    /** How many items of this character keep a profile value their author typed over the recorded one. */
    fun observeHeldProfiles(characterId: Long) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "character_field_values", "temporal_attribute_records",
        "temporal_bases", "temporal_order_links", "temporal_novel_calendars", "temporal_profile_links"
    ).map {
        db.withTransaction {
            val links = dao.profileLinksFor(listOf(characterId))
            readProfiles(links.map { it.target() }, links).count { it.held }
        }
    }.distinctUntilChanged()

    /** How many of these characters keep this field's profile value over the recorded one. */
    suspend fun countHeldProfiles(characterIds: List<Long>, fieldId: Long): Int = db.withTransaction {
        val links = SqlInChunks.flat(characterIds, query = dao::profileLinksFor).filter { it.fieldDefinitionId == fieldId }
        readProfiles(links.map { it.target() }, links).count { it.held }
    }

    suspend fun readProfile(target: Target): ProfileReading? = db.withTransaction {
        readProfiles(listOf(target), dao.profileLinksFor(listOf(target.characterId))).singleOrNull()
    }

    /** Every item of this character that has records, beside its profile value. */
    suspend fun readProfiles(characterIds: List<Long>): List<ProfileReading> = db.withTransaction {
        val records = SqlInChunks.flat(characterIds.distinct(), query = dao::recordsForCharacters).filterNot { it.withdrawn }
            .filterNot { it.aspect == TemporalAspect.FIELD && it.fieldDefinitionId == null }
        readProfiles(records.map { it.target() }.distinct(), SqlInChunks.flat(characterIds.distinct(), query = dao::profileLinksFor))
    }

    /**
     * Every record of one character, read once: a slider then asks for any year without the database.
     * Null when the character no longer exists.
     */
    suspend fun recordedCharacter(characterId: Long): RecordedCharacter? = db.withTransaction {
        val (character, owner) = readChangeScope(characterId) ?: return@withTransaction null
        val records = dao.characterRecords(characterId).filterNot { it.withdrawn }
        if (records.isEmpty()) return@withTransaction RecordedCharacter(null, null, emptyMap())
        val fields = SqlInChunks.flat(records.mapNotNull { it.fieldDefinitionId }.distinct(), query = db.fieldDefinitionDao()::getFieldsByIds)
            .filter { it.isTemporalFieldIn(owner.universeId) }.associateBy { it.id }
        val items = records.groupBy { record ->
            when (record.aspect) {
                TemporalAspect.FIELD -> fields[record.fieldDefinitionId]?.let(TemporalSubject::of)
                TemporalAspect.NAME -> TemporalSubject.NAME
                TemporalAspect.IMAGE -> TemporalSubject.IMAGE
            }
        }.mapNotNull { (subject, facts) -> subject?.let { it to facts } }.toMap()
        RecordedCharacter(
            Graph(dao.allBases().associateBy { it.code }, dao.allOrderLinks().filterNotTo(linkedSetOf()) { it.withdrawn }),
            character.novelId?.let { dao.novelCalendar(it) }?.calendarCode, items
        )
    }

    fun observeRecordedCharacter(characterId: Long) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "temporal_attribute_records", "temporal_bases",
        "temporal_calendars", "temporal_order_links", "temporal_novel_calendars"
    ).map { recordedCharacter(characterId) }

    /** Answers in the calendar of the character's own novel. */
    class RecordedCharacter internal constructor(
        private val graph: Graph?, private val calendar: String?, private val items: Map<TemporalSubject, List<TemporalAttributeRecord>>
    ) {
        /** There are records, but the novel has no calendar in which a year could be asked. */
        val unread: Boolean = calendar == null && items.isNotEmpty()

        val years: List<Int> = if (calendar == null) emptyList() else items.values.flatten()
            .mapNotNull { record -> graph?.bases?.get(record.basisCode)?.takeIf { it.calendarCode == calendar }?.year }

        fun at(year: Int): Map<TemporalSubject, TemporalFieldResolver.Result> {
            if (calendar == null || graph == null) return emptyMap()
            return items.mapValues { (subject, records) -> graph.resolve(Boundary.PeriodEnd(calendar, Date(year)), records, subject.valueKey()) }
        }
    }

    /** The recorded names of every character, read once: a slider then asks for any year without the database. */
    suspend fun recordedNames(): RecordedNames = db.withTransaction {
        val records = dao.activeNameRecords().groupBy { checkNotNull(it.characterId) }
        val calendars = dao.allNovelCalendars().associate { it.novelId to it.calendarCode }
        val characters = SqlInChunks.flat(records.keys, query = db.characterDao()::getCharactersByIds)
        val graph = Graph(dao.allBases().associateBy { it.code }, dao.allOrderLinks().filterNotTo(linkedSetOf()) { it.withdrawn })
        RecordedNames(graph, characters.associate { it.id to (calendars[it.novelId] to records.getValue(it.id)) })
    }

    /** Answers in each character's own novel calendar. A character whose novel has none stays undecided. */
    class RecordedNames internal constructor(
        private val graph: Graph, private val items: Map<Long, Pair<String?, List<TemporalAttributeRecord>>>
    ) {
        val years: List<Int> = items.values.flatMap { (calendar, records) ->
            records.mapNotNull { record -> graph.bases[record.basisCode]?.takeIf { it.calendarCode == calendar }?.year }
        }

        fun calendars(characterIds: Collection<Long>): Set<String> = characterIds.mapNotNullTo(hashSetOf()) { items[it]?.first }

        /** The main name, as a profile holds it, of each character with a recorded one; null where the records leave this year undecided. */
        fun at(year: Int): Map<Long, String?> = items.mapValues { (_, item) ->
            val (calendar, records) = item
            val result = calendar?.let { graph.resolve(Boundary.PeriodEnd(it, Date(year)), records, TemporalSubject.NAME.valueKey()) }
            (((result as? TemporalFieldResolver.Result.Determined)?.value as? Value.Text)?.raw)?.let(TemporalName::parse)?.forProfile()?.name
        }
    }

    /** Also answers a held value: the reviewed record replaces what the author had typed. */
    suspend fun followRecords(reviewed: ProfileReading) = db.withTransaction {
        val live = readProfile(reviewed.target)
        if (live != reviewed) throw ConcurrentEdit(reviewed.subject.id)
        placeOnProfile(live, requireNotNull(live.recorded))
    }

    suspend fun stopFollowing(target: Target, subject: TemporalSubject) = dao.removeProfileLink(target.characterId, subject.id)

    /**
     * Brings every following item up to date and returns the characters whose profile changed. A value the author
     * typed stays, and so does the last value while the records leave the standard year undecided.
     */
    suspend fun reflectProfiles(): Set<Long> = db.withTransaction {
        val links = dao.profileLinks()
        val readings = readProfiles(links.map { it.target() }, links)
        readings.filter { it.recorded != null && !it.held && (!it.matches || it.applied != it.recorded) }
            .filter { placeOnProfile(it, checkNotNull(it.recorded)) }.mapTo(linkedSetOf()) { it.target.characterId }
    }

    /** What the profiles that follow one field would say once its records and stored texts were changed this way. */
    internal suspend fun followingAfter(
        links: List<TemporalProfileLink>, revised: (TemporalAttributeRecord) -> TemporalAttributeRecord, text: (String) -> String
    ): List<ProfileReading> = db.withTransaction {
        readProfiles(links.map { it.target() }, links.map { it.copy(applied = text(it.applied)) }, revised, text)
    }

    private suspend fun readProfiles(
        targets: List<Target>, links: List<TemporalProfileLink>,
        revised: (TemporalAttributeRecord) -> TemporalAttributeRecord = { it }, profileText: (String) -> String = { it }
    ): List<ProfileReading> {
        if (targets.isEmpty()) return emptyList()
        val ids = targets.map { it.characterId }.distinct()
        val characters = SqlInChunks.flat(ids, query = db.characterDao()::getCharactersByIds).associateBy { it.id }
        val novels = characters.values.mapNotNull { it.novelId }.distinct()
            .mapNotNull { db.novelDao().getNovelById(it) }.associateBy { it.id }
        val years = novels.values.mapNotNull { novel ->
            val calendar = dao.novelCalendar(novel.id)?.calendarCode ?: return@mapNotNull null
            novel.standardYear?.let { novel.id to Boundary.PeriodEnd(calendar, Date(it)) }
        }.toMap()
        val fields = SqlInChunks.flat(targets.filter { it.aspect == TemporalAspect.FIELD }.map { it.fieldId }.distinct(),
            query = db.fieldDefinitionDao()::getFieldsByIds).associateBy { it.id }
        val values = SqlInChunks.flat(ids, query = db.characterFieldValueDao()::getValuesForCharacters)
            .associate { (it.characterId to it.fieldDefinitionId) to it.value }
        val records = SqlInChunks.flat(ids, query = dao::recordsForCharacters).map(revised).filterNot { it.withdrawn }.groupBy { it.target() }
        val applied = links.associate { (it.characterId to it.subject) to it.applied }
        val roots = targets.flatMapTo(linkedSetOf()) { records[it].orEmpty().map { record -> record.basisCode } }
        for (year in years.values.distinct()) dao.periodEnd(year.calendar, year.date.periodKey())?.let { roots.add(it.code) }
        val graph = loadGraph(roots)
        return targets.mapNotNull { target ->
            val character = characters[target.characterId] ?: return@mapNotNull null
            val novel = character.novelId?.let(novels::get)
            val subject = when (target.aspect) {
                TemporalAspect.FIELD -> fields[target.fieldId]?.takeIf { it.isTemporalFieldIn(novel?.universeId) }?.let(TemporalSubject::of)
                TemporalAspect.NAME -> TemporalSubject.NAME
                TemporalAspect.IMAGE -> TemporalSubject.IMAGE
            } ?: return@mapNotNull null
            val profile = when (target.aspect) {
                TemporalAspect.FIELD -> profileText(values[character.id to target.fieldId].orEmpty())
                TemporalAspect.NAME -> TemporalName.of(character).encode()
                TemporalAspect.IMAGE -> character.representativeImagePath
            }
            val year = novel?.id?.let(years::get)
            val result = year?.let { graph.resolve(it, records[target].orEmpty(), subject.valueKey()) }
            val recorded = ((result as? TemporalFieldResolver.Result.Determined)?.value)?.let { subject.profileForm(it) }
            val placed = if (target.aspect != TemporalAspect.IMAGE || recorded.isNullOrEmpty()) recorded else
                CharacterRepresentativeImage.retain(recorded, CharacterRepresentativeImage.paths(character.imagePaths)).ifEmpty { null }
            val gap = when {
                year == null -> ProfileGap.NO_WORK_YEAR
                recorded == null -> ProfileGap.UNDETERMINED
                placed == null -> ProfileGap.IMAGE_MISSING
                else -> null
            }
            ProfileReading(target, subject, novel?.standardYear, profile, placed, gap, applied[character.id to subject.id],
                result.takeIf { placed == null })
        }
    }

    /** Returns whether the profile itself changed. */
    private suspend fun placeOnProfile(reading: ProfileReading, recorded: String): Boolean {
        val id = reading.target.characterId
        if (!reading.matches) when (reading.subject.aspect) {
            TemporalAspect.FIELD -> {
                val values = db.characterFieldValueDao()
                val current = values.getValue(id, reading.subject.fieldId)
                when {
                    recorded.isEmpty() -> values.deleteValue(id, reading.subject.fieldId)
                    current != null -> values.update(current.copy(value = recorded))
                    else -> values.insert(CharacterFieldValue(characterId = id, fieldDefinitionId = reading.subject.fieldId, value = recorded))
                }
            }
            TemporalAspect.NAME -> checkNotNull(TemporalName.parse(recorded)).let {
                db.characterDao().setName(id, it.name, it.lastName, it.firstName)
            }
            TemporalAspect.IMAGE -> db.characterDao().setRepresentativeImage(id, recorded)
        }
        dao.putProfileLink(TemporalProfileLink(id, reading.subject.id, reading.subject.aspect, reading.subject.definition?.id, recorded))
        return !reading.matches
    }

    private suspend fun readHistory(source: ObservationSource): HistoryRead {
        val time = source.point.time()
        val records = activeRecords(source.owner.characterId, source.subject)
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
        val result = graph.resolve(query, records, source.subject.valueKey())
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

    /** Emits null while either side no longer exists. */
    fun observeComparison(characterId: Long, left: Time, right: Time) = db.invalidationTracker.createFlow(
        "characters", "novels", "field_definitions", "temporal_attribute_records", "temporal_bases",
        "temporal_calendars", "temporal_order_links"
    ).map { compare(characterId, left, right) }

    suspend fun compare(characterId: Long, left: Time, right: Time): Comparison? = db.withTransaction {
        val (character, owner) = readChangeScope(characterId) ?: return@withTransaction null
        val calendars = dao.allCalendars()
        val calendarsByCode = calendars.associateBy { it.code }
        val records = dao.characterRecords(characterId).filterNot { it.withdrawn }
        val roots = records.mapTo(linkedSetOf()) { it.basisCode }
        for (time in listOf(left, right)) when (time) {
            is Time.Occurrence -> roots.add(time.code)
            is Time.PeriodEnd -> {
                if (time.calendar !in calendarsByCode) return@withTransaction null
                dao.periodEnd(time.calendar, time.date.periodKey())?.let { roots.add(it.code) }
            }
            is Time.NewOccurrence -> return@withTransaction null
        }
        val graph = loadGraph(roots)
        fun point(time: Time): ComparedPoint? {
            val basis = (time as? Time.Occurrence)?.let { graph.bases[it.code] ?: return null }
            if (basis != null && basis.kind != TemporalBasisKind.OCCURRENCE) return null
            return ComparedPoint(time, basis, calendarsByCode[basis?.calendarCode ?: (time as? Time.PeriodEnd)?.calendar])
        }
        fun ComparedPoint.boundary(): Boundary = when (time) {
            is Time.Occurrence -> checkNotNull(basis).boundary(time.phase)
            is Time.PeriodEnd -> Boundary.PeriodEnd(time.calendar, time.date)
            is Time.NewOccurrence -> error("A comparison reads existing boundaries only")
        }
        val from = point(left) ?: return@withTransaction null
        val to = point(right) ?: return@withTransaction null
        fun compare(subject: TemporalSubject): ComparedSubject {
            val facts = records.filter { it.aspect == subject.aspect && it.fieldDefinitionId == subject.definition?.id }
            val key = subject.valueKey()
            val before = graph.resolve(from.boundary(), facts, key)
            val after = graph.resolve(to.boundary(), facts, key)
            return ComparedSubject(subject, before, after, before.outcome(key) != after.outcome(key))
        }
        val recordedFields = SqlInChunks.flat(records.mapNotNull { it.fieldDefinitionId }.distinct(),
            query = db.fieldDefinitionDao()::getFieldsByIds)
            .filter { it.isTemporalFieldIn(owner.universeId) }.sortedBy { it.displayOrder }
        val points = records.mapTo(linkedSetOf()) { it.basisCode }.map(graph.bases::getValue)
            .sortedWith(compareBy<TemporalBasis> { it.year == null }.thenBy { it.year }.thenBy { it.month ?: 0 }
                .thenBy { it.day ?: 0 }.thenBy { it.code })
            .flatMap { basis ->
                val times = if (basis.kind == TemporalBasisKind.PERIOD_END) {
                    listOf(Time.PeriodEnd(checkNotNull(basis.calendarCode), checkNotNull(basis.date())))
                } else listOf(Time.Occurrence(basis.code, Phase.BEFORE), Time.Occurrence(basis.code, Phase.AFTER))
                times.map { ComparedPoint(it, basis, calendarsByCode[basis.calendarCode]) }
            }
        Comparison(character.displayName, from, to, compare(TemporalSubject.NAME), compare(TemporalSubject.IMAGE),
            recordedFields.map { compare(TemporalSubject.of(it)) }, points, calendars)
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
                portable, bindings.takeIf { it.isNotEmpty() }, snapshotEventReferences(references, eventIds),
                snapshotProfileLinks(SqlInChunks.flat(characterIds, query = dao::profileLinksFor), includedFields),
                snapshotEventBases(SqlInChunks.flat(graph.basisCodes, query = dao::eventBases), eventIds)),
            records.count { it.fieldDefinitionId != null && it.fieldDefinitionId !in includedFields }
        )
    }

    data class SnapshotTargets(
        val characters: Map<String, Long>,
        val fields: Map<TemporalBackupSnapshot.FieldReference, Long>,
        val novels: Map<String, Long>,
        val events: Map<String, Long> = emptyMap()
    )

    /** Whole-snapshot restore for an empty temporal store. An identical retry does not mutate it. See [TemporalRestore]. */
    internal suspend fun restoreBackup(snapshot: TemporalBackupSnapshot) = db.withTransaction {
        val incoming = snapshot.copy(
            calendars = snapshot.calendars.sortedBy { it.code },
            bases = snapshot.bases.sortedBy { it.code },
            order = snapshot.order.sortedBy { it.code },
            records = snapshot.records.sortedBy { it.fact.code },
            novelCalendars = snapshot.novelCalendars?.takeIf { it.isNotEmpty() }?.sortedBy { it.novelCode },
            eventReferences = snapshot.eventReferences?.takeIf { it.isNotEmpty() }?.sortedBy { it.recordCode },
            eventBases = snapshot.eventBases?.takeIf { it.isNotEmpty() }?.sortedBy { it.basisCode }
        )
        val current = readBackupSnapshot()
        val present = incoming.withoutImageLocations().sameHistory(current.withoutImageLocations())
        if (present && incoming.profileLinks.isNullOrEmpty()) return@withTransaction
        check(present || current.isEmpty)

        val targets = snapshotTargets(incoming)
        if (!present) writeTemporalSnapshot(incoming, targets)
        else {
            // The file's profile values arrive with it, so the values they last received do too.
            incoming.requireValid()
            writeProfileLinks(incoming, targets)
        }
    }

    /** Whether everything the snapshot refers to is here. A file of chosen categories may leave some of it out. */
    internal suspend fun canRestore(snapshot: TemporalBackupSnapshot): Boolean = db.withTransaction {
        val targets = snapshotTargets(snapshot)
        snapshot.records.all {
            (!it.hasCharacterReference || it.fact.characterCode in targets.characters) &&
                (it.fieldReference == null || it.fieldReference in targets.fields)
        } && snapshot.novelCalendars.orEmpty().all { it.novelCode in targets.novels } &&
            snapshot.eventReferences.orEmpty().all { !it.attached || it.eventCode in targets.events } &&
            snapshot.eventBases.orEmpty().all { !it.attached || it.eventCode in targets.events } &&
            snapshot.profileLinks.orEmpty().all {
                it.characterCode in targets.characters && (it.fieldReference == null || it.fieldReference in targets.fields)
            }
    }

    internal suspend fun snapshotTargets(incoming: TemporalBackupSnapshot): SnapshotTargets {
        val characters = SqlInChunks.flat(
            (incoming.records.filter { it.hasCharacterReference }.map { it.fact.characterCode } +
                incoming.profileLinks.orEmpty().map { it.characterCode }).distinct(),
            query = db.characterDao()::getCharactersByCodes
        ).associate { it.code to it.id }
        val universes = db.universeDao().getAllUniversesList().associate { it.id to it.code }
        val fields = db.fieldDefinitionDao().getAllFieldsList().groupBy { it.reference(universes) }
            .mapNotNull { (reference, matches) -> matches.singleOrNull()?.let { reference to it.id } }.toMap()
        val novels = SqlInChunks.flat(incoming.novelCalendars.orEmpty().map { it.novelCode }.distinct(),
            query = db.novelDao()::getNovelsByCodes).associate { it.code to it.id }
        val eventCodes = incoming.eventReferences.orEmpty().filter { it.attached }.map { it.eventCode } +
            incoming.eventBases.orEmpty().filter { it.attached }.map { it.eventCode }
        val events = SqlInChunks.flat(eventCodes.distinct(),
            query = db.timelineDao()::getEventsByCodes).associate { requireNotNull(it.code) to it.id }
        return SnapshotTargets(characters, fields, novels, events)
    }

    internal suspend fun restoreWorldSnapshot(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets) =
        db.withTransaction { writeTemporalSnapshot(snapshot, targets) }

    private suspend fun writeTemporalSnapshot(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets) {
        snapshot.requireValid()
        writeTimes(snapshot, targets, replacing = false)
        writeFacts(snapshot, targets, replacing = false)
    }

    /** Calendars and occurrences. Only a merging restore may write over rows that are already there. */
    internal suspend fun writeTimes(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets, replacing: Boolean) {
        for (calendar in snapshot.calendars) if (replacing) dao.putCalendar(calendar) else dao.insertCalendar(calendar)
        val bindings = snapshot.novelCalendars.orEmpty()
        for (binding in bindings) {
            val novelId = requireNotNull(targets.novels[binding.novelCode])
            dao.putNovelCalendar(TemporalNovelCalendar(novelId, binding.calendarCode, binding.revision))
        }
        for (basis in snapshot.bases) if (replacing) dao.putBasis(basis) else dao.insertBasis(basis)
    }

    /** What stands on those times: stated orders, records and their links. */
    internal suspend fun writeFacts(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets, replacing: Boolean) {
        val bases = snapshot.bases.associateBy { it.code }
        for (link in snapshot.order) if (replacing) dao.putOrder(link) else dao.insertOrder(link)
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
            val stored = record.copy(characterId = characterId, fieldDefinitionId = fieldId)
            if (replacing) dao.putRecord(stored) else dao.insertRecord(stored)
        }
        for (reference in snapshot.eventReferences.orEmpty()) {
            val eventId = if (reference.attached) requireNotNull(targets.events[reference.eventCode]) else null
            if (eventId == null && dao.eventReference(reference.recordCode) != null) continue
            dao.putEventReference(TemporalEventReference(reference.recordCode, eventId, reference.eventCode))
        }
        for (owned in snapshot.eventBases.orEmpty()) {
            val eventId = if (owned.attached) requireNotNull(targets.events[owned.eventCode]) else null
            if (eventId == null && dao.eventBasis(owned.basisCode) != null) continue
            dao.putEventBasis(TemporalEventBasis(owned.basisCode, eventId, owned.eventCode))
        }
        writeProfileLinks(snapshot, targets)
    }

    private suspend fun writeProfileLinks(snapshot: TemporalBackupSnapshot, targets: SnapshotTargets) {
        for (link in snapshot.profileLinks.orEmpty()) {
            val fieldId = link.fieldReference?.let { requireNotNull(targets.fields[it]) }
            dao.putProfileLink(TemporalProfileLink(requireNotNull(targets.characters[link.characterCode]),
                fieldId?.toString() ?: link.aspect.name.lowercase(), link.aspect, fieldId, link.applied))
        }
    }

    private suspend fun readBackupSnapshot(): TemporalBackupSnapshot {
        val records = dao.allRecords()
        val fieldIds = records.mapNotNull { it.fieldDefinitionId }.distinct()
        val fields = SqlInChunks.flat(fieldIds, query = db.fieldDefinitionDao()::getFieldsByIds).associateBy { it.id }
        val universes = if (fields.values.any { it.universeId != null }) {
            db.universeDao().getAllUniversesList().associate { it.id to it.code }
        } else emptyMap()
        val references = fields.mapValues { it.value.reference(universes) }
        return TemporalBackupSnapshot(
            dao.allCalendars(), dao.allBases(), dao.allOrderLinks(),
            records.map { record -> record.toSnapshotRecord(record.fieldDefinitionId?.let(references::getValue)) },
            dao.novelCalendarReferences().takeIf { it.isNotEmpty() }, snapshotEventReferences(dao.allEventReferences()),
            snapshotProfileLinks(dao.profileLinks(), references), snapshotEventBases(dao.allEventBases())
        )
    }

    /** A link always stands beside a record of the same item, so it uses that record's field reference. */
    private suspend fun snapshotProfileLinks(
        links: List<TemporalProfileLink>, fields: Map<Long, TemporalBackupSnapshot.FieldReference>
    ): List<TemporalBackupSnapshot.ProfileLink>? {
        val portable = links.filter { it.fieldDefinitionId == null || it.fieldDefinitionId in fields }
        if (portable.isEmpty()) return null
        val codes = SqlInChunks.flat(portable.map { it.characterId }.distinct(), query = db.characterDao()::getCharactersByIds)
            .associate { it.id to it.code }
        return portable.map { link ->
            TemporalBackupSnapshot.ProfileLink(codes.getValue(link.characterId), link.aspect,
                link.fieldDefinitionId?.let(fields::getValue), link.applied)
        }.sortedWith(compareBy({ it.characterCode }, { it.aspect }, { it.fieldReference?.universeCode }, { it.fieldReference?.key }))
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

    private suspend fun snapshotEventBases(
        owned: List<TemporalEventBasis>, eventScope: Set<Long>? = null
    ): List<TemporalBackupSnapshot.EventBasis>? {
        if (owned.isEmpty()) return null
        val events = SqlInChunks.flat(owned.mapNotNull { it.eventId }, query = db.timelineDao()::getEventsByIds).associateBy { it.id }
        return owned.sortedBy { it.basisCode }.map { link ->
            val event = events[link.eventId]
            TemporalBackupSnapshot.EventBasis(link.basisCode, event?.code?.takeIf { it.isNotBlank() } ?: link.eventCode,
                event != null && (eventScope == null || event.id in eventScope))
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

    private suspend fun requireTarget(target: Target): Pair<Character, TemporalSubject> {
        val character = requireNotNull(db.characterDao().getCharacterById(target.characterId))
        val universeId = character.novelId?.let { db.novelDao().getNovelById(it)?.universeId }
        return character to requireNotNull(readSubject(target.aspect, target.fieldId, universeId))
    }

    private fun TemporalAttributeRecord.target() = Target(requireNotNull(characterId),
        if (aspect == TemporalAspect.FIELD) requireNotNull(fieldDefinitionId) else 0L, aspect)

    private suspend fun requireRevision(code: String, expectedRevision: Long): TemporalAttributeRecord {
        val current = dao.record(code)
        if (current?.revision != expectedRevision) throw ConcurrentEdit(code)
        return current
    }

    private suspend fun requireReviewedConflict(
        record: TemporalAttributeRecord,
        target: Target,
        subject: TemporalSubject,
        reviewed: ConflictReview?
    ) {
        val conflicts = conflictingRecords(record, activeRecords(target.characterId, subject), subject.valueKey()).associate { it.code to it.revision }
        if (conflicts.isEmpty() && reviewed == null) return
        val basisRevision = checkNotNull(dao.basis(record.basisCode)).revision
        val expected = ConflictReview(record, conflicts, subject, basisRevision)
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
            if (current == null) writer.insert(basis) else require(current == basis)
            basis to time.phase
        }
        is Time.PeriodEnd -> {
            requireCalendar(time.calendar)
            val key = time.date.periodKey()
            val basis = dao.periodEnd(time.calendar, key) ?: TemporalBasis(
                UUID.randomUUID().toString(), time.calendar, TemporalBasisKind.PERIOD_END,
                time.date.year, time.date.month, time.date.day, key
            ).also { writer.insert(it) }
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

    internal class Graph(val bases: Map<String, TemporalBasis>, val links: Set<TemporalOrderLink>) {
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

internal fun TemporalBasis.date(): Date? = year?.let { Date(it, month, day) }

internal fun TemporalBasis.withDate(date: Date?) = copy(year = date?.year, month = date?.month, day = date?.day)

private fun TemporalBasis.boundary(phase: Phase): Boundary = when (kind) {
    TemporalBasisKind.OCCURRENCE -> Boundary.Around(code, phase)
    TemporalBasisKind.PERIOD_END -> Boundary.PeriodEnd(requireNotNull(calendarCode), requireNotNull(date()))
}

private fun TemporalAttributeRecord.value(): Value = when (valueKind) {
    TemporalValueKind.TEXT -> Value.Text(requireNotNull(rawText))
    TemporalValueKind.UNKNOWN -> Value.Unknown
    TemporalValueKind.CLEAR -> Value.Clear
}

/** What a reader can conclude at a boundary, without the evidence that led there. */
private fun TemporalFieldResolver.Result.outcome(key: (Value) -> Any): Any = when (this) {
    is TemporalFieldResolver.Result.Determined -> key(value)
    is TemporalFieldResolver.Result.OrderUnknown -> "order" to alternatives.mapTo(hashSetOf()) { key(it.value) }
    is TemporalFieldResolver.Result.Conflict ->
        "conflict" to (claims.values.flatten() + possibleValues).mapTo(hashSetOf()) { key(it.value) }
    is TemporalFieldResolver.Result.Unsupported -> reason
}

/** The readable words of a record. An image's file path is not something an author searches for. */
private fun TemporalAttributeRecord.searchableValue(): List<String> = when (aspect) {
    TemporalAspect.FIELD -> listOfNotNull(rawText)
    TemporalAspect.NAME -> rawText?.let(TemporalName::parse)?.let { it.parts + it.displayName }.orEmpty()
    TemporalAspect.IMAGE -> emptyList()
}

private fun TemporalProfileLink.target() = TemporalRecordRepository.Target(characterId, fieldDefinitionId ?: 0L, aspect)

/** The text a profile can hold for a determined value. An unknown value or an absent record has no such form. */
private fun TemporalSubject.profileForm(value: Value): String? = when (value) {
    is Value.Text -> if (aspect == TemporalAspect.NAME) TemporalName.parse(value.raw)?.forProfile()?.encode() else value.raw
    Value.Clear -> if (aspect == TemporalAspect.NAME) null else ""
    Value.Unknown, Value.NoRecord -> null
}

private fun Value.kind(): TemporalValueKind = when (this) {
    is Value.Text -> TemporalValueKind.TEXT
    Value.Unknown -> TemporalValueKind.UNKNOWN
    Value.Clear -> TemporalValueKind.CLEAR
    Value.NoRecord -> error("No record is a query result")
}
