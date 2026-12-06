package com.novelcharacter.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.novelcharacter.app.data.model.ColorNameMemory

/**
 * 자동 색 기억 DAO — 설계 `docs/color_name_memory_design_2026-12.md`.
 *
 * 막는(non-suspend) 함수는 색 사전을 만드는 자리(`ColorPackRepository.dictionary`)와 기억을 쓰는 배경
 * 실행기가 쓴다 — 둘 다 이미 IO 스레드다.
 */
@Dao
interface ColorNameMemoryDao {

    @Query("SELECT * FROM color_name_memory")
    fun getAllBlocking(): List<ColorNameMemory>

    @Query("SELECT * FROM color_name_memory")
    suspend fun getAll(): List<ColorNameMemory>

    /** 처음 본 말만 넣는다 — 이미 있는 말의 색은 바꾸지 않는다(한번 본 색 유지). */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    fun insertIfAbsentBlocking(rows: List<ColorNameMemory>)

    /** 사용자가 고른 바꾸기(다시 맞추기·가져오기) — 같은 말이면 덮는다. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<ColorNameMemory>)

    /** 호출부가 `SqlInChunks`로 나눌 것(R-54). */
    @Query("DELETE FROM color_name_memory WHERE wordKey IN (:keys)")
    suspend fun deleteKeys(keys: List<String>)

    @Query("DELETE FROM color_name_memory")
    suspend fun deleteAll()

    @Query("SELECT COUNT(*) FROM color_name_memory")
    suspend fun count(): Int
}
