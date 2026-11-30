package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **'생존'인데 사망연도가 적혔을 때**의 연동 계약 (2026.11.29 사용자 요청 · 확정 Q1=A).
 *
 * 이 시험이 잠그는 것 넷:
 *  - **기본은 켬이다** — 설정이 없거나 못 읽어도 켬. 끔이 기본이면 업데이트 뒤에도 사용자의
 *    사망연도가 계속 사라진다(이 작업이 고치려는 그 유실).
 *  - **캐릭터별 행이 필드 설정을 이긴다** — 요청 ③이 *"캐릭터별 설정이다"*라고 정한 것.
 *  - **되돌리기는 연도를 대조한다** — 자동 등록한 연도와 지금 남은 `__death` 연도가 같을
 *    때만 거둔다. 이 술어가 느슨해지면 **사용자가 손으로 적은 사망 이력이 사라진다.**
 *  - **표식 글자의 왕복** — `auto:1303`을 적고 그대로 되읽는다(엑셀 상태변화 시트가 이 행을
 *    글자 그대로 싣고 되읽으므로, 파싱이 갈리면 왕복 한 번에 표식이 사라진다).
 */
class DeathWhileAliveLinkTest {

    private fun row(value: String) = listOf(
        CharacterStateChange(
            characterId = 1, year = 0, fieldKey = DeathWhileAliveLink.KEY, newValue = value
        )
    )

    // ── 필드 설정의 기본값 ──

    @Test
    fun `설정이 없으면 켬이다`() {
        assertTrue(DeathWhileAliveLink.enabledInConfig("""{"semanticRole":"death_year"}"""))
        assertTrue(DeathWhileAliveLink.enabledInConfig("{}"))
        assertTrue(DeathWhileAliveLink.enabledInConfig(null))
    }

    @Test
    fun `설정을 못 읽어도 켬이다`() {
        // 모른다고 끄면 사망연도만 적은 사용자가 이력을 영영 못 받는다 — 그쪽이 흔한 경로다.
        assertTrue(DeathWhileAliveLink.enabledInConfig("{{{ 깨진 JSON"))
    }

    @Test
    fun `설정이 끔이면 끔이다`() {
        assertFalse(DeathWhileAliveLink.enabledInConfig("""{"deathWhileAlive":false}"""))
        assertTrue(DeathWhileAliveLink.enabledInConfig("""{"deathWhileAlive":true}"""))
    }

    // ── 표식 글자 ──

    @Test
    fun `켬은 자동 등록 연도를 함께 싣는다`() {
        assertEquals("auto", DeathWhileAliveLink.valueFor(enabled = true))
        assertEquals("auto:1303", DeathWhileAliveLink.valueFor(enabled = true, autoYear = 1303))
        assertEquals("none", DeathWhileAliveLink.valueFor(enabled = false))
        // 끔에는 연도를 싣지 않는다 — 거둬 간 뒤이므로 가리킬 행이 없다.
        assertEquals("none", DeathWhileAliveLink.valueFor(enabled = false, autoYear = 1303))
    }

    @Test
    fun `적은 글자를 그대로 되읽는다`() {
        val written = DeathWhileAliveLink.valueFor(enabled = true, autoYear = 1303)
        assertEquals(1303, DeathWhileAliveLink.autoYear(written))
        assertFalse(DeathWhileAliveLink.isOff(written))
    }

    @Test
    fun `음수 연도도 왕복한다`() {
        // 작중 연표는 음수 연도를 쓸 수 있다(기원전 꼴) — 파싱이 거기서 막히면 그 행이
        // 자동 등록인지 모르게 되고, 끔이 거둬야 할 것을 못 거둔다.
        val written = DeathWhileAliveLink.valueFor(enabled = true, autoYear = -40)
        assertEquals(-40, DeathWhileAliveLink.autoYear(written))
    }

    @Test
    fun `연도 없는 켬과 끔에는 자동 연도가 없다`() {
        assertNull(DeathWhileAliveLink.autoYear(DeathWhileAliveLink.AUTO))
        assertNull(DeathWhileAliveLink.autoYear(DeathWhileAliveLink.NONE))
        assertNull(DeathWhileAliveLink.autoYear(null))
        // 숫자가 아닌 꼬리는 연도가 아니다 — 지어내지 않는다.
        assertNull(DeathWhileAliveLink.autoYear("auto:올해"))
    }

    @Test
    fun `행이 없으면 끈 적이 없는 것이다`() {
        assertFalse(DeathWhileAliveLink.isOff(null))
        assertFalse(DeathWhileAliveLink.isOffIn(emptyList()))
        assertTrue(DeathWhileAliveLink.isOffIn(row(DeathWhileAliveLink.NONE)))
        assertFalse(DeathWhileAliveLink.isOffIn(row("auto:1303")))
    }

