package com.novelcharacter.app.excel

import com.novelcharacter.app.util.color.ColorNameMemoryBook
import com.novelcharacter.app.util.color.ColorValue

/**
 * **'자동 색' 시트** — 색 사전이 말에 처음 답해 기억한 색(설계 docs/color_name_memory_design_2026-12.md 5장).
 *
 * 사용자가 직접 정한 색('필드 데이터'의 '색', '색 짝')과 시트를 갈라, 내보낸 파일에서 자동인지 직접인지 구분된다.
 * 행 = 기억한 말 하나. 이 파일은 시트의 꼴과 **판정 하나**([verdict])를 든다 — 미리보기와 가져오기가 같은 판정을 읽는다.
 *
 * - 말이 비었거나 색을 읽을 수 없는 행 = 막음 행(그 말의 기존 기억 유지 + 고지).
 * - '색'이 '내보낸 색'과 다른 행(엑셀에서 고쳤거나 새로 적은 행)은 출처를 [ColorNameMemoryBook.USER_SOURCE]로
 *   바꾼다 — 사전이 붙인 색과 사용자가 정한 색이 다시 내보낼 때도 구분된다. '내보낸 색' 열이 없는 파일(이 열이
 *   생기기 전에 내보낸 것)은 고쳤는지 알 수 없으므로 파일의 출처를 그대로 쓴다.
 * - 같은 말이 두 번 나오면 둘 다 막는다 — 어느 쪽이 맞는지 알 수 없다('색 짝'과 같은 규칙).
 * - 필수 열(말·색)이 하나라도 없으면 시트를 읽지 않는다.
 */
object ColorMemorySheet {
    const val SHEET_NAME = "자동 색"

    const val COL_WORD = "말"
    const val COL_COLOR = "색"
    /** 내보낼 때의 색(회색) — '색'과 견줘 엑셀에서 고쳤는지 안다. */
    const val COL_EXPORTED = "내보낸 색"
    const val COL_SOURCE = "출처"
    const val COL_REMEMBERED_AT = "기억일"

    val REQUIRED_COLUMNS = listOf(COL_WORD, COL_COLOR)

    /** 가져온 행에 출처가 비어 있을 때 남기는 이름. */
    const val IMPORTED_SOURCE = "가져오기"

    fun spec() = SheetSpec(
        sheetName = SHEET_NAME,
        freezeCols = 1,  // 말 — 오른쪽으로 넘겨도 어느 말인지 보인다
        columns = listOf(
            ColumnSpec(COL_WORD, required = true, width = 6000),
            ColumnSpec(COL_COLOR, required = true, width = 3500),
            ColumnSpec(COL_EXPORTED, readOnly = true, width = 3500),
            ColumnSpec(COL_SOURCE, readOnly = true, width = 6000),
            ColumnSpec(COL_REMEMBERED_AT, readOnly = true, millis = true, width = 4500)
        )
    )

    /**
     * 한 행의 셀 글자(빈 칸은 ""). [row]는 0부터 센 시트 행 번호 — 고지에 쓴다.
     * [exported]는 '내보낸 색' 칸 — 그 **열이 없으면** null이다(빈 칸 ""과 구분한다).
     */
    data class Cells(val row: Int, val word: String, val color: String, val source: String, val exported: String? = null) {
        val isBlank: Boolean get() = word.isBlank() && color.isBlank()
    }

    data class Entry(val row: Int, val key: String, val word: String, val rgb: Int, val source: String)

    enum class Reason(val message: String) {
        BLANK_WORD("'말' 칸이 비어 있습니다"),
        BAD_COLOR("'색'을 읽을 수 없습니다 — #RRGGBB로 적어 주세요"),
        DUPLICATE("같은 말이 다른 행에도 있어 어느 색인지 알 수 없습니다")
    }

    /** 막음 행 — [key]가 있으면 그 말의 기존 기억은 남긴다. */
    data class Blocked(val row: Int, val reason: Reason, val key: String?, val detail: String)

    data class Verdict(
        val source: RestoreSource,
        val missingColumns: List<String>,
        val entries: List<Entry>,
        val blocked: List<Blocked>
    ) {
        /** 시트를 읽는가 — 필수 열이 다 있을 때만. */
        val readable: Boolean get() = source != RestoreSource.MISSING && missingColumns.isEmpty()

        /** 막음 행이 가리키는 말 — 덮어쓰기도 이 말들의 기존 기억은 남긴다. */
        val keptKeys: Set<String> get() = blocked.mapNotNullTo(HashSet()) { it.key }

        companion object {
            val MISSING = Verdict(RestoreSource.MISSING, emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * @param headers 시트의 머리글(없는 시트는 null)
     * @param rows 데이터 행들(머리글 아래). 완전히 빈 행은 세지 않는다.
     */
    fun verdict(headers: Collection<String>?, rows: Sequence<Cells>): Verdict {
        if (headers == null) return Verdict.MISSING
        val present = headers.mapTo(HashSet()) { it.trim() }
        val missing = REQUIRED_COLUMNS.filter { it !in present }
        val written = rows.filterNot { it.isBlank }.toList()
        val source = if (written.isEmpty()) RestoreSource.EMPTY else RestoreSource.HAS_ROWS
        if (missing.isNotEmpty()) return Verdict(source, missing, emptyList(), emptyList())

        val blocked = ArrayList<Blocked>()
        val candidates = ArrayList<Entry>()
        for (cells in written) {
            val word = cells.word.trim()
            val key = ColorNameMemoryBook.key(word)
            if (key.isEmpty()) {
                blocked += Blocked(cells.row, Reason.BLANK_WORD, null, cells.color); continue
            }
            val rgb = ColorValue.exactRgb(cells.color)
            if (rgb == null) {
                blocked += Blocked(cells.row, Reason.BAD_COLOR, key, "$word: ${cells.color}"); continue
            }
            val edited = cells.exported != null && ColorValue.exactRgb(cells.exported) != rgb
            val source = if (edited) ColorNameMemoryBook.USER_SOURCE else cells.source.trim().ifEmpty { IMPORTED_SOURCE }
            candidates += Entry(cells.row, key, word, rgb, source)
        }
        // 같은 말은 막음 행과 겹쳐도 겹침이다 — 그 말의 색을 정할 수 없다.
        val counts = (candidates.map { it.key } + blocked.mapNotNull { it.key }).groupingBy { it }.eachCount()
        val entries = ArrayList<Entry>()
        for (entry in candidates) {
            if ((counts[entry.key] ?: 0) > 1) blocked += Blocked(entry.row, Reason.DUPLICATE, entry.key, entry.word)
            else entries += entry
        }
        blocked.sortBy { it.row }
        return Verdict(source, emptyList(), entries, blocked)
    }
}
