package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.SemanticRole

/**
 * 의미 역할이 붙은 필드를 **같은 계열 필드 바로 뒤**에 세운다.
 *
 * **왜 있나 (노트20 실기기 2026.12.04).** 기본 필드 심기는 새 필드를 *그 세계관 필드의 맨 뒤*
 * (`최댓값 + 1`)에 붙인다. '사망 기준 나이'는 그래서 기본 정보 그룹 끝 — 성별·종족·키·신체
 * 사이즈·이름 해설 뒤 — 에 섰고, 짝인 **사망연도와 화면 하나만큼 떨어졌다.** 사망연도를 적고
 * 그 결과로 채워진 나이를 보려면 스크롤해 내려가야 했다.
 *
 * 계열은 [SemanticRole.linkedKey]다 — 같은 시스템 필드(`__death`)에 붙는 역할들이 한 묶음이다
 * (사망연도 · 사망 기준 나이). 표식 전용 역할([SemanticRole.GENDER])은 계열이 없어 여기에
 * 걸리지 않는다. 짝을 **이름으로 찾지 않는다**(R-20) — 사용자가 역할을 단 필드만 본다.
 *
 * 그룹이 다르면 옮기지 않는다: 사용자가 사망연도를 다른 그룹에 두었다면 그 배치는 사용자의
 * 것이고, 남의 그룹 한가운데로 끼어드는 것은 맨 끝보다 나쁘다.
 */
object CompanionPlacement {

    /**
     * [config]의 역할과 같은 계열이면서 같은 [groupName]에 있는 필드 중 **가장 뒤의 것**.
     *
     * @param fields 같은 종류(entityType)의 필드들
     * @param exclude 자기 자신(이미 있는 필드를 옮길 때)
     */
    fun anchor(
        config: String,
        groupName: String,
        fields: List<FieldDefinition>,
        exclude: Long? = null
    ): FieldDefinition? {
        val role = SemanticRole.fromConfig(config) ?: return null
        val family = role.linkedKey
        if (family.isEmpty()) return null
        return fields
            .filter { it.id != exclude && it.groupName == groupName }
            .filter { other ->
                val otherRole = SemanticRole.fromConfig(other.config)
                otherRole != null && otherRole != role && otherRole.linkedKey == family
            }
            .maxWithOrNull(ORDER)
    }

    /**
     * 새 필드를 [anchor] 바로 뒤에 넣을 자리를 낸다.
     *
     * @return 새 필드의 순서와, 한 칸씩 밀려야 하는 필드들(바뀐 행만)
     */
    fun makeRoomAfter(anchor: FieldDefinition, fields: List<FieldDefinition>): Pair<Int, List<FieldDefinition>> {
        val at = anchor.displayOrder + 1
        val shifted = fields
            .filter { it.id != anchor.id && it.displayOrder >= at }
            .map { it.copy(displayOrder = it.displayOrder + 1) }
        return at to shifted
    }

    /**
     * 이미 있는 [field]를 [anchor] 바로 뒤로 옮긴다 — 둘 사이의 필드들이 한 칸씩 당겨지거나 밀린다.
     *
     * 순서 값에 겹침·빈칸이 있어도 맞게 돌도록 **목록으로 옮긴 뒤 원래 순서 값들을 그대로 다시
     * 나눠 준다** — 쓰는 값의 집합이 같으니 이 둘 바깥의 필드는 바뀌지 않는다.
     *
     * @return 순서가 바뀐 행만. 이미 그 자리면 빈 목록
     */
    fun moveAfter(field: FieldDefinition, anchor: FieldDefinition, fields: List<FieldDefinition>): List<FieldDefinition> {
        val sorted = fields.sortedWith(ORDER)
        val from = sorted.indexOfFirst { it.id == field.id }
        val anchorAt = sorted.indexOfFirst { it.id == anchor.id }
        if (from < 0 || anchorAt < 0 || from == anchorAt + 1) return emptyList()
        val moved = sorted.toMutableList()
        val row = moved.removeAt(from)
        moved.add(moved.indexOfFirst { it.id == anchor.id } + 1, row)
        val orders = sorted.map { it.displayOrder }
        return moved.mapIndexedNotNull { i, f ->
            if (f.displayOrder == orders[i]) null else f.copy(displayOrder = orders[i])
        }
    }

    /**
     * **심긴 자리에 그대로 있는** [field]만 짝 뒤로 옮긴다 — 이미 심어 버린 설치본을 1회 바로잡는 쪽.
     *
     * 심기는 필드를 맨 뒤에 붙였으므로 *그룹의 마지막*이면 아직 그 자리다. 마지막이 아니면
     * 사용자가 옮겼거나 뒤에 다른 필드를 넣은 것이고, 그 배치는 사용자의 것이라 건드리지 않는다.
     *
     * @param fields 같은 세계관·같은 종류의 필드 전부([field] 포함)
     * @return 순서가 바뀐 행만. 옮기지 않으면 빈 목록
     */
    fun relocateIfTrailing(field: FieldDefinition, fields: List<FieldDefinition>): List<FieldDefinition> {
        val group = fields.filter { it.groupName == field.groupName }
        if (group.maxWithOrNull(ORDER)?.id != field.id) return emptyList()
        val anchor = anchor(field.config, field.groupName, fields, exclude = field.id) ?: return emptyList()
        return moveAfter(field, anchor, fields)
    }

    /** 화면과 같은 순서 — 순서 값, 같으면 먼저 만든 것(id). */
    private val ORDER = compareBy<FieldDefinition>({ it.displayOrder }, { it.id })
}
