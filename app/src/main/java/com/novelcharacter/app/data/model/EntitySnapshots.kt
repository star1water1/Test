package com.novelcharacter.app.data.model

/**
 * 캐릭터 외 엔티티(세계관·작품·세력·사건)의 휴지통 payload (B-1).
 *
 * ## 왜 캐릭터 스냅샷을 흉내내지 않고 따로 두는가
 * 세계관 하나를 지우면 캐릭터 수백 명이 함께 사라지는데, 그 캐릭터는 이미
 * [CharacterSnapshot]으로 개별 보관된다. 세계관 스냅샷이 캐릭터까지 품으면 같은 데이터가
 * 두 벌 남고 복원 시 어느 쪽이 진짜인지 알 수 없다. 그래서 **스냅샷은 겹치지 않고 이어붙는다** —
 * 각 스냅샷은 "그 엔티티가 죽을 때 함께 죽지만 **다른 스냅샷이 담지 않는 것**"만 담고,
 * 같은 삭제 작업(`TrashSnapshot.operationId`)으로 묶여 순서대로 복원된다.
 * 상위를 먼저 되살리면 코드가 되살아나므로 하위 스냅샷의 참조가 R-1 사다리로 다시 이어진다.
 *
 * ## R-2 (Gson 하위호환)
 * `TrashRepository`는 순수 `Gson()`을 쓴다. Gson은 Kotlin 생성자 기본값을 실행하지 않고
 * Unsafe로 객체를 할당하므로 **payload에 없는 필드는 선언이 non-null이어도 런타임에 null이
 * 주입된다.** 그래서 이 파일의 모든 컬렉션·참조 필드는 nullable이고, 읽는 쪽이
 * `?: emptyList()`로 받는다. 앞으로 필드를 추가할 때도 반드시 nullable + 폴백을 지킬 것이며
 * **기존 필드의 타입은 절대 바꾸지 말 것**(구버전 payload의 역직렬화가 깨진다).
 * 계약은 `EntitySnapshotPayloadTest`가 고정한다.
 */

/**
 * 캐릭터 외 스냅샷이 공유하는 안정 식별자 묶음 (R-1).
 *
 * [SnapshotRefs]와 같은 규약이다 — **코드(자연키)가 대상을 정하고 DB id는 확인 수단**이며,
 * 해석은 같은 사다리([com.novelcharacter.app.data.repository.SnapshotRefResolver])를 쓴다.
 * 캐릭터용과 클래스를 나눈 이유는 담는 참조 종류가 달라서다(캐릭터는 novelCode 하나지만
 * 여기서는 작품·사건·관계를 여러 건 담는다). 형태는 일부러 동일하게 맞춰 두었다.
 */
data class EntityRefs(
    /** payload 형식 버전. 구버전 payload에는 이 키가 없어 null이 들어온다. */
    val version: Int? = SnapshotRefs.VERSION,
    /** 이 엔티티가 속한 세계관의 코드 (세계관 스냅샷 자신은 universe.code가 곧 그것이라 null) */
    val universeCode: String? = null,
    /** novelId.toString() → novel.code */
    val novels: Map<String, String>? = null,
    /** characterId.toString() → character.code */
    val characters: Map<String, String>? = null,
    /** factionId.toString() → faction.code */
    val factions: Map<String, String>? = null,
    /** eventId.toString() → event.code */
    val events: Map<String, String>? = null,
    /** fieldDefinitionId.toString() → 필드 정의 자연키 (FieldDefinition에는 code가 없다) */
    val fieldDefs: Map<String, FieldDefRef>? = null
)

