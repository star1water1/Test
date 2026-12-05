package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.ColorOverrideKeys
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.util.color.ColorValue

/**
 * **'색 짝' 시트** — 캐릭터·작품·사건이 말에 따로 붙인 색(설계 docs/color_owner_override_design_2026-12.md 7장).
 *
 * 행 = 짝 하나. 이 파일은 시트의 꼴과 **판정 하나**([verdict])를 든다 — 미리보기 분석·가져오기·덮어쓰기
 * 가드가 모두 이 판정만 읽는다(7-4: 셋이 따로 세면 미리보기와 실제가 어긋난다).
 *
 * - `색` 빈 칸 = 그 짝을 지우라는 뜻. 읽을 수 없는 색 = 막음 행(기존 유지 + 고지).
 * - 필드의 구역은 `세계관코드`(필드의 세계관)로 — 코드가 있으면 코드로만 찾고, 못 찾으면 막는다(이름으로 미루지 않는다).
 *   코드가 비면 이름으로 — 같은 이름이 둘 이상이면 막는다. 둘 다 비면 전역 구역.
 * - 열이 **없는 것**과 셀이 **빈 것**은 다르다 — 필수 열이 하나라도 없으면 시트를 읽지 않는다(7-4 rev 5).
 */
object ColorOverrideSheet {
    const val SHEET_NAME = "색 짝"

    const val COL_KIND = "대상"
    const val COL_OWNER_CODE = "대상코드"
    const val COL_OWNER_NAME = "대상이름"
    const val COL_UNIVERSE = "세계관"
    const val COL_UNIVERSE_CODE = "세계관코드"
    const val COL_FIELD_KEY = "필드키"
    const val COL_SLOT = "칸"
    const val COL_WORD = "말"
    const val COL_COLOR = "색"

    /** 정체를 이루는 열 — 하나라도 없으면 시트를 읽지 않는다. `대상이름`만 읽기 전용 참고 열이다. */
    val REQUIRED_COLUMNS = listOf(
        COL_KIND, COL_OWNER_CODE, COL_UNIVERSE, COL_UNIVERSE_CODE, COL_FIELD_KEY, COL_SLOT, COL_WORD, COL_COLOR
    )

    enum class Kind(val label: String, val entityType: String) {
        CHARACTER("캐릭터", FieldDefinition.ENTITY_CHARACTER),
        NOVEL("작품", FieldDefinition.ENTITY_NOVEL),
        EVENT("사건", FieldDefinition.ENTITY_EVENT);

        companion object {
            /** 한국어 말과 저장값(`character` 등)을 모두 받는다 — 외부 도구가 저장값을 쓸 수도 있다. */
            fun of(text: String): Kind? {
                val t = text.trim()
                return entries.firstOrNull { it.label == t || it.entityType.equals(t, ignoreCase = true) }
            }
        }
    }

    fun spec(universeNames: List<String> = emptyList()) = SheetSpec(
        sheetName = SHEET_NAME,
        freezeCols = 3,  // 대상·대상코드·대상이름 — 오른쪽으로 넘겨도 짝의 주인이 보인다 (V-6)
        columns = listOf(
            ColumnSpec(COL_KIND, required = true, dropdownOptions = Kind.entries.map { it.label }, width = 3000),
            ColumnSpec(COL_OWNER_CODE, required = true, width = 4000),
            ColumnSpec(COL_OWNER_NAME, readOnly = true, width = 6000),
            ColumnSpec(COL_UNIVERSE, dropdownOptions = universeNames.takeIf { it.isNotEmpty() }, width = 5000),
            ColumnSpec(COL_UNIVERSE_CODE, width = 4000),
            ColumnSpec(COL_FIELD_KEY, required = true, width = 5000),
            ColumnSpec(COL_SLOT, width = 3500),
            ColumnSpec(COL_WORD, required = true, width = 6000),
            ColumnSpec(COL_COLOR, width = 3500)
        )
    )

