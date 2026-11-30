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

    @Test
    fun `이 시트가 방금 만든 사건은 차례가 없어 파일 값을 쓴다`() {
        assertEquals(2, TimelineSameDateRank.resolve(0, null, 2, dateChanged = false))
    }
}
