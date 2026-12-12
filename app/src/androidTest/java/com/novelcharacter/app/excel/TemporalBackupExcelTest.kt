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
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository
import com.novelcharacter.app.data.repository.TemporalEventReferenceRepository.EventSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TemporalRecordRepository.CalendarSelection
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Content
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Target
import com.novelcharacter.app.data.repository.TemporalRecordRepository.Time
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TemporalBackupExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun nativeWorkbookRestoresLongOriginalsAndOrdinaryImportLeavesThemAlone() = runBlocking {
        withDatabase { source ->
            val repo = seed(source, bindWork = true)
            XSSFWorkbook().use { workbook ->
                val before = repo.backupSnapshot()
                TemporalBackupSheet.write(workbook, before)
                assertEquals("TemporalBackup/2", workbook.getSheet(TemporalBackupSheet.NAME).getRow(0).getCell(0).stringCellValue)
                assertEquals(before, TemporalBackupSheet.read(DomImportWorkbook(workbook)))
            }
            val event = TimelineEvent(year = 4, description = "Disappearance", code = "disappearance-backup")
            val eventId = source.timelineDao().insert(event)
            val character = checkNotNull(source.characterDao().getCharacterByCode("flame-backup"))
            val references = TemporalEventReferenceRepository(source)
            references.change(references.choices(character.id, "ignis", 0).source, EventSelection(eventId, event.code))
            val expected = repo.backupSnapshot()
            val file = File.createTempFile("temporal-backup", ".xlsx", context.cacheDir)
            try {
                XSSFWorkbook().use { workbook ->
                    ExcelExporter(context, source).populateWorkbook(workbook, includeTemporalBackup = true)
                    val backup = workbook.getSheet(TemporalBackupSheet.NAME)
                    assertTrue(workbook.isSheetHidden(workbook.getSheetIndex(backup)))
                    assertEquals("TemporalBackup/3", backup.getRow(0).getCell(0).stringCellValue)
                    assertTrue(backup.lastRowNum > 1)
                    assertEquals(expected, TemporalBackupSheet.read(DomImportWorkbook(workbook)))
                    file.outputStream().use(workbook::write)
                }
                withDatabase { restored ->
                    restored.novelDao().insert(Novel(title = "Unrelated work", code = "unrelated"))
                    restored.timelineDao().insert(TimelineEvent(id = eventId, year = 0, description = "Unrelated event", code = "unrelated"))
                    val service = ExcelImportService(restored, context)
                    StreamingImportWorkbook(file).use { workbook ->
                        val preview = checkNotNull(service.analyzeTemporalBackup(workbook))
                        assertEquals(4, preview.newCount)
                        service.importAll(workbook, restoreTemporalBackup = true)
                    }
                    assertEquals(expected, TemporalRecordRepository(restored).backupSnapshot())
                    val linkedEventId = checkNotNull(restored.temporalRecordDao().eventReference("ignis")?.eventId)
                    assertTrue(linkedEventId != eventId)
                    assertEquals(event.description, restored.timelineDao().getEventById(linkedEventId)?.description)
                    val work = checkNotNull(restored.novelDao().getNovelByCode("work-backup"))
                    assertEquals("calendar", TemporalRecordRepository(restored).novelCalendar(work.id)?.code)
                }
                withDatabase { ordinary ->
                    StreamingImportWorkbook(file).use { workbook -> ExcelImportService(ordinary, context).importAll(workbook) }
                    assertTrue(TemporalRecordRepository(ordinary).backupSnapshot().isEmpty)
                    assertNotNull(ordinary.characterDao().getCharacterByCode("flame-backup"))
                }
            } finally {
                file.delete()
            }
        }
    }

    @Test fun anIncompleteNativeSheetDoesNotRestoreLegacyOwnersPartway() = runBlocking {
        withDatabase { source ->
            seed(source)
            XSSFWorkbook().use { workbook ->
                ExcelExporter(context, source).populateWorkbook(workbook, includeTemporalBackup = true)
                val backup = checkNotNull(workbook.getSheet(TemporalBackupSheet.NAME))
                assertEquals("TemporalBackup/1", backup.getRow(0).getCell(0).stringCellValue)
                assertEquals(TemporalRecordRepository(source).backupSnapshot(),
                    TemporalBackupSheet.read(DomImportWorkbook(workbook)))
                backup.removeRow(backup.getRow(1))
                withDatabase { restored ->
                    try {
                        ExcelImportService(restored, context).importAll(DomImportWorkbook(workbook), restoreTemporalBackup = true)
                        fail("Expected a malformed backup to be rejected")
                    } catch (_: IllegalArgumentException) {
                        assertNull(restored.characterDao().getCharacterByCode("flame-backup"))
                        assertTrue(TemporalRecordRepository(restored).backupSnapshot().isEmpty)
                    }
                }
            }
        }
    }

    @Test fun ordinaryEventOverwriteKeepsEventsStillReferencedByTemporalRecords() = runBlocking {
        withDatabase { installed ->
            seed(installed)
            val existing = TimelineEvent(year = 0, description = "Referenced event", code = "referenced")
            val existingId = installed.timelineDao().insert(existing)
            val character = checkNotNull(installed.characterDao().getCharacterByCode("flame-backup"))
            val references = TemporalEventReferenceRepository(installed)
            references.change(references.choices(character.id, "ignis", 0).source, EventSelection(existingId, existing.code))
            withDatabase { incoming ->
                incoming.timelineDao().insert(TimelineEvent(year = 1, description = "Another event", code = "another"))
                XSSFWorkbook().use { workbook ->
                    ExcelExporter(context, incoming).populateWorkbook(workbook)
                    val result = ExcelImportService(installed, context).importAll(DomImportWorkbook(workbook), strategy = ImportStrategy.OVERWRITE)
                    assertTrue(result.warnings.any { "연결된 사건" in it })
                    assertEquals(existingId, installed.temporalRecordDao().eventReference("ignis")?.eventId)
                    assertEquals(existing.description, installed.timelineDao().getEventById(existingId)?.description)
                    assertNotNull(installed.timelineDao().getEventByCode("another"))
                }
            }
        }
    }

    private suspend fun seed(db: AppDatabase, bindWork: Boolean = false): TemporalRecordRepository {
        val novelId = db.novelDao().insert(Novel(title = "Flame", code = "work-backup"))
        val target = Target(
            db.characterDao().insert(Character(name = "Flame", code = "flame-backup", novelId = novelId)),
            db.fieldDefinitionDao().insert(FieldDefinition(universeId = null, key = "form", name = "Form", type = FieldType.TEXT.name))
        )
        return TemporalRecordRepository(db).apply {
            registerCalendar(TemporalCalendar("calendar", "역법"))
            create("ignis", target, Kind.CHANGE, Content(Time.PeriodEnd("calendar", Date(0)), Value.Text("  ${"이그니스🔥".repeat(7_000)}  ")))
            if (bindWork) applyNovelCalendar(planNovelCalendar(novelId, CalendarSelection.Existing("calendar")))
        }
    }

    private suspend fun withDatabase(action: suspend (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { action(db) } finally { db.close() }
    }
}
