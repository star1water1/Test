package com.novelcharacter.app.excel

import com.novelcharacter.app.util.color.ColorPackImporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** '색 사전' 시트 판정 — 미리보기와 가져오기가 함께 읽는 규칙(설계 docs/color_pack_backup_2026-12.md 4장). */
class ColorPackSheetTest {
    private val header = ColorPackSheet.spec().columns.mapIndexed { i, c -> i to c.header }.toMap()
    private fun row(n: Int, category: String, korean: String, hex: String, original: String = "") =
        ColorPackSheet.Row(n, mapOf(0 to category, 1 to korean, 2 to original, 3 to hex))

    @Test
    fun aMissingSheetIsNotRead() {
        assertFalse(ColorPackSheet.verdict(null, emptySequence()).readable)
    }

    @Test
    fun aMissingRequiredColumnStopsTheWholeSheet() {
        val verdict = ColorPackSheet.verdict(header - 3, sequenceOf(row(1, "내 사전", "물빛", "#123456")))
        assertFalse(verdict.readable)
        assertEquals(listOf(ColorPackImporter.HEX), verdict.missingColumns)
        assertTrue(verdict.packs.isEmpty())
    }

    @Test
    fun aDuplicatedRequiredColumnStopsTheSheet() {
        val verdict = ColorPackSheet.verdict(header + (8 to ColorPackImporter.HEX), sequenceOf(row(1, "내 사전", "물빛", "#123456")))
        assertFalse(verdict.readable)
        assertEquals(listOf(ColorPackImporter.HEX), verdict.missingColumns)
    }

    /** 분류가 곧 사전이고, 식별자는 '사전 가져오기'와 같다 — 다른 기기에서 들여도 같은 사전이 된다. */
    @Test
    fun rowsBecomePacksWithTheSameIdsAsTheDictionaryImport() {
        val verdict = ColorPackSheet.verdict(header, sequenceOf(
            row(1, "내 사전", "물빛", "#123456"), row(2, "", "", ""), row(3, "내 사전", "", "#654321", original = "Dusk"),
            row(4, "다른 사전", "금빛", "#FFD700"), row(5, "내 사전", "물빛", "#123456")
        ))
        assertTrue(verdict.readable)
        assertEquals(listOf("내 사전", "다른 사전"), verdict.packs.map { it.name })
        // 같은 색이 두 번 적혀도 하나다.
        assertEquals(listOf("물빛", "Dusk"), verdict.packs[0].entries.map { it.name })
        val table = ColorPackImporter.Table.fromHeader(header)!!
        table.add(mapOf(0 to "내 사전", 1 to "물빛", 3 to "#123456"))
        assertEquals(table.packs().single().id, verdict.packs[0].id)
        assertTrue(verdict.skippedRows.isEmpty())
    }

    @Test
    fun unreadableRowsAreSkippedAndCounted() {
        val verdict = ColorPackSheet.verdict(header, sequenceOf(
            row(1, "", "물빛", "#123456"), row(2, "내 사전", "물빛", "파랑"), row(3, "내 사전", "", ""), row(4, "내 사전", "금빛", "#FFD700")
        ))
        assertEquals(listOf(1, 2, 3), verdict.skippedRows)
        assertEquals(listOf("금빛"), verdict.packs.single().entries.map { it.name })
    }
}
