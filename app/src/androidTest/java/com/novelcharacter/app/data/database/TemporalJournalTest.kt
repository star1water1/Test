package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalOperationKind
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalJournal
import com.novelcharacter.app.data.repository.TemporalJournal.Outcome
import com.novelcharacter.app.data.repository.TemporalJournal.Reason
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.OrderEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.RecordEdit
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TemporalImageRecords
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** An operation is taken back as a whole, put on again, and refused when something written later would be lost. */
@RunWith(AndroidJUnit4::class)
class TemporalJournalTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var records: TemporalRecordRepository
    private lateinit var links: TemporalEventReferenceRepository
    private lateinit var journal: TemporalJournal
    private var flame = 0L
    private var witness = 0L
    private val dao get() = db.temporalRecordDao()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        records = TemporalRecordRepository(db)
        links = TemporalEventReferenceRepository(db)
        journal = TemporalJournal(db)
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book", standardYear = 1350))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 20, universeId = 1, key = "rank", name = "Rank", type = "TEXT"))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 21, universeId = 1, key = "form", name = "Form", type = "TEXT"))
        flame = db.characterDao().insert(Character(name = "Flame", novelId = 10, code = "flame"))
        witness = db.characterDao().insert(Character(name = "Witness", novelId = 10, code = "witness"))
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Create(TemporalCalendar("clock", "Clock"))))
        Unit
    }

    @After fun close() = db.close()

    /** A change that happened at [basis], which is made when nothing has happened there yet. */
    private suspend fun change(code: String, person: Long, field: Long, value: String, basis: String, year: Int? = 1200): TemporalAttributeRecord {
        val time = if (dao.basis(basis) == null) Time.NewOccurrence(basis, "clock", year?.let { Date(it) }, Phase.AFTER)
            else Time.Occurrence(basis, Phase.AFTER)
        return records.create(code, Target(person, field), Kind.CHANGE, Content(time, Value.Text(value)))
    }

    private suspend fun <T> doing(kind: TemporalOperationKind, action: suspend () -> T): Long =
        checkNotNull(journal.record(flame, kind, action).operation)

    private suspend fun edit(code: String, edit: RecordEdit, kind: TemporalOperationKind = TemporalOperationKind.CORRECTION) = doing(kind) {
        records.applyRecordEdit(records.planRecordEdit(checkNotNull(records.editSource(code)), edit))
    }

    private suspend fun moveDate(basis: String, year: Int) = doing(TemporalOperationKind.DATE) {
        records.correctBasisDate(records.planBasisDate(basis, Date(year)))
    }

    private suspend fun done(id: Long, undo: Boolean = true) = assertEquals(Outcome.Done, journal.turn(id, undo))
    private suspend fun refused(id: Long, reason: Reason, undo: Boolean = true) {
        val before = records.backupSnapshot()
        val outcome = journal.turn(id, undo)
        assertTrue("$outcome", outcome is Outcome.Blocked && reason in outcome.reasons)
        assertEquals(before, records.backupSnapshot())
    }

    private suspend fun text(code: String) = dao.record(code)?.rawText
    private suspend fun year(code: String) = dao.basis(checkNotNull(dao.record(code)).basisCode)?.year

    @Test fun aNewChangeGoesAwayWithItsTimeAndReturnsWithIt() = runBlocking {
        val empty = records.backupSnapshot()
        val made = doing(TemporalOperationKind.CHANGE) {
            change("rank", flame, 20, "Captain", "fall")
            change("form", flame, 21, "Ignis", "fall")
        }
        val written = records.backupSnapshot()

        done(made)
        assertEquals(empty, records.backupSnapshot())
        assertEquals(Outcome.Settled, journal.turn(made, undo = true))
        assertTrue(journal.observe(flame).first().single().undone)

        done(made, undo = false)
        assertEquals(written.records.map { it.fact.copy(revision = 0) }, records.backupSnapshot().records.map { it.fact.copy(revision = 0) })
        assertEquals(1200, year("rank"))
        done(made)
        assertEquals(empty, records.backupSnapshot())
    }

    @Test fun laterEditsAreUndoneFirst() = runBlocking {
        val made = doing(TemporalOperationKind.CHANGE) { change("rank", flame, 20, "Captain", "fall") }
        val corrected = edit("rank", RecordEdit.CorrectValue(Value.Text("Duke"), "note"))
        val withdrawn = edit("rank", RecordEdit.Withdraw, TemporalOperationKind.WITHDRAWAL)
        val entry = journal.observe(flame).first().first { it.id == corrected }
        assertEquals(listOf("Rank"), entry.subjects.map { it.fieldName })

        refused(made, Reason.EDITED)
        refused(corrected, Reason.EDITED)
        done(withdrawn)
        assertEquals("Duke", text("rank"))
        done(corrected)
        assertEquals("Captain", text("rank"))
        assertEquals("", dao.record("rank")?.note)
        // An editor opened on the first version must not pass for one opened on this one.
        assertEquals(4L, dao.record("rank")?.revision)
        done(made)
        assertNull(dao.record("rank"))
        refused(corrected, Reason.EDITED, undo = false)
    }

    @Test fun onlyTheChosenRecordsLeaveASharedDate() = runBlocking {
        change("rank", flame, 20, "Captain", "fall")
        change("form", flame, 21, "Ignis", "fall")
        change("seen", witness, 20, "Guard", "fall")
        change("oath", flame, 20, "Squire", "oath", year = 1100)
        records.createOrder("order", Time.Occurrence("oath", Phase.AFTER), Time.Occurrence("fall", Phase.BEFORE))
        val shared = checkNotNull(dao.basis("fall"))
        val before = records.backupSnapshot()
        assertEquals(listOf("Flame", "Flame", "Witness"), records.recordsAt("fall").map { it.characterName })
        assertEquals(1, records.statedOrders("fall"))

        val early = records.planSeparation(shared, "alone", setOf("form"), Date(1050), keepOrders = true)
        assertNotNull(early.problem)
        try {
            records.applySeparation(early)
            fail("A date before what is stated to come first was accepted")
        } catch (_: TemporalRecordRepository.InvalidOrder) {
        }
        assertNull(records.planSeparation(shared, "alone", setOf("form"), Date(1050), keepOrders = false).problem)

        val plan = records.planSeparation(shared, "alone", setOf("form"), Date(1250), keepOrders = true)
        assertEquals(setOf("rank", "seen"), plan.staying.mapTo(hashSetOf()) { it.code })
        val separated = doing(TemporalOperationKind.SEPARATION) { records.applySeparation(plan) }
        assertEquals(1250, year("form"))
        assertEquals(1200, year("rank"))
        assertEquals(2, dao.allOrderLinks().size)

        // From here on the two dates are corrected apart.
        val moved = moveDate("fall", 1210)
        assertEquals(1250, year("form"))
        done(moved)
        done(separated)
        val after = records.backupSnapshot()
        assertEquals(before.bases.map { it.copy(revision = 0) }, after.bases.map { it.copy(revision = 0) })
        assertEquals(before.order, after.order)
        assertEquals(1200, year("form"))
        done(separated, undo = false)
        assertEquals(1250, year("form"))
        assertEquals(2, dao.allOrderLinks().size)
    }

    @Test fun aRecordAddedToTheSeparatedDateKeepsIt() = runBlocking {
        change("rank", flame, 20, "Captain", "fall")
        change("form", flame, 21, "Ignis", "fall")
        change("oath", flame, 20, "Squire", "oath", year = 1100)
        records.createOrder("order", Time.Occurrence("oath", Phase.AFTER), Time.Occurrence("fall", Phase.BEFORE))
        val shared = checkNotNull(dao.basis("fall"))
        val separated = doing(TemporalOperationKind.SEPARATION) {
            records.applySeparation(records.planSeparation(shared, "alone", setOf("form"), null, keepOrders = true))
        }
        change("later", witness, 21, "Wind", "alone")

        done(separated)
        assertEquals("fall", dao.record("form")?.basisCode)
        assertEquals("alone", dao.record("later")?.basisCode)
        // The undated record is still known to come after the oath.
        assertEquals(2, dao.allOrderLinks().size)
    }

    @Test fun aDateIsNotTakenBackUnderRecordsAddedSince() = runBlocking {
        change("rank", flame, 20, "Captain", "fall")
        val moved = moveDate("fall", 1234)
        val entry = journal.observe(flame).first().single()
        assertEquals(1200 to 1234, entry.moved?.let { it.first.year to it.second.year })
        change("seen", witness, 20, "Guard", "fall")

        refused(moved, Reason.JOINED)
        assertEquals(1234, year("rank"))
    }

    @Test fun anOrderReturnsOnlyIfItStillHolds() = runBlocking {
        change("rank", flame, 20, "Captain", "fall")
        change("oath", flame, 20, "Squire", "oath", year = 1100)
        records.createOrder("order", Time.Occurrence("oath", Phase.AFTER), Time.Occurrence("fall", Phase.BEFORE))
        val withdrawn = doing(TemporalOperationKind.ORDER) { records.applyOrder(records.planOrder("order", OrderEdit.Withdraw)) }
        assertEquals(listOf("Rank"), journal.observe(flame).first().single().subjects.map { it.fieldName })
        val moved = moveDate("oath", 1300)

        refused(withdrawn, Reason.ORDER)
        assertEquals(true, dao.orderLink("order")?.withdrawn)
        done(moved)
        done(withdrawn)
        assertEquals(false, dao.orderLink("order")?.withdrawn)
    }

    @Test fun anEventLinkIsTakenBackWithTheDateItGave() = runBlocking {
        val war = db.timelineDao().insert(TimelineEvent(year = 1300, month = 5, day = 3, description = "War", universeId = 1, code = "war"))
        change("rank", flame, 20, "Captain", "fall")
        change("seen", witness, 20, "Guard", "watch", year = 1250)
        suspend fun link(person: Long, code: String, event: Long?) = doing(TemporalOperationKind.EVENT) {
            val source = links.choices(person, code, checkNotNull(dao.record(code)).revision).source
            links.change(source, event?.let { EventSelection(it, "war", occurs = true) })
        }
        val first = link(flame, "rank", war)
        val merged = link(witness, "seen", war)
        assertEquals("fall", dao.record("seen")?.basisCode)
        refused(first, Reason.JOINED)
        assertEquals(listOf("Rank"), journal.observe(flame).first().single { it.id == first }.subjects.map { it.fieldName })

        done(merged)
        assertEquals(1250, year("seen"))
        done(first)
        assertEquals(1200, year("rank"))
        assertNull(dao.eventBasis("fall"))
        done(first, undo = false)
        assertEquals(1300, year("rank"))
        assertEquals(war, dao.eventBasis("fall")?.eventId)

        val ended = link(flame, "rank", null)
        assertNull(dao.eventBasis("fall"))
        done(ended)
        assertEquals(war, dao.eventBasis("fall")?.eventId)
        done(ended, undo = false)
        db.timelineDao().update(checkNotNull(db.timelineDao().getEventById(war)).copy(year = 1310))
        TemporalEventTimes(db).follow()
        refused(ended, Reason.EVENT)
        assertEquals(1300, year("rank"))
    }

    @Test fun anImageIsFoundWhereItWasMoved() = runBlocking {
        val folder = File(context.cacheDir, "journal").apply { mkdirs() }
        val old = File(folder, "old.png").apply { writeText("old") }
        val moved = File(folder, "moved.png").apply { writeText("old") }
        try {
            records.create("face", Target(flame, 0, TemporalAspect.IMAGE), Kind.CHANGE,
                Content(Time.NewOccurrence("fall", "clock", Date(1200), Phase.AFTER), Value.Text(old.path)))
            val corrected = edit("face", RecordEdit.CorrectValue(Value.Text(File(folder, "new.png").path), ""))
            TemporalImageRecords.followRenames(db, mapOf(old.path to moved.path))
            done(corrected)
            assertEquals(moved.path, text("face"))
            refused(corrected, Reason.IMAGE, undo = false)
        } finally {
            folder.deleteRecursively()
        }
        Unit
    }

    @Test fun onlyRecentOperationsAreKeptAndTheyGoWithTheCharacter() = runBlocking {
        change("rank", flame, 20, "0", "fall")
        val all = (1..55).map { edit("rank", RecordEdit.CorrectValue(Value.Text("$it"), "")) }
        assertEquals(all.takeLast(50).reversed(), journal.observe(flame).first().map { it.id })
        assertEquals(Outcome.Settled, journal.turn(all.first(), undo = true))
        // Saving without a difference leaves nothing to undo.
        assertNull(journal.record(flame, TemporalOperationKind.CORRECTION) {}.operation)

        db.characterDao().deleteById(flame)
        assertEquals(emptyList<Any>(), dao.allOperations())
    }
}