    /** 한 행의 셀 글자(빈 열은 ""). [row]는 0부터 센 시트 행 번호 — 고지에 쓴다. */
    data class Cells(
        val row: Int,
        val kind: String,
        val ownerCode: String,
        val universeName: String,
        val universeCode: String,
        val fieldKey: String,
        val slot: String,
        val word: String,
        val color: String
    ) {
        val isBlank: Boolean
            get() = kind.isBlank() && ownerCode.isBlank() && fieldKey.isBlank() && word.isBlank() && color.isBlank()
    }

    /**
     * 판정이 묻는 것. 미리보기는 DB + 이 파일이 만들 것(임시 id · 만들 필드 · 만들 세계관)을, 가져오기는 그 시점 DB를 본다.
     * [universeByCode]·[universesByName]에서 null/빈 목록은 '못 찾음'.
     */
    interface Lookup {
        suspend fun owner(kind: Kind, code: String): Long?
        fun universeByCode(code: String): Long?
        fun universesByName(name: String): List<Long>
        suspend fun field(kind: Kind, universeId: Long?, key: String): Long?
    }

    /**
     * 덮어쓰기 가드가 지우기 **전에** 묻는 자리 — 그때는 이 파일의 주인·필드·세계관이 아직 심어지지 않았다.
     * 그래서 주인·필드·세계관 코드는 '찾았다'로 두고 행의 꼴(필수 칸·색·말·대상·중복)만 본다.
     * 실제 적용 때 못 찾은 행은 그 자리에서 건너뛰고 고지한다.
     */
    object ShapeOnly : Lookup {
        override suspend fun owner(kind: Kind, code: String): Long = 0L
        override fun universeByCode(code: String): Long = 0L
        override fun universesByName(name: String): List<Long> = listOf(0L)
        override suspend fun field(kind: Kind, universeId: Long?, key: String): Long = 0L
    }

    /** 반영할 짝 하나. [color]가 null이면 지우기. */
    data class Entry(
        val row: Int,
        val kind: Kind,
        val ownerId: Long,
        val fieldId: Long,
        val slot: String,
        val wordKey: String,
        val word: String,
        val color: String?
    ) {
        val key get() = Key(kind, ownerId, fieldId, slot, wordKey)
    }

    data class Key(val kind: Kind, val ownerId: Long, val fieldId: Long, val slot: String, val wordKey: String)

    enum class Reason {
        BAD_KIND, NO_OWNER_CODE, OWNER_NOT_FOUND, UNIVERSE_NOT_FOUND, UNIVERSE_AMBIGUOUS,
        NO_FIELD_KEY, FIELD_NOT_FOUND, NO_WORD, WORD_IS_CODE, BAD_COLOR, DUPLICATE
    }

    /**
     * 막음 행. [kind]는 그 행의 대상 종류 — `대상` 칸을 읽지 못한 행만 null이다.
     * 덮어쓰기 가드가 **그 종류의 주인 삭제만** 막게 쓴다(사건 행의 오타가 캐릭터 덮어쓰기를 막지 않게).
     */
    data class Blocked(val row: Int, val reason: Reason, val detail: String, val kind: Kind? = null)

    data class Verdict(
        val source: RestoreSource,
        val missingColumns: List<String>,
        val entries: List<Entry>,
        val blocked: List<Blocked>,
        /** 대상 종류가 이번 가져오기 항목에서 빠져 읽지 않은 행 수 — 막음이 아니다(그 종류는 건드리지 않는다). */
        val notSelectedRows: Int = 0
    ) {
        /** 시트를 읽는가 — 필수 열이 다 있을 때만. */
        val readable: Boolean get() = source != RestoreSource.MISSING && missingColumns.isEmpty()

        /** 덮어쓰기가 '시트에 없는 짝'을 지워도 되는가(7-4). */
        val clean: Boolean get() = source == RestoreSource.HAS_ROWS && missingColumns.isEmpty() && blocked.isEmpty()

        /** [kinds] 종류의 주인 삭제를 막는 행 수 — 종류를 알 수 없는 행은 어느 종류든 막는다. */
        fun blockedFor(kinds: Set<Kind>): Int = blocked.count { it.kind == null || it.kind in kinds }

        companion object {
            val MISSING = Verdict(RestoreSource.MISSING, emptyList(), emptyList(), emptyList())
        }
    }

