package com.novelcharacter.app.util.color

import java.util.Locale

object ColorLexicon {
    private val families = mapOf(
        ColorFamily.RED to "빨강 빨간 빨간색 빨강색 붉은 붉은색 적색 레드 red",
        ColorFamily.ORANGE to "주황 주황색 오렌지 orange",
        ColorFamily.YELLOW to "노랑 노란 노란색 노랑색 황색 옐로 옐로우 yellow",
        ColorFamily.GREEN to "초록 초록색 녹색 초록빛 그린 green",
        ColorFamily.TEAL to "청록 청록색 틸 teal cyan 시안",
        ColorFamily.BLUE to "파랑 파란 파란색 파랑색 푸른 푸른색 청 청색 블루 blue",
        ColorFamily.PURPLE to "보라 보라색 자색 퍼플 purple",
        ColorFamily.MAGENTA to "자주 자주색 마젠타 magenta",
        ColorFamily.PINK to "분홍 분홍색 핑크 pink",
        ColorFamily.BROWN to "갈색 밤색 브라운 brown",
        ColorFamily.NEUTRAL to "무채색 회색 회 잿빛 그레이 gray grey"
    ).flatMap { (family, aliases) -> aliases.split(' ').map { it to family } }.toMap()

    private data class Modifier(val lightness: Double = 0.0, val chroma: Double = 1.0)

    private val modifiers = mapOf(
        "짙은" to Modifier(-0.16, 1.05), "진한" to Modifier(-0.12, 1.2),
        "어두운" to Modifier(-0.22), "검" to Modifier(-0.28),
        "연한" to Modifier(0.18, 0.72), "옅은" to Modifier(0.18, 0.65),
        "밝은" to Modifier(0.16), "탁한" to Modifier(chroma = 0.48),
        "흐린" to Modifier(chroma = 0.55), "선명한" to Modifier(chroma = 1.28),
        "쨍한" to Modifier(chroma = 1.4)
    )

    private val neutralShades = mapOf(
        "검정" to 0x161616, "검은색" to 0x161616, "흑색" to 0x161616, "black" to 0x161616,
        "흰색" to 0xF5F5F5, "하양" to 0xF5F5F5, "하얀색" to 0xF5F5F5,
        "백색" to 0xF5F5F5, "white" to 0xF5F5F5
    )

    data class Match(val family: ColorFamily, val rgb: Int)

    fun match(text: String, namedColor: (String) -> Int? = { null }): Match? {
        val word = text.trim().lowercase(Locale.ROOT)
        families[word]?.let { return Match(it, it.representative) }
        neutralShades[word]?.let { return Match(ColorFamily.NEUTRAL, it) }
        val prefix = modifiers.keys.firstOrNull { word.startsWith(it) } ?: return null
        val baseName = text.trim().drop(prefix.length).trim()
        val named = namedColor(baseName)
        val family = if (named == null) families[baseName.lowercase(Locale.ROOT)] ?: return null else ColorFamily.of(named)
        val modifier = modifiers.getValue(prefix)
        val base = ColorSpace.toLch(named ?: family.representative)
        val adjusted = base.copy(l = base.l + modifier.lightness, c = base.c * modifier.chroma)
        return Match(family, ColorSpace.toRgb(adjusted))
    }
}
