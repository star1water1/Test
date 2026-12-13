package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.model.TemporalAttributeRecord
import com.novelcharacter.app.data.model.TemporalBasis
import com.novelcharacter.app.data.model.TemporalBasisKind
import com.novelcharacter.app.data.model.TemporalCalendar
import com.novelcharacter.app.data.model.TemporalValueKind
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import com.novelcharacter.app.excel.TemporalRecordSheet.Column
import com.novelcharacter.app.excel.TemporalRecordSheet.Part
import com.novelcharacter.app.excel.TemporalSheetMerge.Change
import com.novelcharacter.app.excel.TemporalSheetMerge.Plan
import com.novelcharacter.app.excel.TemporalSheetMerge.Row
import com.novelcharacter.app.util.TemporalFieldResolver.Date
import com.novelcharacter.app.util.TemporalFieldResolver.Kind
import com.novelcharacter.app.util.TemporalFieldResolver.Phase
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 설계 10.1.1의 표 — 내보낼 때(B)·파일(F)·지금의 앱(C) 세 상태에서 무엇을 요청으로 볼 것인가. */
class TemporalSheetMergeTest {
    private val change = TemporalBasis("change", "cal", TemporalBasisKind.OCCURRENCE, 1300, null, null, null)
    private val end = TemporalBasis("end", "cal", TemporalBasisKind.PERIOD_END, 1310, null, null, "1310//")
    private val before = record("before", "change", "검정", Phase.BEFORE, Kind.OBSERVATION)
    private val after = record("after", "change", "금발", Phase.AFTER)
    private val checked = record("checked", "end", "은발", Phase.AT, Kind.OBSERVATION)
    private val base = snapshot(listOf(change, end), before, after, checked)

    private fun record(code: String, basis: String, value: String, phase: Phase, kind: Kind = Kind.CHANGE) = TemporalAttributeRecord(
        code, null, "hero", null, "hair", "world", basis, phase, kind, TemporalValueKind.TEXT, value, ""
    )

    private fun snapshot(bases: List<TemporalBasis>, vararg records: TemporalAttributeRecord) = TemporalBackupSnapshot(
        listOf(TemporalCalendar("cal", "제국력")), bases, emptyList(),
        records.map {
            TemporalBackupSnapshot.Record(it, true,
                if (it.aspect == TemporalAspect.FIELD) TemporalBackupSnapshot.FieldReference("world", "hair") else null)
        }
    )

    private fun TemporalBackupSnapshot.row(code: String, vararg edits: Pair<Column, String>, line: Int = 2) =
        Row(line, TemporalRecordSheet.cells(this).getValue(code) + mapOf(Column.CHARACTER to "주인공", Column.ITEM to "머리색") + edits)

    private fun Plan.changes() = requests.map { it.change }

    @Test fun `고치지 않은 칸은 그사이 앱이 바뀌었어도 되돌리지 않는다`() {
        val current = snapshot(listOf(change.copy(year = 1301), end), before, after.copy(rawText = "백금발", revision = 1), checked)
        val plan = TemporalSheetMerge.plan(base, current, listOf("before", "after", "checked").map { base.row(it) })
        assertTrue(plan.requests.isEmpty() && plan.conflicts.isEmpty() && plan.rejections.isEmpty())
        assertEquals(3, plan.unchanged)
    }

    @Test fun `파일에서만 고친 칸은 그 칸만 적용한다`() {
        val row = base.row("after", Column.VALUE to "백금발")
        val current = snapshot(listOf(change, end), before, after.copy(note = "앱에서 적은 메모"), checked)
        val plan = TemporalSheetMerge.plan(base, current, listOf(row))
        assertEquals(listOf(Change.SetValue(row, "after", Value.Text("백금발"))), plan.changes())
        assertEquals("금발" to "백금발", plan.requests.single().let { it.before to it.after })
    }

    @Test fun `양쪽이 같은 값으로 고쳤으면 쓸 것이 없다`() {
        val current = snapshot(listOf(change, end), before, after.copy(rawText = "백금발"), checked)
        val plan = TemporalSheetMerge.plan(base, current, listOf(base.row("after", Column.VALUE to "백금발")))
        assertTrue(plan.requests.isEmpty() && plan.conflicts.isEmpty())
        assertEquals(1, plan.unchanged)
    }

