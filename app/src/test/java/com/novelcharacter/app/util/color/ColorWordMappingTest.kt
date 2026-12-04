package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldValueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **말에 색 짝짓기** (2026.12.05 사용자 요청) — 묘사로 적은 값(`금발`)을 글자 그대로 두고 사용자가
 * 정한 색으로 읽는가, 그리고 그 짝이 같은 기본 필드에서 나온 필드 전체에 통하는가.
 *
 * 실기기 데이터(노트20)에서 눈색·머리색 157칸 중 41칸이 기본 사전으로 다 읽히지 않았다 —
 * `금발`·`흑안`·`은빛`·`물빛 푸른색` 같은 말이다.
 */
class ColorWordMappingTest {

    private fun entry(value: String, color: String? = null, field: Long = 1, label: String = "",
                      aliases: List<String> = emptyList(), usage: Int = 0, updatedAt: Long = 0) =
        FieldValueEntry(fieldDefinitionId = field, value = value, displayLabel = label,
            aliasesJson = FieldValueEntry.aliasesToJson(aliases), usageCount = usage,
            colorCode = color, updatedAt = updatedAt)

    private fun field(id: Long, universe: Long, config: String = "{}", entity: String = FieldDefinition.ENTITY_CHARACTER) =
        FieldDefinition(id = id, universeId = universe, key = "hair", name = "머리색", type = "COLOR",
            config = config, entityType = entity)

    @Test
    fun `묘사 글자가 정한 색으로 읽힌다 — 값·표시명·별칭 모두`() {
        val names = ColorNames.owned(listOf(
            entry("금발", "#E6C35C", label = "금빛 머리", aliases = listOf("금색 머리"))
        ))
        assertEquals(0xE6C35C, names["금발"])
        assertEquals(0xE6C35C, names["금빛 머리"])
        assertEquals(0xE6C35C, names["금색 머리"])
        val parsed = ColorValue.parse("금발") { names[ColorNames.key(it)] }
        assertTrue(parsed is ColorValue.Approximate && parsed.rgb == 0xE6C35C)
    }

    @Test
    fun `정한 색은 기본 사전·어휘보다 먼저 읽힌다`() {
        // '파랑'은 어휘로도 읽히지만, 사용자가 정한 파랑이 이긴다.
        val resolve = ColorNames.resolver(listOf(entry("파랑", "#1F3A93")), null)
        val parsed = ColorValue.parse("파랑", resolve)
        assertTrue(parsed is ColorValue.Approximate && parsed.rgb == 0x1F3A93)
    }

    @Test
    fun `색을 정하지 않은 말과 읽을 수 없는 코드는 짝이 없다`() {
        assertNull(ColorNames.owned(listOf(entry("은빛")))["은빛"])
        assertNull(ColorNames.wordColor(entry("은빛", "은색")))
        assertTrue(ColorValue.parse("은빛") { ColorNames.owned(listOf(entry("은빛", "#zz"))) [it] } is ColorValue.Unreadable)
    }

    @Test
    fun `값이 색 코드인 엔트리는 짝 칸을 보지 않고 종전대로 표시명이 이름이다`() {
        val names = ColorNames.owned(listOf(entry("#C0C0C0", "#000000", label = "은빛")))
        assertEquals(0xC0C0C0, names["은빛"])
        assertNull(names["#c0c0c0"])
    }

    @Test
    fun `같은 말이면 말에 정한 색이 색 코드의 표시명보다 먼저다`() {
        val names = ColorNames.owned(listOf(
            entry("#C0C0C0", label = "은빛", usage = 9),
            entry("은빛", "#D8D8E0")
        ))
        assertEquals(0xD8D8E0, names["은빛"])
    }

    @Test
    fun `같은 기본 필드에서 나온 필드는 세계관이 달라도 한 묶음이다`() {
        val linked = """{"defaultField":"7822df45e91f496c"}"""
        val a = field(1, universe = 10, config = linked)
        val b = field(2, universe = 20, config = linked)
        val other = field(3, universe = 30, config = """{"defaultField":"faef926dd6774cc8"}""")
        val unlinked = field(4, universe = 40)
        val event = field(5, universe = 20, config = linked, entity = FieldDefinition.ENTITY_EVENT)
        val all = listOf(a, b, other, unlinked, event)
        assertEquals(setOf(1L, 2L), ColorWordLinks.linkedFieldIds(a, all).toSet())
        assertEquals(listOf(4L), ColorWordLinks.linkedFieldIds(unlinked, all))
        assertEquals(setOf(5L), ColorWordLinks.linkedFieldIds(event, all).toSet())
    }

    @Test
    fun `새로 생기는 말은 묶음에서 가장 최근에 정한 색을 물려받는다`() {
        val entries = listOf(
            entry("금발", "#E6C35C", field = 1, updatedAt = 100),
            entry(" 금발 ", "#F0D070", field = 2, updatedAt = 200),
            entry("금발", "#111111", field = 9, updatedAt = 999), // 묶음 밖
            entry("은발", "#C0C0C0", field = 1, updatedAt = 300)
        )
        assertEquals("#F0D070", ColorWordLinks.inheritedColor("금발", listOf(1L, 2L), entries))
        assertNull(ColorWordLinks.inheritedColor("흑발", listOf(1L, 2L), entries))
    }
}
