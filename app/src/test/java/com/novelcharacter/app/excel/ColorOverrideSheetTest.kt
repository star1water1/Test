package com.novelcharacter.app.excel

import com.novelcharacter.app.excel.ColorOverrideSheet.Cells
import com.novelcharacter.app.excel.ColorOverrideSheet.Kind
import com.novelcharacter.app.excel.ColorOverrideSheet.Reason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * '색 짝' 시트 판정(설계 docs/color_owner_override_design_2026-12.md 7-4) — 미리보기와 가져오기가 함께 읽는 하나.
 */
class ColorOverrideSheetTest {
    private val headers = ColorOverrideSheet.spec().columns.map { it.header }

    /** 세계관 W(코드 w, id 1)·동명 세계관 둘(Twin), 캐릭터 ann(100), 필드 hair(30). */
    private val lookup = object : ColorOverrideSheet.Lookup {
        override suspend fun owner(kind: Kind, code: String): Long? = if (kind == Kind.CHARACTER && code == "ann") 100L else null
        override fun universeByCode(code: String): Long? = if (code == "w") 1L else null
        override fun universesByName(name: String): List<Long> = when (name) {
            "W" -> listOf(1L); "Twin" -> listOf(2L, 3L); else -> emptyList()
        }
        override suspend fun field(kind: Kind, universeId: Long?, key: String): Long? =
            if (universeId == 1L && key == "hair" && kind == Kind.CHARACTER) 30L else null
    }

    private fun row(
        n: Int, word: String = "Harbor Skylight", color: String = "#2e5a9c", kind: String = "캐릭터",
        owner: String = "ann", uName: String = "W", uCode: String = "w", key: String = "hair", slot: String = ""
    ) = Cells(n, kind, owner, uName, uCode, key, slot, word, color)

    private fun verdict(vararg rows: Cells, h: List<String> = headers, selected: Set<Kind> = Kind.entries.toSet()) =
        runBlocking { ColorOverrideSheet.verdict(h, rows.asSequence(), lookup, selected) }

    @Test fun aWrittenRowBecomesAPairAndAnEmptyColorMeansDelete() {
        val v = verdict(row(1), row(2, word = "Gold", color = ""))
        assertTrue(v.clean)
        assertEquals(listOf("#2E5A9C", null), v.entries.map { it.color })
        assertEquals(100L, v.entries.first().ownerId)
        assertEquals(30L, v.entries.first().fieldId)
    }

    @Test fun missingSheetAndHeaderOnlySheetAreNotRestoreMaterial() {
        assertEquals(RestoreSource.MISSING, runBlocking { ColorOverrideSheet.verdict(null, emptySequence(), lookup) }.source)
        val empty = verdict()
        assertEquals(RestoreSource.EMPTY, empty.source)
        assertFalse(empty.clean)
    }

    /** 열이 없는 것 ≠ 칸이 빈 것(7-4 rev 5) — '칸' 열을 지운 파일은 읽지 않는다. */
    @Test fun aMissingIdentityColumnStopsTheWholeSheet() {
        val v = verdict(row(1), h = headers - ColorOverrideSheet.COL_SLOT)
        assertEquals(listOf(ColorOverrideSheet.COL_SLOT), v.missingColumns)
        assertFalse(v.readable)
        assertTrue(v.entries.isEmpty())
    }

    @Test fun blockedRowsKeepTheExistingColorAndMakeTheSheetUnclean() {
        val v = verdict(
            row(1, color = "blue-ish"),
            row(2, owner = "nobody"),
            row(3, uCode = "zz"),
            row(4, uCode = "", uName = "Twin"),
            row(5, key = "eyes"),
            row(6, word = "#112233"),
            row(7, kind = "고양이"),
            row(8, word = "Teal")
        )
        assertEquals(
            listOf(Reason.BAD_COLOR, Reason.OWNER_NOT_FOUND, Reason.UNIVERSE_NOT_FOUND, Reason.UNIVERSE_AMBIGUOUS,
                Reason.FIELD_NOT_FOUND, Reason.WORD_IS_CODE, Reason.BAD_KIND),
            v.blocked.map { it.reason }
        )
        assertEquals(listOf("Teal"), v.entries.map { it.word })
        assertFalse(v.clean)
    }

    /** 코드가 있으면 코드로만 — 못 찾으면 이름으로 미루지 않는다(7장 rev 7). */
    @Test fun aUniverseCodeIsNeverReplacedByTheName() {
        val v = verdict(row(1, uCode = "zz", uName = "W"))
        assertEquals(Reason.UNIVERSE_NOT_FOUND, v.blocked.single().reason)
    }

    @Test fun theSamePairTwiceBlocksBothRows() {
        val v = verdict(row(1), row(2, word = " Harbor Skylight ", color = "#000000"), row(3, word = "Gold"))
        assertEquals(listOf(1, 2), v.blocked.filter { it.reason == Reason.DUPLICATE }.map { it.row })
        assertEquals(listOf("Gold"), v.entries.map { it.word })
    }

    @Test fun rowsOfUnselectedKindsAreNeitherReadNorBlocked() {
        val v = verdict(row(1), row(2, kind = "작품", owner = "book"), selected = setOf(Kind.CHARACTER))
        assertEquals(1, v.notSelectedRows)
        assertTrue(v.blocked.isEmpty())
        assertTrue(v.clean)
    }

    /** 같은 짝을 한 줄은 세계관코드로, 한 줄은 이름으로 적어도 — 찾고 보면 같은 짝이라 둘 다 막는다. */
    @Test fun theSamePairByCodeAndByNameIsADuplicate() {
        val v = verdict(row(1, uCode = "w", uName = ""), row(2, uCode = "", uName = "W", color = "#00ff00"))
        assertEquals(listOf(1, 2), v.blocked.filter { it.reason == Reason.DUPLICATE }.map { it.row })
        assertTrue(v.entries.isEmpty())
    }

    /** 막음 행은 제 종류를 든다 — `대상` 칸을 읽지 못한 행만 종류가 없다. */
    @Test fun aBlockedRowKeepsItsKind() {
        val v = verdict(row(1, kind = "사건", owner = "e1", color = "??"), row(2, kind = "고양이"), row(3, owner = "ann"))
        assertEquals(listOf(Kind.EVENT, null), v.blocked.map { it.kind })
    }

    @Test fun kindAcceptsStoredValues() {
        assertEquals(Kind.EVENT, Kind.of("event"))
        assertNull(Kind.of("x"))
    }
}
