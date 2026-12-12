package com.novelcharacter.app.pcbridge

import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.pcbridge.BridgeMerge.Answer
import com.novelcharacter.app.pcbridge.BridgeMerge.Conflict
import com.novelcharacter.app.pcbridge.BridgeMerge.Decision
import com.novelcharacter.app.pcbridge.BridgeMerge.Item
import org.junit.Assert.assertEquals
import org.junit.Test

/** PC 폼의 항목마다 무엇을 쓰는가 — 연 때의 값 · 보낸 값 · 지금 값의 비교. */
class BridgeMergeTest {
    private fun item(opened: String, sent: String, now: String, shown: String = opened, nowShown: String = now, placeable: Boolean = true) =
        Item("f:1", "머리색", opened, shown, sent, now, nowShown, placeable)

    private fun decide(item: Item, vararg answers: Answer) = BridgeMerge.decide(item, answers.toList())

    @Test fun `PC에서 고치지 않은 칸은 휴대폰의 값을 되돌리지 않는다`() {
        assertEquals(Decision.Keep(phoneChanged = true), decide(item("금발", sent = "금발", now = "흑발")))
        assertEquals(Decision.Keep(phoneChanged = false), decide(item("금발", sent = "금발", now = "금발")))
    }

    @Test fun `PC에서만 고쳤으면 쓴다`() {
        assertEquals(Decision.Write, decide(item("금발", sent = "은발", now = "금발")))
        assertEquals(Decision.Write, decide(item("금발", sent = "", now = "금발")))
    }

    @Test fun `양쪽이 같은 값으로 고쳤으면 묻지 않는다`() {
        assertEquals(Decision.Keep(phoneChanged = false), decide(item("금발", sent = "은발", now = "은발")))
        assertEquals(Decision.Keep(phoneChanged = false), decide(item("금발", sent = "", now = "")))
    }

    @Test fun `서로 다르게 고쳤으면 묻고 고른 대로 한다`() {
        val both = item("금발", sent = "은발", now = "흑발")
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "은발", true)), decide(both))
        assertEquals(Decision.Write, decide(both, Answer("f:1", "흑발", "은발", usePc = true)))
        assertEquals(Decision.Keep(phoneChanged = true), decide(both, Answer("f:1", "흑발", "은발", usePc = false)))
        // 비운 것도 고친 것이다.
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "", true)), decide(item("금발", sent = "", now = "흑발")))
    }

    @Test fun `묻고 나서 어느 쪽이든 또 바뀌었으면 그 답을 쓰지 않는다`() {
        val answer = Answer("f:1", "흑발", "은발", usePc = true)
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "적발", "은발", true)), decide(item("금발", sent = "은발", now = "적발"), answer))
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "백발", true)), decide(item("금발", sent = "백발", now = "흑발"), answer))
        assertEquals(Decision.Ask(Conflict("f:1", "머리색", "흑발", "은발", true)),
            decide(item("금발", sent = "은발", now = "흑발"), answer.copy(key = "f:2")))
    }

    @Test fun `넣을 칸이 없으면 PC의 값을 골라도 쓰지 않고 알린다`() {
        val gone = item("금발", sent = "은발", now = "금발", placeable = false)
        val ask = Decision.Ask(Conflict("f:1", "머리색", "금발", "은발", false))
        assertEquals(ask, decide(gone))
        assertEquals(ask, decide(gone, Answer("f:1", "금발", "은발", usePc = true)))
        assertEquals(Decision.Keep(phoneChanged = true), decide(gone, Answer("f:1", "금발", "은발", usePc = false)))
        assertEquals(Decision.Keep(phoneChanged = false), decide(gone.copy(sent = "금발")))
    }

    @Test fun `입력칸이 원문을 다르게 담아도 고친 것으로 읽지 않는다`() {
        assertEquals(Decision.Keep(phoneChanged = false),
            decide(item("첫 줄\n둘째 줄", shown = "첫 줄둘째 줄", sent = "첫 줄둘째 줄", now = "첫 줄\n둘째 줄", nowShown = "첫 줄둘째 줄")))
    }

    private fun field(type: String, config: String = "{}") =
        FieldDefinition(id = 1, universeId = 1, key = "k", name = "n", type = type, config = config)

    @Test fun `고치지 않고 돌아온 모양은 브라우저의 칸을 따른다`() {
        assertEquals("ab", BridgeForm.echo(field("TEXT"), "a\r\nb"))
        assertEquals("twenty", BridgeForm.echo(field("NUMBER"), "twenty"))
        val choice = field("SELECT", """{"options":["금발","흑발"]}""")
        assertEquals("흑발", BridgeForm.echo(choice, "흑발"))
        assertEquals("", BridgeForm.echo(choice, "목록에 없는 값"))
        assertEquals("", BridgeForm.echo(field("CALCULATED"), "3"))
    }
}
