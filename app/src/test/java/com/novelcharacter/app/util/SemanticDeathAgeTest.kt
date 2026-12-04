package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **사망 기준 나이**의 산수와 양보 규칙 (2026.11.29 사용자 요청 · 확정 Q1).
 *
 * 이 시험이 잠그는 것 셋:
 *  - **연도 0은 모름이다** — 자리표시자에서 나이를 지어내면 근거 없는 수가 필드에 남는다.
 *  - **출생연도를 모르면 사망연도를 지어내지 않는다** — *"스물에 죽었다"*는 유효한 입력이다.
 *  - **둘 다 적혀 오면 아무것도 파생시키지 않는다** — 명시가 파생을 이기고, 어긋남은
 *    정합성 카드가 말한다(저장 경로가 사용자가 적은 쪽을 고르지 않는다).
 */
class SemanticDeathAgeTest {

    private fun field(id: Long, role: SemanticRole) = FieldDefinition(
        id = id, universeId = 1, key = role.key, name = role.label,
        type = FieldType.NUMBER.name, config = """{"semanticRole":"${role.key}"}"""
    )

    private fun value(fieldId: Long, v: String) =
        CharacterFieldValue(characterId = 1, fieldDefinitionId = fieldId, value = v)

    // ── ageAt ──

    @Test
    fun `두 연도에서 사망 시점 나이를 뺀다`() {
        assertEquals(40, SemanticDeathAge.ageAt(1460, 1500))
    }

    @Test
    fun `같은 해에 태어나 죽으면 0이다`() {
        assertEquals(0, SemanticDeathAge.ageAt(1500, 1500))
    }

    @Test
    fun `연도가 하나라도 없으면 나이가 없다`() {
        assertNull(SemanticDeathAge.ageAt(null, 1500))
        assertNull(SemanticDeathAge.ageAt(1460, null))
        assertNull(SemanticDeathAge.ageAt(null, null))
    }

    /** 연도 `0`은 이 저장소에서 **미상 자리표시자**다 — 거기서 나이를 세면 1500살이 나온다. */
    @Test
    fun `연도 0은 모름이라 나이를 내지 않는다`() {
        assertNull(SemanticDeathAge.ageAt(0, 1500))
        assertNull(SemanticDeathAge.ageAt(1460, 0))
    }

    @Test
    fun `사망이 출생보다 앞서면 음수 대신 아무것도 내지 않는다`() {
        assertNull(SemanticDeathAge.ageAt(1500, 1460))
    }

    // ── deathYearOf ──

    @Test
    fun `출생연도와 나이에서 사망연도를 역산한다`() {
        assertEquals(1500, SemanticDeathAge.deathYearOf(1460, 40))
    }

    @Test
    fun `출생연도를 모르면 사망연도를 지어내지 않는다`() {
        assertNull(SemanticDeathAge.deathYearOf(null, 20))
        assertNull(SemanticDeathAge.deathYearOf(0, 20))
    }

    @Test
    fun `나이를 모르거나 음수면 역산하지 않는다`() {
        assertNull(SemanticDeathAge.deathYearOf(1460, null))
        assertNull(SemanticDeathAge.deathYearOf(1460, -1))
    }

    @Test
    fun `태어난 해에 죽은 것도 역산된다`() {
        assertEquals(1460, SemanticDeathAge.deathYearOf(1460, 0))
    }

    // ── disagrees ──

    @Test
    fun `적은 나이가 두 연도와 다르면 어긋남이다`() {
        assertTrue(SemanticDeathAge.disagrees(1460, 1500, 39))
    }

    @Test
    fun `맞으면 어긋남이 아니다`() {
        assertFalse(SemanticDeathAge.disagrees(1460, 1500, 40))
    }

    /** 재료가 모자란 것은 **모순이 아니다** — 출생연도 없이 적은 나이가 아는 전부일 수 있다. */
    @Test
    fun `재료가 모자라면 어긋남이 아니다`() {
        assertFalse(SemanticDeathAge.disagrees(null, 1500, 40))
        assertFalse(SemanticDeathAge.disagrees(1460, null, 40))
        assertFalse(SemanticDeathAge.disagrees(0, 0, 40))
        assertFalse(SemanticDeathAge.disagrees(1460, 1500, null))
    }

    @Test
    fun `사망이 출생보다 앞서는 데이터는 이 카드가 아니다`() {
        // 그 모순은 DeathBeforeBirth가 든다 — 여기서 또 세면 같은 사실이 카드 둘로 뜬다.
        assertFalse(SemanticDeathAge.disagrees(1500, 1460, 40))
    }

    // ── derivation ──

    private val deathYearField = field(10, SemanticRole.DEATH_YEAR)
    private val deathAgeField = field(11, SemanticRole.DEATH_AGE)
    private val fields = listOf(deathYearField, deathAgeField)

    @Test
    fun `사망연도만 실려 오면 나이를 채운다`() {
        assertEquals(
            SemanticDeathAge.Derivation.FROM_DEATH_YEAR,
            SemanticDeathAge.derivation(fields, listOf(value(10, "1500")))
        )
    }

    @Test
    fun `나이만 실려 오면 사망연도를 역산한다`() {
        assertEquals(
            SemanticDeathAge.Derivation.FROM_DEATH_AGE,
            SemanticDeathAge.derivation(fields, listOf(value(11, "40")))
        )
    }

