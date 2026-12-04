package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig

/**
 * **색상 필드로 바꿀 때 담는 방식을 지금 쓰는 값의 모양에서 고른다** (2026.12.05 사용자 요청).
 *
 * 종전에는 바꾸는 길마다 달랐다 — 필드 편집 창의 "색상 필드로 바꾸기" 배너만 원래 필드가 여러 값이면
 * '여러 색'을 골랐고, 종류 목록에서 직접 '색상'을 고르면 늘 '한 색'이었다. 그러면 `검정색, 흰색`이
 * 한 덩어리로 읽혀 '읽을 수 없음'이 된다. 어느 쪽도 **실제 값을 보지 않았고**, 그래서 '이름 붙은 칸'은
 * 고를 길이 없었고 칸 이름도 채워지지 않았다.
 *
 * 규칙 (위에서부터 처음 맞는 것):
 * 1. 값의 **절반 넘게**가 `머리: 검정, 눈: 파랑`처럼 모든 토큰에 칸 이름이 붙어 있으면 → **이름 붙은 칸**,
 *    칸은 쓰인 이름을 많이 쓰인 순서로(같으면 먼저 나온 순서).
 * 2. 쉼표로 여럿인 값이 **하나라도** 있으면 → **여러 색** (하나라도 있으면 한 색으로는 그 값을 못 읽는다).
 * 3. 원래 여러 값을 담는 필드면 → **여러 색** (지금 값이 모두 하나여도 여럿을 쓰려고 만든 필드다).
 * 4. 그 밖 → **한 색**.
 *
 * 고르기만 한다 — 값은 바꾸지 않고, 사용자는 저장 전에 언제든 다른 방식을 고를 수 있다.
 */
object ColorModeSuggestion {

    enum class Reason { SLOT_LABELS, COMMA_VALUES, MULTI_FIELD, SINGLE_VALUES, NO_VALUES }

    data class Result(
        val mode: ColorFieldConfig.Mode,
        val slots: List<String>,
        val reason: Reason,
        /** 근거가 된 값의 수(칸 꼴 값 · 쉼표 값 · 전체 값). */
        val count: Int
    )

    fun suggest(values: Collection<String>, multiField: Boolean): Result {
        val present = values.filter { it.isNotBlank() }
        if (present.isEmpty()) {
            return Result(if (multiField) ColorFieldConfig.Mode.LIST else ColorFieldConfig.Mode.SINGLE,
                emptyList(), if (multiField) Reason.MULTI_FIELD else Reason.NO_VALUES, 0)
        }
        val slotted = present.mapNotNull(::slotNames)
        if (slotted.size * 2 > present.size) {
            val order = LinkedHashMap<String, Int>()
            slotted.flatten().forEach { order[it] = (order[it] ?: 0) + 1 }
            val first = order.keys.withIndex().associate { (i, name) -> name to i }
            val names = order.keys.sortedWith(compareByDescending<String> { order.getValue(it) }.thenBy { first.getValue(it) })
            return Result(ColorFieldConfig.Mode.SLOTS, names, Reason.SLOT_LABELS, slotted.size)
        }
        val comma = present.count { ColorValue.parseList(it, ColorFieldConfig.Mode.LIST).size > 1 }
        if (comma > 0) return Result(ColorFieldConfig.Mode.LIST, emptyList(), Reason.COMMA_VALUES, comma)
        if (multiField) return Result(ColorFieldConfig.Mode.LIST, emptyList(), Reason.MULTI_FIELD, present.size)
        return Result(ColorFieldConfig.Mode.SINGLE, emptyList(), Reason.SINGLE_VALUES, present.size)
    }

    /** 값의 모든 토큰에 올바른 칸 이름이 붙어 있으면 그 이름들, 아니면 null. */
    private fun slotNames(value: String): List<String>? {
        val tokens = ColorValue.parseList(value, ColorFieldConfig.Mode.SLOTS)
        if (tokens.isEmpty()) return null
        val names = tokens.map { it.slot?.trim() ?: return null }
        if (names.any { !ColorFieldConfig.isValidSlot(it) }) return null
        return names.distinct()
    }
}
