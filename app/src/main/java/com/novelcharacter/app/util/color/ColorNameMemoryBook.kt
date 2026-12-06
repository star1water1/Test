package com.novelcharacter.app.util.color

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * **자동 색 기억의 메모리 사본** — 색 사전이 말에 처음 답한 색(설계 `docs/color_name_memory_design_2026-12.md`).
 *
 * [ColorDictionary.named]가 이것을 먼저 본다. 사전이 처음 답한 말은 [remember]로 들어오고, 그 순간
 * [onRemember]가 불려 저장소가 DB에 넣는다. 이미 있는 말은 바꾸지 않는다 — 한번 본 색 유지.
 * 사용자가 고른 바꾸기(다시 맞추기·가져오기)만 [override]·[replaceAll]로 덮는다.
 *
 * 여러 스레드(화면·통계·가져오기)가 같은 사본을 읽고 쓴다 — 맵은 동시 접근에 안전하다.
 */
class ColorNameMemoryBook(
    initial: Iterable<Remembered> = emptyList(),
    private val onRemember: (Remembered) -> Unit = {}
) {
    data class Remembered(val word: String, val rgb: Int, val source: String, val createdAt: Long) {
        val key: String get() = key(word)
    }

    private val map = ConcurrentHashMap<String, Remembered>()

    init {
        for (row in initial) if (row.key.isNotEmpty()) map[row.key] = row
    }

    fun get(name: String): Remembered? = map[key(name)]

    /** 처음 본 말이면 기억하고 [onRemember]를 부른다. 이미 있으면 있던 것을 돌려준다. */
    fun remember(word: String, rgb: Int, source: String, now: Long = System.currentTimeMillis()): Remembered? {
        val k = key(word)
        if (k.isEmpty()) return null
        val fresh = Remembered(word.trim(), rgb, source, now)
        val before = map.putIfAbsent(k, fresh)
        if (before == null) onRemember(fresh)
        return before ?: fresh
    }

    /** 사용자가 고른 바꾸기 — 같은 말이면 덮는다. DB 쓰기는 호출부가 한다. */
    fun override(rows: Iterable<Remembered>) {
        for (row in rows) if (row.key.isNotEmpty()) map[row.key] = row
    }

    /** DB와 다시 맞춘다(가져오기·초기화 뒤) — 사본 전체를 [rows]로 바꾼다. */
    fun replaceAll(rows: Iterable<Remembered>) {
        val next = rows.filter { it.key.isNotEmpty() }.associateBy { it.key }
        map.keys.retainAll(next.keys)
        map.putAll(next)
    }

    fun snapshot(): List<Remembered> = map.values.toList()

    val size: Int get() = map.size

    companion object {
        /**
         * 사용자가 엑셀 '자동 색' 시트에서 고치거나 새로 적은 색의 출처 — 사전이 붙인 색이 아니라는 표시다.
         * 다시 맞추기는 이 말을 건드리지 않는다(사용자가 정한 색을 사전 색으로 되돌리지 않게).
         */
        const val USER_SOURCE = "직접 정함"

        /** 말 키 — [ColorDictionary]의 이름 키와 같은 규칙이어야 한다(앞뒤 공백 제거 + 소문자). */
        fun key(name: String): String = name.trim().lowercase(Locale.ROOT)
    }
}
