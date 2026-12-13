package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalEventBasis
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.CharacterRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TrashRepository
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** A backup is brought back into the app it was made in, after the author went on working. */
@RunWith(AndroidJUnit4::class)
class TemporalRestoreTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private lateinit var repo: TemporalRecordRepository
    private lateinit var flame: Target
    private val dao get() = db.temporalRecordDao()

    @Before fun setUp() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        repo = TemporalRecordRepository(db)
        flame = Target(
            db.characterDao().insert(Character(name = "Flame", code = "flame")),
            db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "rank", name = "Rank", type = "TEXT"))
        )
        repo.registerCalendar(TemporalCalendar("local", "Imperial"))
        // The oath happened at an event of 1300, before the fall.
        val war = db.timelineDao().insert(TimelineEvent(year = 1300, description = "War", code = "war"))
        record("oath", flame, dated("oath-time", 1300), "Squire")
        dao.putEventBasis(TemporalEventBasis("oath-time", war, "war"))
        record("fall", flame, dated("fall-time", 1310), "Exile")
        repo.createOrder("oath-fall", at("oath-time", Phase.AFTER), at("fall-time", Phase.BEFORE))
        Unit
    }

    @After fun close() = db.close()

    @Test fun mergingReturnsWhatTheBackupHoldsAndKeepsWhatWasRecordedSince() = runBlocking {
        val backup = export()
        repo.correct("oath", 0, Content(at("oath-time"), Value.Text("Knight"), "rewritten"))
        val event = checkNotNull(db.timelineDao().getEventByCode("war"))
        repo.withdraw("fall", 0)
        record("return", flame, dated("return-time", 1320), "Captain")
        repo.createOrder("fall-return", at("fall-time", Phase.AFTER), at("return-time", Phase.BEFORE))

        val result = restore(backup, ImportStrategy.MERGE)
        assertEquals(result.errors.toString(), 0, result.errors.size)
        assertEquals(0, result.newTemporalRecords)
        assertEquals(2, result.updatedTemporalRecords)
        assertEquals("Squire", dao.record("oath")?.rawText)
        assertEquals("", dao.record("oath")?.note)
        assertEquals(2L, dao.record("oath")?.revision)
        assertFalse(checkNotNull(dao.record("fall")).withdrawn)
        assertEquals("Captain", dao.record("return")?.rawText)
        assertFalse(checkNotNull(dao.orderLink("fall-return")).withdrawn)
        assertEquals(event.id, dao.eventBasis("oath-time")?.eventId)

        val settled = repo.backupSnapshot()
        assertEquals(0, restore(backup, ImportStrategy.MERGE).updatedTemporalRecords)
        assertEquals(settled, repo.backupSnapshot())
    }

    @Test fun oneYearEndWrittenOnBothSidesBecomesOne() = runBlocking {
        record("bell", flame, Time.PeriodEnd("local", Date(1305)), "Guard")
        val end = checkNotNull(dao.record("bell")).basisCode
        val backup = export()
        dao.deleteRecord("bell")
        dao.deleteBasis(end)
        record("toll", flame, Time.PeriodEnd("local", Date(1305)), "Warden")
        val own = checkNotNull(dao.record("toll")).basisCode
        repo.createOrder("toll-fall", Time.PeriodEnd("local", Date(1305)), at("fall-time", Phase.BEFORE))
        assertTrue(own != end)

        assertEquals(1, restore(backup, ImportStrategy.MERGE).newTemporalRecords)
        assertEquals(end, dao.record("bell")?.basisCode)
        assertEquals(end, dao.record("toll")?.basisCode)
        assertEquals(end, dao.orderLink("toll-fall")?.earlierBasisCode)
        assertFalse(checkNotNull(dao.orderLink("toll-fall")).withdrawn)
        assertNull(dao.basis(own))
    }

    @Test fun anOrderTheReturningDatesContradictIsReleasedAndReported() = runBlocking {
        val backup = export()
        repo.correctBasisDate(repo.planBasisDate("fall-time", Date(1330)))
        record("return", flame, dated("return-time", 1320), "Captain")
        repo.createOrder("return-fall", at("return-time", Phase.AFTER), at("fall-time", Phase.BEFORE))

        val result = restore(backup, ImportStrategy.MERGE)
        assertEquals(1310, dao.basis("fall-time")?.year)
        assertTrue(checkNotNull(dao.orderLink("return-fall")).withdrawn)
        assertFalse(checkNotNull(dao.orderLink("oath-fall")).withdrawn)
        assertTrue(result.warnings.toString(), result.warnings.any { "앞뒤 순서 1건" in it })
    }

    @Test fun replacingLeavesOnlyTheBackupAndWhatTheTrashStillNeeds() = runBlocking {
        val backup = export()
        val expected = repo.backupSnapshot()
        val ash = Target(db.characterDao().insert(Character(name = "Ash", code = "ash")), flame.fieldId)
        record("ember", ash, dated("ember-time", 1290), "Scout")
        val smoke = Target(db.characterDao().insert(Character(name = "Smoke", code = "smoke")), flame.fieldId)
        record("haze", smoke, dated("haze-time", 1291), "Spy")
        CharacterRepository(db, db.characterDao(), db.characterFieldValueDao(), db.characterStateChangeDao(),
            db.characterTagDao(), db.characterRelationshipDao(), db.nameBankDao())
            .deleteCharacter(checkNotNull(db.characterDao().getCharacterByCode("smoke")))
        repo.correct("oath", 0, Content(at("oath-time"), Value.Text("Knight")))

        val result = restore(backup, ImportStrategy.OVERWRITE)
        assertTrue(result.warnings.toString(), result.warnings.none { "시점 기록" in it })
        assertNull(db.characterDao().getCharacterByCode("ash"))
        assertNull(dao.record("ember"))
        assertNull(dao.basis("ember-time"))
        val after = repo.backupSnapshot()
        assertEquals(expected.records, after.records.filter { it.fact.code != "haze" })
        assertEquals(expected.order, after.order)
        assertEquals(expected.eventBases, after.eventBases)

        val operation = db.trashSnapshotDao().getOperationsOldestFirst().single().opKey
        assertTrue(TrashRepository(db).restoreOperation(operation).failed.isEmpty())
        assertNotNull(dao.record("haze")?.characterId)
    }

    private fun dated(code: String, year: Int) = Time.NewOccurrence(code, "local", Date(year), Phase.AFTER)
    private fun at(code: String, phase: Phase = Phase.AFTER) = Time.Occurrence(code, phase)

    private suspend fun record(code: String, target: Target, time: Time, value: String) =
        repo.create(code, target, Kind.CHANGE, Content(time, Value.Text(value)))

    private suspend fun export() = XSSFWorkbook().also { ExcelExporter(context, db).populateWorkbook(it) }

    private suspend fun restore(book: XSSFWorkbook, strategy: ImportStrategy): ImportResult {
        val service = ExcelImportService(db, context)
        val workbook = DomImportWorkbook(book)
        val preview = checkNotNull(service.analyzeTemporalBackup(workbook))
        assertEquals(preview.inBackup, preview.newCount + preview.updateCount + preview.unchangedCount)
        return service.importAll(workbook, strategy = strategy, restoreTemporalBackup = true)
    }
}
