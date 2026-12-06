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
 * - 필수 열이 둘 이상 적혀 있어도 읽지 않는다(어느 칸인지 모른다).
 * - 덮어쓰기: 행 일부를 읽지 못한 사전은 색을 더하기만 하고([Verdict.mergeIds] — 분류가 빈 건너뛴 행이 있으면 전부),
 *   지우기는 [Verdict.mayDelete]일 때만 한다.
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
        val skippedRows: List<Int>,
        /** 둘 이상 적힌 필수 열 — 어느 칸을 읽을지 몰라 시트를 읽지 않는다. */
        val duplicateColumns: List<String> = emptyList(),
        /** 행 일부를 읽지 못한 사전 — 덮어쓰기도 이 사전은 바꾸지 않고 색을 더하기만 한다(못 읽은 색을 잃지 않게). */
        val unsureIds: Set<String> = emptySet(),
        /** 분류(사전 이름)까지 읽지 못한 행이 있는가 — 어느 사전의 행인지 모르므로 덮어쓰기가 사전을 지우지 않는다. */
        val unsureAll: Boolean = false
    ) {
        /** 시트를 읽는가 — 필수 열이 하나씩 다 있을 때만. */
        val readable: Boolean get() = source != RestoreSource.MISSING && missingColumns.isEmpty() && duplicateColumns.isEmpty()

        /**
         * 덮어쓰기가 시트에 없는 들인 사전을 **지워도 되는가** — 읽을 수 있는 행이 하나라도 있고, 분류를 모르는
         * 건너뛴 행이 없을 때만. 이 저장소의 덮어쓰기 규칙과 같다: 행을 다 지운(또는 다 못 읽은) 시트가 그 종류를
         * 통째로 없애지 않는다(`canRestore` = HAS_ROWS). 사전은 앱이 다시 지을 수 없는 사용자 파일이다.
         */
        val mayDelete: Boolean get() = readable && source == RestoreSource.HAS_ROWS && packs.isNotEmpty() && !unsureAll

        /**
         * 덮어쓰기에서도 **바꾸지 않고 더하기만** 할 사전 — 행 일부를 못 읽은 사전. 분류를 모르는 건너뛴 행이 있으면
         * 그 행이 어느 사전의 색인지 모르므로 파일의 사전 전부를 더하기만 한다(어느 사전에서도 색을 잃지 않게).
         */
        val mergeIds: Set<String> get() = if (unsureAll) unsureIds + packs.map { it.id } else unsureIds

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
        // [header]는 머리글 칸의 **원문**이어야 한다(이름→열 표로 접으면 겹친 열이 하나로 사라진다).
        val duplicated = REQUIRED_COLUMNS.filter { name -> header.values.count { it.trim() == name } > 1 }
        val table = (if (missing.isEmpty() && duplicated.isEmpty()) ColorPackImporter.Table.fromHeader(header) else null)
            ?: return Verdict(source, missing, emptyList(), emptyList(), duplicateColumns = duplicated)
        val categoryCol = header.entries.first { it.value.trim() == ColorPackImporter.CATEGORY }.key
        val skipped = ArrayList<Int>()
        val unsureIds = LinkedHashSet<String>()
        var unsureAll = false
        for (row in written) {
            val before = table.invalidRows
            table.add(row.cells)
            if (table.invalidRows > before) {
                skipped += row.row
                val category = row.cells[categoryCol].orEmpty().trim()
                if (category.isEmpty()) unsureAll = true else unsureIds += ColorPackImporter.importedId(category)
            }
        }
        // 같은 색이 두 번 적혀도 하나로 — 병합('사전 가져오기')이 하는 것과 같다.
        val packs = table.packs().map { it.copy(entries = it.entries.distinct()) }
        return Verdict(source, emptyList(), packs, skipped, unsureIds = unsureIds, unsureAll = unsureAll)
    }
}
