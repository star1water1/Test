package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.NovelRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeDraft
import com.novelcharacter.app.data.repository.TemporalRecordRepository.ChangeField
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TimelineEventWriter
import com.novelcharacter.app.data.repository.TimelineEventWriter.Draft
import com.novelcharacter.app.data.repository.TimelineEventWriter.Shift
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.data.repository.UniverseRepository
import com.novelcharacter.app.excel.DomImportWorkbook
import com.novelcharacter.app.excel.ExcelExporter
import com.novelcharacter.app.excel.ExcelImportService
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Records of what happened at an event take its date, move with it, and keep that date when the event is gone. */
@RunWith(AndroidJUnit4::class)
class TemporalEventTimesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var records: TemporalRecordRepository
    private lateinit var links: TemporalEventReferenceRepository
    private lateinit var writer: TimelineEventWriter
    private var flame = 0L
    private var witness = 0L
    private var war = 0L

    @Before fun setUp() = runBlocking {
        db = database()
        records = TemporalRecordRepository(db)
        links = TemporalEventReferenceRepository(db)
        val characters = CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(),
            db.characterStateChangeDao(), db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
        writer = TimelineEventWriter(db, characters,
            UniverseRepository(db, db.universeDao(), db.fieldDefinitionDao(), db.novelDao()), NovelRepository(db, db.novelDao()))
        world(db)
        flame = checkNotNull(db.characterDao().getCharacterByCode("flame")).id
        witness = checkNotNull(db.characterDao().getCharacterByCode("witness")).id
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Create(TemporalCalendar("clock", "Clock"))))
        war = db.timelineDao().insert(TimelineEvent(year = 1300, month = 5, day = 3, description = "War", universeId = 1, code = "war"))
    }

    @After fun close() = db.close()

    private fun database() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

    private suspend fun world(target: AppDatabase) {
        target.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        target.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book", standardYear = 1350))
        target.fieldDefinitionDao().insert(FieldDefinition(id = 20, universeId = 1, key = "rank", name = "Rank", type = "TEXT"))
        target.fieldDefinitionDao().insert(FieldDefinition(id = 21, universeId = 1, key = "form", name = "Form", type = "TEXT"))
        target.characterDao().insert(Character(name = "Flame", novelId = 10, code = "flame"))
        target.characterDao().insert(Character(name = "Witness", novelId = 10, code = "witness"))
    }

    private suspend fun change(code: String, person: Long, field: Long, value: String, date: Date? = Date(1200), calendar: String? = "clock") =
        records.create(code, Target(person, field), Kind.CHANGE,
            Content(Time.NewOccurrence("basis-$code", calendar, date, Phase.AFTER), Value.Text(value)))

    private suspend fun link(record: TemporalAttributeRecord, event: Long, occurs: Boolean = true) {
        val source = links.choices(checkNotNull(record.characterId), record.code, live(record).revision).source
        val selected = EventSelection(event, checkNotNull(db.timelineDao().getEventById(event)).code, occurs)
        links.change(source, selected, links.preview(source, selected))
    }

    private suspend fun unlink(record: TemporalAttributeRecord) =
        links.change(links.choices(checkNotNull(record.characterId), record.code, live(record).revision).source, null)

    private suspend fun live(record: TemporalAttributeRecord) = checkNotNull(db.temporalRecordDao().record(record.code))
    private suspend fun basis(record: TemporalAttributeRecord) = checkNotNull(db.temporalRecordDao().basis(live(record).basisCode))
    private suspend fun date(record: TemporalAttributeRecord) = basis(record).let { Triple(it.year, it.month, it.day) }
    private suspend fun event(id: Long = war) = checkNotNull(db.timelineDao().getEventById(id))
    private suspend fun move(event: TimelineEvent, shift: Shift? = null) = writer.save(Draft(event, emptyList(), listOf(10)), shift)

    @Test fun recordsTakeTheEventDateAndMoveWithIt() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        val form = change("form", flame, 21, "Ignis", date = Date(1250))
        val seen = change("seen", witness, 20, "Guard", date = null)
        for (record in listOf(rank, form, seen)) link(record, war)

        assertEquals(1, listOf(rank, form, seen).map { basis(it).code }.distinct().size)
        assertEquals(Triple(1300, 5, 3), date(rank))
        // What happened at one event shares one before and after, so an item reads as settled right after another's change.
        val after = records.resolve(Target(flame, 21), Time.Occurrence(basis(rank).code, Phase.AFTER)) as Result.Determined
        assertEquals(Value.Text("Ignis"), after.value)

        assertEquals(3, move(event().copy(year = 1310, month = null, day = null)).movedRecords)
        assertEquals(Triple(1310, null, null), date(seen))
        assertEquals(0, move(event().copy(description = "Great war")).movedRecords)
        assertEquals(Value.NoRecord, (records.resolve(Target(flame, 20), Time.PeriodEnd("clock", Date(1305))) as Result.Determined).value)

        val later = db.timelineDao().insert(TimelineEvent(year = 1340, description = "Peace", universeId = 1, code = "peace"))
        db.timelineDao().insertEventNovelCrossRef(com.novelcharacter.app.data.model.TimelineEventNovelCrossRef(later, 10))
        val title = change("title", flame, 20, "Duke", date = null)
        link(title, later)
        val saved = move(event().copy(year = 1320), Shift(later = true, 10, listOf(10), 1))
        assertEquals(4, saved.movedRecords)
        assertEquals(Triple(1350, null, null), date(title))
    }

    @Test fun aCitationLeavesTheRecordAlone() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war, occurs = false)
        assertEquals(0, move(event().copy(year = 1310)).movedRecords)
        assertEquals(Triple(1200, null, null), date(rank))
        assertEquals(rank, live(rank))

        link(rank, war)
        assertNull(db.temporalRecordDao().eventReference(rank.code))
        assertEquals(Triple(1310, 5, 3), date(rank))
        link(rank, war, occurs = false)
        assertNull(db.temporalRecordDao().eventBasisOf(war))
        assertEquals(Triple(1310, 5, 3), date(rank))
    }

    @Test fun separatingOneCharacterKeepsTheOthersAndTheStatedOrder() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        val seen = change("seen", witness, 20, "Guard")
        link(rank, war)
        link(seen, war)
        val sameYear = change("later", flame, 21, "Ignis", date = Date(1300))
        records.createOrder("order", Time.Occurrence(basis(rank).code, Phase.AFTER), Time.Occurrence(basis(sameYear).code, Phase.BEFORE))

        unlink(rank)
        assertNotEquals(basis(rank).code, basis(seen).code)
        assertEquals(Triple(1300, 5, 3), date(rank))
        val before = records.resolve(Target(flame, 20), Time.Occurrence(basis(sameYear).code, Phase.BEFORE)) as Result.Determined
        assertEquals(Value.Text("Captain"), before.value)

        move(event().copy(year = 1290))
        assertEquals(Triple(1300, 5, 3), date(rank))
        assertEquals(Triple(1290, 5, 3), date(seen))
        records.correctBasisDate(records.planBasisDate(basis(rank).code, Date(1299)))
        assertEquals(Triple(1299, null, null), date(rank))
    }

    @Test fun anEventCannotMovePastAStatedOrder() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war)
        val fall = change("fall", flame, 21, "Ash", date = Date(1310))
        records.createOrder("order", Time.Occurrence(basis(rank).code, Phase.AFTER), Time.Occurrence(basis(fall).code, Phase.BEFORE))
        val proposed = event().copy(year = 1320)
        assertEquals(listOf(war), writer.orderConflicts(Draft(proposed, emptyList())).map { it.id })
        try {
            move(proposed)
            fail("The contradicting move must not be saved")
        } catch (blocked: TemporalEventTimes.OrderBlocked) {
            assertEquals(listOf(war), blocked.events.map { it.id })
        }
        assertEquals(1300, event().year)
        assertEquals(Triple(1300, 5, 3), date(rank))

        val early = change("early", flame, 21, "Spark", date = Date(1305))
        records.createOrder("order2", Time.Occurrence(basis(fall).code, Phase.AFTER),
            Time.Occurrence(change("last", flame, 20, "Ghost", date = Date(1330)).basisCode, Phase.BEFORE))
        records.createOrder("order3", Time.Occurrence(basis(early).code, Phase.AFTER), Time.Occurrence(basis(fall).code, Phase.BEFORE))
        val late = db.timelineDao().insert(TimelineEvent(year = 1400, description = "Late", universeId = 1, code = "late"))
        val source = links.choices(flame, early.code, 0).source
        try {
            links.preview(source, EventSelection(late, "late", occurs = true))
            fail("The contradicting link must be refused")
        } catch (_: TemporalEventTimes.OrderBlocked) {
            assertEquals(source, links.choices(flame, early.code, 0).source)
        }
    }

    @Test fun recordsStatedInSequenceCannotHappenAtOneEvent() = runBlocking {
        val rank = change("rank", flame, 20, "Captain", date = null)
        val next = change("next", flame, 21, "Ash", date = null)
        records.createOrder("order", Time.Occurrence(basis(rank).code, Phase.AFTER), Time.Occurrence(basis(next).code, Phase.BEFORE))
        link(rank, war)
        try {
            link(next, war)
            fail("One event cannot be before itself")
        } catch (_: TemporalEventTimes.OrderBlocked) {
            assertNotEquals(basis(rank).code, basis(next).code)
        }
        val same = change("same", flame, 21, "Ember", date = null)
        records.createOrder("copy", Time.Occurrence(basis(same).code, Phase.AFTER), Time.Occurrence(basis(next).code, Phase.BEFORE))
        link(same, war)
        assertEquals(basis(rank).code, basis(same).code)
        assertNotNull(records.backupSnapshot().also { it.requireValid() })
    }

    @Test fun theDateBelongsToTheEventWhileLinked() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war)
        try {
            records.planBasisDate(basis(rank).code, Date(1200))
            fail("The event owns this date")
        } catch (_: TemporalRecordRepository.OwnedByEvent) {
            assertEquals(Triple(1300, 5, 3), date(rank))
        }
        val entry = records.history(flame).single().entries.single()
        assertEquals("War", entry.timeOwner?.description)
        assertEquals("War", records.historyTimeEvidence(flame).bases.single().owner?.description)
        assertEquals(listOf(rank.code), records.recordsReferencing(war).map { it.source.record.code })
    }

    @Test fun aRecordWithoutACalendarAsksForOne() = runBlocking {
        val unread = change("unread", flame, 20, "Captain", date = null, calendar = null)
        link(unread, war)
        assertEquals("clock", basis(unread).calendarCode)
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Unbound))
        val siege = db.timelineDao().insert(TimelineEvent(year = 1301, description = "Siege", universeId = 1, code = "siege"))
        val second = change("second", flame, 21, "Ash", date = null, calendar = null)
        try {
            link(second, siege)
            fail("The event's numbers have no calendar to be read in")
        } catch (_: TemporalEventTimes.CalendarNeeded) {
            assertNull(basis(second).year)
        }
    }

    @Test fun deletingKeepsTheDateAndRestoringLinksAgainUnlessCorrected() = runBlocking {
        val trash = TrashRepository(db)
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war)
        assertEquals(1, writer.datedRecords(war))
        writer.delete(event())
        assertEquals(Triple(1300, 5, 3), date(rank))
        suspend fun restored(): Long {
            assertNotNull(trash.restoreSnapshot(db.trashSnapshotDao().getOperationsOldestFirst().last()
                .let { db.trashSnapshotDao().getByOperation(it.opKey, -1) }.single().id))
            return checkNotNull(db.timelineDao().getEventByCode("war")).id
        }
        war = restored()
        assertEquals(1, move(event().copy(year = 1305)).movedRecords)
        assertEquals(Triple(1305, 5, 3), date(rank))

        writer.delete(event())
        records.correctBasisDate(records.planBasisDate(basis(rank).code, Date(1111)))
        war = restored()
        assertNull(db.temporalRecordDao().eventBasisOf(war))
        assertEquals(Triple(1111, null, null), date(rank))
    }

    @Test fun aChangeWrittenAtAnEventSharesItsTime() = runBlocking {
        fun draft(scope: TemporalRecordRepository.ChangeScope, point: TemporalRecordRepository.EventPoint, field: FieldDefinition, value: String) =
            ChangeDraft(UUID.randomUUID(), scope, "clock", true, Date(1300, 5, 3),
                listOf(ChangeField(field, Value.Text(value), before = Value.Text("Before"))), point)
        suspend fun field(id: Long) = checkNotNull(db.fieldDefinitionDao().getFieldById(id))
        suspend fun point() = records.eventPoints(flame).single { it.event.id == war }
        val first = records.planChange(draft(checkNotNull(records.changeContext(flame)).scope, point(), field(20), "Captain"))
        val created = records.createChange(first)
        assertEquals(created, records.createChange(first))
        assertNotNull(point().basis)
        val second = records.createChange(records.planChange(
            draft(checkNotNull(records.changeContext(witness)).scope, point(), field(20), "Guard")))
        assertEquals(created.first().basisCode, second.first().basisCode)
        assertEquals(4, move(event().copy(year = 1310)).movedRecords)

        val stale = records.planChange(draft(checkNotNull(records.changeContext(flame)).scope, point().let {
            it.copy(event = it.event.copy(year = 1300)) }.let { it.copy(event = event()) }, field(21), "Ash").copy(date = Date(1310, 5, 3)))
        move(event().copy(year = 1311))
        try {
            records.createChange(stale)
            fail("The event moved after the review")
        } catch (_: TemporalRecordRepository.ConcurrentEdit) {
            assertEquals(4, records.recordsReferencing(war).size)
        }
    }

    @Test fun filesCarryTheLinkAndMoveTheRecords() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war)
        XSSFWorkbook().use { book ->
            ExcelExporter(context, db).populateWorkbook(book, includeTemporalBackup = true)
            assertEquals("TemporalBackup/6", book.getSheet("시점 기록 백업").getRow(0).getCell(0).stringCellValue)
            val sheet = book.getSheet("사건 연표")
            val rows = (0..sheet.lastRowNum).mapNotNull(sheet::getRow)
            val year = rows.firstNotNullOf { row -> row.firstOrNull { it.toString() == "연도" } }.columnIndex
            rows.first { row -> row.any { it.toString() == "War" } }.getCell(year).setCellValue("1315")
            val result = ExcelImportService(db, context).importAll(DomImportWorkbook(book))
            assertTrue(result.errors.toString(), result.errors.isEmpty())
            assertEquals(1315, event().year)
            assertEquals(Triple(1315, 5, 3), date(rank))
        }
        val snapshot = records.backupSnapshot()
        val other = database()
        try {
            world(other)
            val copy = other.timelineDao().insert(event().copy(id = 77))
            TemporalRecordRepository(other).restoreBackup(snapshot)
            TemporalRecordRepository(other).restoreBackup(snapshot)
            assertEquals(snapshot, TemporalRecordRepository(other).backupSnapshot())
            assertEquals(copy, other.temporalRecordDao().allEventBases().single().eventId)
        } finally { other.close() }
    }

    @Test fun aFileThatContradictsAStatedOrderLeavesTheEventWhereItWas() = runBlocking {
        val rank = change("rank", flame, 20, "Captain")
        link(rank, war)
        val fall = change("fall", flame, 21, "Ash", date = Date(1310))
        records.createOrder("order", Time.Occurrence(basis(rank).code, Phase.AFTER), Time.Occurrence(basis(fall).code, Phase.BEFORE))
        db.timelineDao().update(event().copy(year = 1320, description = "Renamed war"))
        assertEquals(listOf(war), TemporalEventTimes(db).followOrRevert().map { it.id })
        assertEquals("Renamed war", event().description)
        assertEquals(1300, event().year)
        assertEquals(Triple(1300, 5, 3), date(rank))
    }
}
