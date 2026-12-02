package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.FieldValueEntry
import java.util.Locale

object ColorNames {
    fun resolver(entries: Iterable<FieldValueEntry>, dictionary: ColorDictionary?): (String) -> Int? {
        val labels = owned(entries)
        return { name -> labels[key(name)] ?: dictionary?.named(name)?.entry?.rgb }
    }

    /** Duplicate labels use the same order as the value library, including hidden entries. */
    fun owned(entries: Iterable<FieldValueEntry>): Map<String, Int> {
        val names = LinkedHashMap<String, Int>()
        val sorted = entries.sortedWith(compareByDescending<FieldValueEntry> { it.usageCount }.thenBy { it.value })
        for (entry in sorted) {
            val label = key(entry.displayLabel)
            val rgb = ColorValue.exactRgb(entry.value)
            if (label.isNotEmpty() && rgb != null) names.putIfAbsent(label, rgb)
        }
        return names
    }

    fun key(label: String): String = label.trim().lowercase(Locale.ROOT)
}
