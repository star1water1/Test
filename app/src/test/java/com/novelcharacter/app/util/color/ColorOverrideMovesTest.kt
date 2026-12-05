package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.util.color.ColorOverrideMoves.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 설계 4-2·4-3 — 값 글자가 바뀔 때 짝을 옮기는 규칙. */
class ColorOverrideMovesTest {

    private var nextId = 1L
    private fun pair(word: String, color: String, slot: String = "") = CharacterColorOverride(
        id = nextId++, characterId = 1, fieldDefinitionId = 30, slot = slot,
        wordKey = word, word = word, colorCode = color
    )

    private fun plan(
        rows: List<CharacterColorOverride>,
        match: Set<String>,
        newWord: String,
        visible: Set<Key>,
        remains: Boolean = false,
        moverWins: Boolean = false
    ) = ColorOverrideMoves.plan(
        rows,
        ColorOverrideMoves.Move.word(match, newWord, visible, remains).let {
            if (!moverWins) it else ColorOverrideMoves.Move(it.retarget, it.visibleBefore, it.oldWordRemains, true)
        }
    ) { r, k -> r.copy(id = 0, slot = k.slot, wordKey = k.wordKey, word = newWord) }

    /** 계획을 적용한 뒤 남는 (칸, 말) → 색 */
    private fun after(rows: List<CharacterColorOverride>, p: ColorOverrideMoves.Plan<CharacterColorOverride>): Map<Key, String> {
        val gone = p.deletes.mapTo(HashSet()) { it.id }
        return (rows.filter { it.id !in gone } + p.inserts).associate { Key(it.slot, it.wordKey) to it.colorCode }
    }

    @Test fun renameMovesThePairToTheNewWord() {
        val rows = listOf(pair("gold", "#F4E3A1"))
        val p = plan(rows, setOf("gold"), "blond", setOf(Key("", "gold")))
        assertEquals(mapOf(Key("", "blond") to "#F4E3A1"), after(rows, p))
        assertTrue(p.losers.isEmpty())
    }

    @Test fun visibleMoverBeatsRestingPairOnTheNewKey() {
        // 금발=노랑(쓰임) + 쉬는 밝은금발=파랑, 금발→밝은금발: 노랑이 남고 파랑은 진 짝.
        val resting = pair("light", "#0000FF")
        val rows = listOf(pair("gold", "#FFFF00"), resting)
        val p = plan(rows, setOf("gold"), "light", setOf(Key("", "gold")))
        assertEquals(mapOf(Key("", "light") to "#FFFF00"), after(rows, p))
        assertEquals(listOf(resting), p.losers)
    }

    @Test fun visibleWaitingPairBeatsRestingMover() {
        val resting = pair("gold", "#FFFF00")
        val rows = listOf(resting, pair("light", "#0000FF"))
        val p = plan(rows, setOf("gold"), "light", setOf(Key("", "light")))
        assertEquals(mapOf(Key("", "light") to "#0000FF"), after(rows, p))
        assertEquals(listOf(resting), p.losers)
    }

    @Test fun bothVisibleInMergeKeepsTheTargetWordsPair() {
        val mover = pair("goldish", "#FFFF00")
        val rows = listOf(mover, pair("gold", "#0000FF"))
        val both = setOf(Key("", "goldish"), Key("", "gold"))
        val p = plan(rows, setOf("goldish"), "gold", both)
        assertEquals(mapOf(Key("", "gold") to "#0000FF"), after(rows, p))
        assertEquals(listOf(mover), p.losers)
        // 칸 바꿈 규칙(옮겨 오는 짝이 이김)이면 반대.
        val q = plan(rows, setOf("goldish"), "gold", both, moverWins = true)
        assertEquals(mapOf(Key("", "gold") to "#FFFF00"), after(rows, q))
    }

    @Test fun bothRestingMoverWins() {
        val waiting = pair("light", "#0000FF")
        val rows = listOf(pair("gold", "#FFFF00"), waiting)
        val p = plan(rows, setOf("gold"), "light", emptySet())
        assertEquals(mapOf(Key("", "light") to "#FFFF00"), after(rows, p))
        assertEquals(listOf(waiting), p.losers)
    }

