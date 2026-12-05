package com.novelcharacter.app.data.database

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterColorOverride
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldFilter
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.util.FieldFilterHelper
import com.novelcharacter.app.util.color.ColorAnalytics
import com.novelcharacter.app.util.color.ColorFamily
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 3a — 색 검색이 캐릭터의 색을 먼저 본다(설계 docs/color_owner_override_design_2026-12.md 5장).
 */
@RunWith(AndroidJUnit4::class)
class ColorOverrideReadTest {
    private lateinit var db: AppDatabase

    @Before fun setup() = runBlocking {
        db = Room.inMemoryDatabaseBuilder(
            InstrumentationRegistry.getInstrumentation().targetContext, AppDatabase::class.java
        ).build()
        db.universeDao().insert(Universe(id = 1, name = "World", code = "world"))
        db.novelDao().insert(Novel(id = 10, title = "Book", universeId = 1, code = "book"))
        db.fieldDefinitionDao().insert(
            FieldDefinition(id = 30, universeId = 1, key = "hair", name = "hair", type = FieldType.COLOR.name)
        )
        for ((id, name) in listOf(100L to "Ann", 101L to "Bob")) {
            db.characterDao().insert(Character(id = id, name = name, novelId = 10, code = name.lowercase()))
            db.characterFieldValueDao().insert(CharacterFieldValue(characterId = id, fieldDefinitionId = 30, value = "Harbor Skylight"))
        }
        // Ann만 이 말에 파랑을 붙였다 — 사전에 없는 말이라 Bob의 값은 읽을 수 없다.
        db.characterColorOverrideDao().upsert(
            CharacterColorOverride(characterId = 100, fieldDefinitionId = 30, wordKey = "Harbor Skylight", word = "Harbor Skylight", colorCode = "#2E5A9C")
        )
        Unit
    }

    @After fun close() = db.close()

    @Test fun familyFilterFollowsTheCharactersOwnColor() = runBlocking {
        val filter = FieldFilter(30, "hair", listOf(ColorFamily.BLUE.name), ColorAnalytics.FILTER_FAMILY)
        val found = FieldFilterHelper.applyFieldFilters(
            db.characterFieldValueDao(), db.fieldDefinitionDao(), db.fieldValueEntryDao(), listOf(filter),
            db.characterColorOverrideDao()
        )
        assertEquals(setOf(100L), found)
        // 짝 표를 넘기지 않는 옛 호출은 종전 그대로(아무도 안 걸린다).
        val legacy = FieldFilterHelper.applyFieldFilters(
            db.characterFieldValueDao(), db.fieldDefinitionDao(), db.fieldValueEntryDao(), listOf(filter)
        )
        assertEquals(emptySet<Long>(), legacy)
    }

    /** 3c — 값 상세가 이 말에 따로 색을 붙인 주인을 이름과 함께 보이고, 하나씩 지운다(설계 6-3). */
    @Test fun valueDetailListsAndDeletesOwnerColors() = runBlocking {
        val library = com.novelcharacter.app.data.repository.FieldValueLibraryRepository(db)
        val fd = db.fieldDefinitionDao().getFieldById(30)!!
        val items = library.ownerColorsForWord(fd, " Harbor Skylight ")
        assertEquals(listOf("Ann"), items.map { it.ownerName })
        assertEquals("#2E5A9C", items.single().colorCode)
        library.deleteOwnerColor(fd, items.single())
        assertEquals(0, db.characterColorOverrideDao().count())
        assertEquals(emptyList<Any>(), library.ownerColorsForWord(fd, "Harbor Skylight"))
    }
}
