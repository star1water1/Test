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
