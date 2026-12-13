package com.novelcharacter.app.data.repository

import com.novelcharacter.app.data.database.AppDatabase
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.util.AliveAtYear
import com.novelcharacter.app.util.CharacterRepresentativeImage
import com.novelcharacter.app.util.FormulaLexer
import com.novelcharacter.app.util.SemanticAlivePrecedence
import com.novelcharacter.app.util.SingletonStateChanges
import com.novelcharacter.app.util.TemporalFieldResolver.Result
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.TimeStateResolver
import com.novelcharacter.app.util.SqlInChunks
import com.novelcharacter.app.util.stringOr
import com.novelcharacter.app.util.valueKey
import org.json.JSONObject

/**
 * 한 캐릭터의 **그해까지의 모습** — 상세의 연도 보기, 공유 카드, PDF가 같은 판정을 읽는다(설계 5.2·11.1).
 *
 * 값은 시점 기록, 기존 상태 변화, 기준 프로필의 차례로 찾는다. 기록으로 정해지지 않은 값은 비워 두고 사정을 적으며,
 * 후보 중 하나를 고르지 않는다. 기준 프로필에서 가져온 값은 그해의 사실이 아니므로 [ProfileRecordNotes.references]에 남긴다.
 *
 * @property state 필드 키와 생애 키(`__birth` 등)의 값.
 * @property name 기록으로 정해진 이름. null이면 [notes]가 사정을 적거나 기준 프로필의 이름을 참고한다.
 * @property image 기록으로 정해진 대표 이미지. 빈 글자는 이미지가 없다는 기록이고 null이면 기준 이미지를 참고한다.
 * @property imageIsUndecided 대표 이미지의 기록이 있으나 쓸 수 있는 하나로 정해지지 않았다.
 * @property unreadRecords 작품에 달력이 없어 시점 기록을 이 해와 견주지 못했다.
 */
