package com.novelcharacter.app.excel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * '캐릭터 관계' 시트의 **호칭 두 열** (2026.11.29 사용자 요청 — 엑셀에서도 같게).
 *
 * ## 이 파일이 지키는 것은 **열 차례**다
 *
 * `ExcelExporter.exportRelationships`는 셀을 **번호로** 쓴다(`row.createCell(3)`). 그 번호는
 * `relationshipSpec()`의 열 차례를 손으로 옮겨 적은 것이라, 누군가 열을 중간에 끼우고
 * 내보내기를 고치지 않으면 **호칭이 설명 칸에, 설명이 강도 칸에 실린다** — 파일은 열리고
 * 가져오기는 헤더로 읽으므로 그 어긋남은 *사용자 데이터가 뒤섞인 뒤에야* 드러난다.
 *
 * 그래서 차례를 글자로 못 박는다. 이 시험이 깨지면 **먼저 `ExcelExporter`의 셀 번호를
 * 고치고** 여기 기대를 함께 고친다(둘 중 하나만 고치면 그것이 위의 사고다).
 *
 * 가져오기 본체는 DB·Android에 매달려 순수 하네스에 못 올라온다. 올릴 수 있는 축(시트 정체 ·
 * 열의 성질)을 잠그고, 열 없음·빈칸의 왕복 규약은 `ExcelImportService`의 `mergeRelationship`이
 * 설명 열과 **같은 모양**으로 들고 있다(R-36).
 */
class RelationshipLabelSheetTest {

    private val labelFrom1 = "캐릭터1이 부르는 호칭"
    private val labelFrom2 = "캐릭터2가 부르는 호칭"

    @Test
    fun `열 차례가 내보내기의 셀 번호와 같다`() {
        assertEquals(
            listOf(
                "캐릭터1", "캐릭터2", "관계 유형", labelFrom1, labelFrom2, "설명", "강도",
                "양방향", "표시순서", "캐릭터1코드", "캐릭터2코드", "세력", "세력코드", "생성일", "코드"
            ),
            relationshipSpec().columns.map { it.header }
        )
    }

    @Test
    fun `호칭 두 열이 관계 유형 바로 뒤에 선다`() {
        val headers = relationshipSpec().columns.map { it.header }
        assertEquals(headers.indexOf("관계 유형") + 1, headers.indexOf(labelFrom1))
        assertEquals(headers.indexOf(labelFrom1) + 1, headers.indexOf(labelFrom2))
    }

    /** 사용자가 적는 칸이다 — 회색(readOnly)이면 *고치지 마세요*라 안내된 칸이 된다. */
    @Test
    fun `호칭 두 열은 편집 가능하다`() {
        for (header in listOf(labelFrom1, labelFrom2)) {
            val col = relationshipSpec().columns.first { it.header == header }
            assertFalse("$header 이 readOnly다", col.readOnly)
            assertFalse("$header 이 필수다", col.required)
        }
    }

    /**
     * **드롭다운을 달지 않는다.** 유효성 검사는 목록 밖 값에 경고 상자를 띄우므로
     * (`addDropdownValidation`), 새 호칭을 적을 때마다 상자가 뜨면 그것이 마찰이다 —
     * 호칭은 자유 입력이 본질이고 추천은 앱 쪽 창이 든다(`RelationshipLabels`).
     */
    @Test
    fun `호칭 두 열에 드롭다운이 없다`() {
        for (header in listOf(labelFrom1, labelFrom2)) {
            assertNull(relationshipSpec().columns.first { it.header == header }.dropdownOptions)
        }
    }

    /**
     * 헤더에 **말하는 쪽**이 담겨 있다. `캐릭터1 호칭`으로 두면 *"캐릭터1을 부르는 말"*로도
     * 읽혀, 한 번 뒤집히면 왕복 양쪽이 서로의 호칭을 바꿔 쓴 채 남는다(신호가 없는 사고다).
     */
    @Test
    fun `헤더가 말하는 쪽을 밝힌다`() {
        assertTrue(labelFrom1.contains("캐릭터1") && labelFrom1.contains("부르는"))
        assertTrue(labelFrom2.contains("캐릭터2") && labelFrom2.contains("부르는"))
        assertFalse("두 헤더가 같으면 열이 구별되지 않는다", labelFrom1 == labelFrom2)
    }

    /** 이름이 `코드`로 끝나지 않으므로 '텍스트로 저장된 숫자' 표식을 끄지 않는다 — 글자 칸이다. */
    @Test
    fun `호칭 열은 숫자 경고 끄기 대상이 아니다`() {
        val spec = relationshipSpec()
        val free = spec.numberWarningFreeColumns().toSet()
        val headers = spec.columns.map { it.header }
        assertFalse(free.contains(headers.indexOf(labelFrom1)))
        assertFalse(free.contains(headers.indexOf(labelFrom2)))
    }

    /** 열이 늘어도 시트 정체는 앞 두 열이 정한다(R-7) — 고정 열 수가 그대로여야 한다. */
    @Test
    fun `고정 열과 시트명이 그대로다`() {
        assertEquals("캐릭터 관계", relationshipSpec().sheetName)
        assertEquals(2, relationshipSpec().freezeCols)
        assertEquals("캐릭터1", relationshipSpec().firstColumnHeader)
    }

    /** 형제 시트('관계 변화')는 이 열을 갖지 않는다 — 이력 축은 이번 범위가 아니다. */
    @Test
    fun `관계 변화 시트는 호칭 열을 갖지 않는다`() {
        val headers = relationshipChangeSpec().columns.map { it.header }
        assertFalse(headers.contains(labelFrom1))
        assertFalse(headers.contains(labelFrom2))
    }
}
