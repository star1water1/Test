package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.TimelineEvent

/** 출생·사망 사건의 날짜와 캐릭터에 기록된 출생·사망 날짜를 견주고 맞추는 규칙. */
object LifeEventDates {

    fun stateKeyOf(eventType: String): String? = when (eventType) {
        TimelineEvent.TYPE_BIRTH -> CharacterStateChange.KEY_BIRTH
        TimelineEvent.TYPE_DEATH -> CharacterStateChange.KEY_DEATH
        else -> null
    }

    /**
     * 두 날짜가 서로 어긋나지 않는가. 한쪽이 월·일을 모르면 어긋난 것이 아니다.
     * 기록의 연도 0은 '연도 모름'이다(생일만 적은 캐릭터).
     */
    fun agrees(recorded: CharacterStateChange, event: TimelineEvent): Boolean =
        (recorded.year == 0 || recorded.year == event.year) &&
            (recorded.month == null || event.month == null || recorded.month == event.month) &&
            (recorded.day == null || event.day == null || recorded.day == event.day)

    /**
     * [recorded]를 [event]의 날짜로 옮긴 모습. 사건이 말하지 않는 월·일은 캐릭터 쪽에서 더 자세히
     * 적은 값이므로 남긴다. 다만 사건의 월이 달라졌으면 옛 월에 딸린 일은 근거를 잃는다.
     */
    fun moved(recorded: CharacterStateChange, event: TimelineEvent): CharacterStateChange {
        val month = event.month ?: recorded.month
        val day = event.day ?: recorded.day.takeIf { month == recorded.month }
        return recorded.copy(year = event.year, month = month, day = day, newValue = event.year.toString())
    }

    fun sameDate(a: TimelineEvent, b: TimelineEvent): Boolean =
        a.year == b.year && a.month == b.month && a.day == b.day
}
