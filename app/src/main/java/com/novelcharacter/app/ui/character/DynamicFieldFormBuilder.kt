package com.novelcharacter.app.ui.character

import com.novelcharacter.app.util.stringOrNull
import android.content.Context
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.DisplayFormat
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.ColorFieldConfig
import com.novelcharacter.app.data.model.RequiredEnforcement
import com.novelcharacter.app.data.model.RequiredFieldMark
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.util.BirthDateFormat
import com.novelcharacter.app.util.RequiredFieldGaps
import com.novelcharacter.app.util.color.ColorPalette
import com.novelcharacter.app.util.color.ColorValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.novelcharacter.app.ui.common.setAdapterWithRowLimit

/**
 * 동적 필드 편집 폼 빌더 — [DynamicFieldRenderer](읽기 전용 표시)와 대칭을 이루는 편집용 공용 모듈.
 * CharacterEditFragment에 갇혀 있던 폼 구성/값 적재/수집/검증 로직을 컨테이너 주입형으로 추출하여
 * 캐릭터 편집 화면과 보충탭 인라인 편집 등 어떤 화면에서도 재사용할 수 있다.
 *
 * 호스트 계약:
 * - [fieldDefinitions]를 설정한 뒤 [buildForm]을 호출한다.
 *   (**구역은 따로 받지 않는다** — 필드 정의가 이미 자기 구역을 들고 있고, 자동완성이
 *   구역을 묻지 않게 되면서 마지막 소비처가 없어졌다. B-129 확장, 2026.08.22.)
 * - 사용자 입력 변경 시 [onFieldChanged]가 호출된다(더티 플래그 훅).
 * - 회전 보존은 [saveStateTo]/[restoreFieldValues], 영구 드래프트는 [widgetStateStrings]를 쓴다.
 */
