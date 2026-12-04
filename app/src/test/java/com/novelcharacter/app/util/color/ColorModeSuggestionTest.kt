package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.util.color.ColorModeSuggestion.Reason
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 색상으로 바꿀 때 지금 값의 모양으로 담는 방식을 고르는가 (2026.12.05 사용자 요청).
 * 실데이터(노트20)의 눈색·머리색은 다수 문자열 필드이고, 대부분 색 하나에 몇 칸만 쉼표로 여럿이다.
 */
class ColorModeSuggestionTest {

    @Test
    fun `쉼표로 여럿인 값이 하나라도 있으면 여러 색`() {
        val r = ColorModeSuggestion.suggest(listOf("검정색", "회색", "검정색, 흰색"), multiField = false)
        assertEquals(Mode.LIST, r.mode)
        assertEquals(Reason.COMMA_VALUES, r.reason)
        assertEquals(1, r.count)
    }

    @Test
    fun `여러 값 필드는 지금 값이 모두 하나여도 여러 색`() {
        val r = ColorModeSuggestion.suggest(listOf("금발", "흑발"), multiField = true)
        assertEquals(Mode.LIST, r.mode)
        assertEquals(Reason.MULTI_FIELD, r.reason)
    }

    @Test
    fun `글자 필드에 색 하나씩이면 한 색`() {
        val r = ColorModeSuggestion.suggest(listOf("금발", "", "흑발"), multiField = false)
        assertEquals(Mode.SINGLE, r.mode)
        assertEquals(Reason.SINGLE_VALUES, r.reason)
        assertEquals(2, r.count)
    }

    @Test
    fun `값이 없으면 필드 종류를 따른다`() {
        assertEquals(Mode.SINGLE, ColorModeSuggestion.suggest(emptyList(), multiField = false).mode)
        assertEquals(Mode.LIST, ColorModeSuggestion.suggest(listOf(" "), multiField = true).mode)
    }

    @Test
    fun `절반 넘게 이름 붙은 칸이면 칸 방식과 많이 쓰인 순서의 칸 이름`() {
        val r = ColorModeSuggestion.suggest(listOf(
            "머리: 검정, 눈: 파랑",
            "눈: 금색",
            "머리: 은색, 눈: 적색, 피부: 흰색",
            "파랑"
        ), multiField = true)
        assertEquals(Mode.SLOTS, r.mode)
        assertEquals(listOf("눈", "머리", "피부"), r.slots)
        assertEquals(3, r.count)
    }

    @Test
    fun `칸 꼴이 절반 이하이거나 칸 이름이 일부에만 있으면 칸으로 고르지 않는다`() {
        val half = ColorModeSuggestion.suggest(listOf("머리: 검정", "파랑"), multiField = false)
        assertEquals(Mode.SINGLE, half.mode)
        // 토큰 하나에만 칸 이름이 있는 값은 칸 꼴이 아니다 — 쉼표 값으로 센다.
        val partial = ColorModeSuggestion.suggest(listOf("머리: 검정, 파랑", "눈: 금색, 은색"), multiField = false)
        assertEquals(Mode.LIST, partial.mode)
    }
}
