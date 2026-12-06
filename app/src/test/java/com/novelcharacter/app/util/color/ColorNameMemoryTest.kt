package com.novelcharacter.app.util.color

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 자동 색 기억 — 한번 본 색 유지(설계 docs/color_name_memory_design_2026-12.md). */
class ColorNameMemoryTest {
    private val oldSky = ColorPack("bundled", "Bundled", "", listOf(ColorEntry(0x87CEEB, "하늘색")))
    private val newSky = ColorPack("bundled", "Bundled", "", listOf(ColorEntry(0x6CA6CD, "하늘색")))

    @Test
    fun theFirstAnswerIsKeptWhenTheDictionaryChanges() {
        val stored = ArrayList<ColorNameMemoryBook.Remembered>()
        val book = ColorNameMemoryBook { stored += it }
        assertEquals(0x87CEEB, ColorDictionary(listOf(oldSky), book).named(" 하늘색 ")?.entry?.rgb)
        assertEquals(listOf("하늘색"), stored.map { it.word })
        assertEquals("Bundled", stored.single().source)
        // 업데이트로 기본 묶음이 바뀌어도 같은 말은 처음 본 색이다.
        val updated = ColorDictionary(listOf(newSky), book)
        assertEquals(0x87CEEB, updated.named("하늘색")?.entry?.rgb)
        assertEquals(0x6CA6CD, updated.liveNamed("하늘색")?.entry?.rgb)
        assertEquals(1, stored.size)
    }

    /** 보지 않는 자리(가져오기 검사)의 조회 — 기억을 읽되 새로 쓰지 않는다. */
    @Test
    fun peekingReadsTheMemoryButNeverWritesIt() {
        val stored = ArrayList<ColorNameMemoryBook.Remembered>()
        val book = ColorNameMemoryBook { stored += it }
        assertEquals(0x87CEEB, ColorDictionary(listOf(oldSky), book).peekNamed("하늘색")?.entry?.rgb)
        assertEquals(0, stored.size)
        assertNull(book.get("하늘색"))
        ColorDictionary(listOf(oldSky), book).named("하늘색")
        assertEquals(0x87CEEB, ColorDictionary(listOf(newSky), book).peekNamed("하늘색")?.entry?.rgb)
        assertEquals(1, stored.size)
    }

    @Test
    fun aRememberedWordSurvivesItsPackDisappearing() {
        val book = ColorNameMemoryBook()
        val imported = ColorPack("imported-1", "Mine", "", listOf(ColorEntry(0x123456, "물빛")))
        ColorDictionary(listOf(oldSky, imported), book).named("물빛")
        val withoutPack = ColorDictionary(listOf(oldSky), book)
        val match = withoutPack.named("물빛")
        assertEquals(0x123456, match?.entry?.rgb)
        assertSame(ColorDictionary.REMEMBERED_PACK, match?.pack)
        assertNull(withoutPack.liveNamed("물빛"))
    }

    @Test
    fun theSameColorKeepsTheDictionaryEntry() {
        val book = ColorNameMemoryBook()
        val dictionary = ColorDictionary(listOf(oldSky), book)
        dictionary.named("하늘색")
        assertSame(oldSky, dictionary.named("하늘색")?.pack)
    }

    @Test
    fun aNarrowedLookupReadsMemoryButDoesNotWriteIt() {
        val stored = ArrayList<ColorNameMemoryBook.Remembered>()
        val book = ColorNameMemoryBook { stored += it }
        val dictionary = ColorDictionary(listOf(oldSky), book)
        assertEquals(0x87CEEB, dictionary.named("하늘색", setOf("bundled"))?.entry?.rgb)
        assertEquals(emptyList<ColorNameMemoryBook.Remembered>(), stored)
        dictionary.named("하늘색")
        // 좁혀서 물어도(묶음 지우기 영향 계산) 기억한 색이다 — 그 묶음을 빼도 바뀌지 않는다.
        assertEquals(0x87CEEB, dictionary.named("하늘색", emptySet())?.entry?.rgb)
    }

    @Test
    fun unknownWordsAreNotRemembered() {
        val stored = ArrayList<ColorNameMemoryBook.Remembered>()
        val dictionary = ColorDictionary(listOf(oldSky), ColorNameMemoryBook { stored += it })
        assertNull(dictionary.named("없는색"))
        assertNull(dictionary.named("   "))
        assertEquals(0, stored.size)
    }

    @Test
    fun parsingThroughTheResolverRemembersTheBaseOfAModifiedWord() {
        val book = ColorNameMemoryBook()
        val resolve = ColorNames.resolver(emptyList(), ColorDictionary(listOf(oldSky), book))
        val before = ColorValue.parse("짙은 하늘색", resolve) as ColorValue.Approximate
        val after = ColorValue.parse("짙은 하늘색", ColorNames.resolver(emptyList(), ColorDictionary(listOf(newSky), book)))
        assertEquals(before, after)
        assertEquals(setOf("하늘색"), book.snapshot().mapTo(HashSet()) { it.word })
    }

    @Test
    fun overrideAndReplaceAllAreTheOnlyWaysToChangeAMemory() {
        val stored = ArrayList<ColorNameMemoryBook.Remembered>()
        val book = ColorNameMemoryBook { stored += it }
        book.remember("하늘색", 0x87CEEB, "Bundled", now = 1)
        assertEquals(0x87CEEB, book.remember("하늘색", 0x000000, "Other", now = 2)?.rgb)
        assertEquals(1, stored.size)
        book.override(listOf(ColorNameMemoryBook.Remembered("하늘색", 0x6CA6CD, "Bundled", 3)))
        assertEquals(0x6CA6CD, book.get("하늘색")?.rgb)
        book.replaceAll(listOf(ColorNameMemoryBook.Remembered("물빛", 0x123456, "Mine", 4)))
        assertNull(book.get("하늘색"))
        assertEquals(0x123456, book.get("물빛")?.rgb)
        assertEquals(1, stored.size)
    }
}
