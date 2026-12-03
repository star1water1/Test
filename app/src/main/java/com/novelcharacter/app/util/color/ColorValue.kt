package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.ColorFieldConfig.Mode
import com.novelcharacter.app.util.CsvTokens
import com.novelcharacter.app.util.RegexCharClasses
import java.util.Locale

sealed interface ColorValue {
    val raw: String

    data class Exact(override val raw: String, val rgb: Int) : ColorValue
    data class Approximate(override val raw: String, val rgb: Int, val family: ColorFamily) : ColorValue
    data class Unreadable(override val raw: String) : ColorValue

    data class Token(val slot: String?, val raw: String)
    data class Counts(val exact: Int, val approximate: Int, val unreadable: Int)

    companion object {
        private val longHex = Regex("#?([0-9a-fA-F]{6})")
        private val shortHex = Regex("#([0-9a-fA-F]{3})")
        private const val SP = "[" + RegexCharClasses.WHITESPACE + "]"
        private val rgbFunction = Regex(
            // 공백은 두 엔진에서 같은 클래스로 적는다(R-69 · util/RegexCharClasses). `\s`는 기기와 시험 JVM에서 뜻이 다르다.
            """rgb\($SP*([0-9]{1,3})$SP*,$SP*([0-9]{1,3})$SP*,$SP*([0-9]{1,3})$SP*\)""",
            RegexOption.IGNORE_CASE
        )

        fun parse(raw: String, namedColor: (String) -> Int? = { null }): ColorValue {
            val text = raw.trim()
            exactRgb(text)?.let { return Exact(raw, it) }
            namedColor(text)?.let { return Approximate(raw, it, ColorFamily.of(it)) }
            ColorLexicon.match(text, namedColor)?.let { return Approximate(raw, it.rgb, it.family) }
            return Unreadable(raw)
        }

        fun exactRgb(text: String): Int? {
            val trimmed = text.trim()
            longHex.matchEntire(trimmed)?.let { return it.groupValues[1].toInt(16) }
            shortHex.matchEntire(trimmed)?.let {
                val digits = it.groupValues[1]
                return ColorSpace.rgb(digits[0].digitToInt(16) * 17, digits[1].digitToInt(16) * 17, digits[2].digitToInt(16) * 17)
            }
            val channels = rgbFunction.matchEntire(trimmed)?.groupValues?.drop(1)?.map(String::toInt) ?: return null
            if (channels.any { it !in 0..255 }) return null
            return ColorSpace.rgb(channels[0], channels[1], channels[2])
        }

        fun format(rgb: Int): String = "#" + (rgb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase(Locale.ROOT)

        fun parseList(raw: String, mode: Mode): List<Token> {
            if (mode == Mode.SINGLE) return if (raw.isBlank()) emptyList() else listOf(Token(null, raw))
            return CsvTokens.split(raw, quotedOnlyIfNeeded = true).mapNotNull { text ->
                val trimmed = text.trim()
                val colon = trimmed.indexOf(':')
                val token = when {
                    colon == 0 -> Token(null, trimmed.substring(1).trim())
                    mode == Mode.SLOTS && colon > 0 ->
                        Token(trimmed.substring(0, colon).trim(), trimmed.substring(colon + 1).trim())
                    else -> Token(null, trimmed)
                }
                token.takeIf { it.raw.isNotBlank() }
            }
        }

        fun joinList(tokens: List<Token>, mode: Mode): String {
            if (mode == Mode.SINGLE) {
                require(tokens.size <= 1 && tokens.none { it.slot != null })
                return tokens.firstOrNull()?.raw.orEmpty()
            }
            return CsvTokens.joinPreservingWidth(tokens) { (slot, raw) ->
                when {
                    mode == Mode.SLOTS && !slot.isNullOrBlank() -> slot + ": " + raw
                    ':' in raw -> ": " + raw
                    else -> raw
                }
            }
        }

        fun hasUnquotedRgb(raw: String, mode: Mode): Boolean {
            if (mode == Mode.SINGLE) return false
            return parseList(raw, mode).asSequence().windowed(3).any { (first, green, blue) ->
                first.raw.startsWith("rgb(", ignoreCase = true) && green.slot == null && blue.slot == null &&
                    rgbFunction.matches(first.raw + "," + green.raw + "," + blue.raw)
            }
        }

        fun count(values: Iterable<String>, mode: Mode, namedColor: (String) -> Int? = { null }): Counts {
            var exact = 0
            var approximate = 0
            var unreadable = 0
            for (raw in values) {
                for (token in parseList(raw, mode)) {
                    when (parse(token.raw, namedColor)) {
                        is Exact -> exact++
                        is Approximate -> approximate++
                        is Unreadable -> unreadable++
                    }
                }
            }
            return Counts(exact, approximate, unreadable)
        }
    }
}
