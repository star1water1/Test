package com.novelcharacter.app.data.repository

import com.google.gson.GsonBuilder
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.util.GsonTypes
import com.novelcharacter.app.util.TemporalFieldResolver.Value

/**
 * What a temporal record is about. Name and image carry no field definition: a stand-in definition would surface in
 * forms, statistics and spreadsheets as a field the author never made.
 */
data class TemporalSubject(val aspect: TemporalAspect, val definition: FieldDefinition? = null) {
    init {
        require((aspect == TemporalAspect.FIELD) == (definition != null))
    }

    /** Stable inside one database, and part of the codes given to the records of one authored change. */
    val id: String get() = definition?.id?.toString() ?: aspect.name.lowercase()
    val key: String get() = definition?.key ?: checkNotNull(aspect.reservedKey)
    val field: FieldDefinition get() = checkNotNull(definition)
    val fieldId: Long get() = definition?.id ?: 0L

    fun accepts(value: Value): Boolean = when {
        value !is Value.Text -> true
        aspect == TemporalAspect.NAME -> TemporalName.parse(value.raw)?.isBlank == false
        aspect == TemporalAspect.IMAGE -> value.raw.isNotBlank()
        else -> true
    }

    companion object {
        val NAME = TemporalSubject(TemporalAspect.NAME)
        val IMAGE = TemporalSubject(TemporalAspect.IMAGE)

        fun of(definition: FieldDefinition) = TemporalSubject(TemporalAspect.FIELD, definition)
    }
}

/** The three name inputs change together, so a leftover part never hides a newly recorded display name. */
data class TemporalName(val name: String = "", val lastName: String = "", val firstName: String = "") {
    val isBlank: Boolean get() = name.isBlank() && lastName.isBlank() && firstName.isBlank()
    val displayName: String get() = Character(name = name, lastName = lastName, firstName = firstName).displayName
    val parts: List<String> get() = listOf(name, lastName, firstName)

    /** A profile always has a main name; a record may give only the family and given names. */
    fun forProfile(): TemporalName = if (name.isBlank()) copy(name = displayName) else this

    fun encode(): String = if (isBlank) "" else gson.toJson(parts)

    companion object {
        // Names are searched in their stored form, so the text must not be escaped beyond what JSON requires.
        private val gson = GsonBuilder().disableHtmlEscaping().create()

        fun of(character: Character) = TemporalName(character.name, character.lastName, character.firstName)

        /** The form [query] takes inside a stored name, or null when it would only match the punctuation between parts. */
        fun searchText(query: String): String? = gson.toJson(query).removeSurrounding("\"").takeUnless { it in setOf(",", "[", "]") }

        fun parse(raw: String): TemporalName? = runCatching { gson.fromJson<List<String?>>(raw, GsonTypes.STRING_LIST) }
            .getOrNull()?.takeIf { it.size == 3 && null !in it }
            ?.let { TemporalName(it[0].orEmpty(), it[1].orEmpty(), it[2].orEmpty()) }
    }
}
