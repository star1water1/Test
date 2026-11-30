package com.novelcharacter.app.util

/**
 * **양방향 관계 호칭**의 방향 판정과 추천 (순수 로직 — JVM 시험 대상).
 *
 * 저장은 관계 한 행의 두 칸이다
 * ([com.novelcharacter.app.data.model.CharacterRelationship.labelFrom1] · `labelFrom2`).
 * 요청의 사례: 사촌 사이에서 한쪽은 `외사촌`, 다른 쪽은 `고종사촌`이라 부른다 — 그 둘을
 * 각자 담고, 정해진 관계는 추천으로 한 번에 채우고, 정해지지 않은 관계도 그냥 적으면 된다.
 *
 * ## 왜 방향 판정이 함수인가 — 뒤집히면 아무 신호도 없다
 *
 * 저장은 `캐릭터1/캐릭터2` 축이고 화면은 **보고 있는 캐릭터** 축이다. 그 둘을 잇는 자리가
 * 여럿이면(관계 목록 · 편집 창 · 엑셀 행) 한 자리만 뒤집혀도 모든 사촌이 서로의 호칭을 바꿔 쓴
 * 채 남고, **그 어긋남은 예외도 경고도 내지 않는다.** 그래서 판정을 [orient] 하나로 두고
 * 시험이 잠근다(R-51 — 같은 술어는 한 함수가 든다).
 *
 * ## 추천은 매칭 키가 아니다 (R-20)
 *
 * [pairsFor]는 관계 유형 **글자**로 씨앗을 고른다. 그것은 *추천*일 뿐이고 데이터 판정에
 * 쓰이지 않는다 — 못 맞히면 손실은 "칩이 몇 개 덜 뜬다"이며, 자유 입력이 늘 1급이다.
 * 사용자가 쓰고 있는 짝이 **먼저** 서므로(원칙 01 — 닫힌 프리셋이 아니다) 씨앗이 모르는
 * 어휘도 한 번 적으면 그다음부터 추천이 된다.
 */
object RelationshipLabels {

    /** 한 관계의 두 호칭 — `from1`은 캐릭터1이, `from2`는 캐릭터2가 **상대를 부르는** 말이다. */
    data class Pair(val from1: String, val from2: String) {
        val isEmpty: Boolean get() = from1.isBlank() && from2.isBlank()
    }

    /**
     * 보고 있는 캐릭터 축으로 돌린 호칭.
     *
     * @property mine 보고 있는 캐릭터가 **상대를 부르는** 말
     * @property theirs 상대가 **보고 있는 캐릭터를 부르는** 말
     */
    data class Oriented(val mine: String, val theirs: String) {
        val isEmpty: Boolean get() = mine.isBlank() && theirs.isBlank()
    }

    /**
     * 저장 축(캐릭터1/캐릭터2) → 보는 축(나/상대).
     *
     * @param viewerIsFirst 보고 있는 캐릭터가 이 관계의 **캐릭터1**인가.
     *   호출부는 `rel.characterId1 == viewedCharacterId`를 그대로 넘긴다 — 그 비교를 여기서
     *   하지 않는 것은 이 파일을 순수하게 두기 위함이다(엔티티를 알면 시험이 Room을 짊어진다).
     */
    fun orient(labelFrom1: String?, labelFrom2: String?, viewerIsFirst: Boolean): Oriented {
        val first = labelFrom1?.trim().orEmpty()
        val second = labelFrom2?.trim().orEmpty()
        return if (viewerIsFirst) Oriented(mine = first, theirs = second)
        else Oriented(mine = second, theirs = first)
    }

    /** [orient]의 역 — 보는 축에서 적은 것을 저장 축으로 되돌린다(편집 창이 저장할 때 쓴다). */
    fun toStorage(mine: String?, theirs: String?, viewerIsFirst: Boolean): Pair {
        val m = mine?.trim().orEmpty()
        val t = theirs?.trim().orEmpty()
        return if (viewerIsFirst) Pair(from1 = m, from2 = t) else Pair(from1 = t, from2 = m)
    }

    /**
     * 목록 한 줄로 보이는 모양 — `외사촌 ⇄ 고종사촌`. 한쪽만 있으면 그쪽만 선다.
     *
     * **열어 보지 않아도 보여야 한다**(원칙 04)는 요구가 이 함수의 이유다. 빈 호칭을 `–`로
     * 그리는 것은 *한쪽을 아직 안 적었다*를 보이게 하려는 것이고, 둘 다 비면 null이다 —
     * 줄 자체를 감춘다(없는 것을 위해 자리를 쓰지 않는다).
     */
    fun summary(oriented: Oriented, placeholder: String = "–"): String? {
        if (oriented.isEmpty) return null
        val mine = oriented.mine.ifBlank { placeholder }
        val theirs = oriented.theirs.ifBlank { placeholder }
        return "$mine ⇄ $theirs"
    }

