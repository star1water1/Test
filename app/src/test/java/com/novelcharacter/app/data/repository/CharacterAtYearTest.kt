package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.util.TemporalFieldResolver.Alternative
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterAtYearTest {
    private val title = field(1, "title", "칭호")
    private val power = field(2, "power", "힘", "NUMBER")
    private val total = field(3, "total", "합계", "CALCULATED", """{"formula":"field('power') * 2"}""")
    private val age = field(4, "age", "나이", "NUMBER", """{"semanticRole":"age"}""")
    private val alive = field(5, "alive", "생존 여부", "SELECT", """{"semanticRole":"alive","aliveValue":"생존","deadValue":"사망"}""")
    private val fields = listOf(title, power, total, age, alive)
    private val profile = listOf(1L to "왕", 2L to "10", 4L to "30", 5L to "사망")
        .map { (id, value) -> CharacterFieldValue(characterId = 1, fieldDefinitionId = id, value = value) }

    private fun field(id: Long, key: String, name: String, type: String = "TEXT", config: String = "{}") =
        FieldDefinition(id = id, universeId = 1, key = key, name = name, type = type, config = config)

    private fun change(year: Int, key: String, value: String) =
        CharacterStateChange(characterId = 1, year = year, fieldKey = key, newValue = value)

    private fun settled(value: Value) = Result.Determined(value, setOf("r"), emptySet())
    private fun open(vararg values: Value) = Result.OrderUnknown(values.map { Alternative(it, setOf("r")) }, emptySet())

    private fun at(
        year: Int, records: Map<TemporalSubject, Result> = emptyMap(), changes: List<CharacterStateChange> = emptyList(),
        images: List<String> = emptyList()
    ) = CharacterAtYear.resolve(year, 1283, images, fields, profile, changes, records)

    @Test fun `기록이 기존 이력과 기준 프로필보다 앞선다`() {
        val recorded = mapOf(TemporalSubject.of(title) to settled(Value.Text("기사")))
        val then = at(1234, recorded, listOf(change(1200, "title", "견습"), change(1250, "title", "장군")))
        assertEquals("기사", then.state["title"])
        assertEquals("1200년 상태 변화에는 견습", then.notes.fields[1]?.second)
        assertEquals(" *", then.notes.mark(2))
        assertEquals("", then.notes.mark(1))

        // 첫 기록보다 앞선 해에는 기존 이력이, 그것도 없으면 기준 프로필이 답한다.
        val before = mapOf(TemporalSubject.of(title) to settled(Value.NoRecord))
        assertEquals("견습", at(1234, before, listOf(change(1200, "title", "견습"))).state["title"])
        val reference = at(1234, before)
        assertEquals("왕", reference.state["title"])
        assertEquals(" *", reference.notes.mark(1))
    }

    @Test fun `정해지지 않은 값은 고르지 않고 계산에도 전한다`() {
        val then = at(1234, mapOf(TemporalSubject.of(power) to open(Value.Text("3"), Value.Text("4"))))
        assertEquals("", then.state["power"])
        assertTrue(then.notes.fields.getValue(2).second, "3 / 4" in then.notes.fields.getValue(2).second)
        assertEquals("", then.state["total"])
        assertEquals("계산에 쓰는 값이 1234년에 정해지지 않음 (힘)", then.notes.fields[3]?.second)

        val known = at(1234, mapOf(TemporalSubject.of(power) to settled(Value.Text("3"))))
        assertEquals("6", known.state["total"])
        assertEquals("", known.notes.mark(3))
        // 기준 프로필의 값으로 계산한 결과도 참고다.
        assertEquals(" *", at(1234).notes.mark(3))

        val unknown = at(1234, mapOf(TemporalSubject.of(title) to settled(Value.Unknown)))
        assertEquals("" to "1234년 값은 미상으로 기록됨", unknown.state["title"] to unknown.notes.fields[1]?.second)
        val cleared = at(1234, mapOf(TemporalSubject.of(title) to settled(Value.Clear)))
        assertEquals("", cleared.state["title"])
        assertTrue(cleared.notes.fields.isEmpty())
    }

    @Test fun `나이와 생존은 그해의 것이고 기준연도의 프로필은 참고가 아니다`() {
        val life = listOf(change(1200, CharacterStateChange.KEY_BIRTH, "1200"), change(1260, CharacterStateChange.KEY_DEATH, "1260"))
        val then = at(1234, changes = life)
        assertEquals("34" to "생존", then.state["age"] to then.state["alive"])
        assertEquals("", then.notes.mark(4) + then.notes.mark(5))
        assertEquals("사망", at(1270, changes = life).state["alive"])
        assertEquals("" to "", at(1100, changes = life).let { it.state["age"] to it.state["alive"] })

        val standard = at(1283, changes = life)
        assertEquals("30", standard.state["age"])
        assertNull(standard.notes.references)
        assertNull(standard.notes.image)
    }

    @Test fun `이름과 이미지는 기록으로 정해질 때만 바꾼다`() {
        val recorded = at(1234, mapOf(
            TemporalSubject.NAME to settled(Value.Text(TemporalName("플레임").encode())),
            TemporalSubject.IMAGE to settled(Value.Text("/a/young.png"))), images = listOf("/a/now.png", "/a/young.png"))
        assertEquals("플레임" to "/a/young.png", recorded.name?.name to recorded.image)
        assertFalse(checkNotNull(recorded.notes.references).name)

        val undecided = at(1234, mapOf(
            TemporalSubject.NAME to open(Value.Text(TemporalName("플레임").encode()), Value.NoRecord),
            TemporalSubject.IMAGE to settled(Value.Text("/a/gone.png"))), images = listOf("/a/now.png"))
        assertNull(undecided.name)
        assertTrue(undecided.notes.name.orEmpty(), "플레임 / 기록 전" in undecided.notes.name.orEmpty())
        assertTrue(undecided.imageIsUndecided && undecided.image == null)

        val reference = at(1234)
        assertEquals("기준 이미지", reference.notes.image)
        assertFalse(reference.imageIsUndecided)
        assertTrue(checkNotNull(reference.notes.references).name)

        // 작품에 달력이 없어 기록을 읽지 못했으면 문서에도 남긴다.
        assertEquals("1234년까지의 기록", reference.notes.scope)
        val unread = CharacterAtYear.resolve(1234, 1283, emptyList(), fields, profile, emptyList(), emptyMap(), unreadRecords = true)
        assertEquals("1234년까지의 상태 변화(달력이 없어 시점 기록은 빠짐)", unread.notes.scope)
    }
}
