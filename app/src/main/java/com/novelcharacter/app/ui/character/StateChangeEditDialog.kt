package com.novelcharacter.app.ui.character

import android.app.Dialog
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.Gson
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.data.model.generateEntityCode
import com.novelcharacter.app.databinding.DialogStateChangeBinding
import com.novelcharacter.app.util.BirthDateFormat
import com.novelcharacter.app.util.FieldOptionParser
import com.novelcharacter.app.util.isValidDay
import com.novelcharacter.app.util.setValidatedPositiveButton
import com.novelcharacter.app.util.showInlineError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class StateChangeEditDialog : DialogFragment() {
    private val viewModel: CharacterViewModel by viewModels({ requireParentFragment() })
    private val existing by lazy { decode(arguments?.getString(SOURCE)) }
    private val characterId get() = requireArguments().getLong(CHARACTER)

    private data class Choice(val key: String?, val label: String, val field: FieldDefinition? = null)

    private var binding: DialogStateChangeBinding? = null
    private var selected: Choice? = null
    private var pendingKey: String? = null
    private var readValue: (() -> String)? = null
    private var colorInput: ColorFieldInput? = null
    private val drafts = Bundle()
    private val colorDrafts = Bundle()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val views = DialogStateChangeBinding.inflate(LayoutInflater.from(requireContext()))
        binding = views
        val source = existing
        views.editYear.setText(savedInstanceState?.getString(YEAR) ?: source?.year?.toString())
        views.editMonth.setText(savedInstanceState?.getString(MONTH) ?: source?.month?.toString())
        views.editDay.setText(savedInstanceState?.getString(DAY) ?: source?.day?.toString())
        views.editDescription.setText(savedInstanceState?.getString(DESCRIPTION) ?: source?.description)
        savedInstanceState?.getBundle(VALUES)?.let(drafts::putAll)
        savedInstanceState?.getBundle(COLOR_DRAFTS)?.let(colorDrafts::putAll)
        source?.let { if (!drafts.containsKey(it.fieldKey)) drafts.putString(it.fieldKey, it.newValue) }
        val initialKey = if (savedInstanceState == null) source?.fieldKey else savedInstanceState.getString(FIELD)
        pendingKey = initialKey

        // Selection and drafts are restored by field key after the definitions load.
        listOf(views.spinnerFieldKey, views.editYear, views.editMonth, views.editDay,
            views.editDescription, views.editNewValue).forEach { it.isSaveEnabled = false }
        views.spinnerFieldKey.isEnabled = false
        views.spinnerFieldKey.adapter = labels(listOf(getString(R.string.state_change_fields_loading)))
        views.layoutNewValue.visibility = View.GONE

        return MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (source == null) R.string.add_state_change else R.string.edit_state_change)
            .setView(views.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create().apply {
                setValidatedPositiveButton(onShow = { loadFields(it, views, initialKey) }) { submit(views) }
            }
    }

    private fun labels(items: List<String>) = ArrayAdapter(
        requireContext(), android.R.layout.simple_spinner_item, items
    ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

    private fun loadFields(dialog: AlertDialog, views: DialogStateChangeBinding, initialKey: String?) {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
        lifecycleScope.launch {
            val fields = try {
                val character = viewModel.getCharacterByIdSuspend(characterId)
                if (character == null) null else {
                    val novel = character.novelId?.let { viewModel.getNovelById(it) }
                    viewModel.fieldsForNovel(novel)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (binding !== views || !dialog.isShowing) return@launch
            if (fields == null) {
                views.spinnerFieldKey.adapter = labels(listOf(getString(R.string.state_change_fields_unavailable)))
                return@launch
            }
            val choices = buildList {
                add(Choice(null, getString(R.string.state_change_choose_field)))
                add(Choice(CharacterStateChange.KEY_BIRTH, getString(R.string.birth)))
                add(Choice(CharacterStateChange.KEY_DEATH, getString(R.string.death)))
                add(Choice(CharacterStateChange.KEY_ALIVE, getString(R.string.alive_status)))
                for (field in fields) {
                    if (field.fieldType != FieldType.CALCULATED || existing?.fieldKey == field.key) {
                        add(Choice(field.key, field.name, field))
                    }
                }
                existing?.fieldKey?.takeIf { key -> none { it.key == key } }?.let { key ->
                    add(Choice(key, getString(R.string.state_change_missing_field, requireArguments().getString(LABEL) ?: key)))
                }
            }
            views.spinnerFieldKey.adapter = labels(choices.map { it.label })
            views.spinnerFieldKey.isEnabled = true
            val index = choices.indexOfFirst { it.key == initialKey }.coerceAtLeast(0)
            views.spinnerFieldKey.setSelection(index)
            select(views, choices[index])
            views.spinnerFieldKey.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    choices.getOrNull(position)?.let { select(views, it) }
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true
        }
    }

    private fun rememberValue() {
        val key = selected?.key ?: return
        readValue?.invoke()?.let { drafts.putString(key, it) }
        colorInput?.let { colorDrafts.putString(key, it.editorSnapshot()) }
    }

    private fun select(views: DialogStateChangeBinding, choice: Choice) {
        if (selected == choice) return
        rememberValue()
        selected = choice
        readValue = null
        colorInput = null
        views.typedValueContainer.removeAllViews()
        views.typedValueContainer.visibility = View.GONE
        views.typedValueError.visibility = View.GONE
        views.layoutNewValue.visibility = View.GONE
        views.layoutNewValue.error = null
        val key = choice.key ?: return
        val raw = drafts.getString(key).orEmpty()
        val field = choice.field
        val structured = field?.takeIf { it.fieldType == FieldType.TEXT || it.fieldType == FieldType.BODY_SIZE }
            ?.let(StructuredInputConfig::effectiveFor)
        when {
            field?.fieldType == FieldType.COLOR -> bindColor(views, field, raw)
            field != null && structured != null && structured.enabled && structured.parts.isNotEmpty() &&
                (raw.isBlank() || structured.displayValue(raw) != null) -> bindParts(views, field, structured, raw)
            else -> bindText(views, choice, raw)
        }
    }

    private fun bindText(views: DialogStateChangeBinding, choice: Choice, raw: String) {
        views.layoutNewValue.visibility = View.VISIBLE
        val input = views.editNewValue
        val field = choice.field
        val numeric = field?.fieldType == FieldType.NUMBER ||
            choice.key in setOf(CharacterStateChange.KEY_BIRTH, CharacterStateChange.KEY_DEATH)
        // Keep the stored text editable if a legacy numeric row contains non-numeric text.
        input.inputType = if (numeric && fitsNumericInput(raw)) SIGNED_NUMBER
            else InputType.TYPE_CLASS_TEXT
        input.setText(raw, false)
        readValue = { input.text.toString() }

        val options = when (field?.fieldType) {
            FieldType.SELECT -> FieldOptionParser.parseSelectOptions(field.config)
            FieldType.GRADE -> FieldOptionParser.parseGradeOptions(field.config)
            else -> emptyList()
        }
        val labels = if (choice.key == CharacterStateChange.KEY_ALIVE) listOf(
            getString(R.string.alive), getString(R.string.dead), getString(R.string.unknown)
        ) else options
        val values = if (choice.key == CharacterStateChange.KEY_ALIVE) listOf(
            CharacterStateChange.ALIVE_MARKER_ALIVE, CharacterStateChange.ALIVE_MARKER_DEAD,
            CharacterStateChange.ALIVE_MARKER_UNKNOWN
        ) else options
        views.layoutNewValue.endIconMode = if (labels.isEmpty()) TextInputLayout.END_ICON_NONE else TextInputLayout.END_ICON_CUSTOM
        if (labels.isNotEmpty()) {
            views.layoutNewValue.setEndIconDrawable(R.drawable.ic_arrow_down)
            views.layoutNewValue.endIconContentDescription = getString(R.string.state_change_value_choices)
            views.layoutNewValue.setEndIconOnClickListener {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(choice.label)
                    .setItems(labels.toTypedArray()) { _, index -> input.setText(values[index], false) }
                    .show()
            }
        }
    }

    private fun bindParts(
        views: DialogStateChangeBinding, field: FieldDefinition, config: StructuredInputConfig, raw: String
    ) {
        val baseline = config.splitValue(raw).map { it.second }
        views.typedValueContainer.visibility = View.VISIBLE
        val inputs = config.parts.mapIndexed { index, part ->
            val layout = TextInputLayout(requireContext()).apply {
                hint = part.label
                suffixText = part.suffix
            }
            TextInputEditText(requireContext()).apply {
                inputType = if (part.inputType == "number" && fitsNumericInput(baseline[index])) SIGNED_NUMBER
                    else InputType.TYPE_CLASS_TEXT
                setText(baseline[index])
                layout.addView(this)
                views.typedValueContainer.addView(layout)
            }
        }
        readValue = {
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

    private fun bindColor(views: DialogStateChangeBinding, field: FieldDefinition, raw: String) {
        val config = ColorFieldConfig.fromConfig(field.config)
        val editor = ColorFieldInput(requireContext(), field.name, config, { target ->
            val current = colorInput ?: return@ColorFieldInput
            ColorPickerSheet.open(
                childFragmentManager, field, current.raw, allowName = false,
                initialTarget = target, editorSnapshot = current.editorSnapshot()
            )
        }) { views.typedValueError.visibility = View.GONE }
        editor.setValue(raw)
        editor.restoreEditorSnapshot(colorDrafts.getString(field.key))
        colorInput = editor
        views.typedValueContainer.visibility = View.VISIBLE
        views.typedValueContainer.addView(editor)
        childFragmentManager.setFragmentResultListener(ColorPickerSheet.resultKey(field.id), this) { _, result ->
            val value = result.getString(ColorPickerSheet.RESULT_VALUE) ?: return@setFragmentResultListener
            if (selected?.field?.id == field.id) {
                colorInput?.setValue(value, changedByUser = true)
                colorInput?.restoreEditorSnapshot(result.getString(ColorPickerSheet.RESULT_EDITOR))
            } else {
                drafts.putString(field.key, value)
                colorDrafts.putString(field.key, result.getString(ColorPickerSheet.RESULT_EDITOR))
            }
        }
        readValue = { editor.raw }
    }

    private fun submit(views: DialogStateChangeBinding): Boolean {
        val yearText = views.editYear.text.toString().trim()
        val year = yearText.toIntOrNull()
        if (year == null) {
            views.layoutYear.showInlineError(getString(if (yearText.isEmpty()) R.string.year_required else R.string.enter_valid_year))
            return false
        }
        val monthText = views.editMonth.text.toString().trim()
        val month = monthText.toIntOrNull()
        if (monthText.isNotEmpty() && (month == null || month !in 1..12)) {
            views.layoutMonth.showInlineError(getString(R.string.month_valid_range))
            return false
        }
        val dayText = views.editDay.text.toString().trim()
        val day = dayText.toIntOrNull()
        if (dayText.isNotEmpty() && (day == null || !isValidDay(month, day))) {
            views.layoutDay.showInlineError(getString(R.string.day_valid_range))
            return false
        }
        val key = selected?.key
        if (key == null) {
            Toast.makeText(requireContext(), R.string.field_required, Toast.LENGTH_SHORT).show()
            return false
        }
        val source = existing
        val raw = readValue?.invoke().orEmpty()
        val value = if (key == source?.fieldKey && raw == source.newValue) raw else raw.trim()
        if (value.isBlank() && (source == null || key != source.fieldKey || value != source.newValue)) {
            if (views.layoutNewValue.visibility == View.VISIBLE) views.layoutNewValue.showInlineError(getString(R.string.value_required))
            else {
                views.typedValueError.setText(R.string.value_required)
                views.typedValueError.visibility = View.VISIBLE
            }
            return false
        }
        val change = (source ?: CharacterStateChange(characterId = characterId, year = year, fieldKey = key, newValue = value))
            .copy(year = year, month = month, day = day, fieldKey = key, newValue = value,
                code = source?.code ?: generateEntityCode(),
                description = views.editDescription.text.toString())
        parentFragmentManager.setFragmentResult(TAG, bundleOf(SOURCE to gson.toJson(change)))
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        rememberValue()
        binding?.let {
            outState.putString(YEAR, it.editYear.text.toString())
            outState.putString(MONTH, it.editMonth.text.toString())
            outState.putString(DAY, it.editDay.text.toString())
            outState.putString(DESCRIPTION, it.editDescription.text.toString())
        }
        outState.putString(FIELD, selected?.key ?: pendingKey.takeIf { selected == null })
        outState.putBundle(VALUES, Bundle(drafts))
        outState.putBundle(COLOR_DRAFTS, Bundle(colorDrafts))
    }

    override fun onDestroyView() {
        binding = null
        readValue = null
        colorInput = null
        selected = null
        super.onDestroyView()
    }

    companion object {
        const val TAG = "stateChangeEditor"
        private const val SOURCE = "source"
        private const val CHARACTER = "character"
        private const val LABEL = "label"
        private const val FIELD = "field"
        private const val YEAR = "year"
        private const val MONTH = "month"
        private const val DAY = "day"
        private const val DESCRIPTION = "description"
        private const val VALUES = "values"
        private const val COLOR_DRAFTS = "colorDrafts"
        private const val SIGNED_NUMBER = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or
            InputType.TYPE_NUMBER_FLAG_DECIMAL
        private val decimalInput = Regex("[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)")
        private val gson = Gson()

        private fun fitsNumericInput(raw: String) = raw.isEmpty() || decimalInput.matches(raw)

        private fun decode(value: String?): CharacterStateChange? =
            value?.let { gson.fromJson(it, CharacterStateChange::class.java) }

        fun result(bundle: Bundle): CharacterStateChange? = decode(bundle.getString(SOURCE))

        fun newInstance(characterId: Long, existing: CharacterStateChange?, label: String?) =
            StateChangeEditDialog().apply {
                arguments = bundleOf(CHARACTER to characterId, SOURCE to existing?.let { gson.toJson(it) }, LABEL to label)
            }
    }
}
