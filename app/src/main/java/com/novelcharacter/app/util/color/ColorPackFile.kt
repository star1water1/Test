package com.novelcharacter.app.util.color

import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Gzipped TSV with escaped tabs, newlines and backslashes inside fields. */
object ColorPackFile {
    private const val FORMAT = "novelcharacter-color-packs-1"

    fun write(output: OutputStream, packs: List<ColorPack>) {
        GZIPOutputStream(output).bufferedWriter(Charsets.UTF_8).use { writer ->
            writer.appendLine(FORMAT)
            for (pack in packs) {
                writer.appendLine(listOf("P", pack.id, pack.name, pack.attribution).joinToString("\t", transform = ::escape))
                for (color in pack.entries) {
                    val values = listOf(
                        "C", ColorValue.format(color.rgb), color.koreanName, color.originalName,
                        color.meaning, color.association, color.hexBasis, color.source
                    )
                    writer.appendLine(values.joinToString("\t", transform = ::escape))
                }
            }
        }
    }

    fun read(input: InputStream): List<ColorPack> =
        GZIPInputStream(input).bufferedReader(Charsets.UTF_8).use { reader ->
            require(reader.readLine() == FORMAT) { "Invalid color pack format" }
            val packs = ArrayList<ColorPack>()
            var header: List<String>? = null
            var entries = ArrayList<ColorEntry>()
            fun finishPack() {
                val info = header ?: return
                require(entries.isNotEmpty()) { "Empty color pack" }
                packs.add(ColorPack(info[1], info[2], info[3], entries))
                entries = ArrayList()
            }
            reader.lineSequence().forEach { line ->
                val values = line.split('\t').map(::unescape)
                when (values.first()) {
                    "P" -> {
                        require(values.size == 4 && values[1].isNotBlank())
                        finishPack()
                        header = values
                    }
                    "C" -> {
                        require(header != null && values.size == 8)
                        val color = requireNotNull(ColorValue.exactRgb(values[1]))
                        entries.add(ColorEntry(color, values[2], values[3], values[4], values[5], values[6], values[7]))
                    }
                    else -> error("Invalid record in color pack")
                }
            }
            finishPack()
            require(packs.map { it.id }.toSet().size == packs.size) { "Duplicate color pack IDs" }
            packs
        }

    private fun escape(text: String): String =
        text.replace("\\", "\\\\").replace("\t", "\\t").replace("\r", "\\r").replace("\n", "\\n")

    private fun unescape(text: String): String {
        if ('\\' !in text) return text
        return buildString(text.length) {
            var i = 0
            while (i < text.length) {
                val ch = text[i++]
                if (ch != '\\') {
                    append(ch)
                    continue
                }
                require(i < text.length) { "Incomplete color pack escape" }
                append(when (val code = text[i++]) {
                    '\\' -> '\\'
                    'n' -> '\n'
                    'r' -> '\r'
                    't' -> '\t'
                    else -> error("Unknown color pack escape: " + code)
                })
            }
        }
    }
}
