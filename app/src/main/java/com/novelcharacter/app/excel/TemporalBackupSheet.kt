package com.novelcharacter.app.excel

import com.google.gson.Gson
import com.novelcharacter.app.data.repository.TemporalBackupSnapshot
import org.apache.poi.ss.SpreadsheetVersion
import org.apache.poi.ss.usermodel.CellType
import org.apache.poi.ss.usermodel.Workbook
import java.security.MessageDigest
import java.util.Base64

/** App-owned backup payload. It is read only on the explicit backup restore path. */
internal object TemporalBackupSheet {
    const val NAME = "시점 기록 백업"
    private const val FORMAT_WITHOUT_NOVEL_CALENDARS = "TemporalBackup/1"
    private const val FORMAT_WITH_NOVEL_CALENDARS = "TemporalBackup/2"
    private const val FORMAT_WITH_EVENT_REFERENCES = "TemporalBackup/3"
    private const val FORMAT_WITH_CHARACTER_ASPECTS = "TemporalBackup/4"
    private const val FORMAT_WITH_PROFILE_LINKS = "TemporalBackup/5"
    private const val FORMAT_WITH_EVENT_BASES = "TemporalBackup/6"
    private val fieldOnlyFormats = setOf(FORMAT_WITHOUT_NOVEL_CALENDARS, FORMAT_WITH_NOVEL_CALENDARS, FORMAT_WITH_EVENT_REFERENCES)
    private val version = SpreadsheetVersion.EXCEL2007
    private val gson = Gson()

    fun write(workbook: Workbook, snapshot: TemporalBackupSnapshot) {
        if (snapshot.isEmpty) return
        val payload = gson.toJson(snapshot).toByteArray(Charsets.UTF_8)
        val encoded = Base64.getEncoder().encodeToString(payload)
        val chunks = encoded.chunked(version.maxTextLength)
        require(chunks.size < version.maxRows)
        val sheet = workbook.createSheet(NAME)
        sheet.createRow(0).apply {
            val format = formatOf(snapshot)
            createCell(0).setCellValue(ExcelCellText.encode(format))
            createCell(1).setCellValue(ExcelCellText.encode(digest(payload)))
        }
        chunks.forEachIndexed { index, chunk ->
            sheet.createRow(index + 1).createCell(0).setCellValue(ExcelCellText.encode(chunk))
        }
        workbook.setSheetHidden(workbook.getSheetIndex(sheet), true)
    }

    fun read(workbook: ImportWorkbook): TemporalBackupSnapshot? {
        val sheet = workbook.getSheet(NAME) ?: return null
        val format = sheet.text(0, 0)
        require(format in fieldOnlyFormats ||
            format in setOf(FORMAT_WITH_CHARACTER_ASPECTS, FORMAT_WITH_PROFILE_LINKS, FORMAT_WITH_EVENT_BASES))
        require(sheet.lastRowNum in 1 until version.maxRows)
        val encoded = buildString {
            for (index in 1..sheet.lastRowNum) {
                val chunk = sheet.text(index, 0)
                require(chunk.isNotEmpty())
                append(chunk)
            }
        }
        val payload = Base64.getDecoder().decode(encoded)
        require(digest(payload) == sheet.text(0, 1))
        val stored = requireNotNull(gson.fromJson(payload.toString(Charsets.UTF_8), TemporalBackupSnapshot::class.java))
        val snapshot = if (format in fieldOnlyFormats) stored.fromFieldOnlyFormat() else stored
        return snapshot.also { require(format == formatOf(it)) }
    }

    private fun formatOf(snapshot: TemporalBackupSnapshot): String = when {
        !snapshot.eventBases.isNullOrEmpty() -> FORMAT_WITH_EVENT_BASES
        !snapshot.profileLinks.isNullOrEmpty() -> FORMAT_WITH_PROFILE_LINKS
        snapshot.hasCharacterAspects -> FORMAT_WITH_CHARACTER_ASPECTS
        !snapshot.eventReferences.isNullOrEmpty() -> FORMAT_WITH_EVENT_REFERENCES
        !snapshot.novelCalendars.isNullOrEmpty() -> FORMAT_WITH_NOVEL_CALENDARS
        else -> FORMAT_WITHOUT_NOVEL_CALENDARS
    }

    private fun ImportSheet.text(row: Int, column: Int): String {
        val cell = requireNotNull(getRow(row)?.getCell(column)).primitives()
        require(cell.type == CellType.STRING)
        return requireNotNull(cell.stringValue)
    }

    private fun digest(payload: ByteArray): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(payload))
}
