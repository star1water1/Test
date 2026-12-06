package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.ColorNameMemory
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** '자동 색' 시트의 엑셀 왕복(설계 docs/color_name_memory_design_2026-12.md 5장). */
@RunWith(AndroidJUnit4::class)
class ColorMemoryExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.colorNameMemoryDao().upsertAll(listOf(
            ColorNameMemory("sky", "Sky", "#87CEEB", "Bundled", 1_000L),
            ColorNameMemory("water", "Water", "#123456", "Mine", 2_000L)
        ))
    }

    @After fun close() = db.close()

    private suspend fun memory(): Map<String, String> = db.colorNameMemoryDao().getAll().associate { it.word to it.colorCode }

    private fun Sheet.column(header: String): Int = getRow(0).first { it.stringCellValue == header }.columnIndex

    private fun Sheet.rowOf(word: String): Int {
        val col = column(ColorMemorySheet.COL_WORD)
        return (1..lastRowNum).first { getRow(it)?.getCell(col)?.stringCellValue == word }
    }

    private fun Sheet.setColor(word: String, color: String) {
        getRow(rowOf(word)).getCell(column(ColorMemorySheet.COL_COLOR)).setCellValue(color)
    }

    private fun Sheet.addRow(word: String, color: String) {
        val row = createRow(lastRowNum + 1)
        row.createCell(column(ColorMemorySheet.COL_WORD)).setCellValue(word)
        row.createCell(column(ColorMemorySheet.COL_COLOR)).setCellValue(color)
    }

    private suspend fun exported(edit: (XSSFWorkbook, Sheet) -> Unit): XSSFWorkbook {
        val wb = XSSFWorkbook()
        ExcelExporter(context, db).populateWorkbook(wb)
        edit(wb, wb.getSheet(ColorMemorySheet.SHEET_NAME))
        return wb
    }

    private suspend fun <T> withFile(wb: XSSFWorkbook, body: suspend (StreamingImportWorkbook) -> T): T {
        val file = java.io.File.createTempFile("color-memory", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { wb.write(it) }
            return StreamingImportWorkbook(file).use { body(it) }
        } finally { file.delete() }
    }

    private suspend fun import(wb: XSSFWorkbook, strategy: ImportStrategy = ImportStrategy.MERGE): ImportResult =
        withFile(wb) { ExcelImportService(db, context).importAll(it, strategy = strategy) }

    private suspend fun preview(wb: XSSFWorkbook): CategoryAnalysis? =
        withFile(wb) { ExcelImportService(db, context).analyzeAll(it).categories.firstOrNull { c -> c.key == "colorMemory" } }

    @Test fun exportWritesOneRememberedWordPerRowInKeyOrder() = runBlocking {
        exported { _, sheet ->
            assertEquals(2, sheet.lastRowNum)
            val word = sheet.column(ColorMemorySheet.COL_WORD)
            assertEquals(listOf("Sky", "Water"), (1..2).map { sheet.getRow(it).getCell(word).stringCellValue })
            val row = sheet.getRow(sheet.rowOf("Water"))
            assertEquals("#123456", row.getCell(sheet.column(ColorMemorySheet.COL_COLOR)).stringCellValue)
            assertEquals("Mine", row.getCell(sheet.column(ColorMemorySheet.COL_SOURCE)).stringCellValue)
        }.close()
    }

    @Test fun anUneditedRoundTripChangesNothing() = runBlocking {
        val before = db.colorNameMemoryDao().getAll()
        import(exported { _, _ -> }, ImportStrategy.OVERWRITE)
        assertEquals(before.sortedBy { it.wordKey }, db.colorNameMemoryDao().getAll().sortedBy { it.wordKey })
    }

    /** 병합 — 파일의 행이 이기고, 파일에 없는 말은 그대로 둔다. */
    @Test fun mergeWritesTheFileRowsAndKeepsTheRest() = runBlocking {
        val wb = exported { _, sheet ->
            sheet.setColor("Sky", "#6CA6CD")
            sheet.removeRow(sheet.getRow(sheet.rowOf("Water")))
            sheet.addRow("Dusk", "#FF7F50")
        }
        val analysis = preview(wb)
        assertNotNull(analysis)
        assertEquals(1, analysis!!.newCount)
        assertEquals(1, analysis.updateCount)
        import(wb)
        assertEquals(mapOf("Sky" to "#6CA6CD", "Water" to "#123456", "Dusk" to "#FF7F50"), memory())
    }

    /** 덮어쓰기 — 파일에 없는 말을 지운다. 미리보기가 같은 수를 예고한다. */
    @Test fun overwriteReplacesTheMemoryWithTheSheet() = runBlocking {
        val wb = exported { _, sheet -> sheet.removeRow(sheet.getRow(sheet.rowOf("Water"))) }
        val analysis = preview(wb)!!
        assertEquals(1, analysis.existingTotal - (analysis.updateCount + analysis.unchangedCount))
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Sky" to "#87CEEB"), memory())
    }

    /** 읽을 수 없는 행은 그 말의 기억을 남긴다 — 덮어쓰기여도. */
    @Test fun anUnreadableRowKeepsItsWordEvenOnOverwrite() = runBlocking {
        val wb = exported { _, sheet -> sheet.setColor("Water", "blue-ish") }
        val analysis = preview(wb)!!
        assertEquals(1, analysis.skippedCount)
        assertEquals(0, analysis.existingTotal - (analysis.updateCount + analysis.unchangedCount))
        val result = import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Sky" to "#87CEEB", "Water" to "#123456"), memory())
        assertEquals(1, result.warnings.count { it.contains("기존 색을 유지했습니다") })
    }

    /** 시트를 지운 파일은 기억을 건드리지 않는다. */
    @Test fun aFileWithoutTheSheetLeavesTheMemoryAlone() = runBlocking {
        val wb = exported { book, _ -> book.removeSheetAt(book.getSheetIndex(ColorMemorySheet.SHEET_NAME)) }
        assertNull(preview(wb))
        import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Sky" to "#87CEEB", "Water" to "#123456"), memory())
    }

    /** 필수 열이 없으면 시트를 읽지 않고 알린다. */
    @Test fun aMissingColumnStopsTheSheet() = runBlocking {
        val wb = exported { _, sheet ->
            val header = sheet.getRow(0)
            header.removeCell(header.getCell(sheet.column(ColorMemorySheet.COL_COLOR)))
        }
        val result = import(wb, ImportStrategy.OVERWRITE)
        assertEquals(mapOf("Sky" to "#87CEEB", "Water" to "#123456"), memory())
        assertEquals(1, result.warnings.count { it.contains("필수 열") && it.contains(ColorMemorySheet.SHEET_NAME) })
    }
}
