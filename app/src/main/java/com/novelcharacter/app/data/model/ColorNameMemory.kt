package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * **자동 색 기억** — 색 사전이 어떤 말에 처음 답한 색(설계 `docs/color_name_memory_design_2026-12.md`).
 *
 * 한번 본 색은 유지한다: 사전(기본 묶음·들인 묶음)이 바뀌어도 이미 답한 말에는 이 색으로 답한다.
 * 전역 표다 — 사전은 필드를 가리지 않고 같은 말에 같은 색으로 답하기 때문이다.
 *
 * @property wordKey 말 키 — 사전과 같은 규칙(앞뒤 공백 제거 + 소문자, `ColorNameMemoryBook.key`)
 * @property word 처음 본 말 그대로
 * @property colorCode `#RRGGBB`
 * @property source 처음 답한 묶음 이름(보기용)
 */
@Entity(tableName = "color_name_memory")
data class ColorNameMemory(
    @PrimaryKey val wordKey: String,
    val word: String,
    val colorCode: String,
    val source: String,
    val createdAt: Long
)
