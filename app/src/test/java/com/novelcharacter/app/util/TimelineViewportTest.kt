package com.novelcharacter.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 연표가 여는 해와 빈 화면의 까닭 — 에뮬레이터 실측(2026.12.04)의 모양을 그대로 잠근다:
 * 사건은 1000~1001년인데 기억한 해가 없어 0년을 열었고, 슬라이더는 990을, 목록은 −5~5년을 보였다.
 */
class TimelineViewportTest {

    private val years = listOf(1000, 1000, 1001, 1001, 1001)

    @Test
    fun firstOpenStartsAtTheTopOfTheList() {
        assertEquals("시간순은 가장 이른 사건", 1000, TimelineViewport.placeCenter(null, years, descending = false))
        assertEquals("역순은 가장 늦은 사건", 1001, TimelineViewport.placeCenter(null, years, descending = true))
    }

    @Test
    fun rememberedYearOutsideTheSliderMovesToTheNearestEventNotTheEmptyMargin() {
        // 실측 모양: 0년 — 슬라이더 범위(990~1011) 밖이다. 끝(990)이 아니라 사건이 있는 해로 간다.
        assertEquals(1000, TimelineViewport.placeCenter(0, years, descending = false))
        assertEquals(1001, TimelineViewport.placeCenter(5000, years, descending = false))
    }

    @Test
    fun rememberedYearInsideTheSliderStays() {
        // 범위 안의 빈 해는 사용자가 일부러 간 자리일 수 있다(밀도 바 길게 눌러 간편 추가).
        assertNull(TimelineViewport.placeCenter(1000, years, descending = false))
        assertNull("여유 끝도 범위 안", TimelineViewport.placeCenter(990, years, descending = false))
        assertNull(TimelineViewport.placeCenter(1011, years, descending = false))
        assertEquals("여유 밖 한 해", 1000, TimelineViewport.placeCenter(989, years, descending = false))
    }

    @Test
    fun noEventsMeansNothingToPlace() {
        assertNull(TimelineViewport.placeCenter(null, emptyList(), descending = false))
        assertNull(TimelineViewport.placeCenter(1234, emptyList(), descending = false))
    }

    @Test
    fun extremeYearsDoNotOverflow() {
        val far = listOf(Int.MAX_VALUE - 3)
        assertNull(TimelineViewport.placeCenter(Int.MAX_VALUE, far, descending = false))
        assertEquals(Int.MIN_VALUE + 2, TimelineViewport.placeCenter(0, listOf(Int.MIN_VALUE + 2), descending = false))
    }

    @Test
    fun emptyReasonSaysWhyTheListIsEmpty() {
        assertEquals(TimelineViewport.EmptyReason.NO_EVENTS, TimelineViewport.emptyReason(0, 0))
        assertEquals(TimelineViewport.EmptyReason.NO_MATCH, TimelineViewport.emptyReason(5, 0))
        // 실측 모양: '사건 5개'가 떠 있는데 '등록된 사건이 없습니다'라 했다.
        assertEquals(TimelineViewport.EmptyReason.OUTSIDE_WINDOW, TimelineViewport.emptyReason(5, 5))
    }
}