    @Test fun `서로 다르게 고쳤으면 보류하고 파일을 고른 것만 적용한다`() {
        val row = base.row("after", Column.VALUE to "백금발", Column.NOTE to "파일 메모")
        val current = snapshot(listOf(change, end), before, after.copy(rawText = "갈색"), checked)
        val held = TemporalSheetMerge.plan(base, current, listOf(row))
        val conflict = held.conflicts.single()
        assertEquals(Triple(Part.VALUE, "갈색", "백금발"), Triple(conflict.part, conflict.app, conflict.file))
        assertEquals("주인공 · 머리색 · 1300년 직후", conflict.label)
        // 다툼이 없는 메모는 함께 막히지 않는다.
        assertEquals(listOf(Change.SetNote(row, "after", "파일 메모")), held.changes())

        val settled = TemporalSheetMerge.plan(base, current, listOf(row), setOf(conflict.copy(label = "묻던 때의 이름표")))
        assertTrue(settled.conflicts.isEmpty())
        assertEquals(Change.SetValue(row, "after", Value.Text("백금발")), settled.changes().first())

        // 묻고 나서 앱의 값이 또 바뀌었으면 그 답은 쓰지 않는다.
        val moved = snapshot(listOf(change, end), before, after.copy(rawText = "붉은색"), checked)
        assertEquals("붉은색", TemporalSheetMerge.plan(base, moved, listOf(row), setOf(conflict)).conflicts.single().app)
    }

    @Test fun `앱에 없는 기록은 고치지 않았으면 지나가고 고쳤으면 알린다`() {
        val current = snapshot(listOf(change), before)
        val untouched = TemporalSheetMerge.plan(base, current, listOf(base.row("after")))
        assertEquals(1, untouched.absent)
        assertTrue(untouched.rejections.isEmpty())
        val edited = TemporalSheetMerge.plan(base, current, listOf(base.row("after", Column.VALUE to "백금발")))
        assertEquals(2, edited.rejections.single().line)
        assertTrue(edited.additions.isEmpty())
    }

    @Test fun `파일에 없는 행과 열은 요청이 아니다`() {
        assertEquals(Plan(emptyList(), emptyList(), emptyList(), emptyList(), 0, 0), TemporalSheetMerge.plan(base, base, emptyList()))
        val full = base.row("after", Column.VALUE to "백금발")
        val narrow = full.copy(cells = full.cells.filterKeys { it in setOf(Column.CODE, Column.VALUE) })
        assertEquals(listOf(Change.SetValue(narrow, "after", Value.Text("백금발"))),
            TemporalSheetMerge.plan(base, base, listOf(narrow)).changes())
    }

    @Test fun `비교 기준이 없으면 앱과 다른 칸은 모두 묻는다`() {
        val plan = TemporalSheetMerge.plan(null, base, listOf(base.row("after", Column.VALUE to "백금발"), base.row("before", line = 3)))
        assertTrue(plan.requests.isEmpty())
        assertEquals(listOf("after/VALUE"), plan.conflicts.map { it.key })
        assertEquals(1, plan.unchanged)
    }

    @Test fun `같은 때를 쓰는 행은 한 행의 날짜만 고쳐도 그 때가 옮겨진다`() {
        val edited = base.row("after", Column.YEAR to "1305", Column.MONTH to "3")
        val plan = TemporalSheetMerge.plan(base, base, listOf(base.row("before", line = 3), edited))
        assertEquals(listOf(Change.MoveOccurrence(edited, "change", Date(1305, 3))), plan.changes())

        val torn = TemporalSheetMerge.plan(base, base, listOf(base.row("before", Column.YEAR to "1306", line = 3), edited))
        assertTrue(torn.requests.isEmpty())
        assertEquals(listOf(2, 3), torn.rejections.map { it.line })

        val current = snapshot(listOf(change.copy(year = 1299), end), before, after, checked)
        assertEquals(2, TemporalSheetMerge.plan(base, current, listOf(edited)).conflicts.single().records)
    }

    @Test fun `기간 끝 기록은 그 기록만 옮기고 날짜를 비울 수 없다`() {
        val moved = base.row("checked", Column.YEAR to "0")
        assertEquals(listOf(Change.MoveRecord(moved, "checked", Date(0))), TemporalSheetMerge.plan(base, base, listOf(moved)).changes())
        assertEquals(1, TemporalSheetMerge.plan(base, base, listOf(base.row("checked", Column.YEAR to ""))).rejections.size)
        // 일어난 때는 날짜를 모를 수 있다.
        val undated = base.row("after", Column.YEAR to "")
        assertEquals(listOf(Change.MoveOccurrence(undated, "change", null)), TemporalSheetMerge.plan(base, base, listOf(undated)).changes())
    }

    @Test fun `사건을 따르는 날짜는 시트에서 옮기지 않는다`() {
        val owned = base.copy(eventBases = listOf(TemporalBackupSnapshot.EventBasis("change", "event", attached = true)))
        val plan = TemporalSheetMerge.plan(owned, owned, listOf(base.row("after", Column.YEAR to "1305")))
        assertTrue(plan.requests.isEmpty() && "사건 연표" in plan.rejections.single().message)
    }

