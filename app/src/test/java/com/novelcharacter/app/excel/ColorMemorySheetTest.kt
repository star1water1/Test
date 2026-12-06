package com.novelcharacter.app.excel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** '자동 색' 시트 판정 — 미리보기와 가져오기가 함께 읽는 규칙(설계 docs/color_name_memory_design_2026-12.md 5장). */
class ColorMemorySheetTest {
    private val headers = listOf("말", "색", "출처", "기억일")
    private fun cells(row: Int, word: String, color: String, source: String = "", exported: String? = null) =
        ColorMemorySheet.Cells(row, word, color, source, exported)

    /** '색'이 '내보낸 색'과 다르면(고쳤거나 새로 적은 행) 출처가 '직접 정함'이 된다. 열이 없으면 판단하지 않는다. */
    @Test
    fun aRowEditedInExcelBecomesUserSet() {
        val user = com.novelcharacter.app.util.color.ColorNameMemoryBook.USER_SOURCE
        val verdict = ColorMemorySheet.verdict(headers + "내보낸 색", sequenceOf(
            cells(1, "하늘색", "#87CEEB", "Bundled", exported = "#87ceeb"),
            cells(2, "물빛", "#123456", "Bundled", exported = "#654321"),
            cells(3, "노을", "#FF7F50", "", exported = ""),
            cells(4, "금빛", "#FFD700", "Bundled", exported = null)
        ))
        assertEquals(listOf("Bundled", user, user, "Bundled"), verdict.entries.map { it.source })
    }

    @Test
    fun aMissingSheetIsNotRead() {
        assertFalse(ColorMemorySheet.verdict(null, emptySequence()).readable)
    }

    @Test
    fun aMissingRequiredColumnStopsTheWholeSheet() {
        val verdict = ColorMemorySheet.verdict(listOf("말", "출처"), sequenceOf(cells(1, "하늘색", "#87CEEB")))
        assertFalse(verdict.readable)
        assertEquals(listOf("색"), verdict.missingColumns)
        assertTrue(verdict.entries.isEmpty())
    }

    @Test
    fun rowsAreReadWithTheirKeysAndSources() {
        val verdict = ColorMemorySheet.verdict(headers, sequenceOf(
            cells(1, " 하늘색 ", "#87ceeb", "Bundled"), cells(2, "", ""), cells(3, "Gold", "#FFD700")
        ))
        assertTrue(verdict.readable)
        assertEquals(listOf("하늘색" to 0x87CEEB, "gold" to 0xFFD700), verdict.entries.map { it.key to it.rgb })
        assertEquals(listOf("Bundled", ColorMemorySheet.IMPORTED_SOURCE), verdict.entries.map { it.source })
        assertTrue(verdict.blocked.isEmpty())
    }

    @Test
    fun badRowsAreBlockedAndKeepTheirOldMemory() {
        val verdict = ColorMemorySheet.verdict(headers, sequenceOf(
            cells(1, "", "#87CEEB"), cells(2, "물빛", "파랑"), cells(3, "하늘색", "#87CEEB")
        ))
        assertEquals(listOf(ColorMemorySheet.Reason.BLANK_WORD, ColorMemorySheet.Reason.BAD_COLOR), verdict.blocked.map { it.reason })
        assertEquals(setOf("물빛"), verdict.keptKeys)
        assertEquals(listOf("하늘색"), verdict.entries.map { it.word })
    }

    @Test
    fun theSameWordTwiceBlocksBothRows() {
        val verdict = ColorMemorySheet.verdict(headers, sequenceOf(
            cells(1, "하늘색", "#87CEEB"), cells(2, "하늘색 ", "#6CA6CD"), cells(3, "물빛", "#123456"), cells(4, "물빛", "??")
        ))
        assertTrue(verdict.entries.isEmpty())
        assertEquals(listOf(1, 2, 3, 4), verdict.blocked.map { it.row })
        assertEquals(setOf("하늘색", "물빛"), verdict.keptKeys)
    }
}
