package com.novelcharacter.app.util

import android.content.Context
import com.google.gson.Gson

/**
 * 캐릭터 편집 화면의 영구 드래프트 저장소.
 *
 * onSaveInstanceState는 회전에는 살아남지만 최근 앱 목록에서 태스크를 제거하면
 * 함께 소실된다. 이 저장소는 SharedPreferences에 JSON으로 기록하여
 * 프로세스/태스크 종료 후에도 미저장 입력을 보존하고, 재진입 시 복원을 제안한다.
 *
 * 키는 characterId 기준(신규 작성은 -1L 슬롯 하나)이다.
 */
object CharacterDraftPrefs {

    private const val PREFS_NAME = "character_edit_drafts"

    data class Draft(
        val name: String = "",
        val firstName: String = "",
        val lastName: String = "",
        val anotherName: String = "",
        val tags: String = "",
        val memo: String = "",
        val novelId: Long = -1L,
        val imagePaths: List<String> = emptyList(),
        val fieldValues: Map<String, String> = emptyMap(),
        val savedAt: Long = 0L,
        /**
         * "앱에서 삭제"로 예약된 경로들 (B-170). 종전에는 컨트롤러의 메모리 필드뿐이라
         * 화면을 떠나면 **선택만 조용히 사라져** 캐릭터에서는 빠졌는데 파일은 남았다 —
         * *뺐다는 사실*([imagePaths])은 살아남는데 *지우기로 했다는 사실*만 죽는 비대칭.
         *
         * **nullable인 것이 옛 드래프트와의 호환이다**(설계 물음 ⓐ) — Gson은 Kotlin 기본값을
         * 실행하지 않아 이 칸이 없는 옛 JSON에서 non-null 선언이어도 null이 주입된다(R-2).
         * null = *그 사실이 기록되지 않았다* = 지울 것 없음으로 읽는다. 없는 사실을 지우기로
         * 넓혀 읽으면 그것이 새 데이터 유실이다.
         */
        val pendingDeletePaths: List<String>? = null,
        /**
         * 대표 이미지 지정 (B-170의 형제). 같은 비대칭으로 **회전만 해도 ☆이 조용히 풀려**
         * 저장하면 지정이 사라졌다. null = 기록되지 않음(DB 값 유지) · "" = 명시적 지정 없음 —
         * 둘을 가르는 것이 nullable의 몫이다.
         */
        val representativePath: String? = null,
        /**
         * [은행] 시트에서 고른 이름은행 엔트리 id (B-124 ⓐ).
         *
         * 고른 것은 **저장 시점에** 사용 표시가 걸리므로(편집 취소 계약), 저장 전에 화면을
         * 떠났다 오면 *이름 칸의 글자는 남았는데 어느 항목을 고른 것인지만 사라지는* 비대칭이
         * 된다 — B-170이 겪은 그 모양이라 처방도 같다(R-41: 새 폼 상태 필드는
         * `saveFormState`·`collectDraft`·`applyDraft` 세 자리에 함께 등재한다).
         *
         * **nullable인 것이 그 규약의 요구다** — null = *고른 적 없다*(자동 대조만 받는다).
         * 옛 드래프트에는 이 칸이 없어 Gson이 null을 주입하는데, 그것이 정확히 옳은 뜻이다(R-2).
         */
        val nameBankEntryId: Long? = null,
        /**
         * 폼을 연 때 저장돼 있던 값([CharacterFormBase]). 며칠 뒤 되살려도 그 사이 다른 곳에서 바뀐 값을
         * 옛 값으로 덮지 않으려면 초안이 이것을 함께 들고 있어야 한다. null이면 이 칸이 없던 초안이다 —
         * 지금 값을 기준으로 읽는다(초안의 값이 모두 고친 값이 된다).
         */
        val base: CharacterFormBase? = null
    )

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun key(characterId: Long) = "draft_$characterId"

    fun save(context: Context, characterId: Long, draft: Draft) {
        prefs(context).edit()
            .putString(key(characterId), Gson().toJson(draft))
            .apply()
    }

    fun load(context: Context, characterId: Long): Draft? {
        val json = prefs(context).getString(key(characterId), null) ?: return null
        return try {
            Gson().fromJson(json, Draft::class.java)
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context, characterId: Long) {
        prefs(context).edit().remove(key(characterId)).apply()
    }

    /**
     * 저장된 모든 드래프트가 참조하는 이미지의 canonical 경로 집합.
     *
     * 드래프트 이미지는 DB에 아직 커밋되지 않았지만 사용자의 미저장 작업물이므로,
     * 고아 이미지 정리·저장 공간 분석의 "참조 집합"에 반드시 포함해야 오삭제/오분류를 막는다.
     *
     * **정규화 실패 경로를 버리지 않는다 (B-106 ⓐ).** 종전에는 `getOrNull()?.let { add }`라
     * **실패한 경로가 집합에서 조용히 빠졌고**, 이 집합의 소비처가 하필
     * [ImageOwnershipGuard.collectProtectedPaths](삭제해도 되는가)와
     * [StorageAnalyzer](고아인가)다 — 즉 **빠진 경로는 보호를 잃고 고아로 분류된다.**
     * 같은 한 줄을 든 `computeProtected`는 정반대로 *"실패하면 원문 그대로 포함(보수적 —
     * 보호가 삭제보다 안전)"*이라 적어 두었으니, **커밋된 이미지는 지켜지고 미저장 작업물만
     * 덜 지켜지고 있었다.** 이제 [ImagePathMatch.canonical]이 그 처분을 한 곳에서 든다.
     */
    fun collectAllDraftImagePaths(context: Context): Set<String> {
        val gson = Gson()
        val result = mutableSetOf<String>()
        val all = try { prefs(context).all } catch (_: Exception) { return emptySet() }
        for ((k, v) in all) {
            if (!k.startsWith("draft_")) continue
            val json = v as? String ?: continue
            val draft = try { gson.fromJson(json, Draft::class.java) } catch (_: Exception) { null } ?: continue
            for (p in draft.imagePaths) {
                ImagePathMatch.canonical(p).takeIf { it.isNotEmpty() }?.let { result.add(it) }
            }
        }
        return result
    }
}
