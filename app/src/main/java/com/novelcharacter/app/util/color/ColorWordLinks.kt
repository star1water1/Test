package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.DefaultFieldRef
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldValueEntry

/**
 * **말에 짝지은 색이 어디까지 통하는가** (2026.12.05 사용자 확정 — "같은 필드 전체").
 *
 * 세계관마다 있는 `머리색`은 같은 전역 기본 필드에서 나온 필드들이다(config의 `defaultField` 표식 —
 * [DefaultFieldRef]). 그 묶음이 한 벌의 짝을 쓴다: 한 세계관에서 `금발`을 정하면 모든 세계관의
 * `머리색`에서 `금발`이 그 색이다. 기본 필드와 연결되지 않은 필드는 그 필드 하나가 묶음이다.
 *
 * 대상 종류(캐릭터·사건·작품)가 다르면 같은 템플릿 표식이어도 묶지 않는다 — 템플릿의 슬롯이
 * 종류별이다(`DefaultFieldPlanKeys.slot`).
 *
 * 이 파일은 판정만 든다(순수 JVM) — 읽고 쓰는 것은 `FieldValueLibraryRepository`다.
 */
object ColorWordLinks {

    /** [field]와 짝을 함께 쓰는 필드 id들 — [field] 자신을 언제나 포함한다. */
    fun linkedFieldIds(field: FieldDefinition, all: Collection<FieldDefinition>): List<Long> {
        val code = DefaultFieldRef.codeFromConfig(field.config) ?: return listOf(field.id)
        val linked = all.filter {
            it.entityType == field.entityType && DefaultFieldRef.codeFromConfig(it.config) == code
        }.map { it.id }
        return (listOf(field.id) + linked).distinct()
    }

    /** 같은 말인가 — 이름 대조와 같은 규칙(앞뒤 공백·대소문자 무시, [ColorNames.key]). */
    fun sameWord(entry: FieldValueEntry, word: String): Boolean =
        ColorNames.key(entry.value) == ColorNames.key(word) && ColorNames.key(word).isNotEmpty()

    /**
     * 새로 생기는 말 [word]가 물려받을 색 — 묶음 안에서 그 말에 정해 둔 색, 여럿이면 **가장 최근에
     * 정한 것**(엑셀로 세계관마다 다르게 들여온 경우가 있을 수 있다). 없으면 null.
     */
    fun inheritedColor(word: String, group: Collection<Long>, entries: Collection<FieldValueEntry>): String? =
        entries.asSequence()
            .filter { it.fieldDefinitionId in group && sameWord(it, word) && ColorNames.wordColor(it) != null }
            .maxByOrNull { it.updatedAt }
            ?.colorCode
}
