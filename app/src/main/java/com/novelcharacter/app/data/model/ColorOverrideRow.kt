package com.novelcharacter.app.data.model

/**
 * **주인의 색** — 한 주인(캐릭터·작품·사건)의 한 색상 필드, 한 칸의 한 말에 붙인 색
 * (설계 `docs/color_owner_override_design_2026-12.md` 3장, Room v63).
 *
 * 값은 그대로 `금발`이고, 그 주인의 그 `금발` 견본만 이 색으로 읽힌다. 읽는 순서는
 * 주인의 색 → 말의 색([FieldValueEntry.colorCode]) → 사전 → 읽을 수 없음
 * ([com.novelcharacter.app.util.color.ColorResolution]).
 *
 * **왜 표가 셋인가.** 값 표(`character_field_values` · `novel_field_values` · `event_field_values`)와
 * 똑같이 주인 종류마다 나눠 각자 주인 FK CASCADE를 건다. 한 표에 `ownerKind`+`ownerId`로 모으면
 * 주인 FK를 걸 수 없어, 휴지통을 거치지 않는 삭제(엑셀 덮어쓰기의 `deleteAll`)가 고아 짝을 남기고
 * 원래 id로 되살아난 다른 주인에 그 짝이 붙는다. 세 표의 열 모양은 같고 주인 열 이름만 다르다 —
 * 코드는 [ColorOverrideRow] 하나로 다룬다.
 *
 * **값 행 id를 키로 쓰지 않는다** — 저장이 값 행을 지우고 새 id로 다시 넣기 때문이다.
 */
interface ColorOverrideRow {
    val id: Long
    val ownerId: Long
    val fieldDefinitionId: Long
    /** 이름 붙은 칸 방식의 칸 이름. 다른 방식은 `""` (설계 3-3). */
    val slot: String
    /** 말의 키 — [ColorOverrideKeys.wordKey]. 대소문자를 접지 않는다(설계 3-2). */
    val wordKey: String
    /** 사용자가 적은 글자 그대로 — 표시·엑셀용. */
    val word: String
    /** `#RRGGBB` */
    val colorCode: String
    val updatedAt: Long
}

/** 짝의 키 규칙 — 쓰는 곳과 읽는 곳이 같은 함수를 지나야 한다. */
object ColorOverrideKeys {
    /**
     * 말의 키 = 토큰 글자를 **trim만** 한 것(설계 3-2, rev 7). 값 글자를 다시 쓰는
     * `FieldValueLibraryRepository.rewriteTokens`가 `token.raw.trim() in matchTokens`로 대소문자를
     * 가리므로 같은 같음을 쓴다. 접으면 `Gold, gold` 중 하나만 이름을 바꿀 때 다른 쪽이 색을 잃는다.
     */
    fun wordKey(token: String): String = token.trim()

    /** 칸 이름 — 칸 방식이 아니면 `""`. 칸 이름도 글자 그대로(trim) 맞춘다. */
    fun slot(name: String?): String = name?.trim().orEmpty()
}
