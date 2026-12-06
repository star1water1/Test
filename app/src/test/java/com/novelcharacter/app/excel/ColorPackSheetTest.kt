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
        assertTrue(verdict.missingColumns.isEmpty())
        assertEquals(listOf(ColorPackImporter.HEX), verdict.duplicateColumns)
    }

    /** 덮어쓰기가 지워도 되는가 — 읽은 행이 있고, 어느 사전의 행인지 모를 행이 없을 때만. */
    @Test
    fun overwriteMayDeleteOnlyWhenEveryRowIsAccountedFor() {
        assertTrue(ColorPackSheet.verdict(header, sequenceOf(row(1, "내 사전", "물빛", "#123456"))).mayDelete)
        // 머리글만 남은 시트 — 행을 다 지운 파일이 사전을 통째로 없애지 않는다.
        val empty = ColorPackSheet.verdict(header, emptySequence())
        assertTrue(empty.readable)
        assertFalse(empty.mayDelete)
        // 행은 있는데 하나도 못 읽음.
        assertFalse(ColorPackSheet.verdict(header, sequenceOf(row(1, "내 사전", "물빛", "파랑"))).mayDelete)
        // 분류가 빈 행 — 어느 사전의 행인지 모른다.
        val blank = ColorPackSheet.verdict(header, sequenceOf(row(1, "내 사전", "물빛", "#123456"), row(2, "", "금빛", "#FFD700")))
        assertTrue(blank.unsureAll)
        assertFalse(blank.mayDelete)
    }

    /** 행 일부를 못 읽은 사전은 '확실하지 않은 사전'으로 표시된다 — 덮어쓰기가 그 사전의 색을 잃지 않게. */
    @Test
    fun aPackWithAnUnreadableRowIsMarkedUnsure() {
        val verdict = ColorPackSheet.verdict(header, sequenceOf(
            row(1, "내 사전", "물빛", "#123456"), row(2, "내 사전", "금빛", "파랑"), row(3, "다른 사전", "잿빛", "#808080")
        ))
        assertTrue(verdict.mayDelete)
        assertEquals(setOf(ColorPackImporter.importedId("내 사전")), verdict.unsureIds)
        assertEquals(verdict.packs[0].id, verdict.unsureIds.single())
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
        // 분류가 빈 행이 있다 — 어느 사전의 행인지 모르므로 지우지 않고, 파일의 사전 전부를 더하기만 한다.
        assertTrue(verdict.unsureAll)
        assertEquals(false, verdict.mayDelete)
        assertEquals(setOf(ColorPackImporter.importedId("내 사전")), verdict.mergeIds)
    }
}
