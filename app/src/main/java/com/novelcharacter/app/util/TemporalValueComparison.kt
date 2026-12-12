package com.novelcharacter.app.util

import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.util.TemporalFieldResolver.Value
import com.novelcharacter.app.util.color.ColorValue

/** Equality for a subject's recorded values. */
internal fun TemporalSubject.valueKey(): (Value) -> Any = when (aspect) {
    TemporalAspect.FIELD -> TemporalValueComparison(field)::key
    TemporalAspect.NAME -> { value -> (value as? Value.Text)?.let { TemporalName.parse(it.raw) } ?: value }
    TemporalAspect.IMAGE -> { value -> (value as? Value.Text)?.let { ImagePathMatch.canonical(it.raw) } ?: value }
}

/** Uses the field's stored meaning for equality and keeps display text as evidence. */
internal class TemporalValueComparison(private val field: FieldDefinition) {
    private val type = field.fieldType
    private val structure = StructuredInputConfig.effectiveFor(field)
    private val multi = type == FieldType.TEXT && FieldValueTokenizer.isMultiToken(field)
    private val colorMode = if (type == FieldType.COLOR) ColorFieldConfig.fromConfig(field.config).mode else null

    fun key(value: Value): Any {
        if (value !is Value.Text) return value
        val text = value.raw
        return when (type) {
            FieldType.NUMBER -> number(text) ?: value
            FieldType.COLOR -> ColorValue.parseList(text, checkNotNull(colorMode))
                .takeIf { it.isNotEmpty() && !ColorValue.hasUnquotedRgb(text, colorMode) }
                ?.map { token -> token.slot to (ColorValue.exactRgb(token.raw) ?: token.raw) } ?: value
            FieldType.TEXT, FieldType.BODY_SIZE -> when {
                structure.displayValue(text) != null -> structure.splitValue(text).mapIndexed { index, (_, part) ->
                    if (structure.parts[index].inputType == "number") number(part) ?: part else part
                }
                multi && !structure.enabled -> FieldValueTokenizer.splitMulti(text).takeIf { it.isNotEmpty() } ?: value
                else -> value
            }
            FieldType.MULTI_TEXT -> FieldValueTokenizer.splitMulti(text).takeIf { it.isNotEmpty() } ?: value
            FieldType.SELECT, FieldType.GRADE, FieldType.CALCULATED, null -> value
        }
    }

    private fun number(text: String) = try {
        text.trim().toBigDecimalOrNull()?.stripTrailingZeros()
    } catch (_: ArithmeticException) {
        null
    }
}
