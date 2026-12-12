package com.novelcharacter.app.util

import com.novelcharacter.app.util.FormMerge.Answer
import com.novelcharacter.app.util.FormMerge.Conflict
import com.novelcharacter.app.util.FormMerge.Decision
import com.novelcharacter.app.util.FormMerge.Item
import org.junit.Assert.assertEquals
import org.junit.Test

/** 캐릭터 폼의 항목마다 무엇을 쓰는가 — 연 때의 값 · 보낸 값 · 지금 값의 비교. */
class FormMergeTest {
    private fun item(opened: String, sent: String, now: String, shown: String = opened, nowShown: String = now, placeable: Boolean = true) =
        Item("f:1", "머리색", opened, shown, sent, now, nowShown, placeable)

    private fun decide(item: Item, vararg answers: Answer) = FormMerge.decide(item, answers.toList())

    @Test fun `폼에서 고치지 않은 칸은 다른 곳의 값을 되돌리지 않는다`() {
        assertEquals(Decision.Keep(changedElsewhere = true), decide(item("금발", sent = "금발", now = "흑발")))
        assertEquals(Decision.Keep(changedElsewhere = false), decide(item("금발", sent = "금발", now = "금발")))
    }

    @Test fun `폼에서만 고쳤으면 쓴다`() {
        assertEquals(Decision.Write, decide(item("금발", sent = "은발", now = "금발")))
        assertEquals(Decision.Write, decide(item("금발", sent = "", now = "금발")))
    }

    @Test fun `양쪽이 같은 값으로 고쳤으면 묻지 않는다`() {
        assertEquals(Decision.Keep(changedElsewhere = false), decide(item("금발", sent = "은발", now = "은발")))
        assertEquals(Decision.Keep(changedElsewhere = false), decide(item("금발", sent = "", now = "")))
    }

    @Test fun `서로 다르게 고쳤으면 묻고 고른 대로 한다`() {
        val both = item("금발", sent = "은발", now = "흑발")
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "은발", true)), decide(both))
        assertEquals(Decision.Write, decide(both, Answer("f:1", "흑발", "은발", useSent = true)))
        assertEquals(Decision.Keep(changedElsewhere = true), decide(both, Answer("f:1", "흑발", "은발", useSent = false)))
        // 비운 것도 고친 것이다.
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "", true)), decide(item("금발", sent = "", now = "흑발")))
    }

    @Test fun `묻고 나서 어느 쪽이든 또 바뀌었으면 그 답을 쓰지 않는다`() {
        val answer = Answer("f:1", "흑발", "은발", useSent = true)
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "적발", "은발", true)), decide(item("금발", sent = "은발", now = "적발"), answer))
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "백발", true)), decide(item("금발", sent = "백발", now = "흑발"), answer))
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "은발", true)),
            decide(item("금발", sent = "은발", now = "흑발"), answer.copy(key = "f:2")))
    }

    @Test fun `넣을 칸이 없으면 폼의 값을 골라도 쓰지 않고 알린다`() {
        val gone = item("금발", sent = "은발", now = "금발", placeable = false)
        val ask = Decision.Ask(Conflict("f:1", "머리색", "금발", "은발", false))
        assertEquals(ask, decide(gone))
        assertEquals(ask, decide(gone, Answer("f:1", "금발", "은발", useSent = true)))
        assertEquals(Decision.Keep(changedElsewhere = true), decide(gone, Answer("f:1", "금발", "은발", useSent = false)))
        assertEquals(Decision.Keep(changedElsewhere = false), decide(gone.copy(sent = "금발")))
    }

    @Test fun `입력칸이 원문을 다르게 담아도 고친 것으로 읽지 않는다`() {
        assertEquals(Decision.Keep(changedElsewhere = false),
            decide(item("첫 줄\n둘째 줄", shown = "첫 줄둘째 줄", sent = "첫 줄둘째 줄", now = "첫 줄\n둘째 줄", nowShown = "첫 줄둘째 줄")))
    }

    @Test fun `이미지는 양쪽에서 넣고 뺀 것을 함께 반영한다`() {
        val opened = listOf("a", "b", "c")
        assertEquals(listOf("a", "x"), FormMerge.images(opened, sent = opened, now = listOf("a", "x")))
        assertEquals(listOf("c", "a"), FormMerge.images(opened, sent = listOf("c", "a"), now = opened))
        // 폼은 b를 빼고 f를 넣었고, 다른 곳은 c를 빼고 x를 넣었다.
        assertEquals(listOf("a", "f", "x"), FormMerge.images(opened, sent = listOf("a", "c", "f"), now = listOf("a", "b", "x")))
        // 같은 이미지를 양쪽에서 넣어도 한 장이다.
        assertEquals(listOf("a", "x"), FormMerge.images(listOf("a"), sent = listOf("a", "x"), now = listOf("a", "x")))
    }
}