    /** **명시가 파생을 이긴다** — 사용자가 두 칸을 다 적었으면 어느 쪽도 덮지 않는다. */
    @Test
    fun `둘 다 실려 오면 아무것도 파생시키지 않는다`() {
        assertEquals(
            SemanticDeathAge.Derivation.NONE,
            SemanticDeathAge.derivation(fields, listOf(value(10, "1500"), value(11, "39")))
        )
    }

    @Test
    fun `아무것도 없으면 할 일이 없다`() {
        assertEquals(SemanticDeathAge.Derivation.NONE, SemanticDeathAge.derivation(fields, emptyList()))
    }

    /** 빈 값은 **적지 않은 것**이다 — 저장 규약이 그렇게 읽으므로 여기서도 같게 읽는다. */
    @Test
    fun `빈 값은 적지 않은 것으로 본다`() {
        assertEquals(
            SemanticDeathAge.Derivation.FROM_DEATH_YEAR,
            SemanticDeathAge.derivation(fields, listOf(value(10, "1500"), value(11, "   ")))
        )
        assertEquals(
            SemanticDeathAge.Derivation.NONE,
            SemanticDeathAge.derivation(fields, listOf(value(10, ""), value(11, "")))
        )
    }

    @Test
    fun `역할 필드가 없으면 파생이 없다`() {
        assertEquals(
            SemanticDeathAge.Derivation.NONE,
            SemanticDeathAge.derivation(emptyList(), listOf(value(10, "1500")))
        )
        // 사망연도 필드만 있는 세계관: 채울 나이 칸이 없으니 FROM_DEATH_YEAR여도 쓸 곳이 없고,
        // 그 판정은 호출부가 필드를 못 찾아 빠지는 것으로 끝난다(여기서는 접기만 본다).
        assertEquals(
            SemanticDeathAge.Derivation.FROM_DEATH_YEAR,
            SemanticDeathAge.derivation(listOf(deathYearField), listOf(value(10, "1500")))
        )
    }

    @Test
    fun `다른 캐릭터의 값이 섞여도 필드 id로만 본다`() {
        // 값 목록은 한 캐릭터의 것이지만, 필드 id가 다른 값은 이 판정에 들어오지 않아야 한다.
        assertEquals(
            SemanticDeathAge.Derivation.NONE,
            SemanticDeathAge.derivation(fields, listOf(value(99, "1500")))
        )
    }

    // ── 심기 전부터 두 연도를 가진 캐릭터의 빈칸 채우기 (노트20 실기기 2026.12.04) ──

    private fun change(characterId: Long, key: String, year: Int, id: Long = 0) =
        CharacterStateChange(id = id, characterId = characterId, year = year, fieldKey = key, newValue = "", code = null)

    private fun lived(characterId: Long, birth: Int, death: Int) = listOf(
        change(characterId, CharacterStateChange.KEY_BIRTH, birth),
        change(characterId, CharacterStateChange.KEY_DEATH, death)
    )

    @Test
    fun `두 연도가 있고 칸이 비었으면 세계관의 사망 기준 나이 필드에 채운다`() {
        // 실기기의 모양: 레넬 하르모니아 1074→1175 = 101
        val fills = SemanticDeathAge.backfill(
            universeOf = mapOf(1L to 7L, 2L to null),
            deathAgeFieldOf = mapOf(7L to 70L, null to 90L),
            filled = emptySet(),
            changes = lived(1, 1074, 1175) + lived(2, 300, 320)
        )
        assertEquals(
            listOf(SemanticDeathAge.Fill(1, 70, 101), SemanticDeathAge.Fill(2, 90, 20)),
            fills
        )
    }

    @Test
    fun `이미 적힌 값은 어긋나도 덮지 않는다`() {
        val fills = SemanticDeathAge.backfill(
            mapOf(1L to 7L), mapOf(7L to 70L), filled = setOf(1L to 70L), changes = lived(1, 1074, 1175)
        )
        assertTrue("어긋남은 정합성 카드가 말한다 — 채우기가 고치지 않는다", fills.isEmpty())
    }

    @Test
    fun `재료가 모자라거나 거꾸로면 쓰지 않는다`() {
        val changes = listOf(change(1, CharacterStateChange.KEY_DEATH, 1175)) +   // 출생 없음
            lived(2, 0, 1175) +                                                    // 출생 미상(0)
            lived(3, 1200, 1100)                                                   // 사망이 출생보다 앞
        val fills = SemanticDeathAge.backfill(
            mapOf(1L to 7L, 2L to 7L, 3L to 7L, 4L to 7L), mapOf(7L to 70L), emptySet(), changes
        )
        assertTrue(fills.isEmpty())
    }

    @Test
    fun `사망 기준 나이 필드가 없는 세계관의 캐릭터는 건너뛴다`() {
        val fills = SemanticDeathAge.backfill(
            mapOf(1L to 8L, 2L to null), mapOf(7L to 70L), emptySet(), lived(1, 10, 50) + lived(2, 10, 50)
        )
        assertTrue(fills.isEmpty())
    }

    @Test
    fun `밑줄 키 행이 둘이면 저장 경로와 같은 정본 행을 읽는다`() {
        val changes = lived(1, 1000, 1050) + change(1, CharacterStateChange.KEY_BIRTH, 1010, id = 99)
        val expectedBirth = SingletonStateChanges.pick(changes, CharacterStateChange.KEY_BIRTH)!!.year
        val fills = SemanticDeathAge.backfill(mapOf(1L to 7L), mapOf(7L to 70L), emptySet(), changes)
        assertEquals(1050 - expectedBirth, fills.single().age)
    }
}