/**
 * 세계관 스냅샷.
 *
 * 함께 담는 것: 필드 정의(FK CASCADE), 값 라이브러리 엔트리(필드 정의 CASCADE),
 * 그리고 **삭제되지 않는 캐릭터·사건이 갖고 있던 이 세계관 필드의 값**.
 * 마지막 항목이 핵심이다 — 미분류 캐릭터가 보관 중인 값(N2)은 어떤 캐릭터 스냅샷에도
 * 담기지 않으면서 필드 정의 CASCADE로 함께 소멸하므로, 여기서 담지 않으면 조용히 사라진다.
 *
 * 담지 않는 것: 하위 작품·세력·사건·캐릭터 — 각자 자기 스냅샷을 갖고 같은 작업으로 묶인다.
 */
data class UniverseSnapshot(
    val universe: Universe,
    val fieldDefinitions: List<FieldDefinition>? = null,
    val refs: EntityRefs? = null,
    /**
     * 등급 체계 (U-1) — 필드 정의처럼 세계관에 매달려 FK CASCADE로 함께 죽는다.
     * **nullable인 것은 일부러다**(R-2) — 이 키가 없는 구버전 payload를 Gson이 읽을 때
     * non-null 선언이면 null이 주입돼 순회가 NPE로 죽는다. 읽는 쪽이 `orEmpty()`로 받는다.
     */
    val gradeSystems: List<GradeSystem>? = null
)

/**
 * 세계관 스냅샷의 **크기가 자라는 부분**을 담는 이어붙임 행 ([UniverseDataSnapshot]).
 *
 * 값 라이브러리와 고아 필드값은 프로젝트 규모에 따라 무한히 자란다. 한 행에 몰아넣으면
 * payload가 Android CursorWindow 한도(2MB)를 넘겨 **그 백업을 영영 읽지 못한다** —
 * "휴지통에 보관됩니다"라고 안내한 뒤에 말이다. 4-6이 말하는 "복원할 수 없는 것"을
 * 새로운 방식으로 만드는 셈이라, 크기 예산에 맞춰 여러 행으로 쪼갠다.
 *
 * 실제로 도달하는 경로가 있다: 캐릭터를 전부 '작품 미지정'으로 일괄 변경하면(3탭) 그
 * 캐릭터들은 세계관 밖이 되지만 필드값은 세계관 필드를 그대로 가리켜, 세계관 삭제 시
 * 프로젝트 전체의 필드값이 고아로 한 행에 실린다.
 *
 * 세계관 본체보다 **나중에** 복원되므로(restorePriority) 그때는 필드 정의가 이미 있고,
 * 참조는 자연키·코드로 다시 찾는다(R-1).
 */
data class UniverseDataSnapshot(
    /** 이 데이터가 속한 세계관의 코드 — 없으면 붙일 자리를 찾을 수 없다. */
    val universeCode: String? = null,
    val fieldValueEntries: List<FieldValueEntry>? = null,
    /** 이 세계관 필드를 가리키지만 **삭제되지 않는** 캐릭터가 가진 값 */
    val orphanCharacterFieldValues: List<CharacterFieldValue>? = null,
    /** 동상 — 삭제되지 않는 사건이 가진 이 세계관 사건 필드의 값 */
    val orphanEventFieldValues: List<EventFieldValue>? = null,
    /**
     * 동상 — 삭제되지 않는 **작품**이 가진 이 세계관 작품 필드의 값 (확-3).
     * 세계관을 옮긴 작품이 옛 세계관 필드의 값을 보관 중인 경우가 이에 해당한다.
     */
    val orphanNovelFieldValues: List<NovelFieldValue>? = null,
    val refs: EntityRefs? = null,
    /**
     * 살아남는 주인이 이 세계관 필드에 붙여 둔 색(v63) — 값 행이 없는 쉬는 짝도 담는다. 필드 정의
     * CASCADE로 함께 사라지지만 어떤 주인 스냅샷에도 실리지 않기 때문이다. 옛 payload에는 없다(R-2).
     */
    val orphanCharacterColorOverrides: List<CharacterColorOverride>? = null,
    val orphanEventColorOverrides: List<EventColorOverride>? = null,
    val orphanNovelColorOverrides: List<NovelColorOverride>? = null
)

