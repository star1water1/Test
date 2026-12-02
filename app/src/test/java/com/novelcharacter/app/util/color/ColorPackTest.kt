package com.novelcharacter.app.util.color

import com.novelcharacter.app.data.model.FieldValueEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream

class ColorPackTest {
    @Test
    fun resolvesFieldLabelsBeforeBundledAndImportedNames() {
        val bundled = ColorPack("bundled", "Bundled", "", listOf(ColorEntry(0xAA0000, "HarborTint")))
        val imported = ColorPack("imported", "Imported", "", listOf(
            ColorEntry(0x0000AA, "HarborTint"), ColorEntry(0xD4E5EF, "ImportedTint")
        ))
        val dictionary = ColorDictionary(listOf(bundled, imported))
        val entry = FieldValueEntry(fieldDefinitionId = 1, value = "#2E5A9C", displayLabel = "HarborTint")
        val resolveName = ColorNames.resolver(listOf(entry), dictionary)
        assertEquals(0x2E5A9C, (ColorValue.parse(" harbortint ", resolveName) as ColorValue.Approximate).rgb)
        assertEquals(0xD4E5EF, (ColorValue.parse("ImportedTint", resolveName) as ColorValue.Approximate).rgb)
        assertEquals(0xAA0000, ColorNames.resolver(emptyList(), dictionary)("HarborTint"))
        assertEquals(ColorValue.Unreadable("UnknownTint"), ColorValue.parse("UnknownTint", resolveName))
    }

    @Test
    fun variantGridKeepsEmptyPositionsAndWrapsHueAcrossZero() {
        val black = ColorEntry(0x000000, "검정")
        val white = ColorEntry(0xffffff, "흰색")
        val dictionary = ColorDictionary(listOf(ColorPack("test", "Test", "", listOf(black, white))))
        val grid = dictionary.variants(ColorFamily.NEUTRAL)
        assertEquals(25, grid.size)
        assertEquals(black, grid[20]?.entry)
        assertEquals(white, grid[0]?.entry)
        assertNull(grid[1])
        assertNull(dictionary.familyHueRange(ColorFamily.NEUTRAL))
        assertEquals(-2.0, ColorDictionary.hueOffset(359.0, 1.0), 0.001)
        assertEquals(2.0, ColorDictionary.hueOffset(1.0, 359.0), 0.001)
    }

    @Test
    fun readsByHeadersAndKeepsSameNamedColors() {
        val headers = mapOf(8 to "HEX", 4 to "분류", 2 to "한국어 이름", 1 to "계열", 9 to "명칭의 뜻")
        val table = requireNotNull(ColorPackImporter.Table.fromHeader(headers))
        table.add(mapOf(8 to "#FF0000", 4 to "CSS", 2 to "빨강", 9 to "탭\t줄바꿈\n역슬래시\\"))
        table.add(mapOf(8 to "#AA0000", 4 to "CSS", 2 to "빨강"))
        table.add(mapOf(8 to "#00FF00", 4 to "팬톤 FHI TCX", 2 to "초록"))
        table.add(mapOf(4 to "CSS", 2 to "누락"))
        assertEquals(1, table.invalidRows)
        val packs = table.packs(BundledColorPacks::idFor)
        assertEquals(listOf("css"), packs.map { it.id })
        assertEquals(2, ColorDictionary(packs).search("빨강").size)
        val output = ByteArrayOutputStream()
        ColorPackFile.write(output, packs)
        assertEquals(packs, ColorPackFile.read(output.toByteArray().inputStream()))
    }

    @Test
    fun rejectsMissingOrAmbiguousHeaders() {
        assertNull(ColorPackImporter.Table.fromHeader(mapOf(0 to "HEX", 1 to "분류")))
        assertNull(ColorPackImporter.Table.fromHeader(mapOf(
            0 to "HEX", 1 to "분류", 2 to "HEX", 3 to "한국어 이름"
        )))
        assertNotNull(BundledColorPacks.idFor("탱고·확장 UI 색상"))
        assertNull(BundledColorPacks.idFor("macOS 크레용"))
        assertNull(BundledColorPacks.idFor("크레욜라 크레용"))
    }
}
