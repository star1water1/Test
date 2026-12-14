package com.novelcharacter.app.ui.supplement

import com.novelcharacter.app.ui.common.novelPickerLabels
import com.novelcharacter.app.ui.common.showLifeDateQuestions
import android.graphics.drawable.GradientDrawable
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.gson.Gson
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.databinding.FragmentSupplementRandomBinding
import com.novelcharacter.app.ui.character.CharacterImageStripController
import com.novelcharacter.app.ui.character.CharacterSaveCoordinator
import com.novelcharacter.app.ui.character.CharacterViewModel
import com.novelcharacter.app.ui.character.DynamicFieldFormBuilder
import com.novelcharacter.app.ui.character.DynamicFieldRenderer
import com.novelcharacter.app.util.CharacterDraftPrefs
import com.novelcharacter.app.util.CharacterFormBase
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.navigateSafe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 랜덤 보충 탭 — 랜덤으로 캐릭터 하나를 뽑아 화면 이동 없이 미리보기 ↔ 인라인 편집을 전환한다.
 *
 * - 뽑기: [RandomPickEngine] (SupplementViewModel 보유) — 3개 모드·셔플백·이전/다음 히스토리.
 * - 미리보기(OFF): 이미지 페이저 + 기본 정보 + 완성도 배지·미흡 칩(감사 연계) + [DynamicFieldRenderer].
 * - 편집(ON): 캐릭터 편집 화면과 동일한 공용 모듈([DynamicFieldFormBuilder]·
 *   [CharacterImageStripController]·[CharacterSaveCoordinator]) — 중복 이름/나이 연동/교차 세계관 검증 포함.
 * - 미저장 가드: 편집 OFF·다시 뽑기·이전/다음·모드 변경·탭 전환·필터 변경·백키 모든 이탈 경로에서
 *   확인 다이얼로그(저장 후 닫기/버리기/계속 편집). 자동저장 옵트인 시 확인 없이 저장.
 */
class RandomSupplementFragment : Fragment(), RandomEditGuard {

    private var _binding: FragmentSupplementRandomBinding? = null
    private val binding get() = _binding!!

    // 호스트 프래그먼트 스코프 공유 — 필터·감사·뽑기 엔진 상태
    private val supplementViewModel: SupplementViewModel by viewModels(ownerProducer = { requireParentFragment() })

    // 캐릭터 데이터·저장 API
    private val characterViewModel: CharacterViewModel by viewModels()

    private val gson = Gson()

    private enum class EditorState { PREVIEW, EDIT }

    private var editorState = EditorState.PREVIEW
    private var hasUnsavedChanges = false
    private var displayedCharacter: Character? = null
    /** 편집 폼을 연 때 저장돼 있던 값 — 저장이 고친 항목만 쓰는 기준(편집 화면과 같다). 적재 전에는 null이다. */
    private var formBase: CharacterFormBase? = null
    /** 이번 저장이 들고 나간 폼의 내용. 저장하는 사이 더 적었는지 견준다. */
    private var savingDraft: CharacterDraftPrefs.Draft? = null
    private var novels: List<Novel> = emptyList()

    // 이벤트 억제 플래그 — 프로그램적 UI 조작이 리스너를 재귀 트리거하지 않도록
    private var suppressSwitchEvents = false
    private var suppressModeChipEvents = false
    private var suppressDirtyTracking = true
    private var novelSpinnerInitialized = false
    // 편집 폼 태그 비동기 적재 완료 여부 — 스피너 도달과 함께 하이드레이션 완료 조건
    private var editTagsLoaded = false
    // 편집 진입 시 프로그램적으로 선택할 스피너 위치 — 초기 콜백(중간 0 포함)을 사용자 변경과 구분
    private var expectedInitialNovelPos = -1

    // 드래프트/회전 상태
    private var suppressDraftSave = false
    private var pendingFieldValues: Bundle? = null
    /** 작품 스피너 콜백의 폼 구성 — 마지막 선택만 살아남는다 (편집 화면과 같은 처방). */
    private val novelFormLauncher = com.novelcharacter.app.util.LatestOnlyLauncher()
    /** 동적 폼이 지어져 채워진 작품 스피너 자리 — 편집 회차마다 [loadNovelsForEdit]가 -1로 되돌린다. */
    private var formNovelPos = -1
    private var pendingEditRestore: Bundle? = null

    // 저장 완료 후 실행할 이탈 동작 (편집 종료·탭 전환 등)
    private var pendingAfterSave: (() -> Unit)? = null

    private lateinit var formBuilder: DynamicFieldFormBuilder
    private lateinit var imageStrip: CharacterImageStripController
    private lateinit var saveCoordinator: CharacterSaveCoordinator
    private lateinit var fieldRenderer: DynamicFieldRenderer
    private lateinit var backCallback: OnBackPressedCallback