    @Test fun `값 상태와 값은 고친 쪽의 뜻을 따른다`() {
        fun value(vararg edits: Pair<Column, String>, from: TemporalBackupSnapshot = base): Any? {
            val plan = TemporalSheetMerge.plan(from, from, listOf(from.row("after", *edits)))
            return (plan.changes().singleOrNull() as? Change.SetValue)?.value
        }
        assertEquals(Value.Clear, value(Column.VALUE to ""))
        assertEquals(Value.Unknown, value(Column.STATE to "미상"))
        assertEquals(Value.Clear, value(Column.STATE to "비움", Column.VALUE to ""))
        assertNull(value(Column.STATE to "미상", Column.VALUE to "백금발"))
        val unknown = snapshot(listOf(change), after.copy(valueKind = TemporalValueKind.UNKNOWN, rawText = null))
        assertEquals(Value.Text("백금발"), value(Column.VALUE to "백금발", from = unknown))
        assertNull(value(Column.STATE to "값", from = unknown))
    }

    @Test fun `철회한 기록은 되살릴 때만 함께 고친다`() {
        val stored = snapshot(listOf(change), after.copy(withdrawn = true))
        assertEquals(1, TemporalSheetMerge.plan(stored, stored, listOf(stored.row("after", Column.VALUE to "백금발"))).rejections.size)
        val both = stored.row("after", Column.VALUE to "백금발", Column.STATUS to "사용")
        assertEquals(listOf(Change.SetWithdrawn(both, "after", false), Change.SetValue(both, "after", Value.Text("백금발"))),
            TemporalSheetMerge.plan(stored, stored, listOf(both)).changes())
    }

    @Test fun `복사한 행은 코드를 비워야 새 기록이 된다`() {
        val copied = base.row("after", Column.VALUE to "백금발", line = 9)
        val torn = TemporalSheetMerge.plan(base, base, listOf(base.row("after"), copied))
        assertEquals(listOf(2, 9), torn.rejections.map { it.line })
        val fresh = copied.copy(cells = copied.cells + (Column.CODE to ""))
        val addition = TemporalSheetMerge.plan(base, base, listOf(base.row("after"), fresh)).additions.single()
        assertEquals(listOf(Kind.CHANGE, Phase.AFTER, false, Date(1300), Value.Text("백금발")),
            listOf(addition.kind, addition.phase, addition.atPeriodEnd, addition.date, addition.value))
    }

    @Test fun `기록의 정체를 이루는 칸은 바꿀 수 없다`() {
        for (edit in listOf(Column.KIND to "값 확인", Column.AT to "직전", Column.CALENDAR to "왕국력", Column.ITEM_KEY to "eye")) {
            val plan = TemporalSheetMerge.plan(base, base, listOf(base.row("after", edit)))
            assertTrue(edit.first.header, plan.requests.isEmpty() && edit.first.header in plan.rejections.single().message)
        }
    }

    @Test fun `새 행의 종류와 시점을 비우면 그 종류의 보통 시점이다`() {
        fun add(vararg cells: Pair<Column, String>) = TemporalSheetMerge.plan(base, base,
            listOf(Row(2, mapOf(Column.CHARACTER to "주인공", Column.ITEM to "머리색", Column.VALUE to "금발") + cells)))
        assertEquals(Phase.AFTER to false, add().additions.single().let { it.phase to it.atPeriodEnd })
        assertEquals(Phase.AT to true, add(Column.KIND to "값 확인", Column.YEAR to "1300").additions.single().let { it.phase to it.atPeriodEnd })
        assertEquals(1, add(Column.KIND to "값 확인").rejections.size)
        assertEquals(1, add(Column.VALUE to "").rejections.size)
        assertEquals(1, add(Column.MONTH to "3").rejections.size)
        assertEquals(1, add(Column.YEAR to "1300년쯤").rejections.size)
    }

    @Test fun `이름은 세 칸이 한 값이다`() {
        val named = snapshot(listOf(change), after.copy(aspect = TemporalAspect.NAME, fieldKeyAtCreation = "__name", fieldUniverseCode = null,
            rawText = """["시엘","라인","시엘"]"""))
        val row = named.row("after", Column.LAST_NAME to "에버하르트")
        assertEquals(listOf(Change.SetValue(row, "after", Value.Text("""["시엘","에버하르트","시엘"]"""))),
            TemporalSheetMerge.plan(named, named, listOf(row)).changes())
    }

    @Test fun `셀이 담지 못한 꼬리와 줄바꿈 차이는 편집이 아니다`() {
        val long = "가".repeat(40_000)
        val stored = snapshot(listOf(change), after.copy(rawText = long, note = "첫 줄\n둘째 줄"))
        val row = stored.row("after", Column.VALUE to long.take(EXCEL_CELL_TEXT_LIMIT), Column.NOTE to "첫 줄\r\n둘째 줄")
        assertEquals(1, TemporalSheetMerge.plan(stored, stored, listOf(row)).unchanged)
    }
}
