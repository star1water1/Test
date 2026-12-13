package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.excel.TemporalRecordSheet.Column
import com.novelcharacter.app.excel.TemporalRecordSheet.Part
import com.novelcharacter.app.excel.TemporalRecordSheet.Unreadable
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value

/**
 * Compares three states of every record: as exported, as the file now says, and as the app now holds it. Only what the
 * author changed in the file becomes a request. Where the app changed the same part differently the request is held,
 * because neither side can tell which of the two the author means now.
 */
internal object TemporalSheetMerge {
    /** A column the file does not have is absent from [cells], which is not the same as an empty cell. */
    data class Row(val line: Int, val cells: Map<Column, String>) {
        operator fun get(column: Column): String = cells[column].orEmpty().trim()
        val label: String get() = "${this[Column.CHARACTER]} · ${this[Column.ITEM]}"
    }

    sealed interface Change {
        val row: Row

        data class SetWithdrawn(override val row: Row, val code: String, val withdrawn: Boolean) : Change
        data class SetValue(override val row: Row, val code: String, val value: Value) : Change
        data class SetNote(override val row: Row, val code: String, val note: String) : Change
        data class MoveRecord(override val row: Row, val code: String, val date: Date) : Change
        /** Moves everything recorded at this occurrence. */
        data class MoveOccurrence(override val row: Row, val basisCode: String, val date: Date?) : Change
    }

    /** A change together with what it replaces, in the words of the sheet. */
    data class Request(val change: Change, val part: Part, val before: String, val after: String)

    /** [app] and [file] are the two answers. [records] is how many records the choice moves. */
    data class Conflict(val key: String, val label: String, val part: Part, val app: String, val file: String, val records: Int) {
        /** An answer is about these two values; a label may have changed with the record's date in the meantime. */
        fun asksTheSameAs(other: Conflict) = key == other.key && app == other.app && file == other.file
    }

    /** A new record whose character, item and calendar are still the author's words. */
    data class Addition(val row: Row, val kind: Kind, val phase: Phase, val atPeriodEnd: Boolean, val date: Date?, val value: Value)

    data class Rejection(val line: Int, val message: String)

    data class Plan(
        val requests: List<Request>,
        val conflicts: List<Conflict>,
        val additions: List<Addition>,
        val rejections: List<Rejection>,
        /** Rows the file did not edit, or edited to what the app already says. */
        val unchanged: Int,
        /** Unedited rows of records this app does not have. They are not brought back by an edit of something else. */
        val absent: Int
    )

    private const val AS_NEW = "새 기록으로 넣으려면 '코드'와 '시간코드' 칸을 비워 주세요"

    /** [accepted] are the conflicts the author settled for the file. Any other conflict stays held. */
    fun plan(
        base: TemporalBackupSnapshot?, current: TemporalBackupSnapshot, rows: List<Row>, accepted: Set<Conflict> = emptySet()
    ): Plan = Planner(base, current, accepted).run(rows)

