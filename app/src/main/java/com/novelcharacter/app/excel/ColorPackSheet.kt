package com.novelcharacter.app.excel

import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorPackImporter

/**
 * **'색 사전' 시트** — 사용자가 들인 색 사전(설계 docs/color_pack_backup_2026-12.md 2장).
 *
 * 기본 사전은 앱에 들어 있으므로 싣지 않는다. 열은 '사전 가져오기'의 엑셀 꼴([ColorPackImporter])과 같다 —
 * 행 = 색 하나, '분류' = 사전 이름. 그래서 이 시트만 떼어 '사전 가져오기'로 읽어도 같은 사전이 된다.
 * 이 파일은 시트의 꼴과 **판정 하나**([verdict])를 든다 — 미리보기와 가져오기가 같은 판정을 읽는다.
 *
 * - 행의 해석은 '사전 가져오기'와 같은 [ColorPackImporter.Table]이 한다(규칙이 두 벌이 되지 않게).
 * - 분류가 비었거나 HEX를 읽을 수 없거나 이름이 둘 다 빈 행 = 건너뛰는 행(고지).
 * - 필수 열(분류·한국어 이름·HEX)이 하나라도 없으면 시트를 읽지 않는다 — 사전을 건드리지 않는다.
 */
object ColorPackSheet {
    const val SHEET_NAME = "색 사전"

    val REQUIRED_COLUMNS = listOf(ColorPackImporter.CATEGORY, ColorPackImporter.KOREAN, ColorPackImporter.HEX)

    fun spec() = SheetSpec(
        sheetName = SHEET_NAME,
        freezeCols = 2,  // 분류·한국어 이름 — 오른쪽으로 넘겨도 어느 사전의 어느 색인지 보인다
        columns = listOf(
            ColumnSpec(ColorPackImporter.CATEGORY, required = true, width = 5000),
            ColumnSpec(ColorPackImporter.KOREAN, required = true, width = 5000),
            ColumnSpec(ColorPackImporter.ORIGINAL, width = 5000),
            ColumnSpec(ColorPackImporter.HEX, required = true, width = 3500),
            ColumnSpec(ColorPackImporter.MEANING, width = 6000),
            ColumnSpec(ColorPackImporter.ASSOCIATION, width = 6000),
            ColumnSpec(ColorPackImporter.HEX_BASIS, width = 5000),
            ColumnSpec(ColorPackImporter.SOURCE, width = 6000)
        )
    )

    /** 한 데이터 행 — [row]는 0부터 센 시트 행 번호(고지에 쓴다), [cells]는 열 번호 → 셀 글자. */
    data class Row(val row: Int, val cells: Map<Int, String>) {
        val isBlank: Boolean get() = cells.values.all { it.isBlank() }
    }

    data class Verdict(
        val source: RestoreSource,
        val missingColumns: List<String>,
        val packs: List<ColorPack>,
        /** 건너뛴 행 번호(0부터). */
        val skippedRows: List<Int>
    ) {
        /** 시트를 읽는가 — 필수 열이 다 있을 때만. */
        val readable: Boolean get() = source != RestoreSource.MISSING && missingColumns.isEmpty()

        companion object {
            val MISSING = Verdict(RestoreSource.MISSING, emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * @param header 머리글 행(열 번호 → 글자). 시트가 없으면 null.
     * @param rows 머리글 아래 데이터 행들. 완전히 빈 행은 세지 않는다.
     */
    fun verdict(header: Map<Int, String>?, rows: Sequence<Row>): Verdict {
        if (header == null) return Verdict.MISSING
        val present = header.values.mapTo(HashSet()) { it.trim() }
        val written = rows.filterNot { it.isBlank }.toList()
        val source = if (written.isEmpty()) RestoreSource.EMPTY else RestoreSource.HAS_ROWS
        val missing = REQUIRED_COLUMNS.filter { it !in present }
        // 같은 이름의 열이 둘이어도 읽을 수 없다(어느 칸인지 모른다) — '사전 가져오기'와 같은 규칙.
        val table = (if (missing.isEmpty()) ColorPackImporter.Table.fromHeader(header) else null)
            ?: return Verdict(source, missing.ifEmpty { REQUIRED_COLUMNS.filter { name -> header.values.count { it.trim() == name } != 1 } },
                emptyList(), emptyList())
        val skipped = ArrayList<Int>()
        for (row in written) {
            val before = table.invalidRows
            table.add(row.cells)
            if (table.invalidRows > before) skipped += row.row
        }
        // 같은 색이 두 번 적혀도 하나로 — 병합('사전 가져오기')이 하는 것과 같다.
        val packs = table.packs().map { it.copy(entries = it.entries.distinct()) }
        return Verdict(source, emptyList(), packs, skipped)
    }
}