    /**
     * 관계 유형별 **내장 씨앗 짝** — 기본 유형(`Universe.DEFAULT_RELATIONSHIP_TYPES`)의 어휘다.
     *
     * 키는 유형 글자이고 값은 `(캐릭터1이 부르는 말, 캐릭터2가 부르는 말)`이다. 비대칭 유형은
     * **한쪽 방향만** 싣는다 — 반대 방향은 창의 `⇄` 단추가 한 번에 뒤집는다(짝을 둘 다 실으면
     * 칩이 두 배가 되고, 고르는 일이 오히려 늘어난다).
     */
    val SEED_BY_TYPE: Map<String, List<Pair>> = mapOf(
        "부모-자식" to listOf(
            Pair("아들", "아버지"), Pair("딸", "어머니"),
            Pair("아들", "어머니"), Pair("딸", "아버지"), Pair("자식", "부모")
        ),
        "형제자매" to listOf(
            Pair("동생", "형"), Pair("여동생", "오빠"),
            Pair("남동생", "누나"), Pair("여동생", "언니"), Pair("동생", "누나")
        ),
        "멘토-제자" to listOf(Pair("제자", "스승"), Pair("후배", "선배"), Pair("부하", "상사")),
        "연인" to listOf(Pair("애인", "애인"), Pair("여보", "여보"), Pair("그이", "그이")),
        "친구" to listOf(Pair("친구", "친구"), Pair("벗", "벗"), Pair("동기", "동기")),
        "동료" to listOf(Pair("동료", "동료"), Pair("후배", "선배"), Pair("부하", "상사")),
        "라이벌" to listOf(Pair("맞수", "맞수"), Pair("호적수", "호적수")),
        "적" to listOf(Pair("원수", "원수"), Pair("숙적", "숙적"))
    )

    /**
     * 유형을 가리지 않는 **공통 씨앗 짝**.
     *
     * 사용자가 `사촌` 같은 커스텀 유형을 만들어도 추천이 비지 않게 하는 것이 이 목록의 몫이다 —
     * 요청의 사례(외사촌/고종사촌)가 바로 그 경우다. 기본 유형 아홉에는 사촌이 없다.
     */
    val SEED_COMMON: List<Pair> = listOf(
        Pair("외사촌", "고종사촌"), Pair("이종사촌", "고종사촌"), Pair("사촌동생", "사촌형"),
        Pair("사촌여동생", "사촌오빠"), Pair("조카", "삼촌"), Pair("조카", "이모"),
        Pair("조카", "고모"), Pair("손자", "할아버지"), Pair("손녀", "할머니"),
        Pair("동생", "형"), Pair("여동생", "오빠"), Pair("후배", "선배"),
        Pair("제자", "스승"), Pair("부하", "상사"), Pair("친구", "친구")
    )

    /**
     * 창의 **짝 추천** 칩 — 한 번 눌러 양쪽을 함께 채운다(마찰 1탭).
     *
     * 차례는 고정이다(출력이 실행마다 흔들리지 않게 — `RelationshipTypeOptions`와 같은 근거):
     *
     * 1. **이미 쓰고 있는 짝** — 그 세계관의 어휘가 먼저 선다.
     * 2. **이 유형의 씨앗**.
     * 3. **공통 씨앗**.
     *
     * 같은 짝은 한 번만 서고, 양쪽이 다 빈 짝은 짝이 되지 못한다. 방향만 반대인 짝
     * (`외사촌/고종사촌` 대 `고종사촌/외사촌`)은 **서로 다른 짝으로 둔다** — 사용자가 그렇게
     * 적었다면 그 방향이 그 세계관의 쓰임이고, 창의 `⇄` 단추가 뒤집기를 이미 맡는다.
     *
     * @param limit 칩 줄이 끝없이 길어지지 않게 자르는 수. **자른 사실은 호출부가 보인다**
     *   (칩 줄은 가로 스크롤이고, 전부는 입력칸의 드롭다운이 든다 — [candidates]).
     */
    fun pairsFor(
        relationshipType: String?,
        pairsInUse: List<Pair> = emptyList(),
        limit: Int = 8
    ): List<Pair> {
        val typeSeeds = relationshipType?.trim()?.let { SEED_BY_TYPE[it] }.orEmpty()
        val out = LinkedHashMap<kotlin.Pair<String, String>, Pair>()
        for (pair in pairsInUse + typeSeeds + SEED_COMMON) {
            val from1 = pair.from1.trim()
            val from2 = pair.from2.trim()
            if (from1.isEmpty() && from2.isEmpty()) continue
            out.putIfAbsent(from1 to from2, Pair(from1, from2))
            if (out.size >= limit) break
        }
        return out.values.toList()
    }

    /**
     * 입력칸 하나의 **낱개 후보** — 자동완성 드롭다운이 든다.
     *
     * 짝의 양쪽을 다 넣는다. 사용자가 적는 칸이 어느 방향인지는 그때그때 다르고(⇄로 뒤집기도
     * 한다), 한쪽 목록만 주면 *아는 말인데 안 뜨는* 자리가 생긴다. 쓰고 있는 말이 먼저 서고,
     * 나머지 씨앗은 **사전순**이다 — 씨앗끼리의 차례에는 뜻이 없으므로 흔들리지 않는 쪽을 고른다.
     */
    fun candidates(
        relationshipType: String?,
        labelsInUse: List<String> = emptyList()
    ): List<String> {
        val used = labelsInUse.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val taken = used.toHashSet()
        val typeSeeds = relationshipType?.trim()?.let { SEED_BY_TYPE[it] }.orEmpty()
        val seedWords = (typeSeeds + SEED_COMMON)
            .flatMap { listOf(it.from1, it.from2) }
            .map { it.trim() }
            .filter { it.isNotEmpty() && it !in taken }
            .distinct()
            .sorted()
        return used + seedWords
    }
}
