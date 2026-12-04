package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.DefaultFieldTemplate
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 의미 역할 필드를 짝 바로 뒤에 세운다 — 노트20 실기기(2026.12.04)의 모양을 잠근다:
 * '사망 기준 나이'가 기본 정보 그룹 끝(성별·종족·키·신체 사이즈·이름 해설 뒤)에 심겨 사망연도와 떨어졌다.
 */
class CompanionPlacementTest {

    private val deathYear = """{"semanticRole":"death_year"}"""
    private val deathAge = DeathAgeDefaultField.CONFIG

    private fun field(
        id: Long,
        key: String,
        order: Int,
        config: String = "{}",
        group: String = "기본 정보",
        name: String = key,
        entityType: String = FieldDefinition.ENTITY_CHARACTER
    ) = FieldDefinition(
        id = id, universeId = 1, key = key, name = name, type = FieldType.TEXT.name,
        config = config, groupName = group, displayOrder = order, entityType = entityType
    )

    /** 실기기 세계관의 기본 정보 그룹 모양. */
    private fun basicInfo() = listOf(
        field(1, "age", 0),
        field(2, "birth_date", 1),
        field(3, "death_year", 2, deathYear),
        field(4, "alive", 3),
        field(5, "gender", 4),
        field(6, "race", 5),
        field(7, "job", 6, group = "직업/소속"),
        field(8, "name_note", 7)
    )

    private fun template(config: String = deathAge, group: String = DeathAgeDefaultField.GROUP) =
        DeathAgeDefaultField.template().copy(config = config, groupName = group, code = "DFT-DA")

    private fun plant(t: DefaultFieldTemplate, fields: List<FieldDefinition>) =
        DefaultFieldPlan.planPlant(t, listOf(DefaultFieldPlan.Target(1, "세계", fields)))

    @Test fun 짝이_같은_그룹에_있으면_그_바로_뒤에_심고_뒤를_한_칸씩_민다() {
        val plan = plant(template(), basicInfo())
        assertEquals(3, plan.plants.single().nextOrder)
        val writes = DefaultFieldPlan.resolvePlant(template(), plan)
        assertEquals(3, writes.inserts.single().displayOrder)
        // 생존 여부(3)부터 뒤가 한 칸씩 — 다른 그룹(직업)도 순서 값이 겹치지 않게 함께 민다.
        assertEquals(
            mapOf(4L to 4, 5L to 5, 6L to 6, 7L to 7, 8L to 8),
            writes.reorders.associate { it.id to it.displayOrder }
        )
    }

    @Test fun 자리_밀기는_연결_수에_섞이지_않는다() {
        val writes = DefaultFieldPlan.resolvePlant(template(), plant(template(), basicInfo()))
        assertTrue("연결 0곳 — 밀린 필드를 '연결'로 세면 거짓이 된다", writes.updates.isEmpty())
    }

    @Test fun 짝이_없거나_다른_그룹이면_종전대로_맨_뒤에_심는다() {
        val noPartner = basicInfo().filter { it.key != "death_year" }
        assertEquals(8, plant(template(), noPartner).plants.single().nextOrder)

        val elsewhere = basicInfo().map { if (it.key == "death_year") it.copy(groupName = "생애") else it }
        val plan = plant(template(), elsewhere)
        assertEquals("남의 그룹 한가운데로 끼어들지 않는다", 8, plan.plants.single().nextOrder)
        assertTrue(plan.plants.single().reorders.isEmpty())
    }

    @Test fun 표식_전용_역할과_역할_없는_템플릿은_짝을_찾지_않는다() {
        assertNull(CompanionPlacement.anchor("""{"semanticRole":"gender"}""", "기본 정보", basicInfo()))
        assertNull(CompanionPlacement.anchor("{}", "기본 정보", basicInfo()))
    }

    @Test fun 사건_필드의_순서는_건드리지_않는다() {
        val fields = basicInfo() + field(20, "place", 3, entityType = FieldDefinition.ENTITY_EVENT)
        val writes = DefaultFieldPlan.resolvePlant(template(), plant(template(), fields))
        assertTrue(writes.reorders.none { it.id == 20L })
    }

    // ── 이미 맨 뒤에 심긴 설치본 바로잡기 ──

    private fun planted(order: Int) =
        field(9, DeathAgeDefaultField.KEY, order, deathAge, name = DeathAgeDefaultField.NAME)

    @Test fun 그룹_끝에_그대로_있으면_짝_바로_뒤로_옮긴다() {
        val fields = basicInfo() + planted(8)
        val updates = CompanionPlacement.relocateIfTrailing(planted(8), fields)
        val after = fields.map { f -> updates.firstOrNull { it.id == f.id } ?: f }.sortedBy { it.displayOrder }
        assertEquals(
            listOf("age", "birth_date", "death_year", "death_age", "alive", "gender", "race", "job", "name_note"),
            after.map { it.key }
        )
        // 쓰는 순서 값의 집합은 그대로 — 짝 앞의 필드는 바뀌지 않는다.
        assertEquals(fields.map { it.displayOrder }.sorted(), after.map { it.displayOrder })
        assertTrue(updates.none { it.id in setOf(1L, 2L, 3L) })
    }

    @Test fun 옮긴_뒤에는_다시_옮기지_않는다() {
        val fields = basicInfo() + planted(8)
        val updates = CompanionPlacement.relocateIfTrailing(planted(8), fields)
        val after = fields.map { f -> updates.firstOrNull { it.id == f.id } ?: f }
        val moved = after.first { it.id == 9L }
        assertTrue(CompanionPlacement.relocateIfTrailing(moved, after).isEmpty())
    }

    @Test fun 사용자가_옮겼거나_뒤에_필드를_더했으면_건드리지_않는다() {
        // 사용자가 성별 뒤로 옮겨 둔 경우
        val userMoved = basicInfo().map { if (it.displayOrder >= 5) it.copy(displayOrder = it.displayOrder + 1) else it } +
            planted(5)
        assertTrue(CompanionPlacement.relocateIfTrailing(planted(5), userMoved).isEmpty())
        // 심은 뒤 같은 그룹에 필드를 더한 경우
        val added = basicInfo() + planted(8) + field(10, "scar", 9)
        assertTrue(CompanionPlacement.relocateIfTrailing(planted(8), added).isEmpty())
    }

    @Test fun 순서_값이_겹치거나_비어도_짝_바로_뒤에_선다() {
        val fields = listOf(
            field(1, "age", 0),
            field(3, "death_year", 5, deathYear),
            field(4, "alive", 5),
            field(5, "gender", 9)
        ) + planted(12)
        val updates = CompanionPlacement.relocateIfTrailing(planted(12), fields)
        val after = fields.map { f -> updates.firstOrNull { it.id == f.id } ?: f }
            .sortedWith(compareBy({ it.displayOrder }, { it.id }))
        assertEquals(listOf("age", "death_year", "death_age", "alive", "gender"), after.map { it.key })
    }
}
