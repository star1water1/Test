package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.util.DeathWhileAliveLink
import com.novelcharacter.app.util.LegacyStateChangeTime
import com.novelcharacter.app.util.StandardYearLink
import java.io.File
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LegacyTemporalExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun exportedHistoryPreservesTheMeaningOfZeroAndRawTextOnReimportAndRestore() = runBlocking {
        val file = File.createTempFile("legacy-time", ".xlsx", context.cacheDir)
        try {
            withDatabase { source ->
                val character = Character(id = 1, name = "Legacy time fixture", code = "legacy-time-character")
                source.characterDao().insert(character)
                val rows = listOf(
                    record("zero", "career", "  knight  ", note = "  user note  "),
                    record("birth", CharacterStateChange.KEY_BIRTH, "0", month = 12, day = 7),
                    record("death", CharacterStateChange.KEY_DEATH, "0"),
                    record("alive", CharacterStateChange.KEY_ALIVE, "alive"),
                    record("std", StandardYearLink.KEY, "off"),
                    record("auto", DeathWhileAliveLink.KEY, "auto:1350"),
                    record("orphan", "__unrecognized", "  raw  ")
                )
                rows.forEach { source.characterStateChangeDao().insert(it) }
                XSSFWorkbook().use { book ->
                    ExcelExporter(context, source).populateWorkbook(book)
                    file.outputStream().use { book.write(it) }
                }
                val preview = StreamingImportWorkbook(file).use {
                    ExcelImportService(source, context).analyzeAll(it)
                }.categories.single { it.key == "stateChanges" }
                assertEquals(rows.size, preview.unchangedCount)
                assertEquals(0, preview.updateCount)
                val reapplied = import(file, source)
                assertEquals(0, reapplied.updatedStateChanges)
                assertRows(rows, source)
                withDatabase { restored ->
                    val imported = import(file, restored)
                    assertEquals(rows.size, imported.newStateChanges)
                    assertRows(rows, restored)
                }
            }
        } finally {
            file.delete()
        }
        Unit
    }

    private suspend fun withDatabase(action: suspend (AppDatabase) -> Unit) {
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try { action(db) } finally { db.close() }
    }

    private suspend fun import(file: File, db: AppDatabase): ImportResult {
        val result = StreamingImportWorkbook(file).use { ExcelImportService(db, context).importAll(it) }
        assertTrue(result.errors.joinToString(), result.errors.isEmpty())
        return result
    }

    private suspend fun assertRows(expected: List<CharacterStateChange>, db: AppDatabase) {
        val rows = db.characterStateChangeDao().getAllChangesList()
        fun content(row: CharacterStateChange) = row.copy(id = 0, characterId = 0)
        assertEquals(expected.associateBy { it.code }.mapValues { content(it.value) },
            rows.associateBy { it.code }.mapValues { content(it.value) })
        assertEquals(mapOf("zero" to 0), rows.mapNotNull { row ->
            LegacyStateChangeTime.timelineYear(row)?.let { row.code to it }
        }.toMap())
    }

    private fun record(
        code: String, key: String, raw: String, month: Int? = null, day: Int? = null, note: String = ""
    ) = CharacterStateChange(
        characterId = 1, year = 0, fieldKey = key, newValue = raw, description = note,
        month = month, day = day, createdAt = 1783000000000, code = code
    )
}
