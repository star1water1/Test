package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.ColorOverrideKeys
import com.novelcharacter.app.data.model.ColorOverrideRow
import com.novelcharacter.app.util.stringOr

/**
 * 편집 폼이 들고 있는 **저장 전 짝** — (필드, 칸, 말 키)마다 세 상태 중 하나
 * (설계 docs/color_owner_override_design_2026-12.md 6-1-1, rev 10).
 *
 * | 상태 | 이 표에 | 보이는 색 | 저장 때 |
 * |---|---|---|---|
 * | 그대로 | 없음 | 저장된 짝(관측으로 바뀌면 따라간다) | 아무것도 안 함 |
 * | 새 색 | `color = #RRGGBB` | 저장 전 색 | 넣기·바꾸기 |
 * | 되돌림 | `color = null` | 저장된 짝을 무시 — 공통 기본색 → 사전 → 없음 | 지우기 |
 *
 * '되돌림'은 **지움 표시**다 — 표에서 빼면 '그대로'가 되어 저장된 짝이 다시 보인다.
 * 회전·편집 초안이 [encode]/[decode]로 세 상태를 그대로 왕복한다.
 */
class OwnerColorEdits {
    data class Key(val fieldId: Long, val slot: String, val wordKey: String)

    /** [color]가 null이면 '되돌림'. [word]는 적은 글자 그대로(표시·저장용). */
    data class Edit(val key: Key, val word: String, val color: String?)

    private val edits = LinkedHashMap<Key, Edit>()

    val isEmpty: Boolean get() = edits.isEmpty()

    fun all(): List<Edit> = edits.values.toList()

    fun forField(fieldId: Long): List<Edit> = edits.values.filter { it.key.fieldId == fieldId }

    /** 새 색 — [color]는 색 코드여야 한다(아니면 무시). */
    fun set(fieldId: Long, slot: String?, word: String, color: String) {
        val rgb = ColorValue.exactRgb(color) ?: return
        val key = keyOf(fieldId, slot, word) ?: return
        edits[key] = Edit(key, word.trim(), ColorValue.format(rgb))
    }

    /** 되돌림(기본 색으로) — 저장하면 그 짝을 지운다. */
    fun revert(fieldId: Long, slot: String?, word: String) {
        val key = keyOf(fieldId, slot, word) ?: return
        edits[key] = Edit(key, word.trim(), null)
    }

    /** '그대로'로 — 이 키의 저장 전 편집을 버린다. */
    fun clear(fieldId: Long, slot: String?, word: String) {
        keyOf(fieldId, slot, word)?.let(edits::remove)
    }

    /** 한 필드의 편집을 통째로 바꾼다 — 배색 되돌리기가 전 상태로 돌아갈 때 쓴다(6-5). */
    fun replaceField(fieldId: Long, next: List<Edit>) {
        edits.keys.removeAll { it.fieldId == fieldId }
        for (edit in next) if (edit.key.fieldId == fieldId) edits[edit.key] = edit
    }

    fun clearAll() = edits.clear()

    /**
     * 화면이 쓰는 짝 — 저장된 짝에 저장 전 편집을 덮는다. '되돌림'인 키는 빠지고, '새 색'은 들어가거나 바뀐다.
     * [stored]는 그 주인의 **그 필드** 짝만 넘길 것.
     */
    fun effective(fieldId: Long, stored: List<ColorOverrideRow>): List<ColorOverrideRow> {
        val mine = forField(fieldId)
        if (mine.isEmpty()) return stored
        val touched = mine.mapTo(HashSet()) { it.key.slot to it.key.wordKey }
        val kept = stored.filter { (it.slot to it.wordKey) !in touched }
        val added = mine.mapNotNull { edit ->
            val color = edit.color ?: return@mapNotNull null
            CharacterColorOverride(
                characterId = 0, fieldDefinitionId = fieldId, slot = edit.key.slot,
                wordKey = edit.key.wordKey, word = edit.word, colorCode = color
            )
        }
        return kept + added
    }

    fun encode(): String? {
        if (edits.isEmpty()) return null
        return org.json.JSONArray().apply {
            for (edit in edits.values) put(
                org.json.JSONObject()
                    .put("field", edit.key.fieldId).put("slot", edit.key.slot)
                    .put("key", edit.key.wordKey).put("word", edit.word)
                    .put("color", edit.color ?: org.json.JSONObject.NULL)
            )
        }.toString()
    }

    companion object {
        /** 칸 방식이 아니면 칸은 늘 `""`다 — 쓰는 곳과 읽는 곳이 같은 규칙을 지난다(설계 3-3). */
        fun slotKey(mode: com.novelcharacter.app.data.model.ColorFieldConfig.Mode, slot: String?): String =
            if (mode == com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS) ColorOverrideKeys.slot(slot) else ""

        private fun keyOf(fieldId: Long, slot: String?, word: String): Key? {
            val wordKey = ColorOverrideKeys.wordKey(word)
            // 짝은 글자로 적은 말에만 붙는다(설계 1장).
            if (wordKey.isEmpty() || ColorValue.exactRgb(wordKey) != null) return null
            return Key(fieldId, ColorOverrideKeys.slot(slot), wordKey)
        }

        /** 깨진 초안은 버린다(빈 편집) — 폼의 다른 값을 막지 않는다. */
        fun decode(encoded: String?): OwnerColorEdits = OwnerColorEdits().apply {
            if (encoded.isNullOrBlank()) return@apply
            runCatching {
                val array = org.json.JSONArray(encoded)
                for (i in 0 until array.length()) {
                    val o = array.getJSONObject(i)
                    val fieldId = o.getLong("field")
                    val slot = o.stringOr("slot")
                    val word = o.stringOr("word").ifBlank { o.getString("key") }
                    if (o.isNull("color")) revert(fieldId, slot, word) else set(fieldId, slot, word, o.getString("color"))
                }
            }.onFailure { clearAll() }
        }
    }
}
