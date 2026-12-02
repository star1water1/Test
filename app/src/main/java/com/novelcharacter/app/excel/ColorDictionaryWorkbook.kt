package com.novelcharacter.app.excel

import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorPackImporter
import java.io.File

object ColorDictionaryWorkbook {
    data class Imported(val packs: List<ColorPack>, val invalidRows: Int)

    fun read(file: File, select: ((String) -> String?)? = null): Imported {
        StreamingXlsxReader(file).use { reader ->
            for (sheet in reader.sheetNames()) {
                val leading = reader.readLeadingRows(sheet, 20)
                for ((index, row) in leading.toSortedMap()) {
                    val values = row.mapValues { (_, cell) -> ExcelCellValue.normalize(cell, dateHint = false) }
                    val table = ColorPackImporter.Table.fromHeader(values) ?: continue
                    reader.readSheet(sheet) { number, cells ->
                        if (number > index) table.add(cells)
                    }
                    return Imported(if (select == null) table.packs() else table.packs(select), table.invalidRows)
                }
            }
        }
        throw IllegalArgumentException("색 사전 열(한국어 이름, HEX, 분류)을 찾을 수 없습니다.")
    }
}