    @Test
    fun `목록에서 자동 연도를 읽는다`() {
        assertEquals(1303, DeathWhileAliveLink.autoYearIn(row("auto:1303")))
        assertNull(DeathWhileAliveLink.autoYearIn(emptyList()))
    }

    // ── 두 층의 합산 ──

    @Test
    fun `캐릭터별 행이 필드 설정을 이긴다`() {
        val offConfig = """{"deathWhileAlive":false}"""
        val onConfig = """{"deathWhileAlive":true}"""
        // 필드가 꺼져 있어도 캐릭터가 켬이면 켬이다.
        assertTrue(DeathWhileAliveLink.enabled(offConfig, row(DeathWhileAliveLink.AUTO)))
        // 필드가 켜져 있어도 캐릭터가 끔이면 끔이다.
        assertFalse(DeathWhileAliveLink.enabled(onConfig, row(DeathWhileAliveLink.NONE)))
    }

    @Test
    fun `캐릭터별 행이 없으면 필드 설정을 따른다`() {
        assertTrue(DeathWhileAliveLink.enabled("""{"deathWhileAlive":true}""", emptyList()))
        assertFalse(DeathWhileAliveLink.enabled("""{"deathWhileAlive":false}""", emptyList()))
        assertTrue(DeathWhileAliveLink.enabled(null, emptyList()))
    }

    // ── 되돌리기 판정 — 사용자의 이력을 거두지 않는다 ──

    @Test
    fun `자동 등록한 연도와 지금 연도가 같을 때만 거둔다`() {
        assertTrue(DeathWhileAliveLink.shouldRevert("auto:1303", 1303))
    }

    @Test
    fun `연도가 다르면 사용자가 손댄 것이므로 남긴다`() {
        assertFalse(DeathWhileAliveLink.shouldRevert("auto:1303", 1310))
    }

    @Test
    fun `표식이 없으면 사용자의 이력이므로 남긴다`() {
        assertFalse(DeathWhileAliveLink.shouldRevert(DeathWhileAliveLink.AUTO, 1303))
        assertFalse(DeathWhileAliveLink.shouldRevert(null, 1303))
        assertFalse(DeathWhileAliveLink.shouldRevert(DeathWhileAliveLink.NONE, 1303))
    }

    @Test
    fun `거둘 행이 없으면 거두지 않는다`() {
        assertFalse(DeathWhileAliveLink.shouldRevert("auto:1303", null))
    }

    // ── 남의 이력에 우리 이름을 적지 않는다 (PR #463 리뷰 — P1) ──

    @Test
    fun `행이 없었으면 이번에 우리가 세우는 것이다`() {
        assertTrue(DeathWhileAliveLink.mayClaim(null, null))
        assertTrue(DeathWhileAliveLink.mayClaim(DeathWhileAliveLink.AUTO, null))
    }

    @Test
    fun `이미 우리 표식이 그 연도를 가리키면 우리 행이다`() {
        assertTrue(DeathWhileAliveLink.mayClaim("auto:1303", 1303))
    }

    /**
     * 사용자가 상태변화 창에서 손으로 적은 행·사망 사건이 세운 행이 이 경우다.
     * 여기서 표식을 적으면 **출처가 덮여** 연도 대조가 더는 지켜 주지 못한다.
     */
    @Test
    fun `표식 없는 기존 행에는 적지 않는다`() {
        assertFalse(DeathWhileAliveLink.mayClaim(null, 1303))
        assertFalse(DeathWhileAliveLink.mayClaim(DeathWhileAliveLink.AUTO, 1303))
        assertFalse(DeathWhileAliveLink.mayClaim(DeathWhileAliveLink.NONE, 1303))
    }

    @Test
    fun `표식이 다른 연도를 가리키면 그 행은 우리 것이 아니다`() {
        assertFalse(DeathWhileAliveLink.mayClaim("auto:1303", 1310))
    }

    /** 적을 수 있는 행은 **거둘 수 있는 행과 같다** — 두 술어가 갈리면 한쪽이 남의 것을 건드린다. */
    @Test
    fun `적을 수 있음과 거둘 수 있음이 행이 있을 때 같다`() {
        for (rowValue in listOf(null, DeathWhileAliveLink.AUTO, DeathWhileAliveLink.NONE, "auto:1303", "auto:1310")) {
            for (year in listOf(1303, 1310)) {
                assertEquals(
                    "rowValue=$rowValue year=$year",
                    DeathWhileAliveLink.shouldRevert(rowValue, year),
                    DeathWhileAliveLink.mayClaim(rowValue, year)
                )
            }
        }
    }
}
