package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [SemanticAlivePrecedence] — 사용자가 고른 생존여부가 사망연도 파생을 이긴다.
 *
 * **잠그는 것은 차례 독립성이다.** 종전 결함의 뿌리는 두 갈래(`DEATH_YEAR`·`ALIVE`)가 한
 * 저장에서 같은 칸을 쓰면서 **값 목록의 차례**에 따라 답이 갈린 것이었다. 이 판정이 루프
 * 밖에서 한 번 서면 차례가 답을 바꾸지 못한다.
 */
class SemanticAlivePrecedenceTest {

    private val ALIVE_CONFIG =
        """{"semanticRole":"${SemanticRole.ALIVE.key}","aliveValue":"생존","deadValue":"사망"}"""

    private fun aliveField(id: Long = 10L, config: String = ALIVE_CONFIG) = FieldDefinition(
        id = id, universeId = 1L, key = "alive", name = "생존여부",
        type = FieldType.SELECT.name, config = config
    )

    private fun deathField(id: Long = 20L) = FieldDefinition(
        id = id, universeId = 1L, key = "death", name = "사망연도", type = FieldType.NUMBER.name,
        config = """{"semanticRole":"${SemanticRole.DEATH_YEAR.key}"}"""
    )

    private fun value(fieldId: Long, v: String) =
        CharacterFieldValue(characterId = 1L, fieldDefinitionId = fieldId, value = v)

