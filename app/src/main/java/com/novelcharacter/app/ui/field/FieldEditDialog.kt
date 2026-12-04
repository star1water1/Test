package com.novelcharacter.app.ui.field

import android.app.Dialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import com.google.gson.Gson
import com.novelcharacter.app.R
import com.google.android.material.tabs.TabLayout
import com.novelcharacter.app.data.model.DisplayFormat
import com.novelcharacter.app.data.model.BodyAnalysisConfig
import com.novelcharacter.app.data.model.BodySlot
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldStatsConfig
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.NarrativeMode
import com.novelcharacter.app.data.model.RequiredEnforcement
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.databinding.DialogFieldEditBinding
import com.novelcharacter.app.util.FormulaLexer
import com.novelcharacter.app.util.FormulaValidator
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.setValidatedPositiveButton
import androidx.lifecycle.lifecycleScope
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.novelcharacter.app.util.stringOr
import com.novelcharacter.app.util.StandardYearLink

class FieldEditDialog : DialogFragment() {

    /** 생성 모드에서 입력된 값 사전 등록분 (콤마 구분) — 결과 번들로 전달 */
    private var stagedInitialValues: String = ""

    /**
     * 이 필드의 값 라이브러리 항목 수 — 아직 못 세었으면 `null`이다(프리셋 필드·조회 실패).
     * '값 제한'이 허용 값 0개로 저장되려 할 때 사유를 말하는 재료다(형제 자리와 같은 처분).
     */
    private var fieldLibraryEntryCount: Int? = null

    /** 저장 시점의 '전역 기본 필드' 스위치 상태 (B-119). 실행은 호출부가 저장소를 통해 한다. */
    private var stagedDefaultField: Boolean = false

    /** 스위치를 보일 것인가 — 켜는 호출부만 결과를 처리한다([newInstance] KDoc). */
    private val allowDefaultField: Boolean
        get() = arguments?.getBoolean(ARG_ALLOW_DEFAULT_FIELD) == true
    private var universeId: Long = 0

    /**
     * 전역 구역(무소속) 필드를 편집하는가.
     *
     * [universeId]의 `0`은 **두 가지를 겸했다** — 프리셋 편집(DB에 없다)과 전역 구역
     * (DB에는 있는데 `universeId`가 `null`이라 호출부가 `?: 0L`로 접는다). 조회할 표가
     * 다르므로 겸직을 끊는다.
     */
    private var isGlobalScope: Boolean = false
    private var existingField: FieldDefinition? = null

    /**
     * 기본 필드(템플릿)를 편집할 때 그 템플릿의 코드 — 템플릿은 필드 정의 표 밖에 살아 `id = 0`으로
     * 오므로, 연결된 필드의 값을 찾으려면 호출부가 이것을 밝혀야 한다([suggestColorMode]).
     */
    private var templateCode: String? = null

    /**
     * **미리 채우되 생성 모드**로 열 때의 초안 필드(추천에서 고르기 — 설계 D7).
     *
     * [existingField]로 넘기면 안 된다: 그러면 제목이 '필드 수정'이 되고
     * `stagedInitialValues`가 **생성일 때만 채워지므로**(아래 저장부) 추천이 딸려 보낸 값이
     * 통째로 버려진다. 그래서 '무엇을 보여 줄까'(prefill)와 '무엇을 고치는 중인가'(existing)를
     * 다른 인자로 가른다.
     */
    private var prefillField: FieldDefinition? = null

    // 수식 검증용 — 현재 세계관·같은 대상(캐릭터/사건)의 필드 키 (비동기 로드, 로드 전이면 키 존재 검사만 생략)
    private var universeFieldKeys: Set<String>? = null

    /**
     * 같은 구역 필드의 키 → 타입 — 수식이 참조한 필드가 **수를 낼 수 있는가**를 검증기가
     * 묻는 재료다. 로드 전·실패면 null이라 그 검사만 건너뛴다([universeFieldKeys]와 같은 규약).
     */
    private var universeFieldTypes: Map<String, com.novelcharacter.app.data.model.FieldType?>? = null

    // 수식 검증용 — 전이 순환 참조를 보기 위한 CALCULATED 필드의 키 → 수식 (편집 중인 필드는 제외)
    private var calculatedFormulas: Map<String, String> = emptyMap()

    // 동적 분석 항목 관리
    /**
     * @property allowedTypes **이 행의 스피너가 딛고 선 목록.** 행이 자기 어댑터의 목록을
     *   함께 들지 않으면, 걷을 때 *지금 타입*의 목록으로 위치를 읽어 뜻이 갈린다 —
     *   TEXT의 위치 1은 '값 순위'인데 NUMBER의 위치 1은 '수치 요약'이다. 화면은 끝까지
     *   '값 순위'를 적고 저장은 NUMERIC이 되는, **말없는 갈음**이다(개발 의도 2번 · R-44).
     *   같은 파일의 부위 칸·대결 축 행은 이미 위치가 아니라 값을 단일 소스로 세워 두었다.
     */
    private data class AnalysisRow(
        val container: View,
        val spinnerType: Spinner,
        val spinnerChart: Spinner,
        val editLimit: EditText,
        val allowedTypes: List<FieldStatsConfig.StatsType>
    )
    private val analysisRows = mutableListOf<AnalysisRow>()

    // 동적 값 라벨 관리
    // 등급 표 관리 (B-69) — C·B·A·S 고정 4칸을 동적 행으로. 순서·검증은 GradeTable(순수)이 담당.
    private data class GradeRow(
        val container: View,
        val editLabel: EditText,
        val editValue: EditText,
        /**
         * '재정의' 표식 (B-71 ②). 체계를 참조할 때만 서고, 독자 표에서는 null이다 —
         * 재정의란 **체계의 기본 숫자와 다르다**는 뜻이라 기준이 있어야 성립한다.
         */
        val overrideBadge: TextView? = null
    )
    private val gradeRows = mutableListOf<GradeRow>()

    // 등급 체계 참조 (U-1) — 라벨 집합은 체계가 정하고 숫자만 이 필드에서 재정의한다.
    private var gradeSystems: List<com.novelcharacter.app.data.model.GradeSystem> = emptyList()
    private var selectedGradeSystem: com.novelcharacter.app.data.model.GradeSystem? = null
    /** 편집 중인 필드가 참조하던 체계 code — 목록 로드가 끝나면 스피너 선택으로 반영된다. */
    private var pendingGradeSystemCode: String? = null

    // 동적 구간 관리
    private data class BinRangeRow(
        val container: View,
        val editRange: EditText
    )
    private val binRangeRows = mutableListOf<BinRangeRow>()

    // 구조화 입력 파트 관리
    private data class StructuredPartRow(
        val container: View,
        val editLabel: EditText,
        val editSuffix: EditText,
        val spinnerInputType: Spinner
    )
    private val structuredPartRows = mutableListOf<StructuredPartRow>()

    // 체형 분석 컵 매핑 관리
    private data class CupMappingRow(
        val container: View,
        val editMaxDiff: EditText,
        val editLabel: EditText
    )
    private val cupMappingRows = mutableListOf<CupMappingRow>()
    private val insightToggleSwitches = mutableMapOf<String, androidx.appcompat.widget.SwitchCompat>()
    private var currentBodyTypeRules: List<BodyAnalysisConfig.BodyTypeRule> = BodyAnalysisConfig.DEFAULT_BODY_TYPE_RULES

    // 파트 연결 (설계 5-4-5) — 구조화 입력의 칸 목록을 따라 다시 그려지므로 행을 들고 있는다.
    private val partSlotRows = mutableListOf<Spinner>()
    /** 손대지 않았을 때의 배정 — 저장 시 이것과 같으면 싣지 않는다(설계 3-1). */
    private var inferredPartSlots: List<BodySlot> = emptyList()
    /** 편집 중인 필드가 이미 들고 있던 명시 연결. 행을 못 그릴 때(칸 0개) 그대로 보존한다. */
    private var loadedPartSlots: List<BodySlot> = emptyList()
    /** 드롭다운 순서 — 인덱스가 곧 [BodySlot]이라 이 목록 하나가 표시와 저장을 함께 정한다. */
    private val partSlotChoices = listOf(
        BodySlot.BUST, BodySlot.UNDERBUST, BodySlot.WAIST, BodySlot.HIP, BodySlot.SHOULDER, BodySlot.NONE
    )

    private var fieldTypeSpinner: Spinner? = null

    /**
     * 폼 자체 — [onSaveInstanceState]가 지금 화면 상태를 config로 접어 두려면 필요하다
     * (창을 `MaterialAlertDialogBuilder.setView`로 세우므로 지역 변수만으로는 닿지 못한다).
     */
    private var formBinding: DialogFieldEditBinding? = null

    /**
     * 회전으로 되살릴 **지금 폼의 config**와 **고른 타입**.
     *
     * 이 창의 동적 행들(등급 표 · 분석 · 구간 · 구조화 칸 · 컵 매핑 · 인사이트/체형 규칙)은
     * 코드가 만든다 — 안정된 id가 없어 **안드로이드의 뷰 상태 저장이 원리적으로 못 든다.**
     * 그래서 회전하면 그 행들만 저장본(또는 기본값)으로 되돌아갔고, **이름·키 칸은 뷰 상태
     * 저장이 되살려 주므로 유실이 눈에 보이지도 않았다** — 사용자는 등급 표를 다시 짜 놓고
     * 화면을 돌린 뒤 그대로 저장한다.
     *
     * 처분은 *행을 하나씩 담는 것*이 아니라 **폼을 config로 접는 것**이다 — 저장이 쓰는 그
     * 함수([buildConfig])를 그대로 쓰므로 담는 규칙과 쓰는 규칙이 갈릴 수 없다(R-33).
     */
    private var restoredConfig: String? = null
    private var restoredType: String? = null

    /**
     * 보던 탭(기본/고급). 탭 선택은 뷰 상태 저장이 들지 않아, 고급 탭에서 회전하면
     * 창이 "기본"으로 돌아갔다(S3 관찰) — 폼 내용은 남아도 *보던 자리*를 잃는다.
     */
    private var restoredTab: Int = 0

    /**
     * 지금 스피너가 가리키는 타입. 스피너는 [FieldType.entries] 순서로 채워지므로 위치가 곧
     * 타입이다 — 위치가 범위를 벗어나면(스피너가 아직 안 붙었을 때) [FieldType.TEXT]다.
     */
    private fun currentFieldType(): FieldType {
        val pos = fieldTypeSpinner?.selectedItemPosition ?: 0
        return FieldType.entries.getOrNull(pos) ?: FieldType.TEXT
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = DialogFieldEditBinding.inflate(layoutInflater)
        formBinding = binding
        restoredConfig = savedInstanceState?.getString(STATE_FORM_CONFIG)
        restoredType = savedInstanceState?.getString(STATE_FORM_TYPE)
        restoredTab = savedInstanceState?.getInt(STATE_FORM_TAB, 0) ?: 0

        universeId = arguments?.getLong(ARG_UNIVERSE_ID) ?: 0
        // **전역 구역인가** — `universeId = 0`이 *프리셋 편집*과 *전역 구역*을 겸하지 않게
        // 호출부가 밝힌다(둘은 조회할 표가 다르다).
        isGlobalScope = arguments?.getBoolean(ARG_GLOBAL_SCOPE) == true
        templateCode = arguments?.getString(ARG_TEMPLATE_CODE)
        val fieldJson = arguments?.getString(ARG_FIELD_JSON)
        existingField = if (fieldJson != null) Gson().fromJson(fieldJson, FieldDefinition::class.java) else null
        val prefillJson = arguments?.getString(ARG_PREFILL_JSON)
        // 편집이면 프리필은 무시한다 — 고치는 중인 값이 언제나 이긴다.
        prefillField = if (existingField == null && prefillJson != null)
            Gson().fromJson(prefillJson, FieldDefinition::class.java) else null

        setupTabSwitching(binding)
        setupColorSettings(binding, savedInstanceState?.getStringArrayList(STATE_COLOR_SLOTS))
        setupTypeSpinner(binding)
        suggestColorConversion(binding)
        setupSemanticRoleSpinner(binding)
        setupStatsSection(binding)
        setupRandomSection(binding)
        setupStructuredInputSection(binding)
        setupBodyAnalysisSection(binding)
        setupRequiredSection(binding)
        setupCardDisplaySection(binding)
        setupAiAndDescriptionSection(binding)
        setupDuelGradeSection(binding)
        setupDefaultFieldSection(binding)
        setupHelpButtons(binding)
        setupFormulaHelp(binding)
        populateFields(binding)
        // 파트 연결 행은 칸이 다 복원된 뒤에 그린다 — 새 필드(칸 0개)에서도 안내가 뜨도록
        // populateFields 안이 아니라 여기서 부른다(그 함수는 편집·프리필이 없으면 일찍 반환한다).
        refreshPartSlotRows(binding)
        // 보던 탭은 폼이 다 선 뒤에 되돌린다 — 선택 리스너가 두 탭의 표시를 가른다.
        if (restoredTab != 0) binding.tabLayout.getTabAt(restoredTab)?.select()

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(if (existingField == null) R.string.add_field else R.string.edit_field)
            .setView(binding.root)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        // 수식 검증용·키 점유 확인용 필드 목록 로드.
        //
        // **`0`이 두 가지를 겸하고 있었다.** 프리셋 편집은 DB에 없어 조회할 것이 없지만,
        // **전역 구역(무소속) 필드**도 `universeId`가 `null`이라 호출부가 `?: 0L`로 접어
        // 넘긴다 — 그래서 캐릭터 상세의 체형 ⚙로 연 전역 필드는 **점유 키를 아예 안 읽었고,
        // 키 중복 거부가 언제나 통과했다.** 전역 구역의 유니크 색인은 `universeId`가 NULL이라
        // SQLite가 NULL끼리를 다르게 보므로 **DB도 막지 못한다** — 마지막 빗장이 없다.
        // (insert 경로는 전부 막혀 있고 이 UPDATE 경로만 뚫려 있었다. R-57이 이름 붙인
        // *"셋째 쓰기 경로가 조용히 들어오는 것"*이 정확히 이 모양이다.)
        if (isGlobalScope) {
            lifecycleScope.launch {
                try {
                    val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                    val defs = app.database.fieldDefinitionDao()
                        .getGlobalFieldsList(currentEntityType())
                    universeFieldKeys = defs.map { it.key }.toSet()
                    universeFieldTypes = defs.associate { it.key to it.fieldType }
                    calculatedFormulas = defs
                        .filter { it.fieldType == FieldType.CALCULATED && it.id != existingField?.id }
                        .mapNotNull { def -> formulaOf(def)?.let { def.key to it } }
                        .toMap()
                } catch (_: Exception) { /* 로드 실패 시 키 존재·순환 검사만 생략 */ }
            }
        } else if (universeId != 0L) {
            lifecycleScope.launch {
                try {
                    val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                    // 대상(캐릭터/사건)을 맞춰 읽는다 — DAO 기본값이 캐릭터라, 사건 필드를 편집하면서
                    // 캐릭터 필드 목록을 보면 있는 키를 없다고 하고 없는 키를 있다고 한다.
                    val defs = app.database.fieldDefinitionDao()
                        .getFieldsByUniverseList(universeId, currentEntityType())
                    universeFieldKeys = defs.map { it.key }.toSet()
                    universeFieldTypes = defs.associate { it.key to it.fieldType }
                    // 편집 중인 필드는 뺀다 — 그 수식은 저장된 것이 아니라 지금 입력 중인 것이다.
                    calculatedFormulas = defs
                        .filter { it.fieldType == FieldType.CALCULATED && it.id != existingField?.id }
                        .mapNotNull { def -> formulaOf(def)?.let { def.key to it } }
                        .toMap()
                } catch (_: Exception) { /* 로드 실패 시 키 존재·순환 검사만 생략 */ }
            }
        }

        // 등급 체계 목록 (U-1) — 프리셋 편집(universeId=0)은 세계관이 없어 참조가 성립하지
        // 않으므로 섹션을 통째로 숨긴다(R-24). 목록이 비어도 스피너('독자 표' 하나)와 목적문은
        // 남긴다 — 체계를 어디서 만드는지 이 자리가 알려 준다(발견성, P4의 교훈).
        if (universeId != 0L) {
            binding.gradeSystemLayout.visibility = View.VISIBLE
            setupGradeSystemSpinner(binding)
            lifecycleScope.launch {
                try {
                    val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                    gradeSystems = app.database.gradeSystemDao().getByUniverseList(universeId)
                    applyGradeSystemList(binding)
                } catch (_: Exception) { /* 로드 실패 시 독자 표 편집만 가능 */ }
            }
        }

        // 대결 축 목록 (B-113) — 캐릭터 필드이고 세계관이 있을 때만. 이미지 축은 참가자가
        // 캐릭터가 아니라 그 순위를 캐릭터 필드에 쓸 수 없으므로 목록에서 뺀다.
        if (universeId != 0L && currentEntityType() == FieldDefinition.ENTITY_CHARACTER) {
            lifecycleScope.launch {
                try {
                    val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                    duelAxes = app.database.duelAxisDao().getByUniverseList(universeId)
                        .filter { it.targetType == com.novelcharacter.app.data.model.DuelAxis.TARGET_CHARACTER }
                    applyDuelAxisList(binding)
                } catch (_: Exception) { /* 로드 실패 시 섹션은 사유 줄만 보인다 */ }
            }
        }

        // 검증 실패 시 다이얼로그를 닫지 않는다 (입력 유실 방지).
        // 타입 변경 영향 분석(비동기) 경로는 checkTypeChangeImpact가 완료 시점에 직접 닫는다.
        dialog.setValidatedPositiveButton { saveField(binding) }
        return dialog
    }

    // ── 등급 체계 참조 (U-1) ──