internal class CharacterAtYear private constructor(
    val year: Int,
    val state: Map<String, String>,
    val name: TemporalName?,
    val image: String?,
    val imageIsUndecided: Boolean,
    val notes: ProfileRecordNotes,
    val unreadRecords: Boolean
) {
    /** 이름과 대표 이미지를 이 해의 것으로 바꾼 사본. 저장하지 않는다. */
    fun applyTo(character: Character): Character {
        val named = name?.let { character.copy(name = it.name, lastName = it.lastName, firstName = it.firstName) } ?: character
        return when (image) {
            null -> named
            "" -> named.copy(representativeImagePath = "", imagePaths = "[]")
            else -> named.copy(representativeImagePath = image)
        }
    }

    fun fieldValues(characterId: Long, definitions: List<FieldDefinition>): List<CharacterFieldValue> = definitions.mapNotNull {
        state[it.key]?.let { value -> CharacterFieldValue(characterId = characterId, fieldDefinitionId = it.id, value = value) }
    }

    companion object {
        suspend fun load(db: AppDatabase, character: Character, definitions: List<FieldDefinition>, year: Int): CharacterAtYear = resolve(
            year, character.novelId?.let { db.novelDao().getNovelById(it) }?.standardYear, character, definitions,
            db.characterFieldValueDao().getValuesByCharacterList(character.id),
            db.characterStateChangeDao().getChangesByCharacterList(character.id),
            TemporalRecordRepository(db).recordedCharacter(character.id)
        )

        fun resolve(
            year: Int, standardYear: Int?, character: Character, definitions: List<FieldDefinition>,
            profile: List<CharacterFieldValue>, changes: List<CharacterStateChange>,
            records: TemporalRecordRepository.RecordedCharacter?
        ): CharacterAtYear = resolve(year, standardYear, CharacterRepresentativeImage.paths(character.imagePaths), definitions, profile,
            changes, records?.at(year).orEmpty(), records?.unread == true)

        /** [records]에 없는 항목은 기록이 없는 것이다. */
        fun resolve(
            year: Int, standardYear: Int?, images: List<String>, definitions: List<FieldDefinition>,
            profile: List<CharacterFieldValue>, changes: List<CharacterStateChange>,
            records: Map<TemporalSubject, Result>, unreadRecords: Boolean = false
        ): CharacterAtYear {
            val byId = definitions.associateBy { it.id }
            val base = profile.mapNotNull { value -> byId[value.fieldDefinitionId]?.let { it.key to value.value } }.toMap()
            val legacy = changes.filter { it.year <= year && !SingletonStateChanges.isSingleton(it.fieldKey) }
                .sortedWith(compareBy({ it.year }, { it.month ?: 0 }, { it.day ?: 0 })).associateBy { it.fieldKey }
            // 기준연도의 프로필은 그해의 설정이므로 참고가 아니다.
            val elsewhere = year != standardYear
            val lived = if (elsewhere) livedValues(year, definitions, changes).filterKeys { it !in legacy } else emptyMap()
            val fieldRecords = records.filterKeys { it.aspect == TemporalAspect.FIELD }.mapKeys { it.key.fieldId }

            val decided = LinkedHashMap(lived)
            val notes = LinkedHashMap<Long, String>()
            val open = hashSetOf<String>()
            val references = hashSetOf<String>()
            for (field in definitions) {
                if (field.fieldType == FieldType.CALCULATED) continue
                val result = fieldRecords[field.id]
                if (result == null || (result as? Result.Determined)?.value == Value.NoRecord) {
                    if (elsewhere && field.key !in legacy && field.key !in lived && !base[field.key].isNullOrBlank()) references += field.key
                    continue
                }
                val subject = TemporalSubject.of(field)
                val value = when (val stated = (result as? Result.Determined)?.value) {
                    is Value.Text -> stated.raw
                    Value.Clear -> ""
                    else -> null
                }
                decided[field.key] = value.orEmpty()
                if (value == null) {
                    open += field.key
                    undecidedRecord(subject, result, year)?.let { notes[field.id] = it }
                } else legacy[field.key]?.takeIf { same(subject, it.newValue, value).not() }?.let {
                    notes[field.id] = "${it.year}년 상태 변화에는 ${it.newValue.ifEmpty { "비어 있음" }}"
                }
            }

            val state = TimeStateResolver().resolveStateAtYear(base, changes, year, definitions, decided).toMutableMap()
            for (field in definitions.filter { it.fieldType == FieldType.CALCULATED }) {
                val inputs = inputsOf(field, definitions)
                if (inputs.any { it in open }) {
                    state[field.key] = ""
                    notes[field.id] = "계산에 쓰는 값이 ${year}년에 정해지지 않음 (${
                        definitions.filter { it.key in inputs && it.key in open }.joinToString(", ") { it.name }})"
                } else if (inputs.any { it in references }) references += field.key
            }

            val nameResult = records[TemporalSubject.NAME]
            val name = ((nameResult as? Result.Determined)?.value as? Value.Text)?.let { TemporalName.parse(it.raw) }?.forProfile()
            val imageResult = records[TemporalSubject.IMAGE]
            val recordedImage = (imageResult as? Result.Determined)?.value
            val image = when (recordedImage) {
                is Value.Text -> CharacterRepresentativeImage.retain(recordedImage.raw, images).ifEmpty { null }
                Value.Clear -> ""
                else -> null
            }
            val imageIsUndecided = image == null && imageResult != null && recordedImage != Value.NoRecord
            return CharacterAtYear(year, state, name, image, imageIsUndecided, ProfileRecordNotes(
                year = year,
                name = if (name == null) nameResult?.let { undecidedRecord(TemporalSubject.NAME, it, year) } else null,
                fields = notes.mapValues { (id, text) -> byId.getValue(id).name to text },
                scope = if (unreadRecords) "${year}년까지의 상태 변화(달력이 없어 시점 기록은 빠짐)" else "${year}년까지의 기록",
                image = when {
                    image != null -> null
                    recordedImage is Value.Text -> "기록된 이미지가 없어 기준 이미지"
                    else -> imageResult?.let { undecidedRecord(TemporalSubject.IMAGE, it, year) } ?: "기준 이미지".takeIf { elsewhere }
                },
                references = if (elsewhere) ProfileRecordNotes.References(
                    definitions.filter { it.key in references }.mapTo(hashSetOf()) { it.id }, name == null) else null
            ), unreadRecords)
        }

        private fun same(subject: TemporalSubject, left: String, right: String): Boolean {
            val key = subject.valueKey()
            fun value(raw: String) = if (raw.isEmpty()) Value.Clear else Value.Text(raw)
            return left == right || key(value(left)) == key(value(right))
        }

        /**
         * 출생·사망에서 나오는 나이와 생존 여부 필드의 그해 값. 기준 프로필의 나이를 다른 해의 나이로 내지 않는다.
         * 재료가 없으면 담지 않는다.
         */
        private fun livedValues(year: Int, definitions: List<FieldDefinition>, changes: List<CharacterStateChange>): Map<String, String> {
            val birth = SingletonStateChanges.pick(changes, CharacterStateChange.KEY_BIRTH)
                ?.let { it.newValue.toIntOrNull() ?: if (it.newValue.isBlank()) it.year else null }
            val aliveField = SemanticAlivePrecedence.aliveFieldOf(definitions)
            return buildMap {
                val ageField = definitions.firstOrNull { SemanticRole.fromConfig(it.config) == SemanticRole.AGE }
                if (ageField != null && birth != null) put(ageField.key, (year - birth).takeIf { it >= 0 }?.toString().orEmpty())
                if (aliveField != null) when (AliveAtYear.resolve(changes, year, aliveField)) {
                    AliveAtYear.Verdict.DEAD -> aliveField.deadValue.ifEmpty { null }
                    AliveAtYear.Verdict.ALIVE -> aliveField.aliveValue.ifEmpty { null }
                    AliveAtYear.Verdict.UNKNOWN -> null
                    AliveAtYear.Verdict.UNSET -> "".takeIf { birth != null && year < birth }
                }?.let { put(aliveField.key, it) }
            }
        }

        /** 수식이 직접 또는 다른 계산 필드를 거쳐 읽는 저장 필드의 키. */
        private fun inputsOf(field: FieldDefinition, definitions: List<FieldDefinition>): Set<String> {
            val byKey = definitions.associateBy { it.key }
            val seen = linkedSetOf<String>()
            fun visit(current: FieldDefinition) {
                val formula = runCatching { JSONObject(current.config).stringOr("formula", "") }.getOrDefault("")
                for (lexeme in FormulaLexer.lex(formula)) when (lexeme) {
                    is FormulaLexer.Lexeme.FieldRef -> if (seen.add(lexeme.key)) {
                        byKey[lexeme.key]?.takeIf { it.fieldType == FieldType.CALCULATED }?.let(::visit)
                    }
                    FormulaLexer.Lexeme.SumAllGrades -> definitions.filter { it.fieldType == FieldType.GRADE }.mapTo(seen) { it.key }
                    else -> Unit
                }
            }
            visit(field)
            return seen
        }
    }
}

