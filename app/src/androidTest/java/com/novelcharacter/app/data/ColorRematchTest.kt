package com.novelcharacter.app.data

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.ColorNameMemory
import com.novelcharacter.app.data.repository.ColorPackRepository
import com.novelcharacter.app.util.color.ColorNameMemoryBook
import com.novelcharacter.app.util.color.ColorValue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** 다시 맞추기는 사용자가 엑셀에서 정한 색('직접 정함')을 사전 색으로 되돌리지 않는다(설계 color_name_memory 4장). */
@RunWith(AndroidJUnit4::class)
class ColorRematchTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private lateinit var db: AppDatabase

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
    }

    @After fun close() = db.close()

    @Test fun rematchSkipsUserSetWords() = runBlocking {
        // 기본 묶음의 말 둘을 사전과 다른 색으로 기억시킨다 — 하나는 자동, 하나는 직접 정함.
        val (auto, user) = ColorPackRepository(context).dictionary.packs.first().entries
            .map { it.name }.filter { it.isNotBlank() }.distinctBy { ColorNameMemoryBook.key(it) }.take(2)
        val dao = db.colorNameMemoryDao()
        val odd = ColorValue.format(0x010203)
        dao.upsertAll(listOf(
            ColorNameMemory(ColorNameMemoryBook.key(auto), auto, odd, "Bundled", 1L),
            ColorNameMemory(ColorNameMemoryBook.key(user), user, odd, ColorNameMemoryBook.USER_SOURCE, 1L)
        ))
        val repository = ColorPackRepository(context, dao)
        val words = repository.rematchCandidates().map { it.word }
        assertTrue(auto in words)
        assertTrue(user !in words)
        // 다시 맞춰도 직접 정한 색은 그대로다.
        assertTrue(repository.applyRematch(repository.rematchCandidates()))
        assertEquals(odd, dao.getAll().single { it.word == user }.colorCode)
    }
}
