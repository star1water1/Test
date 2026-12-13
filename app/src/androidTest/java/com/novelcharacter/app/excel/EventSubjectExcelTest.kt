package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineCharacterCrossRef
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EventSubjectExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setUp() = runBlocking { db = seeded() }
    @After fun close() = db.close()

    private fun empty() = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()

    private suspend fun seeded() = empty().also { db ->
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.characterDao().insert(Character(id = 1, name = "Victim", novelId = 10, code = "victim"))
        db.characterDao().insert(Character(id = 2, name = "Witness", novelId = 10, code = "witness"))
        db.timelineDao().insert(TimelineEvent(id = 5, year = 1300, month = 5, day = 3, description = "Fall",
            eventType = TimelineEvent.TYPE_DEATH, universeId = 1, code = "fall"))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(5, 1, true))
        db.timelineDao().insertCrossRef(TimelineCharacterCrossRef(5, 2, null))
        db.characterStateChangeDao().insert(CharacterStateChange(characterId = 1, year = 1300, month = 5, day = 3,
            fieldKey = "__death", newValue = "1300", code = "death-record"))
    }

    private suspend fun exported(edit: (Sheet) -> Unit = {}): XSSFWorkbook = XSSFWorkbook().also {
        ExcelExporter(context, db).populateWorkbook(it)
        edit(it.getSheet("사건 연표"))
    }

    private fun Sheet.header() = (0..lastRowNum).mapNotNull(::getRow).first { row -> row.any { it.toString() == EventSubjectColumn.HEADER } }
    private fun Sheet.column(name: String) = header().first { it.toString() == name }.columnIndex
    private fun Sheet.fall(): Row = (header().rowNum + 1..lastRowNum).mapNotNull(::getRow).first { row -> row.any { it.toString() == "Fall" } }
    private fun Sheet.put(name: String, value: String) {
        val column = column(name)
        (fall().getCell(column) ?: fall().createCell(column)).setCellValue(value)
    }

    private suspend fun import(target: AppDatabase, book: XSSFWorkbook, strategy: ImportStrategy = ImportStrategy.MERGE): ImportResult {
        val file = java.io.File.createTempFile("event-subjects", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { book.write(it) }
            return StreamingImportWorkbook(file).use { ExcelImportService(target, context).importAll(it, strategy = strategy) }
        } finally { file.delete() }
    }

    private suspend fun subjects(target: AppDatabase = db): Map<String, Boolean?> {
        val names = target.characterDao().getAllCharactersList().associate { it.id to it.name }
        return target.timelineDao().getAllCrossRefs().associate { names.getValue(it.characterId) to it.isSubject }
    }

    private suspend fun deathYears(target: AppDatabase = db): Map<String, Int> {
        val names = target.characterDao().getAllCharactersList().associate { it.id to it.name }
        return target.characterStateChangeDao().getAllChangesList().filter { it.fieldKey == "__death" }
            .associate { names.getValue(it.characterId) to it.year }
    }

    @Test fun aFullFileCarriesEveryDecisionToAnotherDevice() = runBlocking {
        val book = exported()
        assertEquals("Victim, Witness(미확인)", book.getSheet("사건 연표").let { it.fall().getCell(it.column(EventSubjectColumn.HEADER)).toString() })
        val other = empty()
        try {
            import(other, book)
            assertEquals(mapOf("Victim" to true, "Witness" to null), subjects(other))
            assertEquals(mapOf("Victim" to 1300), deathYears(other))
        } finally { other.close() }
    }

    @Test fun theColumnMovesOnlyTheNamedSubject() = runBlocking {
        val result = import(db, exported { it.put("연도", "1310"); it.put(EventSubjectColumn.HEADER, "Victim") })
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(mapOf("Victim" to true, "Witness" to false), subjects())
        assertNull(deathYears()["Witness"])
    }

    @Test fun aFileWithoutTheColumnKeepsWhatWasDecided() = runBlocking {
        db.timelineDao().replaceEventParticipants(5, listOf(TimelineCharacterCrossRef(5, 1, true), TimelineCharacterCrossRef(5, 2, false)))
        import(db, exported { sheet -> sheet.header().getCell(sheet.column(EventSubjectColumn.HEADER)).setCellValue("메모") })
        assertEquals(mapOf("Victim" to true, "Witness" to false), subjects())
        assertEquals(mapOf("Victim" to 1300), deathYears())
    }

    @Test fun anOldFileDecidesByDatesAndReportsTheRest() = runBlocking {
        val book = exported { sheet -> sheet.header().getCell(sheet.column(EventSubjectColumn.HEADER)).setCellValue("메모") }
        val other = empty()
        try {
            val result = import(other, book)
            assertEquals(mapOf("Victim" to true, "Witness" to null), subjects(other))
            assertEquals(mapOf("Victim" to 1300), deathYears(other))
            assertTrue(result.warnings.toString(), result.warnings.any { "누가 태어나거나 사망했는지" in it })
        } finally { other.close() }
    }

    @Test fun anUnknownNameIsReportedAndChangesNoDecision() = runBlocking {
        val result = import(db, exported { it.put(EventSubjectColumn.HEADER, "Stranger") })
        assertTrue(result.warnings.toString(), result.warnings.any { "Stranger" in it })
        assertEquals(mapOf("Victim" to true, "Witness" to null), subjects())
    }

    /** Something recorded at the event and stated to come before 1310, so the event cannot move past that. */
    private suspend fun keepFallBefore1310() {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 20, universeId = 1, key = "rank", name = "Rank", type = "TEXT"))
        val records = TemporalRecordRepository(db)
        records.applyNovelCalendar(records.planNovelCalendar(10, CalendarSelection.Create(TemporalCalendar("clock", "Clock"))))
        for ((code, year) in listOf("at" to 1300, "later" to 1310)) records.create(code, Target(2, 20), Kind.CHANGE,
            Content(Time.NewOccurrence("basis-$code", "clock", Date(year), Phase.AFTER), Value.Text(code)))
        val links = TemporalEventReferenceRepository(db)
        val source = links.choices(2, "at", checkNotNull(db.temporalRecordDao().record("at")).revision).source
        val selected = EventSelection(5, "fall", true)
        links.change(source, selected, links.preview(source, selected))
        val basis = checkNotNull(db.temporalRecordDao().record("at")).basisCode
        records.createOrder("order", Time.Occurrence(basis, Phase.AFTER), Time.Occurrence("basis-later", Phase.BEFORE))
    }

    private fun XSSFWorkbook.drop(sheet: String) = removeSheetAt(getSheetIndex(sheet))
    private suspend fun fallYear() = checkNotNull(db.timelineDao().getEventById(5)).year

    @Test fun aRefusedMoveLeavesTheSubjectsDateToo() = runBlocking {
        keepFallBefore1310()
        val result = import(db, exported { it.put("연도", "1320"); it.put(EventSubjectColumn.HEADER, "Victim, Witness") }.also { it.drop("캐릭터 상태변화") })
        assertTrue(result.errors.toString(), result.errors.isEmpty())
        assertEquals(1300, fallYear())
        // The one who already died here stays, and the one named just now dies on the date the event kept.
        assertEquals(mapOf("Victim" to 1300, "Witness" to 1300), deathYears())
        assertEquals(1, result.warnings.count { "원래 날짜를 유지했습니다" in it })
    }

    @Test fun anAcceptedMoveStillTakesTheSubjectAlong() = runBlocking {
        keepFallBefore1310()
        import(db, exported { it.put("연도", "1305") }.also { it.drop("캐릭터 상태변화") })
        assertEquals(1305, fallYear())
        assertEquals(mapOf("Victim" to 1305), deathYears())
    }

    @Test fun aDateTheFileStatesItselfIsKeptAndTheDifferenceReported() = runBlocking {
        keepFallBefore1310()
        val book = exported { it.put("연도", "1320") }
        val sheet = book.getSheet("캐릭터 상태변화")
        val rows = (0..sheet.lastRowNum).mapNotNull(sheet::getRow)
        val header = rows.first { row -> row.any { it.toString() == "필드키" } }
        val death = rows.first { row -> row.any { it.toString() == "__death" } }
        for (name in listOf("연도", "새 값")) death.getCell(header.first { it.toString() == name }.columnIndex).setCellValue("1320")
        val result = import(db, book)
        assertEquals(1300, fallYear())
        assertEquals(mapOf("Victim" to 1320), deathYears())
        assertTrue(result.warnings.toString(), result.warnings.any { "Victim" in it && "1300" in it && "1320" in it })
    }
}