    /**
     * @param headers 시트의 머리글(없는 시트는 null)
     * @param rows 데이터 행들(머리글 아래). 완전히 빈 행은 세지 않는다.
     * @param selected 이번 가져오기가 다루는 대상 종류 — 빠진 종류의 행은 [Verdict.notSelectedRows]로만 센다.
     */
    suspend fun verdict(
        headers: Collection<String>?,
        rows: Sequence<Cells>,
        lookup: Lookup,
        selected: Set<Kind> = Kind.entries.toSet()
    ): Verdict {
        if (headers == null) return Verdict.MISSING
        val present = headers.mapTo(HashSet()) { it.trim() }
        val missing = REQUIRED_COLUMNS.filter { it !in present }
        val written = rows.filterNot { it.isBlank }.toList()
        val source = if (written.isEmpty()) RestoreSource.EMPTY else RestoreSource.HAS_ROWS
        if (missing.isNotEmpty()) return Verdict(source, missing, emptyList(), emptyList())

        val entries = ArrayList<Entry>()
        val blocked = ArrayList<Blocked>()
        var notSelected = 0
        // 같은 짝이 두 번 나오면 둘 다 막는다 — 어느 쪽이 맞는지 알 수 없다(7-4).
        // 정체는 글자 그대로의 열쇠로 잰다: 덮어쓰기 가드([ShapeOnly])도 같은 답을 내야 한다.
        val firstRowOf = HashMap<List<String>, Int>()
        val duplicated = HashSet<List<String>>()
        val textKeyOf = HashMap<Int, List<String>>()
        val kindOf = HashMap<Int, Kind>()

        for (cells in written) {
            val kind = Kind.of(cells.kind)
            if (kind == null) {
                blocked += Blocked(cells.row, Reason.BAD_KIND, cells.kind); continue
            }
            if (kind !in selected) { notSelected++; continue }
            kindOf[cells.row] = kind
            fun block(reason: Reason, detail: String) { blocked += Blocked(cells.row, reason, detail, kind) }
            val ownerCode = cells.ownerCode.trim()
            if (ownerCode.isEmpty()) { block(Reason.NO_OWNER_CODE, ""); continue }
            val fieldKey = cells.fieldKey.trim()
            if (fieldKey.isEmpty()) { block(Reason.NO_FIELD_KEY, ""); continue }
            val word = cells.word.trim()
            if (word.isEmpty()) { block(Reason.NO_WORD, ""); continue }
            val wordKey = ColorOverrideKeys.wordKey(word)
            // 짝은 글자로 적은 말에만 붙는다(설계 1장) — 색 코드인 말은 그 자체가 색이다.
            if (ColorValue.exactRgb(wordKey) != null) { block(Reason.WORD_IS_CODE, word); continue }
            val colorText = cells.color.trim()
            val color = if (colorText.isEmpty()) null else {
                val rgb = ColorValue.exactRgb(colorText)
                if (rgb == null) { block(Reason.BAD_COLOR, colorText); continue }
                ColorValue.format(rgb)
            }
            val slot = ColorOverrideKeys.slot(cells.slot)
            val uCode = cells.universeCode.trim()
            val uName = cells.universeName.trim()
            val textKey = listOf(kind.name, ownerCode, if (uCode.isNotEmpty()) "#$uCode" else uName, fieldKey, slot, wordKey)
            textKeyOf[cells.row] = textKey
            firstRowOf.putIfAbsent(textKey, cells.row)?.let { duplicated += textKey }

            val universeId: Long? = when {
                FieldScopeCell.isGlobal(uName, uCode) -> null
                uCode.isNotEmpty() -> lookup.universeByCode(uCode)
                    ?: run { block(Reason.UNIVERSE_NOT_FOUND, uCode); null }
                    ?: continue
                else -> {
                    val found = lookup.universesByName(uName)
                    when {
                        found.isEmpty() -> { block(Reason.UNIVERSE_NOT_FOUND, uName); continue }
                        found.size > 1 -> { block(Reason.UNIVERSE_AMBIGUOUS, uName); continue }
                        else -> found.single()
                    }
                }
            }
            val ownerId = lookup.owner(kind, ownerCode)
            if (ownerId == null) { block(Reason.OWNER_NOT_FOUND, ownerCode); continue }
            val fieldId = lookup.field(kind, universeId, fieldKey)
            if (fieldId == null) { block(Reason.FIELD_NOT_FOUND, fieldKey); continue }
            entries += Entry(cells.row, kind, ownerId, fieldId, slot, wordKey, word, color)
        }

        val dupRows = textKeyOf.filterValues { it in duplicated }.keys.toMutableSet()
        // 글자가 달라도 **찾고 보니 같은 짝**이면 역시 중복이다 — 한 줄은 세계관코드로, 한 줄은 이름으로 적은 경우.
        // [ShapeOnly]는 id를 모르므로(모두 0) 이 검사를 하지 않는다 — 가드는 꼴만 본다는 약속 그대로다.
        if (lookup !== ShapeOnly) {
            entries.groupBy { it.key }.values.filter { it.size > 1 }.forEach { same -> same.mapTo(dupRows) { it.row } }
        }
        if (dupRows.isNotEmpty()) {
            entries.removeAll { it.row in dupRows }
            blocked.removeAll { it.row in dupRows }
            dupRows.sorted().forEach { blocked += Blocked(it, Reason.DUPLICATE, "", kindOf[it]) }
        }
        blocked.sortBy { it.row }
        return Verdict(source, emptyList(), entries, blocked, notSelected)
    }