/**
 * 작품 스냅샷.
 *
 * 소속 캐릭터는 각자 캐릭터 스냅샷으로 남는다. 작품이 지워질 때 **사건은 살아남고 연결만**
 * 끊기므로(cross ref CASCADE) 그 연결을 코드로 담아 복원 시 되붙인다.
 * 이 작품을 대표 이미지로 쓰던 세계관의 참조(imageNovelId)도 끊기지만, 세계관 쪽 데이터라
 * 여기서 되살리지 않는다 — 사용자가 다시 지정하면 되고, 잘못 되살리면 오배정이 된다.
 */
data class NovelSnapshot(
    val novel: Novel,
    /** 삭제 시점 이 작품에 연결돼 있던 사건 id (코드는 refs.events에 병기) */
    val linkedEventIds: List<Long>? = null,
    val refs: EntityRefs? = null,
    /**
     * 작품 커스텀 필드값 (확-3). **nullable인 것은 일부러다** — 이 키가 없는 구버전 payload를
     * Gson이 읽을 때 non-null 선언이면 null이 주입돼 이후 순회가 NPE로 죽는다(R-2).
     * 구버전 스냅샷에는 값이 없는 것이 맞으므로 읽는 쪽이 `orEmpty()`로 받는다.
     *
     * 담지 않으면 작품 삭제가 FK CASCADE로 값을 지우고 복원은 되살리지 못한다 —
     * 되살릴 수 없는 삭제는 휴지통이 있다는 약속을 깨는 것이다.
     */
    val fieldValues: List<NovelFieldValue>? = null,
    /**
     * 작품의 색(주인의 색, v63 — 설계 color_owner_override 4장). 값과 같은 생애라 값과 함께 담는다.
     * 옛 payload에는 키가 없다 — 읽는 쪽은 `.orEmpty()`(R-2).
     */
    val colorOverrides: List<NovelColorOverride>? = null,
    val temporalCalendar: TemporalNovelCalendar? = null
)

/**
 * 세력 스냅샷.
 *
 * 세력이 죽으면 소속(FK CASCADE)·세력 간 관계(FK CASCADE)가 함께 죽고,
 * 캐릭터 자동 관계는 삭제 옵션에 따라 **지워지거나(deleteRelationships=true)
 * factionId만 null이 된다(SET_NULL)**. 두 경우는 복원 방법이 다르므로 따로 담는다.
 */
data class FactionSnapshot(
    val faction: Faction,
    val memberships: List<FactionMembership>? = null,
    val factionRelationships: List<FactionRelationship>? = null,
    /** 삭제 옵션이 '자동 관계도 삭제'였을 때 함께 지워진 캐릭터 관계 */
    val autoRelationships: List<CharacterRelationship>? = null,
    /** 위 관계에 매달려 있던 변화 이력 (탈퇴 이력이 여기 있다) */
    val autoRelationshipChanges: List<CharacterRelationshipChange>? = null,
    /**
     * 삭제 옵션이 '관계는 유지'였을 때 factionId만 null이 된 관계의 code.
     * 관계 자체는 살아 있으므로 되살릴 것은 '이 세력의 자동 관계'라는 지정뿐이다.
     */
    val detachedRelationshipCodes: List<String>? = null,
    val refs: EntityRefs? = null
)

/**
 * 사건 스냅샷.
 *
 * 사건이 죽으면 사건 필드값·캐릭터 연결·작품 연결이 CASCADE로 죽고,
 * **관계 변화 이력의 사건 연결은 SET_NULL로 조용히 끊긴다** — 이력 자체는 살아남기 때문에
 * 어떤 캐릭터 스냅샷도 그 손실을 담지 못한다. 그래서 끊긴 이력의 code를 담아 되붙인다.
 */