    // AI 추천 (A-3) — 진행 다이얼로그 + 편집 하이드레이션 완료 후 결과 표시 예약.
    // 편집 화면(CharacterEditFragment)과 같은 규약이다 — 청크가 둘 이상일 때만 취소를 붙인다.
    private var aiProgressDialog: com.novelcharacter.app.ui.common.TaskProgressDialog.Handle? = null
    // 서술형 일괄만 창을 따로 든다 (B-184) — 필드마다 요청 하나라 *몇 번째를 쓰는 중인가*를
    // 계속 고쳐 써야 하고, 짧은 값·단일 서술형과 문구가 다르다(편집 화면과 같은 구조).
    private var aiBulkProgressDialog: com.novelcharacter.app.ui.common.TaskProgressDialog.Handle? = null
    private var pendingAiResultShow = false
    private var pendingAiNarrativeShow = false
    private var pendingAiNarrativeBulkShow = false

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) imageStrip.importUris(uris)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSupplementRandomBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        setupModules()
        setupControls()
        saveCoordinator.registerResultListeners() // 회전 안전(P1-A)
        showLifeDateQuestions(characterViewModel.lifeDates)

        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                requestExitEditMode()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, backCallback)

        // 편집 중 이탈 가드 등록 (탭 전환·공유 필터 변경 인터셉트)
        (parentFragment as? SupplementFragment)?.editGuard = this

        // 회전 복원: 편집 모드였다면 currentPick 도착 후 편집 상태를 재구성한다
        pendingEditRestore = savedInstanceState?.takeIf { it.getBoolean("randomEditMode", false) }

        observeViewModel()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (editorState == EditorState.EDIT && _binding != null) {
            outState.putBoolean("randomEditMode", true)
            outState.putBoolean("randomDirty", hasUnsavedChanges)
            outState.putLong("displayedCharacterId", displayedCharacter?.id ?: -1L)
            outState.putInt("novelSpinnerPos", binding.spinnerNovel.selectedItemPosition)
            if (::imageStrip.isInitialized) {
                outState.putStringArrayList("imagePaths", ArrayList(imageStrip.paths))
                // "지우기로 했다"와 "대표로 골랐다"도 폼 상태다 (B-170 — 편집 화면과 같은 근거).
                // imagePaths만 싣고 이 둘을 빠뜨리면 *뺐다는 사실*은 살아남고 *지우기로 했다는
                // 사실*·*대표로 골랐다는 사실*만 사라지는 비대칭이 된다 — 뒤엣것은 회전 뒤 저장이
                // DB의 대표 지정을 빈 값으로 덮는 **데이터 유실**이다(개발 의도 2번).
                outState.putStringArrayList(
                    STATE_PENDING_DELETES, ArrayList(imageStrip.pendingDeletes)
                )
                outState.putString(STATE_REPRESENTATIVE, imageStrip.representativePath)
                formBase?.let { outState.putString(STATE_BASE, it.encode()) }
            }
            // 폼이 실제로 적재된 상태였는지도 남긴다 — 적재 전에 회전하면 빈 Bundle이 저장되는데,
            // 복원 쪽이 그것을 "값이 없다"로 읽으면 DB 적재를 건너뛰어 필드값이 전량 삭제된다.
            val fieldValues = Bundle()
            val hydrated = ::formBuilder.isInitialized && formBuilder.fieldDefinitions.isNotEmpty()
            if (::formBuilder.isInitialized) formBuilder.saveStateTo(fieldValues)
            outState.putBundle("fieldValues", fieldValues)
            outState.putBoolean(STATE_FIELDS_HYDRATED, hydrated)
        }
    }

    /** 화면 이탈(앱 백그라운드 등) 시 미저장 변경을 영구 드래프트로 기록 — 편집 화면과 같은 슬롯 공유 */
    override fun onPause() {
        super.onPause()
        if (_binding == null || editorState != EditorState.EDIT || suppressDraftSave || !hasUnsavedChanges) return
        val ctx = context?.applicationContext ?: return
        val id = displayedCharacter?.id ?: return
        CharacterDraftPrefs.save(ctx, id, collectDraft())
    }

    override fun onDestroyView() {
        val host = parentFragment as? SupplementFragment
        if (host?.editGuard === this) host.editGuard = null
        if (::imageStrip.isInitialized) imageStrip.detach()
        aiProgressDialog?.dismiss()
        aiProgressDialog = null
        aiBulkProgressDialog?.dismiss()
        aiBulkProgressDialog = null
        binding.imageViewPager.adapter = null
        super.onDestroyView()
        _binding = null
    }

    // ===== 초기화 =====

    private fun setupModules() {
        fieldRenderer = DynamicFieldRenderer(
            containerGetter = { binding.dynamicFieldsContainer },
            contextGetter = { requireContext() },
            resourcesGetter = { resources },
            getString = { resId -> getString(resId) },
            getStringWithArg = { resId, arg -> getString(resId, arg) }
        )
        // 캐릭터 패널 내부라 이중 테두리를 피하고 섹션(구분선)으로 표시
        fieldRenderer.sectionStyle = DynamicFieldRenderer.SectionStyle.FLAT

        imageStrip = CharacterImageStripController(
            fragment = this,
            recyclerViewGetter = { _binding?.imageRecyclerView },
            navOriginDestId = R.id.supplementFragment,
            onChanged = { markDirty() }
        )

        formBuilder = DynamicFieldFormBuilder(
            containerGetter = { binding.dynamicFormContainer },
            contextGetter = { context },
            scopeGetter = { viewLifecycleOwner.lifecycleScope },
            isAlive = { _binding != null && isAdded },
            fragmentManagerGetter = { if (isAdded) childFragmentManager else null },
            viewModel = characterViewModel,
            onFieldChanged = { markDirty() }
        )
        // ✨ 필드별 AI 진입 (A-3) — 편집 화면과 같은 분기(서술형/짧은 값), 같은 컨텍스트 조립기.
        // 핸들러를 설정하면 폼 빌더가 편집 가능 필드에 ✨을 자동으로 붙인다.
        formBuilder.colorImages = { imageStrip.paths.toList() }
        formBuilder.aiSuggestHandler = { field ->
            val targetId = displayedCharacter?.id ?: -1L
            if (com.novelcharacter.app.data.model.NarrativeMode.isNarrative(field)) {
                com.novelcharacter.app.ui.character.NarrativeWriteSheet.show(
                    this, field, targetId, formBuilder, characterViewModel,
                    imageStrip.paths.toList(), imageStrip.representativePath
                ) { buildAiContext() }
            } else {
                com.novelcharacter.app.ui.character.AiFieldSuggestSheet.showForField(
                    this, field, formBuilder, characterViewModel, targetId,
                    imageStrip.paths.toList(), imageStrip.representativePath
                ) { buildAiContext() }
            }
        }

        saveCoordinator = CharacterSaveCoordinator(
            fragment = this,
            viewModel = characterViewModel,
            checkDuplicates = true,
            host = object : CharacterSaveCoordinator.Host {
                override fun snapshot(): CharacterSaveCoordinator.FormSnapshot {
                    savingDraft = formContent()
                    return CharacterSaveCoordinator.FormSnapshot(
                        name = binding.editName.text.toString(),
                        firstName = binding.editFirstName.text.toString(),
                        lastName = binding.editLastName.text.toString(),
                        anotherName = binding.editAnotherName.text.toString(),
                        tags = binding.editTags.text.toString(),
                        memo = binding.editMemo.text.toString(),
                        novelId = selectedNovelIdFromSpinner(),
                        imagePaths = imageStrip.paths.toList(),
                        representativeImagePath = imageStrip.representativePath
                    )
                }

                override fun collectFieldValues(characterId: Long) = formBuilder.collectFieldValues(characterId)
                override fun colorNamesForSave() = formBuilder.colorNamesForSave()
                override fun ownerColorsForSave() = formBuilder.ownerColorsForSave()
                override fun coveredFieldDefinitionIds() = formBuilder.coveredFieldDefinitionIds()
                override fun validateRequiredFields() = formBuilder.validateRequiredFields()
                override fun emptyRequiredNoticeCount() = formBuilder.emptyRequiredNoticeCount()
                override fun editingCharacterId() = displayedCharacter?.id ?: -1L
                override fun existingCharacter() = displayedCharacter
                override fun openedForm() = formBase.takeIf { editorState == EditorState.EDIT && isEditFormHydrated() }
                override fun fieldEdits() = formBuilder.fieldEdits()

                override fun onSavingChanged(saving: Boolean) {
                    val b = _binding ?: return
                    b.btnSaveInline.isEnabled = !saving && isEditFormHydrated()
                    b.btnReroll.isEnabled = !saving
                    b.switchEditMode.isEnabled = !saving && displayedCharacter != null
                    if (saving) {
                        b.btnPickBack.isEnabled = false
                        b.btnPickForward.isEnabled = false
                    } else {
                        updatePickButtons()
                    }
                }

                override fun onSaved(savedCharacterId: Long) {
                    clearDraft()
                    hasUnsavedChanges = false
                    // 저장 후의 새 변경은 다시 드래프트로 보호되어야 한다
                    suppressDraftSave = false
                    viewLifecycleOwner.lifecycleScope.launch {
                        // 중복 다이얼로그(새로 만들기/기존에 덮어쓰기)로 저장 대상 id가 바뀌었을 수 있다
                        val fresh = characterViewModel.getCharacterByIdSuspend(savedCharacterId)
                        val sameCharacter = displayedCharacter?.id == savedCharacterId
                        if (fresh != null) displayedCharacter = fresh
                        // 감사·풀 리로드 — 완성도 배지·미흡 칩·양 탭 데이터 갱신
                        val ctx = context
                        if (ctx != null) {
                            supplementViewModel.loadData(SupplementCriteria.load(ctx))
                        }
                        val after = pendingAfterSave
                        pendingAfterSave = null
                        // 편집을 이어 가면 폼도 저장된 값에서 다시 시작한다 — 나이·출생 연동과 다른 곳의
                        // 수정이 화면에 없는 값을 남겼을 수 있다.
                        if (after != null) after() else if (fresh != null) refreshEditForm(fresh, sameCharacter)
                    }
                }

                override fun onSaveAborted() {
                    // 이탈 가드가 걸어둔 예약 동작 해제 — 남겨두면 사용자가 저장을 취소하고
                    // 계속 편집하다 나중에 저장했을 때 이전 이탈 동작(리롤·탭 전환 등)이 실행된다
                    pendingAfterSave = null
                }

                // 이 화면도 **같은 공용 컨트롤러**가 [앱에서 삭제] 선택지를 띄운다(B-107 D7).
                // 종전에는 이 둘을 안 잇고 인터페이스의 기본 구현(빈 목록)에 기대 있어서,
                // 사용자가 고른 삭제가 저장 시점에 조용히 버려졌다 — 못 지웠다는 고지도 없어
                // 사용자는 지운 줄 알고 나갔다. 편집 화면과 같은 쌍으로 잇는다.
                override fun pendingImageDeletes() = imageStrip.pendingDeletes

                override fun onPendingImageDeletesApplied(deleted: Int, protectedCount: Int) {
                    imageStrip.clearPendingDeletes()
                    if (!isAdded) return
                    // 못 지운 것을 조용히 넘기지 않는다 — 사용자는 지웠다고 알고 나간다.
                    val ctx = context ?: return
                    if (protectedCount > 0) {
                        Toast.makeText(
                            ctx,
                            getString(R.string.image_remove_pending_delete_protected, protectedCount),
                            Toast.LENGTH_LONG
                        ).show()
                    } else if (deleted > 0) {
                        Toast.makeText(
                            ctx,
                            getString(R.string.image_remove_pending_delete_done, deleted),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
    }

    private fun setupControls() {
        // 뽑기 옵션(방식 칩·설정) 접기 — 기본 접힘·영속. 핵심 루프(뽑기·편집 스위치)는 상시 노출.
        // 접기는 데이터 상태를 바꾸지 않으므로 편집 가드와 무관하다.
        applyControlsCollapsed(supplementViewModel.isRandomControlsCollapsed)
        binding.btnToggleControls.setOnClickListener {
            val next = !supplementViewModel.isRandomControlsCollapsed
            supplementViewModel.setRandomControlsCollapsed(next)
            applyControlsCollapsed(next)
        }

        syncModeChips()
        binding.modeChipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (suppressModeChipEvents) return@setOnCheckedStateChangeListener
            val newMode = when (checkedIds.firstOrNull()) {
                R.id.chipModeIncomplete -> RandomPickEngine.PickMode.INCOMPLETE_FIRST
                R.id.chipModeLeastRecent -> RandomPickEngine.PickMode.LEAST_RECENT
                else -> RandomPickEngine.PickMode.PURE_RANDOM
            }
            if (newMode == supplementViewModel.randomMode) return@setOnCheckedStateChangeListener
            // AI 실행 중에는 모드 변경도 막는다 (A-3 예방 — 뽑기 이동과 같은 축)
            if (isAiBusy()) {
                syncModeChips()
                if (isAdded) {
                    Toast.makeText(requireContext(), R.string.ai_field_busy_pick_blocked, Toast.LENGTH_SHORT).show()
                }
                return@setOnCheckedStateChangeListener
            }
            if (isBlocking()) {
                // 편집 중 — 칩을 되돌리고 가드 통과 후 적용
                syncModeChips()
                requestLeave {
                    supplementViewModel.setRandomMode(newMode)
                    syncModeChips()
                }
            } else {
                if (editorState == EditorState.EDIT) exitEditMode()
                supplementViewModel.setRandomMode(newMode)
            }
        }

        binding.btnReroll.setOnClickListener { guardedPickAction { supplementViewModel.rerollRandom() } }
        binding.btnPickBack.setOnClickListener { guardedPickAction { supplementViewModel.randomPickBack() } }
        binding.btnPickForward.setOnClickListener { guardedPickAction { supplementViewModel.randomPickForward() } }
        binding.btnRandomSettings.setOnClickListener { showRandomSettingsDialog() }

        binding.switchEditMode.setOnCheckedChangeListener { _, isChecked ->
            if (suppressSwitchEvents) return@setOnCheckedChangeListener
            if (isChecked) {
                if (displayedCharacter == null) {
                    revertSwitch(false)
                } else {
                    enterEditMode()
                }
            } else {
                requestExitEditMode()
            }
        }

        binding.btnSaveInline.setOnClickListener { saveCoordinator.requestSave() }

        // ✨ 전체 추천 (A-3) — 편집 화면의 btnAiSuggest와 같은 진입. 대상 산출 규칙도 같은
        // 단일 소스(bulkTargetsOf)를 시트가 쓰므로 두 화면이 갈리지 않는다.
        binding.btnAiSuggest.setOnClickListener {
            val targetId = displayedCharacter?.id ?: return@setOnClickListener
            com.novelcharacter.app.ui.character.AiFieldSuggestSheet.showForCharacter(
                this, formBuilder, characterViewModel, targetId,
                // 기대치 조정 — AI가 메울 수 있는 미흡은 필드 값뿐 (A-3 §5-1, 변수 제어)
                extraNote = getString(R.string.ai_supplement_scope_note),
                imagePaths = imageStrip.paths.toList(),
                representativePath = imageStrip.representativePath,
                // 서술형 일괄 초안 (B-184) — 편집 화면과 **같은 자리에서** 준다: 서술형이
                // 일괄에서 빠진다는 사실을 사용자가 처음 아는 곳이 그 창의 제외 고지다.
                // **관측 셋(아래 observeAi)이 먼저 서야 넘길 수 있는 인자다** — 없이 넘기면
                // 유료 실행이 끝나고도 검토 창이 안 뜬다(B-144가 잡은 그 모양).
                onNarrativeBulk = {
                    com.novelcharacter.app.ui.character.NarrativeBulkSheet.show(
                        this, formBuilder, characterViewModel, targetId,
                        imageStrip.paths.toList(), imageStrip.representativePath
                    ) { buildAiContext() }
                }
            ) { buildAiContext() }
        }

        binding.btnAddImage.setOnClickListener { imagePickerLauncher.launch("image/*") }
        imageStrip.attach()

        binding.btnGoDetail.setOnClickListener {
            val id = displayedCharacter?.id ?: return@setOnClickListener
            val bundle = Bundle().apply { putLong("characterId", id) }
            findNavController().navigateSafe(R.id.supplementFragment, R.id.characterDetailFragment, bundle)
        }

        binding.btnClearFilter.setOnClickListener {
            (parentFragment as? SupplementFragment)?.clearFilters()
        }

        // 기본 필드 변경 추적
        val watcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                markDirty()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
        binding.editName.addTextChangedListener(watcher)
        binding.editFirstName.addTextChangedListener(watcher)
        binding.editLastName.addTextChangedListener(watcher)
        binding.editAnotherName.addTextChangedListener(watcher)
        binding.editTags.addTextChangedListener(watcher)
        binding.editMemo.addTextChangedListener(watcher)
    }

    private fun applyControlsCollapsed(collapsed: Boolean) {
        val b = _binding ?: return
        b.controlDetail.visibility = if (collapsed) View.GONE else View.VISIBLE
        b.btnToggleControls.rotation = if (collapsed) 180f else 0f
    }

    private fun observeViewModel() {
        supplementViewModel.currentPick.observe(viewLifecycleOwner) { pick ->
            // 회전 복원: 편집하던 캐릭터가 다시 도착하면 편집 상태 재구성
            val restore = pendingEditRestore
            if (restore != null && pick != null && pick.id == restore.getLong("displayedCharacterId", -1L)) {
                pendingEditRestore = null
                displayedCharacter = pick
                enterEditMode(savedState = restore)
                updatePickButtons()
                return@observe
            }

            if (editorState == EditorState.EDIT) {
                // 편집 중 리로드(저장 등) — 같은 캐릭터면 참조만 갱신하고 폼은 건드리지 않는다
                if (pick != null && pick.id == displayedCharacter?.id) displayedCharacter = pick
                return@observe
            }

            displayedCharacter = pick
            binding.switchEditMode.isEnabled = pick != null && !saveCoordinator.isSaving
            if (pick == null) showEmptyState() else renderPreview(pick)
            updatePickButtons()
        }

        supplementViewModel.randomNotice.observe(viewLifecycleOwner) { notice ->
            notice ?: return@observe
            val msgRes = when (notice) {
                SupplementViewModel.RandomNotice.CYCLE_COMPLETE -> R.string.random_cycle_complete
                SupplementViewModel.RandomNotice.FELL_BACK_TO_FULL_POOL -> R.string.random_mode_incomplete_empty
                SupplementViewModel.RandomNotice.PICK_OUTSIDE_FILTER -> R.string.random_pick_outside_filter
                SupplementViewModel.RandomNotice.CURRENT_DELETED -> R.string.random_character_deleted
            }
            if (isAdded) Toast.makeText(requireContext(), msgRes, Toast.LENGTH_SHORT).show()
            supplementViewModel.clearRandomNotice()
        }

        observeAi()
    }

    // ===== AI 추천 관측 (A-3) — 실행은 VM(회전 생존), 표시 전에 캐릭터 일치를 검증한다 =====

    private fun observeAi() {
        characterViewModel.aiSuggestRunning.observe(viewLifecycleOwner) { running ->
            updateAiProgress((running == true && characterViewModel.aiSuggestResult.value == null) ||
                characterViewModel.aiNarrativeRunning.value == true)
        }
        characterViewModel.aiSuggestProgress.observe(viewLifecycleOwner) { (done, total) ->
            if (total > 0) aiProgressDialog?.update(done, total)
        }
        characterViewModel.aiNarrativeRunning.observe(viewLifecycleOwner) { running ->
            updateAiProgress(running == true || (characterViewModel.aiSuggestRunning.value == true &&
                characterViewModel.aiSuggestResult.value == null))
        }
        characterViewModel.aiSuggestResult.observe(viewLifecycleOwner) { run ->
            if (run != null) maybeShowAiResult(run)
        }
        characterViewModel.aiNarrativeResult.observe(viewLifecycleOwner) { run ->
            if (run == null) return@observe
            // 서술형도 같은 가드 — 편집 모드가 아닐 때 숨은 폼에 기입하면 재진입 시 폼이 DB에서
            // 재구성되며 유료 응답이 조용히 사라진다. 뽑기는 실행 중 잠기므로 캐릭터는 그대로다.
            if (editorState == EditorState.EDIT) {
                // **폼이 아직 안 섰으면 미룬다** (R-38) — 회전이면 관측이 다시 붙으며 같은
                // 회차가 곧바로 재전달되는데, 그 시점의 폼은 비어 있어 검토 창이 전 항목을
                // *"필드가 사라졌다"*로 읽고 결제된 초안을 버린다. 꺼내는 자리는 아래
                // [maybeFinishEditHydration] — 그 함수가 이미 이 부류를 꺼내고 있다.
                if (!isEditFormHydrated()) {
                    pendingAiNarrativeShow = true
                    return@observe
                }
                com.novelcharacter.app.ui.character.NarrativeWriteSheet.showResult(
                    this, formBuilder, characterViewModel, run, displayedCharacter?.id ?: -1L
                ) { id -> formBuilder.fieldDefinitions.firstOrNull { it.id == id } }
            } else {
                offerReturnToEdit(
                    onReturn = { pendingAiNarrativeShow = true },
                    onDiscard = { characterViewModel.clearAiNarrativeResult() }
                )
            }
        }

        // 서술형 일괄 초안 (B-184) — 진행 표시가 다른 경로와 다르다: 필드마다 요청 하나라
        // 몇 번째를 쓰는 중인지 보이지 않으면 멈춘 것으로 읽힌다(편집 화면과 같은 문구).
        characterViewModel.aiNarrativeBulkRunning.observe(viewLifecycleOwner) { running ->
            updateAiBulkProgress(running == true)
        }
        characterViewModel.aiNarrativeBulkProgress.observe(viewLifecycleOwner) { (done, total) ->
            if (total > 0) {
                aiBulkProgressDialog?.update(
                    done, total, stage = getString(R.string.ai_narrative_bulk_running, done, total)
                )
            }
        }
        characterViewModel.aiNarrativeBulkResult.observe(viewLifecycleOwner) { run ->
            if (run == null) return@observe
            // 여기 걸린 돈이 가장 크다 — 필드 하나에 요청 하나라 대상 다섯이면 응답 다섯이
            // 이 한 값에 들어 있다(R-38). 그래서 단일 서술형과 **같은 가드**를 쓴다:
            // 편집 모드가 아니면 숨은 폼에 기입하지 않고 돌아갈 길을 준다.
            if (editorState == EditorState.EDIT) {
                // 단일 서술형과 같은 미루기 — 여기 걸린 돈이 더 크다(요청 N건이 한 값에 있다).
                if (!isEditFormHydrated()) {
                    pendingAiNarrativeBulkShow = true
                    return@observe
                }
                com.novelcharacter.app.ui.character.NarrativeBulkSheet.showResult(
                    this, formBuilder, characterViewModel, run, displayedCharacter?.id ?: -1L
                ) { id -> formBuilder.fieldDefinitions.firstOrNull { it.id == id } }
            } else {
                offerReturnToEdit(
                    onReturn = { pendingAiNarrativeBulkShow = true },
                    onDiscard = { characterViewModel.clearAiNarrativeBulkResult() }
                )
            }
        }
    }

    /**
     * 결과가 도착했는데 편집 모드가 아닐 때 — [편집으로 돌아가 검토] / [버리기].
     * 유료 응답을 조용히 버리지도, 숨은 폼에 기입해 재진입 시 증발시키지도 않는다.
     */
    private fun offerReturnToEdit(onReturn: () -> Unit, onDiscard: () -> Unit) {
        val target = displayedCharacter
        if (target == null) {
            onDiscard()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ai_field_suggest_title)
            .setMessage(R.string.ai_result_not_editing)
            .setPositiveButton(R.string.ai_result_return_review) { _, _ ->
                onReturn()
                returnToAiTarget(target)
            }
            .setNegativeButton(R.string.ai_result_discard) { _, _ -> onDiscard() }
            .show()
    }

    /**
     * 짧은 값 추천·서술형 단건이 이 창을 공유한다(동시 실행은 VM이 막는다) — 편집 화면
     * (CharacterEditFragment)과 같은 규약이다. 취소는 짧은 값 추천에만 붙인다 — 서술형
     * 단건은 청크 개념 자체가 없어(요청 하나가 전부) 취소가 막을 '다음 요청'이 원리적으로
     * 없다.
     */
    private fun updateAiProgress(show: Boolean) {
        if (show) {
            if (aiProgressDialog == null && isAdded) {
                val suggestRunning = characterViewModel.aiSuggestRunning.value == true
                aiProgressDialog = com.novelcharacter.app.ui.common.TaskProgressDialog.show(
                    requireContext(),
                    titleRes = R.string.ai_field_suggest_title,
                    total = if (suggestRunning) characterViewModel.aiSuggestProgress.value?.second ?: 0 else 1,
                    stageRes = R.string.ai_field_running,
                    onCancel = if (suggestRunning) ({ characterViewModel.cancelAiSuggestRun() }) else null
                )
            }
        } else {
            aiProgressDialog?.dismiss()
            aiProgressDialog = null
        }
    }

    /**
     * 서술형 일괄 초안의 진행 창 (B-184) — 창을 따로 드는 이유는 **문구가 계속 바뀌기
     * 때문**이다(`n/총`). 공용 창에 실으면 짧은 값·단일 서술형이 함께 도는 동안 서로의
     * 문구를 덮는다. 대상이 둘 이상일 때가 흔한 경로라 여기는 항상 취소를 붙인다.
     */
    private fun updateAiBulkProgress(show: Boolean) {
        if (show) {
            if (aiBulkProgressDialog == null && isAdded) {
                aiBulkProgressDialog = com.novelcharacter.app.ui.common.TaskProgressDialog.show(
                    requireContext(),
                    titleRes = R.string.ai_narrative_bulk_title,
                    total = characterViewModel.aiNarrativeBulkProgress.value?.second ?: 0,
                    stageRes = R.string.ai_narrative_bulk_stage,
                    onCancel = { characterViewModel.cancelAiNarrativeBulkRun() }
                )
            }
        } else {
            aiBulkProgressDialog?.dismiss()
            aiBulkProgressDialog = null
        }
    }

    /**
     * A-3 §5-4 검출 — 요청 도중 캐릭터가 바뀌었으면(회전·프로세스 재생성 등 예방이 닿지 않는
     * 경로) 적용 대신 선택지를 준다. 유료 응답을 조용히 버리는 것도, 조용히 남의 캐릭터에
     * 기입하는 것도 둘 다 금지다.
     */
    private fun maybeShowAiResult(run: CharacterViewModel.AiSuggestRun) {
        val current = displayedCharacter
        if (editorState == EditorState.EDIT && current != null && current.id == run.targetCharacterId) {
            com.novelcharacter.app.ui.character.AiFieldSuggestSheet.showResult(
                this, formBuilder, characterViewModel, run
            ) { buildAiContext() }
            return
        }
        // 같은 캐릭터인데 편집 모드만 꺼진 경우 — "캐릭터가 다르다"는 거짓 문구를 쓰지 않는다
        if (current != null && current.id == run.targetCharacterId) {
            offerReturnToEdit(
                onReturn = { pendingAiResultShow = true },
                onDiscard = { characterViewModel.clearAiSuggestResult() }
            )
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val target = characterViewModel.getCharacterByIdSuspend(run.targetCharacterId)
            if (_binding == null || !isAdded) return@launch
            if (target == null) {
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(R.string.ai_field_suggest_title)
                    .setMessage(R.string.ai_result_target_deleted)
                    .setPositiveButton(R.string.confirm) { _, _ -> characterViewModel.clearAiSuggestResult() }
                    .setOnCancelListener { characterViewModel.clearAiSuggestResult() }
                    .show()
                return@launch
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ai_field_suggest_title)
                .setMessage(getString(R.string.ai_result_character_mismatch, target.name))
                .setPositiveButton(getString(R.string.ai_result_return_apply, target.name)) { _, _ ->
                    pendingAiResultShow = true
                    returnToAiTarget(target)
                }
                .setNegativeButton(R.string.ai_result_discard) { _, _ ->
                    characterViewModel.clearAiSuggestResult()
                }
                .show()
        }
    }

    /**
     * 결과를 받은 캐릭터로 돌아가 편집 모드를 연다 — 표시 예약 플래그(pendingAi*Show)는
     * 호출측이 먼저 세운다. 폼 적재가 끝나면 maybeFinishEditHydration이 검토를 띄운다.
     */
    private fun returnToAiTarget(target: Character) {
        val proceed = {
            if (editorState == EditorState.EDIT) exitEditMode()
            // currentPick이 화면의 단일 소스 — 풀에 없으면(필터 밖·리로드 전) 직접 표시로 폴백
            if (!supplementViewModel.showCharacterById(target.id)) {
                displayedCharacter = target
                renderPreview(target)
                binding.switchEditMode.isEnabled = !saveCoordinator.isSaving
            }
            binding.switchEditMode.isChecked = true
        }
        if (isBlocking()) requestLeave { proceed() } else proceed()
    }

    // ===== 미리보기 =====

    private fun renderPreview(character: Character) {
        val b = _binding ?: return
        b.emptyLayout.visibility = View.GONE
        b.previewContainer.visibility = View.VISIBLE
        b.editContainer.visibility = View.GONE

        b.previewName.text = character.name

        val fullName = listOf(character.lastName, character.firstName)
            .filter { it.isNotBlank() }.joinToString(" ")
        b.previewFullName.visibility = if (fullName.isBlank()) View.GONE else View.VISIBLE
        b.previewFullName.text = fullName

        // 별명 칩
        b.aliasChipGroup.removeAllViews()
        val aliases = character.aliases
        if (aliases.isEmpty()) {
            b.aliasChipGroup.visibility = View.GONE
        } else {
            b.aliasChipGroup.visibility = View.VISIBLE
            for (alias in aliases) {
                b.aliasChipGroup.addView(Chip(requireContext()).apply {
                    text = alias
                    isClickable = false
                })
            }
        }

        // 작품·세계관
        val novel = supplementViewModel.novelList.value?.find { it.id == character.novelId }
        val universe = novel?.universeId?.let { uId ->
            supplementViewModel.universeList.value?.find { it.id == uId }
        }
        b.previewNovel.text = when {
            novel != null && universe != null -> "${universe.name} · ${novel.title}"
            novel != null -> novel.title
            else -> getString(R.string.no_novel_selected)
        }

        // 완성도 배지 + 미흡 항목 칩 (완성도 검사와 유기적 연결)
        renderAuditBadge(character)

        // 메모
        if (character.memo.isBlank()) {
            b.memoCard.visibility = View.GONE
        } else {
            b.memoCard.visibility = View.VISIBLE
            b.previewMemo.text = character.memo
        }

        // 이미지 페이저
        setupPreviewImages(character.imagePaths)

        // 태그 + 커스텀 필드 (비동기)
        viewLifecycleOwner.lifecycleScope.launch {
            val tags = characterViewModel.getTagsByCharacterList(character.id)
            if (_binding == null || displayedCharacter?.id != character.id) return@launch
            if (tags.isEmpty()) {
                binding.previewTags.visibility = View.GONE
            } else {
                binding.previewTags.visibility = View.VISIBLE
                binding.previewTags.text = tags.joinToString(", ") { "#${it.tag}" }
            }

            // **미분류 캐릭터도 필드를 가진다** — 세계관이 없으면 *전역 구역* 필드다(B-119).
            // 종전에는 `universeId == null`이면 통째로 접어, 작품 미배정 캐릭터의 값이
            // 이 패널에서만 통째로 안 보였다(편집 화면·상세는 이미 보여 준다).
            // 판정은 `fieldsForNovel` 한 자리다 — 여기서 다시 갈래를 적으면 그 답이 갈린다(R-33).
            val fields = characterViewModel.fieldsForNovel(novel)
            val values = characterViewModel.getValuesByCharacterList(character.id)
            if (_binding == null || displayedCharacter?.id != character.id) return@launch
            // 값 라이브러리 표시 라벨 — 통계·칩과 표기 일치 (검토 A12)
            fieldRenderer.valueResolvers = runCatching {
                (requireActivity().application as com.novelcharacter.app.NovelCharacterApp)
                    .fieldValueLibraryRepository.resolversForFields(fields.map { it.id })
            }.getOrDefault(emptyMap())
            // 위 suspend 조회 중 뷰가 파괴됐을 수 있다 — binding 재확인 (NPE 방지)
            if (_binding == null || displayedCharacter?.id != character.id) return@launch
            // 컨테이너를 비우는 것은 `displayDynamicFields`가 한다(그 함수 첫 줄).
            fieldRenderer.displayDynamicFields(fields, values)
            // 필드가 없으면 컨테이너를 접어 패널 하단의 빈 상단 마진을 없앤다
            binding.dynamicFieldsContainer.visibility =
                if (binding.dynamicFieldsContainer.childCount > 0) View.VISIBLE else View.GONE
        }
    }

    private fun renderAuditBadge(character: Character) {
        val b = _binding ?: return
        val audit = supplementViewModel.getAuditForCharacter(character.id)
        val ctx = requireContext()

        if (audit == null) {
            b.completionBadge.visibility = View.GONE
            b.missingLabel.visibility = View.GONE
            b.missingChipGroup.visibility = View.GONE
            return
        }

        // 배지 — 완성도 검사 탭과 같은 색상 규칙
        b.completionBadge.visibility = View.VISIBLE
        val bg = GradientDrawable().apply { cornerRadius = 32f }
        val badgeColor = if (audit.issues.isEmpty()) {
            b.completionBadge.text = getString(R.string.random_badge_complete)
            ContextCompat.getColor(ctx, R.color.supplement_badge_low)
        } else if (audit.fieldCompletion >= 0) {
            val pct = audit.fieldCompletion.toInt()
            b.completionBadge.text = "${pct}%"
            when {
                pct < 30 -> ContextCompat.getColor(ctx, R.color.supplement_badge_high)
                pct < 70 -> ContextCompat.getColor(ctx, R.color.supplement_badge_mid)
                else -> ContextCompat.getColor(ctx, R.color.supplement_badge_low)
            }
        } else {
            b.completionBadge.text = getString(R.string.supplement_field_na)
            ContextCompat.getColor(ctx, R.color.text_secondary)
        }
        bg.setColor(badgeColor)
        b.completionBadge.background = bg
        // 글자는 바탕에서 고른다 — on_primary 고정은 다크의 완성도 색 위에서 2.1~2.5:1이었다.
        b.completionBadge.setTextColor(com.novelcharacter.app.util.ContrastText.on(badgeColor))

        // 미흡 항목 칩
        b.missingChipGroup.removeAllViews()
        if (audit.issues.isEmpty()) {
            b.missingLabel.visibility = View.GONE
            b.missingChipGroup.visibility = View.GONE
        } else {
            b.missingLabel.visibility = View.VISIBLE
            b.missingChipGroup.visibility = View.VISIBLE
            for (issue in audit.issues) {
                b.missingChipGroup.addView(Chip(ctx).apply {
                    text = issue.label
                    isClickable = false
                })
            }
        }
    }

    private fun setupPreviewImages(imagePathsJson: String) {
        val b = _binding ?: return
        val imagePaths: List<String> = try {
            gson.fromJson(imagePathsJson, com.novelcharacter.app.util.GsonTypes.STRING_LIST) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

        if (imagePaths.isEmpty()) {
            b.imageViewPager.visibility = View.GONE
            b.imageViewPager.adapter = null
            return
        }

        b.imageViewPager.visibility = View.VISIBLE
        b.imageViewPager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val imageView = ImageView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(
                        RecyclerView.LayoutParams.MATCH_PARENT,
                        RecyclerView.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                return object : RecyclerView.ViewHolder(imageView) {}
            }

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val imageView = holder.itemView as ImageView
                (imageView.getTag(R.id.image_load_job) as? kotlinx.coroutines.Job)?.cancel()
                imageView.setImageResource(R.drawable.ic_character_placeholder)
                val path = imagePaths[position]
                imageView.setOnClickListener {
                    val bundle = Bundle().apply {
                        putString("imagePaths", imagePathsJson)
                        putInt("startPosition", position)
                    }
                    findNavController().navigateSafe(R.id.supplementFragment, R.id.imageViewerFragment, bundle)
                }
                val boundPosition = position
                val job = viewLifecycleOwner.lifecycleScope.launch {
                    val dir = context?.filesDir ?: return@launch
                    val bitmap = withContext(Dispatchers.IO) {
                        com.novelcharacter.app.util.CharacterImageLoader.decodeThumbnail(path, dir, 1024)
                    }
                    if (bitmap != null && holder.bindingAdapterPosition == boundPosition && isAdded) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
                imageView.setTag(R.id.image_load_job, job)
            }

            override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
                val imageView = holder.itemView as ImageView
                (imageView.getTag(R.id.image_load_job) as? kotlinx.coroutines.Job)?.cancel()
                imageView.setImageDrawable(null)
            }

            override fun getItemCount() = imagePaths.size
        }
    }

    private fun showEmptyState() {
        val b = _binding ?: return
        b.previewContainer.visibility = View.GONE
        b.editContainer.visibility = View.GONE
        b.emptyLayout.visibility = View.VISIBLE
        val filterActive = supplementViewModel.selectedUniverseId != null || supplementViewModel.selectedNovelId != null
        if (filterActive) {
            b.emptyRandomText.text = getString(R.string.random_no_characters_filtered)
            b.btnClearFilter.visibility = View.VISIBLE
        } else {
            b.emptyRandomText.text = getString(R.string.supplement_no_characters)
            b.btnClearFilter.visibility = View.GONE
        }
    }

    private fun updatePickButtons() {
        val b = _binding ?: return
        if (saveCoordinator.isSaving) return
        b.btnPickBack.isEnabled = supplementViewModel.canRandomGoBack
        b.btnPickForward.isEnabled = supplementViewModel.canRandomGoForward
    }

    private fun syncModeChips() {
        val b = _binding ?: return
        suppressModeChipEvents = true
        val chipId = when (supplementViewModel.randomMode) {
            RandomPickEngine.PickMode.PURE_RANDOM -> R.id.chipModePure
            RandomPickEngine.PickMode.INCOMPLETE_FIRST -> R.id.chipModeIncomplete
            RandomPickEngine.PickMode.LEAST_RECENT -> R.id.chipModeLeastRecent
        }
        b.modeChipGroup.check(chipId)
        suppressModeChipEvents = false
    }

    // ===== 편집 모드 상태 머신 =====

    private fun markDirty() {
        if (suppressDirtyTracking) return
        hasUnsavedChanges = true
    }

    private fun isEditFormHydrated(): Boolean = novelSpinnerInitialized && editTagsLoaded

    /**
     * 편집 폼 초기 적재(작품 스피너 목표 도달 + 태그 로드)가 **모두** 끝났을 때만
     * 더티 추적과 저장 버튼을 연다 — 태그·필드값이 적재되기 전의 저장이 스냅샷의
     * 빈 값으로 기존 데이터를 지우는(무음 유실) 것을 차단한다.
     */
    private fun maybeFinishEditHydration() {
        // 하이드레이션 중 편집을 이탈했으면 무시 — exitEditMode가 억제를 복구한 상태를 유지한다
        if (editorState != EditorState.EDIT) return
        if (!isEditFormHydrated()) return
        suppressDirtyTracking = false
        if (!saveCoordinator.isSaving) {
            _binding?.btnSaveInline?.isEnabled = true
        }
        // "돌아가 적용" 경로 (A-3) — 폼 적재가 끝난 지금이 검토 다이얼로그를 열 수 있는 첫 시점.
        // 적재 전에 열면 적용이 위젯을 찾지 못해 유료 응답이 no-op로 빠진다.
        if (pendingAiResultShow) {
            pendingAiResultShow = false
            val run = characterViewModel.aiSuggestResult.value
            val current = displayedCharacter
            if (run != null && current != null && current.id == run.targetCharacterId) {
                com.novelcharacter.app.ui.character.AiFieldSuggestSheet.showResult(
                    this, formBuilder, characterViewModel, run
                ) { buildAiContext() }
            }
        }
        if (pendingAiNarrativeShow) {
            pendingAiNarrativeShow = false
            characterViewModel.aiNarrativeResult.value?.let { run ->
                com.novelcharacter.app.ui.character.NarrativeWriteSheet.showResult(
                    this, formBuilder, characterViewModel, run, displayedCharacter?.id ?: -1L
                ) { id -> formBuilder.fieldDefinitions.firstOrNull { it.id == id } }
            }
        }
        if (pendingAiNarrativeBulkShow) {
            pendingAiNarrativeBulkShow = false
            characterViewModel.aiNarrativeBulkResult.value?.let { run ->
                com.novelcharacter.app.ui.character.NarrativeBulkSheet.showResult(
                    this, formBuilder, characterViewModel, run, displayedCharacter?.id ?: -1L
                ) { id -> formBuilder.fieldDefinitions.firstOrNull { it.id == id } }
            }
        }
    }

    override fun isBlocking(): Boolean = editorState == EditorState.EDIT && hasUnsavedChanges

    override fun requestLeave(onProceed: () -> Unit) {
        if (!isBlocking()) {
            if (editorState == EditorState.EDIT) exitEditMode()
            onProceed()
            return
        }
        val ctx = context ?: return
        if (RandomSupplementSettings.load(ctx).autoSaveOnExit) {
            pendingAfterSave = { exitEditMode(); onProceed() }
            if (!saveCoordinator.requestSave()) {
                // 검증 실패(사유는 이미 토스트) — 자동저장 불가, 사용자 선택으로 폴백
                pendingAfterSave = null
                showUnsavedDialog(onProceed)
            }
        } else {
            showUnsavedDialog(onProceed)
        }
    }

    /** 미저장 확인 다이얼로그 — 저장 후 닫기 / 버리기 / 계속 편집 */
    private fun showUnsavedDialog(afterExit: (() -> Unit)?) {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.random_unsaved_title)
            .setMessage(R.string.random_unsaved_message)
            .setPositiveButton(R.string.random_unsaved_save) { _, _ ->
                pendingAfterSave = { exitEditMode(); afterExit?.invoke() }
                if (!saveCoordinator.requestSave()) pendingAfterSave = null
            }
            .setNegativeButton(R.string.random_unsaved_discard) { _, _ ->
                clearDraft()
                exitEditMode()
                afterExit?.invoke()
            }
            .setNeutralButton(R.string.random_unsaved_keep, null)
            .show()
    }

    /**
     * AI 요청이 진행 중인가 — 뽑기 이동·모드 변경을 막는 예방 축 (A-3 §5-4 ①).
     *
     * **일괄 초안이 여기 빠지면 이 화면에서 가장 비싼 오염이 열린다** (B-184): 대상마다
     * 요청 하나를 순차로 보내는 동안 리롤이 열려 있으면, A를 근거로 결제한 초안 여럿이
     * B의 폼으로 간다. 진입만 잇고 이 줄을 빠뜨리면 **기능이 결함이 되는 자리**다.
     */
    private fun isAiBusy(): Boolean =
        characterViewModel.aiSuggestRunning.value == true ||
            characterViewModel.aiNarrativeRunning.value == true ||
            characterViewModel.aiNarrativeBulkRunning.value == true

    private fun guardedPickAction(action: () -> Unit) {
        // A가 근거인 유료 추천이 B의 폼에 기입되는 오염을 원천 차단 — 조용히 삼키지 않고 사유를 띄운다
        if (isAiBusy()) {
            if (isAdded) {
                Toast.makeText(requireContext(), R.string.ai_field_busy_pick_blocked, Toast.LENGTH_SHORT).show()
            }
            return
        }
        if (editorState == EditorState.EDIT) {
            if (hasUnsavedChanges) {
                requestLeave { action() }
            } else {
                exitEditMode()
                action()
            }
        } else {
            action()
        }
        updatePickButtons()
    }

    /** 편집 OFF 요청 (스위치·백키) — 더티면 자동저장 또는 확인 다이얼로그 */
    private fun requestExitEditMode() {
        if (editorState != EditorState.EDIT) return
        if (!hasUnsavedChanges) {
            exitEditMode()
            return
        }
        val ctx = context ?: return
        if (RandomSupplementSettings.load(ctx).autoSaveOnExit) {
            pendingAfterSave = { exitEditMode() }
            if (saveCoordinator.requestSave()) {
                // 저장 진행 중 — 완료 시 미리보기로 전환. 그동안 스위치는 ON 유지.
                revertSwitch(true)
            } else {
                pendingAfterSave = null
                revertSwitch(true)
                showUnsavedDialog(null)
            }
        } else {
            revertSwitch(true)
            showUnsavedDialog(null)
        }
    }

    private fun enterEditMode(savedState: Bundle? = null) {
        // 기준이 없는 저장 상태는 폼이 다 채워지기 전의 것이다 — 빈 칸을 되살리지 않고 처음부터 채운다.
        val restoreState = savedState?.takeIf { it.containsKey(STATE_BASE) }
        val character = displayedCharacter ?: run {
            revertSwitch(false)
            return
        }
        editorState = EditorState.EDIT
        suppressDraftSave = false
        suppressDirtyTracking = true
        novelSpinnerInitialized = false
        // 회전 복원은 태그가 View 상태로 자동 복원되므로 즉시 완료, 새 진입은 비동기 로드 대기
        editTagsLoaded = restoreState != null
        hasUnsavedChanges = restoreState?.getBoolean("randomDirty", false) ?: false
        updateModeUi()
        // 초기 적재 완료 전 저장 차단 — maybeFinishEditHydration이 다시 연다
        binding.btnSaveInline.isEnabled = false

        if (restoreState != null) {
            // 회전 복원 — 기본 필드는 View 상태로 자동 복원되므로 덮어쓰지 않는다
            formBase = CharacterFormBase.decode(restoreState.getString(STATE_BASE))
            restoreState.getStringArrayList("imagePaths")?.let { saved ->
                val validated = CharacterImageStripController.restorablePaths(saved)
                imageStrip.setPaths(validated)
            }
            // 목록을 세운 **뒤에** 되살린다 — setRepresentativePath가 retain으로 현재 목록에
            // 없는 경로를 거르므로 순서가 뒤집히면 지정이 조용히 사라진다.
            restoreState.getStringArrayList(STATE_PENDING_DELETES)?.let { pending ->
                imageStrip.restorePendingDeletes(
                    CharacterImageStripController.restorablePaths(pending)
                )
            }
            restoreState.getString(STATE_REPRESENTATIVE)?.let { imageStrip.setRepresentativePath(it) }
            pendingFieldValues = if (restoreState.getBoolean(STATE_FIELDS_HYDRATED)) {
                restoreState.getBundle("fieldValues")
            } else {
                null
            }
            val spinnerPos = restoreState.getInt("novelSpinnerPos", -1)
            viewLifecycleOwner.lifecycleScope.launch {
                loadNovelsForEdit(character, presetSpinnerPos = spinnerPos)
            }
        } else {
            fillEditForm(character)
            viewLifecycleOwner.lifecycleScope.launch {
                loadNovelsForEdit(character, presetSpinnerPos = -1)
                if (_binding != null && isAdded) maybeOfferDraftRestore(character.id)
            }
        }
    }

    private fun fillEditForm(character: Character) {
        val b = _binding ?: return
        formBase = null
        b.editName.setText(character.name)
        b.editLastName.setText(character.lastName)
        b.editFirstName.setText(character.firstName)
        b.editAnotherName.setText(character.anotherName)
        b.editMemo.setText(character.memo)
        b.editTags.setText("")

        val paths: List<String> = try {
            gson.fromJson(character.imagePaths, com.novelcharacter.app.util.GsonTypes.STRING_LIST) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        // 캐릭터가 갈리면 앞 캐릭터의 예약도 함께 닫는다 — 경로는 캐릭터를 가리지 않으므로
        // 남겨 두면 이 캐릭터의 저장이 앞 캐릭터에서 고른 삭제를 실행한다.
        imageStrip.clearPendingDeletes()
        imageStrip.setPaths(paths)
        // 대표 지정도 함께 되살린다(B-103 D7) — 편집창과 같은 이유다.
        imageStrip.setRepresentativePath(character.representativeImagePath)

        // 태그 비동기 로드 — 하이드레이션 완료 전에는 suppressDirtyTracking이 유지되므로
        // 프로그램적 setText가 더티를 세우지 않는다
        viewLifecycleOwner.lifecycleScope.launch {
            val tags = characterViewModel.getTagsByCharacterList(character.id)
            if (_binding == null || displayedCharacter?.id != character.id) return@launch
            val tagLine = MultiValueInput.format(tags) { it.tag }
            binding.editTags.setText(tagLine)
            formBase = CharacterFormBase.of(character, tagLine)
            editTagsLoaded = true
            maybeFinishEditHydration()
        }
    }

    /** 저장하는 사이 바뀌었는지 견줄 폼의 내용 — 저장이 스스로 비우는 예약 삭제와 시각은 뺀다. */
    private fun formContent() = collectDraft().copy(savedAt = 0L, pendingDeletePaths = null)

    /**
     * 저장하고도 편집을 이어 가는 폼을 저장된 값에 맞춘다. 저장하는 사이 더 적은 것이 있으면 폼도 기준도
     * 그대로 둔다 — 다음 저장이 옛 기준과 견주므로 잃는 값이 없고, 겹치면 묻는다.
     */
    private suspend fun refreshEditForm(character: Character, sameCharacter: Boolean) {
        if (_binding == null || editorState != EditorState.EDIT) return
        if (!sameCharacter || character.novelId != selectedNovelIdFromSpinner()) { enterEditMode(); return }
        val tagLine = MultiValueInput.format(characterViewModel.getTagsByCharacterList(character.id)) { it.tag }
        val b = _binding ?: return
        var untouched = false
        suppressDirtyTracking = true
        try {
            formBuilder.reloadFieldValues(character.id, formBuilder.coveredFieldDefinitionIds()) {
                untouched = editorState == EditorState.EDIT && formContent() == savingDraft
                untouched
            }
            if (untouched) {
                val now = CharacterFormBase.of(character, tagLine)
                for ((view, value) in listOf(b.editName to now.name, b.editLastName to now.lastName, b.editFirstName to now.firstName,
                    b.editAnotherName to now.anotherName, b.editMemo to now.memo, b.editTags to now.tags)) {
                    if (view.text.toString() != value) view.setText(value)
                }
                if (imageStrip.paths.toList() != now.imagePaths) imageStrip.setPaths(now.imagePaths)
                imageStrip.setRepresentativePath(now.representativePath)
                formBase = now
            } else if (editorState == EditorState.EDIT) hasUnsavedChanges = true
        } finally {
            if (editorState == EditorState.EDIT) suppressDirtyTracking = false
        }
    }

    /**
     * 작품 스피너 구성 — 선택 변경 시 해당 세계관의 동적 필드 폼을 재구성한다
     * (CharacterEditFragment.loadNovels와 동일한 흐름).
     */
    private suspend fun loadNovelsForEdit(character: Character, presetSpinnerPos: Int) {
        novels = characterViewModel.getAllNovelsList()
        val ctx = context ?: return
        // 동명 작품은 세계관으로 구별한다 — 이 선택이 동적 필드 구역을 정한다(편집 화면과 같은 이름표).
        val labels = ctx.novelPickerLabels(novels)
        if (_binding == null || !isAdded) return
        val novelNames = mutableListOf(getString(R.string.no_novel_selected))
        novelNames.addAll(labels)

        // 새 편집 회차(다른 캐릭터일 수 있다)는 폼을 처음부터 짓는다 — 같은 작품 자리라도.
        formNovelPos = -1
        val adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, novelNames)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerNovel.adapter = adapter

        binding.spinnerNovel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // 이미 이 자리로 지어 채운 폼이면 다시 짓지 않는다 — 스피너가 같은 자리를 두 번
                // 알리면 둘째 콜백이 보존값 대신 DB 값으로 폼을 다시 채우고, 초기화 뒤라
                // 사용자 변경으로 세기까지 했다(편집 화면 onItemSelected 주석).
                if (position == formNovelPos && !novelFormLauncher.isRunning) return
                // 앞선 콜백의 코루틴은 취소한다 — 편집 화면과 같은 경쟁이다(늦게 깬 옛 콜백이
                // 새 작품의 폼을 옛 목록으로 다시 짓거나 DB 값으로 덮는다. LatestOnlyLauncher KDoc).
                novelFormLauncher.launch(viewLifecycleOwner.lifecycleScope) {
                    // 편집 화면과 **같은 함수**가 목록을 정한다 (R-33). 종전에는 두 갈래
                    // 모두 `emptyList()`라 무소속 캐릭터의 동적 필드 구역이 이 탭에서만
                    // 통째로 비었다 — 같은 캐릭터가 편집 화면에서는 정상이었다.
                    val novel = if (position > 0) novels[position - 1] else null
                    formBuilder.fieldDefinitions = characterViewModel.fieldsForNovel(novel)
                    if (_binding == null) return@launch
                    // 캐릭터별 색(설계 color_owner_override 6-1) — 보이는 캐릭터의 짝을 관측한다.
                    formBuilder.bindOwner(displayedCharacter?.id ?: -1L)
                    formBuilder.buildForm()
                    // AI 추천은 세계관 필드가 대상 — 편집 화면과 같은 노출 조건 (A-3)
                    binding.btnAiSuggest.visibility =
                        if (formBuilder.fieldDefinitions.isEmpty()) View.GONE else View.VISIBLE

                    val saved = pendingFieldValues
                    if (saved != null && formBuilder.fieldDefinitions.isNotEmpty()) {
                        formBuilder.restoreOnto(displayedCharacter?.id ?: -1L, saved)
                        pendingFieldValues = null
                    } else if (saved == null) {
                        val target = displayedCharacter
                        if (target != null && editorState == EditorState.EDIT) {
                            formBuilder.loadFieldValues(target.id)
                        }
                    }

                    formNovelPos = position
                    if (!novelSpinnerInitialized) {
                        // 초기(프로그램적) 선택이 목표 위치에 도달했을 때만 변경 추적 시작
                        // — 목표 도달 전의 중간(0) 콜백은 사용자 변경이 아니다
                        if (position == expectedInitialNovelPos) {
                            novelSpinnerInitialized = true
                            maybeFinishEditHydration()
                        }
                    } else {
                        // 사용자가 작품을 변경 — 미저장 변경
                        markDirty()
                    }
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        val targetPos = if (presetSpinnerPos >= 0 && presetSpinnerPos < novelNames.size) {
            presetSpinnerPos
        } else {
            val index = character.novelId?.let { id -> novels.indexOfFirst { it.id == id } } ?: -1
            if (index >= 0) index + 1 else 0
        }
        expectedInitialNovelPos = targetPos
        binding.spinnerNovel.setSelection(targetPos)
    }

    private fun exitEditMode() {
        if (editorState != EditorState.EDIT) return
        editorState = EditorState.PREVIEW
        // **예약 삭제는 한 편집 회차의 상태다.** 이 화면은 프래그먼트가 살아 있는 채로
        // 회차를 여닫으므로(리롤·탭 전환·버리기), 여기서 비우지 않으면 **버린 회차의 예약이
        // 다음 회차의 저장에 실린다** — 사용자가 [목록에서만 빼기]를 고른 파일이 지워지거나,
        // 아예 다른 캐릭터를 저장할 때 남의 파일이 지워진다(콜드 검토 2026.08.21).
        // 저장 갈래는 이미 `onPendingImageDeletesApplied`가 비우고 그것이 여기보다 먼저 돈다.
        // 회전 복원은 `enterEditMode(restoreState)`가 다시 세우므로 이 자리를 지나지 않는다.
        if (::imageStrip.isInitialized) imageStrip.clearPendingDeletes()
        hasUnsavedChanges = false
        suppressDirtyTracking = true
        pendingFieldValues = null
        pendingAfterSave = null
        updateModeUi()
        val character = displayedCharacter
        if (character == null) showEmptyState() else renderPreview(character)
        updatePickButtons()
    }

    private fun updateModeUi() {
        val b = _binding ?: return
        val editing = editorState == EditorState.EDIT
        b.editContainer.visibility = if (editing) View.VISIBLE else View.GONE
        if (editing) {
            b.previewContainer.visibility = View.GONE
            b.emptyLayout.visibility = View.GONE
        }
        revertSwitch(editing)
        backCallback.isEnabled = editing
        // 편집 중 좌우 스와이프로 탭이 넘어가는 실수 방지
        (parentFragment as? SupplementFragment)?.setSwipeLocked(editing)
    }

    private fun revertSwitch(checked: Boolean) {
        val b = _binding ?: return
        suppressSwitchEvents = true
        b.switchEditMode.isChecked = checked
        suppressSwitchEvents = false
    }

    // ===== 드래프트 =====

    private fun collectDraft(): CharacterDraftPrefs.Draft {
        val novelId = selectedNovelIdFromSpinner() ?: -1L
        return CharacterDraftPrefs.Draft(
            name = binding.editName.text.toString(),
            firstName = binding.editFirstName.text.toString(),
            lastName = binding.editLastName.text.toString(),
            anotherName = binding.editAnotherName.text.toString(),
            tags = binding.editTags.text.toString(),
            memo = binding.editMemo.text.toString(),
            novelId = novelId,
            imagePaths = imageStrip.paths.toList(),
            fieldValues = formBuilder.widgetStateStrings(),
            savedAt = System.currentTimeMillis(),
            // B-170 — 편집 화면과 같은 한 벌이어야 두 화면의 드래프트가 갈리지 않는다.
            pendingDeletePaths = imageStrip.pendingDeletes,
            representativePath = imageStrip.representativePath,
            base = formBase
        )
    }

    private fun clearDraft() {
        suppressDraftSave = true
        val ctx = context?.applicationContext ?: return
        val id = displayedCharacter?.id ?: return
        CharacterDraftPrefs.clear(ctx, id)
    }

    /** 편집 화면과 같은 슬롯의 미저장 드래프트가 있으면 복원 제안 (B-6과 동일한 UX) */
    private fun maybeOfferDraftRestore(characterId: Long) {
        val ctx = context ?: return
        val draft = CharacterDraftPrefs.load(ctx, characterId) ?: return
        // platform-parity-ok: 화면에 보이는 시각이다 — 사용자 로케일을 따르는 것이 옳다(R-22)
        val timeStr = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
            .format(java.util.Date(draft.savedAt))
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.draft_restore_title)
            .setMessage(getString(R.string.draft_restore_message, timeStr))
            .setPositiveButton(R.string.draft_restore_apply) { _, _ -> applyDraft(draft) }
            .setNegativeButton(R.string.draft_restore_discard) { _, _ ->
                CharacterDraftPrefs.clear(ctx, characterId)
            }
            .setNeutralButton(R.string.draft_restore_later, null)
            .show()
    }

    private fun applyDraft(draft: CharacterDraftPrefs.Draft) {
        val b = _binding ?: return
        if (editorState != EditorState.EDIT) return
        b.editName.setText(draft.name)
        b.editFirstName.setText(draft.firstName)
        b.editLastName.setText(draft.lastName)
        b.editAnotherName.setText(draft.anotherName)
        b.editTags.setText(draft.tags)
        b.editMemo.setText(draft.memo)

        if (draft.imagePaths.isNotEmpty()) {
            val validated = CharacterImageStripController.restorablePaths(draft.imagePaths)
            imageStrip.setPaths(validated)
        }
        // null은 *기록되지 않았다*이지 *비우기로 했다*가 아니다 (Draft KDoc · R-2 · R-36).
        draft.pendingDeletePaths?.let { pending ->
            imageStrip.restorePendingDeletes(
                CharacterImageStripController.restorablePaths(pending)
            )
        }
        draft.representativePath?.let { imageStrip.setRepresentativePath(it) }
        draft.base?.let { formBase = it }   // null = 이 칸이 없던 초안 — 지금 값이 기준이다

        // 동적 필드: 스피너 콜백의 buildForm 이후 소비되는 지연 메커니즘 재사용
        if (draft.novelId != -1L) {
            val index = novels.indexOfFirst { it.id == draft.novelId }
            if (index >= 0) {
                val bundle = Bundle()
                draft.fieldValues.forEach { (k, v) -> bundle.putString(k, v) }
                val targetPos = index + 1
                if (b.spinnerNovel.selectedItemPosition == targetPos && formBuilder.fieldDefinitions.isNotEmpty()) {
                    formBuilder.restoreFieldValues(bundle)
                } else {
                    pendingFieldValues = bundle
                    b.spinnerNovel.setSelection(targetPos)
                }
            }
        }

        hasUnsavedChanges = true
    }

    private fun selectedNovelIdFromSpinner(): Long? {
        val b = _binding ?: return null
        val position = b.spinnerNovel.selectedItemPosition
        return if (position > 0 && position - 1 < novels.size) novels[position - 1].id else null
    }

    /**
     * AI 추천 컨텍스트 조립 — [com.novelcharacter.app.ui.character.CharacterAiContextBuilder]가
     * 단일 소스다(편집 화면과 공유). 이 탭의 편집 폼은 같은 의미의 위젯을 같은 id로 가진다.
     */
    private suspend fun buildAiContext(): com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext =
        com.novelcharacter.app.ui.character.CharacterAiContextBuilder.build(
            object : com.novelcharacter.app.ui.character.CharacterAiContextBuilder.Host {
                override fun rawName() = binding.editName.text.toString()
                override fun firstName() = binding.editFirstName.text.toString()
                override fun lastName() = binding.editLastName.text.toString()
                override fun aliasesRaw() = binding.editAnotherName.text.toString()
                override fun tagsRaw() = binding.editTags.text.toString()
                override fun memo() = binding.editMemo.text.toString()
                override fun imagePaths() = imageStrip.paths.toList()
                override fun characterId() = displayedCharacter?.id ?: -1L
                override fun formBuilder() = formBuilder
            },
            characterViewModel
        )

    // ===== 설정 =====

    private fun showRandomSettingsDialog() {
        val ctx = context ?: return
        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_random_settings, null)
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.random_settings_title)
            .setView(dialogView)
            .setCancelable(true)
            .create()

        val switchAutoSave = dialogView.findViewById<MaterialSwitch>(R.id.switchAutoSave)
        switchAutoSave.isChecked = RandomSupplementSettings.load(ctx).autoSaveOnExit
        switchAutoSave.setOnCheckedChangeListener { _, isChecked ->
            RandomSupplementSettings.save(ctx, RandomSupplementSettings(autoSaveOnExit = isChecked))
        }
        dialogView.findViewById<View>(R.id.btnClose).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private companion object {
        /** 회전 저장 시점에 동적 폼이 적재돼 있었는가 — 빈 Bundle의 의미를 가르는 표시 */
        const val STATE_FIELDS_HYDRATED = "fieldsHydrated"
        /** "앱에서 삭제"로 예약한 경로들 (B-170) — 편집 화면과 같은 폼 상태다 */
        const val STATE_PENDING_DELETES = "pendingDeletes"
        /** 대표로 고른 경로 (B-170) — 빠뜨리면 회전 뒤 저장이 DB의 대표 지정을 덮는다 */
        const val STATE_REPRESENTATIVE = "representativePath"
        /** 폼을 연 때 저장돼 있던 값 — 되살린 칸은 그때의 값과 견준다 */
        const val STATE_BASE = "formBase"
    }
}
