package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.SemanticRole

/**
 * **사망 기준 나이**의 산수와 양보 규칙 (순수 로직 — JVM 시험 대상).
 *
 * 역할 선언은 [SemanticRole.DEATH_AGE]가, 배선은
 * [SemanticFieldSyncHelper]와 [ConsistencyChecker]가 든다. 여기 있는 것은 **판정뿐**이다 —
 * `세 자리가 같은 뺄셈을 각자 적으면 반드시 갈린다`(R-51)가 이 파일이 서는 이유다.
 *
 * ## 세 가지를 든다
 *
 * 1. [ageAt] — 출생연도·사망연도에서 사망 시점 나이.
 * 2. [deathYearOf] — 출생연도·사망 기준 나이에서 사망연도(역산).
 * 3. [derivation] — **한 저장에 둘이 함께 실려 왔을 때 누가 양보하는가.**
 *
 * ## 왜 양보 규칙이 필요한가 — [SemanticAlivePrecedence]와 같은 자리다
 *
 * `applyFieldsToStateChange`는 **폼이 넘긴 값 전량**을 돈다. 사망연도와 사망 기준 나이가 둘 다
 * 값을 가진 캐릭터는 저장할 때마다 두 갈래를 모두 지나고, 두 갈래가 서로의 칸을 덮으면
 * **최종 상태가 `values`의 차례에 달린다**. 그래서 루프 전에 한 번 접는다.
 *
 * **둘 다 실려 오면 아무것도 파생시키지 않는다** — 사용자가 두 칸을 다 적은 것이고, 그 둘이
 * 출생연도와 맞지 않으면 *고치는 것이 아니라 말하는 것*이 이 저장소의 규약이다
 * ([ConsistencyChecker.DeathAgeMismatch] — 어느 쪽이 오타인지 앱은 모른다).
 */
object SemanticDeathAge {

    /**
     * 사망 시점의 나이 = 사망연도 − 출생연도.
     *
     * **연도가 하나라도 없으면 null이다** — 0을 내지 않는다. 이 저장소에서 연도 0은 *모름*이고
     * ([SemanticFieldSyncHelper.syncLifeYearToField]), 모름에서 나이를 지어내면 근거 없는 수가
     * 필드에 남는다. 사망이 출생보다 앞서는 데이터도 null이다 — 음수 나이를 적는 대신
     * [ConsistencyChecker.DeathBeforeBirth]가 이미 그 모순을 카드로 든다.
     */
    fun ageAt(birthYear: Int?, deathYear: Int?): Int? {
        val birth = birthYear?.takeIf { it != 0 } ?: return null
        val death = deathYear?.takeIf { it != 0 } ?: return null
        val age = death - birth
        return if (age >= 0) age else null
    }

    /**
     * 사망연도 = 출생연도 + 사망 기준 나이.
     *
     * 출생연도를 모르면 null이다 — *"스물에 죽었다"*만 아는 것은 유효한 입력이고(자율성),
     * 그때 사망연도를 지어내면 사용자가 적지 않은 연도가 연표에 선다. 음수 나이도 null이다.
     */
    fun deathYearOf(birthYear: Int?, deathAge: Int?): Int? {
        val birth = birthYear?.takeIf { it != 0 } ?: return null
        val age = deathAge?.takeIf { it >= 0 } ?: return null
        return birth + age
    }

    /**
     * 적어 둔 사망 기준 나이가 두 연도와 **어긋나는가**.
     *
     * 재료가 모자라면 어긋남이 아니다(false) — 출생연도를 모르는 채 적은 나이는 모순이 아니라
     * 그 자체로 아는 전부다. 판정이 성립하는 경우에만 [ageAt]과 대조한다.
     */
    fun disagrees(birthYear: Int?, deathYear: Int?, recordedAge: Int?): Boolean {
        val recorded = recordedAge ?: return false
        val expected = ageAt(birthYear, deathYear) ?: return false
        return recorded != expected
    }

    /** 이번 저장에서 사망연도·사망 기준 나이 중 **어느 쪽이 어느 쪽을 채우는가**. */
    enum class Derivation {
        /** 사망연도만 실려 왔다 — 사망 기준 나이를 채운다 */
        FROM_DEATH_YEAR,

