package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange

/**
 * **어느 해에 살아 있는가** — 이 판정의 단일 소스 (순수 로직, JVM 시험 대상).
 *
 * ## 왜 모았는가 — 어휘가 갈려 있었다
 *
 * 상태변화 표의 `__alive` 행이 담는 값은 `"dead"`·`"alive"`·`"unknown"`이다. 그런데 그
 * 값을 화면 표시용으로 번역한 **출력 어휘**가 `"false"`·`"true"`이고, 관계도 시간뷰가
 * **원본 행을 그 출력 어휘로 읽고 있었다** — `newValue == "false"`. 원본에 `"false"`가
 * 들어오는 경로는 없으므로 그 비교는 **언제나 거짓**이고, 게다가 바로 다음 줄의 `continue`가
 * `__death` 폴백까지 막았다. 결과: `__alive` 행이 있는 캐릭터는 시간뷰에서 †도 회색도
 * 뜨지 않는다 — *사망을 적어 두었는데 시간뷰만 모른다.*
 *
 * 그 자리가 놓친 보정이 하나 더 있었다: `"dead"`라도 **사망연도 이전 시점**이면 그 해에는
 * 살아 있다. 해석 계층은 그 보정을 하고 있었고 관계도만 하지 않았다.
 *
 * 그래서 판정을 여기 한 자리로 내리고 두 소비처가 이것을 부른다. 어휘가 다시 갈릴 자리가
 * 원리적으로 없어진다(R-51 — 같은 술어·같은 범위·같은 표본).
 */
object AliveAtYear {

    /**
     * @property DEAD 그 해에 죽어 있다
     * @property ALIVE 살아 있다
     * @property UNKNOWN *모른다고 적혀 있다* — 사용자가 그렇게 고른 것이다(빈 표시)
     * @property UNSET 판정할 재료가 없다 — [UNKNOWN]과 다르다(표시 자체를 하지 않는다)
     */
    enum class Verdict { DEAD, ALIVE, UNKNOWN, UNSET }

    /**
     * 그 캐릭터 세계관의 **생존 여부 필드** — 필드키와 '생존'·'사망' 값의 글자.
     * [SemanticAlivePrecedence.aliveFieldOf]가 필드 정의에서 만든다(설정 JSON 읽기는 그쪽 몫이다).
     */
    data class AliveField(val key: String, val aliveValue: String, val deadValue: String)

