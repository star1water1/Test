package com.novelcharacter.app.util

import com.novelcharacter.app.util.RelationshipLabels.Pair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 양방향 관계 호칭의 **방향 판정과 추천** (2026.11.29 사용자 요청).
 *
 * 이 시험이 잠그는 것은 **뒤집힘**이다. 저장은 `캐릭터1/캐릭터2` 축이고 화면은 보고 있는
 * 캐릭터 축인데, 한 자리만 뒤집혀도 사촌들이 서로의 호칭을 바꿔 쓴 채 남고 **예외도 경고도
 * 나지 않는다.** 그래서 왕복(돌리기 → 되돌리기)을 양쪽 축에서 다 잰다.
 */
class RelationshipLabelsTest {

    @Test
    fun `캐릭터1이 보면 내 호칭은 labelFrom1이다`() {
        val oriented = RelationshipLabels.orient("외사촌", "고종사촌", viewerIsFirst = true)
        assertEquals("외사촌", oriented.mine)
        assertEquals("고종사촌", oriented.theirs)
    }

    @Test
    fun `캐릭터2가 보면 양쪽이 바뀐다`() {
        val oriented = RelationshipLabels.orient("외사촌", "고종사촌", viewerIsFirst = false)
        assertEquals("고종사촌", oriented.mine)
        assertEquals("외사촌", oriented.theirs)
    }

    /** **왕복이 제자리로 온다** — 이 한 쌍이 어긋나면 편집 창이 저장할 때마다 방향이 뒤집힌다. */
    @Test
    fun `돌린 것을 되돌리면 원래 저장 모양이다`() {
        for (viewerIsFirst in listOf(true, false)) {
            val oriented = RelationshipLabels.orient("외사촌", "고종사촌", viewerIsFirst)
            val back = RelationshipLabels.toStorage(oriented.mine, oriented.theirs, viewerIsFirst)
            assertEquals("viewerIsFirst=$viewerIsFirst", "외사촌", back.from1)
            assertEquals("viewerIsFirst=$viewerIsFirst", "고종사촌", back.from2)
        }
    }

    @Test
    fun `null과 공백은 빈 호칭이다`() {
        val oriented = RelationshipLabels.orient(null, "  ", viewerIsFirst = true)
        assertEquals("", oriented.mine)
        assertEquals("", oriented.theirs)
        assertTrue(oriented.isEmpty)
    }

    @Test
    fun `적은 글자의 앞뒤 공백은 저장 전에 떨어진다`() {
        val stored = RelationshipLabels.toStorage("  형 ", " 동생", viewerIsFirst = true)
        assertEquals("형", stored.from1)
        assertEquals("동생", stored.from2)
    }

    // ── 목록 한 줄 ──

    @Test
    fun `양쪽이 있으면 화살표로 묶는다`() {
        val summary = RelationshipLabels.summary(
            RelationshipLabels.orient("외사촌", "고종사촌", viewerIsFirst = true)
        )
        assertEquals("외사촌 ⇄ 고종사촌", summary)
    }

    @Test
    fun `한쪽만 있으면 빈 쪽을 자리표시로 그린다`() {
        val summary = RelationshipLabels.summary(
            RelationshipLabels.orient("외사촌", null, viewerIsFirst = true)
        )
        assertEquals("외사촌 ⇄ –", summary)
    }

    /** 둘 다 비면 **줄 자체가 없다** — 없는 것을 위해 자리를 쓰지 않는다(원칙 04). */
    @Test
    fun `둘 다 비면 줄이 없다`() {
        assertNull(RelationshipLabels.summary(RelationshipLabels.orient(null, null, true)))
        assertNull(RelationshipLabels.summary(RelationshipLabels.orient("", "   ", false)))
    }

    // ── 추천 ──

    @Test
    fun `쓰고 있는 짝이 씨앗보다 먼저 선다`() {
        val inUse = listOf(Pair("월아", "달빛"))
        val pairs = RelationshipLabels.pairsFor("형제자매", inUse)
        assertEquals(Pair("월아", "달빛"), pairs.first())
    }

