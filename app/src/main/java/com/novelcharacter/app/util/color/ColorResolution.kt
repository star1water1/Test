package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.data.model.ColorOverrideKeys
import com.novelcharacter.app.data.model.ColorOverrideRow

/**
 * **색을 읽는 하나의 길** — 한 주인의 한 색상 필드에 대해 토큰 하나의 색을 정한다
 * (설계 `docs/color_owner_override_design_2026-12.md` 1장·5장).
 *
 * 위에서 처음 답이 나오는 것을 쓴다.
 * 1. 값이 색 코드(`#B8322A`)이면 그 값이 곧 색이다 — 주인의 색은 **글자로 적은 토큰에만** 붙는다
 *    ([ColorNames.wordColor]가 색 코드 엔트리의 짝을 무시하는 것과 같은 규칙).
 * 2. **주인의 색** — 이 주인의 이 칸, 이 말 키에 붙인 색([ColorOverrideRow]).
 * 3. **말의 색**(#483)과 사전·어휘 해석 — 호출부가 넘기는 [namedColor](보통 [ColorNames.resolver])와
 *    [ColorLexicon]. 지금까지 각 자리가 부르던 [ColorValue.parse]와 같다.
 * 4. 읽을 수 없음.
 *
 * 칸 방식([Mode.SLOTS])이 아니면 칸은 늘 `""`로 찾는다 — 방식이 바뀌어 칸 이름이 붙은 채 남은 짝은
 * 맞지 않아 **쉬는 짝**이 된다(설계 3-3, 지우지 않는다). 읽을 수 없는 색 코드를 든 짝(외부 편집 오타)은
 * 없는 것으로 본다.
 *
 * 주인이 없는 자리(값 목록·필드 편집 창)는 [withoutOwner]를 쓴다 — [ColorValue.parse]와 같다.
 */
class ColorResolution private constructor(
    private val mode: Mode,
    private val owned: Map<Key, Int>,
    private val namedColor: (String) -> Int?
) {
    /** 색이 어디서 왔는가 — 고르기 창이 출처와 '기본 색으로 되돌리기'를 보일 때 쓴다(설계 6-1). */
    enum class Source { CODE, OWNER, NAMED, NONE }

    data class Resolved(val value: ColorValue, val source: Source)

    private data class Key(val slot: String, val wordKey: String)

    fun resolve(token: ColorValue.Token): ColorValue = resolveWithSource(token.slot, token.raw).value

    fun resolve(slot: String?, raw: String): ColorValue = resolveWithSource(slot, raw).value

    fun resolveWithSource(slot: String?, raw: String): Resolved {
        val text = raw.trim()
        ColorValue.exactRgb(text)?.let { return Resolved(ColorValue.Exact(raw, it), Source.CODE) }
        // 주인의 색은 사용자가 고른 색이라 **정확**이다(설계 6-2) — 출처는 [Source.OWNER]가 따로 든다.
        // `raw`는 말 그대로 둔다: [ColorValue.Exact]의 raw가 색 코드라고 기대하는 자리는 출처를 먼저 본다.
        ownerRgb(slot, text)?.let { return Resolved(ColorValue.Exact(raw, it), Source.OWNER) }
        return when (val parsed = ColorValue.parse(raw, namedColor)) {
            is ColorValue.Unreadable -> Resolved(parsed, Source.NONE)
            else -> Resolved(parsed, Source.NAMED)
        }
    }

    /** 이 칸·이 말에 주인의 색이 있으면 그 색. 색 코드 토큰에는 늘 없다. */
    fun ownerRgb(slot: String?, raw: String): Int? {
        if (owned.isEmpty()) return null
        if (ColorValue.exactRgb(raw) != null) return null
        return owned[Key(slotKey(mode, slot), ColorOverrideKeys.wordKey(raw))]
    }

    /** 값 하나(여러 토큰)를 이 길로 푼다 — [ColorValue.parseList]의 순서 그대로. */
    fun resolveValue(raw: String): List<ColorValue> =
        ColorValue.parseList(raw, mode).map { resolve(it) }

    /**
     * 값들의 읽기 수 — [ColorValue.count]와 같되 주인의 색을 먼저 본다.
     * 주인의 색이 붙은 토큰은 '정확'으로 센다 — 사용자가 고른 색이다(설계 6-2).
     */
    fun count(values: Iterable<String>): ColorValue.Counts {
        var exact = 0
        var approximate = 0
        var unreadable = 0
        for (raw in values) for (value in resolveValue(raw)) when (value) {
            is ColorValue.Exact -> exact++
            is ColorValue.Approximate -> approximate++
            is ColorValue.Unreadable -> unreadable++
        }
        return ColorValue.Counts(exact, approximate, unreadable)
    }

    companion object {
        /**
         * 한 주인·한 필드의 짝으로 만든다. [rows]는 **그 주인의 그 필드 것만** 넘길 것 —
         * 다른 필드의 짝이 섞이면 같은 말이 엉뚱한 색으로 읽힌다(호출부가 거른다).
         */
        fun of(
            mode: Mode,
            rows: Iterable<ColorOverrideRow>,
            namedColor: (String) -> Int?
        ): ColorResolution {
            val owned = HashMap<Key, Int>()
            for (row in rows) {
                // 칸 방식이 아닌데 칸 이름이 붙은 짝은 ""로 접지 않는다 — 방식이 바뀌어 쉬는 짝이다(3-3).
                if (mode != Mode.SLOTS && row.slot.isNotEmpty()) continue
                val rgb = ColorValue.exactRgb(row.colorCode) ?: continue
                owned[Key(slotKey(mode, row.slot), row.wordKey)] = rgb
            }
            return ColorResolution(mode, owned, namedColor)
        }

        /** 주인이 없는 자리 — 말의 색·사전까지만(지금의 [ColorValue.parse]와 같다). */
        fun withoutOwner(mode: Mode, namedColor: (String) -> Int?): ColorResolution =
            ColorResolution(mode, emptyMap(), namedColor)

        /**
         * 여러 주인의 짝을 주인·필드별로 묶는다 — 목록·통계처럼 주인마다 [of]를 만들 때
         * 짝 표를 한 번만 읽기 위함(설계 8장 비용 축).
         */
        fun <R : ColorOverrideRow> group(rows: Iterable<R>): Map<Pair<Long, Long>, List<R>> =
            rows.groupBy { it.ownerId to it.fieldDefinitionId }

        private fun slotKey(mode: Mode, slot: String?): String =
            if (mode == Mode.SLOTS) ColorOverrideKeys.slot(slot) else ""
    }
}