        /** 사망 기준 나이만 실려 왔다 — 사망연도(와 `__death` 이력)를 역산한다 */
        FROM_DEATH_AGE,

        /** 아무것도 파생시키지 않는다 — 둘 다 실려 왔거나(명시가 이긴다) 둘 다 없다 */
        NONE
    }

    /**
     * @param fields 이 구역의 필드 정의
     * @param values 지금 저장되는 값. **빈 값은 적지 않은 것으로 본다** — 저장 규약이 빈 값을
     *   값 없음으로 읽으므로 여기서도 같게 읽는다([SemanticAlivePrecedence.deathDerivation]과
     *   같은 근거: 자리마다 갈리지 않게).
     */
    fun derivation(
        fields: List<FieldDefinition>,
        values: List<CharacterFieldValue>
    ): Derivation {
        fun hasValueFor(role: SemanticRole): Boolean {
            val field = fields.firstOrNull { SemanticRole.fromConfig(it.config) == role } ?: return false
            return values.any { it.fieldDefinitionId == field.id && it.value.isNotBlank() }
        }
        val hasYear = hasValueFor(SemanticRole.DEATH_YEAR)
        val hasAge = hasValueFor(SemanticRole.DEATH_AGE)
        return when {
            hasYear && hasAge -> Derivation.NONE
            hasYear -> Derivation.FROM_DEATH_YEAR
            hasAge -> Derivation.FROM_DEATH_AGE
            else -> Derivation.NONE
        }
    }

    /** [backfill]이 채울 한 칸. */
    data class Fill(val characterId: Long, val fieldId: Long, val age: Int)

    /**
     * **비어 있는** 사망 기준 나이를 출생·사망 이력에서 채울 목록 — 쓰지 않는다.
     *
     * **왜 있나 (노트20 실기기 2026.12.04).** 이 필드는 *"사망연도·출생연도를 둘 다 적어 두면
     * 저절로 채워집니다"*라고 말하지만, 채우기는 **저장할 때만** 돈다. 11.29에 필드를 기존
     * 세계관에 심었을 때 이미 두 연도를 가진 캐릭터 열둘은 빈칸으로 남았고 — 편집해 저장하기
     * 전까지 — 같은 데이터를 엑셀로 옮기면 가져오기의 동기화가 그 열둘을 채웠다. **경로에 따라
     * 같은 사람의 나이가 있고 없었다.**
     *
     * 규칙은 저장 때와 같다: 출생·사망 **정본 행**([SingletonStateChanges.pick])의 해로
     * [ageAt]을 구하고, 그것이 null이면(연도가 모자라거나 사망이 출생보다 앞선다) 쓰지 않는다.
     * **이미 값이 있는 칸은 건드리지 않는다** — 사용자가 적은 값일 수 있고, 어긋남은
     * 정합성 카드([ConsistencyChecker.DeathAgeMismatch])가 말한다.
     *
     * @param universeOf 캐릭터 → 그 캐릭터의 필드가 사는 세계관(무소속이면 null = 전역 구역)
     * @param deathAgeFieldOf 세계관 → 그 세계관의 사망 기준 나이 필드 id
     * @param filled 값이 이미 있는 (캐릭터, 필드)
     */
    fun backfill(
        universeOf: Map<Long, Long?>,
        deathAgeFieldOf: Map<Long?, Long>,
        filled: Set<Pair<Long, Long>>,
        changes: List<CharacterStateChange>
    ): List<Fill> {
        val byCharacter = changes.groupBy { it.characterId }
        return universeOf.mapNotNull { (characterId, universeId) ->
            val fieldId = deathAgeFieldOf[universeId] ?: return@mapNotNull null
            if ((characterId to fieldId) in filled) return@mapNotNull null
            val rows = byCharacter[characterId] ?: return@mapNotNull null
            val age = ageAt(
                SingletonStateChanges.pick(rows, CharacterStateChange.KEY_BIRTH)?.year,
                SingletonStateChanges.pick(rows, CharacterStateChange.KEY_DEATH)?.year
            ) ?: return@mapNotNull null
            Fill(characterId, fieldId, age)
        }.sortedBy { it.characterId }
    }
}
