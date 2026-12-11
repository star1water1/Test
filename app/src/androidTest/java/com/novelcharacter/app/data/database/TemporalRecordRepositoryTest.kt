package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConcurrentEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ConflictReview
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.InvalidOrder
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Reason
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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
        repo.withdrawOrder(order.code, 0)
        assertTrue(repo.resolve(target, boundary).constraints.isEmpty())
        repo.restore("change", 1)
        assertEquals(Value.Clear, (repo.resolve(target, Time.Occurrence(occurrence.code)) as Result.Determined).value)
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
