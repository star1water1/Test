package com.novelcharacter.app.data.model

/**
 * 사건을 지우며 함께 거둔 한 인물의 출생·사망 정보 — 바뀐 자리마다 앞뒤 모습을 담는다.
 *
 * 복원은 지금 값이 [ValueEdit.after]와 같은 자리만 되돌린다. 그 사이 사용자가 고친 값은 덮지 않는다.
 * 휴지통 payload이므로 목록은 nullable로 읽는다(R-2).
 */
data class LifeInfoEdit(
    val characterId: Long,
    val values: List<ValueEdit>? = null,
    val changes: List<ChangeEdit>? = null
) {
    data class ValueEdit(val fieldDefinitionId: Long, val before: String? = null, val after: String? = null)
    data class ChangeEdit(val fieldKey: String, val before: CharacterStateChange? = null, val after: CharacterStateChange? = null)

    data class State(val values: Map<Long, String>, val changes: Map<String, CharacterStateChange>)

    companion object {
        fun between(characterId: Long, before: State, after: State): LifeInfoEdit? {
            val values = (before.values.keys + after.values.keys).filter { before.values[it] != after.values[it] }
                .map { ValueEdit(it, before.values[it], after.values[it]) }
            val changes = (before.changes.keys + after.changes.keys).filter { !sameContent(before.changes[it], after.changes[it]) }
                .map { ChangeEdit(it, before.changes[it], after.changes[it]) }
            return LifeInfoEdit(characterId, values, changes).takeIf { values.isNotEmpty() || changes.isNotEmpty() }
        }

        fun sameContent(a: CharacterStateChange?, b: CharacterStateChange?): Boolean =
            if (a == null || b == null) a == b
            else a.year == b.year && a.month == b.month && a.day == b.day && a.newValue == b.newValue && a.description == b.description
    }
}
