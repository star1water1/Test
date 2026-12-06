package com.novelcharacter.app.excel

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.repository.ColorPackRepository
import com.novelcharacter.app.util.color.ColorPack
import com.novelcharacter.app.util.color.ColorPackImporter
import kotlinx.coroutines.runBlocking
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** '색 사전' 시트의 엑셀 왕복 — 들인 사전을 한 파일로 옮긴다(설계 docs/color_pack_backup_2026-12.md). */
@RunWith(AndroidJUnit4::class)
class ColorPackExcelTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase
    private val folders = ArrayList<File>()

    /** 앱의 사전을 건드리지 않도록 기기마다 따로 둔 사전 자리. */
    private fun device(): ColorPackRepository {
        val folder = File(context.cacheDir, "color-pack-test-" + System.nanoTime()).also { folders += it }
        return ColorPackRepository(context, null, folder)
    }

    private fun pack(name: String, vararg colors: Pair<String, String>): ColorPack {
        val table = ColorPackImporter.Table.fromHeader(mapOf(0 to ColorPackImporter.CATEGORY, 1 to ColorPackImporter.KOREAN, 2 to ColorPackImporter.HEX))!!
        for ((word, hex) in colors) table.add(mapOf(0 to name, 1 to word, 2 to hex))
        return table.packs().single()
    }

    private val mine = pack("내 사전", "물빛" to "#123456", "노을" to "#FF7F50")

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After fun close() {
        db.close()
        folders.forEach { it.deleteRecursively() }
    }

    private suspend fun exported(from: ColorPackRepository, edit: (XSSFWorkbook) -> Unit = {}): XSSFWorkbook {
        val wb = XSSFWorkbook()
        ExcelExporter(context, db, from).populateWorkbook(wb)
        edit(wb)
        return wb
    }

    private suspend fun <T> withFile(wb: XSSFWorkbook, body: suspend (StreamingImportWorkbook) -> T): T {
        val file = File.createTempFile("color-pack", ".xlsx", context.cacheDir)
        try {
            file.outputStream().use { wb.write(it) }
            return StreamingImportWorkbook(file).use { body(it) }
        } finally { file.delete() }
    }

    private suspend fun import(into: ColorPackRepository, wb: XSSFWorkbook, strategy: ImportStrategy = ImportStrategy.MERGE): ImportResult =
        withFile(wb) { ExcelImportService(db, context, into).importAll(it, strategy = strategy) }

    private suspend fun preview(into: ColorPackRepository, wb: XSSFWorkbook): CategoryAnalysis? =
        withFile(wb) { ExcelImportService(db, context, into).analyzeAll(it).categories.firstOrNull { c -> c.key == "colorPacks" } }

    private fun ColorPackRepository.colors(): Map<String, List<String>> =
        importedPacks().associate { p -> p.name to p.entries.map { it.name + it.rgb } }

    @Test fun exportWritesOnlyImportedPacks() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        exported(a).use { wb ->
            val sheet = wb.getSheet(ColorPackSheet.SHEET_NAME)
            assertNotNull(sheet)
            assertEquals(2, sheet.lastRowNum)
            val header = sheet.getRow(0).associate { it.stringCellValue to it.columnIndex }
            assertEquals(setOf("내 사전"), (1..2).map { sheet.getRow(it).getCell(header.getValue(ColorPackImporter.CATEGORY)).stringCellValue }.toSet())
            assertEquals(listOf("#123456", "#FF7F50"), (1..2).map { sheet.getRow(it).getCell(header.getValue(ColorPackImporter.HEX)).stringCellValue })
        }
        // 들인 사전이 없으면 시트도 없다 — 기본 사전은 싣지 않는다.
        exported(device()).use { assertNull(it.getSheet(ColorPackSheet.SHEET_NAME)) }
    }

    /** 새 기기 — 한 파일을 들이면 같은 사전(같은 식별자)이 생긴다. */
    @Test fun aNewDeviceGetsTheSamePacks() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device()
        val analysis = preview(b, exported(a))!!
        assertEquals(1, analysis.newCount)
        val result = import(b, exported(a))
        assertEquals(a.importedPacks().map { it.id }, b.importedPacks().map { it.id })
        assertEquals(a.colors(), b.colors())
        assertEquals(1, result.warnings.count { it.contains("새로 들였습니다") })
    }

    /** 병합 — 같은 사전이면 색을 더한다('사전 가져오기'와 같다). 이미 다 있으면 바뀐 것으로 알리지 않는다. */
    @Test fun mergeAddsColorsToTheSamePack() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("내 사전", "금빛" to "#FFD700"))) }
        import(b, exported(a))
        assertEquals(listOf("금빛", "물빛", "노을"), b.importedPacks().single().entries.map { it.name })
        // 두 번째: 파일의 색이 이미 다 있다 — 바뀐 것으로 알리지 않고, 미리보기가 '갱신'으로 센 까닭을 밝힌다.
        val again = import(b, exported(a))
        assertEquals(0, again.warnings.count { it.contains("더했습니다") || it.contains("새로 들였습니다") })
        assertEquals(1, again.warnings.count { it.contains("그대로 두었습니다") })
    }

    /** 덮어쓰기 — 머리글만 남은 시트는 사전을 지우지 않는다(행을 다 지운 파일이 그 종류를 없애지 않는다). */
    @Test fun overwriteWithAnEmptySheetKeepsThePacks() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("옛 사전", "잿빛" to "#808080"))) }
        val wb = exported(a) { book ->
            val sheet = book.getSheet(ColorPackSheet.SHEET_NAME)
            for (i in sheet.lastRowNum downTo 1) sheet.getRow(i)?.let(sheet::removeRow)
        }
        assertEquals(false, preview(b, wb)!!.deletedByOverwrite)
        import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("옛 사전"), b.importedPacks().map { it.name })
    }

    /** 덮어쓰기 — 행 일부를 못 읽은 사전은 그 색을 잃지 않는다(색을 더하기만). 다 읽은 사전은 그대로 바뀐다. */
    @Test fun overwriteKeepsColorsOfAPackWithAnUnreadableRow() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("내 사전", "금빛" to "#FFD700"), pack("옛 사전", "잿빛" to "#808080"))) }
        val wb = exported(a) { book ->
            val sheet = book.getSheet(ColorPackSheet.SHEET_NAME)
            val hex = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.HEX }.columnIndex
            sheet.getRow(2).getCell(hex).setCellValue("파랑")
        }
        val analysis = preview(b, wb)!!
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("금빛", "물빛"), b.importedPacks().first { it.name == "내 사전" }.entries.map { it.name })
        // 다른 사전은 덮어쓰기대로 지운다 — 미리보기가 같은 수를 예고한다.
        assertEquals(listOf("내 사전"), b.importedPacks().map { it.name })
        assertEquals(1, analysis.existingTotal - (analysis.updateCount + analysis.unchangedCount))
        assertEquals(1, result.warnings.count { it.contains("건너뛰었습니다") && it.contains(ColorPackSheet.SHEET_NAME) })
    }

    /** 같은 필수 열이 둘이면 어느 칸인지 몰라 읽지 않는다 — 사전은 그대로다. */
    @Test fun aDuplicatedColumnStopsTheSheet() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("옛 사전", "잿빛" to "#808080"))) }
        val wb = exported(a) { book ->
            val header = book.getSheet(ColorPackSheet.SHEET_NAME).getRow(0)
            header.createCell(header.lastCellNum.toInt()).setCellValue(ColorPackImporter.HEX)
        }
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("옛 사전"), b.importedPacks().map { it.name })
        assertEquals(1, result.warnings.count { it.contains("둘 이상") && it.contains(ColorPackSheet.SHEET_NAME) })
    }

    /** 사전 파일 하나가 깨져도 백업은 만들어진다 — 깨진 사전만 빠지고, 뺀 수를 알린다. */
    @Test fun aBrokenPackFileDoesNotStopTheExport() = runBlocking {
        val other = pack("다른 사전", "잿빛" to "#808080")
        device().mergePacks(listOf(mine, other))
        File(folders.last(), mine.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
        val exporter = ExcelExporter(context, db, ColorPackRepository(context, null, folders.last()))
        XSSFWorkbook().use { wb ->
            exporter.populateWorkbook(wb)
            val sheet = wb.getSheet(ColorPackSheet.SHEET_NAME)
            assertNotNull(sheet)
            assertEquals(1, sheet.lastRowNum)
            assertTrue(wb.numberOfSheets > 1)
        }
        assertEquals(1, exporter.unreadableColorPacks)
        assertNotNull(exporter.colorPackNotice())
    }

    /** 가져오기 — 깨진 사전 파일은 덮어쓰기가 파일의 것으로 되살리고, 병합은 건드리지 않고 알린다. */
    @Test fun aBrokenPackFileIsRepairedByOverwriteOnly() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        fun broken(): ColorPackRepository {
            device().mergePacks(listOf(pack("내 사전", "금빛" to "#FFD700"), pack("옛 사전", "잿빛" to "#808080")))
            File(folders.last(), mine.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
            return ColorPackRepository(context, null, folders.last())
        }
        val merged = broken()
        val m = import(merged, exported(a))
        assertEquals(listOf("옛 사전"), merged.importedPacks().map { it.name })
        assertEquals(1, m.warnings.count { it.contains("깨져 읽지 못해") })
        val replaced = broken()
        val r = import(replaced, exported(a), ImportStrategy.OVERWRITE)
        assertEquals(a.colors(), replaced.colors())
        assertEquals(1, r.warnings.count { it.contains("되살렸습니다") })
        assertEquals(0, r.warnings.count { it.contains("깨져 읽지 못해") })
    }

    /** 덮어쓰기 — 분류가 빈 행이 있으면 그 행이 어느 사전의 것인지 모르므로, 파일의 사전도 더하기만 한다. */
    @Test fun overwriteWithABlankCategoryRowOnlyAddsColors() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("내 사전", "금빛" to "#FFD700"))) }
        val wb = exported(a) { book ->
            val sheet = book.getSheet(ColorPackSheet.SHEET_NAME)
            val category = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.CATEGORY }.columnIndex
            sheet.getRow(2).getCell(category).setCellValue("")
        }
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("금빛", "물빛"), b.importedPacks().single().entries.map { it.name })
        assertEquals(1, result.warnings.count { it.contains("더했습니다") })
        assertEquals(0, result.warnings.count { it.contains("파일의 것으로 바꿨습니다") })
    }

    /** 두 칸에 걸쳐 병합한 머리글 하나는 겹친 열이 아니다 — 시트를 읽는다. */
    @Test fun aMergedHeaderCellIsNotADuplicate() = runBlocking {
        val b = device()
        val wb = exported(device().apply { mergePacks(listOf(mine)) }) { book ->
            book.removeSheetAt(book.getSheetIndex(ColorPackSheet.SHEET_NAME))
            val sheet = book.createSheet(ColorPackSheet.SHEET_NAME)
            sheet.createRow(0).apply {
                createCell(0).setCellValue(ColorPackImporter.CATEGORY)
                createCell(2).setCellValue(ColorPackImporter.KOREAN)
                createCell(3).setCellValue(ColorPackImporter.HEX)
            }
            sheet.addMergedRegion(org.apache.poi.ss.util.CellRangeAddress(0, 0, 0, 1))
            sheet.createRow(1).apply {
                createCell(0).setCellValue("내 사전")
                createCell(2).setCellValue("물빛")
                createCell(3).setCellValue("#123456")
            }
        }
        val result = import(b, wb)
        assertEquals(listOf("물빛"), b.importedPacks().single().entries.map { it.name })
        assertEquals(0, result.warnings.count { it.contains("둘 이상") })
    }

    /** 사전 자리가 없는 가져오기(앱의 다른 DB)는 꺼 둔 사전 설정을 건너뜀으로 예고하고, 바꾸지 않은 까닭을 알린다. */
    @Test fun disabledPacksAreSkippedWithoutAStore() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)); setDisabled(setOf(mine.id)) }
        val wb = exported(a)
        val settings = withFile(wb) { ExcelImportService(db, context).analyzeAll(it).categories.first { c -> c.key == "appSettings" } }
        assertTrue(settings.skippedCount >= 1)
        val result = withFile(wb) { ExcelImportService(db, context).importAll(it, strategy = ImportStrategy.MERGE) }
        assertEquals(1, result.warnings.count { it.contains("앱의 데이터로 가져올 때만") })
    }

    /** 꺼 둔 사전은 '앱 설정' 행으로 옮겨지고, 넣어 준 사전 자리에 쓴다(앱의 사전이 아니라). */
    @Test fun disabledPacksTravelToTheGivenStore() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)); setDisabled(setOf(mine.id)) }
        val b = device()
        import(b, exported(a))
        assertEquals(setOf(mine.id), b.disabledIds())
    }

    /** 덮어쓰기 — 들인 사전 전부가 파일의 것으로 바뀌고, 파일에 없는 사전과 그 켜고 끔은 지운다. 미리보기가 같은 수를 예고한다. */
    @Test fun overwriteReplacesThePacks() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val old = pack("옛 사전", "잿빛" to "#808080")
        val b = device().apply {
            mergePacks(listOf(old, pack("내 사전", "금빛" to "#FFD700")))
            setDisabled(setOf(old.id))
        }
        val analysis = preview(b, exported(a))!!
        assertEquals(1, analysis.updateCount)
        assertEquals(1, analysis.existingTotal - (analysis.updateCount + analysis.unchangedCount))
        import(b, exported(a), ImportStrategy.OVERWRITE)
        assertEquals(a.colors(), b.colors())
        assertTrue(b.disabledIds().isEmpty())
        // 기본 사전은 그대로다.
        assertEquals(a.bundled.map { it.id }, b.dictionary.packs.map { it.id }.filter { id -> b.importedPacks().none { it.id == id } })
    }

    /** 시트를 지운 파일은 사전을 건드리지 않는다 — 덮어쓰기여도. */
    @Test fun aFileWithoutTheSheetLeavesThePacksAlone() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("옛 사전", "잿빛" to "#808080"))) }
        val wb = exported(a) { it.removeSheetAt(it.getSheetIndex(ColorPackSheet.SHEET_NAME)) }
        assertNull(preview(b, wb))
        import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("옛 사전"), b.importedPacks().map { it.name })
    }

    /** 필수 열이 없으면 시트를 읽지 않고 알린다 — 덮어쓰기여도 사전은 그대로다. */
    @Test fun aMissingColumnStopsTheSheet() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val b = device().apply { mergePacks(listOf(pack("옛 사전", "잿빛" to "#808080"))) }
        val wb = exported(a) { book ->
            val header = book.getSheet(ColorPackSheet.SHEET_NAME).getRow(0)
            header.removeCell(header.first { it.stringCellValue == ColorPackImporter.HEX })
        }
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(listOf("옛 사전"), b.importedPacks().map { it.name })
        assertEquals(1, result.warnings.count { it.contains("필수 열") && it.contains(ColorPackSheet.SHEET_NAME) })
    }

    /** 이 시트만 떼어도 '사전 가져오기'로 읽힌다 — 같은 꼴이다. */
    @Test fun theSheetIsADictionaryWorkbook() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        val file = File.createTempFile("color-pack-dict", ".xlsx", context.cacheDir)
        try {
            exported(a).use { wb ->
                for (i in wb.numberOfSheets - 1 downTo 0) if (wb.getSheetName(i) != ColorPackSheet.SHEET_NAME) wb.removeSheetAt(i)
                file.outputStream().use { wb.write(it) }
            }
            val c = device()
            c.importWorkbook(file)
            assertEquals(a.colors(), c.colors())
        } finally { file.delete() }
    }
    /** 깨진 사전 파일은 사전에서만 빠진다 — 색 기능·관리 화면·'꺼 둔 색 사전' 설정은 그대로 돈다. */
    @Test fun aBrokenPackDoesNotStopTheDictionaryOrTheDisabledSetting() = runBlocking {
        val other = pack("다른 사전", "잿빛" to "#808080")
        device().apply { mergePacks(listOf(mine, other)); setDisabled(setOf(mine.id, other.id)) }
        File(folders.last(), mine.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
        val a = ColorPackRepository(context, null, folders.last())
        assertTrue(a.dictionary.packs.any { it.id == other.id })
        assertEquals(listOf(mine.id), a.unreadableImportedIds())
        assertEquals(listOf(other.id), a.statuses().filter { it.imported }.map { it.pack.id })
        // 백업에 '꺼 둔 색 사전'이 실리고, 복원하면 그대로 꺼진다.
        val b = device()
        val result = import(b, exported(a))
        assertEquals(setOf(other.id), b.disabledIds())
        assertEquals(0, result.errors.size)
        // 깨진 사전의 꺼 둠은 이름을 몰라 정할 수 없으므로 남는다.
        a.setDisabled(emptySet())
        a.replacePacks(listOf(mine, other), deleteMissing = false)
        assertEquals(setOf(mine.id), a.disabledIds())
        assertTrue(a.unreadableImportedIds().isEmpty())
    }

    /** 미리보기도 깨진 사전을 안다 — 덮어쓰기가 되살릴 사전은 '갱신', 파일에 없는 깨진 사전은 지울 수에 든다. */
    @Test fun thePreviewCountsBrokenPacks() = runBlocking {
        val other = pack("다른 사전", "잿빛" to "#808080")
        val gone = pack("옛 사전", "흙빛" to "#8B4513")
        val a = device().apply { mergePacks(listOf(mine, other)) }
        device().mergePacks(listOf(mine, gone))
        File(folders.last(), mine.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
        File(folders.last(), gone.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
        val b = ColorPackRepository(context, null, folders.last())
        val p = preview(b, exported(a))!!
        assertEquals(1, p.newCount)
        assertEquals(1, p.updateCount)
        assertEquals(2, p.existingTotal)
    }

    /** 목록에만 있고 파일이 없는 사전은 깨진 것이 아니다 — 잃을 색이 없으므로 병합도 파일의 것을 들인다. */
    @Test fun aMissingPackFileIsFilledByMerge() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        device().mergePacks(listOf(mine))
        File(folders.last(), mine.id + ".tsv.gz").delete()
        val b = ColorPackRepository(context, null, folders.last())
        val result = import(b, exported(a))
        assertEquals(a.colors(), b.colors())
        assertEquals(0, result.warnings.count { it.contains("깨져") })
        assertEquals(1, result.warnings.count { it.contains("파일이 없던 색 사전 1개를 파일의 것으로 채웠습니다") })
    }

    /** 덮어쓰기여도 파일에 읽지 못한 행이 있어 되살리지 못한 깨진 사전은 '덮어쓰기로 되살린다'고 안내하지 않는다. */
    @Test fun aBrokenPackHeldByUnreadableRowsSaysWhy() = runBlocking {
        val a = device().apply { mergePacks(listOf(mine)) }
        device().mergePacks(listOf(mine))
        File(folders.last(), mine.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))
        val b = ColorPackRepository(context, null, folders.last())
        val wb = exported(a) { book ->
            val sheet = book.getSheet(ColorPackSheet.SHEET_NAME)
            val category = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.CATEGORY }.columnIndex
            sheet.getRow(2).getCell(category).setCellValue("")
        }
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(1, result.warnings.count { it.contains("읽지 못한 행이 있어 되살리지 않았습니다") })
        assertEquals(0, result.warnings.count { it.contains("덮어쓰기로 가져오거나") })
    }
    /** 깨진 사전 파일을 고쳐 쓴다 — 기기의 사전 자리에서 [pack]의 파일을 망가뜨린다. */
    private fun breakFile(folder: File, pack: ColorPack) = File(folder, pack.id + ".tsv.gz").writeBytes(byteArrayOf(1, 2, 3))

    /** 읽지 못한 사전이 있는 동안에는 새로 기억하지 않는다 — 대신 답한 색이 굳어 되살려도 돌아오지 않는 일이 없게. */
    @Test fun aBrokenPackStopsLearningUntilItIsBack() = runBlocking {
        val first = pack("첫 사전", "qzx빛" to "#123456")
        val shadow = pack("그늘 사전", "qzx빛" to "#000080")
        device().mergePacks(listOf(first, shadow))
        val folder = folders.last()
        breakFile(folder, first)
        val dao = db.colorNameMemoryDao()
        val a = ColorPackRepository(context, dao, folder)
        assertEquals(0x000080, a.dictionary.named("qzx빛")!!.entry.rgb and 0xFFFFFF)
        a.reloadMemory()
        assertTrue(dao.getAllBlocking().none { it.word == "qzx빛" })
        assertTrue(a.rematchCandidates().isEmpty())
        assertTrue(a.hasUnreadable())
        a.replacePacks(listOf(first, shadow))
        assertEquals(0x123456, a.dictionary.named("qzx빛")!!.entry.rgb and 0xFFFFFF)
        a.reloadMemory()
        assertEquals(listOf("#123456"), dao.getAllBlocking().filter { it.word == "qzx빛" }.map { it.colorCode.uppercase() })
    }

    /** 관리 화면의 지우기는 지우기 직전에 다시 읽는다 — 그새 읽히는 사전은 지우지 않는다. */
    @Test fun deleteUnreadableKeepsAPackThatReadsAgain() = runBlocking {
        device().mergePacks(listOf(mine))
        val folder = folders.last()
        val file = File(folder, mine.id + ".tsv.gz")
        val good = file.readBytes()
        breakFile(folder, mine)
        val a = ColorPackRepository(context, null, folder)
        assertEquals(listOf(mine.id), a.unreadableImportedIds())
        file.writeBytes(good)
        assertEquals(false, a.deleteUnreadable(mine.id))
        assertTrue(a.unreadableImportedIds().isEmpty())
        assertEquals(listOf("내 사전"), a.importedPacks().map { it.name })
        breakFile(folder, mine)
        val b = ColorPackRepository(context, null, folder)
        assertEquals(true, b.deleteUnreadable(mine.id))
        assertTrue(b.unreadableImportedIds().isEmpty())
        assertTrue(b.importedPacks().isEmpty())
    }

    /** '사전 가져오기'는 깨진 사전을 건드리지 않고 세며, 파일이 없는 사전은 채운다. */
    @Test fun dictionaryImportSkipsBrokenAndFillsMissing() = runBlocking {
        val other = pack("다른 사전", "잿빛" to "#808080")
        val a = device().apply { mergePacks(listOf(mine, other)) }
        device().mergePacks(listOf(mine, other))
        val folder = folders.last()
        breakFile(folder, mine)
        File(folder, other.id + ".tsv.gz").delete()
        val b = ColorPackRepository(context, null, folder)
        val file = File.createTempFile("color-pack-dict", ".xlsx", context.cacheDir)
        try {
            exported(a).use { wb ->
                for (i in wb.numberOfSheets - 1 downTo 0) if (wb.getSheetName(i) != ColorPackSheet.SHEET_NAME) wb.removeSheetAt(i)
                file.outputStream().use { wb.write(it) }
            }
            val summary = b.importWorkbook(file)
            assertEquals(1, summary.unreadable)
            assertEquals(listOf("다른 사전"), b.importedPacks().map { it.name })
            assertEquals(listOf(mine.id), b.unreadableImportedIds())
        } finally { file.delete() }
    }

    /** 미리보기 — 파일이 없는 사전은 늘 채우므로 '갱신', 더하기만 할 깨진 사전은 '그대로'. */
    @Test fun thePreviewCountsMissingAndHeldPacks() = runBlocking {
        val other = pack("다른 사전", "잿빛" to "#808080")
        val a = device().apply { mergePacks(listOf(mine, other)) }
        device().mergePacks(listOf(mine, other))
        val folder = folders.last()
        breakFile(folder, mine)
        File(folder, other.id + ".tsv.gz").delete()
        val b = ColorPackRepository(context, null, folder)
        val wb = exported(a) { book ->
            val sheet = book.getSheet(ColorPackSheet.SHEET_NAME)
            val category = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.CATEGORY }.columnIndex
            val hex = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.HEX }.columnIndex
            val korean = sheet.getRow(0).first { it.stringCellValue == ColorPackImporter.KOREAN }.columnIndex
            sheet.createRow(sheet.lastRowNum + 1).apply {
                createCell(category).setCellValue("")
                createCell(korean).setCellValue("떠돌이빛")
                createCell(hex).setCellValue("#010203")
            }
        }
        val p = preview(b, wb)!!
        assertEquals(0, p.newCount)
        assertEquals(1, p.updateCount)
        assertEquals(1, p.unchangedCount)
        assertEquals(2, p.existingTotal)
        val result = import(b, wb, ImportStrategy.OVERWRITE)
        assertEquals(1, result.warnings.count { it.contains("파일이 없던 색 사전 1개") })
        assertEquals(1, result.warnings.count { it.contains("읽지 못한 행이 있어 되살리지 않았습니다") })
    }
}
