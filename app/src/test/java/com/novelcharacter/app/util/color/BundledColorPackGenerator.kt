package com.novelcharacter.app.util.color

import com.novelcharacter.app.excel.ColorDictionaryWorkbook
import java.io.File

object BundledColorPackGenerator {
    @JvmStatic
    fun main(args: Array<String>) {
        require(args.size == 2)
        verifyFamilies(File(args[0]))
        val imported = ColorDictionaryWorkbook.read(File(args[0]), BundledColorPacks::idFor)
        val packs = imported.packs.map(BundledColorPacks::withAttribution)
        require(packs.isNotEmpty())
        val target = File(args[1])
        target.parentFile?.mkdirs()
        target.outputStream().use { ColorPackFile.write(it, packs) }
        println("Bundled " + packs.size + " packs and " + packs.sumOf { it.entries.size } + " colors")
        println("Rows without a usable color: " + imported.invalidRows)
    }

    private fun verifyFamilies(workbook: File) {
        com.novelcharacter.app.excel.StreamingXlsxReader(workbook).use { reader ->
            val names = ColorFamily.entries.associateBy { it.label }
            for (sheet in reader.sheetNames()) {
                for ((row, cells) in reader.readLeadingRows(sheet, 20).toSortedMap()) {
                    val headings = cells.mapValues { (_, cell) ->
                        com.novelcharacter.app.excel.ExcelCellValue.normalize(cell, dateHint = false)
                    }
                    val colorColumn = headings.entries.firstOrNull { it.value == "HEX" }?.key ?: continue
                    val familyColumn = headings.entries.firstOrNull { it.value == "계열" }?.key ?: continue
                    var total = 0
                    var correct = 0
                    val examples = ArrayList<String>()
                    reader.readSheet(sheet) { index, values ->
                        if (index <= row) return@readSheet
                        val rgb = ColorValue.exactRgb(values[colorColumn].orEmpty()) ?: return@readSheet
                        val expected = names[values[familyColumn]] ?: return@readSheet
                        val actual = ColorFamily.of(rgb)
                        total++
                        if (actual == expected) correct++ else if (examples.size < 10) {
                            examples.add(ColorValue.format(rgb) + " " + expected.label + " → " + actual.label)
                        }
                    }
                    require(total > 0)
                    println("Color family agreement: " + correct + "/" + total + " (" +
                        "%.2f".format(java.util.Locale.ROOT, 100.0 * correct / total) + "%)")
                    println("Different classifications: " + examples.joinToString(", "))
                    check(correct.toDouble() / total >= 0.90) { "Color family agreement must be at least 90%" }
                    return
                }
            }
            error("No sheet provides both the HEX and family headers")
        }
    }
}
