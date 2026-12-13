package com.novelcharacter.app.util

import com.google.gson.Gson
import com.novelcharacter.app.data.model.Character

/**
 * 캐릭터 폼을 **연 때** 저장돼 있던 값 — 저장할 때 무엇을 고쳤는지 가리는 기준이다
 * ([com.novelcharacter.app.data.repository.CharacterFormMerger]).
 *
 * **폼이 든 값과 수명이 같아야 한다.** 회전·화면 이동·임시 저장본으로 폼의 값만 되살리고 이것을 지금
 * 값으로 다시 읽으면, 그 사이 다른 곳에서 바뀐 값을 폼의 옛 값이 덮는다(옛 값이 *고친 값*으로 읽힌다).
 * 필드의 기준은 폼 빌더가 필드 값과 함께 담는다.
 */
data class CharacterFormBase(
    val name: String = "",
    val firstName: String = "",
    val lastName: String = "",
    val anotherName: String = "",
    val memo: String = "",
    val tags: String = "",
    val novelId: Long? = null,
    val imagePaths: List<String> = emptyList(),
    val representativePath: String = ""
) {
    fun encode(): String = Gson().toJson(this)

    companion object {
        fun of(character: Character, tagLine: String) = CharacterFormBase(
            character.name, character.firstName, character.lastName, character.anotherName, character.memo, tagLine,
            character.novelId, CharacterRepresentativeImage.paths(character.imagePaths), character.representativeImagePath
        )

        fun decode(json: String?): CharacterFormBase? =
            json?.let { runCatching { Gson().fromJson(it, CharacterFormBase::class.java) }.getOrNull() }
    }
}