    @Test fun oldWordRemainingCopiesInsteadOfMoving() {
        val rows = listOf(pair("gold", "#F4E3A1"))
        val p = plan(rows, setOf("gold"), "blond", setOf(Key("", "gold")), remains = true)
        assertEquals(
            mapOf(Key("", "gold") to "#F4E3A1", Key("", "blond") to "#F4E3A1"),
            after(rows, p)
        )
        assertTrue(p.losers.isEmpty())
    }

    @Test fun caseIsNotFolded() {
        // Gold만 금발로 바꾸면 gold의 짝은 그대로다(3-2, rev 7).
        val rows = listOf(pair("Gold", "#111111"), pair("gold", "#222222"))
        val p = plan(rows, setOf("Gold"), "blond", setOf(Key("", "Gold"), Key("", "gold")))
        assertEquals(
            mapOf(Key("", "gold") to "#222222", Key("", "blond") to "#111111"),
            after(rows, p)
        )
    }

    @Test fun eachSlotMovesOnItsOwn() {
        val rows = listOf(pair("gold", "#111111", slot = "hair"), pair("gold", "#222222", slot = "eye"))
        val visible = ColorOverrideMoves.visibleKeys("hair: gold, eye: gold", Mode.SLOTS)
        val p = plan(rows, setOf("gold"), "blond", visible)
        assertEquals(
            mapOf(Key("hair", "blond") to "#111111", Key("eye", "blond") to "#222222"),
            after(rows, p)
        )
    }

    @Test fun mergingTwoSourcesKeepsTheVisibleOne() {
        val restingSource = pair("yellowish", "#333333")
        val rows = listOf(restingSource, pair("goldish", "#111111"))
        val p = plan(rows, setOf("yellowish", "goldish"), "gold", setOf(Key("", "goldish")))
        assertEquals(mapOf(Key("", "gold") to "#111111"), after(rows, p))
        assertEquals(listOf(restingSource), p.losers)
    }

    @Test fun nothingToMoveIsEmpty() {
        val rows = listOf(pair("silver", "#C0C0C0"))
        assertTrue(plan(rows, setOf("gold"), "blond", emptySet()).isEmpty)
    }

    // ── 칸 바꿈(4-1) ──

    private fun slotPlan(rows: List<CharacterColorOverride>, renamed: Map<String, String>, visible: Set<Key>, remains: Boolean = false) =
        ColorOverrideMoves.plan(rows, ColorOverrideMoves.Move.slot(renamed, visible, remains)) { r, k ->
            r.copy(id = 0, slot = k.slot, wordKey = k.wordKey)
        }

    @Test fun slotRenameMovesPairsAndVisibleMoverBeatsRestingPair() {
        // 머리/금발=빨강(쓰임), 머리색/금발=파랑(쉼). 머리→머리색: 빨강이 남고 파랑은 진 짝.
        val resting = pair("gold", "#0000FF", slot = "haircolor")
        val rows = listOf(pair("gold", "#FF0000", slot = "hair"), resting, pair("gold", "#00FF00", slot = "eye"))
        val p = slotPlan(rows, mapOf("hair" to "haircolor"), setOf(Key("hair", "gold"), Key("eye", "gold")))
        assertEquals(
            mapOf(Key("haircolor", "gold") to "#FF0000", Key("eye", "gold") to "#00FF00"),
            after(rows, p)
        )
        assertEquals(listOf(resting), p.losers)
    }

    @Test fun slotRenameBothVisibleMoverWins() {
        val rows = listOf(pair("gold", "#FF0000", slot = "hair"), pair("gold", "#0000FF", slot = "head"))
        val p = slotPlan(rows, mapOf("hair" to "head"), setOf(Key("hair", "gold"), Key("head", "gold")))
        assertEquals(mapOf(Key("head", "gold") to "#FF0000"), after(rows, p))
    }

    @Test fun slotRenameCopiesWhenTheOldSlotRemains() {
        val rows = listOf(pair("gold", "#FF0000", slot = "hair"))
        val p = slotPlan(rows, mapOf("hair" to "head"), setOf(Key("hair", "gold")), remains = true)
        assertEquals(
            mapOf(Key("hair", "gold") to "#FF0000", Key("head", "gold") to "#FF0000"),
            after(rows, p)
        )
    }
}
