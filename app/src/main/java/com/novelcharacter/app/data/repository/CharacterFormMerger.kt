package com.novelcharacter.app.data.repository

import com.google.gson.Gson
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.util.CharacterRepresentativeImage
import com.novelcharacter.app.util.FormMerge
import com.novelcharacter.app.util.MultiValueInput

/**
 * 캐릭터 폼의 저장이 **무엇을 쓸지** 정한다 — 휴대폰의 편집 화면·보충 탭과 PC 폼이 함께 쓴다.
 *
 * 폼은 자기가 본 것([Form])만 넘기고, 여기서 지금 저장된 상태([Stored])와 항목마다 견준다([FormMerge]).
 * 결과([Plan])는 고치지 않은 항목에 **저장된 원문을 그대로** 담는다 — 폼을 거치며 달라진 모양으로 덮지
 * 않는다. 쓰는 쪽은 [Plan.stored]가 쓰기 트랜잭션 안에서도 그대로인지 [requireUnchanged]로 다시 본다.
 */
class CharacterFormMerger(
    private val characters: CharacterRepository,
    private val novels: NovelRepository,
    private val universes: UniverseRepository,
    private val formFields: CharacterFormFields
) {
    /** 한 캐릭터의 폼이 다루는 저장 상태 전부. 쓰기 직전에 같은지 다시 견주므로 값으로 비교된다. */
    data class Stored(
        val character: Character, val novel: Novel?, val fields: List<FieldDefinition>,
        val values: Map<Long, String>, val tags: List<String>
    ) {
        val tagLine: String get() = MultiValueInput.format(tags)
    }

    /** 이름 세 칸. 한 묶음으로 견준다 — 한쪽의 성과 다른 쪽의 이름을 섞어 없던 이름을 만들지 않는다. */
    data class Name(val name: String, val last: String, val first: String) {
        fun map(form: (String) -> String) = Name(form(name), form(last), form(first))
        internal val key: String get() = Gson().toJson(listOf(name, last, first))
        internal val text: String get() {
            val rest = listOfNotNull(last.ifEmpty { null }?.let { "성 $it" }, first.ifEmpty { null }?.let { "이름(별도) $it" })
            return if (rest.isEmpty()) name else "$name (${rest.joinToString(" · ")})"
        }

        companion object {
            fun of(character: Character) = Name(character.name, character.lastName, character.firstName)
        }
    }

    /** 한 항목의 폼 쪽 세 모습 — 폼을 연 때의 원문, 그때 칸에 담긴 모양, 지금 칸의 값. */
    data class Edit<T>(val opened: T, val shown: T, val sent: T)

    /** @param label 다른 곳에서 지워진 항목을 부를 이름. */
    data class FieldEdit(val id: Long, val edit: Edit<String>, val label: String? = null)

    /** 이미지 목록과 대표 지정. 이미지를 다루지 않는 폼(PC)은 넘기지 않는다. */
    data class Images(val opened: List<String>, val sent: List<String>, val openedMain: String, val sentMain: String)

    /** 저장된 값이 폼의 칸에 담기는 모양. */
    class Shape(val line: (String) -> String, val block: (String) -> String, val field: (FieldDefinition, String) -> String)

    class Form(
        val novelId: Edit<Long?>,
        val name: Edit<Name>,
        val anotherName: Edit<String>,
        val memo: Edit<String>,
        /** 태그는 쉼표로 적은 한 줄이다. */
        val tags: Edit<String>,
        val fields: List<FieldEdit>,
        val images: Images?,
        val shape: Shape
    )

    sealed interface Outcome {
        /** 서로 다르게 고친 항목이 있다. 아무것도 쓰지 않고 묻는다. */
        data class Ask(val conflicts: List<FormMerge.Conflict>) : Outcome
        /** 폼에서 고른 작품이 지워졌다. */
        object NovelGone : Outcome
        data class Ready(val plan: Plan) : Outcome
    }

    data class Plan(
        val stored: Stored,
        val character: Character,
        val novel: Novel?,
        val fields: List<FieldDefinition>,
        val values: List<CharacterFieldValue>,
        val tags: List<String>,
        /** 폼의 값을 쓴 필드(정의 id → 값). */
        val writtenFields: Map<Long, String>,
        /** 다른 곳에서 바뀌어 그대로 둔 항목 수. */
        val keptElsewhere: Int
    ) {
        /**
         * 세계관 **안으로** 들어가는 저장이면 그 세계관. 무소속에서 들어가는 것도 이동이다 — 이관과
         * 손실 고지 없이 지나가면 옛 값이 화면 밖에 남는다.
         */
        val crossUniverseId: Long? get() = novel?.universeId.takeIf { it != stored.novel?.universeId }
        val leavingUniverse: Boolean get() = novel?.universeId == null && stored.novel?.universeId != null
    }

    /** 판정이 읽은 상태가 쓰는 순간에 달라졌다. 다시 읽고 다시 판정해야 한다. */
    class ChangedMeanwhile : Exception()

    suspend fun read(characterId: Long): Stored? {
        val character = characters.getCharacterById(characterId) ?: return null
        val novel = character.novelId?.let { novels.getNovelById(it) }
        return Stored(
            character, novel, formFields.forNovel(novel),
            characters.getValuesByCharacterList(characterId).associate { it.fieldDefinitionId to it.value },
            characters.getTagsByCharacterList(characterId).map { it.tag }
        )
    }

    /** 쓰기 트랜잭션의 첫머리에서 부른다([CharacterFormSaver.save]의 `beforeWrite`). */
    suspend fun requireUnchanged(stored: Stored) {
        if (read(stored.character.id) != stored) throw ChangedMeanwhile()
    }

    suspend fun plan(stored: Stored, form: Form, answers: List<FormMerge.Answer>): Outcome {
        val existing = stored.character
        val shape = form.shape
        val conflicts = ArrayList<FormMerge.Conflict>()
        var kept = 0

        /** @return 폼의 값을 쓰는가. */
        fun writes(item: FormMerge.Item): Boolean = when (val decision = FormMerge.decide(item, answers)) {
            FormMerge.Decision.Write -> true
            is FormMerge.Decision.Keep -> { if (decision.changedElsewhere) kept++; false }
            is FormMerge.Decision.Ask -> { conflicts.add(decision.conflict); false }
        }

        // ── 작품: 나머지 항목이 놓일 칸을 정하므로 먼저 가린다 ──
        val sentNovel = form.novelId.sent?.let { novels.getNovelById(it) }
        if (sentNovel == null && form.novelId.sent != null && form.novelId.sent != form.novelId.shown) return Outcome.NovelGone
        val takesNovel = writes(FormMerge.Item(
            KEY_NOVEL, "작품", "${form.novelId.opened}", "${form.novelId.shown}", "${form.novelId.sent}",
            "${existing.novelId}", "${existing.novelId}",
            nowText = stored.novel?.title.orEmpty(), sentText = sentNovel?.title.orEmpty()
        ))
        val novel = if (takesNovel) sentNovel else stored.novel
        val moving = novel?.universeId != stored.novel?.universeId
        val fields = if (takesNovel) formFields.forNovel(novel) else stored.fields

        // ── 기본 칸 ──
        val nowName = Name.of(existing)
        val takesName = writes(FormMerge.Item(
            KEY_NAME, "이름", form.name.opened.key, form.name.shown.key, form.name.sent.key,
            nowName.key, nowName.map(shape.line).key, nowText = nowName.text, sentText = form.name.sent.text
        ))
        val name = if (takesName) form.name.sent else nowName
        fun plain(key: String, label: String, edit: Edit<String>, now: String, form: (String) -> String): String =
            if (writes(FormMerge.Item(key, label, edit.opened, edit.shown, edit.sent, now, form(now)))) edit.sent else now
        val anotherName = plain(KEY_ANOTHER_NAME, "이명", form.anotherName, existing.anotherName, shape.line)
        val memo = plain(KEY_MEMO, "메모", form.memo, existing.memo, shape.block)
        // 태그 줄을 되쪼갠다 — 채우기와 짝인 그 함수다([Stored.tagLine]이 `format`을 썼다).
        fun tagLine(line: String) = MultiValueInput.format(MultiValueInput.parse(line))
        val takesTags = writes(FormMerge.Item(
            KEY_TAGS, "태그", form.tags.opened, tagLine(form.tags.shown), tagLine(form.tags.sent),
            stored.tagLine, tagLine(shape.line(stored.tagLine))
        ))

        // ── 이미지 ──
        var character = existing
        form.images?.let { images ->
            val now = CharacterRepresentativeImage.paths(existing.imagePaths)
            val paths = FormMerge.images(images.opened, images.sent, now)
            if (now != images.opened && paths != images.sent) kept++
            fun position(path: String): String = when {
                path.isEmpty() -> "지정 안 함"
                path !in paths -> "목록에서 빠진 이미지"
                else -> "${paths.indexOf(path) + 1}번째 이미지"
            }
            val nowMain = existing.representativeImagePath
            val takesMain = writes(FormMerge.Item(
                KEY_MAIN_IMAGE, "대표 이미지", images.openedMain, images.openedMain, images.sentMain, nowMain, nowMain,
                placeable = images.sentMain.isEmpty() || images.sentMain in paths,
                nowText = position(nowMain), sentText = position(images.sentMain)
            ))
            character = existing.copy(
                imagePaths = if (paths == now) existing.imagePaths else Gson().toJson(paths),
                representativeImagePath = CharacterRepresentativeImage.retain(if (takesMain) images.sentMain else nowMain, paths)
            )
        }

        // ── 필드 ──
        val here = fields.associateBy { it.id }
        val elsewhere = universes.getFieldsByIds(form.fields.map { it.id }.filterNot { it in here }).associateBy { it.id }
        val edits = HashMap<Long, String>()
        for ((id, edit, label) in form.fields) {
            val sent = edit.sent
            val field = here[id] ?: elsewhere[id]
            if (field == null) {
                // 다른 곳에서 지운 항목이다. 고치지 않았으면 할 일이 없고, 고쳤으면 갈 곳이 없다고 알린다.
                if (sent != edit.shown) writes(FormMerge.Item(
                    FormMerge.KEY_FIELD + id, label ?: "지워진 항목", "", "", sent, "", "", placeable = false))
                continue
            }
            val place = here[id] ?: fields.firstOrNull { it.key == field.key && it.type == field.type }
            val now = stored.values[id] ?: place?.let { stored.values[it.id] }.orEmpty()
            // 세계관을 옮기는 저장은 옛 칸의 값을 새 칸으로 나른다. 비우라는 수정은 거기 실을 수 없다.
            val placeable = place != null && !(moving && place.id != id && sent.isEmpty())
            if (writes(FormMerge.Item(
                    FormMerge.KEY_FIELD + id, field.name, edit.opened, edit.shown,
                    sent, now, shape.field(field, now), placeable
                ))) edits[checkNotNull(place).id] = sent
        }
        if (conflicts.isNotEmpty()) return Outcome.Ask(conflicts)

        val values = fields.filter { it.fieldType != FieldType.CALCULATED }.mapNotNull { field ->
            (edits[field.id] ?: stored.values[field.id]).orEmpty().ifEmpty { null }
                ?.let { CharacterFieldValue(characterId = existing.id, fieldDefinitionId = field.id, value = it) }
        }
        return Outcome.Ready(Plan(
            stored,
            character.copy(
                name = name.name, lastName = name.last, firstName = name.first, anotherName = anotherName, memo = memo,
                novelId = novel?.id, updatedAt = System.currentTimeMillis()
            ),
            novel, fields, values,
            if (takesTags) MultiValueInput.parse(form.tags.sent) else stored.tags,
            edits, kept
        ))
    }

    companion object {
        const val KEY_NOVEL = "novelId"
        const val KEY_NAME = "name"
        const val KEY_ANOTHER_NAME = "anotherName"
        const val KEY_MEMO = "memo"
        const val KEY_TAGS = "tags"
        const val KEY_MAIN_IMAGE = "mainImage"
    }
}
