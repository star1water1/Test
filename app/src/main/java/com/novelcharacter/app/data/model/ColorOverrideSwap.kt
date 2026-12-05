package com.novelcharacter.app.data.model

/**
 * 주인의 색(짝)을 **상태째** 바꾸는 한 묶음 — 칸 이름 바꿈의 백업·복원(설계 docs/color_owner_override_design_2026-12.md 4-1).
 *
 * 값의 칸 바꿈 백업([com.novelcharacter.app.util.color.ColorSlotEdits.Rewrite])은 글자의 전후만 담아 역변환으로 되돌리지만,
 * 짝은 그렇게 되돌릴 수 없다 — 쉬는 짝은 값에 나타나지 않고, 겹쳐 밀려난 짝은 역변환으로 생기지 않는다.
 * 그래서 영향받는 행의 전·후 상태를 그대로 담는다.
 *
 * 적용: [remove]의 행이 지금 **그 색 그대로** 있고, [put]에만 있는 키가 지금 비어 있을 때만 쓴다(아니면 낡음 — 사용자가
 * 그 뒤에 짝을 고쳤다). 쓰기는 두 쪽 키를 모두 지우고 [put]을 넣는다. 되돌리기는 [reversed].
 *
 * 휴지통 페이로드에 실리므로 모든 칸이 nullable이다(R-2 — 옛·손상 페이로드).
 */
data class ColorOverrideSwap(
    val remove: ColorOverrideRows? = null,
    val put: ColorOverrideRows? = null
) {
    fun reversed() = ColorOverrideSwap(remove = put, put = remove)

    val isEmpty: Boolean get() = remove.isNullOrEmpty() && put.isNullOrEmpty()
}

data class ColorOverrideRows(
    val characters: List<CharacterColorOverride>? = null,
    val events: List<EventColorOverride>? = null,
    val novels: List<NovelColorOverride>? = null
) {
    val size: Int get() = characters.orEmpty().size + events.orEmpty().size + novels.orEmpty().size
}

fun ColorOverrideRows?.isNullOrEmpty(): Boolean = this == null || size == 0
