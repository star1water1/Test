package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.repository.TemporalEventTimes
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.excel.TemporalRecordSheet.Column
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Row
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The record sheet through real exports and imports: edit, merge, conflict, new rows, and the move to an empty app. */
@RunWith(AndroidJUnit4::class)
class TemporalRecordExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun anUneditedFileChangesNothingEvenAfterTheAppMovedOn() = inApp { db, repo ->
        val book = export(db)
        repo.correct("hair-after", 0, Content(Time.Occurrence("dye", Phase.AFTER), Value.Text("갈색")))
        val expected = repo.backupSnapshot()
        val preview = service(db).analyzeAll(DomImportWorkbook(book))
        assertFalse(checkNotNull(preview.temporal).needsDecision)
        val category = preview.categories.single { it.key == "temporalRecords" }
        assertEquals(listOf(0, 0, 4, 0), listOf(category.newCount, category.updateCount, category.unchangedCount, category.skippedCount))
        val result = service(db).importAll(DomImportWorkbook(book))
        assertEquals(expected, repo.backupSnapshot())
        assertEquals(0, result.newTemporalRecords + result.updatedTemporalRecords)
        assertTrue(result.warnings.toString(), result.warnings.none { "시점 기록" in it })
    }

    @Test fun editedCellsReachTheirRecordsAndADateMovesEverythingOfThatTime() = inApp { db, repo ->
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        sheet.record("hair-after").set(Column.VALUE, "백금발").set(Column.NOTE, "염색")
        sheet.record("hair-before").set(Column.YEAR, "1302").set(Column.MONTH, "5")
        sheet.record("name-1310").set(Column.LAST_NAME, "에버하르트").set(Column.YEAR, "1311")
        sheet.record("eye").set(Column.STATUS, "철회")
        val preview = checkNotNull(service(db).analyzeAll(DomImportWorkbook(book)).temporal)
        assertFalse(preview.needsDecision)
        assertEquals(4, preview.updatedRows)

        val result = service(db).importAll(DomImportWorkbook(book))
        assertEquals(result.errors.toString(), 4, result.updatedTemporalRecords)
        val dao = db.temporalRecordDao()
        val hair = checkNotNull(dao.record("hair-after"))
        assertEquals("백금발" to "염색", hair.rawText to hair.note)
        assertEquals(listOf(1302, 5, null), checkNotNull(dao.basis("dye")).let { listOf(it.year, it.month, it.day) })
        val name = checkNotNull(dao.record("name-1310"))
        assertEquals(TemporalName("시엘", "에버하르트", "시엘").encode(), name.rawText)
        assertEquals(1311, dao.basis(name.basisCode)?.year)
        assertTrue(checkNotNull(dao.record("eye")).withdrawn)

        // The same file again asks for what is already so.
        val settled = repo.backupSnapshot()
        service(db).importAll(DomImportWorkbook(book))
        assertEquals(settled, repo.backupSnapshot())
    }

    @Test fun conflictsWaitForTheAuthorAndOnlyTheChosenOnesAreWritten() = inApp { db, repo ->
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        sheet.record("hair-after").set(Column.VALUE, "백금발").set(Column.YEAR, "1305")
        repo.correct("hair-after", 0, Content(Time.Occurrence("dye", Phase.AFTER), Value.Text("갈색")))
        repo.correctBasisDate(repo.planBasisDate("dye", Date(1299)))
        val review = checkNotNull(service(db).analyzeAll(DomImportWorkbook(book)).temporal)
        assertEquals(listOf("갈색" to "백금발", "1299년" to "1305년"), review.conflicts.map { it.app to it.file })
        assertEquals(2, review.conflicts.last().records)

        val held = service(db).importAll(DomImportWorkbook(book))
        assertEquals(2, held.warnings.count { it.startsWith("시점 기록 보류") })
        assertEquals("갈색", db.temporalRecordDao().record("hair-after")?.rawText)
        assertEquals(1299, db.temporalRecordDao().basis("dye")?.year)

        service(db).importAll(DomImportWorkbook(book),
            temporalChoices = TemporalSheetImport.Choices(accepted = setOf(review.conflicts.last())))
        assertEquals("갈색", db.temporalRecordDao().record("hair-after")?.rawText)
        assertEquals(1305, db.temporalRecordDao().basis("dye")?.year)
    }

    @Test fun newRowsBecomeRecordsOnceAndRowsOfOneDateShareTheirTime() = inApp { db, repo ->
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "머리색", Column.YEAR to "1320", Column.VALUE to "검정", Column.AT to "직전", Column.KIND to "값 확인")
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "머리색", Column.YEAR to "1320", Column.VALUE to "은발")
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "이름", Column.YEAR to "1320", Column.VALUE to "아를레트")
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "눈색", Column.TIME_CODE to "dye", Column.YEAR to "1300", Column.VALUE to "청색")
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "눈색", Column.YEAR to "1330", Column.KIND to "값 확인", Column.STATE to "미상")
        sheet.add(Column.CHARACTER to "없는 사람", Column.ITEM to "눈색", Column.VALUE to "청색")
        sheet.add(Column.CHARACTER to "시엘", Column.ITEM to "눈색", Column.CALENDAR to "왕국력", Column.YEAR to "1", Column.VALUE to "청색")
        val before = db.temporalRecordDao().allRecords().map { it.code }.toSet()
        val result = service(db).importAll(DomImportWorkbook(book))
        assertEquals(5, result.newTemporalRecords)
        assertEquals(result.errors.toString(), 2, result.errors.count { it.startsWith("시점 기록 행") })
        val added = db.temporalRecordDao().allRecords().filter { it.code !in before }
        val change = added.filter { it.rawText in setOf("검정", "은발") || it.fieldKeyAtCreation == "__name" }
        assertEquals(3, change.size)
        assertEquals(1, change.map { it.basisCode }.distinct().size)
        assertEquals("dye", added.single { it.rawText == "청색" }.basisCode)
        assertEquals("cal", db.temporalRecordDao().basis(change.first().basisCode)?.calendarCode)

        val stored = repo.backupSnapshot()
        assertEquals(0, service(db).importAll(DomImportWorkbook(book)).newTemporalRecords)
        assertEquals(stored, repo.backupSnapshot())
    }

    @Test fun datesOfAnEventComeFromTheTimelineSheet() = inApp { db, repo ->
        val novelId = checkNotNull(db.novelDao().getNovelByCode("work")).id
        val event = TimelineEvent(year = 1300, description = "화재", code = "fire")
        val eventId = db.timelineDao().insert(event)
        TemporalEventTimes(db).occurAt(checkNotNull(db.temporalRecordDao().basis("dye")), event.copy(id = eventId), "fire", "cal")
        assertNotEquals(0L, novelId)
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        assertEquals("화재", sheet.record("hair-after").text(Column.EVENT))
        sheet.record("hair-after").set(Column.YEAR, "1304")
        val refused = service(db).importAll(DomImportWorkbook(book))
        assertTrue(refused.errors.single { it.startsWith("시점 기록 행") }.contains("사건 연표"))
        assertEquals(1300, db.temporalRecordDao().basis("dye")?.year)

        val timeline = book.getSheet("사건 연표")
        val year = timeline.getRow(0).first { it.stringCellValue == "연도" }.columnIndex
        timeline.getRow(1).getCell(year).setCellValue(1304.0)
        val moved = service(db).importAll(DomImportWorkbook(book))
        assertEquals(moved.errors.toString(), 0, moved.errors.count { it.startsWith("시점 기록 행") })
        assertEquals(1304, db.temporalRecordDao().basis("dye")?.year)
    }

    @Test fun datesThatPassOneAnotherAreJudgedTogether() = inApp { db, repo ->
        repo.create("eye-later", target(db, "eye"), Kind.CHANGE, Content(Time.NewOccurrence("later", "cal", Date(1305), Phase.AFTER), Value.Text("적색")))
        repo.createOrder("order", Time.Occurrence("dye", Phase.AFTER), Time.Occurrence("later", Phase.BEFORE))
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        sheet.record("hair-after").set(Column.YEAR, "1310")
        val refused = service(db).importAll(DomImportWorkbook(book))
        assertTrue(refused.errors.any { "앞뒤 순서" in it })
        assertEquals(1300, db.temporalRecordDao().basis("dye")?.year)
        sheet.record("eye-later").set(Column.YEAR, "1320")
        assertEquals(2, service(db).importAll(DomImportWorkbook(book)).updatedTemporalRecords)
        assertEquals(1310 to 1320, db.temporalRecordDao().basis("dye")?.year to db.temporalRecordDao().basis("later")?.year)
    }

    @Test fun anEmptyAppTakesTheWholeHistoryOnlyWhenAskedTo() = inApp { db, repo ->
        val book = export(db)
        book.getSheet(TemporalRecordSheet.NAME).record("hair-after").set(Column.VALUE, "백금발")
        val expected = repo.backupSnapshot()
        withDatabase { fresh ->
            val review = checkNotNull(service(fresh).analyzeAll(DomImportWorkbook(book)).temporal)
            assertTrue(review.needsDecision)
            assertEquals(4 to 1, review.restorable to review.requests.size)
            service(fresh).importAll(DomImportWorkbook(book))
            assertTrue(fresh.temporalRecordDao().allRecords().isEmpty())
            val result = service(fresh).importAll(DomImportWorkbook(book), temporalChoices = TemporalSheetImport.Choices(restoreAll = true))
            assertEquals(result.warnings.toString(), 4 to 1, result.newTemporalRecords to result.updatedTemporalRecords)
            val restored = TemporalRecordRepository(fresh).backupSnapshot()
            assertEquals(expected.bases to expected.order, restored.bases to restored.order)
            assertEquals("백금발", fresh.temporalRecordDao().record("hair-after")?.rawText)
        }
        // A file without the characters cannot place their records, and says so instead of failing.
        val partial = XSSFWorkbook()
        ExcelExporter(context, db).populateWorkbook(partial, ExportOptions(universes = false, novels = false, characters = false))
        withDatabase { fresh ->
            val result = service(fresh).importAll(DomImportWorkbook(partial), temporalChoices = TemporalSheetImport.Choices(restoreAll = true))
            assertTrue(fresh.temporalRecordDao().allRecords().isEmpty())
            assertTrue(result.warnings.any { "시점 기록 전체를 넣지 않았습니다" in it })
        }
    }

    @Test fun aDamagedBaseAsksAboutEveryDifferenceAndAMissingCodeColumnStopsTheSheet() = inApp { db, _ ->
        val book = export(db)
        val sheet = book.getSheet(TemporalRecordSheet.NAME)
        sheet.record("hair-after").set(Column.VALUE, "백금발")
        val backup = book.getSheet(TemporalBackupSheet.NAME)
        backup.getRow(0).getCell(1).setCellValue("broken")
        val review = checkNotNull(service(db).analyzeAll(DomImportWorkbook(book)).temporal)
        assertEquals(listOf("백금발"), review.conflicts.map { it.file })
        assertTrue(review.requests.isEmpty())

        val code = Column.CODE.ordinal
        sheet.forEach { row -> row.getCell(code)?.let(row::removeCell) }
        assertTrue(service(db).analyzeAll(DomImportWorkbook(book)).categories.single { it.key == "temporalRecords" }.details.any { "'코드' 열이 없어" in it })
        val result = service(db).importAll(DomImportWorkbook(book))
        assertTrue(result.errors.any { "'코드' 열이 없어" in it })
        assertEquals(4, db.temporalRecordDao().allRecords().size)
    }

    @Test fun overwritingKeepsTheCharactersThatRecordsBelongTo() = inApp { db, repo ->
        val book = export(db)
        val expected = repo.backupSnapshot()
        val character = checkNotNull(db.characterDao().getCharacterByCode("ciel"))
        val result = service(db).importAll(DomImportWorkbook(book), strategy = ImportStrategy.OVERWRITE)
        assertEquals(expected, repo.backupSnapshot())
        assertEquals(character.id, db.characterDao().getCharacterByCode("ciel")?.id)
        assertTrue(result.warnings.any { "기존 캐릭터를 삭제하지 않고" in it && "시점 기록" in it })
        assertNotNull(db.temporalRecordDao().novelCalendar(checkNotNull(character.novelId)))
        assertNull(db.temporalRecordDao().allRecords().firstOrNull { it.characterId == null || (it.aspect.reservedKey == null && it.fieldDefinitionId == null) })
    }

    private fun service(db: AppDatabase) = ExcelImportService(db, context)

    private suspend fun export(db: AppDatabase) = XSSFWorkbook().also { ExcelExporter(context, db).populateWorkbook(it) }

    private fun Sheet.record(code: String): Row = first { it.getCell(Column.CODE.ordinal)?.stringCellValue == code }

    private fun Row.text(column: Column) = getCell(column.ordinal)?.stringCellValue.orEmpty()

    private fun Row.set(column: Column, text: String) = apply {
        (getCell(column.ordinal) ?: createCell(column.ordinal)).setCellValue(text)
    }

    private fun Sheet.add(vararg cells: Pair<Column, String>) {
        val row = createRow(lastRowNum + 1)
        for ((column, text) in cells) row.set(column, text)
    }

    private suspend fun target(db: AppDatabase, key: String) = Target(
        checkNotNull(db.characterDao().getCharacterByCode("ciel")).id,
        db.fieldDefinitionDao().getAllFieldsAllTypes().single { it.key == key }.id
    )

    private fun inApp(test: suspend (AppDatabase, TemporalRecordRepository) -> Unit) = runBlocking {
        withDatabase { db ->
            val novelId = db.novelDao().insert(Novel(title = "작품", code = "work"))
            val characterId = db.characterDao().insert(Character(name = "시엘", code = "ciel", novelId = novelId))
            for ((key, name) in listOf("hair" to "머리색", "eye" to "눈색")) {
                db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = key, name = name, type = FieldType.TEXT.name))
            }
            val repo = TemporalRecordRepository(db)
            repo.registerCalendar(TemporalCalendar("cal", "제국력"))
            repo.applyNovelCalendar(repo.planNovelCalendar(novelId, CalendarSelection.Existing("cal")))
            repo.create("hair-before", target(db, "hair"), Kind.OBSERVATION, Content(Time.NewOccurrence("dye", "cal", Date(1300), Phase.BEFORE), Value.Text("검정")))
            repo.create("hair-after", target(db, "hair"), Kind.CHANGE, Content(Time.Occurrence("dye", Phase.AFTER), Value.Text("금발")))
            repo.create("eye", target(db, "eye"), Kind.OBSERVATION, Content(Time.PeriodEnd("cal", Date(1301)), Value.Text("녹색")))
            repo.create("name-1310", Target(characterId, TemporalSubject.NAME), Kind.OBSERVATION,
                Content(Time.PeriodEnd("cal", Date(1310)), Value.Text(TemporalName("시엘", "라인", "시엘").encode())))
            test(db, repo)
        }
    }

    private suspend fun withDatabase(action: suspend (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { action(db) } finally { db.close() }
    }
}
