package com.novelcharacter.app.util.color

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest

/** Header/row interpretation is shared by Android imports and bundled-asset generation. */
object ColorPackImporter {
    // 열 이름 — 엑셀 '색 사전' 시트(내보내기)도 이 이름을 그대로 쓴다: 그 시트를 '사전 가져오기'로도 읽을 수 있게.
    const val KOREAN = "한국어 이름"
    const val ORIGINAL = "원어 이름"
    const val HEX = "HEX"
    const val CATEGORY = "분류"
    const val MEANING = "명칭의 뜻"
    const val ASSOCIATION = "창작 연상"
    const val HEX_BASIS = "HEX 기준"
    const val SOURCE = "명칭·HEX 참고"

    class Table private constructor(private val columns: Map<String, Int>) {
        private val entriesByCategory = LinkedHashMap<String, MutableList<ColorEntry>>()
        var invalidRows: Int = 0
            private set

        fun add(row: Map<Int, String>) {
            if (row.isEmpty()) return
            fun value(name: String): String = row[columns[name]].orEmpty().trim()
            val category = value(CATEGORY)
            val rgb = ColorValue.exactRgb(value(HEX))
            val koreanName = value(KOREAN)
            val originalName = value(ORIGINAL)
            if (category.isEmpty() || rgb == null || (koreanName.isEmpty() && originalName.isEmpty())) {
                invalidRows++
                return
            }
            val entry = ColorEntry(
                rgb, koreanName, originalName, value(MEANING), value(ASSOCIATION),
                value(HEX_BASIS), value(SOURCE).ifBlank { value("참고 출처") }
            )
            entriesByCategory.getOrPut(category) { ArrayList() }.add(entry)
        }

        fun packs(select: (String) -> String? = { importedId(it) }): List<ColorPack> =
            entriesByCategory.mapNotNull { (name, entries) ->
                val id = select(name) ?: return@mapNotNull null
                val attribution = entries.asSequence().map { it.source }.filter { it.isNotBlank() }
                    .distinct().joinToString("\n")
                ColorPack(id, name, attribution, entries.toList())
            }

        companion object {
            fun fromHeader(row: Map<Int, String>): Table? {
                val groups = row.entries.groupBy { it.value.trim() }
                if (listOf(KOREAN, HEX, CATEGORY).any { groups[it]?.size != 1 }) return null
                return Table(groups.mapNotNull { (name, cells) -> cells.singleOrNull()?.let { name to it.key } }.toMap())
            }
        }
    }

    /** 들인 사전의 식별자 — 분류 이름에서 정해진다(같은 이름이면 어느 기기에서나 같은 사전). */
    fun importedId(name: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(UTF_8))
        return "imported-" + digest.take(12).joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    }
}