data class EventSnapshot(
    val event: TimelineEvent,
    val fieldValues: List<EventFieldValue>? = null,
    /** 이 사건에 연결돼 있던 캐릭터 id (코드는 refs.characters에 병기) */
    val characterIds: List<Long>? = null,
    /** 이 사건에 연결돼 있던 작품 id (코드는 refs.novels에 병기) */
    val novelIds: List<Long>? = null,
    /** eventId가 SET_NULL로 끊긴 관계 변화 이력의 code */
    val relationshipChangeCodes: List<String>? = null,
    /**
     * **옛 payload 전용.** 사건 삭제가 참여 인물의 `__birth`/`__death`를 언제나 함께 지우던 때의 몫이다.
     * 파생 필드값은 담겨 있지 않다. 새 payload는 사용자가 고른 인물의 몫만 [lifeInfoEdits]에 담는다.
     */
    val linkedStateChanges: List<CharacterStateChange>? = null,
    /** [characterIds] 중 당사자인지 정한 인물 — id(문자열) → 당사자인가. 없으면 미정이다([EventParticipant]). */
    val subjects: Map<String, Boolean>? = null,
    /** 사건을 지우며 사용자가 함께 지우기로 고른 출생·사망 정보. */
    val lifeInfoEdits: List<LifeInfoEdit>? = null,
    val refs: EntityRefs? = null,
    /** 사건의 색(주인의 색, v63). 필드 참조는 [refs]의 fieldDefs에 값과 함께 싣는다. 옛 payload에는 없다(R-2). */
    val colorOverrides: List<EventColorOverride>? = null
)

/**
 * 등급 체계 하나의 스냅샷 (U-1) — **체계만 개별로 지운 경로 전용**.
 *
 * 세계관 삭제로 함께 사라지는 체계는 [UniverseSnapshot.gradeSystems]가 담는다(겹치지 않는다).
 * 삭제는 참조 필드를 독자 표로 내려앉히므로(실효 표가 남아 필드는 그대로 동작한다), 복원이
 * 되돌려야 하는 것은 체계 본체와 **"삭제 시점에 누가 참조했는가"**다 — 참조 필드의 자연키를
 * 담아, 복원 시 아직 독자 표인 필드만 다시 잇는다(그 사이 다른 체계를 골랐다면 그 선택이 우선).
 */
data class GradeSystemSnapshot(
    val gradeSystem: GradeSystem,
    /** 삭제 시점 이 체계를 참조하던 필드의 자연키(R-1) — 복원이 다시 잇는 대상. */
    val referencingFields: List<FieldDefRef>? = null,
    /** 이 체계가 속한 세계관의 코드 — 없으면 붙일 자리를 찾을 수 없다. */
    val universeCode: String? = null,
    val refs: EntityRefs? = null
)

/**
 * 캐릭터 상태변화 이력 하나의 스냅샷.
 *
 * 상태변화는 캐릭터가 지워질 때는 [CharacterSnapshot]이 통째로 담고, 출생·사망 사건이
 * 지워질 때는 [EventSnapshot.linkedStateChanges]가 담는다. 남아 있던 구멍은 **이력 자체를
 * 하나씩 지우는 경로**(상세 화면의 상태변화 목록)였다 — 그 삭제만 휴지통을 거치지 않아
 * "지운 것은 되돌릴 수 있다"는 약속에서 이 항목만 빠져 있었다.
 *
 * 담는 것은 이력 한 줄과 주인 캐릭터의 코드뿐이다. 파생 필드값(생년·나이·생존 여부)은
 * 담지 않는다 — 사건 복원과 같은 규약이다. 그 사이 사용자가 값을 고쳤을 수 있어 되돌리면
 * 덮어쓰기가 되므로, 되돌리지 않았다는 사실을 복원 결과로 알린다.
 */