    /** 생존여부 필드가 없으면 파생이 그대로 돈다 — 이 규칙이 켜지는 자리를 좁힌다. */
    @Test
    fun `생존여부 필드가 없으면 파생이 그대로 돈다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.APPLY,
            SemanticAlivePrecedence.deathDerivation(listOf(deathField()), listOf(value(20L, "1000")))
        )
    }

    /** 값이 안 실려 온 저장 — 사망연도만 적은 사용자는 종전대로 생존여부를 받아야 한다. */
    @Test
    fun `생존여부 값이 안 실려 오면 파생이 그대로 돈다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.APPLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()), listOf(value(20L, "1000"))
            )
        )
    }

    /** 빈 값은 고르지 않은 것이다 — 저장 규약이 빈 값을 값 없음으로 읽는 것과 같게 읽는다. */
    @Test
    fun `빈 생존여부는 고르지 않은 것으로 본다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.APPLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()), listOf(value(10L, "   "), value(20L, "1000"))
            )
        )
    }

    /** **이 판이 고친 자리다** — '불명'을 고르면 파생이 필드값을 되덮지 않는다. */
    @Test
    fun `불명을 고르면 이력만 남기고 필드값은 건드리지 않는다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()), listOf(value(10L, "불명"), value(20L, "1000"))
            )
        )
    }

    /** '사망'도 명시다 — 파생이 같은 값을 다시 쓸 이유가 없고, `__alive`는 ALIVE 갈래의 몫이다. */
    @Test
    fun `사망을 고르면 이력만 남긴다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()), listOf(value(10L, "사망"), value(20L, "1000"))
            )
        )
    }

    /** '생존'은 사망연도를 **지우는** 선택이라 파생이 아무것도 하지 않아야 한다. */
    @Test
    fun `생존을 고르면 사망연도 갈래는 아무것도 하지 않는다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.SKIP,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()), listOf(value(10L, "생존"), value(20L, "1000"))
            )
        )
    }

    /** **차례가 답을 바꾸지 못한다** — 이것이 이 판정을 루프 밖으로 뺀 이유다. */
    @Test
    fun `값 목록의 차례가 답을 바꾸지 못한다`() {
        val fields = listOf(aliveField(), deathField())
        for (v in listOf("생존", "사망", "불명")) {
            val forward = SemanticAlivePrecedence.deathDerivation(
                fields, listOf(value(10L, v), value(20L, "1000"))
            )
            val reversed = SemanticAlivePrecedence.deathDerivation(
                fields, listOf(value(20L, "1000"), value(10L, v))
            )
            assertEquals("차례가 답을 바꿨다: $v", forward, reversed)
        }
    }

    /**
     * 못 읽는 config는 **필드 자체가 안 잡혀** 종전 동작이 된다 — `SemanticRole.fromConfig`가
     * 파싱 문지기이므로, 판정 함수 안쪽에 파싱 갈래를 따로 둘 필요가 없다는 것을 잰다.
     */
    @Test
    fun `설정을 못 읽는 필드는 잡히지 않아 종전 동작이 된다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.APPLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(config = """{"semanticRole":"${SemanticRole.ALIVE.key}"""), deathField()),
                listOf(value(10L, "불명"), value(20L, "1000"))
            )
        )
    }

    /** `aliveValue`가 비어 있으면 '생존'을 가려낼 수 없다 — 지우는 쪽으로 넘기지 않는다. */
    @Test
    fun `aliveValue가 비어 있으면 지우는 갈래로 가지 않는다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(
                    aliveField(config = """{"semanticRole":"${SemanticRole.ALIVE.key}","deadValue":"사망"}"""),
                    deathField()
                ),
                listOf(value(10L, "무엇이든"), value(20L, "1000"))
            )
        )
    }

    // ── '생존'인데 사망연도가 적혔다 — 연동이 처분을 가른다 (2026.11.29) ──

    /**
     * **연동이 켜져 있으면 '생존'도 이력을 적는다** ([DeathWhileAliveLink]).
     *
     * 종전에는 이 조합이 언제나 [SemanticAlivePrecedence.DeathDerivation.SKIP]이었고,
     * `ALIVE` 갈래가 사망연도 필드값까지 **말없이 지웠다.** 이 시험이 그 갈래가 돌아오는 것을 막는다.
     */
    @Test
    fun `생존이어도 연동이 켜져 있으면 이력을 적는다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()),
                listOf(value(10L, "생존"), value(20L, "1000")),
                deathWhileAliveEnabled = true
            )
        )
    }

    @Test
    fun `생존이고 연동이 꺼져 있으면 아무것도 하지 않는다`() {
        assertEquals(
            SemanticAlivePrecedence.DeathDerivation.SKIP,
            SemanticAlivePrecedence.deathDerivation(
                listOf(aliveField(), deathField()),
                listOf(value(10L, "생존"), value(20L, "1000")),
                deathWhileAliveEnabled = false
            )
        )
    }

    /** 연동은 '생존'만 가른다 — '사망'·'불명'의 처분은 종전 그대로다. */
    @Test
    fun `연동은 사망과 불명의 처분을 바꾸지 않는다`() {
        for (chosen in listOf("사망", "불명", "알 수 없음")) {
            for (enabled in listOf(true, false)) {
                assertEquals(
                    "chosen=$chosen enabled=$enabled",
                    SemanticAlivePrecedence.DeathDerivation.HISTORY_ONLY,
                    SemanticAlivePrecedence.deathDerivation(
                        listOf(aliveField(), deathField()),
                        listOf(value(10L, chosen), value(20L, "1000")),
                        deathWhileAliveEnabled = enabled
                    )
                )
            }
        }
    }

    /** 생존여부가 안 실려 온 저장은 연동과 무관하게 종전 그대로다. */
    @Test
    fun `생존여부가 없으면 연동과 무관하게 파생이 돈다`() {
        for (enabled in listOf(true, false)) {
            assertEquals(
                SemanticAlivePrecedence.DeathDerivation.APPLY,
                SemanticAlivePrecedence.deathDerivation(
                    listOf(aliveField(), deathField()),
                    listOf(value(20L, "1000")),
                    deathWhileAliveEnabled = enabled
                )
            )
        }
    }

    // ── chosenAlive — 자동 등록 표식이 붙는 자리를 가른다 ──

    @Test
    fun `생존을 고른 저장만 chosenAlive다`() {
        val fields = listOf(aliveField(), deathField())
        assertTrue(SemanticAlivePrecedence.chosenAlive(fields, listOf(value(10L, "생존"))))
        assertFalse(SemanticAlivePrecedence.chosenAlive(fields, listOf(value(10L, "사망"))))
        assertFalse(SemanticAlivePrecedence.chosenAlive(fields, listOf(value(10L, "불명"))))
    }

    @Test
    fun `빈 값과 값 없음은 고르지 않은 것이다`() {
        val fields = listOf(aliveField(), deathField())
        assertFalse(SemanticAlivePrecedence.chosenAlive(fields, listOf(value(10L, "   "))))
        assertFalse(SemanticAlivePrecedence.chosenAlive(fields, listOf(value(20L, "1000"))))
        assertFalse(SemanticAlivePrecedence.chosenAlive(fields, emptyList()))
    }

    @Test
    fun `생존여부 필드가 없으면 chosenAlive가 아니다`() {
        assertFalse(SemanticAlivePrecedence.chosenAlive(listOf(deathField()), listOf(value(20L, "1000"))))
    }

    /** 두 판정이 **같은 규칙으로 값을 읽는다** — 갈리면 표식이 엉뚱한 행에 붙는다. */
    @Test
    fun `chosenAlive와 deathDerivation이 같은 값을 같게 읽는다`() {
        val fields = listOf(aliveField(), deathField())
        for (chosen in listOf("생존", "사망", "불명", "", "   ", "옛 값")) {
            val values = listOf(value(10L, chosen), value(20L, "1000"))
            val alive = SemanticAlivePrecedence.chosenAlive(fields, values)
            val onEnabled = SemanticAlivePrecedence.deathDerivation(fields, values, true)
            val onDisabled = SemanticAlivePrecedence.deathDerivation(fields, values, false)
            // '생존'을 고른 저장만 연동 여부에 따라 처분이 갈린다.
            assertEquals("chosen=$chosen", alive, onEnabled != onDisabled)
        }
    }
}
