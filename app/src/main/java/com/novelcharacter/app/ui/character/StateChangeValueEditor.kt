package com.novelcharacter.app.ui.character

import android.text.InputType
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.data.model.TemporalAspect
import com.novelcharacter.app.data.repository.TemporalName
import com.novelcharacter.app.data.repository.TemporalSubject
import com.novelcharacter.app.databinding.ViewStateChangeValueBinding
import com.novelcharacter.app.databinding.ViewTemporalImageValueBinding
import com.novelcharacter.app.util.BirthDateFormat
import com.novelcharacter.app.util.FieldOptionParser
import com.novelcharacter.app.util.loadCharacterThumbnail
import com.novelcharacter.app.util.showInlineError
import kotlinx.coroutines.CoroutineScope

/** A value editor shared by dated state changes and authored temporal facts. The host owns drafts and picker results. */
internal class StateChangeValueEditor(
    private val binding: ViewStateChangeValueBinding,
    private val onChanged: () -> Unit = {}
) {
    private val context get() = binding.root.context
    private var reader: (() -> String)? = null
    private var color: ColorFieldInput? = null
    private var showImage: ((String) -> Unit)? = null
    val raw: String get() = reader?.invoke().orEmpty()
    val colorSnapshot: String? get() = color?.editorSnapshot()

    init {
        binding.root.isSaveFromParentEnabled = false
        binding.editNewValue.doAfterTextChanged { onChanged() }
    }

    /** @param raw null hides the editor. */
    fun bind(
        subject: TemporalSubject,
        raw: String?,
        scope: CoroutineScope,
        colorSnapshot: String?,
        pickColor: (target: Int) -> Unit,
        pickImage: () -> Unit
    ) {
        bind(subject.key.takeIf { raw != null && subject.aspect == TemporalAspect.FIELD }, subject.definition?.name.orEmpty(),
            subject.definition, raw.orEmpty(), colorSnapshot, pickColor)
        if (raw == null) return
        when (subject.aspect) {
            TemporalAspect.FIELD -> Unit
            TemporalAspect.NAME -> bindName(raw)
            TemporalAspect.IMAGE -> bindImage(raw, scope, pickImage)
        }
    }

    fun bind(
        key: String?,
        label: String,
        field: FieldDefinition?,
        raw: String,
        colorSnapshot: String? = null,
        pickColor: (target: Int) -> Unit = {}
    ) {
        reader = null
        color = null
        showImage = null
        binding.root.isVisible = key != null
        binding.typedValueContainer.removeAllViews()
        binding.typedValueContainer.isVisible = false
        binding.typedValueError.isVisible = false
        binding.layoutNewValue.isVisible = false
        binding.layoutNewValue.error = null
        if (key == null) return
        val structure = field?.takeIf { it.fieldType == FieldType.TEXT || it.fieldType == FieldType.BODY_SIZE }
            ?.let(StructuredInputConfig::effectiveFor)
        when {
            field?.fieldType == FieldType.COLOR -> {
                val config = ColorFieldConfig.fromConfig(field.config)
                val editor = ColorFieldInput(context, label, config, pickColor) { changedByUser ->
                    binding.typedValueError.isVisible = false
                    if (changedByUser) onChanged()
                }
                editor.setValue(raw)
                editor.restoreEditorSnapshot(colorSnapshot)
                color = editor
                binding.typedValueContainer.isVisible = true
                binding.typedValueContainer.addView(editor)
                reader = { editor.raw }
            }
            field != null && structure != null && structure.enabled && structure.parts.isNotEmpty() &&
                (raw.isBlank() || structure.displayValue(raw) != null) -> bindParts(field, structure, raw)
            else -> bindText(key, label, field, raw)
        }
    }

    fun acceptColor(value: String, snapshot: String?) {
        color?.setValue(value, changedByUser = true)
        color?.restoreEditorSnapshot(snapshot)
    }

    fun acceptImage(path: String) {
        showImage?.invoke(path)
        binding.typedValueError.isVisible = false
        onChanged()
    }

    private fun bindName(raw: String) {
        binding.root.isVisible = true
        binding.typedValueContainer.isVisible = true
        val stored = TemporalName.parse(raw) ?: TemporalName()
        val inputs = listOf(
            stored.name to R.string.character_name,
            stored.lastName to R.string.hint_last_name,
            stored.firstName to R.string.hint_first_name
        ).map { (part, label) -> addTextInput(context.getString(label), part) }
        reader = {
            val parts = inputs.map { it.text.toString() }
            if (parts == stored.parts) raw else parts.map { it.trim() }.let { TemporalName(it[0], it[1], it[2]).encode() }
        }
    }

    private fun addTextInput(label: String, text: String): TextInputEditText {
        val layout = TextInputLayout(context).apply { hint = label }
        return TextInputEditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(text)
            doAfterTextChanged {
                binding.typedValueError.isVisible = false
                onChanged()
            }
            layout.addView(this)
            binding.typedValueContainer.addView(layout)
        }
    }

    private fun bindImage(raw: String, scope: CoroutineScope, pick: () -> Unit) {
        binding.root.isVisible = true
        binding.typedValueContainer.isVisible = true
        val views = ViewTemporalImageValueBinding.inflate(LayoutInflater.from(context), binding.typedValueContainer, true)
        var chosen = raw
        val show = { path: String ->
            chosen = path
            views.temporalImagePreview.isVisible = path.isNotBlank()
            views.temporalImagePreview.contentDescription = context.temporalImageLabel(path)
            if (path.isNotBlank()) views.temporalImagePreview.loadCharacterThumbnail(path, scope, PREVIEW_PX) { chosen == path }
        }
        show(raw)
        showImage = show
        views.chooseTemporalImage.setOnClickListener { pick() }
        reader = { chosen }
    }

    fun showValueRequired() {
        if (binding.layoutNewValue.isVisible) {
            binding.layoutNewValue.showInlineError(context.getString(R.string.value_required))
        } else {
            binding.typedValueError.setText(R.string.value_required)
            binding.typedValueError.isVisible = true
        }
    }

    private fun bindText(key: String, label: String, field: FieldDefinition?, raw: String) {
        binding.layoutNewValue.isVisible = true
        val input = binding.editNewValue
        val numeric = field?.fieldType == FieldType.NUMBER ||
            key == CharacterStateChange.KEY_BIRTH || key == CharacterStateChange.KEY_DEATH
        input.inputType = if (numeric && fitsNumericInput(raw)) SIGNED_NUMBER else InputType.TYPE_CLASS_TEXT
        input.setText(raw, false)
        reader = { input.text.toString() }
        val options = when (field?.fieldType) {
            FieldType.SELECT -> FieldOptionParser.parseSelectOptions(field.config)
            FieldType.GRADE -> FieldOptionParser.parseGradeOptions(field.config)
            else -> emptyList()
        }
        val labels = if (key == CharacterStateChange.KEY_ALIVE) listOf(
            context.getString(R.string.alive), context.getString(R.string.dead), context.getString(R.string.unknown)
        ) else options
        val values = if (key == CharacterStateChange.KEY_ALIVE) listOf(
            CharacterStateChange.ALIVE_MARKER_ALIVE, CharacterStateChange.ALIVE_MARKER_DEAD,
            CharacterStateChange.ALIVE_MARKER_UNKNOWN
        ) else options
        binding.layoutNewValue.endIconMode = if (labels.isEmpty()) TextInputLayout.END_ICON_NONE else TextInputLayout.END_ICON_CUSTOM
        if (labels.isNotEmpty()) {
            binding.layoutNewValue.setEndIconDrawable(R.drawable.ic_arrow_down)
            binding.layoutNewValue.endIconContentDescription = context.getString(R.string.state_change_value_choices)
            binding.layoutNewValue.setEndIconOnClickListener {
                MaterialAlertDialogBuilder(context).setTitle(label)
                    .setItems(labels.toTypedArray()) { _, index -> input.setText(values[index], false) }
                    .show()
            }
        }
    }

    private fun bindParts(field: FieldDefinition, config: StructuredInputConfig, raw: String) {
        val baseline = config.splitValue(raw).map { it.second }
        binding.typedValueContainer.isVisible = true
        val inputs = config.parts.mapIndexed { index, part ->
            val layout = TextInputLayout(context).apply {
                hint = part.label
                suffixText = part.suffix
            }
            TextInputEditText(context).apply {
                inputType = if (part.inputType == "number" && fitsNumericInput(baseline[index])) SIGNED_NUMBER
                    else InputType.TYPE_CLASS_TEXT
                setText(baseline[index])
                doAfterTextChanged {
                    binding.typedValueError.isVisible = false
                    onChanged()
                }
                layout.addView(this)
                binding.typedValueContainer.addView(layout)
            }
        }
        reader = {
            val parts = inputs.map { it.text.toString().trim() }
            when {
                parts == baseline -> raw
                parts.all { it.isEmpty() } -> ""
                else -> config.joinValues(parts).let {
                    if (BirthDateFormat.isBirthDateField(field)) BirthDateFormat.canonicalOrNull(it) ?: it else it
                }
            }
        }
    }

    companion object {
        private const val PREVIEW_PX = 384
        private const val SIGNED_NUMBER = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or
            InputType.TYPE_NUMBER_FLAG_DECIMAL
        private val decimalInput = Regex("[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)")
        private fun fitsNumericInput(raw: String) = raw.isEmpty() || decimalInput.matches(raw)
    }
}
