package com.novelcharacter.app.excel

import com.novelcharacter.app.util.LifeEventDates

/**
 * '사건 연표' 시트의 당사자 열 — 관련 캐릭터 중 누가 태어났는지·사망했는지를 적는다.
 *
 * 이름으로 적되 같은 행에 동명이인이 있으면 코드로 적는다. 아직 정하지 않은 인물은 이름 뒤에
 * [UNDECIDED]를 붙이고, 아무도 당사자가 아니면 [NONE]이다. 빈칸은 '파일이 말하지 않음'이다.
 */
internal object EventSubjectColumn {
    const val HEADER = "태어난·사망한 인물"
    const val UNDECIDED = "(미확인)"
    const val NONE = "없음"

    data class Person(val name: String, val code: String?, val isSubject: Boolean? = null)

    data class Parsed(
        /** 입력한 사람들과 같은 차례의 당사자 여부. 칸에 없는 사람은 false다. */
        val subjects: List<Boolean?>,
        val unresolved: List<String>
    )

    fun write(eventType: String, people: List<Person>): String {
        if (LifeEventDates.stateKeyOf(eventType) == null || people.isEmpty()) return ""
        val shown = people.filter { it.isSubject != false }
        if (shown.isEmpty()) return NONE
        return joinCsv(shown) { person ->
            val plain = people.count { it.name == person.name } == 1 && person.name != NONE && !person.name.endsWith(UNDECIDED)
            val token = if (plain) person.name else person.code?.takeIf { it.isNotBlank() } ?: person.name
            if (person.isSubject == null) token + UNDECIDED else token
        }
    }

    /** 빈칸이면 null. 같은 이름이 여럿이라 정할 수 없거나 관련 캐릭터에 없는 말은 [Parsed.unresolved]로 돌려준다. */
    fun parse(cell: String, people: List<Person>): Parsed? {
        if (cell.isBlank()) return null
        val subjects = MutableList<Boolean?>(people.size) { false }
        val unresolved = ArrayList<String>()
        // 그런 이름의 인물은 [write]가 코드로 적으므로 이 말은 언제나 같은 뜻이다.
        if (cell.trim() == NONE) return Parsed(subjects, unresolved)
        for (token in splitCsv(cell)) {
            val exact = find(token, people)
            val undecided = exact == null && token.endsWith(UNDECIDED)
            val index = exact ?: if (undecided) find(token.removeSuffix(UNDECIDED).trim(), people) else null
            if (index == null) unresolved.add(token) else subjects[index] = if (undecided) null else true
        }
        return Parsed(subjects, unresolved)
    }

    private fun find(token: String, people: List<Person>): Int? =
        people.indexOfFirst { !it.code.isNullOrBlank() && it.code == token }.takeIf { it >= 0 }
            ?: people.indices.filter { people[it].name == token }.singleOrNull()
}
