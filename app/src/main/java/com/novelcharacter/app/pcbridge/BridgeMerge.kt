package com.novelcharacter.app.pcbridge

/**
 * PC 폼을 저장할 때 **항목마다 무엇을 쓸지** 가린다 (순수 계층 — Android 비의존).
 *
 * 폼이 열려 있는 동안 휴대폰에서도 같은 캐릭터가 바뀐다. 폼 전체를 그대로 쓰면 사용자가 PC에서
 * 손대지 않은 칸이 휴대폰에서 고친 값을 옛 값으로 되돌린다. 그래서 세 상태를 견준다 — 폼을 연 때의
 * 값, 폼이 보낸 값, 지금 저장된 값. PC에서 고친 항목만 쓰고, 휴대폰에서도 다르게 고쳤으면 어느 쪽도
 * 고르지 않고 사용자에게 묻는다.
 */
object BridgeMerge {

    /** 응답의 `gate` 값. 웹이 이 이름으로 선택 화면을 연다. */
    const val GATE = "conflict"

    /** 필드 항목의 키 접두. 뒤에 필드 정의 id가 붙고, 웹이 같은 접두로 필드를 가른다. */
    const val KEY_FIELD = "f:"

    /**
     * @param opened 폼을 연 때 저장돼 있던 원문. [now]와 견줘 휴대폰에서 바뀌었는지 가린다.
     * @param shown 그때 입력칸에 담긴 모양. [sent]와 견줘 PC에서 고쳤는지 가린다 — 입력칸은 원문을
     *   조금 다르게 담을 수 있어(줄바꿈·목록에 없는 선택지) 원문과 바로 견주면 고치지 않은 칸이 걸린다.
     * @param nowShown 지금 저장된 값을 입력칸에 담은 모양.
     * @param placeable 지금 캐릭터에 이 항목을 쓸 칸이 있는가. 세계관이 바뀌었거나 항목이 지워졌으면 없다.
     */
    data class Item(
        val key: String,
        val label: String,
        val opened: String,
        val shown: String,
        val sent: String,
        val now: String,
        val nowShown: String,
        val placeable: Boolean = true,
        val phoneText: String = now,
        val pcText: String = sent
    )

    /** [phone]과 [pc]는 사용자가 견줄 두 값이다. [placeable]이 거짓이면 PC의 값은 고를 수 없다. */
    data class Conflict(val key: String, val label: String, val phone: String, val pc: String, val placeable: Boolean)

    /** 묻고 받은 답. 묻던 두 값이 그대로일 때만 쓴다. */
    data class Answer(val key: String, val phone: String, val pc: String, val usePc: Boolean)

    sealed interface Decision {
        object Write : Decision
        /** 지금 값을 그대로 둔다. [phoneChanged]면 폼이 보여 주던 값과 다르다. */
        data class Keep(val phoneChanged: Boolean) : Decision
        data class Ask(val conflict: Conflict) : Decision
    }

    fun decide(item: Item, answers: List<Answer>): Decision {
        val phoneChanged = item.now != item.opened
        return when {
            item.sent == item.shown -> Decision.Keep(phoneChanged)
            item.placeable && item.sent == item.nowShown -> Decision.Keep(phoneChanged = false)
            item.placeable && !phoneChanged -> Decision.Write
            else -> {
                val conflict = Conflict(item.key, item.label, item.phoneText, item.pcText, item.placeable)
                val answer = answers.lastOrNull { it.key == conflict.key && it.phone == conflict.phone && it.pc == conflict.pc }
                when {
                    answer == null || (answer.usePc && !item.placeable) -> Decision.Ask(conflict)
                    answer.usePc -> Decision.Write
                    else -> Decision.Keep(phoneChanged = true)
                }
            }
        }
    }
}
