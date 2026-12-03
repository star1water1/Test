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
}