data class StateChangeSnapshot(
    val change: CharacterStateChange,
    /** 이 이력이 매달린 캐릭터의 코드 — 없으면 붙일 자리를 찾을 수 없다(R-1). */
    val characterCode: String? = null,
    val refs: EntityRefs? = null
)

/**
 * **필드 정의 덮어쓰기 직전 백업** (B-89) — 삭제 백업이 아니라 [TrashSnapshot.KIND_EDIT_BACKUP]이다.
 *
 * 프리셋·다른 세계관의 정의로 **이미 있는 필드를 덮을 때**만 생긴다. 건너뛴 항목은 바뀐 것이
 * 없어 되돌릴 대상이 아니므로 담지 않는다(④ 사용자 확정).
 *
 * ## 한 작업이 한 행이다
 * 필드 열 개를 한 번에 덮으면 스냅샷도 하나다. 되돌리기는 사용자에게 "그 병합을 물린다"는
 * 한 번의 조작이고, 행을 열 개로 쪼개면 휴지통에서 아홉 개를 되돌리고 하나를 남기는
 * **반쪽 되돌리기**가 만들어진다(R-9가 작업 단위를 세운 것과 같은 이유).
 *
 * ## 담는 것은 정의뿐이다
 * 필드값(`character_field_values` 등)은 담지 않는다 — 덮어쓰기는 **정의만** 바꾸고 값 행은
 * 손대지 않기 때문이다(값은 `fieldDefinitionId`로 매달려 있어 정의를 고쳐도 그대로 있다).
 * 다만 타입이 바뀌면 **값의 해석**이 달라지므로(TEXT 값이 SELECT 목록 밖 값이 되는 식),
 * 되돌리기는 그 해석을 원래대로 되돌린다.
 *
 * ## 자연키로 되돌린다
 * id가 아니라 `(universeCode, entityType, key)`로 대상을 찾는다(R-1). 백업 이후 그 필드가
 * 지워졌다 다시 만들어졌으면 id는 재발급됐고, 옛 id로 덮으면 **남의 필드를 파괴한다.**
 */
data class FieldDefinitionSnapshot(
    /** 덮이기 직전의 정의 전량. 비어 있는 스냅샷은 만들지 않는다. */
    val fields: List<FieldDefinition>? = null,
    /** 이 필드들이 속한 세계관의 코드 — 없으면 되돌릴 자리를 찾을 수 없다(R-1). */
    val universeCode: String? = null,
    /** 덮어쓴 소스의 이름(프리셋·세계관 이름) — 휴지통 목록이 "무엇을 물리는가"를 말한다. */
    val sourceName: String? = null,
    val refs: EntityRefs? = null,
    /**
     * true면 **전역 구역**(무소속 — universeId null)의 백업이다 (B-119 확장).
     *
     * 표식을 따로 두는 이유: 이 스냅샷에서 `universeCode` 없음은 종전부터 **"되돌릴 자리를
     * 잃었다"**를 뜻해 복원이 막힌다(MISSING_UNIVERSE). 전역 백업은 처음부터 세계관이 없는
     * 것이라 그 판정과 갈라야 하는데, code 없음 하나로는 두 경우를 가를 수 없다.
     * 옛 페이로드에는 이 키가 없고 기본값 false라 종전 판정이 그대로 선다.
     */
    val globalScope: Boolean = false,

    /** Changes required when restoring names of existing color slots. Null for older snapshots. */
    val colorSlotRewrites: Map<Long, List<com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite>>? = null,
    /**
     * [colorSlotRewrites]를 만든 칸 이름 바꿈을 되돌리는 짝(지금 이름 → 이전 이름) — 필드 id별. 값을 베껴 둔 자리
     * (기록을 따르는 프로필의 기준값, 작업 되돌리기의 보관값)에는 지금 어떤 값에도 없는 글이 있어, 행의 글만으로는
     * 되돌릴 수 없다. 옛 페이로드에는 없다.
     */
    val colorSlotRenames: Map<Long, Map<String, String>>? = null,

    /**
     * 칸 이름 바꿈에 따라 움직인 주인의 색을 되돌리는 묶음 — 필드 id별(v63, 설계 4-1). [colorSlotRewrites]처럼 **복원 때 쓸
     * 방향**으로 담는다. 옛 페이로드는 null = 짝 변화 없음.
     */
    val colorOverrideSwaps: Map<Long, ColorOverrideSwap>? = null,

    // ── 삭제 갈래(KIND_DELETE) 전용 — 덮어쓰기 백업에서는 전부 비어 있다 (R-2: 전부 nullable) ──

    /**
     * **지워진 정의 그 자체.** 이 칸이 채워져 있으면 복원은 되돌리기가 아니라 **부활**이다.
     *
     * [fields]와 칸을 나눈다: 그쪽은 *"덮이기 직전의 살아 있는 정의"*라 복원이 그것을
     * 다시 덮고, 이쪽은 *"사라진 정의"*라 복원이 새로 심는다 — 처분이 정반대다.
     */
    val deletedField: FieldDefinition? = null,
    /**
     * 함께 담긴 데이터의 규모 — 휴지통 목록이 *"값 N건이 함께 들어 있다"*를 말하는 재료다.
     * 이어붙임 행([com.novelcharacter.app.data.model.TrashSnapshot.TYPE_FIELD_DATA])을
     * 세어 보라고 할 수는 없다(일일이 확인해야 아는 데이터를 만들지 않는다 — 원칙 04).
     */
    val deletedValueCount: Int = 0,
    val deletedEntryCount: Int = 0,
    val deletedStateChangeCount: Int = 0
)

