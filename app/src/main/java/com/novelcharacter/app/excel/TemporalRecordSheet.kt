package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value

/** The sheet an author edits: one row per record. [TemporalBackupSheet] beside it remembers what was exported. */
internal object TemporalRecordSheet {
    const val NAME = "시점 기록"

    enum class Column(val header: String) {
        CHARACTER("캐릭터"), NOVEL("작품"), ITEM("항목"), KIND("종류"),
        YEAR("연도"), MONTH("월"), DAY("일"), AT("시점"), CALENDAR("시간축"),
        VALUE("값"), LAST_NAME("성"), FIRST_NAME("이름(First)"), STATE("값 상태"),
        NOTE("메모"), STATUS("기록 상태"), EVENT("연결된 사건"),
        CHARACTER_CODE("캐릭터코드"), ITEM_KEY("항목키"), TIME_CODE("시간코드"), CODE("코드")
    }

    /** Cells that only mean something together, so a file and the app are compared and settled by these. */
    enum class Part(val label: String, val columns: List<Column>) {
        STATUS("기록 상태", listOf(Column.STATUS)),
        VALUE("값", listOf(Column.VALUE, Column.LAST_NAME, Column.FIRST_NAME, Column.STATE)),
        NOTE("메모", listOf(Column.NOTE)),
        DATE("날짜", listOf(Column.YEAR, Column.MONTH, Column.DAY))
    }

    const val CHANGE = "변화"
    const val OBSERVATION = "값 확인"
    const val BEFORE = "직전"
    const val AT = "당시"
    const val AFTER = "직후"
    const val PERIOD_END = "기간 끝"
    const val TEXT = "값"
    const val UNKNOWN = "미상"
    const val CLEAR = "비움"
    const val ACTIVE = "사용"
    const val WITHDRAWN = "철회"
    const val NAME_ITEM = "이름"
    const val IMAGE_ITEM = "대표 이미지"

    private fun column(column: Column): ColumnSpec = when (column) {
        Column.CHARACTER, Column.ITEM -> ColumnSpec(column.header, required = true)
        Column.NOVEL, Column.CALENDAR -> ColumnSpec(column.header, width = 4500)
        Column.KIND -> ColumnSpec(column.header, dropdownOptions = listOf(CHANGE, OBSERVATION), width = 3000)
        Column.YEAR -> ColumnSpec(column.header, width = 3000)
        Column.MONTH, Column.DAY -> ColumnSpec(column.header, width = 2000)
        Column.AT -> ColumnSpec(column.header, dropdownOptions = listOf(BEFORE, AT, AFTER, PERIOD_END), width = 3000)
        Column.VALUE -> ColumnSpec(column.header, width = 9000, wrap = true)
        Column.LAST_NAME, Column.FIRST_NAME -> ColumnSpec(column.header, width = 3500)
        Column.STATE -> ColumnSpec(column.header, dropdownOptions = listOf(TEXT, UNKNOWN, CLEAR), width = 3000)
        Column.NOTE -> ColumnSpec(column.header, width = 9000, wrap = true)
        Column.STATUS -> ColumnSpec(column.header, dropdownOptions = listOf(ACTIVE, WITHDRAWN), width = 3000)
        Column.EVENT -> ColumnSpec(column.header, readOnly = true, width = 6000)
        Column.CHARACTER_CODE, Column.ITEM_KEY, Column.TIME_CODE, Column.CODE ->
            ColumnSpec(column.header, readOnly = true, width = 4000)
    }

    fun spec() = SheetSpec(sheetName = NAME, freezeCols = 3, columns = Column.entries.map(::column))

    /** What the sheet says about a record, apart from the names of its character, item and event. */
    fun cells(
        record: TemporalAttributeRecord, itemKey: String, basis: TemporalBasis, calendarName: String?
    ): Map<Column, String> {
        val name = record.rawText?.takeIf { record.aspect == TemporalAspect.NAME }?.let(TemporalName::parse)
        return mapOf(
            Column.KIND to if (record.kind == Kind.CHANGE) CHANGE else OBSERVATION,
            Column.YEAR to basis.year?.toString().orEmpty(),
            Column.MONTH to basis.month?.toString().orEmpty(),
            Column.DAY to basis.day?.toString().orEmpty(),
            Column.AT to when {
                basis.kind == TemporalBasisKind.PERIOD_END -> PERIOD_END
                record.phase == Phase.BEFORE -> BEFORE
                record.phase == Phase.AT -> AT
                else -> AFTER
            },
            Column.CALENDAR to calendarName.orEmpty(),
            Column.VALUE to (if (name != null) name.name else record.rawText.orEmpty()),
            Column.LAST_NAME to name?.lastName.orEmpty(),
            Column.FIRST_NAME to name?.firstName.orEmpty(),
            Column.STATE to when (record.valueKind) {
                TemporalValueKind.TEXT -> TEXT
                TemporalValueKind.UNKNOWN -> UNKNOWN
                TemporalValueKind.CLEAR -> CLEAR
            },
            Column.NOTE to record.note,
            Column.STATUS to if (record.withdrawn) WITHDRAWN else ACTIVE,
            Column.CHARACTER_CODE to record.characterCode,
            Column.ITEM_KEY to itemKey,
            Column.TIME_CODE to basis.code,
            Column.CODE to record.code
        )
    }