    private class Planner(
        base: TemporalBackupSnapshot?, private val current: TemporalBackupSnapshot, private val accepted: Set<Conflict>
    ) {
        private val exported = base?.let(TemporalRecordSheet::cells)
        private val present = TemporalRecordSheet.cells(current)
        private val facts = current.records.associateBy { it.fact.code }
        private val bases = current.bases.associateBy { it.code }
        private val eventOwned = current.eventBases.orEmpty().filter { it.attached }.mapTo(hashSetOf()) { it.basisCode }

        private val requests = mutableListOf<Request>()
        private val conflicts = linkedMapOf<String, Conflict>()
        private val additions = mutableListOf<Addition>()
        private val rejections = mutableListOf<Rejection>()
        private val moves = linkedMapOf<String, MutableList<Move>>()
        private var unchanged = 0
        private var absent = 0

        private class Move(val row: Row, val date: Date?, val asked: Map<Column, String>, val appMoved: Boolean)

        fun run(rows: List<Row>): Plan {
            val (coded, new) = rows.partition { it[Column.CODE].isNotEmpty() }
            for (row in new) attempt(row) { add(row) }
            for ((code, copies) in coded.groupBy { it[Column.CODE] }) {
                val row = copies.first()
                if (copies.any { it.cells != row.cells }) {
                    copies.forEach { reject(it, "같은 코드의 행이 ${copies.size}개인데 내용이 서로 다릅니다. $AS_NEW") }
                } else attempt(row) { compare(code, row) }
            }
            for ((basis, asked) in moves) move(basis, asked)
            return Plan(requests, conflicts.values.toList(), additions, rejections.sortedBy { it.line }, unchanged, absent)
        }

        private fun attempt(row: Row, read: () -> Unit) = try {
            read()
        } catch (problem: Unreadable) {
            reject(row, checkNotNull(problem.message))
        }

        private fun reject(row: Row, message: String) {
            rejections.add(Rejection(row.line, message))
        }

        private fun compare(code: String, row: Row) {
            val before = exported?.get(code)
            val now = present[code]
            val edited = Part.entries.filter { part ->
                part.columns.any { it in row.cells } &&
                    (before == null || !TemporalRecordSheet.samePart(part.columns, row.over(before), before))
            }
            if (now == null) {
                if (before != null && edited.isEmpty()) absent++
                else reject(row, "이 앱에 없는 기록입니다. $AS_NEW")
                return
            }
            // A row is told apart by these, so changing one describes a different record.
            val origin = before ?: now
            for (column in listOf(Column.KIND, Column.AT, Column.CALENDAR, Column.CHARACTER_CODE, Column.ITEM_KEY, Column.TIME_CODE)) {
                val written = row.cells[column] ?: continue
                if (!TemporalRecordSheet.same(column, written, origin.getValue(column))) {
                    throw Unreadable("'${column.header}'은(는) 이미 있는 기록에서 바꿀 수 없습니다. $AS_NEW")
                }
            }
            val wanted = edited.filterNot { TemporalRecordSheet.samePart(it.columns, row.over(before ?: now), now) }
            if (wanted.isEmpty()) {
                unchanged++
                return
            }
            val fact = facts.getValue(code)
            if (!fact.hasCharacterReference || (fact.fact.aspect == TemporalAspect.FIELD && fact.fieldReference == null)) {
                throw Unreadable("이 기록의 캐릭터나 항목이 지워져 있어 고칠 수 없습니다")
            }
            // Everything is read before anything is asked for, so an unreadable cell leaves the whole row as it was.
            val asked = row.over(before ?: now)
            val status = asked[Column.STATUS].orEmpty().trim()
            if (Part.STATUS in wanted && status !in setOf(TemporalRecordSheet.ACTIVE, TemporalRecordSheet.WITHDRAWN)) {
                throw Unreadable("기록 상태는 '${TemporalRecordSheet.ACTIVE}' 또는 '${TemporalRecordSheet.WITHDRAWN}'이어야 합니다")
            }
            val basis = bases.getValue(fact.fact.basisCode)
            val periodEnd = basis.kind == TemporalBasisKind.PERIOD_END
            val date = if (Part.DATE in wanted) TemporalRecordSheet.date(asked) else null
            if (Part.DATE in wanted) when {
                basis.code in eventOwned ->
                    throw Unreadable("이 기록의 날짜는 연결된 사건을 따릅니다. '사건 연표' 시트에서 사건의 날짜를 고쳐 주세요")
                periodEnd && date == null -> throw Unreadable("'${TemporalRecordSheet.PERIOD_END}' 기록에는 날짜가 있어야 합니다")
                basis.calendarCode == null -> throw Unreadable("시간축이 정해지지 않은 기록이라 날짜를 적을 수 없습니다")
            }
            val value = if (Part.VALUE in wanted) TemporalRecordSheet.value(fact.fact.aspect, asked, before ?: now) else null

            // Parts are visited in order, so the record is in use again before its contents are corrected.
            var withdrawn = fact.fact.withdrawn
            for (part in wanted) {
                val appChanged = before == null || !TemporalRecordSheet.samePart(part.columns, now, before)
                if (part == Part.DATE && !periodEnd) {
                    moves.getOrPut(basis.code) { mutableListOf() }.add(Move(row, date, asked, appChanged))
                    continue
                }
                if (appChanged && !settled(Conflict("$code/$part", label(row, now), part,
                        TemporalRecordSheet.describe(part, now), TemporalRecordSheet.describe(part, asked), 1))) continue
                if (part == Part.STATUS) withdrawn = status == TemporalRecordSheet.WITHDRAWN
                else if (fact.fact.withdrawn && withdrawn) {
                    reject(row, "철회한 기록의 ${part.label}은(는) 고칠 수 없습니다. 기록 상태를 '${TemporalRecordSheet.ACTIVE}'으로 함께 바꿔 주세요")
                    continue
                }
                val change = when (part) {
                    Part.STATUS -> Change.SetWithdrawn(row, code, withdrawn)
                    Part.VALUE -> Change.SetValue(row, code, checkNotNull(value))
                    Part.NOTE -> Change.SetNote(row, code, asked.getValue(Column.NOTE))
                    Part.DATE -> Change.MoveRecord(row, code, checkNotNull(date))
                }
                requests.add(Request(change, part, TemporalRecordSheet.describe(part, now), TemporalRecordSheet.describe(part, asked)))
            }
        }

        /** Rows that share an occurrence share its date, so whichever of them were edited have to ask for the same one. */
        private fun move(basisCode: String, asked: List<Move>) {
            val first = asked.first()
            if (asked.any { it.date != first.date }) {
                asked.forEach { reject(it.row, "같은 때를 함께 쓰는 행들의 날짜가 파일 안에서 서로 다릅니다. 날짜를 같게 적어 주세요") }
                return
            }
            val now = present.values.first { it[Column.TIME_CODE] == basisCode }
            val app = TemporalRecordSheet.describe(Part.DATE, now)
            val file = TemporalRecordSheet.describe(Part.DATE, first.asked)
            val records = current.records.count { it.fact.basisCode == basisCode && !it.fact.withdrawn }
            if (asked.any { it.appMoved } &&
                !settled(Conflict("$basisCode/${Part.DATE}", label(first.row, now), Part.DATE, app, file, records))) return
            requests.add(Request(Change.MoveOccurrence(first.row, basisCode, first.date), Part.DATE, app, file))
        }

        /** One item has many records, so the author is told which time this one is about. */
        private fun label(row: Row, now: Map<Column, String>) =
            "${row.label} · ${TemporalRecordSheet.describe(Part.DATE, now)} ${now[Column.AT].orEmpty()}"

        private fun settled(conflict: Conflict): Boolean {
            if (accepted.any { it.asksTheSameAs(conflict) }) return true
            conflicts[conflict.key] = conflict
            return false
        }

        private fun add(row: Row) {
            if (row[Column.CHARACTER].isEmpty() && row[Column.CHARACTER_CODE].isEmpty()) throw Unreadable("캐릭터를 적어 주세요")
            if (row[Column.ITEM].isEmpty() && row[Column.ITEM_KEY].isEmpty()) throw Unreadable("항목을 적어 주세요")
            val kind = when (val text = row[Column.KIND]) {
                "", TemporalRecordSheet.CHANGE -> Kind.CHANGE
                TemporalRecordSheet.OBSERVATION -> Kind.OBSERVATION
                else -> throw Unreadable("종류 '$text'은(는) ${TemporalRecordSheet.CHANGE}·${TemporalRecordSheet.OBSERVATION} 중 하나여야 합니다")
            }
            val at = row[Column.AT].ifEmpty {
                if (kind == Kind.CHANGE || row[Column.TIME_CODE].isNotEmpty()) TemporalRecordSheet.AFTER else TemporalRecordSheet.PERIOD_END
            }
            val phase = when (at) {
                TemporalRecordSheet.BEFORE -> Phase.BEFORE
                TemporalRecordSheet.AT, TemporalRecordSheet.PERIOD_END -> Phase.AT
                TemporalRecordSheet.AFTER -> Phase.AFTER
                else -> throw Unreadable("시점 '$at'은(는) ${TemporalRecordSheet.BEFORE}·${TemporalRecordSheet.AT}·" +
                    "${TemporalRecordSheet.AFTER}·${TemporalRecordSheet.PERIOD_END} 중 하나여야 합니다")
            }
            val periodEnd = at == TemporalRecordSheet.PERIOD_END
            if (row[Column.STATUS] == TemporalRecordSheet.WITHDRAWN) throw Unreadable("새 기록을 철회한 상태로 넣을 수 없습니다")
            val date = TemporalRecordSheet.date(row.cells)
            if (periodEnd && date == null) throw Unreadable("'${TemporalRecordSheet.PERIOD_END}' 기록에는 날짜가 있어야 합니다")
            additions.add(Addition(row, kind, phase, periodEnd, date,
                TemporalRecordSheet.value(TemporalRecordSheet.aspect(row.cells), row.cells, previous = null)))
        }

        /** The columns this file left out read as they were. */
        private fun Row.over(reference: Map<Column, String>): Map<Column, String> = reference + cells
    }
}