/**
 * 지워진 필드가 들고 있던 데이터의 이어붙임 행 (TYPE_FIELD_DATA).
 *
 * 크기 예산([com.novelcharacter.app.data.repository.TrashRepository])만큼 잘려 여러 행이
 * 된다 — 사유는 [UniverseDataSnapshot]과 같다.
 *
 * **붙을 정의는 자연키로 찾는다**(세계관 코드 + 종류 + 키). 복원이 정의를 다시 심을 때
 * 새 id를 받으므로 옛 `fieldDefinitionId`로는 아무것도 찾을 수 없다(R-1).
 * 값의 주인(캐릭터·사건·작품)은 코드로 병기해 [refs]에 담는다.
 */
data class FieldDataSnapshot(
    /** 붙을 필드의 자연키 — 셋 다 없으면 붙일 자리를 찾을 수 없다. */
    val fieldKey: String? = null,
    val entityType: String? = null,
    val universeCode: String? = null,
    /** true면 전역 구역(무소속 — universeId null)의 필드다. [universeCode] 없음이 정상이다. */
    val globalScope: Boolean = false,
    /** 목록 표시용 — 정의 행이 없는 이어붙임 행도 자기 이름을 말할 수 있어야 한다. */
    val fieldName: String? = null,
    val characterValues: List<CharacterFieldValue>? = null,
    val eventValues: List<EventFieldValue>? = null,
    val novelValues: List<NovelFieldValue>? = null,
    val entries: List<FieldValueEntry>? = null,
    /** 이 필드 키를 가리키던 상태변화 이력 — 캐릭터가 살아 있어야 붙는다. */
    val stateChanges: List<CharacterStateChange>? = null,
    val refs: EntityRefs? = null,
    /**
     * 이 필드에 붙어 있던 주인의 색(v63) — 쉬는 짝까지 전부. 필드 FK CASCADE로 함께 사라지므로
     * 값과 같은 자리에서 담는다. 주인은 [refs]에 코드로 병기한다. 옛 payload에는 없다(R-2).
     */
    val characterColorOverrides: List<CharacterColorOverride>? = null,
    val eventColorOverrides: List<EventColorOverride>? = null,
    val novelColorOverrides: List<NovelColorOverride>? = null
)