    private fun setupGradeSystemSpinner(binding: DialogFieldEditBinding) {
        binding.spinnerGradeSystem.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item,
            mutableListOf(getString(R.string.grade_system_standalone))
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerGradeSystem.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                applyGradeSystemSelection(binding, position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        binding.btnCreateGradeSystem.setOnClickListener { createGradeSystemInline(binding) }
    }

    /**
     * **여기서 체계를 만든다** (B-71 ①) — 만든 것을 **고른 상태로** 돌려준다.
     *
     * 종전에는 체계가 0개인 첫 사용에서 이 창을 닫아야 했고(입력 유실) 세계관 편집 → 체계
     * 추가 → 필드 재편집까지 화면 2개·다이얼로그 3개를 왕복했다. 만들고 나서 다시 고르게
     * 하는 것도 마찰이라, `createDuelAxis`와 같은 규약으로 **고른 상태까지** 끝낸다.
     *
     * 창 본체는 세계관 편집과 한 벌이다([GradeSystemEditor]) — 베끼면 검증·개명 추적·전파
     * 고지가 두 벌이 되고 그중 한 벌만 고쳐지는 날이 온다.
     */
    private fun createGradeSystemInline(binding: DialogFieldEditBinding) {
        if (universeId == 0L) return
        com.novelcharacter.app.ui.common.GradeSystemEditor.show(
            requireContext(), lifecycleScope, universeId, existing = null
        ) { created ->
            if (!isAdded) return@show
            gradeSystems = gradeSystems + created
            pendingGradeSystemCode = created.code
            applyGradeSystemList(binding)
            android.widget.Toast.makeText(
                requireContext(),
                getString(R.string.grade_system_created_toast, created.name),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    /** 목록 로드 완료 — 어댑터를 채우고, 편집 중 필드가 참조하던 체계를 선택으로 반영한다. */
    private fun applyGradeSystemList(binding: DialogFieldEditBinding) {
        val labels = mutableListOf(getString(R.string.grade_system_standalone))
        gradeSystems.forEach { labels.add(it.name) }
        binding.spinnerGradeSystem.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, labels
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        val pending = pendingGradeSystemCode
        if (pending != null) {
            val index = gradeSystems.indexOfFirst { it.code == pending }
            if (index >= 0) {
                binding.spinnerGradeSystem.setSelection(index + 1)
            } else {
                // 참조가 끊긴 상태를 말없이 지우지 않는다 — 지금은 독자 표로 보여 주고,
                // 저장하면 독자 표로 확정된다는 사실을 알린다(변수 제어).
                android.widget.Toast.makeText(
                    requireContext(), getString(R.string.grade_system_dangling), android.widget.Toast.LENGTH_LONG
                ).show()
                pendingGradeSystemCode = null
            }
        }
    }

    /**
     * 스피너 선택 반영 — 체계를 고르면 라벨은 체계의 것으로 잠기고 숫자만 재정의 가능해진다.
     * 현재 행의 숫자는 라벨이 같으면 보존한다(체계 전환이 입력을 지우지 않게).
     */
    private fun applyGradeSystemSelection(binding: DialogFieldEditBinding, position: Int) {
        val system = if (position <= 0) null else gradeSystems.getOrNull(position - 1)
        selectedGradeSystem = system
        val currentValues = LinkedHashMap<String, String>()
        gradeRows.forEach { row ->
            val label = row.editLabel.text.toString().trim()
            if (label.isNotEmpty()) currentValues[label] = row.editValue.text.toString()
        }
        val container = binding.gradeRowsContainer
        val density = resources.displayMetrics.density

        // 요약 줄을 갱신하는 통로 (B-71 ②). 행이 붙기 **전에** 걸어 둬야 첫 그리기에서도 돈다.
        fun renderOverrideNotice() {
            val count = countGradeOverrides()
            binding.textGradeOverrideNotice.visibility = if (count > 0) View.VISIBLE else View.GONE
            if (count > 0) {
                binding.textGradeOverrideNotice.text = getString(R.string.grade_override_notice, count)
            }
            // 겹침 안내도 같은 통로로 — 재정의가 곧 겹침을 만드는 자리라(체계의 라벨 위에
            // 이 필드의 옛 숫자가 남는다) 둘을 따로 그리면 한쪽만 낡는다.
            renderGradeValueCollisionNotice(binding)
        }
        onGradeOverridesChanged = { renderOverrideNotice() }

        if (system == null) {
            // 독자 표 — 잠금만 풀면 되므로 행을 다시 그리지 않고 상태만 되돌린다.
            gradeRows.forEach { it.editLabel.isEnabled = true }
            binding.btnAddGrade.visibility = View.VISIBLE
            setGradeRowRemovable(true)
            // 견줄 기준이 없어졌으므로 재정의라는 말도 성립하지 않는다 — 표식과 요약을 함께 내린다.
            gradeRows.forEach { it.overrideBadge?.visibility = View.GONE }
            binding.textGradeOverrideNotice.visibility = View.GONE
            // 겹침은 체계와 무관하다 — 독자 표에서도 같은 숫자 둘은 순위를 못 가린다.
            renderGradeValueCollisionNotice(binding)
            return
        }
        container.removeAllViews()
        gradeRows.clear()
        val defaults = com.novelcharacter.app.data.model.GradeSystemRef.gradesFromJson(system.gradesJson)
        defaults.entries.sortedBy { it.value }.forEach { (label, def) ->
            addGradeRow(
                container, density, label,
                currentValues[label] ?: com.novelcharacter.app.util.GradeTable.formatValue(def),
                lockedLabel = true,
                onRowsChanged = { onGradeTableChanged(binding) },
                // 체계를 골랐으므로 견줄 기준이 생겼다 — 여기부터 '재정의'가 성립한다(B-71 ②).
                systemDefault = def
            )
        }
        binding.btnAddGrade.visibility = View.GONE
        renderOverrideNotice()
        // 체계를 고르면 등급 표가 통째로 바뀐다 — 컷도 그 자리에서 따라가야 한다 (B-138 곁다리).
        // 이 경로는 목록 로드가 비동기라 대결 축 로드와 순서가 갈리는데, 재조정은 어느 쪽이
        // 나중이어도 같은 결과를 낸다([duelGradeLabels]가 그때의 차례를 들고 있다).
        refreshDuelGradeEditor(binding)
    }

    // ── 대결 등급 산정 (B-113) ──

    /**
     * 이 세계관의 **캐릭터** 대결 축들. 이미지 축은 참가자가 캐릭터가 아니라 그 순위를
     * 캐릭터 필드에 쓸 수 없다(설계 4-2가 GRADE 타입으로 좁힌 것과 같은 부류의 제약이다).
     */
    private var duelAxes: List<com.novelcharacter.app.data.model.DuelAxis> = emptyList()

    /** 목록이 비동기라 code만 적어 두고, 로드 완료가 선택으로 바꾼다(체계 참조와 같은 배선). */
    private var pendingDuelAxisCode: String? = null

    /**
     * 스피너에 실린 항목 그대로 (B-134) — **null 한 자리는 "축을 고르세요" 자리다.**
     * 위치→축 되찾기를 [com.novelcharacter.app.util.DuelAxisChoice]가 들므로 이 창은 셈하지 않는다.
     */
    private var duelAxisItems: List<com.novelcharacter.app.data.model.DuelAxis?> = emptyList()

    /** 편집 중인 컷. 슬라이더가 진짜 상태를 들고 있고 이쪽은 로드/저장의 통로다. */
    private var duelGradeCuts: List<com.novelcharacter.app.data.model.DuelGradeRef.Cut> = emptyList()

    /**
     * [duelGradeCuts]가 **딛고 선 라벨 차례** — 재조정에 넘길 '옛 차례'다 (B-138).
     *
     * `DuelGradeAssign.reconcile`은 *"맨 아래에 등급이 붙은 경우"*를 가리려고 옛 차례를 받는다.
     * 옛 마지막 등급은 컷이 없었으므로(나머지 전부) 새로 컷을 받을 때 **100%**여야 하는데,
     * 컷만 봐서는 누가 마지막이었는지 알 수 없기 때문이다. 종전에는 두 호출부가 현재 차례를
     * 두 번 넘겼고(`labels, labels`), 그러면 그 가지가 **한 번도 실행되지 않아** S/A/B에 C를
     * 더하는 순간 **B 구간이 0%로 붕괴했다** — 사용자가 한 것은 등급 하나를 더한 것뿐인데
     * 종전 최하 등급의 사람들이 통째로 새 등급으로 옮겨 간다.
     *
     * 그래서 **컷을 세울 때마다 그때의 차례를 함께 적어 둔다.** 비어 있으면(옛 필드·손상 config)
     * 현재 차례로 떨어지는데, 그것이 `reconcile`이 KDoc에 적어 둔 *"모르면 넘기는 값"*이다 —
     * 없는 근거로 추측하지 않는다.
     */
    private var duelGradeLabels: List<String> = emptyList()

    /** 직전 반영 흔적 — 화면에서 만들지 않고 **원문을 그대로 실어 나른다**(반영만이 이것을 쓴다). */
    private var duelGradeLastApplied: com.novelcharacter.app.data.model.DuelGradeRef.LastApplied? = null

    private fun setupDuelGradeSection(binding: DialogFieldEditBinding) {
        binding.switchDuelGrade.setOnCheckedChangeListener { _, checked ->
            binding.duelGradeBody.visibility = if (checked) View.VISIBLE else View.GONE
            if (checked) refreshDuelGradeEditor(binding)
        }
        binding.spinnerDuelAxis.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // 실재 축을 고르면 그것이 곧 이 필드가 가리키는 축이다 — 목록을 다시 세울 때
                // (축을 새로 만든 경우) 방금 고른 것이 유지된다. **자리 표시용 항목에서는
                // 옮기지 않는다**: 어댑터를 채우는 것만으로도 이 콜백이 0번으로 한 번 오는데,
                // 거기서 끊긴 code를 지우면 댕글링 표시가 스스로 사라진다(B-134).
                duelAxisItems.getOrNull(position)?.let { pendingDuelAxisCode = it.code }
                refreshDuelGradeEditor(binding)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        binding.duelGradeSlider.onCutsChanged = { cuts ->
            duelGradeCuts = cuts
            renderDuelGradeNotice(binding)
            renderDuelGradeBoundaryRow(binding)
        }
        binding.duelGradeSlider.onSelectionChanged = { renderDuelGradeBoundaryRow(binding) }
        // 겹친 구분선(0% 구간) — 어느 경계인지 물어야 한다. 임의로 고르면 사용자가 끌던 것과
        // 다른 경계가 움직인다(설계 4-4 ⓒ).
        binding.duelGradeSlider.onAmbiguousTap = { candidates -> askDuelGradeBoundary(binding, candidates) }

        binding.btnDuelGradeMinus.setOnClickListener { binding.duelGradeSlider.nudgeSelected(-STEP_PERCENT) }
        binding.btnDuelGradePlus.setOnClickListener { binding.duelGradeSlider.nudgeSelected(STEP_PERCENT) }
        binding.editDuelGradePercent.setOnEditorActionListener { view, _, _ ->
            view.text.toString().trim().toDoubleOrNull()?.let { binding.duelGradeSlider.setSelectedPercent(it) }
            renderDuelGradeBoundaryRow(binding)
            true
        }
        binding.btnDuelGradeSuggest.setOnClickListener { suggestDuelGradeCuts(binding) }
        binding.btnDuelGradeApply.setOnClickListener { openDuelGradeApply(binding) }
        binding.btnDuelAxisCreate.setOnClickListener { promptCreateDuelAxis(binding) }
    }

    /**
     * 목록 로드 완료 — 어댑터를 채우고, 편집 중 필드가 가리키던 축을 선택으로 반영한다.
     *
     * **항목과 선택을 한 계산이 함께 낸다**([DuelAxisChoice] — B-134). 종전에는 어댑터를 채운 뒤
     * *"못 찾으면 `setSelection`을 부르지 않는다"*로 두었는데, `AbsSpinner.setAdapter`가 항목이
     * 있으면 그 자리에서 0번을 고르므로 **안 부르는 것이 곧 0번이었다** — 주석이 바로 그 옆에서
     * 금지하던 오배정이 그대로 일어났다. 사유와 처방은 그 파일의 KDoc에 있다.
     */
    private fun applyDuelAxisList(binding: DialogFieldEditBinding) {
        val choice = com.novelcharacter.app.util.DuelAxisChoice.resolve(duelAxes, pendingDuelAxisCode)
        duelAxisItems = choice.items
        val labels = choice.items.map { it?.name ?: getString(R.string.duel_grade_axis_pick) }
        binding.spinnerDuelAxis.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item,
            labels.ifEmpty { listOf(getString(R.string.duel_grade_no_axis)) }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerDuelAxis.setSelection(choice.selection)
        refreshDuelGradeEditor(binding)
    }

    /** 지금 화면의 등급 행이 정한 라벨 차례(높은 등급부터) — 슬라이더가 나눌 대상이다. */
    private fun currentGradeLabels(): List<String> {
        val outcome = com.novelcharacter.app.util.GradeTable.build(
            gradeRows.map { it.editLabel.text.toString() to it.editValue.text.toString() }
        )
        return com.novelcharacter.app.util.DuelGradeAssign.orderedLabels(outcome.grades)
    }

    /**
     * 대결 축을 **이 창에서 바로 만든다** (2026.08.07 사용자 요청).
     *
     * 종전 사유 줄은 *"대결 탭에서 축을 먼저 만드세요"*라고 내보냈다 — 하던 필드 편집을 접고
     * 나갔다 와야 하고, 돌아오면 적어 두던 것이 사라져 있다(원칙 04 — 교정 경로는 문제를
     * 말한 그 자리에 있어야 한다).
     *
     * **이름만 묻는다.** `DuelAxis`의 나머지는 전부 기본값이 있고, 필드 연결·순서는 축을
     * 만든 뒤 대결 탭에서 정하는 것이 원래 동선이다. 여기서 그 전부를 물으면 축 편집 창을
     * 두 벌 만드는 셈이고, 두 벌이 되는 순간 한쪽이 낡는다.
     * 참가자 종류는 **캐릭터로 고정**이다 — 이미지 축의 순위는 캐릭터 필드에 쓸 수 없어
     * 이 자리에서 고를 이유가 없다(축 목록도 같은 기준으로 거른다).
     */
    private fun promptCreateDuelAxis(binding: DialogFieldEditBinding) {
        if (universeId == 0L) return
        val context = requireContext()
        val input = EditText(context).apply {
            hint = getString(R.string.duel_grade_create_axis_hint)
            setSingleLine()
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 16, 64, 0)
            addView(TextView(context).apply {
                text = getString(R.string.duel_grade_create_axis_desc)
                textSize = 12f
            })
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.duel_grade_create_axis_title)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.save, null)
            .create()
        dialog.show()
        // 이름이 비면 창을 닫지 않는다 — 닫으면 사용자는 만들어진 줄 알고 돌아온다(R-27).
        dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.toString().trim()
            if (name.isEmpty()) {
                input.error = getString(R.string.duel_grade_create_axis_name_required)
                return@setOnClickListener
            }
            dialog.dismiss()
            createDuelAxis(binding, name)
        }
    }

    /** 만든 축을 목록에 넣고 **그것을 고른 상태로** 돌려준다 — 만들고 다시 고르게 하면 마찰이다. */
    private fun createDuelAxis(binding: DialogFieldEditBinding, name: String) {
        lifecycleScope.launch {
            val created = try {
                val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                val axis = com.novelcharacter.app.data.model.DuelAxis(
                    universeId = universeId,
                    name = name,
                    targetType = com.novelcharacter.app.data.model.DuelAxis.TARGET_CHARACTER,
                    displayOrder = duelAxes.size
                )
                axis.copy(id = app.database.duelAxisDao().insert(axis))
            } catch (e: Exception) {
                Log.e("FieldEditDialog", "Failed to create duel axis", e)
                null
            }
            // 이 창은 뷰 바인딩을 필드로 들지 않는다(`binding`은 람다가 잡은 지역값이라
            // 늘 유효하다) — 확인할 것은 창이 아직 붙어 있는가뿐이다.
            if (!isAdded) return@launch
            if (created == null) {
                android.widget.Toast.makeText(
                    requireContext(), R.string.duel_grade_create_axis_failed, android.widget.Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            duelAxes = duelAxes + created
            pendingDuelAxisCode = created.code
            applyDuelAxisList(binding)   // 이 안에서 refreshDuelGradeEditor까지 돈다
            android.widget.Toast.makeText(
                requireContext(),
                getString(R.string.duel_grade_create_axis_done, created.name),
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * 지금 고른 축 — **자리 표시용 항목을 고른 상태면 null이다**(가리키던 축이 지워졌다는 뜻).
     *
     * `duelAxes`가 아니라 [duelAxisItems]에서 찾는 것이 요점이다(B-134). 댕글링일 때는 앞에
     * 자리가 하나 더 서므로 두 목록의 위치가 한 칸씩 어긋나는데, 그 셈을 이 창이 따로 하면
     * 어긋나는 날이 온다 — 위치→축은 [DuelAxisChoice.Choice.axisAt]이 단일 소스다.
     */
    private fun selectedDuelAxis(binding: DialogFieldEditBinding): com.novelcharacter.app.data.model.DuelAxis? =
        duelAxisItems.getOrNull(binding.spinnerDuelAxis.selectedItemPosition)

    /**
     * 대결 등급 산정이 **지금 성립하는가** — 성립하지 않으면 그 사유 문구, 성립하면 null.
     *
     * **화면(사유 줄)과 저장 검증이 같은 함수를 본다.** 두 벌로 두면 *화면은 괜찮다고 하는데
     * 저장이 막히는* 또는 그 반대의 어긋남이 생기고, 후자가 실제로 있던 버그다 —
     * 사유 줄은 떠 있는데 저장은 **말없이 스위치를 되돌렸다**(아래 [saveField] 주석).
     */
    private fun duelGradeProblem(binding: DialogFieldEditBinding): String? {
        val labels = currentGradeLabels()
        val axis = selectedDuelAxis(binding)
        return when {
            duelAxes.isEmpty() -> getString(R.string.duel_grade_no_axis)
            axis == null -> getString(R.string.duel_grade_axis_missing)
            axis.universeId != universeId -> getString(R.string.duel_grade_axis_foreign)
            labels.isEmpty() -> getString(R.string.duel_grade_no_labels)
            labels.size < 2 -> getString(R.string.duel_grade_single_label)
            else -> null
        }
    }

    /**
     * 슬라이더를 지금 상태로 다시 세운다 — **성립하지 않으면 슬라이더 대신 사유 한 줄**이다.
     *
     * 막을 것이 셋이고 셋 다 조용히 틀리는 부류다: 축이 없음 · 축이 남의 세계관 것
     * (오배정 이중 방어, 설계 4-2 ⓑ) · 나눌 등급이 없음.
     */
    private fun refreshDuelGradeEditor(binding: DialogFieldEditBinding) {
        if (!binding.switchDuelGrade.isChecked) return
        val labels = currentGradeLabels()
        val problem = duelGradeProblem(binding)
        binding.duelGradeProblem.text = problem.orEmpty()
        binding.duelGradeProblem.visibility = if (problem == null) View.GONE else View.VISIBLE
        binding.duelGradeEditor.visibility = if (problem == null) View.VISIBLE else View.GONE
        // 축이 하나도 없을 때만 만들기를 연다 — 있는데 못 고른 경우는 고르면 되고,
        // 그 자리에 만들기를 세우면 축이 뜻 없이 불어난다.
        binding.btnDuelAxisCreate.visibility =
            if (duelAxes.isEmpty()) View.VISIBLE else View.GONE
        if (problem != null) return

        // 등급 표가 바뀌었으면 컷을 따라가게 한다 — 기존 배정을 보존하는 방향으로.
        // 옛 차례를 함께 넘겨야 "맨 아래에 등급이 붙은 경우"가 가려진다([duelGradeLabels], B-138).
        val reconciled = com.novelcharacter.app.util.DuelGradeAssign.reconcile(
            duelGradeCuts.ifEmpty { com.novelcharacter.app.util.DuelGradeAssign.evenCuts(labels) },
            duelGradeLabels.ifEmpty { labels },
            labels
        )
        duelGradeCuts = reconciled.cuts
        duelGradeLabels = labels
        binding.duelGradeSlider.setData(labels, duelGradeCuts)
        renderDuelGradeNotice(binding)
        renderDuelGradeBoundaryRow(binding)
    }

    /** 0% 구간은 오류가 아니라 사실이다 — 그래도 말하지 않으면 사용자는 등급이 빠진 줄 모른다. */
    private fun renderDuelGradeNotice(binding: DialogFieldEditBinding) {
        val labels = currentGradeLabels()
        var previous = 0.0
        val empty = mutableListOf<String>()
        labels.forEachIndexed { index, label ->
            val until = duelGradeCuts.getOrNull(index)?.topPercent ?: 100.0
            if (until - previous < 0.05) empty.add(label)
            previous = until
        }
        binding.duelGradeNotice.text =
            if (empty.isEmpty()) "" else getString(R.string.duel_grade_zero_segment, empty.joinToString(", "))
        binding.duelGradeNotice.visibility = if (empty.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 정밀 조정 줄 — 고른 경계가 없으면 스테퍼·숫자 칸을 죽여 둔다(무엇을 고치는지 모르니까). */
    private fun renderDuelGradeBoundaryRow(binding: DialogFieldEditBinding) {
        val index = binding.duelGradeSlider.selectedIndex
        val labels = currentGradeLabels()
        val cut = index?.let { duelGradeCuts.getOrNull(it) }
        val enabled = cut != null
        binding.btnDuelGradeMinus.isEnabled = enabled
        binding.btnDuelGradePlus.isEnabled = enabled
        binding.editDuelGradePercent.isEnabled = enabled
        if (cut == null || index == null) {
            binding.duelGradeBoundaryLabel.text = getString(R.string.duel_grade_select_boundary_hint)
            binding.editDuelGradePercent.setText("")
            return
        }
        binding.duelGradeBoundaryLabel.text = getString(
            R.string.duel_grade_selected_boundary, cut.label, labels.getOrNull(index + 1).orEmpty()
        )
        binding.editDuelGradePercent.setText(formatPercent(cut.topPercent))
    }

    /** 겹친 구분선을 탭했을 때 — 후보를 목록으로 보여 사용자가 고른다. */
    private fun askDuelGradeBoundary(binding: DialogFieldEditBinding, candidates: List<Int>) {
        val labels = currentGradeLabels()
        val items = candidates.map { index ->
            val cut = duelGradeCuts[index]
            getString(
                R.string.duel_grade_boundary_item,
                cut.label, labels.getOrNull(index + 1).orEmpty(), formatPercent(cut.topPercent)
            )
        }.toTypedArray()
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.duel_grade_pick_boundary_title)
            .setItems(items) { _, which -> binding.duelGradeSlider.select(candidates[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun formatPercent(value: Double): String =
        if (value == value.toInt().toDouble()) "${value.toInt()}.0" else value.toString()

    /**
     * 이 축의 점수표를 읽는다 — 순위표·목록 정렬·통계와 **같은 진입점**
     * ([com.novelcharacter.app.data.repository.DuelRepository.scoresOf])이라
     * 여기서 본 수와 순위표의 수가 갈리지 않는다([DuelScoreIndex] 계약 1).
     *
     * @param app 앱 컨테이너를 **인자로 받는다** — 이 함수는 배경에서 도는데
     *   `requireContext()`는 창이 사라지면 그 스레드에서 `IllegalStateException`을 던진다.
     */
    private suspend fun loadDuelScores(
        app: com.novelcharacter.app.NovelCharacterApp,
        axis: com.novelcharacter.app.data.model.DuelAxis
    ): com.novelcharacter.app.util.DuelScoreIndex.AxisScores {
        val participants = app.characterRepository
            .getCharactersByUniverseList(axis.universeId).map { it.code }
        return app.duelRepository.scoresOf(axis, participants)
    }

    /**
     * [경계 제안] — 점수 분포의 큰 간격으로 구분선을 옮긴다.
     *
     * **몇 개를 옮겼는지 말한다.** 라벨이 아홉인데 자연 단절이 셋뿐일 수 있고, 그때 조용히
     * 셋만 옮기면 사용자는 전부 분포에 맞춰진 줄로 읽는다(변수 제어 — 조용히 덜 하지 않는다).
     */
    private fun suggestDuelGradeCuts(binding: DialogFieldEditBinding) {
        val axis = selectedDuelAxis(binding) ?: return
        val labels = currentGradeLabels()
        if (labels.size < 2) return
        binding.btnDuelGradeSuggest.isEnabled = false
        val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
        lifecycleScope.launch {
            // **점수 적합을 주 스레드에서 돌리지 않는다** — `DuelViewModel`의 KDoc이 실측을
            // 든다(900명·18,000판에서 적합 128ms, 캐릭터 수의 제곱). 그 계층은 전부
            // `Dispatchers.Default`로 넘기는데 이 버튼과 대결 등급 반영 시트만 밖에 있었다.
            val suggestion = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                try {
                    com.novelcharacter.app.util.DuelGradeAssign.suggestCuts(loadDuelScores(app, axis), labels)
                } catch (e: Exception) {
                    Log.e("FieldEditDialog", "Failed to suggest duel grade cuts", e)
                    null
                }
            }
            if (!isAdded) return@launch
            binding.btnDuelGradeSuggest.isEnabled = true
            if (suggestion == null) {
                android.widget.Toast.makeText(
                    requireContext(), getString(R.string.duel_grade_suggest_failed), android.widget.Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            duelGradeCuts = suggestion.cuts
            // 컷을 세우는 자리는 그때의 라벨 차례도 함께 적는다 (B-138) — 이 둘은 늘 짝이다.
            duelGradeLabels = labels
            binding.duelGradeSlider.setData(labels, duelGradeCuts)
            renderDuelGradeNotice(binding)
            renderDuelGradeBoundaryRow(binding)
            android.widget.Toast.makeText(
                requireContext(),
                if (suggestion.moved > 0) getString(R.string.duel_grade_suggest_moved, suggestion.moved)
                else getString(R.string.duel_grade_suggest_none),
                android.widget.Toast.LENGTH_LONG
            ).show()
        }
    }

    /**
     * [등급 반영] — 미리보기를 띄운다.
     *
     * **저장되지 않은 필드에서는 열지 않는다.** 반영은 이 필드의 값을 캐릭터들에게 쓰는
     * 일이라 대상 필드가 DB에 있어야 하고, 지금 화면의 컷도 저장돼 있어야 *"미리보기에서
     * 본 것"*과 *"반영된 것"*이 같다. 새 필드·미저장 변경이면 먼저 저장하라고 말한다.
     */
    private fun openDuelGradeApply(binding: DialogFieldEditBinding) {
        val existing = existingField
        val axis = selectedDuelAxis(binding)
        if (existing == null || axis == null) {
            android.widget.Toast.makeText(
                requireContext(), getString(R.string.duel_grade_apply_save_first), android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        val labels = currentGradeLabels()
        val problems = com.novelcharacter.app.util.DuelGradeAssign.validate(duelGradeCuts, labels)
        if (problems.isNotEmpty()) {
            android.widget.Toast.makeText(
                requireContext(), getString(R.string.duel_grade_apply_fix_cuts), android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        // 화면의 컷이 저장본과 다르면 미리보기가 거짓을 말한다 — 저장을 먼저 요구한다.
        val saved = com.novelcharacter.app.data.model.DuelGradeRef.fromConfig(existing.config)
        if (saved?.axisCode != axis.code || saved.cuts != duelGradeCuts) {
            android.widget.Toast.makeText(
                requireContext(), getString(R.string.duel_grade_apply_save_first), android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        com.novelcharacter.app.ui.duel.DuelGradeApplySheet
            .newInstance(existing.id, axis.code)
            .show(parentFragmentManager, "duelGradeApply")
    }

    /** 체계 참조 중에는 행 삭제 버튼을 숨긴다 — 라벨 집합은 체계가 정한다(R-24). */
    private fun setGradeRowRemovable(removable: Boolean) {
        gradeRows.forEach { row ->
            (row.container as? LinearLayout)?.let { rowLayout ->
                for (i in 0 until rowLayout.childCount) {
                    (rowLayout.getChildAt(i) as? ImageButton)?.visibility =
                        if (removable) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private lateinit var colorSettings: ColorFieldSettings

    private var stagedColorSlots: com.novelcharacter.app.util.color.ColorSlotEdits.Preview? = null
    private var stagedTemplateColorSlots: com.novelcharacter.app.util.color.ColorSlotEdits? = null

    private fun setupColorSettings(binding: DialogFieldEditBinding, restoredSlots: ArrayList<String>?) {
        val stored = restoredConfig ?: existingField?.config ?: prefillField?.config.orEmpty()
        colorSettings = ColorFieldSettings(
            requireContext(), com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(stored),
            com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(existingField?.config.orEmpty()).slots,
            restoredSlots
        ) { binding.editFieldName.text?.toString().orEmpty() }
        val parent = binding.selectOptionsLayout.parent as LinearLayout
        parent.addView(colorSettings.root, parent.indexOfChild(binding.selectOptionsLayout))
        val app = requireActivity().application as com.novelcharacter.app.NovelCharacterApp
        lifecycleScope.launch {
            val packs = withContext(Dispatchers.IO) { runCatching { app.colorPackRepository.dictionary.packs }.getOrDefault(emptyList()) }
            if (formBinding === binding) colorSettings.updatePacks(packs)
        }
    }

    private fun setupTypeSpinner(binding: DialogFieldEditBinding) {
        val types = FieldType.entries.toTypedArray()
        val labels = types.map { it.label }
        val spinnerAdapter = object : ArrayAdapter<String>(requireContext(), android.R.layout.simple_spinner_item, labels) {
            override fun getDropDownView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                if (types[position] != FieldType.COLOR) return super.getDropDownView(position, null, parent)
                return layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false).apply {
                    findViewById<TextView>(android.R.id.text1).setText(R.string.color_type_label)
                    findViewById<TextView>(android.R.id.text2).setText(R.string.color_type_help)
                }
            }
        }
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerFieldType.adapter = spinnerAdapter
        fieldTypeSpinner = binding.spinnerFieldType

        // Display format spinner
        val formatLabels = DisplayFormat.labels()
        val formatAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, formatLabels)
        formatAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerDisplayFormat.adapter = formatAdapter

        // 서술형 여부 — AI 작성 보조가 값 추천 경로로 갈지 긴 글 경로로 갈지 가른다.
        val narrativeAdapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, NarrativeMode.labels()
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        binding.spinnerNarrativeMode.adapter = narrativeAdapter

        // AI 추천 대상 3단(B-80) — 전부 / 개별만 / 끄기. 라벨의 단일 소스는 SuggestMode다.
        binding.spinnerAiSuggest.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item,
            com.novelcharacter.app.data.model.FieldAiPolicy.SuggestMode.entries.map { it.label }
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        // Percentile toggle
        binding.switchPercentileEnabled.setOnCheckedChangeListener { _, isChecked ->
            binding.percentileScopeLayout.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        binding.spinnerFieldType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val selectedType = types[position]
                colorSettings.root.visibility = if (selectedType == FieldType.COLOR) View.VISIBLE else View.GONE
                if (selectedType == FieldType.COLOR) {
                    colorConversionBanner?.visibility = View.GONE
                    suggestColorMode(binding)
                }
                binding.selectOptionsLayout.visibility =
                    if (selectedType == FieldType.SELECT) View.VISIBLE else View.GONE
                binding.gradeLayout.visibility =
                    if (selectedType == FieldType.GRADE) View.VISIBLE else View.GONE
                // 대결 등급 산정(B-113)은 GRADE + 캐릭터 필드 + 세계관 안에서만 성립한다.
                // SELECT까지 넓히지 않는 것은 선택지에 서열이 없어 컷을 정의할 수 없어서다(설계 4-2).
                binding.duelGradeLayout.visibility = if (
                    selectedType == FieldType.GRADE && universeId != 0L &&
                    currentEntityType() == FieldDefinition.ENTITY_CHARACTER
                ) View.VISIBLE else View.GONE
                binding.calculatedLayout.visibility =
                    if (selectedType == FieldType.CALCULATED) View.VISIBLE else View.GONE
                binding.displayFormatLayout.visibility =
                    if (selectedType == FieldType.TEXT || selectedType == FieldType.MULTI_TEXT) View.VISIBLE else View.GONE
                // 서술형은 TEXT에서만 성립한다(SELECT는 옵션 계약, NUMBER·BODY_SIZE는 형식 계약).
                binding.narrativeModeLayout.visibility =
                    if (NarrativeMode.isEligibleType(selectedType)) View.VISIBLE else View.GONE
                // 시스템 연동: CALCULATED 제외 + **이 종류에서 성립하는 역할이 있을 때만** (B-81).
                // 두 조건 다 "성립하지 않으면 보이지 않는다"(R-24)의 같은 적용이다.
                binding.semanticRoleLayout.visibility =
                    if (selectedType != FieldType.CALCULATED && semanticRoleOptions.isNotEmpty())
                        View.VISIBLE else View.GONE
                // 통계 설정: 모든 타입 지원 (CALCULATED 포함 — 수식 결과를 통계 분석 가능)
                binding.statsSettingsLayout.visibility = View.VISIBLE
                // NUMBER 전용 구간 설정
                binding.binningLayout.visibility =
                    if (selectedType == FieldType.NUMBER) View.VISIBLE else View.GONE
                // 구조화 입력: TEXT, BODY_SIZE
                binding.structuredInputLayout.visibility =
                    if (selectedType == FieldType.TEXT || selectedType == FieldType.BODY_SIZE) View.VISIBLE else View.GONE
                // 체형 분석 설정: BODY_SIZE 전용
                binding.bodyAnalysisSettingsLayout.visibility =
                    if (selectedType == FieldType.BODY_SIZE) View.VISIBLE else View.GONE
                setupCardDisplaySection(binding, selectedType)
                // 상위 % 표기: NUMBER, CALCULATED, BODY_SIZE, GRADE — **그리고 그 종류에 소비처가 있을 때만**
                val isNumericType = selectedType == FieldType.NUMBER || selectedType == FieldType.CALCULATED || selectedType == FieldType.BODY_SIZE || selectedType == FieldType.GRADE
                val entityType = currentEntityType()
                binding.percentileLayout.visibility =
                    if (isNumericType && entityType in PERCENTILE_CAPABLE_ENTITY_TYPES) View.VISIBLE else View.GONE
                // 랜덤 생성: NUMBER, SELECT, GRADE — 같은 결(🎲을 그리는 폼이 있는 종류만)
                val isRandomizable = selectedType == FieldType.NUMBER || selectedType == FieldType.SELECT || selectedType == FieldType.GRADE
                val randomVisible = isRandomizable && entityType in RANDOM_CAPABLE_ENTITY_TYPES
                binding.randomLayout.visibility = if (randomVisible) View.VISIBLE else View.GONE
                if (randomVisible) updateRandomNumberOptionsVisibility(binding)
                // 값 데이터 라이브러리: 라이브러리가 값 카탈로그를 관리하는 종류에서만 (R-24)
                updateFieldLibraryVisibility(binding)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private var colorConversionBanner: View? = null
    private var colorModeSuggested = false

    /**
     * **글자 필드를 색상으로 바꿀 때 담는 방식을 지금 값의 모양으로 맞춘다** (2026.12.05 사용자 요청).
     * 판정은 [com.novelcharacter.app.util.color.ColorModeSuggestion]이 든다. 아직 색 설정이 없는 기존
     * 필드에서 한 번만 한다 — 회전으로 되살린 폼(사용자가 이미 고른 것)이나 원래 색상 필드는 건드리지 않는다.
     *
     * **기본 필드(템플릿)도 같다** (2026.12.05 사용자 요청) — 템플릿 자체에는 값이 없으므로 그 템플릿에서
     * 나온 필드 전부(모든 세계관 · 무소속)의 값을 모아 본다. 종전에는 템플릿에서 바꾸면 늘 '한 색'으로
     * 시작해, 쉼표로 여럿 적은 값이 있는 `머리색`을 전파하면 그 값이 통째로 읽을 수 없게 됐다.
     */
    private fun suggestColorMode(binding: DialogFieldEditBinding) {
        val field = existingField ?: return
        val template = templateCode.takeIf { field.id == 0L }
        if (colorModeSuggested || (field.id == 0L && template == null) ||
            field.fieldType == FieldType.COLOR || restoredConfig != null) return
        if (runCatching { org.json.JSONObject(field.config).has(com.novelcharacter.app.data.model.ColorFieldConfig.KEY) }.getOrDefault(false)) return
        colorModeSuggested = true
        val app = requireActivity().application as com.novelcharacter.app.NovelCharacterApp
        val multi = com.novelcharacter.app.util.FieldValueTokenizer.isMultiToken(field)
        lifecycleScope.launch {
            val values = withContext(Dispatchers.IO) {
                val access = fieldValueAccess(app, field.entityType)
                if (template == null) access.loadNonEmpty(field.id)
                else app.defaultFieldTemplateRepository.linkedFields(template)
                    .filter { it.entityType == field.entityType }
                    .flatMap { access.loadNonEmpty(it.id) }
            }
            if (formBinding !== binding || currentFieldType() != FieldType.COLOR) return@launch
            val result = com.novelcharacter.app.util.color.ColorModeSuggestion.suggest(values, multi)
            val modeLabel = getString(when (result.mode) {
                com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SINGLE -> R.string.color_mode_single
                com.novelcharacter.app.data.model.ColorFieldConfig.Mode.LIST -> R.string.color_mode_list
                com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS -> R.string.color_mode_slots
            })
            val why = when (result.reason) {
                com.novelcharacter.app.util.color.ColorModeSuggestion.Reason.SLOT_LABELS ->
                    getString(R.string.color_mode_reason_slots, result.count, result.slots.joinToString(", "))
                com.novelcharacter.app.util.color.ColorModeSuggestion.Reason.COMMA_VALUES ->
                    getString(R.string.color_mode_reason_comma, result.count)
                com.novelcharacter.app.util.color.ColorModeSuggestion.Reason.MULTI_FIELD -> getString(R.string.color_mode_reason_multi)
                com.novelcharacter.app.util.color.ColorModeSuggestion.Reason.SINGLE_VALUES ->
                    getString(R.string.color_mode_reason_single, result.count)
                com.novelcharacter.app.util.color.ColorModeSuggestion.Reason.NO_VALUES -> getString(R.string.color_mode_reason_none)
            }
            val note = getString(if (template == null) R.string.color_mode_suggested else R.string.color_mode_suggested_template, modeLabel, why)
            colorSettings.applySuggestion(result.mode, result.slots, note)
        }
    }

    private fun suggestColorConversion(binding: DialogFieldEditBinding) {
        val field = existingField ?: return
        if (field.id == 0L || field.fieldType !in setOf(FieldType.TEXT, FieldType.MULTI_TEXT)) return
        val app = requireActivity().application as com.novelcharacter.app.NovelCharacterApp
        val prefs = app.getSharedPreferences("color_picker_ui_state", android.content.Context.MODE_PRIVATE)
        val key = "conversion_dismissed_" + field.id + "_" + field.key
        if (prefs.getBoolean(key, false) || restoredType?.let(FieldType::fromName) == FieldType.COLOR) return
        val list = com.novelcharacter.app.util.FieldValueTokenizer.isMultiToken(field)
        val mode = if (list) com.novelcharacter.app.data.model.ColorFieldConfig.Mode.LIST
            else com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SINGLE
        lifecycleScope.launch {
            val counts = withContext(Dispatchers.IO) {
                val values = fieldValueAccess(app, field.entityType).loadNonEmpty(field.id)
                if (values.isEmpty()) return@withContext 0 to 0
                val resolveName = colorNameResolver(app, field.id)
                val cache = HashMap<String, Boolean>()
                values.size to values.count { raw ->
                    cache.getOrPut(raw) {
                        val tokens = com.novelcharacter.app.util.color.ColorValue.parseList(raw, mode)
                        tokens.isNotEmpty() && tokens.all { token ->
                            com.novelcharacter.app.util.color.ColorValue.parse(token.raw, resolveName) !is
                                com.novelcharacter.app.util.color.ColorValue.Unreadable
                        }
                    }
                }
            }
            if (formBinding !== binding || currentFieldType() == FieldType.COLOR || counts.second <= counts.first / 2) return@launch
            val ctx = context ?: return@launch
            val banner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply { text = getString(R.string.color_conversion_summary, counts.first, counts.second) })
                addView(com.google.android.material.button.MaterialButton(ctx).apply {
                    setText(R.string.color_convert_action)
                    setOnClickListener {
                        // 담는 방식은 종류를 고르는 순간 값 모양으로 맞춘다([suggestColorMode]) — 두 길이 같다.
                        binding.spinnerFieldType.setSelection(FieldType.COLOR.ordinal)
                    }
                })
                addView(com.google.android.material.button.MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    setText(R.string.close)
                    setOnClickListener {
                        prefs.edit().putBoolean(key, true).apply()
                        colorConversionBanner?.visibility = View.GONE
                    }
                })
            }
            val parent = binding.spinnerFieldType.parent as LinearLayout
            parent.addView(banner, parent.indexOfChild(binding.spinnerFieldType))
            colorConversionBanner = banner
        }
    }

    private fun setupTabSwitching(binding: DialogFieldEditBinding) {
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                when (tab?.position) {
                    0 -> {
                        binding.basicTabContent.visibility = View.VISIBLE
                        binding.advancedTabContent.visibility = View.GONE
                    }
                    1 -> {
                        binding.basicTabContent.visibility = View.GONE
                        binding.advancedTabContent.visibility = View.VISIBLE
                    }
                }
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    /**
     * 이 필드 종류에서 고를 수 있는 시맨틱 역할 (B-81).
     *
     * **역할 목록을 종류가 가린다 — 섹션을 종류 이름으로 감추지 않는다.** 지금은 역할 여덟이
     * 전부 캐릭터 축이라 사건·작품에서는 이 목록이 비고, 그 사실만 보고 섹션이 사라진다
     * (R-24가 조건문 없이 성립한다). 사건·작품 역할이 [SemanticRole.entityTypes]에 실리면
     * 이 파일을 고치지 않아도 섹션이 저절로 다시 선다.
     *
     * **이미 저장된 역할이 지금 종류에서 성립하지 않아도 목록에서 빼지 않는다** — 빼면 다음
     * 저장에서 그 역할이 조용히 지워진다(개발 의도 2번: 말없는 유실 금지). 보이게 두고
     * 사용자가 직접 '없음'으로 내리게 한다.
     */
    private val semanticRoleOptions: List<SemanticRole> by lazy {
        val applicable = SemanticRole.forEntityType(currentEntityType())
        val saved = existingField?.let { SemanticRole.fromConfig(it.config) }
        if (saved != null && saved !in applicable) applicable + saved else applicable
    }

    private fun setupSemanticRoleSpinner(binding: DialogFieldEditBinding) {
        // 성립하는 역할이 0개면 세울 것이 없다 — 타입 스피너 쪽 가시성도 같은 조건을 본다.
        if (semanticRoleOptions.isEmpty()) {
            binding.semanticRoleLayout.visibility = View.GONE
            return
        }
        val roleLabels = listOf(getString(R.string.label_semantic_role_none)) +
            semanticRoleOptions.map { it.label }
        val adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, roleLabels)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerSemanticRole.adapter = adapter

        // 연동 규칙 스피너 설정
        setupLinkageRuleSpinner(binding)
        // 사망 이력 연동 스위치 — 같은 삽입점·같은 생성 방식(위 스피너의 형제)
        setupDeathWhileAliveSwitch(binding)

        binding.spinnerSemanticRole.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (position == 0) {
                    binding.textSemanticRoleDesc.visibility = View.GONE
                    linkageRuleContainer?.visibility = View.GONE
                    deathWhileAliveContainer?.visibility = View.GONE
                } else {
                    val role = semanticRoleOptions[position - 1]
                    binding.textSemanticRoleDesc.text = role.description
                    binding.textSemanticRoleDesc.visibility = View.VISIBLE
                    // AGE 선택 시 연동 규칙 표시
                    linkageRuleContainer?.visibility = if (role == SemanticRole.AGE) View.VISIBLE else View.GONE
                    // 사망연도 선택 시 사망 이력 연동 표시 (R-24 — 성립하지 않는 조합은 보이지 않는다)
                    deathWhileAliveContainer?.visibility =
                        if (role == SemanticRole.DEATH_YEAR) View.VISIBLE else View.GONE
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private var linkageRuleContainer: View? = null
    private var linkageRuleSpinner: android.widget.Spinner? = null
    private var deathWhileAliveContainer: View? = null
    private var deathWhileAliveSwitch: androidx.appcompat.widget.SwitchCompat? = null
    private var existingAliveValue: String? = null
    private var existingDeadValue: String? = null

    private fun setupLinkageRuleSpinner(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density
        val ctx = requireContext()

        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * density).toInt()
            }
        }

        val label = android.widget.TextView(ctx).apply {
            text = getString(R.string.linkage_rule_label)
            textSize = 12f
            setTextColor(ctx.getColor(R.color.text_secondary))
        }
        container.addView(label)

        val spinner = android.widget.Spinner(ctx).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                (48 * density).toInt()
            )
        }
        val ruleLabels = listOf(
            getString(R.string.linkage_rule_age_anchor),
            getString(R.string.linkage_rule_birth_anchor)
        )
        val ruleAdapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, ruleLabels)
        ruleAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinner.adapter = ruleAdapter
        container.addView(spinner)

        // semanticRoleDesc 뒤에 삽입
        val parent = binding.textSemanticRoleDesc.parent as? android.view.ViewGroup
        if (parent != null) {
            val descIndex = parent.indexOfChild(binding.textSemanticRoleDesc)
            parent.addView(container, descIndex + 1)
        }

        linkageRuleContainer = container
        linkageRuleSpinner = spinner
    }

    /**
     * **사망 이력 연동** 스위치 — 역할이 사망연도일 때만 보인다(요청 ②).
     *
     * `linkageRuleContainer`(AGE 전용)와 **같은 삽입점**(`textSemanticRoleDesc` 뒤)·같은
     * 생성 방식이다. 새 레이아웃 파일을 만들지 않는 것이 그 자리의 기존 관행이다.
     *
     * 목적문 한 줄이 함께 선다(R-25 — "무엇이 어디서 어떻게"). 스위치만 두면 고급탭의
     * "뭐가 뭐지" 부류가 하나 더 생긴다.
     */
    private fun setupDeathWhileAliveSwitch(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density
        val ctx = requireContext()

        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        }

        val switch = androidx.appcompat.widget.SwitchCompat(ctx).apply {
            text = getString(R.string.death_while_alive_label)
            textSize = 14f
            // 기본은 켬이다 — 끔이 기본이면 업데이트 뒤에도 값이 계속 사라진다
            // ([DeathWhileAliveLink.enabledInConfig]가 그 기본값의 단일 소스다).
            isChecked = true
            minHeight = (48 * density).toInt()
        }
        container.addView(switch)

        val purpose = android.widget.TextView(ctx).apply {
            text = getString(R.string.death_while_alive_purpose)
            textSize = 12f
            setTextColor(ctx.getColor(R.color.text_secondary))
        }
        container.addView(purpose)

        val parent = binding.textSemanticRoleDesc.parent as? android.view.ViewGroup
        if (parent != null) {
            val descIndex = parent.indexOfChild(binding.textSemanticRoleDesc)
            // 연동 규칙 컨테이너가 이미 그 자리에 들어갔으므로 그 **뒤**에 선다
            // (둘 다 descIndex + 1에 넣으면 차례가 뒤집힌다).
            val ruleIndex = linkageRuleContainer?.let { parent.indexOfChild(it) } ?: -1
            parent.addView(container, if (ruleIndex >= 0) ruleIndex + 1 else descIndex + 1)
        }

        deathWhileAliveContainer = container
        deathWhileAliveSwitch = switch
    }

    private fun setupRandomSection(binding: DialogFieldEditBinding) {
        // 소수점 자릿수 스피너
        val decimalOptions = arrayOf("0", "1", "2")
        binding.spinnerDecimalPlaces.adapter = android.widget.ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, decimalOptions
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        binding.switchRandomEnabled.setOnCheckedChangeListener { _, isChecked ->
            updateRandomNumberOptionsVisibility(binding)
        }
    }

    private fun updateRandomNumberOptionsVisibility(binding: DialogFieldEditBinding) {
        val typePos = binding.spinnerFieldType.selectedItemPosition
        val selectedType = FieldType.entries.getOrNull(typePos)
        val showNumberOptions = binding.switchRandomEnabled.isChecked && selectedType == FieldType.NUMBER
        binding.randomNumberOptions.visibility = if (showNumberOptions) View.VISIBLE else View.GONE
    }

    private fun collectRandomConfig(binding: DialogFieldEditBinding, type: FieldType): com.novelcharacter.app.data.model.RandomConfig {
        if (!binding.switchRandomEnabled.isChecked) return com.novelcharacter.app.data.model.RandomConfig()
        return when (type) {
            FieldType.NUMBER -> {
                val min = binding.editRandomMin.text.toString().toDoubleOrNull()
                val max = binding.editRandomMax.text.toString().toDoubleOrNull()
                val dp = binding.spinnerDecimalPlaces.selectedItemPosition
                com.novelcharacter.app.data.model.RandomConfig(
                    enabled = true,
                    min = min?.let { max?.let { mx -> minOf(it, mx) } ?: it } ?: min,
                    max = max?.let { min?.let { mn -> maxOf(it, mn) } ?: it } ?: max,
                    decimalPlaces = dp
                )
            }
            FieldType.SELECT, FieldType.GRADE -> com.novelcharacter.app.data.model.RandomConfig(enabled = true)
            else -> com.novelcharacter.app.data.model.RandomConfig()
        }
    }

    /** 이 다이얼로그가 편집 중인 필드가 붙는 대상 (character / event / novel) */
    private fun currentEntityType(): String =
        existingField?.entityType
            ?: arguments?.getString(ARG_ENTITY_TYPE)
            ?: FieldDefinition.ENTITY_CHARACTER

    /**
     * '필수 입력'의 강도 (B-90).
     *
     * 강도는 필수가 켜져 있을 때만 뜻이 있으므로 꺼져 있으면 감춘다 — '고를 수 있는데 아무
     * 일도 일어나지 않는 자리'를 만들지 않는다(R-24). 이 다이얼로그가 **종류를 가리지 않는
     * 것이 요점이다**: 표식은 캐릭터·사건·작품에서 모두 같은 뜻이라 감출 이유가 없다.
     */
    private fun setupRequiredSection(binding: DialogFieldEditBinding) {
        binding.switchRequired.setOnCheckedChangeListener { _, _ ->
            updateRequiredEnforcementVisibility(binding)
        }
        updateRequiredEnforcementVisibility(binding)
    }

    private fun updateRequiredEnforcementVisibility(binding: DialogFieldEditBinding) {
        binding.switchRequiredBlocksSave.visibility =
            if (binding.switchRequired.isChecked) View.VISIBLE else View.GONE
    }

    /**
     * 목록 카드 표시 설정 (B-5 · B-67).
     * 이 설정을 읽는 카드는 **연표 사건 카드와 작품 목록 카드 둘**이라 그 두 종류에만 노출한다 —
     * 캐릭터 목록 카드가 같은 설정을 쓰게 되면 조건에 한 줄만 붙이면 된다(설정 자체는 필드
     * 종류를 가리지 않는다). **잣대는 *요약을 그리는 목록이 있는가*이지 종류의 목록이 아니다.**
     */
    private fun setupCardDisplaySection(binding: DialogFieldEditBinding, type: FieldType = currentFieldType()) {
        // **요약을 실제로 그리는 목록이 있는 종류만 연다** — 사건 카드(B-5)와 작품 카드(B-67)다.
        // 캐릭터에도 열면 켜도 아무 데도 나오지 않는 스위치가 되어 겉핥기가 된다(원칙 02).
        // 캐릭터 목록이 같은 요약을 쓰게 되는 날 이 조건에 한 줄이 붙는다.
        val characterColor = currentEntityType() == FieldDefinition.ENTITY_CHARACTER && type == FieldType.COLOR
        val hasCardSummary = currentEntityType() == FieldDefinition.ENTITY_EVENT ||
            currentEntityType() == FieldDefinition.ENTITY_NOVEL || characterColor
        binding.cardDisplayLayout.visibility = if (hasCardSummary) View.VISIBLE else View.GONE
        // 상한은 상수가 단일 소스다 — 문구에 숫자를 박아 두면 상한을 옮길 때 안내가 거짓이 된다.
        binding.textCardDisplayDesc.text = getString(
            if (characterColor) R.string.color_card_display_desc else R.string.label_card_display_desc,
            com.novelcharacter.app.data.model.CardDisplayConfig.MAX_ON_CARD
        )
    }

    /**
     * `?` 앱 도움말 배선 (P3 파일럿 — U-8 첫 적용).
     * 본문 원문의 단일 소스는 docs/text_style_guide_2026-07.md 9-2 승인분이고,
     * 주제 키는 [com.novelcharacter.app.ui.common.HelpDialog.Topic] enum이라 리소스 누락이
     * 컴파일에서 잡힌다. `ⓘ`(사용자가 쓴 필드 설명)와 아이콘·진입이 다르다.
     */
    private fun setupHelpButtons(binding: DialogFieldEditBinding) {
        val ctx = requireContext()
        val help = com.novelcharacter.app.ui.common.HelpDialog
        binding.fieldKeyLayout.setEndIconOnClickListener {
            help.showHelp(ctx, com.novelcharacter.app.ui.common.HelpDialog.Topic.FIELD_KEY)
        }
        binding.initialValuesLayout.setEndIconOnClickListener {
            help.showHelp(ctx, com.novelcharacter.app.ui.common.HelpDialog.Topic.INITIAL_VALUES)
        }
        mapOf(
            binding.labelDisplayFormat to com.novelcharacter.app.ui.common.HelpDialog.Topic.DISPLAY_FORMAT,
            binding.labelNarrativeMode to com.novelcharacter.app.ui.common.HelpDialog.Topic.NARRATIVE_MODE,
            binding.labelGradeMapping to com.novelcharacter.app.ui.common.HelpDialog.Topic.GRADE_VALUES,
            binding.labelSemanticRole to com.novelcharacter.app.ui.common.HelpDialog.Topic.SEMANTIC_ROLE,
            binding.labelStructuredInput to com.novelcharacter.app.ui.common.HelpDialog.Topic.STRUCTURED_INPUT,
            binding.captionPercentile to com.novelcharacter.app.ui.common.HelpDialog.Topic.PERCENTILE,
            binding.captionRandom to com.novelcharacter.app.ui.common.HelpDialog.Topic.RANDOM_GENERATION,
            binding.captionStats to com.novelcharacter.app.ui.common.HelpDialog.Topic.STATS_ANALYSIS,
            binding.labelStatsGroupBy to com.novelcharacter.app.ui.common.HelpDialog.Topic.STATS_GROUPING,
            binding.labelInputMode to com.novelcharacter.app.ui.common.HelpDialog.Topic.INPUT_MODE
        ).forEach { (view, topic) ->
            view.setOnClickListener { help.showHelp(ctx, topic) }
        }
    }

    /**
     * 수식 입력란 아래 안내 — 쓸 수 있는 함수는 [FormulaLexer.FUNCTIONS]가 단일 소스다.
     * 문구에 이름을 박아 두면 함수를 늘릴 때 안내가 거짓이 된다(실제로 `avg`가 빠져 있었다).
     */
    private fun setupFormulaHelp(binding: DialogFieldEditBinding) {
        val signatures = FormulaLexer.FUNCTIONS.entries.joinToString(", ") { (name, arity) ->
            val args = ('a' until 'a' + arity).joinToString(",")
            "$name($args)"
        }
        binding.textFormulaHelp.text = getString(R.string.text_formula_help, signatures)
    }

    /**
     * 필드 설명(A-2) + AI 추천 토글(A-1) 섹션.
     *
     * 토글은 **AI 추천 경로가 실제로 있는 종류에만** 보인다(R-24 — 아무 일도 하지 않는
     * 스위치를 두지 않는다). 설명은 AI와 무관하게 인앱에서 값을 가지므로 모든 종류에 노출한다.
     *
     * **2026.08.11(B-43)에 사건이 들어왔다** — 종전에는 캐릭터뿐이었고 이 자리가
     * *"사건은 B-43"*이라 적어 두고 있었다. 남은 것은 작품(확-3 잔여)이다.
     * 판정을 [AI_CAPABLE_ENTITY_TYPES] 한 곳에 모아 둔 이유는 다음 종류가 열릴 때
     * **경로는 생겼는데 토글이 안 보이는** 반쪽 상태를 한 줄로 끝내기 위해서다.
     */
    private fun setupAiAndDescriptionSection(binding: DialogFieldEditBinding) {
        binding.fieldDescriptionLayout.counterMaxLength =
            com.novelcharacter.app.data.model.FieldDescription.MAX_CHARS
        binding.editFieldDescription.filters = arrayOf(
            android.text.InputFilter.LengthFilter(com.novelcharacter.app.data.model.FieldDescription.MAX_CHARS)
        )
        val hasAiPath = currentEntityType() in AI_CAPABLE_ENTITY_TYPES
        binding.aiSectionLayout.visibility = if (hasAiPath) View.VISIBLE else View.GONE
    }

    private fun setupStatsSection(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density

        // 통계 토글
        binding.switchStatsEnabled.setOnCheckedChangeListener { _, isChecked ->
            val visibility = if (isChecked) View.VISIBLE else View.GONE
            binding.analysisListContainer.visibility = visibility
            binding.btnAddAnalysis.visibility = visibility
        }

        // 분석 추가 버튼
        binding.btnAddAnalysis.setOnClickListener {
            addAnalysisRow(binding.analysisListContainer, density)
        }

        // 값 데이터 라이브러리 섹션 — 표시 라벨·별칭·카테고리 편집은 라이브러리로 이관됨
        setupFieldLibrarySection(binding)

        // 구간 모드 스피너
        val binModes = listOf(getString(R.string.label_binning_auto), getString(R.string.label_binning_custom))
        binding.spinnerBinningMode.adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, binModes).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerBinningMode.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val isCustom = position == 1
                binding.customBinContainer.visibility = if (isCustom) View.VISIBLE else View.GONE
                binding.btnAddBinRange.visibility = if (isCustom) View.VISIBLE else View.GONE
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 구간 추가 버튼
        binding.btnAddBinRange.setOnClickListener {
            addBinRangeRow(binding.customBinContainer, density)
        }

        // 등급 추가 버튼 (B-69) + 새 필드의 기본 표 — 기존 필드는 populateFields가 config로 대체한다
        binding.btnAddGrade.setOnClickListener {
            addGradeRow(
                binding.gradeRowsContainer, density,
                onRowsChanged = { onGradeTableChanged(binding) }
            )
        }
        com.novelcharacter.app.util.GradeTable.DEFAULT_ROWS.forEach { (label, value) ->
            addGradeRow(
                binding.gradeRowsContainer, density, label, value,
                onRowsChanged = { onGradeTableChanged(binding) }
            )
        }

        // 기본 분석 1개 추가
        addAnalysisRow(binding.analysisListContainer, density)

        // statsGroupBy 스피너
        val groupByLabels = listOf(
            getString(R.string.label_group_by_value),
            getString(R.string.label_group_by_category),
            getString(R.string.label_group_by_both)
        )
        binding.spinnerStatsGroupBy.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, groupByLabels
        ).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
    }

    private fun setupStructuredInputSection(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density

        binding.switchStructuredInput.setOnCheckedChangeListener { _, isChecked ->
            val visibility = if (isChecked) View.VISIBLE else View.GONE
            binding.structuredSeparatorLayout.visibility = visibility
            binding.structuredPartsContainer.visibility = visibility
            binding.btnAddStructuredPart.visibility = visibility
            refreshPartSlotRows(binding)
            // 구조화 입력을 켜면 파트별 측정치가 되어 카탈로그 값이 아니다 — 섹션이 내려간다.
            updateFieldLibraryVisibility(binding)
        }

        binding.btnAddStructuredPart.setOnClickListener {
            addStructuredPartRow(binding.structuredPartsContainer, density,
                onPartsChanged = { refreshPartSlotRows(binding) })
            refreshPartSlotRows(binding)
        }
    }

    private fun addAnalysisRow(
        container: LinearLayout,
        density: Float,
        fieldType: FieldType? = currentFieldType(),
        /** 되살릴 분석 방법 — 위치가 아니라 **값**으로 고른다. */
        initial: FieldStatsConfig.StatsType? = null
    ) {
        val ctx = requireContext()
        // **두 줄이다** — 분석 방법 | 지우기 / 차트 | 개수. 종전에는 네 부품이 한 줄에 서서 두 스피너가
        // 각자 폭의 절반도 못 받았고, 노트20(글꼴 1.1배)에서 '값 분포 (비율)'·'원형 차트'가
        // **`값..`·`원..`**으로 잘려 무엇을 고른 것인지 읽을 수 없었다(실기기 2026.12.04).
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = (8 * density).toInt()
            }
        }
        fun line() = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val firstLine = line()
        val secondLine = line()

        val allowedTypes = FieldStatsConfig.StatsType.forFieldType(fieldType)
        val spinnerType = Spinner(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, (40 * density).toInt(), 1f)
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, allowedTypes.map { it.label }).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }

        val spinnerChart = Spinner(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, (40 * density).toInt(), 1f)
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, FieldStatsConfig.ChartType.labels()).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
        }

        val editLimit = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (40 * density).toInt())
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("10")
            textSize = 12f
            hint = "N"
        }

        val btnRemove = ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((48 * density).toInt(), (48 * density).toInt())
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(android.R.color.transparent)
            contentDescription = ctx.getString(R.string.delete)
            setOnClickListener {
                container.removeView(row)
                analysisRows.removeAll { it.container == row }
            }
        }

        firstLine.addView(spinnerType)
        firstLine.addView(btnRemove)
        secondLine.addView(spinnerChart)
        secondLine.addView(editLimit)
        // 개수 칸(48dp)은 지우기 단추(48dp)와 같은 세로줄에 선다.
        row.addView(firstLine)
        row.addView(secondLine)
        container.addView(row)
        analysisRows.add(AnalysisRow(row, spinnerType, spinnerChart, editLimit, allowedTypes))
        // 되살릴 값이 있으면 **그 목록 안에서** 자리를 찾는다(위치가 아니라 값이 단일 소스).
        if (initial != null) {
            val idx = allowedTypes.indexOf(initial)
            if (idx >= 0) spinnerType.setSelection(idx)
        }
    }

    /**
     * 값 데이터 라이브러리 섹션 (검토 A11):
     * - 편집 모드: 라이브러리 값 수 요약 + [열기] (표시 라벨·별칭·카테고리는 라이브러리가 단일 소스)
     * - 생성 모드: 값 사전 등록 입력 (콤마 구분) — 저장 시 라이브러리에 등재되어
     *   restricted 모드도 다이얼로그 한 번으로 완결된다 (원칙 04)
     * - 입력 모드 스피너: 제안(기본)/자유/제한 — config "valueLibrary"에 저장
     */
    private fun setupFieldLibrarySection(binding: DialogFieldEditBinding) {
        val modeLabels = listOf(
            getString(R.string.field_library_input_mode_suggest),
            getString(R.string.field_library_input_mode_free),
            getString(R.string.field_library_input_mode_restricted)
        )
        binding.spinnerInputMode.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_item, modeLabels
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }

        val existing = existingField
        // id == 0L: 프리셋/템플릿 편집기 경로 — DB에 없는 필드라 라이브러리 드릴다운 대상이 아니다
        if (existing != null && existing.id != 0L) {
            binding.btnOpenFieldLibrary.visibility =
                if (com.novelcharacter.app.util.FieldValueTokenizer.supportsLibrary(existing)) View.VISIBLE else View.GONE
            binding.initialValuesLayout.visibility = View.GONE
            binding.btnOpenFieldLibrary.setOnClickListener {
                val nav = runCatching {
                    androidx.navigation.fragment.NavHostFragment.findNavController(requireParentFragment())
                }.getOrNull()
                dismissAllowingStateLoss()
                nav?.navigate(
                    R.id.fieldValueListFragment,
                    bundleOf("fieldDefinitionId" to existing.id)
                )
            }
            lifecycleScope.launch {
                val count = runCatching {
                    (requireActivity().application as com.novelcharacter.app.NovelCharacterApp)
                        .database.fieldValueEntryDao().getByField(existing.id).size
                }.getOrDefault(0)
                fieldLibraryEntryCount = count
                if (isAdded) {
                    binding.fieldLibrarySummary.text =
                        getString(R.string.field_library_summary_edit, count)
                }
            }
        } else if (existing != null) {
            // 프리셋/템플릿 필드(id=0) — 라이브러리는 실제 DB 필드에만 존재하므로 섹션 최소화
            binding.fieldLibrarySummary.text = getString(R.string.field_library_summary_preset)
            binding.initialValuesLayout.visibility = View.GONE
            binding.btnOpenFieldLibrary.visibility = View.GONE
        } else {
            binding.fieldLibrarySummary.text = getString(R.string.field_library_summary_create)
            binding.initialValuesLayout.visibility = View.VISIBLE
            binding.btnOpenFieldLibrary.visibility = View.GONE
        }

        val mode = com.novelcharacter.app.data.model.FieldValueLibraryConfig
            .fromConfig(existing?.config ?: "{}").inputMode
        binding.spinnerInputMode.setSelection(
            com.novelcharacter.app.data.model.FieldValueLibraryConfig.MODES.indexOf(mode).coerceAtLeast(0)
        )
        updateFieldLibraryVisibility(binding)
    }

    /**
     * 값 데이터 라이브러리 섹션이 **성립하는가** — 소비처가 없으면 섹션째 내린다 (R-24).
     *
     * 종전에는 섹션 안쪽(요약·[열기] 단추)만 종류를 봤고 **섹션 자체는 언제나 서 있었다.**
     * 그래서 계산·숫자·체형 필드를 만들 때도 '값 사전 등록' 칸과 '입력 모드'가 그대로
     * 보였고, 거기에 적어 넣은 값은 저장 때 **말없이 버려졌으며**(라이브러리에 등재할
     * 자리가 없다) '제한'은 아무도 읽지 않는 설정으로 config에 남았다 — 타입을 되돌리면
     * 그 잠자던 '제한'이 되살아난다.
     *
     * 판정은 [com.novelcharacter.app.util.FieldValueTokenizer.supportsLibrary]가 낸다 —
     * 여기서 타입 집합을 손수 적으면 새 타입이 **누락으로** 빠진다(R-52).
     */
    private fun updateFieldLibraryVisibility(binding: DialogFieldEditBinding) {
        binding.fieldLibrarySection.visibility =
            if (fieldLibrarySupported(binding)) View.VISIBLE else View.GONE
    }

    /** 지금 창이 든 상태(스피너의 종류 + 구조화 입력 스위치)로 내리는 판정 — 저장 쪽도 이것을 쓴다. */
    private fun fieldLibrarySupported(binding: DialogFieldEditBinding): Boolean =
        com.novelcharacter.app.util.FieldValueTokenizer.supportsLibrary(
            currentFieldType(), binding.switchStructuredInput.isChecked
        )

    private fun addBinRangeRow(container: LinearLayout, density: Float) {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * density).toInt() }
        }

        val editRange = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            hint = getString(R.string.hint_bin_range)
            textSize = 13f
        }

        val btnRemove = ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(android.R.color.transparent)
            setOnClickListener {
                container.removeView(row)
                binRangeRows.removeAll { it.container == row }
            }
        }

        row.addView(editRange)
        row.addView(btnRemove)
        container.addView(row)
        binRangeRows.add(BinRangeRow(row, editRange))
    }

    /**
     * 등급 행 추가 (B-69) — 구간 행(addBinRangeRow)과 같은 방식의 동적 행.
     * @param lockedLabel 체계 참조 중(U-1)에는 라벨이 체계의 것이라 편집·삭제를 잠근다(R-24).
     * @param systemDefault 체계가 정한 이 등급의 기본 숫자. null이면 독자 표라 '재정의'라는
     *   말 자체가 성립하지 않는다(B-71 ②).
     */
    private fun addGradeRow(
        container: LinearLayout, density: Float, label: String = "", value: String = "",
        lockedLabel: Boolean = false, onRowsChanged: (() -> Unit)? = null,
        systemDefault: Double? = null
    ) {
        val ctx = requireContext()
        // 등급 행이 곧 대결 등급 산정의 컷이 나눌 대상이라, 행이 바뀌면 편집기가 따라와야 한다
        // (B-138 곁다리). 종전에는 추가·삭제·이름 편집 어느 것도 갱신을 부르지 않아 **슬라이더도
        // 0% 고지도 저장하고 다시 열기 전까지 옛 표를 그렸다** — 사용자는 등급을 더해 놓고
        // 컷이 그대로인 화면을 본다.
        //
        // **글자마다가 아니라 포커스를 뗄 때다.** 타이핑 중간의 이름으로 재조정하면 아직 다 적지도
        // 않은 라벨에 구간이 붙었다 떨어지고, 재조정은 라벨 이름으로 짝을 찾으므로 그 사이
        // 사용자가 세워 둔 %가 흔들린다. 숫자 칸도 같이 보는 것은 **숫자가 서열이라**
        // 값을 고치면 라벨 차례 자체가 뒤바뀌기 때문이다.
        val notifyOnFocusLost = View.OnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) onRowsChanged?.invoke()
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * density).toInt() }
        }

        val editLabel = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
            hint = getString(R.string.hint_grade_label)
            textSize = 13f
            if (label.isNotEmpty()) setText(label)
            isEnabled = !lockedLabel
            onFocusChangeListener = notifyOnFocusLost
        }

        val editValue = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            hint = getString(R.string.hint_grade_value)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or
                android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or
                android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            textSize = 13f
            if (value.isNotEmpty()) setText(value)
            onFocusChangeListener = notifyOnFocusLost
        }

        val btnRemove = ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(android.R.color.transparent)
            visibility = if (lockedLabel) View.GONE else View.VISIBLE
            setOnClickListener {
                container.removeView(row)
                gradeRows.removeAll { it.container == row }
                onRowsChanged?.invoke()
            }
        }

        // '재정의' 표식 (B-71 ②) — 종전에는 등급 행이 **실효 숫자만** 보여, 그것이 체계의
        // 기본인지 이 필드에서 고친 값인지 구분할 길이 없었다. 캡션은 "고치면 참조 필드
        // 전체에 반영됩니다"라고 말하는데 재정의한 숫자는 설계상 따라가지 않으므로,
        // 재정의한 사실을 잊은 사용자에게 그 약속은 **신호 없이** 어긋난다.
        val badge = if (systemDefault == null) null else TextView(ctx).apply {
            text = getString(R.string.grade_override_badge)
            textSize = 11f
            setTextColor(ctx.getColor(R.color.primary))
            setPadding((4 * density).toInt(), (10 * density).toInt(), 0, 0)
            visibility = View.GONE
        }
        if (badge != null) {
            // 값을 고치는 즉시 표식이 붙고 떨어진다 — 저장 뒤에야 알면 신호가 아니다.
            editValue.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {
                    badge.visibility =
                        if (isGradeOverridden(s?.toString(), systemDefault)) View.VISIBLE else View.GONE
                    onGradeOverridesChanged?.invoke()
                }
                override fun afterTextChanged(s: android.text.Editable?) {}
            })
            badge.visibility =
                if (isGradeOverridden(value, systemDefault)) View.VISIBLE else View.GONE
        }

        row.addView(editLabel)
        row.addView(editValue)
        if (badge != null) row.addView(badge)
        row.addView(btnRemove)
        container.addView(row)
        gradeRows.add(GradeRow(row, editLabel, editValue, badge))
    }

    /**
     * 재정의 수가 바뀌었음을 알리는 통로 (B-71 ②) — 행이 붙는 시점에는 요약 줄의 뷰를
     * 아직 모르므로 콜백으로 잇는다. 체계를 고르는 자리에서 채워 넣는다.
     */
    private var onGradeOverridesChanged: (() -> Unit)? = null

    /**
     * 등급 행이 바뀌면 함께 도는 것들 — 대결 등급 컷 재조정(B-113)과 **수치 겹침 안내**.
     *
     * 행 추가·삭제·포커스 이탈이 전부 이 한 통로로 들어온다. 종전에는 `onRowsChanged`가
     * 컷 재조정만 불렀는데, 겹침 안내를 그 옆에 손으로 하나 더 붙이면 **네 자리 중 하나를
     * 빠뜨리는 것이 다음 판의 기본값**이 된다.
     */
    private fun onGradeTableChanged(binding: DialogFieldEditBinding) {
        refreshDuelGradeEditor(binding)
        renderGradeValueCollisionNotice(binding)
    }

    /**
     * 수치가 겹치는 등급이 있으면 한 줄로 말한다 — 없으면 줄을 숨긴다(정상에 잔소리 금지).
     *
     * **저장을 막지 않는다.** 이미 겹친 표를 가진 사용자가 다른 칸도 못 고치게 되고,
     * 겹침 자체는 사용자가 일부러 만들 수도 있는 값이다(판정과 처분의 갈림 —
     * [com.novelcharacter.app.util.GradeTable.duplicateValues]의 KDoc).
     *
     * 읽을 수 없는 숫자는 세지 않는다 — 그쪽은 [com.novelcharacter.app.util.GradeTable.Problem
     * .BadNumber]가 저장에서 막는 자리라 여기서 또 말할 것이 없다.
     */
    private fun renderGradeValueCollisionNotice(binding: DialogFieldEditBinding) {
        // 행을 세는 규칙은 순수 계층이 든다 — 등급 체계 편집 화면과 **같은 함수**다.
        val text = com.novelcharacter.app.ui.common.gradeValueCollisionMessage(
            requireContext(),
            com.novelcharacter.app.util.GradeTable.duplicateValuesOf(
                gradeRows.map { it.editLabel.text.toString() to it.editValue.text.toString() }
            )
        )
        binding.textGradeValueCollisionNotice.text = text.orEmpty()
        binding.textGradeValueCollisionNotice.visibility =
            if (text == null) View.GONE else View.VISIBLE
    }

    /** 지금 화면에 선 등급 행 중 체계 기본과 다른 숫자를 든 것의 수. */
    private fun countGradeOverrides(): Int =
        gradeRows.count { it.overrideBadge?.visibility == View.VISIBLE }

    /**
     * 지금 적힌 숫자가 체계의 기본과 다른가 (B-71 ②).
     *
     * **문자열이 아니라 값으로 견준다** — `10`과 `10.0`은 같은 숫자이고, 그 둘을 다르다고
     * 하면 사용자가 손대지도 않은 행에 '재정의'가 붙는다(표식이 거짓말을 하면 아무도 안 믿는다).
     * 읽을 수 없는 입력은 재정의로 보지 않는다 — 저장 자체가 막히는 자리라 여기서 또 말할 것이 없다.
     *
     * [systemDefault]가 null이면 **독자 표**라 견줄 기준이 없다 — 재정의라는 말 자체가
     * 성립하지 않으므로 false다(호출부가 널 검사를 되풀이하지 않게 여기서 받는다).
     */
    private fun isGradeOverridden(text: String?, systemDefault: Double?): Boolean {
        if (systemDefault == null) return false
        val current = text?.trim()?.toDoubleOrNull() ?: return false
        return current != systemDefault
    }

    /**
     * [onPartsChanged]는 칸의 이름·종류·존재가 바뀔 때마다 불린다 — 파트 연결 행이 그 목록을
     * 따라 다시 그려져야 하기 때문이다(방금 만든 칸을 연결할 수 없으면 기능이 반쪽이 된다).
     */
    private fun addStructuredPartRow(container: LinearLayout, density: Float,
                                      label: String = "", suffix: String = "", inputType: String = "text",
                                      onPartsChanged: (() -> Unit)? = null) {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * density).toInt() }
        }

        val editLabel = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
            hint = getString(R.string.hint_part_label)
            textSize = 13f
            if (label.isNotEmpty()) setText(label)
            onPartsChanged?.let { notify -> doOnTextChanged { _, _, _, _ -> notify() } }
        }

        val editSuffix = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            hint = getString(R.string.hint_part_suffix)
            textSize = 13f
            if (suffix.isNotEmpty()) setText(suffix)
        }

        val inputTypes = listOf(getString(R.string.label_input_text), getString(R.string.label_input_number))
        val spinnerInputType = Spinner(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, (36 * density).toInt(), 1f)
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, inputTypes).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            if (inputType == "number") setSelection(1)
            onPartsChanged?.let { notify ->
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = notify()
                    override fun onNothingSelected(parent: AdapterView<*>?) {}
                }
            }
        }

        val btnRemove = ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(android.R.color.transparent)
            setOnClickListener {
                container.removeView(row)
                structuredPartRows.removeAll { it.container == row }
                onPartsChanged?.invoke()
            }
        }

        row.addView(editLabel)
        row.addView(editSuffix)
        row.addView(spinnerInputType)
        row.addView(btnRemove)
        container.addView(row)
        structuredPartRows.add(StructuredPartRow(row, editLabel, editSuffix, spinnerInputType))
    }

    // ── 파트 연결 (설계 5-4-5) ──────────────────────────────────────────────

    /** 드롭다운 라벨 — 부위 이름은 실루엣·폴백과 같은 리소스이고, 단위만 여기서 덧붙인다. */
    private fun partSlotChoiceLabel(slot: BodySlot): String = when (slot) {
        BodySlot.NONE -> getString(R.string.body_part_slot_none)
        BodySlot.SHOULDER -> getString(
            R.string.body_part_slot_width, getString(R.string.silhouette_slot_shoulder)
        )
        else -> getString(
            R.string.body_part_slot_circumference,
            when (slot) {
                BodySlot.BUST -> getString(R.string.silhouette_slot_bust)
                BodySlot.UNDERBUST -> getString(R.string.silhouette_slot_underbust)
                BodySlot.WAIST -> getString(R.string.silhouette_slot_waist)
                else -> getString(R.string.silhouette_slot_hip)
            }
        )
    }

    /**
     * 구조화 입력의 칸 목록을 따라 연결 행을 다시 그린다.
     *
     * 칸은 같은 다이얼로그 아래쪽에서 지금도 편집되는 중이므로(추가·삭제·이름 변경),
     * 행 목록은 그때마다 따라와야 한다 — 안 그러면 방금 만든 칸이 여기 없어 연결할 길이 없다.
     * 다시 그리는 동안 **사용자가 이미 고른 선택은 인덱스로 보존한다.**
     */
    private fun refreshPartSlotRows(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density
        val ctx = requireContext()
        val container = binding.partSlotContainer

        val structuredOn = binding.switchStructuredInput.isChecked
        val labels = if (structuredOn) structuredPartRows.map { it.editLabel.text.toString().trim() } else emptyList()
        val numeric = if (structuredOn) structuredPartRows.map { it.spinnerInputType.selectedItemPosition == 1 } else emptyList()

        // 이전 선택 보존 — 행을 다시 만들기 전에 읽어 둔다.
        val previous = partSlotRows.map { partSlotChoices.getOrElse(it.selectedItemPosition) { BodySlot.NONE } }
        val previousInferred = inferredPartSlots

        inferredPartSlots = com.novelcharacter.app.util.BodyMeasurements.inferSlotsForParts(labels, numeric)
        container.removeAllViews()
        partSlotRows.clear()

        if (labels.isEmpty()) {
            // 칸이 없으면 연결할 대상도 없다. 무엇을 먼저 해야 하는지 말하고 끝낸다(원칙 04).
            binding.partSlotNotice.text = getString(R.string.body_part_slot_empty)
            binding.partSlotNotice.visibility = View.VISIBLE
            return
        }

        // 화면에 있던 선택이 추론과 다르면 사용자가 고른 것이다 — 칸을 고쳤다고 그것을 지우지 않는다.
        val userChose = previous.isNotEmpty() && previous != previousInferred
        val choiceLabels = partSlotChoices.map { partSlotChoiceLabel(it) }
        for (index in labels.indices) {
            // 우선순위: 사용자가 고른 것 → 저장돼 있던 명시 연결 → 추론(새로 생긴 칸이 여기로 온다).
            val selected = (if (userChose) previous.getOrNull(index) else null)
                ?: loadedPartSlots.getOrNull(index)
                ?: inferredPartSlots.getOrNull(index)
                ?: BodySlot.NONE

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (4 * density).toInt() }
            }
            row.addView(TextView(ctx).apply {
                text = labels[index].ifEmpty { getString(R.string.body_part_slot_unnamed, index + 1) }
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val spinner = Spinner(ctx).apply {
                // 48dp — 설계 5-4-6의 최소 터치 영역.
                layoutParams = LinearLayout.LayoutParams(0, (48 * density).toInt(), 1.4f)
                adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, choiceLabels).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                setSelection(partSlotChoices.indexOf(selected).coerceAtLeast(0))
            }
            row.addView(spinner)
            container.addView(row)
            partSlotRows.add(spinner)
        }

        // 지금 보이는 것이 자동 판단인지 사용자가 정한 것인지 밝힌다 — 둘은 칸 이름을 고쳤을 때
        // 따라오느냐 마느냐가 갈리므로, 한쪽 문구로 뭉뚱그리면 화면이 거짓을 말하게 된다.
        val chosen = userChose || loadedPartSlots.isNotEmpty()
        binding.partSlotNotice.text = getString(
            if (chosen) R.string.body_part_slot_chosen_notice else R.string.body_part_slot_auto_notice
        )
        binding.partSlotNotice.visibility = View.VISIBLE
    }

    private fun setupBodyAnalysisSection(binding: DialogFieldEditBinding) {
        val density = resources.displayMetrics.density
        val ctx = requireContext()

        // 컵 매핑 추가 버튼
        binding.btnAddCupMapping.setOnClickListener {
            addCupMappingRow(binding.cupMappingContainer, density)
        }

        // 기본값 복원 버튼
        binding.btnRestoreCupDefaults.setOnClickListener {
            binding.cupMappingContainer.removeAllViews()
            cupMappingRows.clear()
            for (entry in BodyAnalysisConfig.DEFAULT_CUP_MAPPING) {
                addCupMappingRow(binding.cupMappingContainer, density, entry.maxDiff, entry.label)
            }
            // 체형 분류도 기본값 복원
            binding.spinnerBodyTypePreset.setSelection(0)
            currentBodyTypeRules = BodyAnalysisConfig.DEFAULT_BODY_TYPE_RULES
            // 인사이트 토글도 기본값 복원
            for ((key, switch) in insightToggleSwitches) {
                switch.isChecked = BodyAnalysisConfig.DEFAULT_ENABLED_INSIGHTS[key] ?: true
            }
            // 기본 체형 이름도 함께 되돌린다 — 이 버튼이 되돌리지 않는 칸이 한 자리라도
            // 남으면 '기본값 복원'이 무엇을 되돌리는지 사용자가 알 수 없다.
            binding.editDefaultBodyType.setText(BodyAnalysisConfig.DEFAULT.defaultBodyType)
        }

        // 기본 체형 이름 — 새 필드는 기본값을 미리 채운다(빈 칸을 보고 "안 쓰는 설정"으로
        // 읽지 않게. 기존 필드는 populateFields가 저장된 값으로 덮는다).
        binding.editDefaultBodyType.setText(BodyAnalysisConfig.DEFAULT.defaultBodyType)

        // 체형 분류 프리셋 스피너
        val presetLabels = listOf(
            getString(R.string.body_preset_subculture),
            getString(R.string.body_preset_detailed),
            getString(R.string.body_preset_custom)
        )
        binding.spinnerBodyTypePreset.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, presetLabels).also {
            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        binding.spinnerBodyTypePreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                when (position) {
                    0 -> {
                        currentBodyTypeRules = BodyAnalysisConfig.DEFAULT_BODY_TYPE_RULES
                        binding.bodyTypeCustomJsonLayout.visibility = View.GONE
                    }
                    1 -> {
                        // 상세 분류: 더 세분화된 카테고리
                        currentBodyTypeRules = listOf(
                            BodyAnalysisConfig.BodyTypeRule("글래머", mapOf(
                                "bustWaistDiff" to BodyAnalysisConfig.RangeCondition(min = 20.0),
                                "whr" to BodyAnalysisConfig.RangeCondition(max = 0.70),
                                "bust" to BodyAnalysisConfig.RangeCondition(min = 90.0)
                            ), priority = 1),
                            BodyAnalysisConfig.BodyTypeRule("세미글래머", mapOf(
                                "bustWaistDiff" to BodyAnalysisConfig.RangeCondition(min = 15.0, max = 20.0),
                                "whr" to BodyAnalysisConfig.RangeCondition(max = 0.75),
                                "bust" to BodyAnalysisConfig.RangeCondition(min = 85.0)
                            ), priority = 2),
                            BodyAnalysisConfig.BodyTypeRule("풍만형", mapOf(
                                "bust" to BodyAnalysisConfig.RangeCondition(min = 95.0),
                                "hip" to BodyAnalysisConfig.RangeCondition(min = 98.0)
                            ), priority = 3),
                            BodyAnalysisConfig.BodyTypeRule("날씬형", mapOf(
                                "bustWaistDiff" to BodyAnalysisConfig.RangeCondition(max = 10.0),
                                "bust" to BodyAnalysisConfig.RangeCondition(max = 80.0)
                            ), priority = 4),
                            BodyAnalysisConfig.BodyTypeRule("소녀체형", mapOf(
                                "height" to BodyAnalysisConfig.RangeCondition(max = 158.0),
                                "bust" to BodyAnalysisConfig.RangeCondition(max = 78.0),
                                "hip" to BodyAnalysisConfig.RangeCondition(max = 83.0)
                            ), priority = 5),
                            BodyAnalysisConfig.BodyTypeRule("볼륨형", mapOf(
                                "bustWaistDiff" to BodyAnalysisConfig.RangeCondition(min = 12.0, max = 18.0),
                                "hip" to BodyAnalysisConfig.RangeCondition(min = 90.0)
                            ), priority = 6),
                            BodyAnalysisConfig.BodyTypeRule("탄탄형", mapOf(
                                "whr" to BodyAnalysisConfig.RangeCondition(min = 0.70, max = 0.80),
                                "bustHipRatio" to BodyAnalysisConfig.RangeCondition(min = 0.93, max = 1.07)
                            ), priority = 7),
                            BodyAnalysisConfig.BodyTypeRule("마른형", mapOf(
                                "bustWaistDiff" to BodyAnalysisConfig.RangeCondition(max = 8.0),
                                "waistHipDiff" to BodyAnalysisConfig.RangeCondition(max = 6.0)
                            ), priority = 8)
                        )
                        binding.bodyTypeCustomJsonLayout.visibility = View.GONE
                    }
                    2 -> {
                        // 사용자 정의: JSON 편집기 표시
                        binding.bodyTypeCustomJsonLayout.visibility = View.VISIBLE
                        // 현재 규칙을 JSON으로 표시
                        val json = bodyTypeRulesToJson(currentBodyTypeRules)
                        binding.editBodyTypeCustomJson.setText(json)
                    }
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 인사이트 토글 생성
        // ── 흉곽 보정값 (V2) ──
        val ribOffsetEdit = EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = ctx.getString(R.string.body_rib_offset_hint)
            setText(BodyAnalysisConfig.DEFAULT_RIB_OFFSET.toString())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * density).toInt() }
        }
        val ribOffsetLabel = TextView(ctx).apply {
            text = ctx.getString(R.string.body_rib_offset_label)
            textSize = 12f
            alpha = 0.7f
        }
        binding.insightTogglesContainer.addView(ribOffsetLabel, 0)
        binding.insightTogglesContainer.addView(ribOffsetEdit, 1)
        // Store reference for later use
        ribOffsetEdit.tag = "ribOffsetEdit"

        // ── 목표 비율 (P8 — 종전 '골든비율') ──
        // 겹 셋: 전부 비우면 장르 기준 자동 → 이상 몸(치수)을 적으면 그 몸에서 계산 →
        // 비율 칸에 적은 키는 그 값으로 고정(가장 구체적인 것이 이긴다).
        // 힌트의 참고 숫자는 파생 함수에서 그때그때 계산한다 — 적어 두면 낡는다(B-92의 교훈).
        // 참고 숫자는 **이 필드의 생성 축**에서 나온다(B-93) — 축을 손본 세계관에서 기본 축의
        // 숫자를 힌트로 보이면, 힌트가 실제 자동값과 다른 것을 말하게 된다.
        val genreRef = com.novelcharacter.app.util.BodyGenerator.genreTargetIdeals(
            options = existingField?.let { BodyAnalysisConfig.fromConfig(it.config).generation }
                ?: BodyAnalysisConfig.DEFAULT_GENERATION
        )
        fun refOf(key: String) = String.format(java.util.Locale.US, "%.2f", genreRef[key] ?: 0.0)
        val baseHeight = com.novelcharacter.app.util.BodySilhouetteSpec.BASE.height.toInt()

        // 기본 기준 — **무엇과 견줄 것인가**(B-94 · 확정 8번 ㄱ1). 아래 두 칸(이상 몸·비율
        // 고정)보다 위에 있어야 한다: 그 둘은 *이 기준의 재료*이지 기준 자체가 아니다.
        val sourceLabel = TextView(ctx).apply {
            text = ctx.getString(R.string.body_target_ratio_source_title)
            textSize = 12f
            alpha = 0.7f
            setPadding(0, (12 * density).toInt(), 0, (2 * density).toInt())
        }
        binding.insightTogglesContainer.addView(sourceLabel, 2)
        val sourceSpinner = android.widget.Spinner(ctx).apply {
            tag = "targetRatioSource"
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (48 * density).toInt()
            )
            adapter = ArrayAdapter(
                ctx, android.R.layout.simple_spinner_item,
                com.novelcharacter.app.ui.common.BodyTargetRatioLabels.SOURCES
                    .map { ctx.getString(com.novelcharacter.app.ui.common.BodyTargetRatioLabels.labelOf(it)) }
            ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        }
        binding.insightTogglesContainer.addView(sourceSpinner, 3)
        // 목적문 (R-25) — 무엇이 어디서 어떻게. **'세계관'이라 적는 것이 사실이다**:
        // 필드 정의가 세계관 소속이라 같은 세계관의 다른 작품도 함께 바뀐다(15판 콜드 검토가
        // 같은 자리를 '작품'이라 잘못 적었다).
        binding.insightTogglesContainer.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.body_target_ratio_source_purpose)
            textSize = 11f
            alpha = 0.7f
            setPadding(0, 0, 0, (4 * density).toInt())
        }, 4)

        // 이상 몸(치수) — 창작자는 비율이 아니라 "165에 88-58-88"로 생각한다(2026.08.02 요청).
        val idealBodyLabel = TextView(ctx).apply {
            text = ctx.getString(R.string.body_ideal_body_title)
            textSize = 12f
            alpha = 0.7f
            setPadding(0, (12 * density).toInt(), 0, (4 * density).toInt())
        }
        binding.insightTogglesContainer.addView(idealBodyLabel, 5)
        val idealBodyRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (2 * density).toInt() }
        }
        val idealBodyFields = listOf(
            "idealBody_bust" to ctx.getString(R.string.body_ideal_body_bust),
            "idealBody_waist" to ctx.getString(R.string.body_ideal_body_waist),
            "idealBody_hip" to ctx.getString(R.string.body_ideal_body_hip),
            "idealBody_height" to ctx.getString(R.string.body_ideal_body_height, baseHeight)
        )
        for ((tagName, hint) in idealBodyFields) {
            idealBodyRow.addView(EditText(ctx).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                this.hint = hint
                textSize = 13f
                tag = tagName
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        binding.insightTogglesContainer.addView(idealBodyRow, 6)

        // 비율 직접 고정 — 이상 몸보다 세밀한 경로(키별 병용 가능).
        val idealEntries = listOf(
            "whr" to ctx.getString(R.string.body_ideal_ratio_whr, refOf("whr")),
            "bustHipRatio" to ctx.getString(R.string.body_ideal_ratio_bust_hip, refOf("bustHipRatio")),
            "waistHeight" to ctx.getString(R.string.body_ideal_ratio_waist_height, refOf("waistHeight")),
            "bustHeight" to ctx.getString(R.string.body_ideal_ratio_bust_height, refOf("bustHeight"))
        )
        val goldenIdealEdits = mutableMapOf<String, EditText>()
        val idealLabel = TextView(ctx).apply {
            text = ctx.getString(R.string.body_ideal_ratio_title)
            textSize = 12f
            alpha = 0.7f
            setPadding(0, (12 * density).toInt(), 0, (4 * density).toInt())
        }
        binding.insightTogglesContainer.addView(idealLabel, 7)
        var insertIdx = 8
        for ((key, hint) in idealEntries) {
            val edit = EditText(ctx).apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                this.hint = hint
                tag = "goldenIdeal_$key"
                // 비워 두는 것이 기본이다 — 미리 채우면 '직접 정한 값'과 구분되지 않는다.
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (2 * density).toInt() }
            }
            binding.insightTogglesContainer.addView(edit, insertIdx++)
            goldenIdealEdits[key] = edit
        }

        // 인사이트 토글 생성 — 라벨은 **읽기 화면과 같은 리소스**를 쓴다(B-61 해소, 설계 6장).
        // 새 이름을 짓지 않는 것이 요지다: 두 화면이 같은 문자열을 가리키면 이름이 갈릴 수 없고,
        // 코드에서 한국어 리터럴이 사라져 텍스트 검사의 대상이 된다.
        val insightKeys = listOf(
            BodyAnalysisConfig.INSIGHT_BODY_TAGS to getString(R.string.body_tags_label),
            BodyAnalysisConfig.INSIGHT_BODY_TYPE to getString(R.string.body_type_label),
            BodyAnalysisConfig.INSIGHT_SILHOUETTE to getString(R.string.body_silhouette_label),
            BodyAnalysisConfig.INSIGHT_CUP_SIZE to getString(R.string.cup_size_label),
            BodyAnalysisConfig.INSIGHT_FRAME_SIZE to getString(R.string.body_frame_label),
            // 토글은 하나, 읽기 행은 둘 — 두 이름을 조합해 어느 쪽이 바뀌어도 함께 움직이게 한다.
            BodyAnalysisConfig.INSIGHT_PROPORTION to getString(
                R.string.body_proportion_label,
                getString(R.string.body_volume_label), getString(R.string.body_curves_label)
            ),
            BodyAnalysisConfig.INSIGHT_BWH_DIFF to getString(R.string.body_bwh_diff_label),
            BodyAnalysisConfig.INSIGHT_NORMALIZED_RATIO to getString(R.string.body_normalized_ratio_label),
            BodyAnalysisConfig.INSIGHT_BMI to getString(R.string.bmi_label),
            BodyAnalysisConfig.INSIGHT_WHR to getString(R.string.whr_label),
            BodyAnalysisConfig.INSIGHT_HEIGHT_RELATIVE to getString(R.string.body_height_relative_label),
            BodyAnalysisConfig.INSIGHT_GOLDEN_RATIO to getString(R.string.body_target_ratio_label),
            BodyAnalysisConfig.INSIGHT_RANKING to getString(R.string.body_ranking_label)
        )

        for ((key, label) in insightKeys) {
            val switch = androidx.appcompat.widget.SwitchCompat(ctx).apply {
                text = label
                isChecked = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (2 * density).toInt() }
            }
            binding.insightTogglesContainer.addView(switch)
            insightToggleSwitches[key] = switch
        }

        // 기본 컵 매핑 행 추가
        for (entry in BodyAnalysisConfig.DEFAULT_CUP_MAPPING) {
            addCupMappingRow(binding.cupMappingContainer, density, entry.maxDiff, entry.label)
        }
    }

    private fun addCupMappingRow(container: LinearLayout, density: Float,
                                  maxDiff: Double = 0.0, label: String = "") {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (4 * density).toInt() }
        }

        val editMaxDiff = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            hint = ctx.getString(R.string.body_cup_mapping_diff_hint)
            textSize = 13f
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (maxDiff > 0) setText(if (maxDiff >= 999) "" else maxDiff.toString())
        }

        val arrow = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            text = " → "
            textSize = 14f
        }

        val editLabel = EditText(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            hint = "라벨"
            textSize = 13f
            if (label.isNotEmpty()) setText(label)
        }

        val btnRemove = ImageButton(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((36 * density).toInt(), (36 * density).toInt())
            setImageResource(R.drawable.ic_delete)
            setBackgroundResource(android.R.color.transparent)
            setOnClickListener {
                container.removeView(row)
                cupMappingRows.removeAll { it.container == row }
            }
        }

        row.addView(editMaxDiff)
        row.addView(arrow)
        row.addView(editLabel)
        row.addView(btnRemove)
        container.addView(row)
        cupMappingRows.add(CupMappingRow(row, editMaxDiff, editLabel))
    }

    private fun bodyTypeRulesToJson(rules: List<BodyAnalysisConfig.BodyTypeRule>): String {
        val arr = org.json.JSONArray()
        for (rule in rules) {
            val ruleObj = org.json.JSONObject().apply {
                put("label", rule.label)
                put("priority", rule.priority)
                val condObj = org.json.JSONObject()
                for ((k, range) in rule.conditions) {
                    condObj.put(k, org.json.JSONObject().apply {
                        range.min?.let { put("min", it) }
                        range.max?.let { put("max", it) }
                    })
                }
                put("conditions", condObj)
            }
            arr.put(ruleObj)
        }
        return arr.toString(2)
    }

    private fun jsonToBodyTypeRules(json: String): List<BodyAnalysisConfig.BodyTypeRule>? {
        return try {
            val arr = org.json.JSONArray(json)
            val rules = mutableListOf<BodyAnalysisConfig.BodyTypeRule>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val conditions = mutableMapOf<String, BodyAnalysisConfig.RangeCondition>()
                val condObj = obj.optJSONObject("conditions")
                if (condObj != null) {
                    val keys = condObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val rangeObj = condObj.getJSONObject(k)
                        conditions[k] = BodyAnalysisConfig.RangeCondition(
                            min = if (rangeObj.has("min")) rangeObj.getDouble("min") else null,
                            max = if (rangeObj.has("max")) rangeObj.getDouble("max") else null
                        )
                    }
                }
                // **이름 없는 규칙은 규칙이 아니다** — 분류 결과가 빈 이름으로 나오면
                // 화면에서 그 체형이 사라진 것과 구분되지 않는다. 못 읽은 것으로 본다.
                val label = obj.stringOr("label", "")
                if (label.isBlank()) return null
                rules.add(BodyAnalysisConfig.BodyTypeRule(
                    label = label,
                    conditions = conditions,
                    priority = obj.optInt("priority", i)
                ))
            }
            rules
        } catch (_: Exception) { null }
    }

    private fun collectBodyAnalysisConfig(binding: DialogFieldEditBinding): BodyAnalysisConfig {
        // 기존 config에서 UI 미노출 필드 보존
        val existingConfig = existingField?.let { BodyAnalysisConfig.fromConfig(it.config) }

        // 컵 매핑
        val cupMapping = cupMappingRows.mapNotNull { row ->
            val maxDiff = row.editMaxDiff.text.toString().toDoubleOrNull()
            val label = row.editLabel.text.toString().trim()
            if (label.isNotEmpty()) {
                BodyAnalysisConfig.CupMappingEntry(maxDiff ?: 999.0, label)
            } else null
        }.sortedBy { it.maxDiff }.ifEmpty { BodyAnalysisConfig.DEFAULT_CUP_MAPPING }

        // 체형 분류 규칙
        val bodyTypeRules = if (binding.spinnerBodyTypePreset.selectedItemPosition == 2) {
            // 사용자 정의: JSON 파싱
            // 저장 검증(`saveField`)을 이미 지났다 — 여기서 못 읽으면 그 검증이 뚫린 것이므로
            // 마지막 안전망으로만 옛 규칙을 든다(조용한 갈음은 그 검증이 막는다).
            val jsonText = binding.editBodyTypeCustomJson.text.toString().trim()
            jsonToBodyTypeRules(jsonText) ?: currentBodyTypeRules
        } else {
            currentBodyTypeRules
        }

        // 인사이트 토글
        val enabledInsights = insightToggleSwitches.mapValues { it.value.isChecked }

        // ribOffset (V2)
        val ribOffsetView = binding.insightTogglesContainer.findViewWithTag<EditText>("ribOffsetEdit")
        val ribOffset = ribOffsetView?.text?.toString()?.toDoubleOrNull()?.coerceIn(0.0, 10.0)
            ?: BodyAnalysisConfig.DEFAULT_RIB_OFFSET

        // 목표 비율 이상값 — 적힌 칸만 담는다(빈 칸 = 자동, P8)
        val goldenIdeals = mutableMapOf<String, Double>()
        for (key in listOf("whr", "bustHipRatio", "waistHeight", "bustHeight")) {
            val edit = binding.insightTogglesContainer.findViewWithTag<EditText>("goldenIdeal_$key")
            edit?.text?.toString()?.toDoubleOrNull()?.let { goldenIdeals[key] = it }
        }

        // 목표 비율 기본 기준 (B-94). 스피너를 못 찾으면(그 절을 안 그린 상태) **저장돼 있던
        // 것을 그대로 둔다** — 화면에 없다는 이유로 사용자의 설정을 지우면 말없는 유실이다
        // (partSlots가 같은 근거로 같은 처분을 한다).
        val sourceSpinner = binding.insightTogglesContainer
            .findViewWithTag<android.widget.Spinner>("targetRatioSource")
        val targetRatioSource = sourceSpinner
            ?.let {
                com.novelcharacter.app.ui.common.BodyTargetRatioLabels.SOURCES
                    .getOrNull(it.selectedItemPosition)
            }
            ?: existingConfig?.targetRatioSource
            ?: BodyAnalysisConfig.TargetRatioSource.AUTO

        // 이상 몸 — 적힌 그대로 담는다(부분 입력도 보존 — R-27. 효력은 셋이 갖춰질 때).
        fun idealBodyNum(tagName: String): Double? =
            binding.insightTogglesContainer.findViewWithTag<EditText>(tagName)
                ?.text?.toString()?.toDoubleOrNull()
        val idealBody = BodyAnalysisConfig.IdealBody(
            bust = idealBodyNum("idealBody_bust"),
            waist = idealBodyNum("idealBody_waist"),
            hip = idealBodyNum("idealBody_hip"),
            heightCm = idealBodyNum("idealBody_height")
        ).takeUnless { it.isEmpty }

        // 파트 연결 — 추론과 같으면 싣지 않는다(설계 3-1). 행을 못 그리는 상태(구조화 입력이
        // 꺼져 있거나 칸이 0개)에서는 **저장돼 있던 것을 그대로 둔다** — 화면에 없다는 이유로
        // 사용자의 설정을 지우면 말없는 유실이다.
        val partSlots = if (partSlotRows.isEmpty()) loadedPartSlots else {
            val selected = partSlotRows.map { partSlotChoices.getOrElse(it.selectedItemPosition) { BodySlot.NONE } }
            com.novelcharacter.app.util.BodyMeasurements.slotsToStore(selected, inferredPartSlots)
        }

        // 기본 체형 이름 — 어느 규칙에도 걸리지 않은 캐릭터가 받는 이름이다(B-95).
        // **빈 칸은 기본값**이다: 이름이 없으면 카드의 그 자리가 통째로 비어 무엇을 뜻하는지
        // 알 수 없으므로, 지우는 것은 선택지가 아니라 되돌리기다.
        val defaultBodyType = binding.editDefaultBodyType.text.toString().trim()
            .ifEmpty { BodyAnalysisConfig.DEFAULT.defaultBodyType }

        return BodyAnalysisConfig(
            cupMapping = cupMapping,
            defaultBodyType = defaultBodyType,
            bodyTypeRules = bodyTypeRules,
            enabledInsights = enabledInsights.ifEmpty { BodyAnalysisConfig.DEFAULT_ENABLED_INSIGHTS },
            ribOffset = ribOffset,
            bodyTagRules = existingConfig?.bodyTagRules ?: emptyList(),  // UI 미노출 → 기존값 보존
            goldenRatioIdeals = goldenIdeals,
            partSlots = partSlots,
            idealBody = idealBody,
            targetRatioSource = targetRatioSource,
            // 🎲 생성 축·프리셋도 이 창에 없다 — **편집 자리는 실루엣 편집기**이므로(B-93)
            // 여기서 기본값으로 세우면 이 창을 한 번 여는 것만으로 사용자가 정한 축이 사라진다.
            generation = existingConfig?.generation ?: BodyAnalysisConfig.DEFAULT_GENERATION
        )
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val b = formBinding ?: return
        outState.putInt(STATE_FORM_TAB, b.tabLayout.selectedTabPosition.coerceAtLeast(0))
        outState.putStringArrayList(STATE_COLOR_SLOTS, colorSettings.slotState())
        // **저장이 쓰는 그 함수로 접는다**(R-33) — 담는 규칙과 쓰는 규칙이 갈릴 수 없다.
        val type = currentFieldType()
        runCatching { buildConfig(b, type) }.getOrNull()?.let {
            outState.putString(STATE_FORM_CONFIG, it)
            // 타입도 함께 나른다 — 동적 행의 선택지가 타입에서 나오므로, 타입 없이 되살리면
            // 행은 옛 타입의 목록을 들고 서고 스피너만 새 타입으로 복원돼 뜻이 갈린다.
            outState.putString(STATE_FORM_TYPE, type.name)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        formBinding = null
    }

    private fun populateFields(binding: DialogFieldEditBinding) {
        // 편집 중인 필드가 없으면 프리필 초안으로 채운다(생성 모드는 그대로 유지된다).
        val base = existingField ?: prefillField
        // **회전으로 되살릴 폼 상태가 있으면 그것이 이긴다** — 저장본이 아니라 *사용자가
        // 지금 짜 놓은 것*이 화면의 진실이다(위 [restoredConfig]). 생성 모드에는 바탕이 될
        // 필드가 없으므로 빈 껍데기를 세워 config만 실어 준다.
        //
        // 이름·키·스위치처럼 id가 있는 칸은 이 뒤에 **뷰 상태 저장이 다시 덮는다**(창이
        // 그 복원을 스스로 한다) — 그것이 옳고, 그래서 여기서는 동적 행만 되살아나면 된다.
        val field = restoredConfig?.let { cfg ->
            (base ?: FieldDefinition(
                universeId = universeId,
                key = "",
                name = "",
                type = restoredType ?: currentFieldType().name,
                entityType = arguments?.getString(ARG_ENTITY_TYPE)
                    ?: FieldDefinition.ENTITY_CHARACTER
            )).copy(config = cfg, type = restoredType ?: (base?.type ?: currentFieldType().name))
        } ?: base ?: return

        binding.editFieldName.setText(field.name)
        binding.editFieldKey.setText(field.key)
        binding.editGroupName.setText(field.groupName)
        binding.switchRequired.isChecked = field.isRequired
        // 강도 복원 — 설정이 없는 옛 필드는 종류에 따라 갈린다(캐릭터는 막던 자리, 사건·작품은
        // 막은 적이 없다). [RequiredEnforcement.legacyDefaultFor]가 그 판정을 든다 (B-90).
        binding.switchRequiredBlocksSave.isChecked =
            RequiredEnforcement.resolve(field.config, field.entityType) == RequiredEnforcement.BLOCK
        updateRequiredEnforcementVisibility(binding)
        // 필드 설명(A-2) + AI 추천 토글(A-1) — 목록 행 스위치와 같은 소스(config 키)
        binding.editFieldDescription.setText(
            com.novelcharacter.app.data.model.FieldDescription.fromConfig(field.config)
        )
        val aiModeIndex = com.novelcharacter.app.data.model.FieldAiPolicy.SuggestMode.entries
            .indexOf(com.novelcharacter.app.data.model.FieldAiPolicy.suggestMode(field.config))
        if (aiModeIndex >= 0) binding.spinnerAiSuggest.setSelection(aiModeIndex)
        binding.switchImageTagVocab.isChecked =
            com.novelcharacter.app.data.model.FieldAiPolicy.isImageTagVocabEnabled(field.config)

        // Set type spinner
        val types = FieldType.entries.toTypedArray()
        val typeIndex = types.indexOfFirst { it.name == field.type }
        if (typeIndex >= 0) binding.spinnerFieldType.setSelection(typeIndex)

        // Parse config
        val config = try {
            Gson().fromJson<Map<String, Any>>(field.config, Map::class.java) ?: emptyMap()
        } catch (e: Exception) { emptyMap<String, Any>() }

        // SELECT options
        val options = (config["options"] as? List<*>)
            ?.let { list -> MultiValueInput.format(list) { it?.toString().orEmpty() } }
        if (options != null) binding.editSelectOptions.setText(options)

        // GRADE 표 (B-69) — config의 등급 전부를 행으로. 종전 C·B·A·S 4칸은 그 밖의 등급
        // (엑셀 필드정의로 넣은 SS·D 등)을 보여 주지도 고치게 하지도 못했다.
        val gradeRowsFromConfig =
            com.novelcharacter.app.util.GradeTable.fromConfigRows(field.config)
        if (gradeRowsFromConfig.isNotEmpty()) {
            val gradeContainer = binding.gradeRowsContainer
            gradeContainer.removeAllViews()
            gradeRows.clear()
            val density = resources.displayMetrics.density
            gradeRowsFromConfig.forEach { (label, value) ->
                addGradeRow(
                    gradeContainer, density, label, value,
                    onRowsChanged = { onGradeTableChanged(binding) }
                )
            }
            // 겹친 표는 **열자마자** 보여야 한다 — 이 화면은 이미 그런 표를 든 필드를 연다
            // (실제 파일의 넷). 행을 건드려야 뜨는 안내는 그 필드에서 영영 안 뜬다.
            renderGradeValueCollisionNotice(binding)
        }
        // 체계 참조 (U-1) — 목록이 비동기라 code만 적어 두고, 로드 완료가 선택으로 바꾼다.
        pendingGradeSystemCode =
            com.novelcharacter.app.data.model.GradeSystemRef.codeFromConfig(field.config)
        // 대결 등급 산정 (B-113) — 같은 배선. 흔적(lastApplied)은 화면이 만들지 않고 그대로
        // 실어 나른다. 여기서 버리면 다음 반영이 직전 반영값을 전부 '손값'으로 읽는다.
        com.novelcharacter.app.data.model.DuelGradeRef.fromConfig(field.config)?.let { spec ->
            pendingDuelAxisCode = spec.axisCode
            duelGradeCuts = spec.cuts
            // 저장된 컷이 딛고 선 차례는 **같은 config의 등급 표**다 (B-138) — 위에서 행으로
            // 방금 그렸으므로 여기서 그대로 읽는다. 이것을 적어 두지 않으면 이 창에서 맨 아래
            // 등급을 더할 때 옛 최하 등급이 0%로 무너진다.
            duelGradeLabels = currentGradeLabels()
            duelGradeLastApplied = spec.lastApplied
            binding.switchDuelGrade.isChecked = true
        }
        val allowNeg = config["allowNegative"] as? Boolean ?: false
        binding.switchAllowNegative.isChecked = allowNeg

        // CALCULATED formula
        val formula = config["formula"] as? String
        if (formula != null) binding.editFormula.setText(formula)

        // Display format
        val displayFormat = DisplayFormat.fromConfig(field.config)
        val formatIndex = DisplayFormat.entries.indexOf(displayFormat)
        if (formatIndex >= 0) binding.spinnerDisplayFormat.setSelection(formatIndex)

        val narrativeIndex = NarrativeMode.entries.indexOf(NarrativeMode.fromConfig(field.config))
        if (narrativeIndex >= 0) binding.spinnerNarrativeMode.setSelection(narrativeIndex)

        // Semantic role
        val semanticRole = SemanticRole.fromConfig(field.config)
        if (semanticRole != null) {
            // 목록은 저장된 역할을 반드시 담는다(성립하지 않는 역할도 남긴다 —
            // [semanticRoleOptions]). 그래서 여기서 -1이 나오지 않는다.
            val roleIdx = semanticRoleOptions.indexOf(semanticRole) + 1 // +1 for "없음"
            binding.spinnerSemanticRole.setSelection(roleIdx)
            // AGE면 연동 규칙 복원
            if (semanticRole == SemanticRole.AGE) {
                linkageRuleContainer?.visibility = View.VISIBLE
                try {
                    val linkageRule = org.json.JSONObject(field.config).stringOr("linkageRule", StandardYearLink.RULE_AGE_ANCHOR)
                    linkageRuleSpinner?.setSelection(if (linkageRule == StandardYearLink.RULE_BIRTH_ANCHOR) 1 else 0)
                } catch (_: Exception) {}
            }
            // ALIVE면 기존 aliveValue/deadValue 보존 (편집 시 config에 반영)
            if (semanticRole == SemanticRole.DEATH_YEAR) {
                deathWhileAliveContainer?.visibility = View.VISIBLE
                deathWhileAliveSwitch?.isChecked =
                    com.novelcharacter.app.util.DeathWhileAliveLink.enabledInConfig(field.config)
            }
            if (semanticRole == SemanticRole.ALIVE) {
                try {
                    val configJson = org.json.JSONObject(field.config)
                    val existingAlive = configJson.stringOr("aliveValue", "")
                    val existingDead = configJson.stringOr("deadValue", "")
                    if (existingAlive.isNotEmpty()) existingAliveValue = existingAlive
                    if (existingDead.isNotEmpty()) existingDeadValue = existingDead
                } catch (_: Exception) {}
            }
        }

        // Random config
        val randomConfig = com.novelcharacter.app.data.model.RandomConfig.fromConfig(field.config)
        binding.switchRandomEnabled.isChecked = randomConfig.enabled
        if (randomConfig.min != null) binding.editRandomMin.setText(randomConfig.min.toString())
        if (randomConfig.max != null) binding.editRandomMax.setText(randomConfig.max.toString())
        binding.spinnerDecimalPlaces.setSelection(randomConfig.decimalPlaces.coerceIn(0, 2))
        updateRandomNumberOptionsVisibility(binding)

        // 목록 카드 표시 (B-5)
        binding.switchCardDisplay.isChecked =
            com.novelcharacter.app.data.model.CardDisplayConfig.fromConfig(field.config).show

        // Stats config
        val statsConfig = FieldStatsConfig.fromConfig(field.config)
        binding.switchStatsEnabled.isChecked = statsConfig.enabled

        // 기존 분석 행 제거 후 복원
        val density = resources.displayMetrics.density
        binding.analysisListContainer.removeAllViews()
        analysisRows.clear()
        for (entry in statsConfig.analyses) {
            addAnalysisRow(binding.analysisListContainer, density, field.fieldType, initial = entry.type)
            val row = analysisRows.last()
            val chartIdx = FieldStatsConfig.ChartType.entries.indexOf(entry.chart)
            if (chartIdx >= 0) row.spinnerChart.setSelection(chartIdx)
            row.editLimit.setText(entry.limit.toString())
        }

        // 값 라벨·카테고리는 값 데이터 라이브러리로 이관됨 (setupFieldLibrarySection이 요약 표시)

        // 구간 설정 복원
        val binning = statsConfig.binning
        if (binning != null) {
            if (binning.mode == "custom") {
                binding.spinnerBinningMode.setSelection(1)
                for (range in binning.ranges) {
                    addBinRangeRow(binding.customBinContainer, density)
                    binRangeRows.last().editRange.setText(range)
                }
            }
        }

        // statsGroupBy 복원
        val groupByIdx = when (statsConfig.statsGroupBy) {
            "category" -> 1
            "both" -> 2
            else -> 0  // "value"
        }
        binding.spinnerStatsGroupBy.setSelection(groupByIdx)

        // 상위 % 표기 복원
        val percentileObj = try {
            org.json.JSONObject(field.config).optJSONObject("percentile")
        } catch (_: Exception) { null }
        if (percentileObj != null && percentileObj.optBoolean("enabled", false)) {
            binding.switchPercentileEnabled.isChecked = true
            val scopes = try {
                val arr = percentileObj.optJSONArray("scopes")
                if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
            } catch (_: Exception) { emptyList() }
            binding.checkPercentileNovel.isChecked = "novel" in scopes
            binding.checkPercentileUniverse.isChecked = "universe" in scopes
        }

        // 체형 분석 설정 복원
        if (field.fieldType == FieldType.BODY_SIZE) {
            val bodyConfig = BodyAnalysisConfig.fromConfig(field.config)
            // 컵 매핑 복원
            val density2 = resources.displayMetrics.density
            binding.cupMappingContainer.removeAllViews()
            cupMappingRows.clear()
            for (entry in bodyConfig.cupMapping) {
                addCupMappingRow(binding.cupMappingContainer, density2, entry.maxDiff, entry.label)
            }
            // 체형 분류 프리셋 판별
            if (bodyConfig.bodyTypeRules == BodyAnalysisConfig.DEFAULT_BODY_TYPE_RULES) {
                binding.spinnerBodyTypePreset.setSelection(0)
            } else {
                binding.spinnerBodyTypePreset.setSelection(2) // 사용자 정의
                currentBodyTypeRules = bodyConfig.bodyTypeRules
            }
            // 기본 체형 이름 복원 — 저장된 그대로 채운다(기본값도 보인다. 무엇이 쓰이고 있는지
            // 칸을 열어 봐야 아는 상태로 두지 않는다 — 원칙 04).
            binding.editDefaultBodyType.setText(bodyConfig.defaultBodyType)
            // 인사이트 토글 복원
            for ((key, switch) in insightToggleSwitches) {
                switch.isChecked = bodyConfig.isInsightEnabled(key)
            }
            // ribOffset 복원 (V2)
            val ribOffsetView = binding.insightTogglesContainer.findViewWithTag<EditText>("ribOffsetEdit")
            ribOffsetView?.setText(bodyConfig.ribOffset.toString())
            // 목표 비율 기본 기준 복원 (B-94) — 모르는 이름은 파싱이 이미 AUTO로 접었다.
            binding.insightTogglesContainer
                .findViewWithTag<android.widget.Spinner>("targetRatioSource")
                ?.setSelection(
                    com.novelcharacter.app.ui.common.BodyTargetRatioLabels.SOURCES
                        .indexOf(bodyConfig.targetRatioSource).coerceAtLeast(0)
                )
            // 목표 비율 이상값 복원 — 직접 정한 키만 채워진다(빈 칸 = 자동)
            for ((key, value) in bodyConfig.goldenRatioIdeals) {
                val edit = binding.insightTogglesContainer.findViewWithTag<EditText>("goldenIdeal_$key")
                edit?.setText(value.toString())
            }
            // 이상 몸 복원 — 적었던 값 그대로(부분 입력 포함)
            bodyConfig.idealBody?.let { body ->
                fun restore(tagName: String, value: Double?) {
                    value?.let {
                        binding.insightTogglesContainer.findViewWithTag<EditText>(tagName)
                            ?.setText(com.novelcharacter.app.util.BodyEditorModel.formatValue(it))
                    }
                }
                restore("idealBody_bust", body.bust)
                restore("idealBody_waist", body.waist)
                restore("idealBody_hip", body.hip)
                restore("idealBody_height", body.heightCm)
            }
        }

        // 구조화 입력 복원
        val structuredConfig = StructuredInputConfig.fromConfig(field.config)
        if (structuredConfig.enabled) {
            binding.switchStructuredInput.isChecked = true
            binding.editStructuredSeparator.setText(structuredConfig.separator)
            for (part in structuredConfig.parts) {
                addStructuredPartRow(binding.structuredPartsContainer, density,
                    part.label, part.suffix, part.inputType,
                    onPartsChanged = { refreshPartSlotRows(binding) })
            }
        }

        // 저장돼 있던 명시 연결 — 행을 그리는 것은 호출부(onCreateDialog)가 한다.
        // 새 필드(populateFields가 일찍 반환하는 경로)에서도 행은 그려져야 하기 때문이다.
        loadedPartSlots = BodyAnalysisConfig.fromConfig(field.config).partSlots
    }

    /** @return true면 저장이 동기적으로 완료되어 다이얼로그를 닫아도 된다. false면 유지(검증 실패 또는 비동기 처리 진행 중). */
    private fun saveField(binding: DialogFieldEditBinding): Boolean {
        val name = binding.editFieldName.text.toString().trim()
        val key = binding.editFieldKey.text.toString().trim()
        val groupName = binding.editGroupName.text.toString().trim().ifEmpty { getString(R.string.default_group_name) }
        val isRequired = binding.switchRequired.isChecked

        if (name.isEmpty() || key.isEmpty()) {
            android.widget.Toast.makeText(requireContext(), getString(R.string.field_name_key_required), android.widget.Toast.LENGTH_SHORT).show()
            return false
        }

        // 키 중복은 **전달 전에 여기서** 거부한다 — 결과(R-65)는 건네는 즉시 다이얼로그가 닫히므로
        // 호출부가 사후에 거부해도 입력을 되살릴 길이 없다. 거부 시 창이 유지되어 입력이 보존된다.
        // 자기 키 그대로의 편집(키를 안 바꾼 저장)은 중복이 아니다.
        if (key != existingField?.key && isKeyTaken(key)) {
            android.widget.Toast.makeText(
                requireContext(),
                getString(R.string.result_field_key_duplicate, key),
                android.widget.Toast.LENGTH_SHORT
            ).show()
            return false
        }

        val types = FieldType.entries.toTypedArray()
        val selectedType = types[binding.spinnerFieldType.selectedItemPosition]

        // 등급 표 검증 (B-69) — 실패 시 다이얼로그를 닫지 않는다(R-27). 조용히 버리거나
        // 기본값으로 대체하면 사용자의 입력이 무통보 유실된다(변수 제어).
        if (selectedType == FieldType.GRADE) {
            val outcome = com.novelcharacter.app.util.GradeTable.build(
                gradeRows.map { it.editLabel.text.toString() to it.editValue.text.toString() }
            )
            val problem = outcome.problems.firstOrNull()
            if (problem != null) {
                android.widget.Toast.makeText(
                    requireContext(), gradeProblemMessage(problem), android.widget.Toast.LENGTH_LONG
                ).show()
                return false
            }
        }

        // 체형 분류 '사용자 정의' JSON은 **저장 시점에 검증한다** (R-27).
        //
        // 이 칸은 사용자가 **날 JSON을 손으로 적는** 유일한 자리인데, 종전에는 파싱 실패를
        // `?: currentBodyTypeRules`로 조용히 갈음했다 — 창은 그대로 닫히고 결과 채널은
        // "필드가 수정되었습니다"를 성공으로 알린다. **적은 규칙이 통째로 사라지는데
        // 아무도 그 사실을 말하지 않는다**(변수 제어가 금지하는 무통보 폐기).
        // 등급 표 검증과 같은 모양으로 막고 사유를 말한다 — 창이 닫히지 않으므로 입력이 남는다.
        if (selectedType == FieldType.BODY_SIZE &&
            binding.bodyTypeCustomJsonLayout.visibility == View.VISIBLE
        ) {
            val jsonText = binding.editBodyTypeCustomJson.text.toString().trim()
            val messageRes = when {
                jsonText.isBlank() -> R.string.body_type_custom_json_empty
                jsonToBodyTypeRules(jsonText) == null -> R.string.body_type_custom_json_invalid
                else -> null
            }
            if (messageRes != null) {
                android.widget.Toast.makeText(
                    requireContext(), getString(messageRes), android.widget.Toast.LENGTH_LONG
                ).show()
                return false
            }
        }

        // 대결 등급 산정을 **켜 두었는데 성립하지 않으면 저장을 막는다** (2026.08.07 사용자 보고).
        //
        // 종전에는 그대로 저장이 진행됐고, `applyDuelGradeConfig`가 축을 못 집으면 키를 쓰지
        // 않았다 — 새 필드에서는 그것이 곧 **켠 스위치가 말없이 꺼지는 것**이다(다시 열면
        // 꺼져 있다). 사유 줄은 떠 있었지만 저장은 아무 말도 하지 않았고, 사용자는 저장이
        // 됐다고 믿는다. 켜짐을 config에 남길 수는 없다 — 축 없는 약속은 어느 순위를 나눌지
        // 말하지 못해 실행할 수 없고, 반쯤 살아 있는 상태로 두면 화면이 그것을 켜진 것처럼
        // 그린다(`DuelGradeRef.fromConfig`가 그렇게 정해 둔 자리다).
        // 그래서 **버리는 대신 막고 사유를 말한다**(변수 제어: 검증 → 알림 → 교정 경로.
        // 교정 경로는 바로 그 자리의 [축 만들기]다). 창은 닫히지 않는다(R-27).
        //
        // **막는 것은 '저장된 약속이 없는' 경우뿐이다**(같은 날 자기 검토가 좁혔다).
        // 이미 약속이 저장된 필드는 [keepStoredDuelGrade]가 그대로 보존하므로 잃을 것이
        // 없고(성립하지 않는 동안 컷 편집기는 숨겨져 있어 화면 편집분도 없다), 여기서
        // 마저 막으면 — 예컨대 축 목록 조회가 한 번 실패한 세션에서 — **이름 하나 고치는
        // 저장까지 막히고**, 사용자가 통과하려고 스위치를 끄면 그 remove가 저장된 컷을
        // 지운다(막으려던 유실을 차단 자신이 만든다).
        if (binding.duelGradeLayout.visibility == View.VISIBLE && binding.switchDuelGrade.isChecked) {
            val storedSpec = existingField?.config
                ?.let { com.novelcharacter.app.data.model.DuelGradeRef.fromConfig(it) }
            val problem = duelGradeProblem(binding)
            if (problem != null && storedSpec == null) {
                android.widget.Toast.makeText(
                    requireContext(),
                    getString(R.string.duel_grade_save_blocked, problem),
                    android.widget.Toast.LENGTH_LONG
                ).show()
                return false
            }
        }

        if (selectedType == FieldType.COLOR && !colorSettings.validate()) return false
        val config = buildConfig(binding, selectedType)

        val field = if (existingField != null) {
            existingField!!.copy(
                name = name,
                key = key,
                type = selectedType.name,
                config = config,
                groupName = groupName,
                isRequired = isRequired
            )
        } else {
            FieldDefinition(
                universeId = universeId,
                name = name,
                key = key,
                type = selectedType.name,
                config = config,
                groupName = groupName,
                isRequired = isRequired,
                entityType = arguments?.getString(ARG_ENTITY_TYPE)
                    ?: FieldDefinition.ENTITY_CHARACTER
            )
        }

        // 생성 모드의 값 사전 등록분 — 필드 저장 후 FieldManageFragment가 라이브러리에 등재.
        // **성립하지 않는 종류면 담지 않는다** — 종류를 바꾸기 전에 적어 둔 글자가 칸에
        // 남아 있는데, 그것을 그대로 실으면 등재할 자리가 없어 조용히 버려진다.
        stagedInitialValues = if (existingField == null && fieldLibrarySupported(binding)) {
            binding.editInitialValues.text.toString()
        } else ""

        // '값 제한'인데 허용 값이 하나도 없으면 **그 필드의 모든 입력이 막힌다.**
        // 형제 자리(`FieldValueListFragment`의 입력 모드 창)와 같은 처분으로 사유를 알린다 —
        // **막지는 않는다**(자율성 우선: 값을 곧 등록할 수도 있다). 그쪽도 알리고 진행한다.
        if (fieldLibrarySupported(binding)) {
            val libraryModes = com.novelcharacter.app.data.model.FieldValueLibraryConfig.MODES
            val libraryMode = libraryModes.getOrElse(binding.spinnerInputMode.selectedItemPosition) { libraryModes[0] }
            val willBeEmpty =
                if (existingField == null) stagedInitialValues.isBlank() else fieldLibraryEntryCount == 0
            if (libraryMode == com.novelcharacter.app.data.model.FieldValueLibraryConfig.MODE_RESTRICTED &&
                willBeEmpty
            ) {
                // 두 줄로 가른다 — 한 줄로는 큰 글꼴에서 잘렸다(2026.11.07 S3 관찰).
                com.novelcharacter.app.util.MultiLineNotice.toastEachLine(
                    requireContext(),
                    listOf(
                        getString(R.string.field_library_restricted_no_values),
                        getString(R.string.field_library_restricted_no_values_how)
                    )
                )
            }
        }

        // 전역 기본 필드 스위치(B-119) — [deliverResult]에는 binding이 없으므로 여기서 담는다
        // (`stagedInitialValues`와 같은 이유·같은 자리). 스위치를 열지 않은 호출부는 늘 false다.
        stagedDefaultField = allowDefaultField && binding.switchDefaultField.isChecked

        // 수식 검증 — 차단하지 않고 경고 (아직 만들지 않은 필드를 나중에 만드는 작업 순서 존중)
        if (selectedType == FieldType.CALCULATED) {
            val problems = validateFormula(binding.editFormula.text.toString().trim(), key)
            if (problems.isNotEmpty()) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.formula_warn_title)
                    .setMessage(getString(R.string.formula_warn_message, problems.joinToString("\n· ", prefix = "· ")))
                    .setPositiveButton(R.string.formula_warn_save_anyway) { _, _ ->
                        if (finishSave(field)) dismissAllowingStateLoss()
                    }
                    .setNegativeButton(R.string.formula_warn_fix, null)
                    .show()
                return false
            }
        }

        // 대결 등급 산정을 켰는데 그 축의 산출 필드가 아니면 함께 등재할지 묻는다(설계 4-2).
        // 연동을 두 곳에서 따로 관리하게 하지 않는다 — 등재해 두면 순위표가 이 필드의 어긋난
        // 자리를 짚어 주고, 그 고지가 곧 "반영할 때가 됐다"의 신호가 된다(4-3).
        if (promptDuelOutcomeRegistration(binding, field)) return false

        return finishSave(field)
    }

    /** 한 번 물었으면 다시 묻지 않는다 — 되묻기는 마찰이고, 사용자는 이미 답했다. */
    private var duelOutcomeAsked = false

    /** @return true면 물었다(저장은 답을 받은 뒤 이어진다 — 수식 경고와 같은 비동기 관례). */
    private fun promptDuelOutcomeRegistration(
        binding: DialogFieldEditBinding,
        field: FieldDefinition
    ): Boolean {
        if (duelOutcomeAsked || !binding.switchDuelGrade.isChecked) return false
        if (binding.duelGradeLayout.visibility != View.VISIBLE) return false
        // **`sys:` 접두는 예약이라 산출이 될 수 없다**(R-40 · B-167) — 사용자가 그 접두로
        // 필드 키를 지었으면 여기서 등록해 봐야 순위표 대조가 건너뛴다. 묻지 않는 것이
        // 옳다: *"등록할까요"*에 예라고 답했는데 아무 일도 안 일어나는 자리가 된다.
        // **등급 산정 자체는 그대로 돈다** — 그쪽은 이 필드에 값을 쓰는 일이라 키와 무관하다.
        if (com.novelcharacter.app.util.DuelSystemFields.isSystemKey(field.key)) return false
        val axis = selectedDuelAxis(binding) ?: return false
        if (axis.fieldLinks.outcomes.any { it.key == field.key }) return false
        duelOutcomeAsked = true
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.duel_grade_register_outcome_title)
            .setMessage(getString(R.string.duel_grade_register_outcome, axis.name))
            .setPositiveButton(R.string.duel_grade_register_outcome_yes) { _, _ ->
                lifecycleScope.launch {
                    try {
                        val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                        // 축을 **다시 읽고** 얹는다 — 이 다이얼로그가 열려 있는 동안 축이 편집됐을
                        // 수 있고, 화면에 든 사본으로 덮으면 그사이의 연결이 사라진다.
                        val fresh = app.duelRepository.axisByCode(axis.code)
                        if (fresh != null && fresh.fieldLinks.outcomes.none { it.key == field.key }) {
                            app.duelRepository.saveAxis(
                                fresh.copy(
                                    outcomeFieldKeys = com.novelcharacter.app.util.DuelFieldLinks.encode(
                                        fresh.fieldLinks.outcomes +
                                            com.novelcharacter.app.util.DuelFieldLinks.Link(field.key)
                                    )
                                )
                            )
                        }
                    } catch (e: Exception) {
                        Log.e("FieldEditDialog", "Failed to register duel outcome field", e)
                    }
                    if (!isAdded) return@launch
                    if (finishSave(field)) dismissAllowingStateLoss()
                }
            }
            .setNegativeButton(R.string.duel_grade_register_outcome_no) { _, _ ->
                if (finishSave(field)) dismissAllowingStateLoss()
            }
            .show()
        return true
    }

    /** 타입 변경 영향 분석(비동기) 또는 즉시 전달로 저장을 마무리한다. @return true면 다이얼로그를 닫아도 된다. */
    private fun finishSave(field: FieldDefinition): Boolean {
        val oldType = existingField?.type
        stagedColorSlots = null
        if (previewColorSlotsIfNeeded(field)) return false
        return if (existingField != null && oldType != null && oldType != field.type) {
            // 분석 중 재클릭으로 인한 중복 실행을 막고, 완료 시점에 checkTypeChangeImpact가 저장·닫기를 처리한다
            setSaveButtonEnabled(false)
            checkTypeChangeImpact(field, oldType, field.type)
            false
        } else {
            deliverResult(field)
            true
        }
    }

    private fun previewColorSlotsIfNeeded(field: FieldDefinition): Boolean {
        val old = existingField ?: return false
        if (old.fieldType != FieldType.COLOR || field.fieldType != FieldType.COLOR) return false
        val before = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(old.config)
        val after = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config)
        val named = com.novelcharacter.app.data.model.ColorFieldConfig.Mode.SLOTS
        if (before.mode != named || after.mode != named) return false
        val edits = colorSettings.slotEdits()
        if (edits.renamed.isEmpty() && edits.removed.isEmpty()) return false
        if (old.id == 0L) {
            stagedTemplateColorSlots = edits
            return false
        }
        val application = requireActivity().application as com.novelcharacter.app.NovelCharacterApp
        setSaveButtonEnabled(false)
        lifecycleScope.launch {
            try {
                // Preset templates have no value rows; they use the same edit dialog.
                if (application.database.fieldDefinitionDao().getFieldById(old.id) == null) {
                    completeSave(field)
                    return@launch
                }
                val preview = application.fieldValueLibraryRepository.previewColorSlotEdit(old, edits)
                val ctx = context ?: return@launch
                MaterialAlertDialogBuilder(ctx).setTitle(R.string.color_slot_change_title)
                    .setMessage(getString(R.string.color_slot_change_count, preview.renamed, preview.detached))
                    .setPositiveButton(R.string.save) { _, _ ->
                        stagedColorSlots = preview
                        completeSave(field)
                    }.setNegativeButton(R.string.cancel) { _, _ -> setSaveButtonEnabled(true) }
                    .setOnCancelListener { setSaveButtonEnabled(true) }
                    .show()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                context?.let { android.widget.Toast.makeText(it, R.string.color_slot_stale, android.widget.Toast.LENGTH_LONG).show() }
                setSaveButtonEnabled(true)
            }
        }
        return true
    }

    /**
     * 수식의 잠재 문제 목록 (빈 리스트면 통과). 경고 용도이며 저장을 차단하지 않는다.
     *
     * 판정은 [FormulaValidator]가 하고 여기서는 문구만 입힌다 — 검증기는 평가기와 같은
     * 어휘 분석([FormulaLexer])을 보므로, 함수를 추가해도 검사가 뒤처지지 않는다.
     */
    private fun validateFormula(formula: String, currentKey: String): List<String> =
        FormulaValidator.validate(
            formula, currentKey, universeFieldKeys, calculatedFormulas, universeFieldTypes
        )
            .map { problem ->
                when (problem) {
                    is FormulaValidator.Problem.UnbalancedParen ->
                        getString(R.string.formula_warn_paren)
                    is FormulaValidator.Problem.SelfReference ->
                        getString(R.string.formula_warn_self_ref, problem.key)
                    is FormulaValidator.Problem.CircularReference ->
                        getString(R.string.formula_warn_circular, problem.path.joinToString(" → "))
                    is FormulaValidator.Problem.UnknownKeys ->
                        getString(R.string.formula_warn_missing_keys, problem.keys.joinToString(", "))
                    is FormulaValidator.Problem.NonNumericKeys ->
                        getString(R.string.formula_warn_non_numeric_keys, problem.keys.joinToString(", "))
                    is FormulaValidator.Problem.PaddedKeys ->
                        getString(R.string.formula_warn_padded_keys, problem.keys.joinToString(", ") { "\"$it\"" })
                    is FormulaValidator.Problem.UnknownFunctions ->
                        getString(
                            R.string.formula_warn_unknown_function,
                            problem.names.joinToString(", "),
                            FormulaLexer.KNOWN_NAMES.joinToString(", ")
                        )
                    is FormulaValidator.Problem.MalformedCalls ->
                        getString(R.string.formula_warn_malformed_call, problem.names.joinToString(", "))
                    is FormulaValidator.Problem.UnrecognizedText ->
                        getString(R.string.formula_warn_unrecognized, problem.fragments.joinToString(", ") { "\"$it\"" })
                }
            }

    /** 필드 설정에서 수식만 꺼낸다 (없거나 읽히지 않으면 null). */
    private fun formulaOf(def: FieldDefinition): String? = try {
        Gson().fromJson<Map<String, Any>>(def.config, Map::class.java)
            ?.get("formula") as? String
    } catch (_: Exception) { null }

    private suspend fun colorNameResolver(app: com.novelcharacter.app.NovelCharacterApp, fieldId: Long): (String) -> Int? {
        return com.novelcharacter.app.util.color.ColorNames.resolver(
            app.fieldValueLibraryRepository.entriesForField(fieldId), app.colorPackRepository.dictionary
        )
    }

    private fun checkTypeChangeImpact(field: FieldDefinition, oldType: String, newType: String) {
        // **글자와 타입을 갈라 쓴다** (B-55): 값이 살아남는가의 판정은 enum으로 하고,
        // 한 번만 풀어 두 자리가 같은 답을 보게 한다(값마다 다시 풀면 목록이 길 때 비용이
        // 값 수만큼 든다).
        //
        // **문구가 부르는 이름은 `label`이다.** 종전에는 저장된 글자를 그대로 썼는데, 그것은
        // enum 이름(`TEXT`·`NUMBER`)이지 사용자가 스피너에서 고른 '텍스트'·'숫자'가 아니다 —
        // 앱 어디에도 없는 영문 식별자를 보여 주면서 그 아래 줄에서 "호환 불가: N개
        // (빈 값으로 초기화됩니다)"를 승인받고 있었다(R-20 결).
        val newFieldType = FieldType.fromName(newType)
        // 모르는 이름이면 저장된 글자를 그대로 쓴다 — 옛 데이터·손으로 편집한 엑셀이 들여온
        // 미지 타입에서 문구가 비어 버리지 않게 한다(조용히 갈음하지도 않는다).
        val oldTypeLabel = FieldType.fromName(oldType)?.label ?: oldType
        val newTypeLabel = newFieldType?.label ?: newType
        val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
        // **조회도 쓰기도 이 필드의 종류를 본다**(R-29). 이 창은 캐릭터·사건·작품 필드를 모두
        // 편집하는데 종전에는 캐릭터 값 표 하나만 물었다 — 사건·작품 필드는 값이 아무리 많아도
        // 조회가 늘 비어 **확인 창이 원리적으로 뜰 수 없었고**, 호환 불가 값도 초기화되지 않은 채
        // 타입만 바뀌었다(그 값들은 새 타입으로 읽히지 않아 화면과 통계에서 뜻을 잃는다).
        val access = fieldValueAccess(app, field.entityType)

        lifecycleScope.launch {
            try {
                val nonEmptyValues = withContext(Dispatchers.IO) {
                    access.loadNonEmpty(field.id)
                }

                if (nonEmptyValues.isEmpty()) {
                    // 기존 값이 없으면 바로 저장
                    completeSave(field)
                    return@launch
                }

                if (newFieldType == FieldType.COLOR) {
                    val mode = com.novelcharacter.app.data.model.ColorFieldConfig.fromConfig(field.config).mode
                    val counts = withContext(Dispatchers.IO) {
                        val resolveName = colorNameResolver(app, field.id)
                        com.novelcharacter.app.util.color.ColorValue.count(nonEmptyValues, mode, resolveName)
                    }
                    val ctx = context ?: return@launch
                    MaterialAlertDialogBuilder(ctx)
                        .setTitle(R.string.field_type_change_title)
                        .setMessage(getString(R.string.color_type_change_counts, counts.exact, counts.approximate, counts.unreadable))
                        .setPositiveButton(R.string.field_type_change_proceed) { _, _ -> completeSave(field) }
                        .setNegativeButton(R.string.cancel) { _, _ -> setSaveButtonEnabled(true) }
                        .setOnCancelListener { setSaveButtonEnabled(true) }
                        .show()
                    return@launch
                }
                val compatible = nonEmptyValues.count { isValueCompatible(it, newFieldType) }
                val incompatible = nonEmptyValues.size - compatible

                if (incompatible == 0) {
                    completeSave(field)
                    return@launch
                }

                val ctx = context ?: return@launch
                MaterialAlertDialogBuilder(ctx)
                    .setTitle(getString(R.string.field_type_change_title))
                    .setMessage(getString(R.string.field_type_change_message,
                        oldTypeLabel, newTypeLabel, nonEmptyValues.size, compatible, incompatible))
                    .setPositiveButton(getString(R.string.field_type_change_proceed)) { _, _ ->
                        resetIncompatibleValuesAndSave(app, field, access, newFieldType)
                    }
                    .setNegativeButton(getString(R.string.cancel)) { _, _ ->
                        setSaveButtonEnabled(true)
                    }
                    .setOnCancelListener { setSaveButtonEnabled(true) }
                    .show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("FieldEditDialog", "Type change impact check failed", e)
                context?.let { android.widget.Toast.makeText(it, R.string.save_failed, android.widget.Toast.LENGTH_SHORT).show() }
                setSaveButtonEnabled(true)
            }
        }
    }

    /**
     * 호환 불가 값을 트랜잭션으로 일괄 초기화하고 저장을 완결한다.
     *
     * ## 순서가 뒤집힌 이유 — 파괴와 그 근거가 서로 다른 수명에 걸려 있었다 (2026.08.22)
     *
     * 종전에는 `lifecycleScope`에서 **① 값 초기화를 커밋한 뒤 ② `completeSave`로 타입
     * 변경을 전달**했다. 그런데 `lifecycleScope`는 **이 창의 수명**이라 회전 한 번에
     * 통째로 취소되고, `deliverResult`는 `if (!isAdded) return`으로 시작한다. 그래서
     * ①과 ② 사이에 창이 죽으면 **값 N개는 이미 지워졌는데 타입 변경은 전달되지 않았다** —
     * 사용자는 창이 닫힌 것을 보고 저장된 줄 알지만, 필드는 옛 타입 그대로이고
     * **그 타입에서 멀쩡했던 값만 빈칸이 되어 있다.** 고지도 되돌릴 길도 없었다.
     * 캐릭터가 수백 명이면 그 트랜잭션이 수백 ms라 실제로 닿는 창이다.
     *
     * 그래서 둘을 갈랐다:
     *
     * - **전달이 먼저다.** 창이 확실히 살아 있는 이 순간에 결과를 건넨다 — 이후 무슨 일이
     *   있어도 타입 변경은 잃지 않는다.
     * - **파괴는 창보다 오래 사는 스코프에서 돈다**([NovelCharacterApp.runDetached]).
     *   회전이 취소하지 못하므로 *반쪽만 지워지는* 일도 없다(트랜잭션은 그대로다).
     *
     * **남는 실패 모양이 더 낫다.** 초기화가 정말 실패하면 *타입은 바뀌고 값은 남는다* —
     * 화면에서 호환되지 않는 값으로 **보이고**, 다시 초기화할 수 있다. 종전의 실패 모양은
     * *값이 사라지고 아무 흔적이 없는 것*이었다(개발 의도 2번이 금지하는 그것이다).
     */
    private fun resetIncompatibleValuesAndSave(
        app: com.novelcharacter.app.NovelCharacterApp,
        field: FieldDefinition,
        access: FieldValueAccess,
        newType: FieldType?
    ) {
        val fieldId = field.id
        completeSave(field)
        app.runDetached("FieldEditDialog") {
            // 초기화가 중간에 끊겨 일부 값만 지워지는 일이 없도록 트랜잭션으로 묶는다.
            // **초기화가 보는 표는 고지가 센 표와 같다** — 접근자 하나가 둘을 함께 정한다.
            app.database.withTransaction {
                access.resetIncompatible(fieldId, newType)
            }
        }
    }

    /**
     * 값 표 접근 — **한 자리가 조회와 쓰기를 함께 정한다**(R-29).
     *
     * 종류로 갈리는 기능은 *조회·판정·순서·쓰기가 모두 같은 종류를 봐야* 한다. 둘을 따로
     * 적으면 한쪽만 고쳐진다 — 이 창이 실제로 그 모양이었다(고지는 캐릭터 표를 세고
     * 초기화도 캐릭터 표를 지우는데, 편집 대상은 사건·작품 필드일 수 있었다).
     */
    private class FieldValueAccess(
        /** 이 정의에 달린 **비어 있지 않은** 값들. */
        val loadNonEmpty: suspend (fieldId: Long) -> List<String>,
        /** 새 타입으로 읽을 수 없는 값을 빈 값으로 되돌린다(트랜잭션 안에서 부른다). */
        val resetIncompatible: suspend (fieldId: Long, newType: FieldType?) -> Unit
    )

    private fun fieldValueAccess(
        app: com.novelcharacter.app.NovelCharacterApp,
        entityType: String
    ): FieldValueAccess = when (entityType) {
        FieldDefinition.ENTITY_EVENT -> {
            val dao = app.database.eventFieldValueDao()
            FieldValueAccess(
                loadNonEmpty = { id -> dao.getValuesByFieldDef(id).map { it.value }.filter { it.isNotBlank() } },
                resetIncompatible = { id, newType ->
                    dao.getValuesByFieldDef(id)
                        .filter { it.value.isNotBlank() && !isValueCompatible(it.value, newType) }
                        .forEach { dao.update(it.copy(value = "")) }
                }
            )
        }
        FieldDefinition.ENTITY_NOVEL -> {
            val dao = app.database.novelFieldValueDao()
            FieldValueAccess(
                loadNonEmpty = { id -> dao.getValuesByFieldDef(id).map { it.value }.filter { it.isNotBlank() } },
                resetIncompatible = { id, newType ->
                    dao.getValuesByFieldDef(id)
                        .filter { it.value.isNotBlank() && !isValueCompatible(it.value, newType) }
                        .forEach { dao.update(it.copy(value = "")) }
                }
            )
        }
        else -> {
            val dao = app.database.characterFieldValueDao()
            FieldValueAccess(
                loadNonEmpty = { id -> dao.getValuesByFieldDef(id).map { it.value }.filter { it.isNotBlank() } },
                resetIncompatible = { id, newType ->
                    dao.getValuesByFieldDef(id)
                        .filter { it.value.isNotBlank() && !isValueCompatible(it.value, newType) }
                        .forEach { dao.update(it.copy(value = "")) }
                }
            )
        }
    }

    /**
     * 판정 원문은 [com.novelcharacter.app.util.FieldTypeCompatibility]로 옮겼다 (B-119).
     * 전역 기본 필드의 전파 미리보기가 **같은 물음을 세계관마다** 던지므로, 두 벌로 두면
     * *"미리보기가 괜찮다고 한 전파가 값을 지우는"* 어긋남이 생긴다(R-7).
     */
    private fun isValueCompatible(value: String, newType: FieldType?): Boolean =
        com.novelcharacter.app.util.FieldTypeCompatibility.isValueCompatible(value, newType)

    /**
     * '전역 기본 필드' 스위치 (B-119 — 설계 1-4).
     *
     * 스위치가 말하는 것은 **"이 필드가 모든 세계관에 심기는가"**이고, 그 실행은 별도 표를
     * 건드리는 일이라 config가 아니라 [RESULT_DEFAULT_FIELD]로 나간다.
     *
     * 배너는 *이미 심긴 필드를 편집하는 경우*에만 뜬다 — **막지 않는다**(설계 1-3). 여기서
     * 고치면 그 세계관만 달라지고, 그 사실을 말해 주는 것이 배너의 몫이다.
     */
    private fun setupDefaultFieldSection(binding: DialogFieldEditBinding) {
        if (!allowDefaultField) {
            binding.defaultFieldLayout.visibility = View.GONE
            return
        }
        val config = existingField?.config ?: prefillField?.config
        val linkedCode = config?.let {
            com.novelcharacter.app.data.model.DefaultFieldRef.codeFromConfig(it)
        }
        binding.switchDefaultField.isChecked = linkedCode != null

        // 이름은 DB에 있으므로 비동기로 채운다 — 못 찾으면(템플릿이 이미 지워진 잔재)
        // 배너를 띄우지 않는다. 없는 것을 가리키는 안내는 안내가 아니다.
        if (linkedCode == null) return
        lifecycleScope.launch {
            try {
                val app = requireContext().applicationContext as com.novelcharacter.app.NovelCharacterApp
                val template = app.defaultFieldTemplateRepository.getByCode(linkedCode)
                if (template != null && isAdded) {
                    binding.textDefaultFieldBanner.text =
                        getString(R.string.default_field_banner, template.name)
                    binding.textDefaultFieldBanner.visibility = View.VISIBLE
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("FieldEditDialog", "Failed to resolve default field template", e)
            }
        }
    }

    /**
     * 저장하려는 키가 이미 점유돼 있는가. 점유 키는 두 갈래로 안다 —
     * DB에 사는 필드는 [universeFieldKeys](같은 세계관·같은 대상, 열 때 비동기 로드),
     * DB 밖 목록(프리셋·기본 필드 템플릿)은 호출부가 [ARG_RESERVED_KEYS]로 준다.
     * 로드가 안 끝났거나 실패했으면(null) 그 갈래는 건너뛴다 — 그 경우 DB 유니크 제약과
     * 호출부의 실패 통보가 마지막 빗장이라 무통보 유실은 아니다.
     */
    private fun isKeyTaken(key: String): Boolean =
        universeFieldKeys?.contains(key) == true ||
            arguments?.getStringArrayList(ARG_RESERVED_KEYS)?.contains(key) == true

    /**
     * 결과를 FragmentResult로 건넨다 (R-65) — 호스트가 인스턴스에 꽂는 콜백 `var`는 회전이
     * 지우지만, 이 길은 프래그먼트 매니저가 결과를 들고 있다가 **다시 선** 호스트에 준다.
     * 거부(키 중복 등)는 전달 전 [saveField]에서 끝난다 — 전달 뒤에는 다이얼로그가 닫혀
     * 입력을 되살릴 길이 없다.
     */
    private fun deliverResult(field: FieldDefinition) {
        if (!isAdded) return
        setFragmentResult(RESULT_KEY, bundleOf(
            RESULT_FIELD_JSON to Gson().toJson(field),
            RESULT_INITIAL_VALUES to stagedInitialValues,
            // 전역 기본 필드(B-119)는 config가 아니라 **별도 표**를 건드리는 조작이라
            // 필드 JSON에 담기지 않는다. 스위치 상태를 그대로 넘기고, 승격·해제는
            // 저장 뒤 호출부가 저장소를 통해 한다.
            // 스위치를 열지 않은 호출부는 늘 false라 아무 일도 일어나지 않는다.
            RESULT_DEFAULT_FIELD to stagedDefaultField,
            RESULT_COLOR_SLOTS to stagedColorSlots?.let { Gson().toJson(it) },
            RESULT_TEMPLATE_COLOR_SLOTS to stagedTemplateColorSlots?.let { Gson().toJson(it) }
        ))
    }

    /** 비동기 경로의 저장 완결 처리: 결과를 건네고 다이얼로그를 닫는다. */
    private fun completeSave(field: FieldDefinition) {
        deliverResult(field)
        dismissAllowingStateLoss()
    }

    private fun setSaveButtonEnabled(enabled: Boolean) {
        (dialog as? AlertDialog)?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = enabled
    }

    /** 등급 표 문제 → 화면 문구 (B-69) — 등급 체계 편집(U-1)과 공유하는 공용 매퍼를 쓴다. */
    private fun gradeProblemMessage(problem: com.novelcharacter.app.util.GradeTable.Problem): String =
        com.novelcharacter.app.ui.common.gradeProblemMessage(requireContext(), problem)

    private fun buildConfig(binding: DialogFieldEditBinding, type: FieldType): String {
        val config = mutableMapOf<String, Any>()

        // 필수 강도는 **항상 적는다** (B-90). 적지 않으면 그 필드는 계속
        // [RequiredEnforcement.legacyDefaultFor]에 걸려, 화면에서 고른 값과 실제 동작이 갈린다.
        config[RequiredEnforcement.CONFIG_KEY] =
            (if (binding.switchRequiredBlocksSave.isChecked) RequiredEnforcement.BLOCK
            else RequiredEnforcement.NOTIFY).key

        // Display format (TEXT, MULTI_TEXT only)
        if (type == FieldType.TEXT || type == FieldType.MULTI_TEXT) {
            val formats = DisplayFormat.entries
            val selectedFormat = formats[binding.spinnerDisplayFormat.selectedItemPosition]
            if (selectedFormat != DisplayFormat.PLAIN) {
                config["displayFormat"] = selectedFormat.key
            }
        }

        // 서술형 여부 (TEXT 전용). AUTO는 키를 쓰지 않는다 — 기본값과 명시적 자동을 구분할 이유가 없다.
        if (NarrativeMode.isEligibleType(type)) {
            val mode = NarrativeMode.entries[binding.spinnerNarrativeMode.selectedItemPosition]
            if (mode != NarrativeMode.AUTO) config["narrativeMode"] = mode.key
        }

        when (type) {
            FieldType.SELECT -> {
                val optionsText = binding.editSelectOptions.text.toString().trim()
                if (optionsText.isNotEmpty()) {
                    config["options"] = MultiValueInput.parse(optionsText)
                }
            }
            FieldType.GRADE -> {
                // B-69: 화면의 행이 곧 등급 표 전부다. 종전의 "C/B/A/S 밖 키 보존"은 화면이
                // 그 키들을 보여 주지 못하던 시절의 보호막이었다 — 이제 전부 행으로 보이므로
                // 행을 지운 것은 의도된 삭제다. 검증은 saveField가 이미 마쳤다(문제 시 여기 안 온다).
                val outcome = com.novelcharacter.app.util.GradeTable.build(
                    gradeRows.map { it.editLabel.text.toString() to it.editValue.text.toString() }
                )
                config["grades"] = outcome.grades
                config["allowNegative"] = binding.switchAllowNegative.isChecked
                // 체계 참조 (U-1) — 실효 표(grades)와 함께 참조·재정의를 기록한다. 재정의는
                // 체계 기본과 다른 숫자만 남는다(GradeSystemRef가 규칙의 단일 소스).
                selectedGradeSystem?.let { system ->
                    val defaults = com.novelcharacter.app.data.model.GradeSystemRef
                        .gradesFromJson(system.gradesJson)
                    val overrides = com.novelcharacter.app.data.model.GradeSystemRef
                        .deriveOverrides(outcome.grades, defaults)
                    config[com.novelcharacter.app.data.model.GradeSystemRef.CONFIG_KEY] = system.code
                    if (overrides.isNotEmpty()) {
                        config[com.novelcharacter.app.data.model.GradeSystemRef.OVERRIDES_KEY] = overrides
                    }
                }
            }
            FieldType.CALCULATED -> {
                val formula = binding.editFormula.text.toString().trim()
                if (formula.isNotEmpty()) {
                    config["formula"] = formula
                }
            }
            FieldType.BODY_SIZE -> {
                // separator는 구조화 입력 설정에서 사용자가 지정 (기본값 "-")
                if (!binding.switchStructuredInput.isChecked) {
                    config["separator"] = binding.editStructuredSeparator.text.toString().ifEmpty { "-" }
                }
                // 체형 분석 설정은 아래에서 applyToConfig로 추가
            }
            else -> {}
        }

        // Semantic role (CALCULATED 제외)
        if (type != FieldType.CALCULATED) {
            // 섹션이 감춰진 종류에서는 어댑터가 없어 위치가 INVALID_POSITION(-1)이라 null로 떨어진다.
            val rolePos = binding.spinnerSemanticRole.selectedItemPosition
            val role = if (rolePos > 0 && rolePos - 1 < semanticRoleOptions.size)
                semanticRoleOptions[rolePos - 1] else null
            if (role != null) {
                config["semanticRole"] = role.key
                // AGE 역할이면 연동 규칙 저장
                if (role == SemanticRole.DEATH_YEAR) {
                    // **켬도 적는다** — 기본값과 같아도 적어 두면 사용자가 한 번 손댄 필드와
                    // 손대지 않은 필드가 같은 글자를 든다(읽는 쪽은 부재도 켬으로 읽는다).
                    config[com.novelcharacter.app.util.DeathWhileAliveLink.CONFIG_KEY] =
                        deathWhileAliveSwitch?.isChecked ?: true
                }
                if (role == SemanticRole.AGE) {
                    val rulePos = linkageRuleSpinner?.selectedItemPosition ?: 0
                    config["linkageRule"] = if (rulePos == 1) StandardYearLink.RULE_BIRTH_ANCHOR else StandardYearLink.RULE_AGE_ANCHOR
                }
                // ALIVE 역할이면 aliveValue/deadValue 자동 매핑
                if (role == SemanticRole.ALIVE) {
                    val options = config["options"] as? List<*>
                    if (options != null && options.size >= 2) {
                        config["aliveValue"] = existingAliveValue ?: options[0].toString()
                        config["deadValue"] = existingDeadValue ?: options[1].toString()
                    } else {
                        // 옵션이 부족하더라도 기존 값이 있으면 보존
                        existingAliveValue?.let { config["aliveValue"] = it }
                        existingDeadValue?.let { config["deadValue"] = it }
                    }
                }
            }
        }

        // 구조화 입력 (TEXT/BODY_SIZE)
        if (type == FieldType.TEXT || type == FieldType.BODY_SIZE) {
            val structuredEnabled = binding.switchStructuredInput.isChecked
            if (structuredEnabled && structuredPartRows.isNotEmpty()) {
                val parts = structuredPartRows.map { row ->
                    val inputType = if (row.spinnerInputType.selectedItemPosition == 1) "number" else "text"
                    StructuredInputConfig.Part(
                        label = row.editLabel.text.toString().trim(),
                        suffix = row.editSuffix.text.toString().trim(),
                        inputType = inputType
                    )
                }.filter { it.label.isNotEmpty() }
                val structuredConfig = StructuredInputConfig(
                    enabled = true,
                    separator = binding.editStructuredSeparator.text.toString().ifEmpty { "-" },
                    parts = parts
                )
                // 상위 % 설정 (구조화 입력 경로에서도)
                if (type == FieldType.BODY_SIZE && binding.switchPercentileEnabled.isChecked) {
                    val scopes = mutableListOf<String>()
                    if (binding.checkPercentileNovel.isChecked) scopes.add("novel")
                    if (binding.checkPercentileUniverse.isChecked) scopes.add("universe")
                    config["percentile"] = mapOf("enabled" to true, "scopes" to scopes)
                }
                val configJson = Gson().toJson(config)
                val withStructured = StructuredInputConfig.applyToConfig(configJson, structuredConfig)
                val statsConfig = collectStatsConfig(binding, type)
                val withStats = FieldStatsConfig.applyToConfig(withStructured, statsConfig)
                // 구조화 입력 경로에서도 Random config 적용
                val withRandom = if (type in listOf(FieldType.NUMBER, FieldType.SELECT, FieldType.GRADE)) {
                    com.novelcharacter.app.data.model.RandomConfig.applyToConfig(withStats, collectRandomConfig(binding, type))
                } else withStats
                val withBody = if (type == FieldType.BODY_SIZE) {
                    BodyAnalysisConfig.applyToConfig(withRandom, collectBodyAnalysisConfig(binding))
                } else withRandom
                return applySharedConfig(binding, type, withBody)
            }
        }

        // 상위 % 설정 (NUMBER, CALCULATED, BODY_SIZE, GRADE)
        if (type == FieldType.NUMBER || type == FieldType.CALCULATED || type == FieldType.BODY_SIZE || type == FieldType.GRADE) {
            if (binding.switchPercentileEnabled.isChecked) {
                val scopes = mutableListOf<String>()
                if (binding.checkPercentileNovel.isChecked) scopes.add("novel")
                if (binding.checkPercentileUniverse.isChecked) scopes.add("universe")
                config["percentile"] = mapOf("enabled" to true, "scopes" to scopes)
            }
        }

        // Stats config (모든 타입 지원)
        val statsConfig = collectStatsConfig(binding, type)
        val configJson = Gson().toJson(config).let { base ->
            if (type == FieldType.COLOR) org.json.JSONObject(base).also { colorSettings.read().writeTo(it) }.toString()
            else base
        }
        val withStats = FieldStatsConfig.applyToConfig(configJson, statsConfig)
        // Random config (NUMBER, SELECT, GRADE)
        val withRandom = if (type == FieldType.NUMBER || type == FieldType.SELECT || type == FieldType.GRADE) {
            com.novelcharacter.app.data.model.RandomConfig.applyToConfig(withStats, collectRandomConfig(binding, type))
        } else withStats
        val withBody = if (type == FieldType.BODY_SIZE) {
            BodyAnalysisConfig.applyToConfig(withRandom, collectBodyAnalysisConfig(binding))
        } else withRandom
        return applySharedConfig(binding, type, withBody)
    }

    /**
     * [buildConfig]의 **두 출구가 공유하는 꼬리** — 종류와 무관하게 언제나 지나는 후처리다.
     *
     * ## 왜 함수 하나로 모았는가 (B-131)
     *
     * 종전에는 이 꼬리가 **두 자리에 각각 손으로 적혀 있었고, 한쪽에만 한 줄이 빠져 있었다.**
     * [applyDuelGradeConfig]가 구조화 입력 출구에만 걸려 있었는데 그 출구는
     * `type == TEXT || BODY_SIZE` 안쪽이고 그 함수 자신은 `type == GRADE`를 요구한다 —
     * **GRADE 필드에서 한 번도 실행되지 않았다.** 대결 등급 산정을 켜고 컷을 세워도 저장되지
     * 않았고, `buildConfig`는 config를 빈 맵에서 새로 지어 행 전체를 갈아 끼우므로
     * **이미 저장돼 있던 약속까지 다음 저장에 함께 사라졌다.** 그 함수의 KDoc은 그동안
     * *"두 출구가 공유한다"*고 적고 있었다(주석이 사실이 아니었던 자리다).
     *
     * **고침을 "빠진 한 줄을 더하는 것"으로 하지 않은 이유가 이것이다.** 그러면 다음에 후처리가
     * 하나 늘 때 같은 사고가 그대로 다시 난다 — 두 벌로 적는 구조가 원인이고, 빠진 줄은 증상이다.
     * 이제 출구는 둘이어도 **꼬리는 하나**라 새 후처리는 여기 한 자리에만 붙는다.
     *
     * 순서는 종전 그대로다(입력 방식 → 카드 표시 → 설명·AI → 대결 등급). 각 단계가 config의
     * 자기 키만 수술적으로 고치므로 순서가 결과를 바꾸지는 않지만, 바꿀 이유도 없다.
     */
    private fun applySharedConfig(
        binding: DialogFieldEditBinding,
        type: FieldType,
        configJson: String
    ): String = applyDuelGradeConfig(
        binding, type,
        applyAiAndDescriptionConfig(
            binding, applyCardDisplayConfig(binding, applyInputModeConfig(binding, configJson))
        )
    )

    /**
     * 대결 등급 산정을 config에 기록한다 (B-113) — [applySharedConfig]가 부르는 마지막 단계다.
     *
     * 저장 직전에 컷을 **최종 등급 표에 다시 맞춘다.** 슬라이더는 등급 행의 글자 편집까지
     * 좇지 않으므로, 사용자가 라벨을 고쳐 놓고 바로 저장하면 컷이 유령 라벨을 가리킨 채
     * 저장될 수 있다 — 그러면 반영 직전 재검증이 막고, 사용자가 한 것은 이름 바꾸기뿐인데
     * 기능이 죽는다. 여기서 맞추면 **저장된 config는 언제나 검증을 통과한다.**
     *
     * 꺼져 있으면 키를 걷어낸다([DuelGradeRef.remove]) — 끈 것을 남겨 두면 다음에 켤 때
     * 옛 축이 되살아나고, 그 축은 그사이 지워졌을 수 있다.
     */
    private fun applyDuelGradeConfig(
        binding: DialogFieldEditBinding,
        type: FieldType,
        configJson: String
    ): String {
        val eligible = type == FieldType.GRADE && universeId != 0L &&
            currentEntityType() == FieldDefinition.ENTITY_CHARACTER
        if (!eligible || !binding.switchDuelGrade.isChecked) {
            return com.novelcharacter.app.data.model.DuelGradeRef.remove(configJson)
        }
        // **집을 수 없을 때는 지우지 않고 그대로 싣는다.**
        //
        // 축을 못 집는 경우는 둘이다 — 목록 조회가 실패했거나(위 `catch`가 삼킨다) 가리키던
        // 축이 지워졌거나. 어느 쪽이든 **사용자가 끈 것이 아니다.** 여기서 키를 지우면
        // *필드 이름만 고치고 저장해도* 세워 둔 컷이 말없이 사라진다(개발 의도 2번 — 어떤
        // 경우에도 데이터가 말없이 유실되지 않는다). 지워진 축은 휴지통에서 되살아날 수 있고,
        // 그때 컷이 남아 있으면 그대로 다시 들어맞는다. **끄는 것은 스위치가 하는 일이다.**
        // 등급이 둘 미만일 때도 같다 — 나눌 경계가 없다는 것은 컷을 버릴 이유가 아니다.
        val axis = selectedDuelAxis(binding)
        val labels = currentGradeLabels()
        if (axis == null || labels.size < 2) return keepStoredDuelGrade(configJson)
        val reconciled = com.novelcharacter.app.util.DuelGradeAssign.reconcile(
            duelGradeCuts.ifEmpty { com.novelcharacter.app.util.DuelGradeAssign.evenCuts(labels) },
            duelGradeLabels.ifEmpty { labels },
            labels
        )
        return com.novelcharacter.app.data.model.DuelGradeRef.write(
            configJson,
            com.novelcharacter.app.data.model.DuelGradeRef.Spec(
                axisCode = axis.code,
                cuts = reconciled.cuts,
                lastApplied = duelGradeLastApplied
            )
        )
    }

    /**
     * 저장된 대결 등급 산정 약속을 **그대로 옮겨 싣는다** — 화면이 그것을 판정할 수 없을 때.
     *
     * 새 필드거나 원래도 없었으면 걷어낸 결과와 같다(넣을 것이 없다).
     */
    private fun keepStoredDuelGrade(configJson: String): String {
        val stored = existingField?.config
            ?.let { com.novelcharacter.app.data.model.DuelGradeRef.fromConfig(it) }
            ?: return com.novelcharacter.app.data.model.DuelGradeRef.remove(configJson)
        return com.novelcharacter.app.data.model.DuelGradeRef.write(configJson, stored)
    }

    /**
     * 필드 설명(A-2)과 AI 추천 토글(A-1)을 config에 기록 — [applySharedConfig]의 한 단계다.
     * 사건 필드는 설정이 노출되지 않고 스피너 기본 선택(전부)이 유지되므로 키가 남지 않는다(R-24).
     */
    private fun applyAiAndDescriptionConfig(binding: DialogFieldEditBinding, configJson: String): String {
        val withDescription = com.novelcharacter.app.data.model.FieldDescription.applyToConfig(
            configJson, binding.editFieldDescription.text?.toString().orEmpty()
        )
        val withSuggest = com.novelcharacter.app.data.model.FieldAiPolicy.applyMode(
            withDescription,
            com.novelcharacter.app.data.model.FieldAiPolicy.SuggestMode.entries
                .getOrElse(binding.spinnerAiSuggest.selectedItemPosition) {
                    com.novelcharacter.app.data.model.FieldAiPolicy.SuggestMode.DEFAULT
                }
        )
        return com.novelcharacter.app.data.model.FieldAiPolicy.applyImageTagVocabToConfig(
            withSuggest, binding.switchImageTagVocab.isChecked
        )
    }

    /**
     * 목록 카드 표시 여부를 config "cardDisplay"에 기록 (B-5).
     * 스위치를 노출하지 않는 캐릭터 필드는 기본값(표시)이 그대로 들어가고,
     * `applyToConfig`가 기본값일 때 키를 남기지 않으므로 config가 부풀지 않는다.
     */
    private fun applyCardDisplayConfig(binding: DialogFieldEditBinding, configJson: String): String {
        return com.novelcharacter.app.data.model.CardDisplayConfig.applyToConfig(
            configJson,
            com.novelcharacter.app.data.model.CardDisplayConfig(binding.switchCardDisplay.isChecked)
        )
    }

    /**
     * 입력 모드(제안/자유/제한)를 config `"valueLibrary"`에 기록한다.
     *
     * **성립하지 않는 종류에서는 키를 남기지 않는다** — 기본값(`MODE_SUGGEST`)을 넘기면
     * `applyToConfig`가 키를 걷어낸다. 남겨 두면 소비처 없는 '제한'이 config에 잠들어
     * 있다가 종류를 되돌리는 순간 되살아난다(`applyDuelGradeConfig`가 세운 관례 그대로).
     */
    private fun applyInputModeConfig(binding: DialogFieldEditBinding, configJson: String): String {
        val config = if (fieldLibrarySupported(binding)) {
            val modes = com.novelcharacter.app.data.model.FieldValueLibraryConfig.MODES
            com.novelcharacter.app.data.model.FieldValueLibraryConfig(
                modes.getOrElse(binding.spinnerInputMode.selectedItemPosition) { modes[0] }
            )
        } else {
            com.novelcharacter.app.data.model.FieldValueLibraryConfig()
        }
        return com.novelcharacter.app.data.model.FieldValueLibraryConfig.applyToConfig(configJson, config)
    }

    private fun collectStatsConfig(binding: DialogFieldEditBinding, type: FieldType): FieldStatsConfig {
        val enabled = binding.switchStatsEnabled.isChecked

        // **행이 든 목록으로 읽는다** — 지금 타입의 목록으로 위치를 읽으면, 타입을 바꾼 뒤
        // 저장할 때 화면이 적은 것과 다른 분석 방법이 조용히 들어간다(위 [AnalysisRow]).
        // 행의 방법이 지금 타입에서 허용되지 않으면 그 타입의 첫 방법으로 접는다 —
        // 없는 방법을 저장하면 통계가 그 항목을 읽지 못한다.
        val allowedTypes = FieldStatsConfig.StatsType.forFieldType(type)
        val analyses = analysisRows.map { row ->
            val chartTypes = FieldStatsConfig.ChartType.entries
            val picked = row.allowedTypes.getOrNull(row.spinnerType.selectedItemPosition)
            FieldStatsConfig.AnalysisEntry(
                type = picked?.takeIf { it in allowedTypes } ?: allowedTypes.first(),
                chart = chartTypes[row.spinnerChart.selectedItemPosition],
                limit = row.editLimit.text.toString().toIntOrNull() ?: 10
            )
        }.ifEmpty { listOf(FieldStatsConfig.AnalysisEntry()) }

        val binning = if (type == FieldType.NUMBER) {
            val mode = if (binding.spinnerBinningMode.selectedItemPosition == 1) "custom" else "auto"
            val ranges = if (mode == "custom") {
                binRangeRows.mapNotNull { row ->
                    val text = row.editRange.text.toString().trim()
                    text.ifEmpty { null }
                }
            } else emptyList()
            if (mode == "custom" && ranges.isNotEmpty()) {
                FieldStatsConfig.BinningConfig(mode, ranges)
            } else null
        } else null

        val statsGroupBy = when (binding.spinnerStatsGroupBy.selectedItemPosition) {
            1 -> "category"
            2 -> "both"
            else -> "value"
        }

        // valueLabels/valueCategories는 값 데이터 라이브러리가 단일 소스 — config에는 더 이상 쓰지 않는다.
        // (구버전 엑셀의 config는 임포트 시 라이브러리로 자동 이관됨)
        return FieldStatsConfig(enabled, analyses, binning, emptyMap(), emptyMap(), statsGroupBy)
    }

    companion object {
        const val RESULT_KEY = "field_edit_result"
        const val RESULT_FIELD_JSON = "field_json"
        const val RESULT_INITIAL_VALUES = "initial_values"
        /** 저장 시점의 '전역 기본 필드' 스위치 상태 (B-119). 스위치를 열지 않은 호출부는 늘 false다. */
        const val RESULT_DEFAULT_FIELD = "default_field"
        const val RESULT_COLOR_SLOTS = "color_slot_changes"
        const val RESULT_TEMPLATE_COLOR_SLOTS = "template_color_slot_changes"
        private const val ARG_UNIVERSE_ID = "universeId"
        private const val ARG_FIELD_JSON = "fieldJson"
        private const val ARG_ENTITY_TYPE = "entityType"
        private const val ARG_PREFILL_JSON = "prefillJson"
        private const val ARG_ALLOW_DEFAULT_FIELD = "allowDefaultField"
        private const val ARG_RESERVED_KEYS = "reservedKeys"
        private const val ARG_GLOBAL_SCOPE = "globalScope"
        private const val ARG_TEMPLATE_CODE = "templateCode"

        /** 회전 너머로 폼을 나르는 키 — 담는 쪽과 꺼내는 쪽이 이 상수를 쓴다. */
        private const val STATE_FORM_CONFIG = "formConfig"
        private const val STATE_FORM_TYPE = "formType"
        private const val STATE_COLOR_SLOTS = "colorSlotRows"
        private const val STATE_FORM_TAB = "formTab"

        /**
         * AI 추천 경로가 **실제로 있는** 필드 종류 (R-24 — 성립하지 않는 조합의 설정은 안 보인다).
         *
         * 세는 법은 `ai/`에 그 종류의 Suggester가 있는가다:
         * 캐릭터는 `CharacterFieldAiSuggester`, 사건은 `EventFieldAiSuggester`(B-43).
         * **작품은 아직 없다**(확-3 잔여) — 열리면 여기 한 줄을 더한다.
         */
        private val AI_CAPABLE_ENTITY_TYPES = setOf(
            FieldDefinition.ENTITY_CHARACTER,
            FieldDefinition.ENTITY_EVENT
        )

        /**
         * 상위 % 표기를 **실제로 그리는** 종류 (R-24 — 성립하지 않는 조합의 설정은 안 보인다).
         *
         * 세는 법은 `"percentile"` 설정을 읽는 화면이 있는가다 —
         * `CharacterDetailFragment`(캐릭터 상세) 하나뿐이다. 사건·작품 상세는 그 칸을 읽지
         * 않으므로 거기서 스위치를 켜면 **켜지기만 하고 아무 데도 안 나온다.**
         * 그 종류의 상세가 상위 %를 그리게 되면 여기 한 줄을 더한다.
         */
        private val PERCENTILE_CAPABLE_ENTITY_TYPES = setOf(FieldDefinition.ENTITY_CHARACTER)

        /**
         * 🎲 랜덤 생성을 **실제로 그리는** 종류 (R-24).
         *
         * 세는 법은 `RandomConfig.fromConfig(...).enabled`로 🎲 단추를 붙이는 폼이 있는가다 —
         * `DynamicFieldFormBuilder`(캐릭터 편집·보충 탭)뿐이고, 사건·작품 폼은 제 위젯을
         * 따로 그려 그 단추를 붙이지 않는다(AI 추천은 `CharacterFieldAiSuggester`가 같은 설정을
         * 재료로 쓰지만 그것도 캐릭터 축이다).
         */
        private val RANDOM_CAPABLE_ENTITY_TYPES = setOf(FieldDefinition.ENTITY_CHARACTER)

        /** 대결 등급 컷 스테퍼 한 칸 — 목업이 정한 정밀 경로의 눈금이다(B-113). */
        private const val STEP_PERCENT = 0.5

        /**
         * @param allowDefaultField '전역 기본 필드' 스위치를 보일 것인가 (B-119).
         *
         * **기본이 false인 것이 요점이다.** 이 다이얼로그는 필드 관리 말고도 여러 자리에서
         * 열린다 — 프리셋 필드 편집(`universeId = 0`)·사건 편집의 즉석 필드 생성처럼
         * *저장 뒤 저장소를 부르지 않는* 경로가 있다. 거기서 스위치를 보이면 **켜도 아무 일도
         * 일어나지 않는 조작**이 되고, 그것은 조용한 무동작이라 변수 제어(개발 의도 2번)에
         * 어긋난다. 그래서 켜는 쪽이 *"나는 이 결과를 처리한다"*고 밝히게 한다.
         *
         * @param reservedKeys DB 밖 목록(프리셋 필드·기본 필드 템플릿)을 편집하는 호출부의
         *   **점유 키** — 그 목록은 다이얼로그가 스스로 조회할 수 없으므로 호출부가 준다.
         *   편집 대상 자신의 키는 빼고 넘긴다. 인자 번들에 실리므로 회전 뒤 재생성된
         *   다이얼로그에서도 같은 거부가 성립한다(R-65). DB에 사는 필드(universeId != 0)는
         *   넘길 필요 없다 — 다이얼로그가 같은 세계관·같은 대상의 키를 직접 로드한다.
         */
        fun newInstance(
            universeId: Long,
            field: FieldDefinition?,
            entityType: String = FieldDefinition.ENTITY_CHARACTER,
            prefill: FieldDefinition? = null,
            allowDefaultField: Boolean = false,
            reservedKeys: Collection<String>? = null,
            /** 전역 구역(무소속) 필드를 편집하는가 — 점유 키를 그 구역에서 읽는다. */
            globalScope: Boolean = false,
            /** 기본 필드(템플릿) 편집이면 그 코드 — 연결된 필드의 값으로 색 담는 방식을 고른다. */
            templateCode: String? = null
        ): FieldEditDialog {
            return FieldEditDialog().apply {
                arguments = Bundle().apply {
                    putLong(ARG_UNIVERSE_ID, universeId)
                    putBoolean(ARG_ALLOW_DEFAULT_FIELD, allowDefaultField)
                    // 전역 구역 필드는 `universeId`가 null이라 0으로 접혀 오는데, 그 0은
                    // *프리셋 편집*의 0과 뜻이 다르다 — 그 사실을 여기서 밝혀 나른다.
                    if (globalScope) putBoolean(ARG_GLOBAL_SCOPE, true)
                    if (templateCode != null) putString(ARG_TEMPLATE_CODE, templateCode)
                    putString(ARG_ENTITY_TYPE, field?.entityType ?: prefill?.entityType ?: entityType)
                    if (reservedKeys != null) {
                        putStringArrayList(ARG_RESERVED_KEYS, ArrayList(reservedKeys))
                    }
                    if (field != null) {
                        putString(ARG_FIELD_JSON, Gson().toJson(field))
                    } else if (prefill != null) {
                        // 생성 모드를 유지한 채 폼만 채운다 — 값 사전 등록이 살아 있어야 하기 때문이다.
                        putString(ARG_PREFILL_JSON, Gson().toJson(prefill.copy(id = 0)))
                    }
                }
            }
        }
    }
}