    /**
     * @param changes 한 캐릭터의 상태변화 전량(연도 필터는 이 함수가 한다)
     * @param targetYear 판정할 해
     * @param aliveField 그 캐릭터의 생존 여부 필드. 주면 **그 필드키로 적은 상태변화 행**도
     *   판정에 든다 — 표준연도 뒤의 사망을 "필드키 alive · 1371 · 사망"처럼 적는 것이 엑셀 안내가
     *   말하는 보통의 표기다(사용자 확인 2026.12.01). 종전에는 이 행을 아무 판정도 읽지 않아,
     *   시점 보기의 필드 칸만 '사망'이고 관계도 †는 끝내 뜨지 않았다.
     */
    fun resolve(changes: List<CharacterStateChange>, targetYear: Int, aliveField: AliveField? = null): Verdict {
        val ordered = changes
            .sortedWith(compareBy({ it.year }, { it.month ?: 0 }, { it.day ?: 0 }, { it.id }))
        val relevant = ordered.filter { it.year <= targetYear }

        fun yearOf(change: CharacterStateChange?): Int? = change?.let {
            it.newValue.toIntOrNull() ?: if (it.newValue.isBlank()) it.year else null
        }

        // **거른 목록 안에서 정본을 고른다.** 연도 필터는 그대로 두고(아래 `__alive`의
        // `year = 0` 주석이 그 필터에 기대고 있다) *같은 키가 둘 이상일 때 누가 이기는가*만
        // [SingletonStateChanges]에 맡긴다 — 종전 `findLast`는 아래 `declaredBirthYear`의
        // `min`과 정반대 행을 집어, **한 함수 안에서 두 답**이 나왔다.
        val deathYear = yearOf(SingletonStateChanges.pick(relevant, CharacterStateChange.KEY_DEATH))
        val birthYear = yearOf(SingletonStateChanges.pick(relevant, CharacterStateChange.KEY_BIRTH))
        val aliveChange = SingletonStateChanges.pick(relevant, CharacterStateChange.KEY_ALIVE)
        // **걸러내지 않은 목록에서 읽는 출생** — 아래 갈래가 쓴다. 연도 필터가 두 행을
        // 비대칭으로 다루기 때문이다: `__alive` 행은 `year = 0`으로 들어오므로
        // (`SemanticFieldSyncHelper.upsertAliveStateChange`) **어느 시점에서도 남는데**
        // 출생 행은 미래라 걸러진다. 그래서 `__alive`가 있는 캐릭터는 태어나기 전 해에도
        // '생존'으로 판정됐고, `__alive`가 없는 하위호환 갈래는 같은 데이터에 UNSET을 냈다 —
        // **행 하나의 유무가 답을 갈랐다.**
        //
        // **가장 이른 것을 고른다.** `__birth`는 캐릭터당 한 행이 불변식이지만 엑셀·복원이
        // 두 행을 만들 수 있고, 그때 *마지막*을 고르면 두 갈래가 **다시** 갈린다:
        // 500과 1000 두 행에 targetYear 700이면 이쪽은 1000을 보고 UNSET, 아래 갈래는
        // 걸러진 목록에서 500을 보고 ALIVE다. 가장 이른 것을 고르면 *어느 선언보다도 앞선
        // 해*에만 UNSET이라 두 갈래의 답이 모든 경우에 같아진다.
        //
        // 위 갈래도 이제 [SingletonStateChanges.pick](= 가장 이른 행)을 쓰므로 **두 값의
        // 근거가 한 술어**다. 여기가 거르지 않은 목록을 보는 것만이 남은 차이이고, 그것은
        // 위 문단이 적은 대로 일부러다.
        val declaredBirthYear = yearOf(SingletonStateChanges.pick(ordered, CharacterStateChange.KEY_BIRTH))

        // 태어나기 전이면 판정할 것이 없다 — 어느 갈래든 **같은 답**이다.
        if (declaredBirthYear != null && targetYear < declaredBirthYear) return Verdict.UNSET

        // 생존 여부 필드키로 적은 이력 중 이 해까지의 마지막 것 — 그 해부터의 상태다.
        // `__death`와 겹치면 **더 나중에 일어난 일이 이긴다** — 연·월·일 전부로 견준다(PR #470 리뷰:
        // 연도만 보면 1400년 1월 '생존' 뒤 1400년 12월 사망에서 필드 행이 이겨 †가 끝내 안 떴다).
        // 사망일은 사망연도(값이 가리키는 해)와 그 행의 월·일이고, 날짜가 완전히 같으면 필드 행이 이긴다.
        val fieldChange = aliveField?.let { f ->
            ordered.lastOrNull { it.fieldKey == f.key && it.year <= targetYear }
        }
        val deathRow = SingletonStateChanges.pick(relevant, CharacterStateChange.KEY_DEATH)
        fun dateKey(year: Int, month: Int?, day: Int?) = year * 10_000L + (month ?: 0) * 100L + (day ?: 0)
        if (aliveField != null && fieldChange != null &&
            (deathYear == null || deathYear > targetYear ||
                dateKey(fieldChange.year, fieldChange.month, fieldChange.day) >=
                dateKey(deathYear, deathRow?.month, deathRow?.day))
        ) {
            return when (SemanticAlivePrecedence.aliveMarker(fieldChange.newValue, aliveField.aliveValue, aliveField.deadValue)) {
                CharacterStateChange.ALIVE_MARKER_DEAD -> Verdict.DEAD
                CharacterStateChange.ALIVE_MARKER_ALIVE -> Verdict.ALIVE
                else -> Verdict.UNKNOWN
            }
        }

        if (aliveChange != null) {
            // 적힌 것보다 **시점이 이긴다** — 양쪽으로 같다(2026.12.01).
            // ⓐ '사망'이라 적혀 있어도 사망연도 이전이면 살아 있다(종전부터).
            // ⓑ '생존'이라 적혀 있어도 사망연도부터는 죽어 있다. `__alive`는 **표준연도 시점**의 상태이고
            //    `__death`는 그 뒤에 일어난 일이다 — '생존' + 사망연도를 사망 이력으로 넘기는 설계
            //    (`death_while_alive_plan_2026-11.md` 1-2 표: "사망연도 이후면 사망")가 이 갈래를 전제로 섰는데,
            //    종전 판정은 `__alive = alive`만 보고 끝내 ALIVE를 내 관계도 †가 뜨지 않았다.
            if (deathYear != null) return if (targetYear < deathYear) Verdict.ALIVE else Verdict.DEAD
            return when (aliveChange.newValue) {
                CharacterStateChange.ALIVE_MARKER_DEAD -> Verdict.DEAD
                CharacterStateChange.ALIVE_MARKER_ALIVE -> Verdict.ALIVE
                else -> Verdict.UNKNOWN   // ALIVE_MARKER_UNKNOWN 및 사용자 자유 입력
            }
        }
        // 하위호환: `__alive`가 없으면 출생·사망으로 셈한다.
        if (deathYear != null && targetYear >= deathYear) return Verdict.DEAD
        if (birthYear != null && targetYear >= birthYear) return Verdict.ALIVE
        return Verdict.UNSET
    }
}
