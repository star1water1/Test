package com.novelcharacter.app.util

/**
 * 캐릭터 폼을 저장할 때 **항목마다 무엇을 쓸지** 가린다 (순수 계층 — Android 비의존).
 *
 * 폼이 열려 있는 동안 다른 곳(휴대폰·PC·기록의 자동 반영)에서도 같은 캐릭터가 바뀐다. 폼 전체를 그대로
 * 쓰면 사용자가 손대지 않은 칸이 그 값을 옛 값으로 되돌린다. 그래서 세 상태를 견준다 — 폼을 연 때의 값,
 * 폼이 보낸 값, 지금 저장된 값. 폼에서 고친 항목만 쓰고, 다른 곳에서도 다르게 고쳤으면 어느 쪽도 고르지
 * 않고 사용자에게 묻는다. 휴대폰의 편집 화면과 PC 폼이 같은 판정을 쓴다.
 */
object FormMerge {

    /** 필드 항목의 키 접두. 뒤에 필드 정의 id가 붙고, PC 웹이 같은 접두로 필드를 가른다. */
    const val KEY_FIELD = "f:"

    /**
     * @param opened 폼을 연 때 저장돼 있던 원문. [now]와 견줘 다른 곳에서 바뀌었는지 가린다.
     * @param shown 그때 입력칸에 담긴 모양. [sent]와 견줘 폼에서 고쳤는지 가린다 — 입력칸은 원문을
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
        val nowText: String = now,
        val sentText: String = sent
    )

    /** [now]와 [sent]는 사용자가 견줄 두 값이다. [placeable]이 거짓이면 폼의 값은 고를 수 없다. */
    data class Conflict(val key: String, val label: String, val now: String, val sent: String, val placeable: Boolean)

    /** 묻고 받은 답. 묻던 두 값이 그대로일 때만 쓴다. */
    data class Answer(val key: String, val now: String, val sent: String, val useSent: Boolean)

    sealed interface Decision {
        object Write : Decision
        /** 지금 값을 그대로 둔다. [changedElsewhere]면 폼이 보여 주던 값과 다르다. */
        data class Keep(val changedElsewhere: Boolean) : Decision
        data class Ask(val conflict: Conflict) : Decision
    }

    fun decide(item: Item, answers: List<Answer>): Decision {
        val changed = item.now != item.opened
        return when {
            item.sent == item.shown -> Decision.Keep(changed)
            item.placeable && item.sent == item.nowShown -> Decision.Keep(changedElsewhere = false)
            item.placeable && !changed -> Decision.Write
            else -> {
                val conflict = Conflict(item.key, item.label, item.nowText, item.sentText, item.placeable)
                val answer = answers.lastOrNull { it.key == conflict.key && it.now == conflict.now && it.sent == conflict.sent }
                when {
                    answer == null || (answer.useSent && !item.placeable) -> Decision.Ask(conflict)
                    answer.useSent -> Decision.Write
                    else -> Decision.Keep(changedElsewhere = true)
                }
            }
        }
    }

    /**
     * 이미지 목록은 한 장씩이 항목이다 — 폼에서 넣고 뺀 것과 다른 곳에서 넣고 뺀 것을 함께 반영한다.
     * 한 장을 두고 서로 어긋날 수 없어 묻지 않는다. 양쪽이 모두 바꿨으면 순서는 폼의 것이고 다른 곳에서
     * 더한 이미지는 뒤에 붙는다.
     */
    fun images(opened: List<String>, sent: List<String>, now: List<String>): List<String> = when {
        sent == opened -> now
        now == opened -> sent
        else -> sent.filter { it in now || it !in opened } + now.filter { it !in opened && it !in sent }
    }
}
