package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.data.model.Universe
import kotlinx.coroutines.runBlocking
import org.apache.poi.ss.usermodel.Sheet
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 연표 차례 칸의 머리글이 가져오기 끝까지 뜻을 싣는가 (코덱스 검토 2026.12.04).
 *
 * 같은 날짜의 A·B·C(저장값 0·1·2, 차례 1·2·3)를 내보낸 뒤 **B 행만 남겨** B를 2→1로 고친다.
 * 새 머리글이면 B·A·C, 옛 머리글 '정렬순서'로 바꾸면 B의 1이 옛 저장값과 같아 종전대로 손대지 않는다.
 */
@RunWith(AndroidJUnit4::class)
class TimelineRankHeaderImportTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        listOf("a" to 0, "b" to 1, "c" to 2).forEachIndexed { i, (name, order) ->
            db.timelineDao().insert(TimelineEvent(
                id = i + 1L, year = 100, description = "event $name", displayOrder = order,
                universeId = 1, code = "ev-$name"
            ))
        }
        Unit
    }

    @After fun close() = db.close()

    private suspend fun order(): List<String> =
        db.timelineDao().getAllEventsList().sortedBy { it.displayOrder }.map { it.code!! }

    private fun Sheet.column(header: String): Int =
        getRow(0).first { it.stringCellValue == header }.columnIndex

    /** 내보내고 B 행만 남긴 뒤 B의 차례를 [value]로 고친다. */
    private suspend fun exportOnlyB(workbook: XSSFWorkbook, value: Int?): Sheet {
        ExcelExporter(context, db).populateWorkbook(workbook)
        val sheet = workbook.getSheet("사건 연표")
        val codeCol = sheet.column("코드")
        val rankCol = sheet.column(ExcelHeaderAliases.TIMELINE_SAME_DATE_RANK_HEADER)
        for (i in sheet.lastRowNum downTo 1) {
            val row = sheet.getRow(i) ?: continue
            val code = row.getCell(codeCol)?.stringCellValue
            if (code == "ev-b") { if (value != null) row.getCell(rankCol).setCellValue(value.toDouble()) }
            else sheet.removeRow(row)
        }
        return sheet
    }

    /** 앱이 실제로 xlsx를 읽는 길(스트리밍) — 머리글이 그 길 끝까지 살아남는지 본다. */
    private suspend fun importAsUserFile(wb: XSSFWorkbook) {
        val file = java.io.File.createTempFile("timeline-rank", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { wb.write(it) }
            StreamingImportWorkbook(file).use { ExcelImportService(db, context).importAll(it) }
        } finally { file.delete() }
    }

    @Test fun newHeaderPartialFileMovesBFirst() = runBlocking {
        XSSFWorkbook().use { wb ->
            exportOnlyB(wb, 1)
            importAsUserFile(wb)
        }
        assertEquals(listOf("ev-b", "ev-a", "ev-c"), order())
    }

    @Test fun newHeaderUnchangedRoundTripKeepsStoredValues() = runBlocking {
        XSSFWorkbook().use { wb ->
            exportOnlyB(wb, null)
            importAsUserFile(wb)
        }
        assertEquals(listOf(0, 1, 2), db.timelineDao().getAllEventsList().sortedBy { it.id }.map { it.displayOrder })
    }

    @Test fun legacyHeaderKeepsOldReading() = runBlocking {
        XSSFWorkbook().use { wb ->
            val sheet = exportOnlyB(wb, 1)
            sheet.getRow(0).getCell(sheet.column(ExcelHeaderAliases.TIMELINE_SAME_DATE_RANK_HEADER)).setCellValue("정렬순서")
            importAsUserFile(wb)
        }
        assertEquals(listOf(0, 1, 2), db.timelineDao().getAllEventsList().sortedBy { it.id }.map { it.displayOrder })
    }

    /** 코덱스 재현 — B 행만 남겨 2→3으로 뒤로 옮기면 A·C·B다. */
    @Test fun newHeaderPartialFileMovesBLast() = runBlocking {
        XSSFWorkbook().use { wb ->
            exportOnlyB(wb, 3)
            importAsUserFile(wb)
        }
        assertEquals(listOf("ev-a", "ev-c", "ev-b"), order())
    }

    /** 내보내고 [values](코드 → 차례)를 적는다. [onlyEdited]면 고친 행만 남긴다. */
    private suspend fun exportEdited(workbook: XSSFWorkbook, values: Map<String, Int>, onlyEdited: Boolean) {
        ExcelExporter(context, db).populateWorkbook(workbook)
        val sheet = workbook.getSheet("사건 연표")
        val codeCol = sheet.column("코드")
        val rankCol = sheet.column(ExcelHeaderAliases.TIMELINE_SAME_DATE_RANK_HEADER)
        for (i in sheet.lastRowNum downTo 1) {
            val row = sheet.getRow(i) ?: continue
            val value = values[row.getCell(codeCol)?.stringCellValue]
            if (value != null) row.getCell(rankCol).setCellValue(value.toDouble())
            else if (onlyEdited) sheet.removeRow(row)
        }
    }

    private suspend fun resetOrder() {
        listOf(0, 1, 2).forEachIndexed { i, order ->
            val e = db.timelineDao().getEventById(i + 1L)!!
            db.timelineDao().update(e.copy(displayOrder = order))
        }
    }

    /** 같은 수정은 전원 파일이든 고친 행만 든 파일이든 결과가 같다 — 동시 이동과 맞바꾸기. */
    @Test fun newHeaderFullAndPartialFilesAgree() = runBlocking {
        val cases = listOf(
            mapOf("ev-a" to 3, "ev-c" to 2) to listOf("ev-b", "ev-c", "ev-a"),   // 동시 이동
            mapOf("ev-b" to 3, "ev-c" to 2) to listOf("ev-a", "ev-c", "ev-b")    // 맞바꾸기
        )
        for ((edits, expected) in cases) for (onlyEdited in listOf(true, false)) {
            resetOrder()
            XSSFWorkbook().use { wb ->
                exportEdited(wb, edits, onlyEdited)
                importAsUserFile(wb)
            }
            assertEquals("$edits onlyEdited=$onlyEdited", expected, order())
        }
    }
}
