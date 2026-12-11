package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange

/**
 * 상태변화 행을 **화면에 적을 때** 쓰는 글자 — 저장값은 건드리지 않는다.
 *
 * **왜 있나 (실기기 2026.12.04).** 생존 여부 필드가 쓰는 `__alive` 행은 연도 없이 `year = 0`으로
 * 저장되고(`SemanticFieldSyncHelper.upsertAliveStateChange`) 값은 원본 어휘
 * (`alive`·`dead`·`unknown` — [CharacterStateChange.ALIVE_MARKER_ALIVE] 등)다. 상태 변화 목록이
 * 그 둘을 그대로 적어 **`0 · 생존상태→dead`**가 보였다 — 노트20의 실제 데이터에서 246명이
 * 이 행을 든다. 이름(`생존상태`)은 이미 번역하면서 값과 연도는 날것이었다.
 *
 * - 값: 원본 어휘 셋만 번역하고, 사용자가 상태변화 창에서 직접 적은 글자(예: `사망`)는 그대로 둔다.
 * - 연도: `year = 0`이고 월·일이 없는 `__alive` 행은 *어느 해에 일어난 일*이 아니라 **기본 상태**다
 *   (`AliveAtYear` — 사망연도 같은 시점 기록이 그 위에서 이긴다). 그래서 0 대신 기본 상태임을 적는다.
 *   연도를 적어 넣은 `__alive` 행은 보통 이력이라 연도를 그대로 보인다.
 */
object StateChangeDisplay {

    /** 연도 없는 생존 표식 행인가 — 목록의 연도 칸에 0 대신 '기본'을 적을 자리. */
    fun isAliveBaseline(change: CharacterStateChange): Boolean =
        change.fieldKey == CharacterStateChange.KEY_ALIVE &&
            change.year == 0 && change.month == null && change.day == null

    /**
     * **해를 모르는 탄생·사망 행**인가 (실기기 2026.12.04 — 노트20의 실제 데이터 42명).
     *
     * 출생연도 없이 생일만 적으면 `__birth` 행이 `year = 0`·값 `"0"`으로 저장된다
     * (`SemanticFieldSyncHelper`의 BIRTH_DATE 갈래 — 이 앱에서 탄생·사망 행의 0은 '해 미상'이다:
     * `TimeSliderHelper`·관계도가 `year != 0`으로 거르고, 동기화도 0을 해로 쓰지 않는다).
     * 목록은 그것을 그대로 적어 **`0.12.7 · 탄생→0`**이 보였다 — 0년에 태어나 값이 0인 것처럼.
     */
    fun isUndatedLife(change: CharacterStateChange): Boolean =
        (change.fieldKey == CharacterStateChange.KEY_BIRTH || change.fieldKey == CharacterStateChange.KEY_DEATH) &&
            change.year == 0

    fun timelineYear(change: CharacterStateChange): Int? =
        if (StateChangeFieldNames.isInternalFlag(change.fieldKey) ||
            isAliveBaseline(change) || isUndatedLife(change)
        ) null else change.year

    /**
     * 목록의 연도 칸. 번역 글자는 호출부가 리소스에서 넘긴다.
     *
     * @param baseline 연도 없는 생존 표식 행에 적을 말('기본')
     * @param undated 해를 모르는 탄생·사망 행에 적을 말('연도 미상') — 월·일은 값 칸이 든다
     */
    fun yearLabel(change: CharacterStateChange, baseline: String, undated: String): String = when {
        isAliveBaseline(change) -> baseline
        isUndatedLife(change) -> undated
        else -> buildString {
            append(change.year)
            if (change.month != null) {
                append(".${change.month}")
                if (change.day != null) append(".${change.day}")
            }
        }
    }

    /**
     * 화면에 적을 값 — 행 하나를 받는 판. 해를 모르는 탄생·사망 행은 저장값(`"0"`) 대신
     * 날짜를 적는다(생일만 아는 캐릭터에게 그 행이 말하는 것은 생일이다).
     *
     * @param date 월·일을 글자로 — 월이 없으면 부르지 않는다
     * @param undatedNoDate 해도 월도 모르는 행에 적을 말
     */
    fun value(
        change: CharacterStateChange,
        alive: String, dead: String, unknown: String,
        date: (month: Int, day: Int?) -> String,
        undatedNoDate: String
    ): String {
        if (isUndatedLife(change)) {
            val month = change.month ?: return undatedNoDate
            return date(month, change.day)
        }
        return value(change.fieldKey, change.newValue, alive, dead, unknown)
    }

    /**
     * 화면에 적을 값. 번역 글자는 호출부가 리소스에서 넘긴다(이 함수는 순수 JVM 시험이 잠근다).
     */
    fun value(fieldKey: String, newValue: String, alive: String, dead: String, unknown: String): String {
        if (fieldKey != CharacterStateChange.KEY_ALIVE) return newValue
        return when (newValue) {
            CharacterStateChange.ALIVE_MARKER_ALIVE -> alive
            CharacterStateChange.ALIVE_MARKER_DEAD -> dead
            CharacterStateChange.ALIVE_MARKER_UNKNOWN -> unknown
            else -> newValue
        }
    }
}
