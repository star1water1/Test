package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.TimelineEvent
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [TimelineSameDateRank] — 엑셀 '정렬순서' 칸이 시트 전체의 차례로 읽히지 않게, 그리고
 * 안 고친 왕복이 '수정'을 만들지 않게 잠근다.
 */
class TimelineSameDateRankTest {

    private fun event(id: Long, year: Int, month: Int? = null, day: Int? = null, order: Int = 0) =
        TimelineEvent(id = id, year = year, month = month, day = day, description = "e$id", displayOrder = order, code = "c$id")

    @Test
    fun `차례는 같은 날짜 안에서만 센다 - 음수 연도 포함`() {
        // 사용자 파일의 모양: 저장값은 시트 전체의 옛 행 번호였다(57, 138 …).
        val chrono = listOf(
            event(1, -20000, order = 3),
            event(2, -23, order = 8),
            event(3, 0, order = 9),
            event(4, 0, 1, 1, order = 0),
            event(5, 1151, order = 70),
            event(6, 1151, order = 74),
            event(7, 1157, order = 138)
        )
        val ranks = TimelineSameDateRank.of(chrono)
        assertEquals(mapOf(1L to 1, 2L to 1, 3L to 1, 4L to 1, 5L to 1, 6L to 2, 7L to 1), ranks)
    }

    @Test
    fun `월이 없는 사건과 월이 있는 사건은 다른 날짜다`() {
        val ranks = TimelineSameDateRank.of(listOf(event(1, 5), event(2, 5, 3), event(3, 5, 3)))
        assertEquals(1, ranks[1L]); assertEquals(1, ranks[2L]); assertEquals(2, ranks[3L])
    }

    @Test
    fun `빈칸이면 저장값 그대로`() {
        assertEquals(57, TimelineSameDateRank.resolve(57, 1, null, dateChanged = false))
    }

    @Test
    fun `옛 파일의 저장값 그대로 숫자는 바뀐 것이 아니다`() {
        assertEquals(57, TimelineSameDateRank.resolve(57, 1, 57, dateChanged = false))
    }

    @Test
    fun `새 파일의 차례가 지금 차례와 같으면 저장값을 건드리지 않는다`() {
        assertEquals(57, TimelineSameDateRank.resolve(57, 2, 2, dateChanged = false))
    }

    @Test
    fun `차례를 고쳤으면 그 값을 쓴다`() {
        assertEquals(1, TimelineSameDateRank.resolve(57, 2, 1, dateChanged = false))
    }

    @Test
    fun `날짜를 옮겼으면 옛 차례와 같아도 파일 값을 쓴다`() {
        assertEquals(1, TimelineSameDateRank.resolve(57, 1, 1, dateChanged = true))
    }

    private fun req(id: Long, year: Int, value: Int?, month: Int? = null, day: Int? = null) =
        TimelineSameDateRank.Request(id, TimelineDisplayOrder.DateKey(year, month, day), value)

