package com.novelcharacter.app.data.database

import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.TimelineEventNovelCrossRef
import com.novelcharacter.app.data.model.TrashSnapshot
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BackupConflict
import com.novelcharacter.app.data.repository.TemporalRecordRepository.BoundaryReference
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeDraft
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConcurrentEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConflictReview
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.InvalidOrder
import com.novelcharacter.app.data.repository.TemporalRecordRepository.OrderEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalRecordRepository.TimelineFilter
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TemporalValueComparison
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TemporalRecordRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repo: TemporalRecordRepository
    private lateinit var target: Target
    private val field = FieldDefinition(universeId = null, key = "form", name = "Form", type = "TEXT")

    @Before fun setUp() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = TemporalRecordRepository(db)
        target = Target(
            db.characterDao().insert(Character(name = "Flame", code = "flame")),
            db.fieldDefinitionDao().insert(field)
        )
        repo.registerCalendar(TemporalCalendar("local", "Calendar"))
        repo.registerCalendar(TemporalCalendar("other", "Calendar"))
    }

    @After fun close() = db.close()

    @Test fun workCalendarReviewRejectsConcurrentFactsAndPreservesOriginalDates() = runBlocking {
        val novelId = db.novelDao().insert(Novel(title = "Flame", code = "work", standardYear = 0))
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = novelId))
        assertNull(repo.novelCalendar(novelId))

        val local = CalendarSelection.Existing("local")
        val other = CalendarSelection.Existing("other")
        assertEquals(0L, repo.applyNovelCalendar(repo.planNovelCalendar(novelId, local))?.revision)
        val date = Time.PeriodEnd("local", Date(0, 2, 4))
        val content = Content(date, Value.Text("  Flame  "))
        repo.create("historical", target, Kind.OBSERVATION, content)
        repo.create("undated", target, Kind.CHANGE,
            Content(Time.NewOccurrence("undated-basis", "local", null), Value.Text("Ignis")))
        assertEquals(1, repo.planNovelCalendar(novelId, local).incomparableRecords)
        val stale = repo.planNovelCalendar(novelId, other)
        assertEquals(2, stale.incomparableRecords)
        repo.correct("historical", 0, content.copy(note = "corrected"))
        failure<ConcurrentEdit> { repo.applyNovelCalendar(stale) }
        assertEquals("local", repo.novelCalendar(novelId)?.code)

        assertEquals(1L, repo.applyNovelCalendar(repo.planNovelCalendar(novelId, other))?.revision)
        assertEquals("other", repo.novelCalendar(novelId)?.code)
        val history = repo.observeHistory(target.characterId).first()
        assertEquals("other", history.workCalendar?.code)
        val dated = history.fields.single().entries.single { it.record.code == "historical" }
        assertEquals("local", dated.basis.calendarCode)
        assertEquals(0, dated.basis.year)
        assertEquals(2, dated.basis.month)
        assertEquals(4, dated.basis.day)
        assertEquals("  Flame  ", dated.record.rawText)

        val unlink = repo.planNovelCalendar(novelId, CalendarSelection.Unbound)
        assertEquals(2L, repo.applyNovelCalendar(unlink)?.revision)
        assertNull(repo.novelCalendar(novelId))
        assertEquals(3L, repo.applyNovelCalendar(repo.planNovelCalendar(novelId, local))?.revision)
        assertEquals(0, db.novelDao().getNovelById(novelId)?.standardYear)
    }

    @Test fun restoringNovelReattachesItsCalendarThroughTheNovelTrashPath() = runBlocking {
        val novelId = db.novelDao().insert(Novel(title = "Fire", code = "fire-work"))
        val calendar = TemporalCalendar("ignis-calendar", "Ignis")
        repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Create(calendar)))
        NovelRepository(db, db.novelDao()).deleteNovel(checkNotNull(db.novelDao().getNovelById(novelId)))
        assertNull(repo.novelCalendar(novelId))
        db.novelDao().insert(Novel(id = novelId, title = "Different novel", code = "different-work"))
        val operation = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
        val trash = TrashRepository(db)
        assertEquals(0, trash.previewOperation(operation).single().losses.temporalCalendarLinks)
        assertTrue(trash.restoreOperation(operation).failed.isEmpty())
        val restored = checkNotNull(db.novelDao().getNovelByCode("fire-work"))
        assertNotEquals(novelId, restored.id)
        assertEquals(calendar, repo.novelCalendar(restored.id))
        assertNull(repo.novelCalendar(novelId))
    }

    @Test fun authoredChangeSavesOnlyTheSuppliedBeforeValuesAndCanBeRetried() = runBlocking {
        val first = checkNotNull(db.fieldDefinitionDao().getFieldById(target.fieldId))
        val extraId = db.fieldDefinitionDao().insert(field.copy(key = "title", name = "Title"))
        val extra = checkNotNull(db.fieldDefinitionDao().getFieldById(extraId))
        val scope = checkNotNull(repo.changeContext(target.characterId)).scope
        val operation = UUID.randomUUID()
        val draft = ChangeDraft(operation, scope, "local", false, null, listOf(
            ChangeField(first, after = Value.Text("Ignis"), before = Value.Text("Flame")),
            ChangeField(extra, after = Value.Clear)
        ))
        val plan = repo.planChange(draft)
        assertNull(db.temporalRecordDao().basis(operation.toString()))
        val firstPreview = plan.fields.first()
        assertEquals(Value.NoRecord, (firstPreview.previous as Result.Determined).value)
        assertEquals(Value.Text("Flame"), (firstPreview.before as Result.Determined).value)
        assertEquals(Value.Text("Ignis"), (firstPreview.after as Result.Determined).value)
        val saved = repo.createChange(plan)
        assertEquals(3, saved.size)
        assertEquals(setOf(operation.toString()), saved.mapTo(linkedSetOf()) { it.basisCode })
        assertEquals(saved, repo.createChange(plan))
        assertEquals(Value.Text("Flame"), (repo.resolve(target,
            Time.Occurrence(operation.toString(), Phase.BEFORE)) as Result.Determined).value)
        assertEquals(Value.Text("Ignis"), (repo.resolve(target,
            Time.Occurrence(operation.toString(), Phase.AFTER)) as Result.Determined).value)
        assertEquals(Value.NoRecord, (repo.resolve(Target(target.characterId, extraId),
            Time.Occurrence(operation.toString(), Phase.BEFORE)) as Result.Determined).value)
        failure<ConcurrentEdit> { repo.createChange(plan.copy(draft = draft.copy(fields = draft.fields.take(1)))) }

        val failed = UUID.randomUUID()
        failure<IllegalStateException> {
            repo.planChange(draft.copy(operationId = failed, fields = listOf(draft.fields.first(),
                ChangeField(extra, after = Value.NoRecord))))
        }
        assertNull(db.temporalRecordDao().basis(failed.toString()))
        assertEquals(3, db.temporalRecordDao().characterRecords(target.characterId).size)

        val collision = repo.planChange(draft.copy(operationId = failed))
        val colliding = "$failed:$extraId:after"
        val otherOwner = db.characterDao().insert(Character(name = "Different owner", code = "different-owner"))
        repo.create(colliding, Target(otherOwner, extraId), Kind.OBSERVATION,
            Content(Time.PeriodEnd("local", Date(0)), Value.Text("Untouched")))
        failure<SQLiteConstraintException> { repo.createChange(collision) }
        assertNull(db.temporalRecordDao().basis(failed.toString()))
        assertEquals(3, db.temporalRecordDao().characterRecords(target.characterId).size)
        assertEquals(otherOwner, db.temporalRecordDao().record(colliding)?.characterId)
    }

    @Test fun changeReviewKeepsAuthoredCoordinatesAndRejectsUpdatedEvidence() = runBlocking {
        val novelId = db.novelDao().insert(Novel(title = "Work", code = "work"))
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = novelId))
        val local = CalendarSelection.Existing("local")
        val other = CalendarSelection.Existing("other")
        repo.applyNovelCalendar(repo.planNovelCalendar(novelId, local))
        val context = checkNotNull(repo.changeContext(target.characterId))
        assertEquals("local", context.workCalendar?.code)
        assertEquals(listOf("name", "image", target.fieldId.toString()), context.subjects.map { it.id })
        val field = context.subjects.single { it.definition != null }
        val draft = ChangeDraft(UUID.randomUUID(), context.scope, "local", true, Date(3), listOf(
            ChangeField(field, after = Value.Text("Ignis"))
        ))
        val first = repo.planChange(draft)
        assertEquals(Value.NoRecord, (first.fields.single().previous as Result.Determined).value)
        val old = Content(Time.PeriodEnd("local", Date(2)), Value.Text("Flame"))
        repo.create("older", target, Kind.CHANGE, old)
        failure<ConcurrentEdit> { repo.createChange(first) }
        val refreshed = repo.planChange(draft)
        assertEquals(Value.Text("Flame"), (refreshed.fields.single().previous as Result.Determined).value)
        repo.applyNovelCalendar(repo.planNovelCalendar(novelId, other))
        failure<ConcurrentEdit> { repo.createChange(refreshed) }
        assertNull(db.temporalRecordDao().basis(draft.operationId.toString()))

        val sameCoordinates = repo.planChange(draft.copy(usesWorkCalendar = false))
        repo.createChange(sameCoordinates)
        val basis = checkNotNull(db.temporalRecordDao().basis(draft.operationId.toString()))
        assertEquals("local", basis.calendarCode)
        assertEquals(3, basis.year)
        assertEquals("other", repo.novelCalendar(novelId)?.code)
    }

    @Test fun anExplicitConfirmationCreatesOneIndependentStatementPerOperation() = runBlocking {
        val time = Time.PeriodEnd("local", Date(2))
        val targetValue = Value.Text("  Flame  ")
        val read = repo.resolveHistory(target, time)
        val plan = repo.planObservation(UUID.randomUUID(), read.observation, targetValue, "first sighting")
        assertNull(db.temporalRecordDao().basis(plan.basis.code))
        assertEquals(Value.NoRecord, (plan.values.before as Result.Determined).value)
        assertEquals(targetValue, (plan.values.after as Result.Determined).value)
        val saved = repo.createObservation(plan)
        assertEquals(saved, repo.createObservation(plan))
        assertEquals(Kind.OBSERVATION, saved.kind)
        assertEquals("  Flame  ", saved.rawText)

        val second = repo.createObservation(repo.planObservation(UUID.randomUUID(), read.observation, targetValue))
        assertNotEquals(saved.code, second.code)
        assertEquals(saved.basisCode, second.basisCode)
        val result = repo.resolve(target, time) as Result.Determined
        assertEquals(setOf(saved.code, second.code), result.records)
        assertEquals(Value.NoRecord, (repo.resolve(target, Time.PeriodEnd("local", Date(1))) as Result.Determined).value)
    }

    @Test fun observationReviewRejectsStaleClaimsButRetainsExplicitPeriodCoordinates() = runBlocking {
        val novelId = db.novelDao().insert(Novel(title = "Flame", code = "observation-work", standardYear = 0))
        db.characterDao().update(checkNotNull(db.characterDao().getCharacterById(target.characterId)).copy(novelId = novelId))
        repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Existing("local")))
        val profile = CharacterFieldValue(characterId = target.characterId, fieldDefinitionId = target.fieldId, value = "Flame")
        val profileId = db.characterFieldValueDao().insert(profile)
        val workYear = checkNotNull(repo.readWorkYear(target))
        val observation = repo.planObservation(UUID.randomUUID(), workYear.history.observation, Value.Text("Flame"))
        db.characterFieldValueDao().update(profile.copy(id = profileId, value = "Ember"))
        failure<ConcurrentEdit> { repo.createObservation(observation) }
        assertNull(db.temporalRecordDao().basis(observation.basis.code))
        val freshWork = checkNotNull(repo.readWorkYear(target))
        val fixed = repo.resolveHistory(target, freshWork.time).observation
        val current = repo.planObservation(UUID.randomUUID(), freshWork.history.observation, Value.Text("Ember"))
        val novel = checkNotNull(db.novelDao().getNovelById(novelId))
        db.novelDao().update(novel.copy(standardYear = 1))
        failure<ConcurrentEdit> { repo.createObservation(current) }
        repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Existing("other")))

        val first = repo.createObservation(repo.planObservation(UUID.randomUUID(), fixed, Value.Text("Ignis")))
        val competing = repo.planObservation(UUID.randomUUID(), fixed, Value.Unknown)
        assertEquals(setOf(first), competing.conflictingRecords)
        failure<IllegalArgumentException> { repo.createObservation(competing) }
        repo.correct(first.code, 0, Content(workYear.time, Value.Text("Ignis"), "source revised"))
        failure<ConcurrentEdit> { repo.createObservation(competing, keepConflict = true) }
        val refreshed = repo.planObservation(competing.operationId, fixed, Value.Unknown)
        val saved = repo.createObservation(refreshed, keepConflict = true)
        assertEquals(first.basisCode, saved.basisCode)
        assertEquals("local", db.temporalRecordDao().basis(saved.basisCode)?.calendarCode)
        assertEquals(0, db.temporalRecordDao().basis(saved.basisCode)?.year)
        assertTrue(repo.resolve(target, workYear.time) is Result.Conflict)
        assertEquals("Ember", db.characterFieldValueDao().getValue(target.characterId, target.fieldId)?.value)
    }

    @Test fun anOccurrenceConfirmationRetainsItsPhaseAndRejectsAMovedOccurrence() = runBlocking {
        val basis = Time.NewOccurrence("flame-turns", "local", Date(3), Phase.AFTER)
        repo.create("after", target, Kind.CHANGE, Content(basis, Value.Text("Ignis")))
        val before = Time.Occurrence(basis.code, Phase.BEFORE)
        val source = repo.resolveHistory(target, before).observation
        val stale = repo.planObservation(UUID.randomUUID(), source, Value.Text("Flame"))
        repo.correctBasisDate(repo.planBasisDate(basis.code, Date(4)))
        failure<ConcurrentEdit> { repo.createObservation(stale) }
        val current = repo.resolveHistory(target, before).observation
        val saved = repo.createObservation(repo.planObservation(stale.operationId, current, Value.Text("Flame")))
        assertEquals(Phase.BEFORE, saved.phase)
        assertEquals(basis.code, saved.basisCode)
        assertEquals(Value.Text("Flame"), (repo.resolve(target, before) as Result.Determined).value)
        assertEquals(Value.Text("Ignis"), (repo.resolve(target, Time.Occurrence(basis.code, Phase.AFTER)) as Result.Determined).value)
    }

    @Test fun aPeriodConfirmationCanMoveWithoutMovingTheOtherClaimsOrOldOrder() = runBlocking {
        val earlier = Time.PeriodEnd("local", Date(0))
        val from = Time.PeriodEnd("local", Date(1))
        val to = Time.PeriodEnd("local", Date(3))
        val subject = repo.create("date-original", target, Kind.OBSERVATION, Content(from, Value.Text("Flame")))
        val extra = Target(target.characterId, db.fieldDefinitionDao().insert(field.copy(key = "rank", name = "Rank")))
        val sibling = repo.create("date-sibling", extra, Kind.OBSERVATION, Content(from, Value.Text("Mage")))
        val link = repo.createOrder("date-order", earlier, from)
        val competitor = repo.create("date-competing", target, Kind.CHANGE, Content(to, Value.Text("Ignis")))
        val source = repo.recordEditSource(target.characterId, subject.code, subject.revision, 0)
        val edit = RecordEdit.CorrectPeriodDate(to.date)
        val plan = repo.planRecordEdit(source, edit)

        assertEquals(competitor.basisCode, plan.destination?.basis?.code)
        assertEquals(Value.NoRecord, (plan.boundaryValues.after as Result.Determined).value)
        assertTrue(plan.destination?.values?.after is Result.Conflict)
        assertEquals(setOf(competitor), plan.conflictingRecords)
        failure<IllegalArgumentException> { repo.applyRecordEdit(plan) }
        repo.correct(competitor.code, 0, Content(to, Value.Text("Ignis"), "review again"))
        failure<ConcurrentEdit> { repo.applyRecordEdit(plan, keepConflict = true) }

        val refreshed = repo.planRecordEdit(source, edit)
        val moved = repo.applyRecordEdit(refreshed, keepConflict = true)
        assertEquals(subject.copy(basisCode = competitor.basisCode, revision = 1), moved)
        assertEquals(moved, repo.applyRecordEdit(refreshed, keepConflict = true))
        assertEquals(sibling, db.temporalRecordDao().record(sibling.code))
        assertEquals(link, db.temporalRecordDao().orderLink(link.code))
        assertEquals(1, db.temporalRecordDao().basis(subject.basisCode)?.year)
        assertTrue(repo.resolve(target, to) is Result.Conflict)
    }

    @Test fun recordReviewChangesOnlyTheSelectedFactAndRecalculatesEarlierEvidence() = runBlocking {
        val novel = db.novelDao().insert(Novel(title = "Fire", code = "fire-edit", standardYear = 9))
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = novel))
        repo.applyNovelCalendar(repo.planNovelCalendar(novel, CalendarSelection.Existing("local")))
        val extra = Target(target.characterId, db.fieldDefinitionDao().insert(field.copy(key = "rank", name = "Rank")))
        val before = repo.create("before", target, Kind.OBSERVATION,
            Content(Time.NewOccurrence("shared-edit", "local", Date(8), Phase.BEFORE), Value.Text("Flame")))
        val after = repo.create("after", target, Kind.CHANGE,
            Content(Time.Occurrence("shared-edit", Phase.AFTER), Value.Text("Ignis"), "old"))
        val rank = repo.create("rank", extra, Kind.CHANGE,
            Content(Time.Occurrence("shared-edit", Phase.AFTER), Value.Text("Mage")))
        val source = repo.recordEditSource(target.characterId, after.code, after.revision, 0)
        val edit = RecordEdit.CorrectValue(Value.Text("  Ember  "), "corrected")
        val stale = repo.planRecordEdit(source, edit)
        assertEquals(Value.Text("Ignis"), (stale.workYearValues?.before as Result.Determined).value)
        assertEquals(Value.Text("  Ember  "), (stale.workYearValues?.after as Result.Determined).value)
        repo.correct(before.code, before.revision, Content(Time.Occurrence("shared-edit", Phase.BEFORE),
            Value.Text("Flame"), "added evidence"))
        failure<ConcurrentEdit> { repo.applyRecordEdit(stale) }

        val correction = repo.planRecordEdit(source, edit)
        val applied = repo.applyRecordEdit(correction)
        assertEquals(applied, repo.applyRecordEdit(correction))
        assertEquals(after.code, applied.code)
        assertEquals(after.basisCode, applied.basisCode)
        assertEquals(rank, db.temporalRecordDao().record(rank.code))
        assertEquals(0L, db.temporalRecordDao().basis(after.basisCode)?.revision)

        val corrected = repo.recordEditSource(target.characterId, applied.code, applied.revision, 0)
        val withdrawal = repo.planRecordEdit(corrected, RecordEdit.Withdraw)
        assertEquals(Value.Text("Flame"), (withdrawal.workYearValues?.after as Result.Determined).value)
        val withdrawn = repo.applyRecordEdit(withdrawal)
        val restoreSource = repo.recordEditSource(target.characterId, withdrawn.code, withdrawn.revision, 0)
        val restored = repo.applyRecordEdit(repo.planRecordEdit(restoreSource, RecordEdit.Restore))
        assertEquals(applied.copy(revision = 3), restored)
        assertEquals(Value.Text("Mage"), (repo.resolve(extra, Time.PeriodEnd("local", Date(9))) as Result.Determined).value)
    }

    @Test fun restoringAWithdrawnClaimRequiresTheReviewedCompetingClaim() = runBlocking {
        val time = Time.PeriodEnd("local", Date(0))
        val content = Content(time, Value.Text("Flame"))
        val first = repo.create("first", target, Kind.CHANGE, content)
        val second = repo.create("second", target, Kind.OBSERVATION, content)
        val withdrawn = repo.applyRecordEdit(repo.planRecordEdit(
            repo.recordEditSource(target.characterId, second.code, second.revision, 0), RecordEdit.Withdraw))
        repo.correct(first.code, first.revision, content.copy(value = Value.Text("Ignis")))
        val source = repo.recordEditSource(target.characterId, withdrawn.code, withdrawn.revision, 0)
        val restore = repo.planRecordEdit(source, RecordEdit.Restore)
        assertEquals(setOf(first.code), restore.conflictingRecords.mapTo(linkedSetOf()) { it.code })
        assertTrue(restore.boundaryValues.after is Result.Conflict)
        failure<IllegalArgumentException> { repo.applyRecordEdit(restore) }
        repo.correct(first.code, 1, content.copy(value = Value.Text("Ignis"), note = "changed in another editor"))
        failure<ConcurrentEdit> { repo.applyRecordEdit(restore, keepConflict = true) }
        assertTrue(checkNotNull(db.temporalRecordDao().record(second.code)).withdrawn)
        repo.applyRecordEdit(repo.planRecordEdit(source, RecordEdit.Restore), keepConflict = true)
        assertTrue(repo.resolve(target, time) is Result.Conflict)
    }

    @Test fun conflictReviewTracksTheSubmissionAndSourceRevisions() = runBlocking {
        val boundary = Time.PeriodEnd("local", Date(0))
        val flame = Content(boundary, Value.Text("  Flame "))
        val ignis = Content(boundary, Value.Text("Ignis"))
        val first = repo.create("first", target, Kind.CHANGE, flame)
        assertEquals(first, repo.create("first", target, Kind.CHANGE, flame))

        val reviewed = failure<ConflictReview> { repo.create("second", target, Kind.OBSERVATION, ignis) }
        assertEquals(mapOf("first" to 0L), reviewed.records)
        assertNull(db.temporalRecordDao().record("second"))
        failure<ConflictReview> { repo.create("other", target, Kind.OBSERVATION, ignis, reviewed) }
        repo.correct("first", 0, flame.copy(note = "source corrected"))
        val refreshed = failure<ConflictReview> { repo.create("second", target, Kind.OBSERVATION, ignis, reviewed) }
        assertEquals(mapOf("first" to 1L), refreshed.records)
        val second = repo.create("second", target, Kind.OBSERVATION, ignis, refreshed)
        assertEquals(first.basisCode, second.basisCode)
        val result = repo.resolve(target, boundary) as Result.Conflict
        assertEquals(setOf("first", "second"), result.claims.values.single().flatMap { it.records }.toSet())

        repo.withdraw("second", 0)
        assertEquals(Value.Text("  Flame "), (repo.resolve(target, boundary) as Result.Determined).value)
        val staleTime = Time.NewOccurrence("stray", "local", Date(4))
        failure<ConcurrentEdit> { repo.correct("first", 0, Content(staleTime, Value.Unknown)) }
        assertNull(db.temporalRecordDao().basis("stray"))
        val restoreReview = failure<ConflictReview> { repo.restore("second", 1) }
        assertEquals(2L, repo.restore("second", 1, restoreReview).revision)
        assertTrue(repo.resolve(target, boundary) is Result.Conflict)
    }

    @Test fun dateLessBasisAndPeriodEndUseTheSameGraphForReadAndWrite() = runBlocking {
        val occurrence = Time.NewOccurrence("transformation", "local", null)
        val boundary = Time.PeriodEnd("local", Date(10, 6))
        val change = repo.create("change", target, Kind.CHANGE, Content(occurrence, Value.Clear))
        assertNull(db.temporalRecordDao().basis(change.basisCode)?.year)
        assertTrue(repo.resolve(target, boundary) is Result.OrderUnknown)

        val before = Time.Occurrence(occurrence.code, Phase.BEFORE)
        assertEquals(Value.NoRecord, (repo.resolve(target, before) as Result.Determined).value)
        val order = repo.createOrder("before-end", Time.Occurrence(occurrence.code), boundary)
        val result = repo.resolve(target, boundary) as Result.Determined
        assertEquals(Value.Clear, result.value)
        assertEquals(setOf(order.code), result.constraints)
        val invalid = failure<InvalidOrder> { repo.createOrder("cycle", boundary, Time.Occurrence(occurrence.code)) }
        assertEquals(Reason.CONTRADICTORY_ORDER, invalid.result.reason)
        assertNull(db.temporalRecordDao().orderLink("cycle"))
        val unknownCalendar = repo.resolve(target, Time.PeriodEnd("other", Date(10, 6))) as Result.Unsupported
        assertEquals(Reason.DIFFERENT_CALENDAR, unknownCalendar.reason)

        repo.withdraw("change", 0)
        assertEquals(setOf(order.code), repo.resolve(target, boundary).constraints)
        repo.applyOrder(repo.planOrder(order.code, OrderEdit.Withdraw))
        assertTrue(repo.resolve(target, boundary).constraints.isEmpty())
        repo.restore("change", 1)
        assertEquals(Value.Clear, (repo.resolve(target, Time.Occurrence(occurrence.code)) as Result.Determined).value)
    }

    @Test fun numericalMeaningIsSharedByTheConflictGateAndTheResolver() = runBlocking {
        val fieldId = db.fieldDefinitionDao().insert(field.copy(key = "power", type = FieldType.NUMBER.name))
        val numeric = target.copy(fieldId = fieldId)
        val boundary = Time.PeriodEnd("local", Date(10))
        repo.create("change", numeric, Kind.CHANGE, Content(boundary, Value.Text("20.00")))
        repo.create("confirmation", numeric, Kind.OBSERVATION, Content(boundary, Value.Text(" 20 ")))
        val result = repo.resolve(numeric, boundary) as Result.Determined
        assertEquals(setOf("change", "confirmation"), result.records)
        assertEquals("20.00", db.temporalRecordDao().record("change")?.rawText)
        assertEquals(" 20 ", db.temporalRecordDao().record("confirmation")?.rawText)
        val review = failure<ConflictReview> {
            repo.create("disputed", numeric, Kind.OBSERVATION, Content(boundary, Value.Unknown))
        }
        assertEquals(mapOf("change" to 0L, "confirmation" to 0L), review.records)
    }

    @Test fun typedComparisonKeepsListOrderColorSlotsAndEmptyStates() {
        val list = TemporalValueComparison(field.copy(type = FieldType.MULTI_TEXT.name))
        assertEquals(list.key(Value.Text("Fire, Ice")), list.key(Value.Text("Fire,Ice")))
        assertNotEquals(list.key(Value.Text("Fire, Ice")), list.key(Value.Text("Ice, Fire")))
        assertNotEquals(list.key(Value.Text("")), list.key(Value.Clear))

        val color = TemporalValueComparison(field.copy(type = FieldType.COLOR.name, config = """{"color":{"mode":"slots"}}"""))
        assertEquals(color.key(Value.Text("Hair: #Fa0")), color.key(Value.Text("Hair: #FFAA00")))
        assertNotEquals(color.key(Value.Text("Hair: #FA0")), color.key(Value.Text("Eyes: #FA0")))
        assertNotEquals(color.key(Value.Text("Hair: amber")), color.key(Value.Text("Hair: #FA0")))
    }

    @Test fun aRetainedBasisCanBeCorrectedWithoutRestoringTheWithdrawnFact() = runBlocking {
        val occurrence = Time.NewOccurrence("retained", "local", null)
        repo.create("withdrawn", target, Kind.CHANGE, Content(occurrence, Value.Text("Flame")))
        val record = repo.withdraw("withdrawn", 0)
        val boundary = Time.PeriodEnd("local", Date(5))
        val order = repo.createOrder("earlier", Time.Occurrence(occurrence.code), boundary)

        val impossible = repo.planBasisDate(occurrence.code, Date(7))
        assertEquals(Reason.CONTRADICTORY_ORDER, impossible.problem?.reason)
        failure<InvalidOrder> { repo.correctBasisDate(impossible) }
        assertNull(db.temporalRecordDao().basis(occurrence.code)?.year)

        val preview = repo.planBasisDate(occurrence.code, Date(3))
        assertEquals(setOf(record), preview.evidence.records)
        assertEquals(setOf(order), preview.evidence.links)
        val observation = repo.create(
            "new-use", target, Kind.OBSERVATION, Content(Time.Occurrence(occurrence.code), Value.Text("Ignis"))
        )
        failure<ConcurrentEdit> { repo.correctBasisDate(preview) }
        val newPreview = repo.planBasisDate(occurrence.code, Date(3))
        assertEquals(setOf(record, observation), newPreview.evidence.records)
        val corrected = repo.correctBasisDate(newPreview)
        assertEquals(occurrence.code, corrected.code)
        assertEquals(3, corrected.year)
        assertEquals(1L, corrected.revision)
        failure<ConcurrentEdit> { repo.planBasisDate(occurrence.code, Date(6), expectedRevision = 0) }
        assertEquals(record, db.temporalRecordDao().record(record.code))
        assertEquals(order, db.temporalRecordDao().orderLink(order.code))
        val result = repo.resolve(target, Time.PeriodEnd("local", Date(4))) as Result.Determined
        assertEquals(Value.Text("Ignis"), result.value)
    }

    @Test fun correctingAndRestoringDirectOrderUsesTheReviewedDependencies() = runBlocking {
        val origin = Time.NewOccurrence("origin", "local", null)
        val middle = Time.NewOccurrence("middle", "local", null)
        val end = Time.NewOccurrence("end", "local", null)
        val edge = repo.createOrder("edge", origin, middle)
        val tail = repo.createOrder("tail", Time.Occurrence(middle.code), end)
        val edit = OrderEdit.ChangeBoundaries(BoundaryReference(origin.code, Phase.AT), BoundaryReference(end.code, Phase.AT))
        val preview = repo.planOrder(edge.code, edit)
        assertEquals(setOf(edge, tail), preview.evidence.links)
        repo.applyOrder(repo.planOrder(tail.code, OrderEdit.Withdraw))
        failure<ConcurrentEdit> { repo.applyOrder(preview) }

        val corrected = repo.applyOrder(repo.planOrder(edge.code, edit))
        assertEquals(edge.code, corrected.code)
        assertEquals(end.code, corrected.laterBasisCode)
        val retired = repo.applyOrder(repo.planOrder(edge.code, OrderEdit.Withdraw))
        repo.createOrder("opposite", Time.Occurrence(end.code), Time.Occurrence(origin.code))
        val restore = repo.planOrder(edge.code, OrderEdit.Restore)
        assertEquals(Reason.CONTRADICTORY_ORDER, restore.problem?.reason)
        failure<InvalidOrder> { repo.applyOrder(restore) }
        assertEquals(retired, db.temporalRecordDao().orderLink(edge.code))
    }

    @Test fun historyOrderCreationReviewsWorkYearAndWithdrawalKeepsAnotherProof() = runBlocking {
        val work = Novel(title = "Flame", standardYear = 4)
        val workId = db.novelDao().insert(work)
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = workId))
        repo.applyNovelCalendar(repo.planNovelCalendar(workId, CalendarSelection.Existing("local")))
        val anchorField = db.fieldDefinitionDao().insert(field.copy(key = "title", name = "Title"))
        val basis = Time.NewOccurrence("ignis", "local", null, Phase.AFTER)
        val workYear = Time.PeriodEnd("local", Date(4))
        val claim = repo.create("ignis-claim", target, Kind.CHANGE, Content(basis, Value.Text("Ignis")))
        val anchor = repo.create("title-claim", Target(target.characterId, anchorField), Kind.OBSERVATION,
            Content(workYear, Value.Text("Mage")))
        val endpoints = OrderEdit.ChangeBoundaries(BoundaryReference(basis.code, Phase.AFTER), BoundaryReference(anchor.basisCode, Phase.AT))
        val preview = repo.planNewOrder(target.characterId, "planned-edge", endpoints)
        val change = preview.workYearImpacts.single { it.source.subject.fieldId == target.fieldId }.values
        assertTrue(change.before is Result.OrderUnknown)
        assertEquals(Value.Text("Ignis"), (change.after as Result.Determined).value)
        assertNull(db.temporalRecordDao().orderLink("planned-edge"))
        db.novelDao().update(work.copy(id = workId, standardYear = 5))
        failure<ConcurrentEdit> { repo.applyOrder(preview) }
        assertNull(db.temporalRecordDao().orderLink("planned-edge"))
        db.novelDao().update(work.copy(id = workId))
        val link = repo.applyOrder(repo.planNewOrder(target.characterId, "planned-edge", endpoints))
        assertEquals(link, repo.applyOrder(preview))

        val middle = Time.NewOccurrence("middle", "local", null)
        val beforeMiddle = repo.createOrder("before-middle", Time.Occurrence(basis.code, Phase.AFTER), middle)
        val afterMiddle = repo.createOrder("after-middle", Time.Occurrence(middle.code), workYear)
        val withdrawal = repo.planOrder(link.code, OrderEdit.Withdraw, link.revision, target.characterId)
        assertEquals(listOf(beforeMiddle, afterMiddle), withdrawal.remainingOrderProof)
        val after = withdrawal.workYearImpacts.single { it.source.subject.fieldId == target.fieldId }.values.after as Result.Determined
        assertEquals(Value.Text("Ignis"), after.value)
        assertEquals(setOf(beforeMiddle.code, afterMiddle.code), after.constraints)
        repo.applyOrder(withdrawal)
        val stillDetermined = repo.resolve(target, workYear) as Result.Determined
        assertEquals(after, stillDetermined)
        assertEquals(claim, db.temporalRecordDao().record(claim.code))
        assertEquals(anchor, db.temporalRecordDao().record(anchor.code))
    }

    @Test fun removingOwnersRetainsTheRawFactWithoutAttachingToReplacementField() = runBlocking {
        val boundary = Time.PeriodEnd("local", Date(1))
        repo.create("fact", target, Kind.OBSERVATION, Content(boundary, Value.Text("original")))
        db.fieldDefinitionDao().delete(field.copy(id = target.fieldId))
        val replacement = db.fieldDefinitionDao().insert(field)
        assertEquals(Value.NoRecord, (repo.resolve(target.copy(fieldId = replacement), boundary) as Result.Determined).value)
        db.characterDao().deleteById(target.characterId)
        val detached = checkNotNull(db.temporalRecordDao().record("fact"))
        assertNull(detached.characterId)
        assertNull(detached.fieldDefinitionId)
        assertEquals("flame", detached.characterCode)
        assertEquals("form", detached.fieldKeyAtCreation)
        assertEquals("original", detached.rawText)
    }

    @Test fun timelineReadsOriginalRecordsWithinWorkCharacterKindAndCalendarCoordinates() = runBlocking {
        val novel = db.novelDao().insert(Novel(title = "Flame"))
        val otherNovel = db.novelDao().insert(Novel(title = "Elsewhere"))
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = novel))
        val otherCharacter = db.characterDao().insert(Character(name = "Other person", novelId = otherNovel))
        val dated = repo.create("dated", target, Kind.CHANGE,
            Content(Time.NewOccurrence("local-date", "local", Date(0, 2, 3)), Value.Text("  Ignis  ")))
        val confirmed = repo.create("confirmed", target, Kind.OBSERVATION,
            Content(Time.PeriodEnd("local", Date(0)), Value.Text("Confirmed")))
        val foreignCalendar = repo.create("different-clock", target, Kind.OBSERVATION,
            Content(Time.PeriodEnd("other", Date(0)), Value.Text("Another axis")))
        val undated = repo.create("undated", target, Kind.OBSERVATION,
            Content(Time.NewOccurrence("unknown", "local", null), Value.Unknown, "Uncertain memo"))
        val retired = repo.create("retired", target, Kind.OBSERVATION,
            Content(Time.PeriodEnd("local", Date(0, 2)), Value.Clear))
        repo.withdraw(retired.code, retired.revision)
        repo.create("outside", Target(otherCharacter, target.fieldId), Kind.CHANGE,
            Content(Time.PeriodEnd("local", Date(0)), Value.Text("Outside")))
        repo.create("outside-window", target, Kind.CHANGE, Content(Time.PeriodEnd("local", Date(1)), Value.Text("Later")))

        val scope = TimelineFilter(novel, target.characterId, null, 0..0)
        val rows = repo.observeTimelineRecords(scope).first()
        assertEquals(listOf(dated, confirmed, undated, foreignCalendar), rows.map { it.source.record })
        assertEquals(Value.Text("  Ignis  "), rows.first().source.value)
        assertEquals(3, rows.first().source.basis.day)
        assertEquals(setOf("local", "other"), rows.mapNotNullTo(hashSetOf()) { it.source.calendar?.code })
        assertEquals(listOf(undated), repo.observeTimelineRecords(scope.copy(kind = Kind.OBSERVATION, search = "MEMO")).first()
            .map { it.source.record })
        val localDated = repo.observeTimelineRecords(scope.copy(calendarCode = "local", includeUndated = false)).first()
        assertEquals(listOf(dated, confirmed), localDated.map { it.source.record })
        assertEquals(listOf(foreignCalendar), repo.observeTimelineRecords(scope.copy(calendarCode = "other")).first().map { it.source.record })
        assertTrue(repo.observeTimelineRecords(scope.copy(novelId = otherNovel)).first().isEmpty())
        db.characterDao().deleteById(target.characterId)
        assertTrue(repo.observeTimelineRecords(scope).first().isEmpty())
        assertEquals(dated.rawText, db.temporalRecordDao().record(dated.code)?.rawText)
    }

    @Test fun relatedEventAffectsDiscoveryAndRestoresWithoutOwningTheRecordDate() = runBlocking {
        val novelId = db.novelDao().insert(Novel(title = "Flame"))
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        db.characterDao().update(character.copy(novelId = novelId))
        val reference = TemporalEventReferenceRepository(db)
        val events = TimelineEventWriter(db,
            CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
                db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao()),
            UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()), NovelRepository(db, db.novelDao()))
        val event = TimelineEvent(year = 2, description = "Flame's disappearance", code = "disappearance")
        val eventId = events.save(TimelineEventWriter.Draft(event, emptyList())).eventId
        db.timelineDao().insertEventNovelCrossRef(TimelineEventNovelCrossRef(eventId, novelId))
        val record = repo.create("ignis", target, Kind.CHANGE, Content(Time.PeriodEnd("local", Date(0)), Value.Text("Ignis")))
        val source = reference.choices(target.characterId, record.code, record.revision).source
        reference.change(source, EventSelection(eventId, event.code))
        assertEquals(eventId, db.temporalRecordDao().eventReference(record.code)?.eventId)
        assertEquals(listOf(eventId), db.timelineDao().getEventsForCharacterList(target.characterId).map { it.id })
        assertTrue(db.timelineDao().getCrossRefsByCharacter(target.characterId).isEmpty())
        assertTrue(db.timelineDao().getCharacterIdsForEvent(eventId).isEmpty())
        failure<ConcurrentEdit> { reference.change(source, null) }
        suspend fun citations() = repo.recordsReferencing(eventId).map { it.source.record.code }
        suspend fun counted() = db.temporalRecordDao().observeEventReferenceCounts().first().associate { it.eventId to it.recordCount }
        assertEquals(listOf(record.code), citations())
        assertEquals(mapOf(eventId to 1), counted())

        val movedEvent = event.copy(id = eventId, year = 5)
        events.save(TimelineEventWriter.Draft(movedEvent, emptyList(), listOf(novelId)))
        val history = repo.history(target.characterId).single().entries.single()
        assertEquals(0, history.basis.year)
        assertEquals(Value.Text("Ignis"), history.value)
        assertEquals(record, history.record)
        val withdrawn = repo.withdraw(record.code, record.revision)
        assertTrue(db.timelineDao().getEventsForCharacterList(target.characterId).isEmpty())
        assertTrue(citations().isEmpty())
        assertTrue(counted().isEmpty())
        repo.restore(withdrawn.code, withdrawn.revision)
        assertEquals(listOf(record.code), citations())

        events.delete(movedEvent)
        val operations = db.trashSnapshotDao().getOperationsOldestFirst()
        val snapshot = db.trashSnapshotDao().getByOperation(operations.single().opKey, -1)
            .single { it.entityType == TrashSnapshot.TYPE_EVENT }
        val detached = checkNotNull(db.temporalRecordDao().eventReference(record.code))
        assertNull(detached.eventId)
        assertEquals(snapshot.id, detached.deletionSnapshotId)
        assertEquals(event.code, detached.eventCode)
        assertEquals(0, repo.history(target.characterId).single().entries.single().basis.year)

        db.timelineDao().insert(movedEvent.copy(description = "A different event using the old row and code"))
        assertTrue(db.timelineDao().getEventsForCharacterList(target.characterId).isEmpty())
        assertTrue(TrashRepository(db).restoreSnapshot(snapshot.id) != null)
        val restored = db.timelineDao().getEventsForCharacterList(target.characterId).single()
        assertEquals(event.description, restored.description)
        assertNotEquals(eventId, restored.id)
        assertNotEquals(event.code, restored.code)
        val reattached = checkNotNull(db.temporalRecordDao().eventReference(record.code))
        assertEquals(restored.id, reattached.eventId)
        assertEquals(restored.code, reattached.eventCode)
        assertNull(reattached.deletionSnapshotId)
        assertTrue(db.timelineDao().getCharacterIdsForEvent(restored.id).isEmpty())
    }

    @Test fun backupRestoresStableReferencesAndKeepsDetachedRecordsDetached() = runBlocking {
        val occurrence = Time.NewOccurrence("shift", "local", null)
        val periodEnd = Time.PeriodEnd("local", Date(0))
        repo.create("change", target, Kind.CHANGE, Content(occurrence, Value.Text("  Ignis ")))
        repo.createOrder("shift-before-end", Time.Occurrence("shift"), periodEnd)
        val detachedCharacter = Character(name = "Old Flame", code = "old-flame")
        val detachedId = db.characterDao().insert(detachedCharacter)
        repo.create("detached", Target(detachedId, target.fieldId), Kind.OBSERVATION, Content(periodEnd, Value.Clear))
        repo.withdraw("detached", 0)
        db.characterDao().deleteById(detachedId)
        val snapshot = repo.backupSnapshot()

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destination = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val restored = TemporalRecordRepository(destination)
            val replacementId = destination.characterDao().insert(detachedCharacter)
            val newTarget = Target(
                destination.characterDao().insert(Character(name = "Renamed Flame", code = "flame")),
                destination.fieldDefinitionDao().insert(field.copy(id = target.fieldId + 100))
            )
            assertTrue(newTarget.characterId != target.characterId && newTarget.fieldId != target.fieldId)
            restored.restoreBackup(snapshot)
            restored.restoreBackup(snapshot)
            assertEquals(snapshot, restored.backupSnapshot())
            val result = restored.resolve(newTarget, periodEnd) as Result.Determined
            assertEquals(Value.Text("  Ignis "), result.value)
            assertEquals(setOf("shift-before-end"), result.constraints)
            val detached = checkNotNull(destination.temporalRecordDao().record("detached"))
            assertNull(detached.characterId)
            assertTrue(detached.withdrawn)
            assertEquals(Value.NoRecord, (restored.resolve(newTarget.copy(characterId = replacementId), periodEnd) as Result.Determined).value)

            restored.correct("change", 0, Content(Time.Occurrence("shift"), Value.Unknown))
            failure<BackupConflict> { restored.restoreBackup(snapshot) }
            assertEquals(Value.Unknown, (restored.resolve(newTarget, periodEnd) as Result.Determined).value)
        } finally {
            destination.close()
        }
    }

    @Test fun backupWithMissingOwnerRollsBackItsCalendarsAndBoundaries() = runBlocking {
        val boundary = Time.PeriodEnd("local", Date(0))
        repo.create("fact", target, Kind.CHANGE, Content(boundary, Value.Unknown))
        val snapshot = repo.backupSnapshot()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val destination = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val restored = TemporalRecordRepository(destination)
            destination.characterDao().insert(Character(name = "Flame", code = "someone-else"))
            destination.fieldDefinitionDao().insert(field)
            failure<IllegalArgumentException> { restored.restoreBackup(snapshot) }
            assertTrue(restored.backupSnapshot().isEmpty)
        } finally {
            destination.close()
        }
    }

    @Test fun characterTrashRevivalReattachesOnlyUnchangedTemporalRecords() = runBlocking {
        val character = checkNotNull(db.characterDao().getCharacterById(target.characterId))
        val ownerRepository = CharacterRepository(
            db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
            db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao()
        )
        val before = Time.PeriodEnd("local", Date(2))
        val after = Time.PeriodEnd("local", Date(4))
        val expected = repo.create("attached", target, Kind.CHANGE, Content(before, Value.Text("Flame")))
        repo.create("changed-after-delete", target, Kind.OBSERVATION, Content(after, Value.Text("Ignis")))
        ownerRepository.deleteCharacter(character)
        assertNull(db.temporalRecordDao().record("attached")?.characterId)
        val retired = repo.withdraw("changed-after-delete", 0)
        db.characterDao().insert(Character(id = target.characterId, name = "Flame", code = "different-person"))

        val operationKey = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
        val snapshotId = db.trashSnapshotDao().getByOperation(operationKey, -1).single().id
        assertEquals(2, db.temporalRecordDao().trashReferences(snapshotId).size)
        val trash = TrashRepository(db)
        val preview = trash.previewOperation(operationKey).single()
        assertEquals(1, preview.losses.temporalRecordLinks)
        val result = trash.restoreOperation(operationKey)
        assertTrue(result.failed.isEmpty())
        assertEquals(1, result.losses.temporalRecordLinks)
        val revived = checkNotNull(db.characterDao().getCharacterByCode(character.code))
        assertTrue(revived.id != target.characterId)
        assertEquals(expected.copy(characterId = revived.id), db.temporalRecordDao().record("attached"))
        assertEquals(retired, db.temporalRecordDao().record("changed-after-delete"))
        assertTrue(db.temporalRecordDao().trashReferences(snapshotId).isEmpty())
        val value = repo.resolve(target.copy(characterId = revived.id), after) as Result.Determined
        assertEquals(Value.Text("Flame"), value.value)
    }

    @Test fun fieldAndCharacterCanBeRestoredInEitherOrder() = runBlocking {
        val characters = CharacterRepository(
            db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
            db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao()
        )
        val fields = UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao())
        val boundary = Time.PeriodEnd("local", Date(3))
        repo.create("form", target, Kind.OBSERVATION, Content(boundary, Value.Text("Ignis")))

        repeat(2) { order ->
            val current = checkNotNull(db.temporalRecordDao().record("form"))
            val characterId = checkNotNull(current.characterId)
            val fieldId = checkNotNull(current.fieldDefinitionId)
            characters.deleteCharacter(checkNotNull(db.characterDao().getCharacterById(characterId)))
            val characterOperation = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
            fields.deleteField(checkNotNull(db.fieldDefinitionDao().getFieldById(fieldId)), TrashRepository(db))
            val fieldOperation = db.trashSnapshotDao().getOperationsOldestFirst().single { it.opKey != characterOperation }.opKey
            val trash = TrashRepository(db)
            val steps = if (order == 0) listOf(fieldOperation, characterOperation) else listOf(characterOperation, fieldOperation)

            for (operation in steps) {
                val restored = trash.restoreOperation(operation)
                assertTrue(restored.failed.isEmpty())
                assertEquals(0, restored.losses.temporalRecordLinks)
            }
            val restored = checkNotNull(db.temporalRecordDao().record("form"))
            assertEquals(current.revision, restored.revision)
            assertNotEquals(fieldId, restored.fieldDefinitionId)
            val revivedTarget = Target(checkNotNull(restored.characterId), checkNotNull(restored.fieldDefinitionId))
            assertEquals(Value.Text("Ignis"), (repo.resolve(revivedTarget, boundary) as Result.Determined).value)
        }
    }

    @Test fun universeTrashRevivalRestoresBothTemporalReferences() = runBlocking {
        val universe = Universe(id = 30, name = "World", code = "world")
        db.universeDao().insert(universe)
        val novelId = db.novelDao().insert(Novel(title = "Story", universeId = universe.id))
        val characterId = db.characterDao().insert(Character(name = "Ignis", novelId = novelId, code = "ignis"))
        val fieldId = db.fieldDefinitionDao().insert(field.copy(universeId = universe.id))
        val boundary = Time.PeriodEnd("local", Date(7))
        repo.create("world-form", Target(characterId, fieldId), Kind.CHANGE, Content(boundary, Value.Unknown))
        UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()).deleteUniverse(universe)

        val detached = checkNotNull(db.temporalRecordDao().record("world-form"))
        assertNull(detached.characterId)
        assertNull(detached.fieldDefinitionId)
        val key = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
        val restored = TrashRepository(db).restoreOperation(key)
        assertTrue(restored.failed.isEmpty())
        assertEquals(0, restored.losses.temporalRecordLinks)
        val fact = checkNotNull(db.temporalRecordDao().record("world-form"))
        assertNotEquals(fieldId, fact.fieldDefinitionId)
        val destination = Target(checkNotNull(fact.characterId), checkNotNull(fact.fieldDefinitionId))
        assertEquals(Value.Unknown, (repo.resolve(destination, boundary) as Result.Determined).value)
    }

    private suspend inline fun <reified E : Throwable> failure(block: () -> Any?): E {
        try {
            block()
        } catch (failure: Throwable) {
            if (failure is E) return failure
            throw failure
        }
        throw AssertionError("Expected ${E::class.java.simpleName}")
    }
}
