package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.data.model.ColorOverrideKeys
import com.novelcharacter.app.data.model.ColorOverrideRow

/**
 * 값 글자가 바뀔 때 주인의 색(짝)을 옮기는 계획 — 순수 함수(설계 docs/color_owner_override_design_2026-12.md 4-2·4-3).
 *
 * 주인 하나·필드 하나의 짝을 받아 무엇을 지우고 무엇을 넣을지 정한다. 쓰기는 부르는 쪽이 한다.
 *
 * - 옮길 짝: 말 키가 [Move.matchWords]에 든 짝(같음은 값 다시 쓰기와 같다 — trim, 대소문자 가림). 새 키는 같은 칸·[Move.newWord].
 * - 옛 말이 그 주인에게 남으면([Move.oldWordRemains]) 옮기지 않고 **복사**한다 — 남은 이력의 옛 말이 색을 잃지 않게(4-3).
 * - 새 키에 이미 짝이 있으면 4-2: 보이는 짝이 이긴다 / 둘 다 보이면 [Move.bothVisibleMoverWins] / 둘 다 쉬면 옮겨 오는 짝.
 *   여러 짝이 같은 새 키로 모이면(병합) 보이는 것, 그다음 먼저 온 것.
 * - 진 짝은 [Plan.losers]로 돌려준다 — 부르는 쪽이 백업에 담고 수를 알린다(버리지 않는다).
 */
object ColorOverrideMoves {

    data class Key(val slot: String, val wordKey: String)

    class Move(
        /** 옛 말들 — 값 다시 쓰기의 matchTokens와 같은 집합 */
        val matchWords: Set<String>,
        /** 새 말(표기 그대로) */
        val newWord: String,
        /** 다시 쓰기 **전** 그 주인의 값에 보이던 키 — [visibleKeys]로 만든다 */
        val visibleBefore: Set<Key>,
        /** 다시 쓰기 뒤에도 그 주인에게 옛 말이 남는가(가리지 못한 이력 등) */
        val oldWordRemains: Boolean,
        /** 둘 다 보일 때 옮겨 오는 짝이 이기는가 — 이름 바꾸기·병합은 false(대상 말의 짝), 칸 바꿈은 true */
        val bothVisibleMoverWins: Boolean
    )

    class Plan<R : ColorOverrideRow>(
        /** 지울 짝(옮겨 가는 옛 행 + 진 짝) */
        val deletes: List<R>,
        /** 넣을 짝(옮겨 온 새 행) */
        val inserts: List<R>,
        /** 진 짝 — 백업에 담고 수를 알린다 */
        val losers: List<R>
    ) {
        val isEmpty: Boolean get() = deletes.isEmpty() && inserts.isEmpty()
    }

    /** 값 글자에서 보이는 키 — 읽는 곳([ColorResolution])과 같은 칸 규칙(칸 방식이 아니면 칸은 ""). */
    fun visibleKeys(raw: String?, mode: Mode): Set<Key> {
        if (raw.isNullOrBlank()) return emptySet()
        return ColorValue.parseList(raw, mode).mapTo(HashSet()) { token ->
            Key(if (mode == Mode.SLOTS) ColorOverrideKeys.slot(token.slot) else "", ColorOverrideKeys.wordKey(token.raw))
        }
    }

    fun keyOf(row: ColorOverrideRow) = Key(row.slot, row.wordKey)

    /**
     * @param rows 그 주인·그 필드의 짝 전부(쉬는 짝 포함)
     * @param copy 행을 새 키로 바꾼 사본을 만든다(id = 0)
     */
    fun <R : ColorOverrideRow> plan(
        rows: List<R>,
        move: Move,
        copy: (R, slot: String, wordKey: String, word: String) -> R
    ): Plan<R> {
        val newKeyWord = ColorOverrideKeys.wordKey(move.newWord)
        val movers = rows.filter { it.wordKey in move.matchWords && it.wordKey != newKeyWord }
        if (movers.isEmpty()) return Plan(emptyList(), emptyList(), emptyList())
        val moverIds = movers.mapTo(HashSet()) { it.id }
        val waiting = rows.filter { it.id !in moverIds }.associateBy { keyOf(it) }

        val deletes = ArrayList<R>()
        val inserts = ArrayList<R>()
        val losers = ArrayList<R>()

        // 옮겨 가는 옛 행은 옛 말이 남지 않을 때만 지운다(남으면 복사).
        if (!move.oldWordRemains) deletes.addAll(movers)

        for ((target, group) in movers.groupBy { Key(it.slot, newKeyWord) }) {
            // 모여드는 짝 중 대표: 보이던 것이 먼저, 그다음 먼저 온 것.
            val best = group.firstOrNull { keyOf(it) in move.visibleBefore } ?: group.first()
            val bestVisible = keyOf(best) in move.visibleBefore
            // 대표가 못 된 나머지는 진 짝이다 — 복사라면 옛 행이 그대로 남으므로 잃는 것이 없다.
            if (!move.oldWordRemains) losers.addAll(group.filter { it !== best })

            val existing = waiting[target]
            val moverWins = if (existing == null) true else {
                val existingVisible = target in move.visibleBefore
                when {
                    bestVisible && !existingVisible -> true
                    !bestVisible && existingVisible -> false
                    bestVisible && existingVisible -> move.bothVisibleMoverWins
                    else -> true
                }
            }
            if (moverWins) {
                if (existing != null) {
                    deletes.add(existing)
                    losers.add(existing)
                }
                inserts.add(copy(best, target.slot, target.wordKey, move.newWord.trim()))
            } else if (!move.oldWordRemains) {
                losers.add(best)
            }
        }
        return Plan(deletes, inserts, losers)
    }
}