    /** 막음 행 하나를 사용자가 읽는 말로 — 무엇을 고치면 되는지가 보이게. */
    fun describe(b: Blocked): String = when (b.reason) {
        Reason.BAD_KIND -> "'대상' 칸 '${b.detail}'을(를) 알 수 없습니다(캐릭터·작품·사건 중 하나)"
        Reason.NO_OWNER_CODE -> "'대상코드'가 비어 어느 대상의 색인지 확정할 수 없습니다"
        Reason.OWNER_NOT_FOUND -> "대상(코드 '${b.detail}')을 찾을 수 없습니다"
        Reason.UNIVERSE_NOT_FOUND -> "세계관 '${b.detail}'을(를) 찾을 수 없습니다"
        Reason.UNIVERSE_AMBIGUOUS -> "이름이 '${b.detail}'인 세계관이 둘 이상입니다 — '세계관코드'를 채워 주세요"
        Reason.NO_FIELD_KEY -> "'필드키'가 비었습니다"
        Reason.FIELD_NOT_FOUND -> "필드 키 '${b.detail}'을(를) 그 구역에서 찾을 수 없습니다"
        Reason.NO_WORD -> "'말'이 비었습니다"
        Reason.WORD_IS_CODE -> "'말' 칸 '${b.detail}'은(는) 색 코드라 따로 색을 붙일 수 없습니다"
        Reason.BAD_COLOR -> "'색' 칸 '${b.detail}'을(를) 색으로 읽을 수 없습니다(#RRGGBB) — 기존 색을 유지합니다"
        Reason.DUPLICATE -> "같은 짝이 시트에 두 번 나와 어느 쪽이 맞는지 알 수 없습니다"
    }
}