    fun cells(snapshot: TemporalBackupSnapshot): Map<String, Map<Column, String>> {
        val bases = snapshot.bases.associateBy { it.code }
        val calendars = snapshot.calendars.associate { it.code to it.name }
        return snapshot.records.associate { row ->
            val basis = bases.getValue(row.fact.basisCode)
            row.fact.code to cells(row.fact, row.itemKey, basis, calendars[basis.calendarCode])
        }
    }

    private val TemporalBackupSnapshot.Record.itemKey: String get() = fieldReference?.key ?: fact.fieldKeyAtCreation

    /** Equal as far as a spreadsheet can tell: a cell has a length limit, and editors rewrite line ends. */
    fun same(column: Column, left: String, right: String): Boolean = when (column) {
        Column.VALUE, Column.LAST_NAME, Column.FIRST_NAME, Column.NOTE -> left == right || stored(left) == stored(right)
        Column.YEAR, Column.MONTH, Column.DAY -> number(left) == number(right)
        else -> left.trim() == right.trim()
    }

    private fun stored(text: String): String =
        ExcelCellText.decode(ExcelCellText.encodeWithin(text, EXCEL_CELL_TEXT_LIMIT).text).replace("\r\n", "\n")

    private fun number(text: String): Any = text.trim().let { it.toIntOrNull() ?: it }

    class Unreadable(message: String) : IllegalArgumentException(message)

    fun aspect(cells: Map<Column, String>): TemporalAspect {
        val key = cells[Column.ITEM_KEY].orEmpty().trim()
        val item = cells[Column.ITEM].orEmpty().trim()
        return when {
            key.isNotEmpty() -> TemporalAspect.entries.firstOrNull { it.reservedKey == key } ?: TemporalAspect.FIELD
            item == NAME_ITEM -> TemporalAspect.NAME
            item == IMAGE_ITEM -> TemporalAspect.IMAGE
            else -> TemporalAspect.FIELD
        }
    }

    /**
     * The value these cells ask for. [previous] is what the row showed before it was edited, so that a text typed over
     * '미상', or a text deleted while the state still says '값', means what the author did rather than a contradiction.
     */
    fun value(aspect: TemporalAspect, cells: Map<Column, String>, previous: Map<Column, String>?): Value {
        val state = cells[Column.STATE].orEmpty().trim().ifEmpty { previous?.get(Column.STATE) ?: TEXT }
        if (state !in setOf(TEXT, UNKNOWN, CLEAR)) throw Unreadable("값 상태 '$state'은(는) $TEXT·$UNKNOWN·$CLEAR 중 하나여야 합니다")
        val text = text(aspect, cells)
        if (state != TEXT) {
            val typed = text.isNotEmpty() && (previous == null || !samePart(Part.VALUE.columns - Column.STATE, cells, previous))
            val stateChosen = previous == null || previous[Column.STATE] != state
            if (typed && stateChosen) throw Unreadable("값 상태는 '$state'인데 값이 적혀 있습니다")
            if (!typed) return if (state == UNKNOWN) Value.Unknown else Value.Clear
        }
        if (text.isNotEmpty()) return Value.Text(text)
        if (previous == null || previous[Column.STATE] != TEXT) {
            throw Unreadable("값이 비어 있습니다. 값을 적거나 값 상태를 '$UNKNOWN' 또는 '$CLEAR'으로 정해 주세요")
        }
        return Value.Clear
    }

    private fun text(aspect: TemporalAspect, cells: Map<Column, String>): String {
        val text = cells[Column.VALUE].orEmpty()
        if (aspect != TemporalAspect.NAME) return text
        return TemporalName(text, cells[Column.LAST_NAME].orEmpty(), cells[Column.FIRST_NAME].orEmpty()).encode()
    }

    fun date(cells: Map<Column, String>): Date? {
        fun read(column: Column): Int? {
            val text = cells[column].orEmpty().trim().ifEmpty { return null }
            return text.toIntOrNull()?.takeIf { column == Column.YEAR || it > 0 }
                ?: throw Unreadable("${column.header} '$text'을(를) 숫자로 읽을 수 없습니다")
        }
        val (year, month, day) = Part.DATE.columns.map(::read)
        if (year == null && (month != null || day != null)) throw Unreadable("월·일은 연도와 함께 적어야 합니다")
        if (month == null && day != null) throw Unreadable("일은 월과 함께 적어야 합니다")
        return year?.let { Date(it, month, day) }
    }

    fun samePart(columns: List<Column>, left: Map<Column, String>, right: Map<Column, String>): Boolean =
        columns.all { same(it, left[it].orEmpty(), right[it].orEmpty()) }

    /** How a part reads in a sentence. */
    fun describe(part: Part, cells: Map<Column, String>): String = when (part) {
        Part.STATUS -> cells[Column.STATUS].orEmpty()
        Part.NOTE -> cells[Column.NOTE].orEmpty().ifEmpty { "(없음)" }
        Part.DATE -> part.columns.map { cells[it].orEmpty().trim() }.let { (year, month, day) ->
            if (year.isEmpty()) "날짜 미정"
            else listOfNotNull("${year}년", month.takeIf { it.isNotEmpty() }?.let { "${it}월" }, day.takeIf { it.isNotEmpty() }?.let { "${it}일" })
                .joinToString(" ")
        }
        Part.VALUE -> {
            val state = cells[Column.STATE].orEmpty()
            val text = listOf(Column.VALUE, Column.LAST_NAME, Column.FIRST_NAME).map { cells[it].orEmpty() }.filter { it.isNotEmpty() }
            if (text.isEmpty()) state.ifEmpty { CLEAR }.let { if (it == TEXT) CLEAR else it } else text.joinToString(" · ")
        }
    }
}
