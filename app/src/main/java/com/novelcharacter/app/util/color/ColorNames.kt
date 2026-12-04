package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.FieldValueEntry
import java.util.Locale

object ColorNames {
    fun resolver(entries: Iterable<FieldValueEntry>, dictionary: ColorDictionary?): (String) -> Int? {
        val labels = owned(entries)
        return { name -> labels[key(name)] ?: dictionary?.named(name)?.entry?.rgb }
    }

    /**
     * 사용자가 정한 이름 → 색. 사전보다 먼저 묻는다([resolver]).
     *
     * 두 갈래가 있다.
     * 1. **말에 짝지은 색** ([FieldValueEntry.colorCode], 2026.12.05) — `금발`처럼 글자로 적은 값에
     *    사용자가 색을 정해 둔 것. 그 값·표시명·별칭이 모두 그 색으로 읽힌다(별칭은 같은 말의 다른
     *    표기다). **먼저 든다** — 그 글자 자체에 대한 사용자의 결정이기 때문이다.
     * 2. **색 코드에 붙인 이름** — 값이 `#B8322A`인 엔트리의 표시명.
     *
     * 같은 이름이 둘 이상이면 값 라이브러리와 같은 순서(사용 수 → 값)로 앞엣것이 이긴다(숨긴 엔트리 포함).
     */
    fun owned(entries: Iterable<FieldValueEntry>): Map<String, Int> {
        val names = LinkedHashMap<String, Int>()
        val sorted = entries.sortedWith(compareByDescending<FieldValueEntry> { it.usageCount }.thenBy { it.value })
        for (entry in sorted) {
            val rgb = wordColor(entry) ?: continue
            for (word in listOf(entry.value, entry.displayLabel) + entry.aliases()) {
                val k = key(word)
                if (k.isNotEmpty()) names.putIfAbsent(k, rgb)
            }
        }
        for (entry in sorted) {
            val label = key(entry.displayLabel)
            val rgb = ColorValue.exactRgb(entry.value)
            if (label.isNotEmpty() && rgb != null) names.putIfAbsent(label, rgb)
        }
        return names
    }

    /**
     * 엔트리에 짝지은 색 — 값이 색 코드인 엔트리는 그 값이 곧 색이라 이 칸을 보지 않는다.
     * 읽을 수 없는 코드(외부 편집으로 들어온 오타)는 짝이 없는 것으로 본다 — 값은 글자로 남는다.
     */
    fun wordColor(entry: FieldValueEntry): Int? {
        val code = entry.colorCode?.takeIf { it.isNotBlank() } ?: return null
        if (ColorValue.exactRgb(entry.value) != null) return null
        return ColorValue.exactRgb(code)
    }

    fun key(label: String): String = label.trim().lowercase(Locale.ROOT)
}
