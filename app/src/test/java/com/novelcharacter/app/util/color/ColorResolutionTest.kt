package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 색을 읽는 순서 — 설계 `docs/color_owner_override_design_2026-12.md` 1장·3-2·3-3. */
class ColorResolutionTest {

    private val gold = 0xE0B040
    private val pale = 0xF4E3A1
    private val red = 0xB8322A

    /** 말의 색(#483) 자리 — `금발`만 안다. */
    private val named: (String) -> Int? = { if (it.trim() == "금발") gold else null }

    private fun pair(word: String, color: String, slot: String = "", field: Long = 1L) =
        CharacterColorOverride(
            characterId = 7L, fieldDefinitionId = field, slot = slot,
            wordKey = word.trim(), word = word, colorCode = color
        )

    private fun rgb(value: ColorValue): Int? = when (value) {
        is ColorValue.Exact -> value.rgb
        is ColorValue.Approximate -> value.rgb
        is ColorValue.Unreadable -> null
    }

    @Test fun 주인의_색이_말의_색보다_먼저다() {
        val r = ColorResolution.of(Mode.SINGLE, listOf(pair("금발", "#F4E3A1")), named)
        val got = r.resolveWithSource(null, "금발")
        assertEquals(pale, rgb(got.value))
        assertEquals(ColorResolution.Source.OWNER, got.source)
    }

    /** 사용자가 고른 색이라 정확이다(설계 6-2) — 값 글자는 말 그대로다(색 코드로 바뀌지 않는다). */
    @Test fun 주인의_색은_정확이고_글자는_말_그대로다() {
        val r = ColorResolution.of(Mode.SINGLE, listOf(pair("금발", "#F4E3A1")), named)
        assertEquals(ColorValue.Exact("금발", pale), r.resolve(null, "금발"))
    }

    @Test fun 짝이_없으면_말의_색과_사전으로_읽는다() {
        val r = ColorResolution.of(Mode.SINGLE, emptyList(), named)
        assertEquals(gold, rgb(r.resolve(null, "금발")))
        assertEquals(ColorResolution.Source.NAMED, r.resolveWithSource(null, "금발").source)
        assertEquals(ColorResolution.Source.NONE, r.resolveWithSource(null, "아무말").source)
    }

    @Test fun 색_코드_값에는_주인의_색이_붙지_않는다() {
        val r = ColorResolution.of(Mode.SINGLE, listOf(pair("#B8322A", "#F4E3A1")), named)
        val got = r.resolveWithSource(null, "#B8322A")
        assertEquals(red, rgb(got.value))
        assertEquals(ColorResolution.Source.CODE, got.source)
    }

    @Test fun 키는_trim만_하고_대소문자를_가린다() {
        val r = ColorResolution.of(Mode.LIST, listOf(pair("Gold", "#F4E3A1")), { null })
        assertEquals(pale, rgb(r.resolve(null, "  Gold ")))
        assertNull(r.ownerRgb(null, "gold"))
    }

    @Test fun 칸_방식은_칸마다_따로다() {
        val r = ColorResolution.of(
            Mode.SLOTS,
            listOf(pair("금발", "#F4E3A1", slot = "머리"), pair("금발", "#B8322A", slot = "눈")),
            named
        )
        val values = r.resolveValue("머리: 금발, 눈: 금발, 금발")
        assertEquals(listOf(pale, red, gold), values.map(::rgb))
    }

    @Test fun 칸_방식이_아니면_칸_이름_붙은_짝은_쉰다() {
        val r = ColorResolution.of(Mode.LIST, listOf(pair("금발", "#F4E3A1", slot = "머리")), named)
        assertEquals(gold, rgb(r.resolve(null, "금발")))
    }

    @Test fun 읽을_수_없는_색_코드의_짝은_없는_것으로_본다() {
        val r = ColorResolution.of(Mode.SINGLE, listOf(pair("금발", "#GGGGGG")), named)
        assertEquals(gold, rgb(r.resolve(null, "금발")))
    }

    @Test fun 주인_없는_자리는_parse와_같다() {
        val r = ColorResolution.withoutOwner(Mode.SINGLE, named)
        for (raw in listOf("금발", "#B8322A", "빨간색", "아무말")) {
            assertEquals(ColorValue.parse(raw, named), r.resolve(null, raw))
        }
    }

    @Test fun 읽기_수는_짝을_읽을_수_있음으로_센다() {
        val r = ColorResolution.of(Mode.LIST, listOf(pair("아무말", "#F4E3A1")), named)
        val counts = r.count(listOf("아무말, #B8322A, 모르는말"))
        // 짝이 붙은 '아무말'은 정확으로 센다(설계 6-2) — 색 코드와 같은 갈래.
        assertEquals(ColorValue.Counts(exact = 2, approximate = 0, unreadable = 1), counts)
    }

    @Test fun 주인과_필드로_묶는다() {
        val rows = listOf(pair("금발", "#F4E3A1", field = 1L), pair("금발", "#B8322A", field = 2L))
        val grouped = ColorResolution.group(rows)
        assertEquals(setOf(7L to 1L, 7L to 2L), grouped.keys)
        assertTrue(grouped.values.all { it.size == 1 })
    }
}