    /** 리뷰가 든 예 그대로 — 옛 저장값 57·70·80에서 B·C만 맞바꾸면 A·C·B여야 한다. */
    @Test
    fun `묶음의 일부만 바꿔도 번호 체계가 섞이지 않는다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70); val c = event(3, 100, order = 80)
        val plan = TimelineSameDateRank.planGroups(
            listOf(a, b, c),
            listOf(req(1, 100, 1), req(2, 100, 3), req(3, 100, 2))
        )
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3), plan)
    }

    @Test
    fun `안 고친 파일은 아무 묶음도 다시 매기지 않는다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70)
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 1), req(2, 100, 2))))
        // 옛 파일 — 저장값 그대로
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 57), req(2, 100, 70))))
    }

    @Test
    fun `하나를 맨 앞으로 옮기면 원래 앞이던 사건이 밀린다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70); val c = event(3, 100, order = 80)
        val plan = TimelineSameDateRank.planGroups(
            listOf(a, b, c),
            listOf(req(1, 100, 1), req(2, 100, 2), req(3, 100, 1))
        )
        assertEquals(mapOf(3L to 1, 1L to 2, 2L to 3), plan)
    }

    @Test
    fun `파일에 없는 같은 날짜 사건도 새 번호를 받는다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70); val c = event(3, 100, order = 80)
        // A는 파일에 없다(부분 파일) — 그래도 섞이지 않게 번호를 받아야 한다.
        val plan = TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(2, 100, 3), req(3, 100, 2)))
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3), plan)
    }

    @Test
    fun `다른 날짜로 옮긴 사건은 새 묶음에서 자리를 잡는다`() {
        val a = event(1, 100, order = 57); val b = event(2, 200, order = 90); val c = event(3, 200, order = 95)
        val plan = TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(1, 200, 1)))
        assertEquals(mapOf(1L to 1, 2L to 2, 3L to 3), plan)
    }

    @Test
    fun `이 시트가 방금 만든 사건은 차례가 없어 파일 값을 쓴다`() {
        assertEquals(2, TimelineSameDateRank.resolve(0, null, 2, dateChanged = false))
    }

    /** 코덱스 재현 — 저장값 0·1(차례 1·2)을 파일에서 2·1로 바꾸면 B·A여야 한다. B의 1은 옛 저장값과도 겹친다. */
    @Test
    fun `옛 저장값과 겹치는 새 차례도 바꾼 순서를 따른다`() {
        val a = event(1, 100, order = 0); val b = event(2, 100, order = 1)
        val plan = TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 2), req(2, 100, 1)))
        assertEquals(mapOf(2L to 1, 1L to 2), plan)
        // 안 고친 왕복은 어느 체계든 그대로다.
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 0), req(2, 100, 1))))
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 1), req(2, 100, 2))))
    }

    /** PR #474 리뷰 — 57·70이 1·2로 나가 B만 3으로 고치면 차례는 그대로지만 번호를 섞지 않고 묶음 전체를 다시 매긴다. */
    @Test
    fun `차례가 같아도 숫자를 고친 행이 있으면 묶음 전체에 번호를 준다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70)
        val plan = TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(1, 100, 1), req(2, 100, 3)))
        assertEquals(mapOf(1L to 1, 2L to 2), plan)
    }

    // ── 새 머리글('같은 날짜 내 차례') — 숫자는 언제나 차례다 (코덱스 검토 2026.12.04) ──

    private val RANK = TimelineSameDateRank.Format.RANK

    /** 코덱스 재현 — 저장값 0·1인 A·B에서 B 행만 남겨 2→1로 고치면 B·A여야 한다. */
    @Test
    fun `새 형식의 부분 파일 - 저장값과 겹치는 차례도 옮긴 것이다`() {
        val a = event(1, 100, order = 0); val b = event(2, 100, order = 1)
        assertEquals(mapOf(2L to 1, 1L to 2),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(2, 100, 1)), RANK))
        // 옛 머리글은 종전대로 "옛 저장값 그대로"로 읽는다 — 옛 파일 보존.
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(listOf(a, b), listOf(req(2, 100, 1))))
    }

    @Test
    fun `새 형식에서 안 고친 왕복은 아무것도 다시 매기지 않는다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70); val c = event(3, 200, order = 1)
        val all = listOf(a, b, c)
        assertEquals(emptyMap<Long, Int>(),
            TimelineSameDateRank.planGroups(all, listOf(req(1, 100, 1), req(2, 100, 2), req(3, 200, 1)), RANK))
        assertEquals(emptyMap<Long, Int>(), TimelineSameDateRank.planGroups(all, listOf(req(2, 100, 2)), RANK))
        assertEquals(70, TimelineSameDateRank.resolve(70, 2, 2, dateChanged = false, format = RANK))
    }

    @Test
    fun `새 형식 - 파일에 없는 사건은 지금 차례를 지킨다`() {
        val a = event(1, 100, order = 0); val b = event(2, 100, order = 1); val c = event(3, 100, order = 2)
        // C만 첫째로 — 파일에 없는 A·B는 서로의 차례를 지킨 채 뒤로 밀린다.
        assertEquals(mapOf(3L to 1, 1L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(3, 100, 1)), RANK))
    }

    @Test
    fun `새 형식 - 날짜를 옮긴 사건은 새 묶음에서 자리를 잡는다`() {
        val a = event(1, 100, order = 1); val b = event(2, 200, order = 1); val c = event(3, 200, order = 2)
        assertEquals(mapOf(1L to 1, 2L to 2, 3L to 3),
            TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(1, 200, 1)), RANK))
    }

    @Test
    fun `차례 머리글은 정렬순서의 별칭이 아니다`() {
        val header = com.novelcharacter.app.excel.ExcelHeaderAliases.TIMELINE_SAME_DATE_RANK_HEADER
        val map = com.novelcharacter.app.excel.ExcelHeaderAliases.map
        assertEquals(header, map["같은날짜내차례"])
        assertEquals(header, map["같은 날짜 내 차례".replace(" ", "")])
        assertEquals("정렬순서", map["정렬순서"])
    }

    // ── 빼서 끼워 넣기 — 뒤로 옮기기 (코덱스 검토 2026.12.04) ──

    @Test
    fun `부분 파일에서 뒤로 옮기면 그 자리에 들어간다`() {
        val a = event(1, 100, order = 0); val b = event(2, 100, order = 1); val c = event(3, 100, order = 2)
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(2, 100, 3)), RANK))
        // 맨 끝을 넘는 숫자는 맨 끝이다.
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(listOf(a, b, c), listOf(req(2, 100, 9)), RANK))
    }

    @Test
    fun `부분 파일에서 여럿을 옮기면 각자 요청한 자리에 들어간다`() {
        val e = (1L..4L).map { event(it, 100, order = it.toInt() - 1) }
        // A를 3째로, D를 2째로 — 남은 B·C는 1·4째 빈자리를 지금 순서대로 채운다.
        assertEquals(mapOf(2L to 1, 4L to 2, 1L to 3, 3L to 4),
            TimelineSameDateRank.planGroups(e, listOf(req(1, 100, 3), req(4, 100, 2)), RANK))
        // 같은 자리를 둘이 요청하면 지금 앞이던 사건이 그 자리, 다음은 다음 빈자리다.
        assertEquals(mapOf(2L to 1, 1L to 2, 4L to 3, 3L to 4),
            TimelineSameDateRank.planGroups(e, listOf(req(1, 100, 2), req(4, 100, 2)), RANK))
    }

    @Test
    fun `전원이 적힌 파일에서 뒤로 옮겨도 그 자리에 들어간다`() {
        val a = event(1, 100, order = 0); val b = event(2, 100, order = 1); val c = event(3, 100, order = 2)
        val all = listOf(a, b, c)
        // B만 2→3으로 고친 왕복 — A1·B3·C3.
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(all, listOf(req(1, 100, 1), req(2, 100, 3), req(3, 100, 3)), RANK))
        // C를 3→1로 — A1·B2·C1이면 C가 앞이다(앞으로 옮긴 쪽).
        assertEquals(mapOf(3L to 1, 1L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(all, listOf(req(1, 100, 1), req(2, 100, 2), req(3, 100, 1)), RANK))
    }

    /** PR #476 리뷰 — 옛 머리글 전원 파일이 저장값 57·70·80을 실을 때, C를 80→70으로 올리면 A·C·B다. */
    @Test
    fun `옛 저장값으로 적힌 전원 파일의 방향은 저장값 체계로 잰다`() {
        val a = event(1, 100, order = 57); val b = event(2, 100, order = 70); val c = event(3, 100, order = 80)
        val all = listOf(a, b, c)
        assertEquals(mapOf(1L to 1, 3L to 2, 2L to 3),
            TimelineSameDateRank.planGroups(all, listOf(req(1, 100, 57), req(2, 100, 70), req(3, 100, 70))))
        // 뒤로도 — A를 57→70이면 B·A·C.
        assertEquals(mapOf(2L to 1, 1L to 2, 3L to 3),
            TimelineSameDateRank.planGroups(all, listOf(req(1, 100, 70), req(2, 100, 70), req(3, 100, 80))))
    }

    // ── 새 형식은 전원·부분 파일이 같은 끼워 넣기 (코덱스 검토 2026.12.04) ──

    /** 저장값은 일부러 차례와 다른 숫자다 — 새 형식은 저장값을 보지 않아야 한다. */
    private val abcd = listOf(
        event(1, 100, order = 57), event(2, 100, order = 70), event(3, 100, order = 80), event(4, 100, order = 90)
    )

    /**
     * 같은 수정([changes]: id → 파일 숫자)을 **고친 행만 든 파일**과 **전원이 든 파일**(나머지는 지금 차례
     * 그대로)로 각각 들여 결과가 같고 [expected] 순서인지 본다. [expected]가 비면 아무것도 안 바뀐다.
     */
    private fun assertBothFiles(changes: Map<Long, Int>, expected: List<Long>) {
        val partial = TimelineSameDateRank.planGroups(abcd, changes.map { (id, v) -> req(id, 100, v) }, RANK)
        val full = TimelineSameDateRank.planGroups(
            abcd, abcd.mapIndexed { i, e -> req(e.id, 100, changes[e.id] ?: (i + 1)) }, RANK
        )
        val want = expected.mapIndexed { i, id -> id to i + 1 }.toMap()
        assertEquals("부분 파일", want, partial)
        assertEquals("전원 파일", want, full)
    }

    @Test
    fun `동시 이동 - 전원 파일과 부분 파일이 같다`() {
        assertBothFiles(mapOf(1L to 3, 4L to 2), listOf(2, 4, 1, 3))   // 코덱스 재현: B·D·A·C
    }

    @Test
    fun `맞바꾸기 - 전원 파일과 부분 파일이 같다`() {
        assertBothFiles(mapOf(1L to 2, 2L to 1), listOf(2, 1, 3, 4))
        assertBothFiles(mapOf(2L to 3, 3L to 2), listOf(1, 3, 2, 4))
    }

    @Test
    fun `전체 재번호 - 칸 전체를 새로 매기면 그 순서다`() {
        assertBothFiles(mapOf(1L to 4, 2L to 3, 3L to 2, 4L to 1), listOf(4, 3, 2, 1))
        assertBothFiles(mapOf(1L to 3, 2L to 1, 3L to 4, 4L to 2), listOf(2, 4, 1, 3))
    }

    @Test
    fun `수정 없는 왕복 - 아무것도 다시 매기지 않는다`() {
        assertBothFiles(emptyMap(), emptyList())
    }

    @Test
    fun `같은 자리 요청 - 지금 앞이던 사건이 그 자리, 다음은 다음 자리`() {
        assertBothFiles(mapOf(1L to 2, 4L to 2), listOf(2, 1, 4, 3))
        assertBothFiles(mapOf(1L to 4, 2L to 4), listOf(3, 4, 1, 2))   // 끝자리를 둘이 — 끝에서부터 당긴다
    }

    @Test
    fun `범위 밖 숫자 - 1보다 작으면 맨 앞, 묶음보다 크면 맨 끝`() {
        assertBothFiles(mapOf(4L to 0), listOf(4, 1, 2, 3))
        assertBothFiles(mapOf(4L to -5), listOf(4, 1, 2, 3))
        assertBothFiles(mapOf(2L to 99), listOf(1, 3, 4, 2))
        // 맨 앞 사건에 0 — 자리는 그대로지만 번호는 1부터 다시 매긴다(저장값 57… 과 섞이지 않게).
        assertBothFiles(mapOf(1L to 0), listOf(1, 2, 3, 4))
        // 4째와 9째를 요청 — 넘친 9째가 4째 앞에 서지 않는다.
        assertBothFiles(mapOf(1L to 9, 2L to 4), listOf(3, 4, 2, 1))
    }

    @Test
    fun `자리 고르기는 옮긴 사건끼리 요청 순서를 지킨다`() {
        assertEquals(listOf(1, 2), TimelineSameDateRank.placeMovers(listOf(2, 2), 4).toList())
        assertEquals(listOf(2, 3), TimelineSameDateRank.placeMovers(listOf(4, 9), 4).toList())
        assertEquals(listOf(0, 1, 2, 3), TimelineSameDateRank.placeMovers(listOf(-1, 0, 1, 50), 4).toList())
        assertEquals(listOf(2, 3), TimelineSameDateRank.placeMovers(listOf(9, 9), 4).toList())
    }
}
