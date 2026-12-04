package com.novelcharacter.app.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.novelcharacter.app.data.model.CharacterColorOverride
import kotlinx.coroutines.flow.Flow

/**
 * 캐릭터의 색 짝 DAO — 설계 `docs/color_owner_override_design_2026-12.md` 3장.
 * [CharacterColorOverrideDao] · [NovelColorOverrideDao] · [EventColorOverrideDao]는 **같은 모양**이고
 * 주인 열 이름만 다르다. 하나를 고치면 셋을 함께 고칠 것.
 *
 * 여러 주인을 한 번에 읽는 `IN` 쿼리는 호출부가 `SqlInChunks`를 지날 것(R-54).
 */
@Dao
interface CharacterColorOverrideDao {

    /** 한 주인의 짝 전부 — 상세 화면·편집 폼이 관측한다(설계 5-1: 짝만 바뀌어도 화면이 다시 읽는다). */
    @Query("SELECT * FROM character_color_overrides WHERE characterId = :ownerId")
    fun observeByOwner(ownerId: Long): Flow<List<CharacterColorOverride>>

    @Query("SELECT * FROM character_color_overrides WHERE characterId = :ownerId")
    suspend fun getByOwner(ownerId: Long): List<CharacterColorOverride>

    @Query("SELECT * FROM character_color_overrides WHERE characterId IN (:ownerIds)")
    suspend fun getByOwners(ownerIds: List<Long>): List<CharacterColorOverride>

    /** 한 필드를 가리키는 짝 전부(쉬는 짝 포함) — 통계·검색·필드 삭제 스냅샷용. */
    @Query("SELECT * FROM character_color_overrides WHERE fieldDefinitionId = :fieldDefId")
    suspend fun getByField(fieldDefId: Long): List<CharacterColorOverride>

    @Query("SELECT * FROM character_color_overrides WHERE fieldDefinitionId IN (:fieldDefIds)")
    suspend fun getByFields(fieldDefIds: List<Long>): List<CharacterColorOverride>

    @Query("SELECT * FROM character_color_overrides")
    suspend fun getAll(): List<CharacterColorOverride>

    @Query(
        """SELECT * FROM character_color_overrides
           WHERE characterId = :ownerId AND fieldDefinitionId = :fieldDefId AND slot = :slot AND wordKey = :wordKey"""
    )
    suspend fun get(ownerId: Long, fieldDefId: Long, slot: String, wordKey: String): CharacterColorOverride?

    /** 넣기·바꾸기 — 유일 색인 (주인, 필드, 칸, 말 키)가 겹치면 그 행을 바꾼다. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: CharacterColorOverride): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(rows: List<CharacterColorOverride>)

    @Query(
        """DELETE FROM character_color_overrides
           WHERE characterId = :ownerId AND fieldDefinitionId = :fieldDefId AND slot = :slot AND wordKey = :wordKey"""
    )
    suspend fun delete(ownerId: Long, fieldDefId: Long, slot: String, wordKey: String): Int

    @Query("DELETE FROM character_color_overrides WHERE characterId = :ownerId AND fieldDefinitionId = :fieldDefId")
    suspend fun deleteByOwnerAndField(ownerId: Long, fieldDefId: Long): Int

    @Query("SELECT COUNT(*) FROM character_color_overrides")
    suspend fun count(): Int
}
