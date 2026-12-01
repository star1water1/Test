package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.CharacterStateChange
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [AliveAtYear] — 어느 해에 살아 있는가. **어휘가 갈리지 않게 잠근다.**
 *
 * 이 판정이 두 벌로 적혀 있던 동안 한쪽이 `__alive` 행을 *해석 계층의 출력 어휘*(`"false"`)로
 * 읽었다 — 원본에 그 값이 들어오는 경로가 없으므로 그 비교는 언제나 거짓이었고, 사망을 적어
 * 둔 캐릭터가 관계도 시간뷰에서만 살아 있는 것으로 그려졌다.
 */
class AliveAtYearTest {

    private fun change(key: String, year: Int, value: String, id: Long = 0) =
        CharacterStateChange(id = id, characterId = 1L, year = year, fieldKey = key, newValue = value)

    private val ALIVE = CharacterStateChange.KEY_ALIVE
    private val DEATH = CharacterStateChange.KEY_DEATH
    private val BIRTH = CharacterStateChange.KEY_BIRTH

    @Test
    fun `dead가 적혀 있으면 죽은 것이다`() {
        val changes = listOf(change(ALIVE, 1000, "dead"))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1000))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1005))
    }

    /** 원본 어휘는 `dead`/`alive`다 — 출력 어휘(`false`/`true`)로 읽으면 아무것도 안 걸린다. */
    @Test
    fun `출력 어휘는 원본이 아니다`() {
        val changes = listOf(change(ALIVE, 1000, "false"))
        assertEquals(AliveAtYear.Verdict.UNKNOWN, AliveAtYear.resolve(changes, 1000))
    }

    @Test
    fun `alive가 적혀 있으면 살아 있다`() {
        assertEquals(
            AliveAtYear.Verdict.ALIVE,
            AliveAtYear.resolve(listOf(change(ALIVE, 1000, "alive")), 1000)
        )
    }

    @Test
    fun `unknown과 자유 입력은 모른다`() {
        assertEquals(
            AliveAtYear.Verdict.UNKNOWN,
            AliveAtYear.resolve(listOf(change(ALIVE, 1000, "unknown")), 1000)
        )
        assertEquals(
            AliveAtYear.Verdict.UNKNOWN,
            AliveAtYear.resolve(listOf(change(ALIVE, 1000, "행방불명")), 1000)
        )
    }

    /** 적힌 것보다 **시점**이 이긴다 — 사망 이전 해에는 살아 있다. */
    @Test
    fun `사망연도 이전이면 dead여도 살아 있다`() {
        val changes = listOf(
            change(ALIVE, 1000, "dead", id = 1),
            change(DEATH, 1000, "1010", id = 2)
        )
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1005))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1010))
    }

    @Test
    fun `alive 행이 없으면 사망 기록으로 센다`() {
        val changes = listOf(change(DEATH, 1010, "1010"))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1010))
        assertEquals(AliveAtYear.Verdict.UNSET, AliveAtYear.resolve(changes, 1005))
    }

    @Test
    fun `사망연도가 비어 있으면 기록된 해를 쓴다`() {
        val changes = listOf(change(DEATH, 1010, ""))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1010))
    }

    @Test
    fun `출생 기록만 있으면 그 뒤로 살아 있다`() {
        val changes = listOf(change(BIRTH, 1000, "1000"))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1000))
        assertEquals(AliveAtYear.Verdict.UNSET, AliveAtYear.resolve(changes, 999))
    }

    /** 재료가 없으면 *모른다*가 아니라 **잴 수 없다**이고, 화면이 그 둘을 다르게 그린다. */
    @Test
    fun `재료가 없으면 UNSET이다`() {
        assertEquals(AliveAtYear.Verdict.UNSET, AliveAtYear.resolve(emptyList(), 1000))
    }

    /**
     * `__alive`가 여러 행이면 **정본(가장 이른 행)**이 이긴다 — 2026.08.23에 뒤집혔다.
     *
     * 종전 규칙은 *마지막이 이긴다*였는데, **쓰는 쪽은 첫 행을 고친다**
     * (`SemanticFieldSyncHelper.upsertAliveStateChange` → `findStateChange` → 첫 건).
     * 두 규칙이 붙어 있는 동안, 두 행이 남은 캐릭터는 **사용자가 방금 고른 생존여부가
     * 화면에 안 나왔다** — 편집기는 첫 행을 고치고 판정은 둘째 행을 읽었다.
     *
     * 이 키는 애초에 캐릭터당 한 행이 불변식이라([SingletonStateChanges]) 둘째 행은
     * 지워질 것이고, 그때까지도 답이 쓰는 쪽과 갈리지 않는 것이 이 시험이 잠그는 것이다.
     */
    @Test
    fun `alive 행이 둘이면 정본이 이긴다`() {
        val changes = listOf(
            change(ALIVE, 1000, "dead", id = 1),
            change(ALIVE, 1000, "alive", id = 2)
        )
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1000))
        // 실린 차례가 답을 바꾸지 않는다.
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes.reversed(), 1000))
    }

    /**
     * **쓰는 쪽과 읽는 쪽이 같은 행을 본다** — 이 판의 요점을 그대로 잰다.
     * `SemanticFieldSyncHelper`가 고치는 행([SingletonStateChanges.pick])의 값이 곧 판정이다.
     */
    @Test
    fun `쓰는 쪽이 고치는 행이 곧 판정이다`() {
        val rows = listOf(
            change(ALIVE, 0, "dead", id = 1),
            change(ALIVE, 0, "alive", id = 2)
        )
        val edited = rows.map {
            if (it.id == SingletonStateChanges.pick(rows, ALIVE)?.id) it.copy(newValue = "alive") else it
        }
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(edited, 1000))
    }

    @Test
    fun `태어나기 전이면 alive 행이 있어도 UNSET이다`() {
        // **두 갈래가 같은 답을 낸다.** 연도 필터가 두 행을 비대칭으로 다뤄
        // (`__alive`는 year=0이라 늘 남고 출생 행은 미래라 걸린다) `__alive` 행 하나의
        // 유무가 답을 갈랐다 — 시점 상태 화면이 아직 태어나지 않은 인물을 '생존'으로 그렸다.
        val withAlive = listOf(
            change(ALIVE, 0, "alive"),
            change(BIRTH, 500, "")
        )
        val withoutAlive = listOf(change(BIRTH, 500, ""))
        assertEquals(AliveAtYear.Verdict.UNSET, AliveAtYear.resolve(withAlive, 300))
        assertEquals(AliveAtYear.resolve(withoutAlive, 300), AliveAtYear.resolve(withAlive, 300))
        // 태어난 뒤로는 종전대로 적힌 것이 산다.
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(withAlive, 500))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(withAlive, 700))
    }

    @Test
    fun `출생 행이 둘이어도 두 갈래가 같은 답을 낸다`() {
        // `__birth`는 캐릭터당 한 행이 불변식이지만 엑셀·복원이 둘을 만들 수 있다.
        // 그때 *마지막*을 고르면 두 갈래가 다시 갈린다 — 가장 이른 것이 그 갈림을 없앤다.
        val two = listOf(change(BIRTH, 500, ""), change(BIRTH, 1000, ""))
        val withAlive = two + change(ALIVE, 0, "alive")
        for (y in listOf(300, 500, 700, 1000, 1200)) {
            assertEquals("targetYear=$y", AliveAtYear.resolve(two, y), AliveAtYear.resolve(withAlive, y))
        }
    }

    // ── 2026.12.01: 표준연도 뒤의 사망 ──

    /**
     * '생존' + 사망 이력 = 표준연도에는 살아 있고 **그 뒤에 죽는 인물**이다(사망 이력 연동 설계 1-2 표).
     * 종전에는 `__alive = alive`만 보고 끝내 ALIVE를 내, 그 뒤 해에도 관계도 †가 뜨지 않았다.
     */
    @Test
    fun `생존 표식이어도 사망연도부터는 죽어 있다`() {
        val changes = listOf(change(ALIVE, 0, "alive"), change(BIRTH, 1256, ""), change(DEATH, 1371, "1371"))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1283))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1370))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1371))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1500))
    }

    private val aliveField = AliveAtYear.AliveField("alive", aliveValue = "생존", deadValue = "사망")

    /** 엑셀 안내가 말하는 보통의 표기 — 생존 여부 필드키로 적은 사망 행(사용자 데이터의 쉐도우 모양). */
    @Test
    fun `생존 여부 필드키로 적은 사망 행도 그 해부터 죽어 있다`() {
        val changes = listOf(
            change(ALIVE, 0, "alive"), change(BIRTH, 1256, ""),
            change("alive", 1371, "사망")
        )
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1370, aliveField))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1371, aliveField))
        // 필드를 모르면 종전 판정 그대로(필드 정의를 못 구한 화면) — 그 행은 읽히지 않는다.
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1371))
    }

    @Test
    fun `필드 이력으로 되살아나면 그 해부터 살아 있다`() {
        val changes = listOf(
            change(ALIVE, 0, "dead"), change(DEATH, 100, "100"),
            change("alive", 150, "생존")
        )
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 120, aliveField))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 150, aliveField))
    }

    @Test
    fun `더 나중에 일어난 일이 이긴다`() {
        // 필드 이력 '생존'(1300) 뒤에 사망 이력(1400) — 1400부터는 사망이다.
        val changes = listOf(change("alive", 1300, "생존"), change(DEATH, 1400, "1400"))
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(changes, 1350, aliveField))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(changes, 1400, aliveField))
    }

    /** PR #470 리뷰가 든 예 — 같은 해 안에서도 월·일로 앞뒤를 가린다. */
    @Test
    fun `같은 해면 월일로 나중 일을 가린다`() {
        val aliveJan = CharacterStateChange(id = 1, characterId = 1L, year = 1400, month = 1, day = 1, fieldKey = "alive", newValue = "생존")
        val deathDec = CharacterStateChange(id = 2, characterId = 1L, year = 1400, month = 12, day = 1, fieldKey = DEATH, newValue = "1400")
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(listOf(aliveJan, deathDec), 1400, aliveField))
        assertEquals(AliveAtYear.Verdict.DEAD, AliveAtYear.resolve(listOf(aliveJan, deathDec), 1500, aliveField))
        // 반대로 사망(1월) 뒤 되살아남(12월)이면 생존이다.
        val deathJan = deathDec.copy(month = 1)
        val aliveDec = aliveJan.copy(month = 12)
        assertEquals(AliveAtYear.Verdict.ALIVE, AliveAtYear.resolve(listOf(deathJan, aliveDec), 1400, aliveField))
    }

    @Test
    fun `필드 이력의 다른 값은 모른다로 읽는다`() {
        val changes = listOf(change(ALIVE, 0, "alive"), change("alive", 1300, "행방불명"))
        assertEquals(AliveAtYear.Verdict.UNKNOWN, AliveAtYear.resolve(changes, 1300, aliveField))
    }

    @Test
    fun `태어나기 전이면 필드 이력이 있어도 UNSET이다`() {
        val changes = listOf(change(BIRTH, 500, ""), change("alive", 400, "사망"))
        assertEquals(AliveAtYear.Verdict.UNSET, AliveAtYear.resolve(changes, 450, aliveField))
    }
}