/**
 * 공유할 관계 한 줄. [isReference]는 그해까지의 변화 기록이 없어 지금의 관계 설정을 참고했다는 뜻이다.
 * 세력에서 생긴 관계는 두 인물이 그해에 함께 재적할 때만 있다(관계도의 시간 보기와 같은 규칙).
 */
internal data class SharedRelationship(val otherName: String, val type: String, val isReference: Boolean) {
    companion object {
        suspend fun load(db: AppDatabase, character: Character, year: Int?): List<SharedRelationship> {
            val relationships = db.characterRelationshipDao().getRelationshipsForCharacterList(character.id)
            if (relationships.isEmpty()) return emptyList()
            val others = relationships.map { if (it.characterId1 == character.id) it.characterId2 else it.characterId1 }
            val names = SqlInChunks.flat(others.distinct(), query = db.characterDao()::getCharactersByIds)
                .associate { it.id to it.name }
            val isBaseline = year == null || year == character.novelId?.let { db.novelDao().getNovelById(it) }?.standardYear
            val recorded = year?.let { TemporalRecordRepository(db).recordedNames().at(it) }.orEmpty()
            suspend fun belongs(factionId: Long, characterId: Long) =
                db.factionMembershipDao().getAllMembershipsForPair(factionId, characterId).any { it.isActiveAtYear(checkNotNull(year)) }
            return relationships.zip(others).mapNotNull { (relationship, other) ->
                val faction = relationship.factionId
                if (year != null && faction != null && !(belongs(faction, character.id) && belongs(faction, other))) return@mapNotNull null
                val change = year?.let { db.characterRelationshipChangeDao().getChangeAtYear(relationship.id, it) }
                SharedRelationship(recorded[other] ?: names[other] ?: "?", change?.relationshipType ?: relationship.relationshipType,
                    isReference = !isBaseline && change == null)
            }
        }
    }
}
