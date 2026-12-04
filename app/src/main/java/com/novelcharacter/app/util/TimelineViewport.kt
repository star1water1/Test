package com.novelcharacter.app.util

/**
 * 연표 화면이 **어느 해를 보고 있는가**와, 그 창이 비었을 때 **왜 비었는가** — 화면이 각자
 * 판단하지 않게 한 자리에 둔다(순수 JVM 시험이 잠근다).
 *
 * **왜 있나 (에뮬레이터 2026.12.04).** 연표는 마지막으로 본 해(`center_year`)를 기억하고, 처음
 * 열면 그 기본값 0을 쓴다. 사건이 1000~1001년에만 있는 데이터에서 화면을 열자
 * ⓐ 목록은 0년 ±5년 창이라 비었고 ⓑ 슬라이더는 범위(990~1011) 밖의 0을 **왼쪽 끝 990으로
 * 조용히 붙잡아** 보여 줬으며 ⓒ 빈 자리에는 *'등록된 사건이 없습니다 · 사건을 추가해 보세요'*가,
 * 그 바로 위에는 *'사건 5개'*가 함께 떴다. 슬라이더와 목록이 **서로 다른 해**를 말했고,
 * 빈 화면 문구는 사실과 반대였다.
 *
 * - [placeCenter]: 기억한 해가 슬라이더가 담을 수 있는 범위(`[최소 − pad, 최대 + pad]`) 밖이면
 *   **가장 가까운 사건의 해**로 옮긴다. 범위 끝(사건 없는 여백)으로 옮기면 또 빈 창이 된다.
 *   범위 안의 빈 해는 사용자가 일부러 간 자리일 수 있으므로(밀도 바 길게 눌러 간편 추가) 건드리지 않는다.
 * - [emptyReason]: 목록이 비었을 때 그 까닭 — 사건이 하나도 없음 / 필터·검색이 전부 걸러 냄 /
 *   이 창에만 없음. 셋은 할 일이 다르다(추가 / 조건 바꾸기 / 이전·다음으로 이동).
 */
object TimelineViewport {

    /** 슬라이더가 실측 범위 양쪽에 더하는 여유 — [SliderRange.of]에 넘기는 수와 같아야 한다. */
    const val PAD = 10

    /**
     * 기억한 해를 사건이 있는 곳으로 붙잡는다.
     *
     * @param center 기억한 해 — `null`이면 연표를 처음 연다(기억이 없다)
     * @param eventYears 모든 사건의 해(필터와 무관 — 슬라이더 범위와 같은 모집단)
     * @param descending 역순 표시인가 — 처음 열 때 **목록 맨 위**의 사건에서 시작한다
     * @return 옮길 해. 옮길 필요가 없으면 `null`
     */
    fun placeCenter(center: Int?, eventYears: Collection<Int>, descending: Boolean, pad: Int = PAD): Int? {
        if (eventYears.isEmpty()) return null
        val min = eventYears.min()
        val max = eventYears.max()
        if (center == null) return if (descending) max else min
        // Long으로 잰다 — 연도는 Int 끝까지 쓸 수 있고 여유를 더하면 넘친다.
        val low = min.toLong() - pad
        val high = max.toLong() + pad
        return when {
            center < low -> min
            center > high -> max
            else -> null
        }
    }

    enum class EmptyReason {
        /** 사건이 하나도 없다 — 추가를 권한다. */
        NO_EVENTS,

        /** 사건은 있지만 작품·캐릭터 필터나 검색어가 전부 걸렀다. */
        NO_MATCH,

        /** 조건에 맞는 사건은 있지만 지금 보는 구간에는 없다 — 이전·다음으로 갈 수 있다. */
        OUTSIDE_WINDOW
    }

    /**
     * @param totalEvents 모든 사건 수(필터 전)
     * @param matchingEvents 필터·검색을 지난 사건 수(구간 무관 — `이전/다음`이 세는 그 수)
     */
    fun emptyReason(totalEvents: Int, matchingEvents: Int): EmptyReason = when {
        totalEvents == 0 -> EmptyReason.NO_EVENTS
        matchingEvents == 0 -> EmptyReason.NO_MATCH
        else -> EmptyReason.OUTSIDE_WINDOW
    }
}
