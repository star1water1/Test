package com.novelcharacter.app.data.model

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "character_relationships",
    foreignKeys = [
        ForeignKey(
            entity = Character::class,
            parentColumns = ["id"],
            childColumns = ["characterId1"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Character::class,
            parentColumns = ["id"],
            childColumns = ["characterId2"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = Faction::class,
            parentColumns = ["id"],
            childColumns = ["factionId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index("characterId1"), Index("characterId2"), Index("createdAt"),
        Index(value = ["characterId1", "characterId2", "relationshipType"], unique = true),
        Index(value = ["displayOrder", "createdAt"]),
        Index("factionId"),
        Index(value = ["code"], unique = true)
    ]
)
data class CharacterRelationship(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val characterId1: Long,
    val characterId2: Long,
    val relationshipType: String,
    val description: String = "",
    val intensity: Int = 5,              // 1~10 관계 강도 (그래프 선 굵기)
    val isBidirectional: Boolean = true, // false이면 단방향 (characterId1 → characterId2)
    val displayOrder: Int = 0,           // 드래그앤드롭 정렬용
    /**
     * 왕복 안정 식별자. 관계의 자연키는 (캐릭터1, 캐릭터2, 관계 유형)이라 엑셀에서 유형을 고치면
     * rename인지 신규인지 구별할 수 없었다 — 이 코드가 있으면 유형을 바꿔도 같은 관계로 인식한다.
     * v41 이전 행은 마이그레이션에서 백필하므로 실제로 null인 행은 없다(엔티티는 사건·상태변화와
     * 동일하게 nullable로 두어 ALTER TABLE ADD COLUMN 경로를 그대로 쓴다).
     */
    val code: String? = generateEntityCode(),
    val createdAt: Long = System.currentTimeMillis(),
    val factionId: Long? = null,         // null=수동 관계, 값 있으면 해당 세력의 자동 관계
    /**
     * **캐릭터1이 캐릭터2를 부르는 호칭** (2026.11.29 사용자 요청). 예: 사촌 사이에서 한쪽은
     * `외사촌`, 다른 쪽은 `고종사촌`이라 부른다 — 그 둘을 한 행에 각자 담는다.
     *
     * ## 이름에 **말하는 쪽**을 담는 이유
     * `label1`로 두면 *"캐릭터1을 부르는 말"*로도 읽힌다. 한 번 뒤집히면 왕복 양쪽이 서로의
     * 호칭을 바꿔 쓴 채 저장되고, **그 어긋남은 아무 신호도 내지 않는다**(R-20이 라벨을
     * 매칭 키로 쓰지 말라 한 것과 같은 부류의 사고 — 읽는 사람이 뜻을 추측하는 자리).
     *
     * ## nullable인 것은 규약이다 (R-2)
     * 이 엔티티는 Gson 스냅샷(휴지통·월드패키지)에 그대로 실린다. 옛 스냅샷에는 이 키가 없고,
     * non-null로 선언하면 Gson이 **null을 주입**해 이후 비교가 전부 어긋난다. `code`가 같은
     * 이유로 nullable이며, 그래서 마이그레이션도 `ALTER TABLE ADD COLUMN` 한 줄로 끝난다.
     *
     * 비어 있는 것은 *호칭이 없다*는 뜻이고, [isBidirectional]과는 **독립이다** — 단방향
     * 관계도 상대가 나를 부르는 말을 가질 수 있다.
     */
    val labelFrom1: String? = null,
    /** **캐릭터2가 캐릭터1을 부르는 호칭.** 규약은 [labelFrom1]과 같다. */
    val labelFrom2: String? = null
) {
    companion object {
        /** @deprecated 세계관별 커스텀 관계 유형을 사용하세요: Universe.getRelationshipTypes() */
        val TYPES = Universe.DEFAULT_RELATIONSHIP_TYPES
    }
}

/**
 * `character_relationships`의 **호칭 짝 집계 한 줄** (2026.11.29) —
 * [com.novelcharacter.app.data.dao.CharacterRelationshipDao.getLabelPairsInUse]의 투영이다.
 *
 * 양쪽이 nullable인 것은 표의 모양 그대로다(한쪽만 적은 관계가 허용된다 — 그쪽 KDoc).
 * 빈 글자로 접는 것은 읽는 쪽의 몫이고, 그 판정은
 * [com.novelcharacter.app.util.RelationshipLabels]가 든다.
 */
data class RelationshipLabelPairRow(
    val labelA: String?,
    val labelB: String?,
    val useCount: Int
)