class DynamicFieldFormBuilder(
    private val containerGetter: () -> LinearLayout,
    private val contextGetter: () -> Context?,
    private val scopeGetter: () -> CoroutineScope,
    private val isAlive: () -> Boolean,
    private val fragmentManagerGetter: () -> FragmentManager?,
    private val viewModel: CharacterViewModel,
    private val onFieldChanged: () -> Unit
) {

    var fieldDefinitions: List<FieldDefinition> = emptyList()

    /**
     * 지금 고른 작품 — 실루엣 편집기의 상대 생성·분포·작품 평균이 이 축으로 모인다.
     * 설정되지 않으면 그 셋이 재료 없이 조용히 빠진다(호스트가 작품을 모르는 화면).
     */
    var currentNovelId: Long? = null

    /**
     * 폼이 이 캐릭터의 작품으로 **다 섰는가** — 호스트가 작품 선택이 정해졌는지로 답한다.
     * 다 서기 전의 폼(회전 복원의 전역 필드 부트스트랩 폼)을 보고 실루엣 편집기를 닫지
     * 않기 위해서다([SilhouetteRebindRule]). 신호가 없는 호스트는 종전 판정 그대로 —
     * **목록이 비어 있지 않으면** 다 선 것으로 본다(아직 조회 중인 빈 목록에서 닫지 않는다).
     */
    var formSettled: () -> Boolean = { fieldDefinitions.isNotEmpty() }
    /**
     * 필드별 ✨ AI 추천 진입 훅 — 호스트가 설정하면 편집 가능 필드(CALCULATED·미지 타입 제외)에
     * 🎲과 같은 문법의 ✨ 버튼이 붙는다. null이면 폼은 기존과 동일하게 렌더된다.
     */
    var aiSuggestHandler: ((FieldDefinition) -> Unit)? = null
    private val fieldInputMap = mutableMapOf<Long, Any>() // fieldDefinitionId -> input widget
    var colorImages: () -> List<String> = { emptyList() }
    private val pendingColorNames = linkedMapOf<Long, MutableMap<String, String>>()
    private val colorPaletteHeaders = hashMapOf<String, ColorPaletteHeader>()
    private val palettePickerActions = hashMapOf<Long, (Int) -> Unit>()
    private val paletteLockOverrides = Bundle()
    private var paletteUndo: Map<FieldDefinition, ColorPalette.Edit> = emptyMap()
    /** 배색 적용의 짝 전·후 — 필드 id → (전, 후). 되돌리기는 지금 짝이 '후'와 같을 때만 '전'으로(설계 6-5). */
    private var paletteOwnerUndo: Map<Long, Pair<List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit>, List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit>>> = emptyMap()
    private var paletteSnackbar: Snackbar? = null

    private fun colorInput(field: FieldDefinition): String =
        (fieldInputMap[field.id] as? ColorFieldInput)?.raw.orEmpty()

    /**
     * 캐릭터의 색(짝)을 정할 수 있는 폼인가 — 캐릭터 편집·보충 탭이 켠다(설계 color_owner_override 6-1).
     * [ownerCharacterId]는 공통 기본색 범위 문구에서 '이 캐릭터'를 빼는 데만 쓴다(새 캐릭터는 -1).
     */
    var ownerColorsEnabled: Boolean = false
    var ownerCharacterId: Long = -1L

    /** 저장 전 짝 — 세 상태(6-1-1). 저장된 짝은 [setStoredOwnerColors]가 관측 쿼리에서 넣는다. */
    private var ownerColorEdits = com.novelcharacter.app.util.color.OwnerColorEdits()
    private var storedOwnerColors: Map<Long, List<com.novelcharacter.app.data.model.ColorOverrideRow>> = emptyMap()

    private var ownerObserveJob: kotlinx.coroutines.Job? = null

    /**
     * 이 폼이 고치는 캐릭터를 정하고 그 짝을 관측한다(설계 5-1·6-1-1). 다른 캐릭터로 바뀌면 저장 전 편집을 버린다 —
     * 앞 캐릭터의 저장 전 짝이 뒤 캐릭터에 저장되지 않게. 새 캐릭터(-1)는 관측할 짝이 없다.
     */
    private var ownerBoundId: Long? = null

    fun bindOwner(characterId: Long) {
        ownerColorsEnabled = true
        if (characterId == ownerBoundId && (ownerObserveJob?.isActive == true || characterId <= 0)) return
        // 처음 묶을 때는 버리지 않는다 — 회전·초안이 먼저 되살린 저장 전 짝이다.
        if (ownerBoundId != null && ownerBoundId != characterId) ownerColorEdits.clearAll()
        ownerBoundId = characterId
        ownerCharacterId = characterId
        ownerObserveJob?.cancel()
        storedOwnerColors = emptyMap()
        refreshOwnerColors()
        val app = contextGetter()?.applicationContext as? com.novelcharacter.app.NovelCharacterApp ?: return
        if (characterId <= 0) { ownerObserveJob = null; return }
        ownerObserveJob = scopeGetter().launch {
            app.database.characterColorOverrideDao().observeByOwner(characterId).collect { rows ->
                if (isAlive()) setStoredOwnerColors(rows)
            }
        }
    }

    /** 저장된 짝이 바뀌었다(관측) — '그대로'인 키는 따라가고, 저장 전 편집이 있는 키는 폼이 이긴다. */
    fun setStoredOwnerColors(rows: List<com.novelcharacter.app.data.model.ColorOverrideRow>) {
        storedOwnerColors = rows.groupBy { it.fieldDefinitionId }
        refreshOwnerColors()
    }

    fun ownerColorsForSave(): List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit> =
        if (ownerColorsEnabled) ownerColorEdits.all() else emptyList()

    private fun ownerRowsOf(fieldId: Long): List<com.novelcharacter.app.data.model.ColorOverrideRow> =
        ownerColorEdits.effective(fieldId, storedOwnerColors[fieldId].orEmpty())

    private fun refreshOwnerColors() {
        if (!ownerColorsEnabled) return
        for ((id, widget) in fieldInputMap) (widget as? ColorFieldInput)?.setOwnerRows(ownerRowsOf(id))
        colorPaletteHeaders.values.forEach { it.bind(::colorInput) }
    }

    private fun clearPaletteUndo() {
        paletteUndo = emptyMap()
        paletteOwnerUndo = emptyMap()
        paletteSnackbar?.dismiss()
        paletteSnackbar = null
    }

    private fun applyColorPalette(group: List<FieldDefinition>, result: Bundle) {
        clearPaletteUndo()
        val changes = linkedMapOf<FieldDefinition, ColorPalette.Edit>()
        val previousEditors = group.associate { it.id to (fieldInputMap[it.id] as? ColorFieldInput)?.editorSnapshot() }
        for (field in group) {
            val input = fieldInputMap[field.id] as? ColorFieldInput ?: continue
            val next = result.getString(field.id.toString()) ?: continue
            val previous = input.raw
            if (previous == next) continue
            changes[field] = ColorPalette.Edit(previous, next, ColorFieldConfig.fromConfig(field.config))
            input.setValue(next)
            input.restoreEditorSnapshot(result.getBundle(ColorPaletteSheet.RESULT_EDITORS)?.getString(field.id.toString()))
        }
        // 말로 적힌 칸에 적용한 색은 값을 바꾸지 않고 이 캐릭터의 색으로 붙는다(결정 ②).
        val ownerChanges = linkedMapOf<Long, Pair<List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit>, List<com.novelcharacter.app.util.color.OwnerColorEdits.Edit>>>()
        val owned = result.getBundle(ColorPaletteSheet.RESULT_OWNER)
        if (ownerColorsEnabled && owned != null) for (field in group) {
            val lines = owned.getStringArrayList(field.id.toString()) ?: continue
            val before = ownerColorEdits.forField(field.id)
            for (line in lines) {
                val (slot, word, color) = ColorPickerSheet.decodeOwnerLine(line) ?: continue
                if (color != null) ownerColorEdits.set(field.id, slot, word, color)
            }
            val after = ownerColorEdits.forField(field.id)
            if (after != before) ownerChanges[field.id] = before to after
            (fieldInputMap[field.id] as? ColorFieldInput)?.setOwnerRows(ownerRowsOf(field.id))
        }
        if (ownerChanges.isNotEmpty()) colorPaletteHeaders.values.forEach { it.bind(::colorInput) }
        if (changes.isEmpty() && ownerChanges.isEmpty()) return
        onFieldChanged()
        paletteOwnerUndo = ownerChanges
        paletteUndo = changes
        paletteSnackbar = Snackbar.make(containerGetter(), R.string.color_palette_applied, 10_000).apply {
            setAction(R.string.color_palette_undo) {
                val restored = paletteUndo.mapValues { (field, change) -> change.restore(colorInput(field)) }
                val ownerUndo = paletteOwnerUndo
                // 짝 쪽이 어긋나도(적용 뒤 손으로 고쳤으면) 배색 되돌리기 전체가 만료된다 — 반쪽 배색을 남기지 않는다.
                val ownerIntact = ownerUndo.all { (id, change) -> ownerColorEdits.forField(id) == change.second }
                clearPaletteUndo()
                if (restored.values.none { it == null } && ownerIntact) {
                    for ((id, change) in ownerUndo) {
                        ownerColorEdits.replaceField(id, change.first)
                        (fieldInputMap[id] as? ColorFieldInput)?.setOwnerRows(ownerRowsOf(id))
                    }
                    if (ownerUndo.isNotEmpty()) colorPaletteHeaders.values.forEach { it.bind(::colorInput) }
                    if (ownerUndo.isNotEmpty() && restored.isEmpty()) onFieldChanged()
                    restored.forEach { (field, value) ->
                        if (value != null) (fieldInputMap[field.id] as? ColorFieldInput)?.let { input ->
                            input.setValue(value)
                            input.restoreEditorSnapshot(previousEditors[field.id])
                        }
                    }
                    if (restored.isNotEmpty()) onFieldChanged()
                }
            }
            addCallback(object : Snackbar.Callback() {
                override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                    if (paletteSnackbar === transientBottomBar) {
                        paletteUndo = emptyMap()
                        paletteOwnerUndo = emptyMap()
                        paletteSnackbar = null
                    }
                }
            })
            show()
        }
    }

    fun colorNamesForSave(): Map<Long, Map<String, String>> =
        pendingColorNames.mapValues { (_, names) -> names.toMap() }

    private fun colorNameDraft(): String? {
        if (pendingColorNames.isEmpty()) return null
        return org.json.JSONObject().apply {
            pendingColorNames.forEach { (id, names) -> put(id.toString(), org.json.JSONObject(names)) }
        }.toString()
    }

    private fun colorEditorDraft(): String = org.json.JSONObject().apply {
        fieldInputMap.forEach { (id, widget) ->
            (widget as? ColorFieldInput)?.editorSnapshot()?.let { put(id.toString(), it) }
        }
    }.toString()

    /**
     * 동적 스피너의 *코드가 고른 위치* — 뒤늦은 `onItemSelected`를 사용자 선택과 가른다.
     * 스피너를 코드로 고를 때는 언제나 [selectQuietly]를 거친다(판정 근거는 [SpinnerChangeGate]).
     */
    private val spinnerGate = com.novelcharacter.app.util.SpinnerChangeGate()

    /** 코드가 스피너를 고른다 — 이 선택의 콜백은 더티를 세우지 않는다. */
    private fun selectQuietly(widget: Spinner, position: Int) {
        spinnerGate.markProgrammatic(widget, position)
        widget.setSelection(position)
    }

    private fun getString(resId: Int): String = contextGetter()?.getString(resId) ?: ""
    private fun getString(resId: Int, arg: Any): String = contextGetter()?.getString(resId, arg) ?: ""

    /**
     * 입력 위젯의 현재 값 직렬화 — 회전 Bundle과 영구 드래프트가 같은 포맷을 공유한다.
     *
     * **스피너는 위치가 아니라 값으로 담는다**(2026.08.22). 위치로 담으면 옵션 목록이
     * 바뀐 뒤 되살릴 때 엉뚱한 것을 고르고, 무엇보다 **고아 값**(지금 옵션에 없지만 저장된
     * 값 — [loadFieldValues]가 스피너 맨 뒤에 덧붙여 보존한다)의 자리가 언제나 *덧붙이기 전*
     * 어댑터의 범위 밖이라 되살리기가 조용히 건너뛰었다. 그러면 선택이 '선택 없음'으로
     * 남고 [collectFieldValues]가 빈 값을 걷어, **회전 한 번에 그 값이 지워진다.**
     * 값으로 담으면 되살리기가 [loadFieldValues]와 **같은 규칙**(찾거나, 없으면 덧붙인다)을 쓴다.
     */
    private fun widgetStateString(widget: Any): String = when (widget) {
        is ColorFieldInput -> widget.raw
        is MaterialAutoCompleteTextView -> widget.text.toString()
        is TextInputEditText -> widget.text.toString()
        // 걷는 자리와 같은 판정이다 — 0번은 '선택 없음'이라 빈 값이다([collectFieldValues]).
        is Spinner -> if (widget.selectedItemPosition > 0) widget.selectedItem?.toString().orEmpty() else ""
        is LinearLayout -> {
            val parts = mutableListOf<String>()
            for (i in 0 until widget.childCount) {
                val partLayout = widget.getChildAt(i) as? TextInputLayout
                parts.add(partLayout?.editText?.text?.toString() ?: "")
            }
            parts.joinToString("\u001F")
        }
        else -> ""
    }

    /** 회전 보존: 동적 필드 입력값을 Bundle에 기록한다 (onSaveInstanceState용) */
    fun saveStateTo(outState: Bundle) {
        outState.putString(STATE_FORMAT_KEY, FORMAT_SPINNER_VALUE.toString())
        // 토글은 위젯 표에 없으므로 따로 담는다 — 담지 않으면 회전 한 번에 사용자가 끈 것이
        // 켬으로 돌아가고, 그 저장이 이력을 다시 세운다. 키가 `__`로 시작해 필드 id와 부딪치지
        // 않는다(R-40 — 같은 꾸러미의 다른 표식과 같은 관행).
        deathWhileAliveLinked?.let { outState.putBoolean(STATE_DEATH_LINK_KEY, it) }
        openedDeathLink?.let { outState.putBoolean(STATE_OPENED_DEATH_LINK, it) }
        outState.putString(STATE_OPENED_VALUES, openedValuesDraft())
        colorNameDraft()?.let { outState.putString(STATE_COLOR_NAMES, it) }
        ownerColorEdits.encode()?.let { outState.putString(STATE_OWNER_COLORS, it) }
        outState.putString(STATE_COLOR_EDITORS, colorEditorDraft())
        if (!paletteLockOverrides.isEmpty) outState.putBundle(STATE_PALETTE_LOCKS, Bundle(paletteLockOverrides))
        for (field in fieldDefinitions) {
            val widget = fieldInputMap[field.id] ?: continue
            val fieldType = FieldType.fromName(field.type)
            if (fieldType == FieldType.CALCULATED) continue
            outState.putString(field.id.toString(), widgetStateString(widget))
        }
    }

    /** 영구 드래프트용: 동적 필드 입력값을 맵으로 수집한다 (CharacterDraftPrefs.Draft.fieldValues 포맷) */
    fun widgetStateStrings(): Map<String, String> {
        val fieldValues = mutableMapOf<String, String>()
        for (field in fieldDefinitions) {
            val widget = fieldInputMap[field.id] ?: continue
            if (FieldType.fromName(field.type) == FieldType.CALCULATED) continue
            fieldValues[field.id.toString()] = widgetStateString(widget)
        }
        // **꾸러미가 제 형식을 스스로 말한다**(R-58) — 드래프트는 앱 판올림을 넘어 살아남으므로,
        // 옛 판이 적은 *위치*와 새 판이 적는 *값*을 읽는 자리가 가릴 수 있어야 한다.
        // 키가 `__`로 시작해 필드 id(숫자)와 부딪치지 않는다(R-40).
        //
        // ⚠️ **빈 묶음에는 붙이지 않는다.** 부르는 쪽이 *"빈 묶음이면 소비하지 않는다"*로
        // 무음 유실을 막고 있는데(폼 적재 전에 담긴 드래프트가 그 모양이다), 표식을 무조건
        // 넣으면 그 묶음이 더는 비어 보이지 않아 **필드값이 전량 삭제된다.**
        if (fieldValues.isNotEmpty()) fieldValues[STATE_FORMAT_KEY] = FORMAT_SPINNER_VALUE.toString()
        if (fieldValues.isNotEmpty()) colorNameDraft()?.let { fieldValues[STATE_COLOR_NAMES] = it }
        if (fieldValues.isNotEmpty()) fieldValues[STATE_COLOR_EDITORS] = colorEditorDraft()
        if (fieldValues.isNotEmpty()) fieldValues[STATE_OPENED_VALUES] = openedValuesDraft()
        // '되돌림'(지움 표시)까지 초안에 담는다 — 빼면 다시 열 때 저장된 짝이 되살아난다(6-1-1).
        if (fieldValues.isNotEmpty()) ownerColorEdits.encode()?.let { fieldValues[STATE_OWNER_COLORS] = it }
        return fieldValues
    }

    // ===== 🎲 랜덤 값 생성 / ✨ AI 추천 — 인라인 액션 버튼 =====

    private fun createInlineActionButton(
        context: Context,
        density: Float,
        label: String,
        action: () -> Unit
    ): com.google.android.material.button.MaterialButton {
        return com.google.android.material.button.MaterialButton(
            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = label; textSize = 14f; minWidth = 0; minimumWidth = 0
            setPadding((8 * density).toInt(), 0, (8 * density).toInt(), 0)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { action() }
        }
    }

    private fun createDiceButton(context: Context, density: Float, action: () -> Unit) =
        createInlineActionButton(context, density, "🎲", action)

    /**
     * 실루엣 편집기 진입 — 🎲·✨과 같은 문법의 인라인 버튼이다(설계 5-4-4).
     * 🎲도 같은 시트를 열지만 이쪽은 그림부터, 저쪽은 생성 패널부터 시작한다.
     */
    private fun createSilhouetteButton(context: Context, density: Float, action: () -> Unit) =
        createInlineActionButton(context, density, "🧍", action).apply {
            contentDescription = getString(R.string.silhouette_editor_open)
        }

    /**
     * **이 캐릭터의 사망 이력 연동** — 폼이 그린 토글의 현재 값. `null`이면 토글이 없다
     * (사망연도 역할 필드가 폼에 없거나, 그 필드의 설정이 꺼져 있다).
     *
     * 값은 **저장과 함께** 쓰인다([CharacterSaveCoordinator]) — 신규 캐릭터는 저장 전까지
     * id가 없어 즉시 쓰기를 할 자리가 없고, 폼 규약도 본체·필드·시맨틱 값을 한 저장으로 넘긴다.
     */
    var deathWhileAliveLinked: Boolean? = null
        private set

    /** 폼이 그린 토글 버튼 — 적재가 DB 값을 심을 때 체크 상태를 맞춘다. */
    private val deathLinkButtons = mutableMapOf<Long, com.google.android.material.button.MaterialButton>()

    /** 폼 적재가 DB의 현재 토글 값을 심는다(회전 복원도 이 문을 쓴다). */
    fun setDeathWhileAliveLinked(linked: Boolean?) {
        deathWhileAliveLinked = linked
    }

    /**
     * 사망연도 필드 오른쪽의 **사망 이력 연동 토글** — 🎲·✨·ⓘ와 같은 인라인 문법(요청 ③).
     *
     * 필드 설정이 꺼져 있으면 버튼을 만들지 않는다(R-24 — 성립하지 않는 조합의 설정은 보이지
     * 않는다). 켬/끔은 버튼의 체크 상태로 보이고, 누르면 바뀐 상태를 토스트로 말한다 —
     * 인라인 버튼에는 목적문을 세울 자리가 없고, 그 설명은 필드 편집 창의 목적문이 든다.
     */
    private fun createDeathLinkButtonOrNull(
        context: Context,
        density: Float,
        field: FieldDefinition
    ): com.google.android.material.button.MaterialButton? {
        if (SemanticRole.fromConfig(field.config) != SemanticRole.DEATH_YEAR) return null
        if (!com.novelcharacter.app.util.DeathWhileAliveLink.enabledInConfig(field.config)) return null
        // 폼이 아직 DB 값을 심지 않았으면 필드 설정을 따른다(= 켬).
        if (deathWhileAliveLinked == null) deathWhileAliveLinked = true
        val button = createInlineActionButton(context, density, "†") {}
        deathLinkButtons[field.id] = button
        button.isCheckable = true
        button.isChecked = deathWhileAliveLinked == true
        button.contentDescription = getString(R.string.death_while_alive_toggle_desc)
        button.setOnClickListener {
            val next = !(deathWhileAliveLinked ?: true)
            deathWhileAliveLinked = next
            button.isChecked = next
            contextGetter()?.let { ctx ->
                android.widget.Toast.makeText(
                    ctx,
                    ctx.getString(
                        if (next) R.string.death_while_alive_toggle_on
                        else R.string.death_while_alive_toggle_off
                    ),
                    android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
        return button
    }

    /** 필드가 ✨ AI 추천 대상이면 버튼 생성 — CALCULATED·미지 타입·AI 추천 꺼짐(A-1)은 제외 */
    private fun createAiButtonOrNull(
        context: Context,
        density: Float,
        field: FieldDefinition
    ): com.google.android.material.button.MaterialButton? {
        val handler = aiSuggestHandler ?: return null
        val type = FieldType.fromName(field.type) ?: return null
        if (type == FieldType.CALCULATED) return null
        // 토글 OFF의 의미는 "이 필드는 AI가 건드리지 않는다" — 버튼만 남기면 토글이 일괄
        // 필터로 격하된다. 꺼짐 사유는 필드 관리 목록(스위치 조감)과 일괄 고지에서 보인다.
        // '개별만'(B-80)은 여기서 살아 있어야 하는 상태다 — 일괄에서만 빠진다.
        if (!com.novelcharacter.app.data.model.FieldAiPolicy.isInlineSparkleEnabled(field.config)) return null
        return createInlineActionButton(context, density, "✨") { handler(field) }
    }

    /**
     * 필드 설명(A-2)이 있으면 ⓘ 버튼 생성 — 🎲·✨과 같은 문법. 설명이 없는 필드에는
     * 아이콘을 만들지 않는다(눌러도 빈 다이얼로그가 뜨는 버튼은 구색이다).
     */
    private fun createInfoButtonOrNull(
        context: Context,
        density: Float,
        field: FieldDefinition
    ): com.google.android.material.button.MaterialButton? {
        if (com.novelcharacter.app.data.model.FieldDescription.fromConfig(field.config).isBlank()) return null
        return createInlineActionButton(context, density, "ⓘ") {
            com.novelcharacter.app.ui.common.HelpDialog.showFieldNote(context, field)
        }
    }

    /** 입력 레이아웃 + 인라인 버튼들을 한 행으로 배치. 버튼이 없으면 입력만 추가 (기존 렌더 유지) */
    private fun addInputRow(
        container: LinearLayout,
        context: Context,
        density: Float,
        inputLayout: TextInputLayout,
        buttons: List<com.google.android.material.button.MaterialButton>
    ) {
        if (buttons.isEmpty()) {
            container.addView(inputLayout)
            return
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = ViewGroup.MarginLayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (8 * density).toInt() }
        }
        inputLayout.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(inputLayout)
        for (button in buttons) {
            button.layoutParams = (button.layoutParams as LinearLayout.LayoutParams).apply {
                topMargin = (8 * density).toInt()
            }
            row.addView(button)
        }
        container.addView(row)
    }

    private fun showBirthdaySeasonDialog(field: com.novelcharacter.app.data.model.FieldDefinition) {
        val ctx = contextGetter() ?: return
        val seasons = com.novelcharacter.app.util.FieldRandomGenerator.Season.entries
        val labels = seasons.map { it.label }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.random_birthday_season)
            .setItems(labels) { _, which ->
                val date = com.novelcharacter.app.util.FieldRandomGenerator.generateBirthday(seasons[which])
                applyRandomValue(field, date)
            }
            .show()
    }

    private fun applyRandomForField(field: com.novelcharacter.app.data.model.FieldDefinition, type: FieldType) {
        val config = com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config)
        val value: String? = when (type) {
            FieldType.NUMBER -> com.novelcharacter.app.util.FieldRandomGenerator.generateNumber(
                config.min ?: 0.0, config.max ?: 100.0, config.decimalPlaces
            )
            FieldType.SELECT -> {
                val options = try {
                    val json = org.json.JSONObject(field.config)
                    val arr = json.optJSONArray("options")
                    if (arr != null) (0 until arr.length()).map { arr.getString(it) }.filter { it.isNotBlank() }
                    else emptyList()
                } catch (_: Exception) { emptyList() }
                com.novelcharacter.app.util.FieldRandomGenerator.generateSelect(options)
            }
            FieldType.GRADE -> {
                // parseGradeOptions()를 사용하여 allowNegative 포함 전체 등급 목록 획득
                val grades = parseGradeOptions(field.config)
                com.novelcharacter.app.util.FieldRandomGenerator.generateGrade(grades)
            }
            else -> return
        }
        if (value == null) {
            val ctx = contextGetter() ?: return
            android.widget.Toast.makeText(ctx, R.string.random_no_options, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        applyRandomValue(field, value)
    }

    /**
     * 🎲 랜덤·✨ AI 추천 공용 값 주입 — 폼 위젯에만 기입하고 더티 플래그를 세운다 (DB 미접근).
     * 영속화는 사용자가 저장을 눌러야 저장 체인(생일 __birth 동기화 포함)을 타고 이뤄진다.
     */
    /** AI review applies only validated values to widgets that are actually present. */
    fun applyReviewedValue(field: FieldDefinition, raw: String): Boolean {
        val valid = reviewedValue(field, raw) ?: return false
        applyRandomValue(field, valid, showToast=false)
        return true
    }

    fun liveAiSpecs(): List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.FieldSpec> {
        val values = collectFieldValues(-1L).associateBy { it.fieldDefinitionId }
        return fieldDefinitions.filter { it.id in fieldInputMap }.mapNotNull {
            com.novelcharacter.app.ai.CharacterFieldAiSuggester.fieldSpecOf(it, values[it.id]?.value.orEmpty())
        }
    }

    /** Validation finishes for every selected widget before the first write; runs on the UI thread. */
    fun applyReviewedValues(selected: List<com.novelcharacter.app.ai.CharacterFieldAiSuggester.Suggestion>): Boolean {
        if (selected.isEmpty()) return false
        val fields = fieldDefinitions.associateBy { it.key }
        val prepared = selected.map { suggestion ->
            val field = fields[suggestion.fieldKey] ?: return false
            field to (reviewedValue(field, suggestion.value) ?: return false)
        }
        prepared.forEach { (field, value) -> applyRandomValue(field, value, showToast=false) }
        return true
    }

    private fun reviewedValue(field: FieldDefinition, raw: String): String? {
        val widget = fieldInputMap[field.id] ?: return null
        val spec = com.novelcharacter.app.ai.CharacterFieldAiSuggester.fieldSpecOf(field, "") ?: return null
        val valid = com.novelcharacter.app.ai.CharacterFieldAiSuggester.normalizeChecked(raw, spec)
            as? com.novelcharacter.app.ai.CharacterFieldAiSuggester.Normalized.Ok ?: return null
        if (widget is Spinner && (0 until widget.count).none {
                widget.getItemAtPosition(it).toString() == valid.value }) return null
        if (widget !is android.widget.EditText && widget !is LinearLayout && widget !is Spinner) return null
        return valid.value
    }

    fun applyRandomValue(
        field: com.novelcharacter.app.data.model.FieldDefinition,
        value: String,
        showToast: Boolean = true
    ) {
        val widget = fieldInputMap[field.id]
        when (widget) {
            is ColorFieldInput -> widget.setValue(value)
            is android.widget.EditText -> widget.setText(value)
            is android.widget.LinearLayout -> {
                // 구조화 입력: 필드 설정의 구분자 기준으로 파트 분리 (설정이 없으면 기존 "-" 분리).
                // 생일 역할 필드만 예외 — 🎲(generateBirthday)·✨(normalizeBirthDate)가 넘기는 값은
                // 항상 "MM-DD" 정규형이라, 커스텀 구분자 설정과 무관하게 "-"로 분리해야
                // 월 칸에 "03-15"가 통째로 들어가는 오염이 없다.
                val config = widget.tag as? StructuredInputConfig
                val isBirth = SemanticRole.fromConfig(field.config) == SemanticRole.BIRTH_DATE
                val parts = when {
                    isBirth -> value.split("-")
                    config != null -> config.splitValue(value).map { it.second }
                    else -> value.split("-")
                }
                for (i in 0 until minOf(widget.childCount, parts.size)) {
                    val child = widget.getChildAt(i)
                    if (child is com.google.android.material.textfield.TextInputLayout) {
                        child.editText?.setText(parts.getOrNull(i) ?: "")
                    }
                }
            }
            is android.widget.Spinner -> {
                val idx = (0 until widget.count).firstOrNull {
                    widget.getItemAtPosition(it).toString() == value
                } ?: return
                selectQuietly(widget, idx)
            }
        }
        onFieldChanged()
        if (!showToast) return
        val ctx = contextGetter() ?: return
        android.widget.Toast.makeText(ctx, getString(R.string.random_applied, value), android.widget.Toast.LENGTH_SHORT).show()
    }

    /** 값이 비어 있는 편집 가능 필드 id 집합 — ✨ 전체 추천의 '빈 필드만' 대상 산출용 */
    fun emptyEditableFieldIds(): Set<Long> {
        val result = HashSet<Long>()
        for (field in fieldDefinitions) {
            val fieldType = FieldType.fromName(field.type) ?: continue
            if (fieldType == FieldType.CALCULATED) continue
            val widget = fieldInputMap[field.id] ?: continue
            val isEmpty = when (widget) {
                is ColorFieldInput -> widget.raw.isBlank()
                is MaterialAutoCompleteTextView -> widget.text.isNullOrBlank()
                is TextInputEditText -> widget.text.isNullOrBlank()
                is Spinner -> widget.selectedItemPosition <= 0
                is LinearLayout -> (0 until widget.childCount).all { i ->
                    (widget.getChildAt(i) as? TextInputLayout)?.editText?.text.isNullOrBlank()
                }
                else -> false
            }
            if (isEmpty) result.add(field.id)
        }
        return result
    }

    /**
     * 실루엣 편집기를 연다 (설계 5-2 — 🎲 생성기는 이 시트 안으로 들어왔다).
     *
     * 폼의 🎲 버튼도 같은 시트를 열되 [openGenerator]로 패널을 펼친 상태로 시작한다 —
     * 기존 사용자의 동선을 끊지 않기 위해서다.
     */
    private fun showSilhouetteEditor(
        bodySizeField: FieldDefinition,
        openGenerator: Boolean
    ) {
        val fm = fragmentManagerGetter() ?: return
        val sheet = BodySilhouetteEditorSheet()
        val config = bindSilhouetteEditor(sheet, bodySizeField, snapshot = true, openGenerator = openGenerator)
        sheet.show(fm, BodySilhouetteEditorSheet.TAG)
        loadBodyPeers(bodySizeField, config, sheet)
    }

    /**
     * 재생성된 실루엣 편집기에 다시 꽂는다 — 회전 보존의 호스트 몫 (B-201 · R-38).
     *
     * `buildForm()`이 끝날 때마다 부른다. 시트가 없으면 아무 일도 없고, 있으면 셋 중 하나다:
     * - **되살릴 것을 들고 기다리는 시트**(`isAwaitingRestore`) → 설정·콜백을 꽂아 세운다.
     *   수치·축 같은 편집 상태와 열 때 뜬 스냅샷은 **시트가 스스로 들고 있다**
     *   ([BodyEditorState]) — 여기서 위젯을 다시 읽지 않는 이유는 그 머리 주석이 든다.
     * - **이미 서 있는 시트** → 람다만 다시 건다. 람다는 회전을 못 넘으므로 다시 걸지 않으면
     *   [적용]이 눌리는데 아무 일도 안 나는 단추가 된다.
     * - **필드가 사라진 시트** → 되쓸 자리가 없으므로 닫는다. **목록이 실제로 선 뒤에만
     *   닫는다** — 아직 조회 중이라 비어 있는 것과 정말 없어진 것은 다르고, 앞엣것에서
     *   닫으면 이 판이 막으려던 그 유실을 우리 손으로 낸다. **폼이 이 캐릭터의 작품으로
     *   다 선 뒤에만 닫는다**([formSettled]) — 회전 복원의 첫 콜백이 짓는 전역 필드 폼에는
     *   체형 필드가 없다. 다 서기 전에 미룬 판정은 [dismissOrphanedSilhouetteEditor]가 마저 한다.
     */
    fun rebindSilhouetteEditor() {
        val fm = fragmentManagerGetter() ?: return
        val sheet = fm.findFragmentByTag(BodySilhouetteEditorSheet.TAG)
            as? BodySilhouetteEditorSheet ?: return
        val fieldId = sheet.restoredFieldId ?: sheet.bodySizeFieldId
        val field = fieldDefinitions.firstOrNull { it.id == fieldId }
        if (field == null || fieldInputMap[fieldId] == null) {
            dismissIfOrphaned(sheet, fieldInForm = false)
            return
        }
        // **되살리는 길에서는 스냅샷을 절대 다시 읽지 않는다**(`snapshot = false`).
        // 시트는 열 때 뜬 것을 스스로 들고 있고([BodyEditorState]), 여기서 위젯을 다시 읽으면
        // 폼이 아직 값을 못 채운 사이의 **빈 칸**이 되쓰기의 바탕이 된다 —
        // 잃은 것을 되찾자고 만든 길이 새 유실을 내는 자리다.
        val config = bindSilhouetteEditor(sheet, field, snapshot = false)
        loadBodyPeers(field, config, sheet)
    }

    /**
     * 폼이 다 선 순간에 부른다 — 다 서기 전이라 닫기를 미뤘던 편집기가 정말 제 필드를 잃었으면
     * 이제 닫는다([SilhouetteRebindRule]). 필드가 있으면 이미 [rebindSilhouetteEditor]가 세웠다.
     */
    fun dismissOrphanedSilhouetteEditor() {
        val fm = fragmentManagerGetter() ?: return
        val sheet = fm.findFragmentByTag(BodySilhouetteEditorSheet.TAG)
            as? BodySilhouetteEditorSheet ?: return
        val fieldId = sheet.restoredFieldId ?: sheet.bodySizeFieldId
        val inForm = fieldDefinitions.any { it.id == fieldId } && fieldInputMap[fieldId] != null
        dismissIfOrphaned(sheet, inForm)
    }

    private fun dismissIfOrphaned(sheet: BodySilhouetteEditorSheet, fieldInForm: Boolean) {
        if (com.novelcharacter.app.util.SilhouetteRebindRule.shouldDismiss(
                awaitingRestore = sheet.isAwaitingRestore,
                fieldInForm = fieldInForm,
                formSettled = formSettled()
            )
        ) {
            sheet.dismissAllowingStateLoss()
        }
    }

    /**
     * 시트의 주입을 **한 자리에 모은다** — 처음 열 때도 회전 뒤에도 여기를 지난다(R-41).
     *
     * [snapshot]이 거짓이면 *열 때 뜬 것*(원문·해석 수치·되쓸 자리·고지 깃발)은 건드리지 않는다.
     * 이미 서 있는 시트에 그것을 다시 꽂으면 **폼이 값을 채우기 전의 빈 위젯**이 되쓰기의
     * 바탕이 되어, 사용자가 쓰던 칸이 [적용] 한 번에 지워진다.
     *
     * ⚠️ 시트에 주입 `var`를 더하면 **이 함수에도 함께 등재한다.**
     * `tools/check_silhouette_rebind.sh`가 그 짝을 기계로 본다.
     */
    private fun bindSilhouetteEditor(
        sheet: BodySilhouetteEditorSheet,
        bodySizeField: FieldDefinition,
        snapshot: Boolean,
        openGenerator: Boolean = false
    ): com.novelcharacter.app.data.model.BodyAnalysisConfig {
        val config = com.novelcharacter.app.data.model.BodyAnalysisConfig.fromConfig(bodySizeField.config)
        val structured = StructuredInputConfig.fromConfig(bodySizeField.config)
        val widget = fieldInputMap[bodySizeField.id]

        val partValues = readBodyParts(widget)
        val partLabels = if (structured.enabled) structured.parts.map { it.label } else emptyList()
        val roleField = { role: SemanticRole ->
            fieldDefinitions.firstOrNull { SemanticRole.fromConfig(it.config) == role }
        }
        val heightField = roleField(SemanticRole.HEIGHT)
        val weightField = roleField(SemanticRole.WEIGHT)
        val measurements = com.novelcharacter.app.util.BodyMeasurements.resolveParts(
            labels = partLabels,
            texts = partValues,
            config = config,
            heightText = heightField?.let { readSingleValue(fieldInputMap[it.id]) },
            weightText = weightField?.let { readSingleValue(fieldInputMap[it.id]) }
        )
        val explicitSlots = measurements.mode ==
            com.novelcharacter.app.util.BodyMeasurements.MappingMode.EXPLICIT
        val slots = com.novelcharacter.app.util.BodyEditorModel.writableSlots(
            measurements.partSlots, maxOf(partValues.size, structured.parts.size),
            explicit = explicitSlots
        )

        sheet.bodySizeFieldId = bodySizeField.id
        sheet.analysisConfig = config
        if (snapshot) {
            sheet.initial = measurements
            sheet.writableSlots = slots
            sheet.partValues = partValues
            sheet.hasHeightField = heightField != null && fieldInputMap[heightField.id] != null
            sheet.hasWeightField = weightField != null && fieldInputMap[weightField.id] != null
            // 위치 폴백 고지는 **실제로 폴백이 걸렸을 때만** 단다 — 사용자가 설정에서 전부
            // '사용 안 함'으로 정한 경우에도 켜지면, 앞 세 칸을 가슴·허리·엉덩이로 본다고
            // 거짓을 말하게 된다(그 경우 되쓸 자리는 하나도 없다).
            sheet.positionalFallback = !explicitSlots &&
                measurements.partSlots.none { it != com.novelcharacter.app.data.model.BodySlot.NONE }
            sheet.noWritableSlot = slots.none { it != com.novelcharacter.app.data.model.BodySlot.NONE }
            sheet.openWithGenerator = openGenerator
        }
        // 🎲 축·프리셋은 **이 필드의 config**에 담긴다(B-93 — 필드가 세계관 소속이므로
        // 그것이 곧 '세계관 단위'다). 화면은 저장 성공을 받은 뒤에야 새 축을 세운다.
        sheet.onSaveGeneration = { generation, done ->
            scopeGetter().launch {
                val saved = viewModel.saveBodyGeneration(bodySizeField.id, generation)
                if (!isAlive()) return@launch
                // 들고 있던 사본을 갈아 둔다 — 갈지 않으면 편집기를 닫았다 다시 여는 것만으로
                // 옛 축이 되살아나고, 사용자는 저장이 안 된 줄로 안다.
                if (saved != null) {
                    fieldDefinitions = fieldDefinitions.map { if (it.id == saved.id) saved else it }
                }
                contextGetter()?.let {
                    android.widget.Toast.makeText(
                        it,
                        if (saved != null) R.string.body_gen_edit_saved else R.string.body_gen_edit_no_field,
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
                done(saved != null)
            }
        }
        sheet.onApply = { parts, heightCm, weightKg ->
            writeBodyParts(widget, parts, structured)
            heightCm?.let { h -> heightField?.let { setSingleValue(fieldInputMap[it.id], formatMeasure(h)) } }
            weightKg?.let { w -> weightField?.let { setSingleValue(fieldInputMap[it.id], formatMeasure(w)) } }
            onFieldChanged()
            contextGetter()?.let {
                android.widget.Toast.makeText(it, R.string.silhouette_editor_applied, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        // 마지막이어야 한다 — 이 부름이 편집기를 세우므로, 앞의 주입이 하나라도 뒤에 오면
        // 그 칸 없이 그려진다(회전 뒤에만 비는 칸이 되어 실기기에서만 보인다).
        sheet.onInputsBound()
        return config
    }

    /**
     * 같은 작품 캐릭터의 수치를 붙인다 — 상대 생성·분포·작품 평균 오버레이의 재료다.
     * 시트를 띄운 뒤 비동기로 채운다(조회 때문에 여는 것이 늦어지지 않게).
     */
    private fun loadBodyPeers(
        bodySizeField: FieldDefinition,
        config: com.novelcharacter.app.data.model.BodyAnalysisConfig,
        sheet: BodySilhouetteEditorSheet
    ) {
        val novelId = currentNovelId ?: return
        scopeGetter().launch {
            val characters = viewModel.getCharactersByNovelList(novelId)
            if (characters.isEmpty()) return@launch
            val heightField = fieldDefinitions.firstOrNull { SemanticRole.fromConfig(it.config) == SemanticRole.HEIGHT }
            val weightField = fieldDefinitions.firstOrNull { SemanticRole.fromConfig(it.config) == SemanticRole.WEIGHT }
            // **값을 캐릭터마다 묻지 않는다** — 작품의 캐스트 전원을 도는 루프라 질의 수가
            // 인원에 비례한다(R-53·R-54). 일괄 통로가 이미 있다.
            val valuesByChar = viewModel.getValuesForCharacters(characters.map { it.id })
                .groupBy { it.characterId }
            val peers = mutableMapOf<Long, com.novelcharacter.app.util.BodyMeasurements>()
            for (character in characters) {
                val values = valuesByChar[character.id].orEmpty().associateBy { it.fieldDefinitionId }
                val raw = values[bodySizeField.id]?.value ?: continue
                peers[character.id] = com.novelcharacter.app.util.BodyMeasurements.resolve(
                    field = bodySizeField,
                    rawValue = raw,
                    heightText = heightField?.let { values[it.id]?.value },
                    weightText = weightField?.let { values[it.id]?.value },
                    config = config
                )
            }
            if (!isAlive() || peers.isEmpty()) return@launch
            sheet.setPeers(characters.filter { peers.containsKey(it.id) }, peers)
        }
    }

    /** BODY_SIZE 위젯의 파트 원문. 구조화 입력이 아니면 구분자로 쪼갠 결과다. */
    private fun readBodyParts(widget: Any?): List<String> = when (widget) {
        is LinearLayout -> (0 until widget.childCount).map { i ->
            (widget.getChildAt(i) as? TextInputLayout)?.editText?.text?.toString()?.trim() ?: ""
        }
        else -> com.novelcharacter.app.util.BodyMeasurements.splitPlain(readSingleValue(widget) ?: "")
    }

    private fun writeBodyParts(widget: Any?, parts: List<String>, structured: StructuredInputConfig) {
        when (widget) {
            is LinearLayout -> for (i in 0 until minOf(widget.childCount, parts.size)) {
                (widget.getChildAt(i) as? TextInputLayout)?.editText?.setText(parts[i])
            }
            else -> setSingleValue(
                widget,
                if (structured.enabled) structured.joinValues(parts) else parts.joinToString("-")
            )
        }
    }

    private fun readSingleValue(widget: Any?): String? = when (widget) {
        is ColorFieldInput -> widget.raw
        is MaterialAutoCompleteTextView -> widget.text?.toString()
        is TextInputEditText -> widget.text?.toString()
        is android.widget.EditText -> widget.text?.toString()
        is TextInputLayout -> widget.editText?.text?.toString()
        is Spinner -> if (widget.selectedItemPosition > 0) widget.selectedItem?.toString() else null
        else -> null
    }

    private fun setSingleValue(widget: Any?, value: String) {
        when (widget) {
            is ColorFieldInput -> widget.setValue(value)
            is MaterialAutoCompleteTextView -> widget.setText(value, false)
            is android.widget.EditText -> widget.setText(value)
            is TextInputLayout -> widget.editText?.setText(value)
        }
    }

    /** 키·체중은 소수 한 자리까지만 적는다 — 정수는 정수로(종전 🎲가 하던 것과 같은 모양). */
    private fun formatMeasure(value: Double): String =
        com.novelcharacter.app.util.BodyEditorModel.formatValue(value)

    /**
     * 폼을 지을 때마다 오르는 세대 번호 — [loadFieldValues]가 조회로 멈춘 사이 폼이 다시
     * 지어졌는지 가리는 열쇠다.
     */
    private var formGeneration = 0

    /**
     * 폼을 채울 때 저장돼 있던 값 — 필드 id → (원문, 칸에 담긴 모양). 저장이 고친 칸만 가리는 기준이다
     * ([com.novelcharacter.app.data.repository.CharacterFormMerger]). 칸의 값과 수명이 같아야 하므로
     * 폼을 지으면 비우고, 값을 채우거나 되살릴 때 함께 세운다.
     */
    private val openedValues = linkedMapOf<Long, Pair<String, String>>()
    private var openedDeathLink: Boolean? = null

    private fun rememberOpened(ids: Collection<Long>, stored: Map<Long, String>) {
        val shown = collectFieldValues(0L).associate { it.fieldDefinitionId to it.value }
        for (id in ids) openedValues[id] = stored[id].orEmpty() to shown[id].orEmpty()
    }

    private fun openedValuesDraft(): String = org.json.JSONObject().apply {
        openedValues.forEach { (id, value) -> put(id.toString(), org.json.JSONArray(listOf(value.first, value.second))) }
    }.toString()

    /**
     * 저장이 견줄 필드 — 폼이 그린 칸마다 연 때의 값과 지금 값. 값을 채운 적이 없는 칸은
     * 빈 칸에서 시작한 것으로 본다: 손대지 않았으면 저장된 값을 두고, 적었는데 이미 다른 값이 있으면 묻는다.
     */
    fun fieldEdits(): List<com.novelcharacter.app.data.repository.CharacterFormMerger.FieldEdit> {
        val sent = collectFieldValues(0L).associate { it.fieldDefinitionId to it.value }
        return fieldDefinitions.filter { it.id in fieldInputMap && it.fieldType != FieldType.CALCULATED }.map { field ->
            val opened = openedValues[field.id] ?: ("" to "")
            com.novelcharacter.app.data.repository.CharacterFormMerger.FieldEdit(
                field.id,
                com.novelcharacter.app.data.repository.CharacterFormMerger.Edit(opened.first, opened.second, sent[field.id].orEmpty()),
                field.name
            )
        }
    }

    /** 사망 이력 연동 토글을 사용자가 바꿨으면 그 값, 아니면 null — 손대지 않은 저장이 다른 곳의 값을 덮지 않는다. */
    fun deathLinkForSave(): Boolean? = deathWhileAliveLinked.takeIf { it != openedDeathLink }

    /**
     * DB에 저장된 필드값을 폼 위젯에 채운다.
     *
     * **조회 중에 폼이 다시 지어졌으면 아무것도 쓰지 않는다.** [fieldDefinitions]와
     * [fieldInputMap]은 공유 상태라, 깨어난 뒤에 읽으면 *조회를 부른 폼*이 아니라 *그사이
     * 새로 지어진 폼*을 본다 — 회전 복원에서 늦게 깬 초기 콜백이 방금 복원된 작품 폼을 DB
     * 값으로 덮던 길이다. 새 폼은 그것을 지은 쪽이 채운다(복원 또는 제 적재).
     */
    suspend fun loadFieldValues(characterId: Long) {
        if (ownerColorsEnabled) bindOwner(characterId)
        val generation = formGeneration
        val values = viewModel.getValuesByCharacterList(characterId)
        if (generation != formGeneration) return
        // 이 캐릭터의 사망 이력 연동 — 토글 버튼이 **DB의 현재 값**으로 선다. 폼이 그 필드를
        // 그리지 않았으면 버튼도 없으므로 쓰이지 않는다(저장도 null을 건너뛴다).
        deathWhileAliveLinked = viewModel.deathWhileAliveLinkedFor(characterId, fieldDefinitions)
        (fieldDefinitions.firstOrNull { SemanticRole.fromConfig(it.config) == SemanticRole.DEATH_YEAR })
            ?.let { deathLinkButtons[it.id]?.isChecked = deathWhileAliveLinked == true }
        val valueMap = values.associateBy { it.fieldDefinitionId }

        for (field in fieldDefinitions) {
            val savedValue = valueMap[field.id]?.value ?: ""
            val widget = fieldInputMap[field.id] ?: continue
            bindSavedValue(widget, savedValue)
        }
        openedDeathLink = deathWhileAliveLinked
        rememberOpened(fieldInputMap.keys.toList(), valueMap.mapValues { it.value.value })
    }

    /** 저장된 값 한 칸을 위젯에 얹는다 — 전체 적재와 [reloadFieldValues]가 같은 규칙을 쓴다. */
    private fun bindSavedValue(widget: Any, savedValue: String) {
        when (widget) {
            is ColorFieldInput -> widget.setValue(savedValue)
            is MaterialAutoCompleteTextView -> widget.setText(savedValue, false)
            is TextInputEditText -> widget.setText(savedValue)
            is LinearLayout -> {
                // 구조화 입력: 저장된 값을 파트별로 분리하여 채움
                val config = widget.tag as? StructuredInputConfig
                if (config != null && savedValue.isNotEmpty()) {
                    val parts = config.splitValue(savedValue)
                    for (i in 0 until minOf(widget.childCount, parts.size)) {
                        val partLayout = widget.getChildAt(i) as? TextInputLayout
                        partLayout?.editText?.setText(parts[i].second)
                    }
                }
            }
            // 적재와 되살리기가 **같은 함수**를 쓴다 — 두 벌로 적힌 동안 되살리기 쪽만
            // 고아 값을 잃었다(그 유실은 화면에 아무 흔적도 남기지 않는다).
            is Spinner -> selectSpinnerValue(widget, savedValue)
        }
    }

    /**
     * **폼 밖에서 저장된 값으로 고른 칸만** 다시 채운다 — 나머지 칸의 미저장 입력은 건드리지 않는다.
     *
     * 캐릭터 편집의 '연결된 기록'에서 출생·사망 이력을 고치면 그 저장이 출생연도·나이·사망연도 같은
     * 필드값까지 함께 바꾼다(`SemanticFieldSyncHelper.syncStateChangeToField`). 폼이 옛 값을 든 채
     * 남아 있으면 이어서 누른 '저장'이 그 옛 값으로 이력을 **도로 덮는다**(PR #469 리뷰). 그래서
     * 이력 저장이 끝나면 그 동기화가 손대는 칸만 DB 값으로 맞춘다.
     *
     * @param mayWrite 값을 읽고 온 뒤 칸에 쓰기 직전에 묻는다. 거짓이면 아무것도 쓰지 않는다.
     * @return 화면의 값이 실제로 바뀐 필드 — 부르는 쪽이 사용자에게 알린다(조용히 칸을 바꾸지 않는다)
     */
    suspend fun reloadFieldValues(
        characterId: Long, fieldIds: Set<Long>, mayWrite: () -> Boolean = { true }
    ): List<FieldDefinition> {
        if (fieldIds.isEmpty()) return emptyList()
        val generation = formGeneration
        val values = viewModel.getValuesByCharacterList(characterId).associateBy { it.fieldDefinitionId }
        if (generation != formGeneration || !mayWrite()) return emptyList()
        val before = collectFieldValues(characterId).associateBy({ it.fieldDefinitionId }, { it.value })
        val changed = mutableListOf<FieldDefinition>()
        for (field in fieldDefinitions) {
            if (field.id !in fieldIds) continue
            val widget = fieldInputMap[field.id] ?: continue
            val saved = values[field.id]?.value ?: ""
            if ((before[field.id] ?: "") == saved) continue
            bindSavedValue(widget, saved)
            changed += field
        }
        rememberOpened(fieldIds.filter { it in fieldInputMap }, values.mapValues { it.value.value })
        return changed
    }

    /**
     * 스피너에 **값으로** 고른다 — 지금 옵션에 없으면 그 값을 맨 뒤에 덧붙여 보존한다.
     *
     * 덧붙이는 이유는 자율성이다: 옵션 목록이 바뀌어도 **사용자가 적어 둔 값은 사라지지
     * 않고**, 그것을 그대로 둘지 새 옵션으로 바꿀지는 사용자가 고른다. 이 규칙이 한 자리에
     * 있어야 적재(DB)와 되살리기(회전·드래프트)가 갈리지 않는다.
     */
    private fun selectSpinnerValue(widget: Spinner, value: String) {
        val adapter = widget.adapter ?: return
        if (value.isBlank()) {
            if (adapter.count > 0) selectQuietly(widget, 0)   // 0번이 '선택 없음'이다
            return
        }
        // 규칙 자체는 순수 계층이 든다 — 관계 편집 창의 스피너들과 **같은 함수**다.
        val current = (0 until adapter.count).map { adapter.getItem(it)?.toString().orEmpty() }
        val choice = com.novelcharacter.app.util.SpinnerChoice.resolve(current, value)
        if (choice.appended) {
            val ctx = contextGetter() ?: return
            widget.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, choice.items).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }
        if (choice.index >= 0) selectQuietly(widget, choice.index)
    }

    /**
     * 갓 지은 폼에 보존된 입력값을 얹는다. 기준이 함께 담기지 않은 옛 초안이면 지금 저장된 값을 먼저 채워
     * 기준으로 삼는다 — 기준이 없으면 빈 칸에서 시작한 것으로 읽혀 되살린 값마다 묻게 된다.
     */
    suspend fun restoreOnto(characterId: Long, saved: Bundle) {
        if (characterId > 0 && !saved.containsKey(STATE_OPENED_VALUES)) loadFieldValues(characterId)
        restoreFieldValues(saved)
    }

    /** 회전/드래프트로 보존된 입력값을 폼 위젯에 복원한다 */
    fun restoreFieldValues(saved: Bundle) {
        // 되살린 칸의 기준도 그때의 것이다. 이 칸이 없던 옛 초안은 지금 폼의 기준을 그대로 쓴다.
        saved.getString(STATE_OPENED_VALUES)?.let { encoded ->
            runCatching {
                val opened = org.json.JSONObject(encoded)
                for (key in opened.keys()) {
                    val pair = opened.getJSONArray(key)
                    openedValues[key.toLong()] = pair.getString(0) to pair.getString(1)
                }
            }
        }
        if (saved.containsKey(STATE_OPENED_DEATH_LINK)) openedDeathLink = saved.getBoolean(STATE_OPENED_DEATH_LINK)
        saved.getBundle(STATE_PALETTE_LOCKS)?.let(paletteLockOverrides::putAll)
        if (saved.containsKey(STATE_OWNER_COLORS)) {
            ownerColorEdits = com.novelcharacter.app.util.color.OwnerColorEdits.decode(saved.getString(STATE_OWNER_COLORS))
        }
        saved.getString(STATE_COLOR_NAMES)?.let { encoded ->
            runCatching {
                val draft = org.json.JSONObject(encoded)
                pendingColorNames.clear()
                for (key in draft.keys()) {
                    val id = key.toLongOrNull() ?: continue
                    val labels = draft.optJSONObject(key) ?: continue
                    pendingColorNames[id] = labels.keys().asSequence().associateWith { labels.getString(it) }.toMutableMap()
                }
            }
        }
        // 표식이 없으면 **옛 드래프트**다 — 그 판은 스피너를 위치로 적었다(R-58: 옛 매직을
        // 읽는 길을 남긴다). 회전 번들은 언제나 같은 판이 적으므로 늘 표식이 있다.
        val colorEditors = runCatching { org.json.JSONObject(saved.getString(STATE_COLOR_EDITORS).orEmpty()) }.getOrNull()
        val spinnerByPosition = (saved.getString(STATE_FORMAT_KEY)?.toIntOrNull() ?: 0) < FORMAT_SPINNER_VALUE
        if (saved.containsKey(STATE_DEATH_LINK_KEY)) {
            val linked = saved.getBoolean(STATE_DEATH_LINK_KEY)
            deathWhileAliveLinked = linked
            for (button in deathLinkButtons.values) button.isChecked = linked
        }
        for (field in fieldDefinitions) {
            val widget = fieldInputMap[field.id] ?: continue
            val fieldType = FieldType.fromName(field.type)
            if (fieldType == FieldType.CALCULATED) continue
            val value = saved.getString(field.id.toString()) ?: continue

            when (widget) {
                is ColorFieldInput -> {
                    widget.setValue(value, changedByUser = true)
                    widget.restoreEditorSnapshot(colorEditors?.stringOrNull(field.id.toString()))
                    widget.setDraftNames(pendingColorNames[field.id].orEmpty())
                    if (ownerColorsEnabled) widget.setOwnerRows(ownerRowsOf(field.id))
                }
                is MaterialAutoCompleteTextView -> widget.setText(value, false)
                is TextInputEditText -> widget.setText(value)
                is Spinner -> {
                    if (spinnerByPosition) {
                        // 옛 드래프트(형식 표식 없음) — 그때는 위치로 적었다.
                        val pos = value.toIntOrNull() ?: 0
                        if (pos in 0 until widget.adapter.count) selectQuietly(widget, pos)
                    } else {
                        selectSpinnerValue(widget, value)
                    }
                    // 되살린 값은 **미저장 입력**이다 — 글 칸은 setText가 워처를 불러 저절로 더티가
                    // 서는데, 스피너는 코드 선택을 조용히 고르므로 여기서 같은 몫을 낸다.
                    onFieldChanged()
                }
                is LinearLayout -> {
                    val parts = value.split("\u001F")
                    for (i in 0 until minOf(widget.childCount, parts.size)) {
                        val partLayout = widget.getChildAt(i) as? TextInputLayout
                        partLayout?.editText?.setText(parts[i])
                    }
                }
            }
        }
    }

    /**
     * 그 필드의 칸을 **잡는다** — 타입이 안 맞는 값을 고치러 온 요청의 착지점 (B-259).
     *
     * 사건·작품 편집 창이 이미 하던 것을 캐릭터 축에도 준다. **공용 렌더러
     * ([DynamicFieldRenderer])를 넓히지 않는 것이 이 자리의 요점**이다 — 그 렌더러는
     * 상세와 보충 탭이 함께 쓰므로 계약을 넓히면 두 화면의 확인이 함께 붙는데,
     * 편집 폼은 [fieldInputMap]을 이미 들고 있어 여기서 끝난다.
     *
     * @return 그 칸이 폼에 **있었는가**. 거짓이면 호출부가 *무엇이 없는지* 말해야 한다 —
     *   조용히 끝내면 누른 사람은 자기가 잘못 눌렀다고 여긴다(R-61이 세운 규약).
     *   거짓이 되는 실사용 경로가 있다: 값은 이 캐릭터에 붙어 있는데 그 정의가
     *   **다른 구역**(다른 세계관·전역)에 살면 이 폼이 그리지 않는다.
     */
    fun focusField(fieldId: Long): Boolean {
        val widget = fieldInputMap[fieldId] ?: return false
        // 여러 칸으로 쪼갠 필드는 첫 칸을 잡는다 — 사용자가 고치려는 것이 어느 조각인지
        // 모르므로, 읽는 순서의 처음에 세우는 것이 가장 덜 틀린다.
        val target: View? = when (widget) {
            is ColorFieldInput -> widget.focusTarget()
            is LinearLayout -> (widget.getChildAt(0) as? TextInputLayout)?.editText ?: widget
            is View -> widget
            else -> null
        }
        if (target == null) return false
        // **부착 뒤에 잡는다** — 스크롤 컨테이너는 자식이 초점을 얻을 때 그 자리로 스크롤하는데,
        // 아직 붙지 않은 뷰는 스크롤할 자리가 없다(사건 편집 창과 같은 처방).
        target.post {
            target.requestFocus()
            (target as? android.widget.EditText)?.let { it.setSelection(it.text?.length ?: 0) }
        }
        return true
    }

    /** [fieldDefinitions] 기준으로 동적 입력 폼을 컨테이너에 구성한다 */
    fun buildForm() {
        if (!isAlive()) return
        val container = containerGetter()
        clearPaletteUndo()
        container.removeAllViews()
        fieldInputMap.clear()
        openedValues.clear()
        openedDeathLink = null
        colorPaletteHeaders.clear()
        palettePickerActions.clear()
        deathLinkButtons.clear()
        spinnerGate.clear()
        formGeneration++

        val context = contextGetter() ?: return
        val density = context.resources.displayMetrics.density

        // 자동완성 대상 수집 (필드마다 개별 쿼리 대신 루프 종료 후 1회 배치 조회)
        val autoCompleteTargets = mutableListOf<Triple<Long, DisplayFormat?, MaterialAutoCompleteTextView>>()

        val colorGroups = fieldDefinitions.filter { it.fieldType == FieldType.COLOR }.sortedBy { it.displayOrder }
            .groupBy { it.groupName }.filterValues { it.size >= 2 }
        for (field in fieldDefinitions.sortedBy { it.displayOrder }) {
            val fieldType = FieldType.fromName(field.type)
            val group = colorGroups[field.groupName]
            if (fieldType == FieldType.COLOR && group != null && field.groupName !in colorPaletteHeaders) {
                val manager = fragmentManagerGetter()
                val owner = container.findViewTreeLifecycleOwner()
                val key = "color_palette_" + group.minOf { it.id }
                if (manager != null && owner != null) {
                    manager.setFragmentResultListener(key, owner) { _, result -> applyColorPalette(group, result) }
                    manager.setFragmentResultListener(ColorPaletteSheet.lockResultKey(key), owner) { _, result ->
                        paletteLockOverrides.putBundle(key, result)
                    }
                }
                val recommend = if (manager == null) null else {
                    { ColorPaletteSheet.open(manager, key, field.groupName, group, paletteLockOverrides.getBundle(key), ::colorInput,
                        { (fieldInputMap[it.id] as? ColorFieldInput)?.editorSnapshot() },
                        ownerRows = if (ownerColorsEnabled) { f -> ownerRowsOf(f.id) } else null) }
                }
                val openColor: ((FieldDefinition, Int) -> Unit)? = if (manager == null) null else { chosen, index ->
                    palettePickerActions[chosen.id]?.invoke(index)
                }
                val header = ColorPaletteHeader(context, field.groupName, group, recommend, openColor,
                    { (fieldInputMap[it.id] as? ColorFieldInput)?.currentState() },
                    { if (ownerColorsEnabled) ownerRowsOf(it.id) else emptyList() })
                colorPaletteHeaders[field.groupName] = header
                container.addView(header)
            }

            when (fieldType) {
                FieldType.TEXT, FieldType.BODY_SIZE -> {
                    // 기본 파트(신체 사이즈 B-W-H · 생일 월-일)는 단일 소스가 정한다 — 읽기 화면과 같은 구조.
                    val structuredConfig = StructuredInputConfig.effectiveFor(field)
                    if (structuredConfig.enabled && structuredConfig.parts.isNotEmpty()) {
                        // 구조화 입력: 파트별 개별 입력 필드
                        val labelRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = ViewGroup.MarginLayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = (4 * density).toInt() }
                        }
                        val label = TextView(context).apply {
                            text = RequiredFieldMark.label(field)
                            textSize = 14f
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        }
                        labelRow.addView(label)
                        // 실루엣 편집기 진입 (설계 5-4-4 — BODY_SIZE 라벨 행 우측)
                        if (fieldType == FieldType.BODY_SIZE) {
                            labelRow.addView(createSilhouetteButton(context, density) {
                                showSilhouetteEditor(field, openGenerator = false)
                            })
                        }
                        // 🎲 생성 버튼
                        val diceAction: (() -> Unit)? = when {
                            fieldType == FieldType.BODY_SIZE -> {{ showSilhouetteEditor(field, openGenerator = true) }}
                            SemanticRole.fromConfig(field.config) == SemanticRole.BIRTH_DATE -> {{ showBirthdaySeasonDialog(field) }}
                            com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config).enabled -> {{ applyRandomForField(field, fieldType) }}
                            else -> null
                        }
                        if (diceAction != null) {
                            val genBtn = createDiceButton(context, density, diceAction)
                            labelRow.addView(genBtn)
                        }
                        createAiButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                        createInfoButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                        createDeathLinkButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                        container.addView(labelRow)

                        val partsContainer = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = ViewGroup.MarginLayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                bottomMargin = (8 * density).toInt()
                            }
                            tag = structuredConfig // 나중에 값 수집 시 사용
                        }
                        for (part in structuredConfig.parts) {
                            val partLayout = TextInputLayout(context).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    0,
                                    LinearLayout.LayoutParams.WRAP_CONTENT,
                                    1f
                                ).apply {
                                    marginEnd = (4 * density).toInt()
                                }
                                hint = if (part.suffix.isNotEmpty()) "${part.label} (${part.suffix})" else part.label
                            }
                            val partEdit = TextInputEditText(context).apply {
                                layoutParams = LinearLayout.LayoutParams(
                                    LinearLayout.LayoutParams.MATCH_PARENT,
                                    LinearLayout.LayoutParams.WRAP_CONTENT
                                )
                                if (part.inputType == "number") {
                                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                                }
                            }
                            partLayout.addView(partEdit)
                            partsContainer.addView(partLayout)
                        }
                        container.addView(partsContainer)
                        fieldInputMap[field.id] = partsContainer
                    } else {
                        // 일반 텍스트 입력
                        val format = DisplayFormat.fromConfig(field.config)
                        val inputLayout = TextInputLayout(context).apply {
                            layoutParams = ViewGroup.MarginLayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                bottomMargin = (8 * density).toInt()
                            }
                            hint = RequiredFieldMark.label(field)
                            if (format == DisplayFormat.COMMA_LIST || format == DisplayFormat.BULLET_LIST) {
                                helperText = getString(R.string.hint_comma_list_helper)
                                isHelperTextEnabled = true
                            } else if (format == DisplayFormat.MULTILINE) {
                                helperText = getString(R.string.hint_multiline_helper)
                                isHelperTextEnabled = true
                            }
                        }
                        val editText = MaterialAutoCompleteTextView(context).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            )
                            if (format == DisplayFormat.MULTILINE) {
                                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                                minLines = 2
                            }
                            threshold = 1 // 1글자부터 자동완성 제안
                        }
                        inputLayout.addView(editText)
                        // 비구조화 필드에 🎲 버튼 추가 판정
                        val unstructuredDiceAction: (() -> Unit)? = when {
                            fieldType == FieldType.BODY_SIZE -> {{ showSilhouetteEditor(field, openGenerator = true) }}
                            SemanticRole.fromConfig(field.config) == SemanticRole.BIRTH_DATE -> {{ showBirthdaySeasonDialog(field) }}
                            com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config).enabled -> {{ applyRandomForField(field, fieldType) }}
                            else -> null
                        }
                        val textButtons = buildList {
                            if (fieldType == FieldType.BODY_SIZE) {
                                add(createSilhouetteButton(context, density) {
                                    showSilhouetteEditor(field, openGenerator = false)
                                })
                            }
                            if (unstructuredDiceAction != null) add(createDiceButton(context, density, unstructuredDiceAction))
                            createAiButtonOrNull(context, density, field)?.let { add(it) }
                            createInfoButtonOrNull(context, density, field)?.let { add(it) }
                            createDeathLinkButtonOrNull(context, density, field)?.let { add(it) }
                        }
                        addInputRow(container, context, density, inputLayout, textButtons)
                        fieldInputMap[field.id] = editText

                        // 자동완성 데이터는 루프 종료 후 배치 조회로 채움
                        autoCompleteTargets.add(Triple(field.id, format, editText))
                    }
                }

                FieldType.NUMBER -> {
                    val inputLayout = TextInputLayout(context).apply {
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                        hint = RequiredFieldMark.label(field)
                    }
                    val editText = TextInputEditText(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        // **음수를 받는다** — 값을 만드는 세 공급원(랜덤 생성·AI 추천·엑셀 들이기)이
                        // 전부 음수를 낼 수 있고 저장도 받는데, **유일한 편집기인 이 칸만** 못 받았다
                        // (부호 플래그가 없으면 키보드에 마이너스가 없고 붙여넣기도 걸린다).
                        // 같은 창의 랜덤 범위 칸과 형제 화면들은 이미 부호를 켜 두었다.
                        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                            InputType.TYPE_NUMBER_FLAG_SIGNED
                    }
                    inputLayout.addView(editText)
                    val numberButtons = buildList {
                        if (com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config).enabled) {
                            add(createDiceButton(context, density) { applyRandomForField(field, fieldType) })
                        }
                        createAiButtonOrNull(context, density, field)?.let { add(it) }
                        createInfoButtonOrNull(context, density, field)?.let { add(it) }
                    createDeathLinkButtonOrNull(context, density, field)?.let { add(it) }
                    }
                    addInputRow(container, context, density, inputLayout, numberButtons)
                    fieldInputMap[field.id] = editText
                }

                FieldType.SELECT -> {
                    val labelRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = (4 * density).toInt() }
                    }
                    val label = TextView(context).apply {
                        text = RequiredFieldMark.label(field)
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    labelRow.addView(label)
                    if (com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config).enabled) {
                        labelRow.addView(createDiceButton(context, density) { applyRandomForField(field, fieldType) })
                    }
                    createAiButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                    createInfoButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                        createDeathLinkButtonOrNull(context, density, field)?.let { labelRow.addView(it) }
                    container.addView(labelRow)

                    val options = parseSelectOptions(field.config)
                    val optionsWithBlank = mutableListOf(getString(R.string.no_selection))
                    optionsWithBlank.addAll(options)

                    val spinner = Spinner(context).apply {
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                        adapter = ArrayAdapter(
                            context,
                            android.R.layout.simple_spinner_item,
                            optionsWithBlank
                        ).also {
                            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        }
                    }
                    container.addView(spinner)
                    fieldInputMap[field.id] = spinner
                }

                FieldType.GRADE -> {
                    val gradeLabelRow = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = (4 * density).toInt() }
                    }
                    val label = TextView(context).apply {
                        text = RequiredFieldMark.label(field)
                        textSize = 14f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    }
                    gradeLabelRow.addView(label)
                    if (com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config).enabled) {
                        gradeLabelRow.addView(createDiceButton(context, density) { applyRandomForField(field, fieldType) })
                    }
                    createAiButtonOrNull(context, density, field)?.let { gradeLabelRow.addView(it) }
                    createInfoButtonOrNull(context, density, field)?.let { gradeLabelRow.addView(it) }
                    createDeathLinkButtonOrNull(context, density, field)?.let { gradeLabelRow.addView(it) }
                    container.addView(gradeLabelRow)

                    val grades = parseGradeOptions(field.config)
                    val gradesWithBlank = mutableListOf(getString(R.string.no_grade_selected))
                    gradesWithBlank.addAll(grades)

                    val spinner = Spinner(context).apply {
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                        adapter = ArrayAdapter(
                            context,
                            android.R.layout.simple_spinner_item,
                            gradesWithBlank
                        ).also {
                            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        }
                    }
                    container.addView(spinner)
                    fieldInputMap[field.id] = spinner
                }

                FieldType.COLOR -> {
                    val config = ColorFieldConfig.fromConfig(field.config)
                    val manager = fragmentManagerGetter()
                    fun launchPicker(random: Boolean, initialTarget: Int? = null) {
                        val fragmentManager = manager ?: return
                        val related = LinkedHashMap<String, String>()
                        for (other in fieldDefinitions.filter { it.id != field.id && it.fieldType == FieldType.COLOR }) {
                            val mode = ColorFieldConfig.fromConfig(other.config).mode
                            // 참고색은 그 칸의 실제 색이다 — 이 캐릭터의 색이 붙은 말이면 그 색 코드로 넘긴다(설계 5장).
                            val owned = if (ownerColorsEnabled) com.novelcharacter.app.util.color.ColorResolution.of(mode, ownerRowsOf(other.id)) { null } else null
                            ColorValue.parseList(colorInput(other), mode).forEachIndexed { index, token ->
                                val title = token.slot?.let { other.name + " · " + it }
                                    ?: if (mode == ColorFieldConfig.Mode.SINGLE) other.name else other.name + " " + (index + 1)
                                related.putIfAbsent(title, owned?.ownerRgb(token.slot, token.raw)?.let(ColorValue::format) ?: token.raw)
                            }
                        }
                        ColorPickerSheet.open(fragmentManager, field, colorInput(field), colorImages(), related,
                            random, initialTarget = initialTarget, editorSnapshot = (fieldInputMap[field.id] as? ColorFieldInput)?.editorSnapshot(),
                            owner = if (ownerColorsEnabled) ColorPickerSheet.Companion.Owner(ownerCharacterId, ownerRowsOf(field.id)) else null)
                    }
                    var visibleBefore = com.novelcharacter.app.util.color.ColorOverrideMoves.visibleKeys("", config.mode)
                    val colorField = ColorFieldInput(context, RequiredFieldMark.label(field), config, { launchPicker(false, it) }) { changed ->
                        // 짝이 붙은 말을 지우면 알리고 보관한다(결정 ④) — 짝은 쉬는 짝으로 남아 같은 말을 다시 적으면 다시 쓰인다.
                        val visibleNow = com.novelcharacter.app.util.color.ColorOverrideMoves.visibleKeys(colorInput(field), config.mode)
                        if (changed && ownerColorsEnabled) {
                            val owned = ownerRowsOf(field.id).mapTo(HashSet()) { com.novelcharacter.app.util.color.ColorOverrideMoves.keyOf(it) }
                            val gone = (visibleBefore - visibleNow).filter { it in owned }
                            if (gone.isNotEmpty()) Snackbar.make(containerGetter(),
                                getString(R.string.color_owner_word_removed, gone.joinToString(", ") { it.wordKey }), Snackbar.LENGTH_LONG).show()
                        }
                        visibleBefore = visibleNow
                        if (paletteUndo[field]?.let { it.restore(colorInput(field)) == null } == true) clearPaletteUndo()
                        colorPaletteHeaders[field.groupName]?.bind(::colorInput)
                        if (changed) onFieldChanged()
                    }
                    fieldInputMap[field.id] = colorField
                    if (manager != null) {
                        val key = ColorPickerSheet.resultKey(field.id)
                        val lifecycleOwner = container.findViewTreeLifecycleOwner()
                        if (lifecycleOwner != null) {
                            manager.setFragmentResultListener(key, lifecycleOwner) { _, result ->
                                val input = fieldInputMap[field.id] as? ColorFieldInput
                                val value = result.getString(ColorPickerSheet.RESULT_VALUE)
                                if (input != null && value != null) {
                                    result.getBundle(ColorPickerSheet.RESULT_NAMES)?.let { names ->
                                        if (!names.isEmpty) {
                                            val edits = pendingColorNames.getOrPut(field.id) { linkedMapOf() }
                                            names.keySet().forEach { code -> names.getString(code)?.let { label -> edits[code] = label } }
                                        }
                                    }
                                    input.setValue(value)
                                    input.restoreEditorSnapshot(result.getString(ColorPickerSheet.RESULT_EDITOR))
                                    input.setDraftNames(pendingColorNames[field.id].orEmpty())
                                    onFieldChanged()
                                }
                                // 창에서 '이 캐릭터만'으로 고른 색·'기본 색으로 되돌리기' — 폼의 저장 전 짝(6-1-1).
                                val owned = result.getStringArrayList(ColorPickerSheet.RESULT_OWNER)
                                if (input != null && !owned.isNullOrEmpty()) {
                                    for (line in owned) {
                                        val (slot, word, color) = ColorPickerSheet.decodeOwnerLine(line) ?: continue
                                        if (color == null) ownerColorEdits.revert(field.id, slot, word)
                                        else ownerColorEdits.set(field.id, slot, word, color)
                                    }
                                    input.setOwnerRows(ownerRowsOf(field.id))
                                    colorPaletteHeaders[field.groupName]?.bind(::colorInput)
                                    if (paletteUndo.containsKey(field) || paletteOwnerUndo.containsKey(field.id)) clearPaletteUndo()
                                    onFieldChanged()
                                }
                                // 공통 기본색을 바로 저장했다 — 말의 색을 다시 읽는다.
                                if (result.getBoolean(ColorPickerSheet.RESULT_COMMON_SAVED)) loadColorPresentation()
                            }
                        }
                    }
                    colorField.addActions(listOfNotNull(
                        if (manager != null && config.random.enabled) createDiceButton(context, density) { launchPicker(true, colorField.firstEmptySlot()) }
                            .apply { contentDescription = getString(R.string.color_random_tab) } else null,
                        createAiButtonOrNull(context, density, field),
                        createInfoButtonOrNull(context, density, field)
                    ))
                    container.addView(colorField, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (8 * density).toInt() })
                    if (manager != null) palettePickerActions[field.id] = { index ->
                        val focus = colorField.focusTarget()
                        focus.requestRectangleOnScreen(android.graphics.Rect(0, 0, focus.width, focus.height))
                        launchPicker(false, index)
                    }
                }

                FieldType.MULTI_TEXT -> {
                    val inputLayout = TextInputLayout(context).apply {
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                        // **표식은 이름 바로 뒤다** — 이 갈래만 표식을 건너뛰고 있었다.
                        // 형제 여섯 갈래·형제 두 화면과 같은 모양으로 맞춘다(R-18).
                        hint = getString(R.string.hint_multi_text_format, RequiredFieldMark.label(field))
                    }
                    val editText = MaterialAutoCompleteTextView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                        threshold = 1
                    }
                    inputLayout.addView(editText)
                    addInputRow(container, context, density, inputLayout,
                        listOfNotNull(
                            createAiButtonOrNull(context, density, field),
                            createInfoButtonOrNull(context, density, field),
                            createDeathLinkButtonOrNull(context, density, field)
                        ))
                    fieldInputMap[field.id] = editText
                    // 자동완성은 폼 구성 후 배치 로드에서 일괄 장착 (라이브러리 제안 + 폴백)
                    autoCompleteTargets.add(Triple(field.id, DisplayFormat.fromConfig(field.config), editText))
                }

                FieldType.CALCULATED -> {
                    val textView = TextView(context).apply {
                        // **필수 표식을 붙이지 않는다** — 사람이 값을 넣는 자리가 아니고,
                        // `RequiredFieldGaps.countsAsSlot`도 같은 이유로 이 종류를 세지 않는다.
                        // 붙이면 어시스턴트가 세는 '필수 빈 칸'과 폼이 말하는 것이 갈린다.
                        text = getString(R.string.auto_calculated, field.name)
                        textSize = 14f
                        isEnabled = false
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                            topMargin = (4 * density).toInt()
                        }
                    }
                    container.addView(textView)
                    fieldInputMap[field.id] = textView
                }

                null -> {
                    // 알 수 없는 필드 타입 - 기본 텍스트 입력
                    val inputLayout = TextInputLayout(context).apply {
                        layoutParams = ViewGroup.MarginLayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            bottomMargin = (8 * density).toInt()
                        }
                        hint = RequiredFieldMark.label(field)
                    }
                    val editText = TextInputEditText(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                    }
                    inputLayout.addView(editText)
                    container.addView(inputLayout)
                    fieldInputMap[field.id] = editText
                }
            }
        }

        // 자동완성 데이터 배치 로드: 라이브러리 제안(정규값·별칭 매칭, usageCount 순) 우선.
        // 엔트리가 없는 필드(시드 전·신규)는 기존 distinct 경로로 폴백해 제안이 끊기지 않는다.
        //
        // **세계관을 묻지 않는다**(B-129 확장, 2026.08.22). 종전 조건은 *"호스트가 세계관을
        // 알 때만"*이었고, 그 아래 두 질의도 세계관 단위였다. 그런데 **전역 구역 필드를 그리는
        // 폼은 정확히 그 세계관이 없는 폼**이라(무소속 캐릭터·세계관 없는 작품 —
        // `CharacterEditFragment`가 그때 `getGlobalFieldsList()`를 싣는다), 그 조건이
        // **전역 필드에서 자동완성을 통째로 껐다** — 라이브러리 제안도, distinct 폴백도.
        // 필드는 그려지는데 제안만 없어 고장과 구분되지 않았다. 작품 축은 B-129에서 먼저
        // 옮겨 갔고(`NovelListFragment.attachNovelFieldSuggestions`) 이 축이 뒤늦게 따라온다.
        // **필드 id가 곧 구역**이라 두 질의 모두 구역을 다시 물을 자리가 없다.
        if (autoCompleteTargets.isNotEmpty()) {
            val defsById = fieldDefinitions.associateBy { it.id }
            val targetFieldIds = autoCompleteTargets.map { it.first }.distinct()
            scopeGetter().launch {
                val libraryByField = viewModel.getLibrarySuggestionsForFields(targetFieldIds)
                val valuesByField = viewModel.getFieldValuesForFields(targetFieldIds)
                    .groupBy { it.fieldDefinitionId }
                if (!isAlive()) return@launch
                val ctx = contextGetter() ?: return@launch
                for ((fieldId, format, editText) in autoCompleteTargets) {
                    // 자유 입력 모드: 제안 끔 (필드별 자율성)
                    val libConfig = defsById[fieldId]?.let {
                        com.novelcharacter.app.data.model.FieldValueLibraryConfig.fromConfig(it.config)
                    }
                    if (libConfig?.isSuggestEnabled == false) continue

                    val entries = libraryByField[fieldId].orEmpty()
                    if (entries.isNotEmpty()) {
                        editText.setAdapter(
                            com.novelcharacter.app.ui.fieldlibrary.LibrarySuggestionAdapter(ctx, entries)
                        )
                        continue
                    }
                    val existingValues = valuesByField[fieldId].orEmpty().map { it.value }
                    val suggestions = if (format == DisplayFormat.COMMA_LIST || format == DisplayFormat.BULLET_LIST ||
                        defsById[fieldId]?.fieldType == FieldType.MULTI_TEXT
                    ) {
                        // 자동완성 후보도 같은 규칙으로 쪼갠다(B-178) — 갈리면 라이브러리가 한 값으로
                        // 든 것을 폼이 두 조각으로 권한다.
                        existingValues.flatMap { com.novelcharacter.app.util.FieldValueTokenizer.splitMulti(it) }
                            .filter { it.isNotBlank() }.distinct().sorted()
                    } else {
                        existingValues.filter { it.isNotBlank() }.distinct().sorted()
                    }
                    if (suggestions.isNotEmpty()) {
                        // 줄 수를 묶는다 — 키보드 위로 펼친 목록이 편집 중인 칸까지 덮지 않게.
                        editText.setAdapterWithRowLimit(ArrayAdapter(
                            ctx,
                            android.R.layout.simple_dropdown_item_1line,
                            suggestions
                        ), maxRows = 5)
                    }
                }
            }
        }

        // 동적 필드에 변경 추적 리스너 추가
        attachDynamicFieldChangeTracking()
        colorPaletteHeaders.values.forEach { it.bind(::colorInput) }
        refreshOwnerColors()
        loadColorPresentation()

        // 회전으로 다시 세워진 실루엣 편집기가 있으면 여기서 되살아난다 (B-201).
        // **폼이 선 뒤여야 한다** — 시트가 어느 필드의 것인지 이 목록으로 가린다.
        rebindSilhouetteEditor()
    }

    private fun loadColorPresentation() {
        val app = contextGetter()?.applicationContext as? com.novelcharacter.app.NovelCharacterApp ?: return
        val ids = fieldInputMap.filterValues { it is ColorFieldInput }.keys.toSet()
        if (ids.isEmpty()) return
        val generation = formGeneration
        scopeGetter().launch {
            val (dictionary, entries) = withContext(Dispatchers.IO) {
                runCatching { app.colorPackRepository.dictionary }.getOrNull() to
                    app.fieldValueLibraryRepository.entriesForFields(ids)
            }
            if (!isAlive() || generation != formGeneration) return@launch
            colorPaletteHeaders.values.forEach { it.setPresentation(dictionary, entries) }
            for (id in ids) {
                val input = fieldInputMap[id] as? ColorFieldInput ?: continue
                input.setPresentation(dictionary, entries[id].orEmpty())
                input.setDraftNames(pendingColorNames[id].orEmpty())
                if (ownerColorsEnabled) input.setOwnerRows(ownerRowsOf(id))
            }
        }
    }

    private fun attachDynamicFieldChangeTracking() {
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                onFieldChanged()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
        for ((_, widget) in fieldInputMap) {
            when (widget) {
                is ColorFieldInput -> Unit
                is TextInputEditText -> widget.addTextChangedListener(watcher)
                is MaterialAutoCompleteTextView -> widget.addTextChangedListener(watcher)
                is Spinner -> {
                    // 지금 위치가 기준선이다 — 첫 레이아웃 콜백은 그 위치로 오므로 세지 않는다.
                    // 종전의 *첫 콜백 한 번만 삼키기*는 적재 콜백과 순서가 갈리면 열기만 해도
                    // 미저장이 됐다(S5 에뮬레이터 — 값 있는 SELECT 필드의 캐릭터).
                    spinnerGate.markProgrammatic(widget, widget.selectedItemPosition)
                    widget.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                            if (spinnerGate.onSelected(widget, position)) onFieldChanged()
                        }
                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                }
                is LinearLayout -> {
                    for (i in 0 until widget.childCount) {
                        val partLayout = widget.getChildAt(i) as? TextInputLayout
                        partLayout?.editText?.addTextChangedListener(watcher)
                    }
                }
            }
        }
    }

    private fun parseSelectOptions(configJson: String): List<String> =
        com.novelcharacter.app.util.FieldOptionParser.parseSelectOptions(configJson)

    private fun parseGradeOptions(configJson: String): List<String> =
        com.novelcharacter.app.util.FieldOptionParser.parseGradeOptions(configJson)

    /**
     * 비어 있는 필수 필드 전부 — 강도는 여기서 보지 않는다 (B-90).
     *
     * **어느 필드를 세는가는 [RequiredFieldGaps.countsAsSlot]과 같은 규칙이다**(B-99 —
     * 어시스턴트 카드가 같은 것을 센다). 여기서만 규칙을 바꾸면 *카드가 말한 칸 수와
     * 열어서 보는 칸 수가 갈린다* — 그때는 카드가 없느니만 못하다. 둘을 함께 고칠 것.
     *
     * 판정 자체는 이 함수가 **위젯**을 보고(폼은 아직 저장되지 않은 입력까지 안다),
     * 카드 쪽은 **저장된 값**을 본다. 규칙은 같고 보는 대상이 다르다.
     */
    private fun emptyRequiredFields(): List<FieldDefinition> {
        val empty = mutableListOf<FieldDefinition>()
        for (field in fieldDefinitions) {
            if (!RequiredFieldGaps.countsAsSlot(field)) continue
            val widget = fieldInputMap[field.id] ?: continue
            val isEmpty = when (widget) {
                is ColorFieldInput -> widget.raw.isBlank()
                is MaterialAutoCompleteTextView -> widget.text.isNullOrBlank()
                is TextInputEditText -> widget.text.isNullOrBlank()
                is Spinner -> widget.selectedItemPosition <= 0
                is LinearLayout -> {
                    // 구조화 입력: 모든 파트가 비어있으면 isEmpty
                    (0 until widget.childCount).all { i ->
                        val partLayout = widget.getChildAt(i) as? TextInputLayout
                        partLayout?.editText?.text.isNullOrBlank()
                    }
                }
                else -> true
            }
            if (isEmpty) empty.add(field)
        }
        return empty
    }

    private fun enforcementOf(field: FieldDefinition): RequiredEnforcement =
        RequiredEnforcement.resolve(field.config, field.entityType)

    /**
     * 저장을 **막는** 필수 필드 이름(없으면 null).
     *
     * **'필수'라고 다 막지 않는다** — 막는 것은 강도가 [RequiredEnforcement.BLOCK]인 필드뿐이다
     * (B-90). 나머지는 [emptyRequiredNoticeCount]가 세어 저장 뒤 알린다.
     */
    fun validateRequiredFields(): String? =
        emptyRequiredFields().firstOrNull { enforcementOf(it) == RequiredEnforcement.BLOCK }?.name

    /** 저장은 되지만 알려야 할 빈 필수 칸 수 (B-90). */
    fun emptyRequiredNoticeCount(): Int =
        emptyRequiredFields().count { enforcementOf(it) == RequiredEnforcement.NOTIFY }

    /**
     * 폼이 실제로 렌더한 필드 정의 id 집합 — 저장 시 폼의 권한 범위다 (N2).
     *
     * [collectFieldValues]가 빈 목록을 돌려주는 데는 두 가지 이유가 있다: 값이 전부 비었거나,
     * **애초에 렌더할 필드가 없거나**(작품 미선택 → `fieldDefinitions`가 비어 있음).
     * 저장 경로가 이 둘을 구분하지 못해 후자에서 기존 값을 전량 삭제했다.
     *
     * CALCULATED도 **포함한다.** 폼이 렌더하되 값을 수집하지 않는 필드이므로 폼의 권한
     * 안이며, 타입 변경 등으로 CALCULATED 정의를 가리키는 잔여 행이 DB에 남아 있으면
     * 저장 시 정리돼야 한다. 제외하면 그 행이 편집 화면으로는 영원히 지워지지 않고
     * "작품을 다시 배정하면 그대로 보입니다"라는 사실과 다른 고지가 매번 반복된다.
     */
    fun coveredFieldDefinitionIds(): Set<Long> =
        fieldDefinitions.mapTo(HashSet()) { it.id }

    /** 폼 위젯에서 저장할 필드값 목록을 수집한다 (CALCULATED 제외, 빈 값 제거) */
    fun collectFieldValues(characterId: Long): List<CharacterFieldValue> {
        val values = mutableListOf<CharacterFieldValue>()

        for (field in fieldDefinitions) {
            val widget = fieldInputMap[field.id] ?: continue
            val fieldType = FieldType.fromName(field.type)

            // CALCULATED 필드는 저장하지 않음
            if (fieldType == FieldType.CALCULATED) continue

            val value: String = when (widget) {
                is ColorFieldInput -> widget.raw
                is MaterialAutoCompleteTextView -> widget.text.toString().trim()
                is TextInputEditText -> widget.text.toString().trim()
                is Spinner -> {
                    if (widget.selectedItemPosition > 0) {
                        widget.selectedItem.toString()
                    } else {
                        ""
                    }
                }
                is LinearLayout -> {
                    // 구조화 입력: 파트별 값을 separator로 합침
                    val config = widget.tag as? StructuredInputConfig
                    if (config != null) {
                        val partValues = mutableListOf<String>()
                        for (i in 0 until widget.childCount) {
                            val partLayout = widget.getChildAt(i) as? TextInputLayout
                            val partEdit = partLayout?.editText
                            partValues.add(partEdit?.text?.toString()?.trim() ?: "")
                        }
                        if (partValues.any { it.isNotEmpty() }) {
                            // **저장 모양은 [BirthDateFormat]이 든다.** 월 칸에 `5`, 일 칸에
                            // `30`을 적으면 이 합치기가 `5-30`을 내는데, 앱의 다른 두 생산자
                            // (계절 랜덤 생성 · 상태변화 역방향)는 `05-30`을 낸다 — 그래서 같은
                            // 생일이 내보낸 파일 안에서 **두 글자**가 됐다(실측 2026.08.24: 둘).
                            //
                            // **여기서 다듬는 것이 요점이다** — 저장 직후 값 라이브러리 수확이
                            // 지나가므로, 뒤늦게 고치면 라이브러리에 아무도 안 쓰는 `5-30`이 남는다.
                            val joined = config.joinValues(partValues)
                            if (BirthDateFormat.isBirthDateField(field)) {
                                BirthDateFormat.canonicalOrNull(joined) ?: joined
                            } else joined
                        } else ""
                    } else ""
                }
                else -> ""
            }

            if (value.isNotEmpty()) {
                values.add(
                    CharacterFieldValue(
                        characterId = characterId,
                        fieldDefinitionId = field.id,
                        value = value
                    )
                )
            }
        }
        return values
    }

    companion object {
        /**
         * 담긴 값의 **형식 표식** 키 (R-58 · R-40).
         *
         * 회전 번들과 영구 드래프트가 같은 포맷을 공유하는데, 드래프트만 앱 판올림을 넘어
         * 살아남는다. 이 표식이 없으면 **옛 드래프트**이고 그 판은 스피너를 *위치*로 적었다.
         * `__` 접두라 필드 id(숫자 문자열)와 결코 부딪치지 않는다.
         */
        const val STATE_FORMAT_KEY = "__field_value_format"
        private const val STATE_COLOR_EDITORS = "__color_editors"
        private const val STATE_COLOR_NAMES = "__color_names"
        private const val STATE_OWNER_COLORS = "__owner_colors"
        private const val STATE_PALETTE_LOCKS = "__palette_locks"
        private const val STATE_OPENED_VALUES = "__opened_values"
        private const val STATE_OPENED_DEATH_LINK = "__opened_death_link"

        /** 스피너를 **값**으로 적는 형식. 표식이 없거나 이보다 작으면 옛 판(위치)이다. */
        const val FORMAT_SPINNER_VALUE = 1

        /**
         * 회전 번들의 **사망 이력 연동 토글** 자리.
         *
         * 영구 드래프트([widgetStateStrings])에는 담지 않는다 — 그쪽은 글자 표라 Boolean을
         * 실을 자리가 없고, 드래프트를 되살리는 폼은 DB의 현재 값을 다시 심는다
         * ([loadFieldValues]). 회전은 그 적재를 다시 돌리지 않으므로 여기서 들어야 한다.
         */
        const val STATE_DEATH_LINK_KEY = "__death_link_toggle"
    }
}