    @Test
    fun `유형 씨앗이 공통 씨앗보다 먼저 선다`() {
        val pairs = RelationshipLabels.pairsFor("부모-자식")
        assertEquals(Pair("아들", "아버지"), pairs.first())
        assertTrue("공통 씨앗도 뒤에 붙는다", pairs.size > 1)
    }

    /**
     * **모르는 유형에서도 추천이 비지 않는다** — 요청의 사례(사촌)가 바로 그 경우다.
     * 기본 유형 아홉에는 사촌이 없고, 그래서 공통 씨앗이 있다.
     */
    @Test
    fun `씨앗이 없는 유형도 공통 짝을 받는다`() {
        val pairs = RelationshipLabels.pairsFor("사촌")
        assertTrue("추천이 비지 않는다", pairs.isNotEmpty())
        assertTrue("외사촌-고종사촌이 들어 있다", pairs.contains(Pair("외사촌", "고종사촌")))
    }

    @Test
    fun `유형이 없어도 공통 짝을 낸다`() {
        assertTrue(RelationshipLabels.pairsFor(null).isNotEmpty())
        assertTrue(RelationshipLabels.pairsFor("   ").isNotEmpty())
    }

    @Test
    fun `같은 짝은 한 번만 선다`() {
        // '친구'는 유형 씨앗과 공통 씨앗 둘 다에 있다.
        val pairs = RelationshipLabels.pairsFor("친구", listOf(Pair("친구", "친구")))
        assertEquals(1, pairs.count { it == Pair("친구", "친구") })
    }

    @Test
    fun `방향만 반대인 짝은 다른 짝이다`() {
        val pairs = RelationshipLabels.pairsFor("사촌", listOf(Pair("고종사촌", "외사촌")))
        assertTrue(pairs.contains(Pair("고종사촌", "외사촌")))
        assertTrue(pairs.contains(Pair("외사촌", "고종사촌")))
    }

    @Test
    fun `양쪽이 다 빈 짝은 짝이 되지 못한다`() {
        val pairs = RelationshipLabels.pairsFor("친구", listOf(Pair("", "  ")))
        assertTrue(pairs.none { it.isEmpty })
    }

    @Test
    fun `한쪽만 있는 짝은 추천으로 선다`() {
        val pairs = RelationshipLabels.pairsFor("친구", listOf(Pair("월아", "")))
        assertEquals(Pair("월아", ""), pairs.first())
    }

    @Test
    fun `상한을 넘지 않는다`() {
        val pairs = RelationshipLabels.pairsFor("부모-자식", limit = 3)
        assertEquals(3, pairs.size)
    }

    @Test
    fun `차례는 실행마다 같다`() {
        val inUse = listOf(Pair("월아", "달빛"), Pair("형", "동생"))
        assertEquals(
            RelationshipLabels.pairsFor("형제자매", inUse),
            RelationshipLabels.pairsFor("형제자매", inUse)
        )
    }

    // ── 낱개 후보 ──

    @Test
    fun `후보는 쓰는 말이 먼저이고 씨앗은 사전순이다`() {
        val candidates = RelationshipLabels.candidates("사촌", listOf("월아", "달빛"))
        assertEquals(listOf("월아", "달빛"), candidates.take(2))
        val seeds = candidates.drop(2)
        assertEquals(seeds.sorted(), seeds)
    }

    @Test
    fun `후보에 짝의 양쪽이 다 들어간다`() {
        val candidates = RelationshipLabels.candidates("부모-자식")
        assertTrue(candidates.contains("아들"))
        assertTrue(candidates.contains("아버지"))
    }

    @Test
    fun `후보에 같은 말이 두 번 서지 않는다`() {
        val candidates = RelationshipLabels.candidates("형제자매", listOf("형", "형", " 형 "))
        assertEquals(candidates.distinct(), candidates)
        assertEquals(1, candidates.count { it == "형" })
    }

    @Test
    fun `후보의 공백은 떨어지고 빈 말은 빠진다`() {
        val candidates = RelationshipLabels.candidates(null, listOf(" 월아 ", "", "   "))
        assertEquals("월아", candidates.first())
        assertTrue(candidates.none { it.isBlank() })
    }
}
