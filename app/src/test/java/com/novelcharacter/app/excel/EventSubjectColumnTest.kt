package com.novelcharacter.app.excel

import com.novelcharacter.app.data.model.TimelineEvent
import com.novelcharacter.app.excel.EventSubjectColumn.Person
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EventSubjectColumnTest {
    private fun roundTrip(vararg people: Person) =
        EventSubjectColumn.parse(EventSubjectColumn.write(TimelineEvent.TYPE_BIRTH, people.toList()), people.toList())

    @Test fun `쓴 대로 다시 읽힌다`() {
        val sets = listOf(
            listOf(Person("가", "a", true), Person("나", "b", false), Person("다", "c", null)),
            listOf(Person("가", "a", true), Person("가", "b", false), Person("가", "c", null)),
            listOf(Person("스미스, 존", "a", true), Person("없음", "b", true), Person("라(미확인)", "c", true)),
            listOf(Person("없음", "a", false), Person("나", "b", false)),
            listOf(Person("가", "a", false), Person("나", "b", false))
        )
        for (people in sets) {
            val read = requireNotNull(roundTrip(*people.toTypedArray()))
            assertEquals(people.map { it.isSubject }, read.subjects)
            assertEquals(emptyList<String>(), read.unresolved)
        }
    }

    @Test fun `일반 사건은 비우고 빈칸은 말하지 않은 것이다`() {
        assertEquals("", EventSubjectColumn.write(TimelineEvent.TYPE_NONE, listOf(Person("가", "a"))))
        assertNull(EventSubjectColumn.parse("  ", listOf(Person("가", "a"))))
    }

    @Test fun `동명이인을 이름으로 적으면 정하지 않고 돌려준다`() {
        val read = requireNotNull(EventSubjectColumn.parse("가, 마", listOf(Person("가", "a"), Person("가", "b"))))
        assertEquals(listOf("가", "마"), read.unresolved)
        assertEquals(listOf<Boolean?>(false, false), read.subjects)
    }
}
