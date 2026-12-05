package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.EventColorOverride
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.NovelColorOverride
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFCellStyle
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 4단계 — '색 짝' 시트의 엑셀 왕복(설계 docs/color_owner_override_design_2026-12.md 7장).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.fieldDefinitionDao().insert(
            FieldDefinition(id = 30, universeId = 1, key = "hair", name = "hair", type = FieldType.COLOR.name)
        )
        for ((id, name, word) in listOf(Triple(100L, "Ann", "Harbor Skylight"), Triple(101L, "Bob", "Gold"))) {
            db.characterDao().insert(Character(id = id, name = name, novelId = 10, code = name.lowercase()))
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 30, value = word))
        }
        db.characterColorOverrideDao().upsert(CharacterColorOverride(characterId = 100, fieldDefinitionId = 30,
            wordKey = "Harbor Skylight", word = "Harbor Skylight", colorCode = "#2E5A9C"))
        db.characterColorOverrideDao().upsert(CharacterColorOverride(characterId = 101, fieldDefinitionId = 30,
            wordKey = "Gold", word = "Gold", colorCode = "#FFD700"))
        Unit
    }

    @After fun close() = db.close()

    private suspend fun pairs(): Map<String, String> =
        db.characterColorOverrideDao().getAll().associate { it.word to it.colorCode }

    private fun Sheet.column(header: String): Int = getRow(0).first { it.stringCellValue == header }.columnIndex

    private fun Sheet.rowOf(word: String): Int {
        val col = column(ColorOverrideSheet.COL_WORD)
        return (1..lastRowNum).first { getRow(it)?.getCell(col)?.stringCellValue == word }
    }

    private suspend fun exported(edit: (XSSFWorkbook, Sheet) -> Unit): XSSFWorkbook {
        val wb = XSSFWorkbook()
        ExcelExporter(context, db).populateWorkbook(wb)
        edit(wb, wb.getSheet(ColorOverrideSheet.SHEET_NAME))
        return wb
    }

    private suspend fun import(wb: XSSFWorkbook, strategy: ImportStrategy = ImportStrategy.MERGE): ImportResult {
        val file = java.io.File.createTempFile("color-pairs", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { wb.write(it) }
            return StreamingImportWorkbook(file).use { ExcelImportService(db, context).importAll(it, strategy = strategy) }
        } finally { file.delete() }
    }

    @Test fun exportWritesOnePairPerRowAndColorsTheValueCell() = runBlocking {
        exported { wb, sheet ->
            assertEquals(2, sheet.lastRowNum)
            val row = sheet.getRow(sheet.rowOf("Harbor Skylight"))
            assertEquals("캐릭터", row.getCell(sheet.column(ColorOverrideSheet.COL_KIND)).stringCellValue)
            assertEquals("ann", row.getCell(sheet.column(ColorOverrideSheet.COL_OWNER_CODE)).stringCellValue)
            assertEquals("world", row.getCell(sheet.column(ColorOverrideSheet.COL_UNIVERSE_CODE)).stringCellValue)
            assertEquals("#2E5A9C", row.getCell(sheet.column(ColorOverrideSheet.COL_COLOR)).stringCellValue)
            // 캐릭터 시트의 값 셀이 그 캐릭터의 색으로 칠해진다.
            val chars = wb.getSheet("World")
            val nameCol = chars.column("이름")
            val hairCol = chars.column("hair")
            val ann = (1..chars.lastRowNum).first { chars.getRow(it)?.getCell(nameCol)?.stringCellValue == "Ann" }
            val style = chars.getRow(ann).getCell(hairCol).cellStyle as XSSFCellStyle
            assertEquals("2E5A9C", style.fillForegroundXSSFColor?.argbHex?.takeLast(6)?.uppercase())
        }.close()
    }

    @Test fun mergeRestoresDeletedPairsFromTheSheet() = runBlocking {
        val wb = exported { _, _ -> }
        db.characterColorOverrideDao().deleteByOwnerAndField(100, 30)
        db.characterColorOverrideDao().deleteByOwnerAndField(101, 30)
        import(wb)
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
    }

    /** 병합은 적힌 행만 — 지운 행은 '지워라'가 아니다(7-1). 빈 색 칸이 지우기다. */
    @Test fun mergeTouchesOnlyWrittenRows() = runBlocking {
        val wb = exported { _, sheet ->
            sheet.removeRow(sheet.getRow(sheet.rowOf("Gold")))
            sheet.getRow(sheet.rowOf("Harbor Skylight")).getCell(sheet.column(ColorOverrideSheet.COL_COLOR)).setCellValue("")
        }
        import(wb)
        assertEquals(mapOf("Gold" to "#FFD700"), pairs())
    }

    /**
     * 읽을 수 없는 색 행은 그 짝의 기존 색을 남긴다. 그 행 때문에 캐릭터 통삭제를 막지는 않는다 — 통삭제가 지운 짝은
     * 가져온 뒤 되살린다. 그래서 파일에서 뺀 캐릭터는 색 코드 오타 하나와 상관없이 지워진다.
     */
    @Test fun unreadableColorKeepsTheOldColorWithoutBlockingTheOverwriteWipe() = runBlocking {
        db.characterDao().insert(Character(id = 102, name = "Cid", novelId = 10, code = "cid"))
        val wb = exported { book, sheet ->
            sheet.getRow(sheet.rowOf("Harbor Skylight")).getCell(sheet.column(ColorOverrideSheet.COL_COLOR)).setCellValue("bluish")
            val chars = book.getSheet("World")
            val nameCol = chars.column("이름")
            chars.removeRow(chars.getRow((1..chars.lastRowNum).first { chars.getRow(it)?.getCell(nameCol)?.stringCellValue == "Cid" }))
        }
        val result = import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
        assertEquals(listOf("ann", "bob"), db.characterDao().getAllCharactersList().map { it.code }.sorted())
        assertTrue(result.warnings.joinToString("\n"), result.warnings.none { "읽을 수 없는 행" in it && "유지" in it })
    }

    @Test fun cleanOverwriteRemovesPairsTheSheetDoesNotList() = runBlocking {
        val wb = exported { _, sheet -> sheet.removeRow(sheet.getRow(sheet.rowOf("Gold"))) }
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C"), pairs())
    }

    /**
     * 캐릭터만 내보낸 파일(연표 시트 없음)로 덮어써도 사건의 짝은 남는다 — 그 파일은 사건 짝을 처음부터 싣지 않았다.
     * 덮어쓰기는 캐릭터를 고르면 연표를 함께 고르지만, 연표 시트가 없으니 사건도 남고 그 색도 남아야 한다.
     */
    @Test fun overwriteFromAFileWithoutTheTimelineKeepsEventPairs() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 31, universeId = 1, key = "mood", name = "mood",
            type = FieldType.COLOR.name, entityType = FieldDefinition.ENTITY_EVENT))
        val eventId = db.timelineDao().insert(TimelineEvent(year = 1, description = "Storm", universeId = 1, code = "storm"))
        db.eventColorOverrideDao().upsert(EventColorOverride(eventId = eventId, fieldDefinitionId = 31,
            wordKey = "Ash", word = "Ash", colorCode = "#444444"))
        val wb = exported { book, sheet ->
            book.removeSheetAt(book.getSheetIndex(timelineSpec(emptyList()).sheetName))
            sheet.removeRow(sheet.getRow(sheet.rowOf("Ash")))
        }
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
    }

    // ── 덮어쓰기의 통삭제와 막음 행(Codex 검토) — 주인을 지우는 경로든 아니든 결과가 같아야 한다 ──

    private fun Sheet.setCell(word: String, header: String, value: String) =
        getRow(rowOf(word)).getCell(column(header)).setCellValue(value)

    /** 필드키 오타 행은 막히고, 그 짝의 기존 색은 남는다 — 캐릭터 표가 통째로 지워져도. */
    @Test fun overwriteWithATypoFieldKeyKeepsTheOriginalColor() = runBlocking {
        val wb = exported { _, sheet -> sheet.setCell("Gold", ColorOverrideSheet.COL_FIELD_KEY, "hiar") }
        val result = import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
        assertTrue(result.warnings.joinToString("\n"), result.warnings.any { "hiar" in it })
    }

    /** 오류 행·바꾼 행·빈 칸으로 지운 행이 섞여도 — 각 행은 제 결과를, 오류 행의 짝은 기존 색을 갖는다. */
    @Test fun mixedRowsKeepTheirOwnOutcomeUnderOverwrite() = runBlocking {
        db.characterColorOverrideDao().upsert(CharacterColorOverride(characterId = 100, fieldDefinitionId = 30,
            wordKey = "Silver", word = "Silver", colorCode = "#C0C0C0"))
        val wb = exported { _, sheet ->
            sheet.setCell("Harbor Skylight", ColorOverrideSheet.COL_COLOR, "#000000")
            sheet.setCell("Gold", ColorOverrideSheet.COL_FIELD_KEY, "hiar")
            sheet.setCell("Silver", ColorOverrideSheet.COL_COLOR, "")
        }
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Harbor Skylight" to "#000000", "Gold" to "#FFD700"), pairs())
    }

    /** 작품·사건의 짝도 같다 — 대상코드 오타 행은 막히고 기존 색이 남는다. */
    @Test fun novelAndEventPairsSurviveTypoRowsUnderOverwrite() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 31, universeId = 1, key = "mood", name = "mood",
            type = FieldType.COLOR.name, entityType = FieldDefinition.ENTITY_EVENT))
        db.fieldDefinitionDao().insert(FieldDefinition(id = 32, universeId = 1, key = "cover", name = "cover",
            type = FieldType.COLOR.name, entityType = FieldDefinition.ENTITY_NOVEL))
        val eventId = db.timelineDao().insert(TimelineEvent(year = 1, description = "Storm", universeId = 1, code = "storm"))
        db.eventColorOverrideDao().upsert(EventColorOverride(eventId = eventId, fieldDefinitionId = 31,
            wordKey = "Ash", word = "Ash", colorCode = "#444444"))
        db.novelColorOverrideDao().upsert(NovelColorOverride(novelId = 10, fieldDefinitionId = 32,
            wordKey = "Sea", word = "Sea", colorCode = "#1E6091"))
        val wb = exported { _, sheet ->
            sheet.setCell("Ash", ColorOverrideSheet.COL_OWNER_CODE, "strom")
            sheet.setCell("Sea", ColorOverrideSheet.COL_FIELD_KEY, "cvoer")
        }
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertEquals(listOf("Sea" to "#1E6091"), db.novelColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
    }

    /**
     * 되살릴 자리가 없으면(파일에서 캐릭터를 뺐다) 가져오기를 취소하지 않고 알린다 — 그 캐릭터 자체가 지워진 것이다.
     * 캐릭터 표를 지우지 않는 경로라면 캐릭터와 짝이 함께 남는다 — 어느 쪽이든 '캐릭터 없는 짝'은 없다.
     */
    @Test fun aPairWhoseOwnerLeftTheFileIsReportedNotRestored() = runBlocking {
        val wb = exported { book, sheet ->
            sheet.setCell("Harbor Skylight", ColorOverrideSheet.COL_COLOR, "bluish")  // 시트를 깨끗하지 않게
            val chars = book.getSheet("World")
            val nameCol = chars.column("이름")
            chars.removeRow(chars.getRow((1..chars.lastRowNum).first { chars.getRow(it)?.getCell(nameCol)?.stringCellValue == "Bob" }))
        }
        val result = import(wb, ImportStrategy.OVERWRITE)
        // 막음 행이 캐릭터 통삭제를 막지 않으므로 Bob은 늘 지워진다 — 그 색은 되살릴 자리가 없다.
        assertTrue(db.characterDao().getAllCharactersList().none { it.code == "bob" })
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C"), pairs())
        assertTrue(result.warnings.joinToString("\n"), result.warnings.any { "색 짝 1개는" in it && "되살리지 못했습니다" in it })
    }

    /** 코드가 없는 옛 사건의 짝은 지워지지 않았으면 '되살리지 못함'으로 세지 않는다 — 그대로 있다. */
    @Test fun anUntouchedPairOfAnOwnerWithoutCodeIsNotReportedLost() = runBlocking {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 31, universeId = 1, key = "mood", name = "mood",
            type = FieldType.COLOR.name, entityType = FieldDefinition.ENTITY_EVENT))
        val eventId = db.timelineDao().insert(TimelineEvent(year = 1, description = "Storm", universeId = 1, code = null))
        db.eventColorOverrideDao().upsert(EventColorOverride(eventId = eventId, fieldDefinitionId = 31,
            wordKey = "Ash", word = "Ash", colorCode = "#444444"))
        val wb = exported { book, _ -> book.removeSheetAt(book.getSheetIndex(timelineSpec(emptyList()).sheetName)) }
        val result = import(wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertTrue(result.warnings.joinToString("\n"), result.warnings.none { "되살리지 못했습니다" in it })
    }

    /**
     * 연표 시트가 있어도 코드 없는 옛 사건의 짝은 되살릴 열쇠가 없다 — 사건 통삭제를 막아 그 색을 지킨다(Codex 검토).
     * 내보내기가 코드 없는 주인의 짝을 싣지 않으므로, 손대지 않은 내보내기 파일로도 생기는 경우다.
     */
    @Test fun aCodeLessEventPairBlocksTheEventWipe() = runBlocking {
        addCodeLessEventPair()
        val result = import(exported { _, _ -> }, ImportStrategy.OVERWRITE)
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertTrue(result.warnings.joinToString("\n"), result.warnings.any { "코드 없는 임자" in it })
        // 깨끗한 시트의 '시트에 없는 짝 지우기'도 이 짝을 건드리지 않는다 — 시트에 실릴 수 없는 짝이다.
        assertTrue(result.warnings.joinToString("\n"), result.warnings.none { "파일에 없는 색 짝" in it && "지웠습니다" in it })
    }

    /** Codex가 든 모양 그대로 — '색 짝' 시트가 없는 파일이어도 같다. */
    @Test fun aCodeLessEventPairSurvivesAFileWithoutTheColorSheet() = runBlocking {
        addCodeLessEventPair()
        val wb = exported { book, _ -> book.removeSheetAt(book.getSheetIndex(ColorOverrideSheet.SHEET_NAME)) }
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
    }

    /**
     * 세계관 통삭제는 그 필드에 붙은 짝을 함께 지우지만, 파일로 다시 생긴 필드에 되붙는다 — 주인 시트가 없는 종류(연표를
     * 뺀 파일의 사건)도, 코드 없는 사건도. 주인은 지워지지 않았으므로 원래 번호로 찾는다.
     */
    @Test fun aUniverseWipeReattachesPairsToTheRecreatedFields() = runBlocking {
        // 남는 사건이 세계관에 배정돼 있으면 세계관 통삭제가 (배정을 지키려고) 따로 막힌다 — 배정 없는 사건으로 둔다.
        addCodeLessEventPair(universeId = null)
        val wb = exported { book, _ -> book.removeSheetAt(book.getSheetIndex(timelineSpec(emptyList()).sheetName)) }
        val result = import(wb, ImportStrategy.OVERWRITE)
        val log = result.warnings.joinToString("\n")
        // 세계관과 필드가 실제로 지워졌다 다시 생겼다(AUTOINCREMENT — 새 번호)
        assertTrue(log, db.universeDao().getAllUniversesList().none { it.id == 1L })
        assertTrue(log, db.fieldDefinitionDao().getAllFieldsAllTypes().none { it.id == 31L })
        assertEquals(listOf("Ash" to "#444444"), db.eventColorOverrideDao().getAll().map { it.word to it.colorCode })
        assertEquals(mapOf("Harbor Skylight" to "#2E5A9C", "Gold" to "#FFD700"), pairs())
        assertTrue(log, result.warnings.none { "되살리지 못했습니다" in it })
    }

    private suspend fun addCodeLessEventPair(universeId: Long? = 1) {
        db.fieldDefinitionDao().insert(FieldDefinition(id = 31, universeId = 1, key = "mood", name = "mood",
            type = FieldType.COLOR.name, entityType = FieldDefinition.ENTITY_EVENT))
        val eventId = db.timelineDao().insert(TimelineEvent(year = 1, description = "Storm", universeId = universeId, code = null))
        db.eventColorOverrideDao().upsert(EventColorOverride(eventId = eventId, fieldDefinitionId = 31,
            wordKey = "Ash", word = "Ash", colorCode = "#444444"))
    }
}
