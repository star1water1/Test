package com.novelcharacter.app.ui.character

import com.novelcharacter.app.ui.common.novelPickerLabels
import com.novelcharacter.app.ui.common.showLifeDateQuestions
import android.graphics.BitmapFactory
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.Spinner
import android.widget.TextView
import android.widget.LinearLayout
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.fragment.app.setFragmentResultListener
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.google.gson.Gson
import com.novelcharacter.app.util.FieldValueFixRoute
import com.novelcharacter.app.util.MultiValueInput
import com.novelcharacter.app.util.navigateSafe
import com.novelcharacter.app.util.notifyResult
import com.google.gson.reflect.TypeToken
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.model.CharacterFieldValue
import com.novelcharacter.app.data.model.CharacterTag
import com.novelcharacter.app.data.model.generateEntityCode
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.DisplayFormat
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.data.model.SemanticRole
import com.novelcharacter.app.data.model.StructuredInputConfig
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.databinding.FragmentCharacterEditBinding
import com.novelcharacter.app.ui.namebank.NameBankPickerSheet
import com.novelcharacter.app.ui.namebank.NameSuggestSheet
import com.novelcharacter.app.ui.namebank.NameSuggestViewModel
import com.novelcharacter.app.ui.timeline.EventEditDialogFragment
import com.novelcharacter.app.util.CharacterDraftPrefs
import com.novelcharacter.app.util.CharacterFormBase
import com.novelcharacter.app.util.LatestOnlyLauncher
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class CharacterEditFragment : Fragment(), EventEditDialogFragment.Host {

    private var _binding: FragmentCharacterEditBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CharacterViewModel by viewModels()

    /** 연결된 기록 구역의 소속 세력 저장 — 세력 화면·캐릭터 상세와 같은 뷰모델·같은 경로다. */
    private val factionViewModel: com.novelcharacter.app.ui.faction.FactionViewModel by viewModels()

    /** 연결된 기록 구역의 도우미 중 화면이 사라질 때 정리할 것 — 기존 캐릭터일 때만 선다. */
    private var relationshipHelper: RelationshipHelper? = null
    private var quoteHelper: QuoteHelper? = null
    private val gson = Gson()

    private var characterId: Long = -1L
    private var presetNovelId: Long = -1L
    private var existingCharacter: Character? = null
    private var novels: List<Novel> = emptyList()
    // 이미지 스트립(경로 목록·썸네일·가져오기) — 공용 컨트롤러에 위임
    private lateinit var imageStrip: CharacterImageStripController
    private var restoredFromSavedState = false

    /**
     * 뷰가 죽을 때 챙겨 두는 폼 상태 (B-169·B-170) — **화면 이동 복귀의 복원 원천.**
     *
     * 썸네일을 탭해 뷰어로 갔다 오면 백스택 복귀라 `savedInstanceState`가 null이고, 조각
     * 인스턴스만 살아남는다. 종전에는 그 경로가 회전용 Bundle을 못 타 폼이 DB에서 다시 서고
     * 사용자에게 *롤백 + [복원] 다이얼로그*로 보였다(B-169) — 잃은 적 없는 것을 되찾겠냐고
     * 묻는 것 자체가 마찰이다(원칙 04). 이 필드가 그 경로를 무음 복원으로 바꾼다.
     *
     * **진짜 태스크 종료 후 복원과는 갈린다**(설계 물음 ⓒ) — 그쪽은 조각도 새로 나
     * 이 필드가 null이고, 종전대로 영구 드래프트 다이얼로그가 묻는다. 시스템 프로세스
     * 재생성은 `savedInstanceState`가 맡는다(같은 내용을 담는다 — [saveFormState]).
     */
    private var pendingViewState: Bundle? = null

    /**
     * [은행] 시트에서 고른 이름은행 엔트리 id (B-124 ⓐ) — **저장 시점에** 사용 표시가 걸린다.
     *
     * 즉시 걸지 않는 것이 이 화면의 계약이다(취소하면 무해해야 한다 — `pendingDeletes`와 같다).
     * 그래서 이것도 폼 상태이고, R-41이 요구하는 세 자리
     * ([saveFormState]·[collectDraft]·[applyDraft])에 함께 등재돼 있다.
     */
    private var pendingNameBankEntryId: Long? = null

    // 동적 필드 관리 — 폼 구성/값 적재/수집/검증은 공용 빌더에 위임
    private lateinit var formBuilder: DynamicFieldFormBuilder
    // ✨ AI 추천 진행 다이얼로그 — 실행 상태는 VM(aiSuggestRunning), 표시만 뷰 수명에 묶는다.
    // 짧은 값 추천·서술형 단건이 이 손잡이를 공유한다(동시 실행은 VM이 막는다) — R-26의
    // 결정형 진행도·취소는 청크가 둘 이상일 때만 의미가 있어(단건은 항상 총량 1),
    // [TaskProgressDialog]가 총량에 따라 취소 제공 여부를 스스로 가른다.
    private var aiProgressDialog: com.novelcharacter.app.ui.common.TaskProgressDialog.Handle? = null

    /**
     * 서술형 일괄 초안 전용 진행 창 (B-45) — 추천 경로와 **공유하지 않는다.**
     * 이쪽만 진행 수(몇/몇)를 갱신하는데, 창을 공유하면 다른 경로가 끝낼 때 이 창이 함께
     * 닫히거나 그쪽 문구가 진행 수를 덮어쓴다.
     */
    private var aiBulkProgressDialog: com.novelcharacter.app.ui.common.TaskProgressDialog.Handle? = null
    // 저장 체인(검증→중복→연동 충돌→교차 세계관→DB) — 공용 코디네이터에 위임
    private lateinit var saveCoordinator: CharacterSaveCoordinator
    private var hasUnsavedChanges = false
    private var pendingFieldValues: Bundle? = null

    /**
     * [pendingFieldValues]가 **어느 작품의 폼에서 나왔는가** (B-267) — `-1L`은 무소속.
     * [pendingFieldValues]가 null이 아닐 때만 뜻을 갖는다.
     *
     * 동적 필드 id는 작품(세계관)마다 다르므로 **묶음에는 주인이 있다.** 주인을 적지 않으면
     * 아무 스피너 콜백이나 묶음을 열고, 그 폼에 그 id가 하나도 없으면 **한 줄도 복원하지
     * 못한 채 묶음만 사라진다.**
     */
    private var pendingFieldValuesNovelId: Long = -1L

    /**
     * [pendingFieldValues]가 **미저장 입력 없이** 담긴 묶음인가 — 회전·복귀 직전에
     * `hasUnsavedChanges`가 거짓이었다는 뜻이다([STATE_HAD_UNSAVED]).
     *
     * 그런 묶음을 위젯에 되쓰는 것은 *사용자 변경*이 아니다. 종전에는 복원의 `setText`가
     * 워처를 깨워 더티를 세웠고, 그래서 **회전만 해도** 나갈 때 *"저장되지 않은 변경사항"*이
     * 떴다. 보충 탭은 같은 사실을 `randomDirty`로 넘겨 이미 지키고 있었다.
     */
    private var pendingFieldValuesClean = false

    /** 복원 원천을 담을 때 미저장 입력이 있었는가([STATE_HAD_UNSAVED]) — 복원 원천이 없으면 무의미하다. */
    private var restoredHadUnsaved = true

    /**
     * 플랫폼의 **뷰 상태 복원** 구간인가 — onViewCreated 끝에서 [onViewStateRestored]까지.
     *
     * 그 사이 `TextView.onRestoreInstanceState`가 이름·메모 등 고정 칸에 `setText`를 하고,
     * 판정기는 아직 *적재 전*이라 그것을 *사용자가 먼저 적은 것*으로 센다(B-268). 칸을
     * 적재로부터 지키는 표시는 그대로 두되 — 그것은 회전 전 값이 맞다 — 담을 때 미저장 입력이
     * 없었다면 **더티는 세우지 않는다.** 안 그러면 회전만 해도 나갈 때 미저장 경고가 떴다.
     * 이 구간은 동기라 사용자 입력이 끼어들 수 없다.
     */
    private var restoringViewState = false
    // 저장 완료/명시적 폐기 후 onPause의 드래프트 재기록 차단 (B-6)
    private var suppressDraftSave = false

    // 초기 적재(작품 목록·기존 캐릭터·동적 필드값) 완료 전 저장 차단 — 미적재 상태의 저장이
    // 빈 스냅샷으로 태그·필드값·작품 배정을 지우는(무음 유실) 것을 방지.
    // 신규 캐릭터는 지울 데이터가 없어 즉시 연다.
    private var saveGateOpen = false
    private var initialLoadsDone = false

    /**
     * 작품 선택이 이 캐릭터의 것으로 정해졌는가 — DB 적재와 무음 복원이 끝난 뒤 참이 된다.
     * 그 전의 선택(회전 복원의 0번 부트스트랩 콜백)으로 지은 폼은 이 캐릭터의 폼이 아니다.
     */
    private var novelSelectionSettled = false

    /** 지금 폼을 지은 스피너 자리 — [novelSelectionSettled]와 함께 *폼이 다 섰는가*를 가린다. */
    private var formBuildPosition = -1

    /**
     * 폼이 서기 전에 도착한 **유료 서술형 응답**을 미뤄 두는 자리 (R-38).
     *
     * 회전하면 관측이 새 뷰 수명주기에 다시 붙으면서 같은 회차가 **곧바로 재전달된다.**
     * 그런데 그 시점의 `formBuilder.fieldDefinitions`는 아직 비어 있다 — 채우는 것이 스피너
     * 콜백 안의 코루틴이라 액티비티 재생성이 끝나기 전에는 도착할 수 없다. 그대로 검토 창을
     * 열면 전 항목이 *"필드가 사라졌다"*로 읽혀 **결제된 초안이 통째로 버려진다**(창이 그
     * 자리에서 결과를 비운다). 그래서 폼이 다 선 시점([maybeOpenSaveGate])까지 미룬다.
     *
     * **미룬 것은 반드시 꺼낸다** — 게이트가 이미 열렸다면 미루지 않고 그 자리에서 연다.
     * 필드가 정말로 없는 작품이면 검토 창이 스스로 "아무것도"를 말하고 끝낸다(그것이 사실이다).
     */
    private var pendingAiNarrativeShow = false
    private var pendingAiNarrativeBulkShow = false
    // 마지막으로 동적 폼 구성+값 적재가 끝난 스피너 위치 — 현재 선택과 일치할 때만 게이트를 연다
    private var lastHydratedNovelPos = -1
    /** 작품 스피너 콜백의 폼 구성 — 마지막 선택만 살아남는다([LatestOnlyLauncher] KDoc). */
    private val novelFormLauncher = LatestOnlyLauncher()
    // DB 필드값 적재(loadFieldValues) 중 프로그램적 setText가 더티를 세우지 않도록
    // (기존 캐릭터를 열기만 해도 미저장 상태가 되던 가짜 양성 차단)
    private var suppressFieldDirty = false

    /**
     * 초기 적재가 **적재 전에 사용자가 만진 칸**을 덮지 못하게 막는다 (B-268).
     *
     * `onViewCreated`는 동기로 끝나 위젯과 워처가 곧바로 살아나는데 기존 캐릭터의 값은
     * 코루틴 안에서 온다(질의 셋을 차례로 지난다). 그 사이에 적은 것을 `fillForm`이
     * 조건 없이 덮던 것이 이 판정기가 닫는 구멍이다 — 판정 규칙은 [InitialHydrationGuard].
     *
     * **뷰 수명마다 새로 만든다.** 뷰가 다시 서면 위젯도 워처도 새것이고 적재도 처음부터
     * 다시 도므로, 지난 뷰에서 만져진 칸 목록을 물려받으면 이번 적재가 통째로 막힌다.
     */
    private var hydrationGuard = InitialHydrationGuard()

    /**
     * 작품 스피너에 **손가락이 닿았는가** (B-268) — [InitialHydrationGuard]에 *골랐다*를
     * 알릴지 가르는 절반이다. 나머지 절반은 뒤이어 오는 `onItemSelected`이고, **둘이 다
     * 있어야** 사용자 선택이다. 소비되면 곧바로 내린다.
     */
    private var novelSpinnerTouched = false

    /**
     * 이 폼을 연 때 저장돼 있던 값 — 저장이 고친 항목만 쓰는 기준이다([CharacterFormBase]). 적재가 끝나기
     * 전과 새 캐릭터에서는 null이다. **폼 상태의 하나다**(R-41) — `saveFormState`·`collectDraft`·`applyDraft`.
     */
    private var formBase: CharacterFormBase? = null

    /** 회전·화면 이동 복귀가 되살린 기준. 되살린 칸은 지금 값이 아니라 이것과 견줘야 한다. */
    private var restoredBase: CharacterFormBase? = null

    // 보충 모드
    private var supplementMode = false
    private var supplementIndex = 0
    private var supplementIds = longArrayOf()
    private var supplementIssueLabels: String? = null

    private val imagePickerLauncher = registerForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) imageStrip.importUris(uris)
    }

    /**
     * 시트에서 오는 결과를 **`onCreate`에서** 듣는다 — 뷰 수명주기에 걸면 회전 중에 온
     * 결과를 놓친다(R-65). 라이브러리 피커는 사용자가 그 자리에서 고른 다중 선택을 든다.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFragmentResultListener(ImageLibraryPickerBottomSheet.REQUEST_KEY) { _, bundle ->
            val picked = bundle.getStringArray(ImageLibraryPickerBottomSheet.RESULT_KEY)?.toList()
                ?: return@setFragmentResultListener
            if (picked.isEmpty()) return@setFragmentResultListener
            // 묶음 지도는 **붙이는 시점의 것**을 다시 읽는다 — 시트가 떠 있는 동안 링크가
            // 바뀌었을 수 있고, 낡은 지도로 넓히면 붙는 장수가 시트의 약속과 갈린다.
            viewLifecycleOwner.lifecycleScope.launch {
                val data = viewModel.getLibraryImages()
                if (!isAdded || _binding == null) return@launch
                attachLibraryImages(picked, data.metas)
            }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCharacterEditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        saveFormState(outState)
    }

    /**
     * 폼 상태를 한 벌로 담는다 — 회전·프로세스 재생성([onSaveInstanceState])과 화면 이동
     * 복귀([pendingViewState] — onDestroyView)가 **같은 내용**을 들어야 두 경로의 복원이
     * 갈리지 않는다.
     */
    private fun saveFormState(outState: Bundle) {
        outState.putStringArrayList("imagePaths", ArrayList(imageStrip.paths))

        // 동적 필드 입력값 보존.
        // 폼이 실제로 적재된 상태였는지도 함께 남긴다 — 적재 전에 회전하면 빈 Bundle이 저장되는데,
        // 복원 쪽이 그것을 "값이 없다"로 읽으면 DB 적재를 건너뛰어 필드값이 전량 삭제된다.
        val fieldValues = Bundle()
        // `lastHydratedNovelPos >= 0`도 함께 본다 (B-267) — 폼을 **짓기만 하고 값을 아직
        // 안 채운** 창(buildForm과 loadFieldValues 사이는 suspend로 벌어져 있다)에서 회전하면
        // 위젯이 비어 있는데, 그것을 "적재됐다"로 적으면 빈 묶음이 진실 행세를 한다.
        val hydrated = ::formBuilder.isInitialized && formBuilder.fieldDefinitions.isNotEmpty() &&
            lastHydratedNovelPos >= 0
        if (::formBuilder.isInitialized) formBuilder.saveStateTo(fieldValues)
        outState.putBundle("fieldValues", fieldValues)
        outState.putBoolean(STATE_FIELDS_HYDRATED, hydrated)
        // 이 묶음의 주인 작품 (B-267) — 복원 쪽이 **같은 작품의 콜백만** 소비하게 하는 열쇠다.
        //
        // 스피너의 *현재 선택*이 아니라 [lastHydratedNovelPos]로 적는다: 위의 값들은 **폼
        // 위젯에서 읽은 것**이고 그 폼은 그 위치 기준으로 지어졌다. 사용자가 작품을 막 바꿔
        // 재구성이 진행 중이면 둘이 갈리고, 그때 스피너를 믿으면 **옛 폼의 값에 새 작품의
        // 이름표**가 붙는다. 겸해서 이 경로는 스피너를 읽지 않으므로 **뷰가 이미 죽은
        // 백스택 조각의 onSaveInstanceState에서도 안전하다**(그 자리는 `_binding`이 null이라
        // 아래 드래프트 저장이 명시적으로 막혀 있는 바로 그 경로다).
        outState.putLong(
            STATE_FIELD_VALUES_NOVEL,
            novels.getOrNull(lastHydratedNovelPos - 1)?.id ?: -1L
        )

        // "지우기로 했다"와 "대표로 골랐다"도 폼 상태다 (B-170) — imagePaths만 싣고 이 둘을
        // 빠뜨리면, *뺐다는 사실*은 살아남고 *지우기로 했다는 사실*만 사라지는 비대칭이 된다
        // (사용자가 명시적으로 고른 조작이 말없이 무시되는 것 — 개발 의도 2번의 정면 위반).
        outState.putStringArrayList(STATE_PENDING_DELETES, ArrayList(imageStrip.pendingDeletes))
        outState.putString(STATE_REPRESENTATIVE, imageStrip.representativePath)
        (formBase ?: restoredBase)?.let { outState.putString(STATE_BASE, it.encode()) }

        // "은행에서 이 항목을 골랐다"도 폼 상태다 (B-124 ⓐ · R-41). 이름 글자만 살아남고
        // 어느 항목을 골랐는지가 사라지면 저장이 자동 대조로 조용히 강등된다 —
        // 동명 항목이 둘일 때 고른 것과 다른 것이 걸리는, B-170과 같은 부류의 비대칭이다.
        pendingNameBankEntryId?.let { outState.putLong(STATE_NAME_BANK_ENTRY, it) }

        // 미저장 입력 전체 — 복귀 시 무음 복원의 재료(B-169). 드래프트와 같은 그릇을 쓰는
        // 것은 적용 경로([applyDraft])를 하나로 두기 위해서다(두 벌이면 갈린다).
        if (hasUnsavedChanges && _binding != null && ::formBuilder.isInitialized) {
            outState.putString(STATE_DRAFT, gson.toJson(collectDraft()))
        }
        outState.putBoolean(STATE_HAD_UNSAVED, hasUnsavedChanges)
    }

    /**
     * 영구 드래프트 자동저장 (B-6).
     * onSaveInstanceState는 태스크 제거 시 소실되므로, 화면 이탈 시점(onPause)에
     * 미저장 변경이 있으면 SharedPreferences 드래프트로도 기록한다.
     */
    override fun onPause() {
        super.onPause()
        if (_binding == null || suppressDraftSave || !hasUnsavedChanges) return
        val ctx = context?.applicationContext ?: return
        CharacterDraftPrefs.save(ctx, characterId, collectDraft())
    }

    private fun collectDraft(): CharacterDraftPrefs.Draft {
        // 미지정을 -1L로 적는 것은 **드래프트 형식의 사정**이다(nullable을 쓰지 않는다) —
        // 고르는 계산 자체는 저장 스냅샷과 같은 함수에서 온다.
        val selectedNovelId = selectedNovelId() ?: -1L
        val fieldValues = formBuilder.widgetStateStrings()
        return CharacterDraftPrefs.Draft(
            name = binding.editName.text.toString(),
            firstName = binding.editFirstName.text.toString(),
            lastName = binding.editLastName.text.toString(),
            anotherName = binding.editAnotherName.text.toString(),
            tags = binding.editTags.text.toString(),
            memo = binding.editMemo.text.toString(),
            novelId = selectedNovelId,
            imagePaths = imageStrip.paths.toList(),
            fieldValues = fieldValues,
            savedAt = System.currentTimeMillis(),
            // B-170 — 이 둘이 빠져 있던 것이 결함의 본체다(Draft KDoc).
            pendingDeletePaths = imageStrip.pendingDeletes,
            representativePath = imageStrip.representativePath,
            // R-41 — 새 폼 상태 필드는 세 자리에 함께 등재한다(여기가 둘째).
            nameBankEntryId = pendingNameBankEntryId,
            base = formBase
        )
    }

    /** 저장 완료/명시적 폐기 시 드래프트 제거 + 이후 onPause의 재기록 차단 */
    private fun clearDraft() {
        suppressDraftSave = true
        val ctx = context?.applicationContext ?: return
        CharacterDraftPrefs.clear(ctx, characterId)
    }

    /** 태스크 제거 등으로 살아남은 미저장 드래프트가 있으면 복원 제안 (B-6) */
    private fun maybeOfferDraftRestore() {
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
                // 저장된 드래프트만 버림 — 이후 새 변경은 다시 자동저장된다
                CharacterDraftPrefs.clear(ctx, characterId)
            }
            .setNeutralButton(R.string.draft_restore_later, null)
            .show()
    }

    private fun applyDraft(draft: CharacterDraftPrefs.Draft) {
        if (_binding == null) return
        binding.editName.setText(draft.name)
        binding.editFirstName.setText(draft.firstName)
        binding.editLastName.setText(draft.lastName)
        binding.editAnotherName.setText(draft.anotherName)
        binding.editTags.setText(draft.tags)
        binding.editMemo.setText(draft.memo)

        // 이미지 경로: DB 적재와 같은 목록으로 되살린다 (회전 복원과 같은 규칙 — restorablePaths KDoc)
        if (draft.imagePaths.isNotEmpty()) {
            val validated = CharacterImageStripController.restorablePaths(draft.imagePaths)
            imageStrip.setPaths(validated)
        }

        // "지우기로 했다"·"대표로 골랐다"의 복원 (B-170). null은 *기록되지 않았다*이지
        // *없앴다*가 아니다 — 옛 드래프트(칸이 없던 시절)에서 없는 사실을 지우기로 넓혀
        // 읽으면 그것이 새 데이터 유실이다(Draft KDoc의 계약).
        draft.pendingDeletePaths?.let { pending ->
            imageStrip.restorePendingDeletes(
                CharacterImageStripController.restorablePaths(pending)
            )
        }
        draft.representativePath?.let { imageStrip.setRepresentativePath(it) }
        // R-41 — 세 자리 중 셋째. null은 *고른 적 없다*이지 *고르기를 취소했다*가 아니다.
        draft.nameBankEntryId?.let { pendingNameBankEntryId = it }
        // 초안의 값은 초안을 쓰던 때의 기준과 견준다. null은 이 칸이 없던 초안이다 — 지금 값이 기준이 된다.
        if (characterId != -1L) draft.base?.let { formBase = it }

        // 동적 필드: 회전 복원과 동일한 지연 소비 메커니즘(pendingFieldValues) 재사용.
        // **빈 값 묶음은 보관하지 않는다** — 폼 적재 전에 담긴 드래프트가 그 모양인데,
        // 빈 묶음을 소비하면 DB 적재를 건너뛰어 필드값이 전량 삭제된다(saveFormState의
        // STATE_FIELDS_HYDRATED가 막는 것과 같은 무음 유실의 드래프트판).
        if (draft.fieldValues.isNotEmpty()) {
            // 무소속(`-1L`)에도 폼이 있다 — 전역 구역의 필드를 그린다(B-119 확장). 종전에는
            // `novelId != -1L`을 요구해 **무소속 캐릭터만 드래프트 복원이 동적 필드를 통째로
            // 건너뛰었다**(B-267의 형제 — 같은 배선의 다른 구멍).
            val novelIndex = novels.indexOfFirst { it.id == draft.novelId }
            val targetPos = when {
                draft.novelId == -1L -> 0        // 무소속 — 스피너 0번이 그 폼이다
                novelIndex >= 0 -> novelIndex + 1
                else -> -1                       // 지워진 작품 — 되살릴 자리가 없다
            }
            if (targetPos >= 0) {
                val bundle = Bundle()
                draft.fieldValues.forEach { (k, v) -> bundle.putString(k, v) }
                // **폼이 이 작품 기준으로 적재까지 끝났는가**는 [lastHydratedNovelPos]가 안다
                // (B-267). 종전에는 스피너의 선택 위치로 봤는데, 스피너는 이미 옮겨 갔고 폼은
                // 아직 앞 작품(또는 전역)의 것인 순간이 **실제로 있다** — 그때 즉시 적용하면
                // 곧 이어지는 buildForm이 그 위젯들을 통째로 갈아 끼워 복원이 증발한다.
                if (lastHydratedNovelPos == targetPos && formBuilder.fieldDefinitions.isNotEmpty()) {
                    // 해당 작품 기준으로 폼이 이미 빌드·적재됨 — 즉시 적용
                    formBuilder.restoreFieldValues(bundle)
                } else {
                    // 스피너 콜백의 buildForm 이후 소비되도록 보관 — 주인 작품을 함께 적는다
                    pendingFieldValues = bundle
                    pendingFieldValuesNovelId = draft.novelId
                    pendingFieldValuesClean = false   // 드래프트는 곧 미저장 입력이다
                    binding.spinnerNovel.setSelection(targetPos)
                }
            }
        }

        hasUnsavedChanges = true
        updateSaveButtonState()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        characterId = arguments?.getLong("characterId", -1L) ?: -1L
        presetNovelId = arguments?.getLong("novelId", -1L) ?: -1L
        supplementMode = arguments?.getBoolean("supplementMode", false) ?: false
        supplementIndex = arguments?.getInt("supplementIndex", 0) ?: 0
        supplementIds = arguments?.getLongArray("supplementIds") ?: longArrayOf()
        supplementIssueLabels = arguments?.getString("supplementIssueLabels")

        imageStrip = CharacterImageStripController(
            fragment = this,
            recyclerViewGetter = { _binding?.imageRecyclerView },
            navOriginDestId = R.id.characterEditFragment,
            // 이미지도 적재가 덮을 수 있는 폼 상태다 (B-268) — 적재 **전에** 붙인 것이면
            // 그 사실을 적어 두고, 적재 **중의** 프로그램적 교체면 더티를 세우지 않는다.
            onChanged = {
                if (hydrationGuard.onFieldChanged(InitialHydrationGuard.KEY_IMAGES)) {
                    hasUnsavedChanges = true
                    updateSaveButtonState()
                }
            },
            onRemoved = { refreshRecommendations() }
        )

        formBuilder = DynamicFieldFormBuilder(
            containerGetter = { binding.dynamicFormContainer },
            contextGetter = { context },
            scopeGetter = { viewLifecycleOwner.lifecycleScope },
            isAlive = { _binding != null && isAdded },
            fragmentManagerGetter = { if (isAdded) childFragmentManager else null },
            viewModel = viewModel,
            onFieldChanged = {
                if (!suppressFieldDirty) {
                    hasUnsavedChanges = true
                    updateSaveButtonState()
                }
            }
        )
        // 실루엣 편집기는 폼이 이 캐릭터의 작품으로 다 선 뒤에만 *필드가 없다*고 판정한다 —
        // 회전 복원의 첫 콜백이 짓는 전역 필드 폼을 보고 닫던 결함(S6 에뮬레이터).
        // 저장 게이트로는 모자란다: 신규 캐릭터는 게이트가 처음부터 열려 있다.
        formBuilder.colorImages = { imageStrip.paths.toList() }
        // 캐릭터별 색(설계 color_owner_override 6-1) — 이 캐릭터의 짝을 관측하고 폼의 저장 전 짝을 든다.
        formBuilder.bindOwner(characterId)
        formBuilder.formSettled = {
            novelSelectionSettled && _binding?.spinnerNovel?.selectedItemPosition == formBuildPosition
        }
        // ✨ AI 필드 추천 — 필드별(폼 인라인 버튼) + 전체(폼 상단 버튼) 이중 진입 (원칙 04)
        formBuilder.aiSuggestHandler = { field ->
            // 경로 분기의 단일 소스는 필드 속성이다(사용자가 직접 정하고, 자동은 표시 형식으로 판단).
            // 서술형은 긴 글 전용 경로 — 짧은 값 추천기에 산문을 끼워 넣으면 둘 다 망가진다.
            if (com.novelcharacter.app.data.model.NarrativeMode.isNarrative(field)) {
                NarrativeWriteSheet.show(
                    this, field, characterId, formBuilder, viewModel,
                    imageStrip.paths.toList(), imageStrip.representativePath
                ) { buildAiContext() }
            } else {
                AiFieldSuggestSheet.showForField(
                    this, field, formBuilder, viewModel, characterId,
                    imageStrip.paths.toList(), imageStrip.representativePath
                ) { buildAiContext() }
            }
        }
        binding.btnAiSuggest.setOnClickListener {
            AiFieldSuggestSheet.showForCharacter(
                this, formBuilder, viewModel, characterId,
                // 보충 플로우에서는 기대치 조정 한 줄 — AI가 메울 수 있는 미흡은 필드 값뿐 (A-3 §5-1)
                extraNote = if (supplementMode) getString(R.string.ai_supplement_scope_note) else null,
                imagePaths = imageStrip.paths.toList(),
                representativePath = imageStrip.representativePath,
                // 서술형 일괄 초안으로 넘어가는 길 (B-45) — **제외 고지를 누른 그 자리에서 준다.**
                // 별도 버튼을 세우지 않는 이유는 여기가 사용자가 "서술형은 빠졌다"를 처음 아는
                // 자리이기 때문이다. 알게 된 자리와 고치는 자리가 떨어져 있으면 조작 마찰이다.
                onNarrativeBulk = {
                    NarrativeBulkSheet.show(
                        this, formBuilder, viewModel, characterId,
                        imageStrip.paths.toList(), imageStrip.representativePath
                    ) { buildAiContext() }
                }
            ) { buildAiContext() }
        }
        // AI 추천 실행 상태·결과 관측 — 실행은 VM(회전 생존)이 수행하므로 진행 다이얼로그와
        // 결과 다이얼로그가 화면 재생성을 넘어 복원된다. 결과 소비(clear)는 다이얼로그 액션 시점.
        viewModel.aiSuggestRunning.observe(viewLifecycleOwner) { running ->
            if (running == true && viewModel.aiSuggestResult.value == null) {
                if (aiProgressDialog == null) {
                    aiProgressDialog = com.novelcharacter.app.ui.common.TaskProgressDialog.show(
                        requireContext(),
                        aiRequests = true,
                        titleRes = R.string.ai_field_suggest_title,
                        total = viewModel.aiSuggestProgress.value?.second ?: 0,
                        stageRes = R.string.ai_field_running,
                        // 청크 하나뿐이면(필드별 ✨) 취소가 그 한 요청이 끝나기 전까지는 아무
                        // 효과가 없다 — 이미지 일괄 태깅의 마지막 배치도 같은 성질이라(취소해도
                        // 이미 나간 그 배치는 끝까지 받는다) 새로운 예외가 아니다. 항상 제공한다.
                        onCancel = { viewModel.cancelAiSuggestRun() }
                    )
                }
            } else {
                aiProgressDialog?.dismiss()
                aiProgressDialog = null
            }
        }
        viewModel.aiSuggestProgress.observe(viewLifecycleOwner) { (done, total) ->
            if (total > 0) aiProgressDialog?.update(done, total)
        }
        viewModel.aiSuggestResult.observe(viewLifecycleOwner) { run ->
            if (run != null) {
                AiFieldSuggestSheet.showResult(this, formBuilder, viewModel, run) { buildAiContext() }
            }
        }
        // 서술형 작성 — 진행 다이얼로그는 추천 경로와 공유한다(동시 실행은 VM이 막는다).
        // 이쪽은 청크 개념 자체가 없다(요청 하나가 전부) — 취소를 붙여도 막을 '다음 요청'이
        // 원리적으로 없어 항상 헛돈다. 그래서 여기만 취소를 붙이지 않는다.
        viewModel.aiNarrativeRunning.observe(viewLifecycleOwner) { running ->
            if (running == true) {
                if (aiProgressDialog == null) {
                    aiProgressDialog = com.novelcharacter.app.ui.common.TaskProgressDialog.show(
                        requireContext(),
                        aiRequests = true,
                        titleRes = R.string.ai_field_suggest_title,
                        total = 1,
                        stageRes = R.string.ai_field_running
                    )
                }
            } else {
                aiProgressDialog?.dismiss()
                aiProgressDialog = null
            }
        }
        viewModel.aiNarrativeResult.observe(viewLifecycleOwner) { run ->
            if (run == null) return@observe
            if (deferUntilFormStands { pendingAiNarrativeShow = true }) return@observe
            showNarrativeResult(run)
        }
        // 서술형 일괄 초안 (B-45) — 진행 표시가 다른 AI 경로와 다르다: 필드마다 요청 하나라
        // 체감이 길어, 몇 번째를 쓰는 중인지 보이지 않으면 멈춘 것으로 읽힌다. 대상이 둘
        // 이상일 때가 흔한 경로라 여기는 항상 취소를 붙인다.
        viewModel.aiNarrativeBulkRunning.observe(viewLifecycleOwner) { running ->
            if (running == true) {
                if (aiBulkProgressDialog == null) {
                    aiBulkProgressDialog = com.novelcharacter.app.ui.common.TaskProgressDialog.show(
                        requireContext(),
                        aiRequests = true,
                        titleRes = R.string.ai_narrative_bulk_title,
                        total = viewModel.aiNarrativeBulkProgress.value?.second ?: 0,
                        stageRes = R.string.ai_narrative_bulk_stage,
                        onCancel = { viewModel.cancelAiNarrativeBulkRun() }
                    )
                }
            } else {
                aiBulkProgressDialog?.dismiss()
                aiBulkProgressDialog = null
            }
        }
        viewModel.aiNarrativeBulkProgress.observe(viewLifecycleOwner) { (done, total) ->
            if (total > 0) {
                aiBulkProgressDialog?.update(
                    done, total, stage = getString(R.string.ai_narrative_bulk_running, done, total)
                )
            }
        }
        viewModel.aiNarrativeBulkResult.observe(viewLifecycleOwner) { run ->
            if (run == null) return@observe
            if (deferUntilFormStands { pendingAiNarrativeBulkShow = true }) return@observe
            showNarrativeBulkResult(run)
        }

        // 데이터 처리 결과 알림 (B-29) — **이 화면에는 이 관측이 없었다.**
        // 사건 편집 창은 상세 화면과 편집 화면 **양쪽**에서 뜨는데 결과 채널을 상세만 보고
        // 있어서, 같은 조작이 어디서 떴느냐에 따라 알려지기도 하고 침묵하기도 했다.
        // ViewModel이 결과를 내도 관측이 없으면 아무 데도 닿지 않으므로, 고지 배선은
        // ViewModel 쪽만으로 끝나지 않는다.
        viewModel.result.observe(viewLifecycleOwner) { result ->
            result?.let {
                notifyResult(it)
                viewModel.clearResult()
            }
        }

        saveCoordinator = CharacterSaveCoordinator(
            fragment = this,
            viewModel = viewModel,
            // 순차 보충 모드는 기존 동작 유지: 중복 이름 검사 생략
            checkDuplicates = !supplementMode,
            host = object : CharacterSaveCoordinator.Host {
                override fun snapshot() = formSnapshot()
                override fun collectFieldValues(characterId: Long) = formBuilder.collectFieldValues(characterId)
                override fun colorNamesForSave() = formBuilder.colorNamesForSave()
                override fun ownerColorsForSave() = formBuilder.ownerColorsForSave()
                override fun coveredFieldDefinitionIds() = formBuilder.coveredFieldDefinitionIds()
                override fun validateRequiredFields() = formBuilder.validateRequiredFields()
                override fun emptyRequiredNoticeCount() = formBuilder.emptyRequiredNoticeCount()
                override fun editingCharacterId() = characterId
                override fun existingCharacter() = existingCharacter
                // 저장 게이트가 닫혀 있으면 폼이 아직 이 캐릭터의 값으로 다 서지 않았다.
                override fun openedForm() = formBase.takeIf { saveGateOpen }
                override fun fieldEdits() = formBuilder.fieldEdits()
                override fun onSavingChanged(saving: Boolean) {
                    if (_binding == null) return
                    // **저장 게이트를 함께 본다** — 이 신호는 이제 `LiveData` 관측으로 오고,
                    // 관측은 뷰가 STARTED가 될 때 현재 값(`false`)을 **한 번 그냥 흘린다.**
                    // 게이트만 보고 껐던 버튼을 그 방출이 도로 켜므로, 태그·필드값이 적재되기
                    // 전에 저장이 가능해지고 그 저장은 빈 스냅샷으로 기존 데이터를 지운다
                    // (형제 `RandomSupplementFragment`가 같은 자리에서 같이 AND 한다).
                    if (supplementMode) binding.btnSaveAndNext.isEnabled = !saving && saveGateOpen
                    else binding.btnSave.isEnabled = !saving && saveGateOpen
                }
                override fun onSaved(savedCharacterId: Long) {
                    clearDraft()
                    if (!isAdded || view == null) return
                    if (supplementMode) navigateToNextSupplement()
                    else findNavController().popBackStack()
                }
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
                override fun requestedNameBankEntryId() = pendingNameBankEntryId
                override fun deathWhileAliveLinked() = formBuilder.deathLinkForSave()
                override fun onNameBankLinkApplied() {
                    // 한 저장이 한 번만 쓴다 — 남겨 두면 다음 저장이 옛 선택을 다시 걸려 든다.
                    pendingNameBankEntryId = null
                }
            }
        )
        saveCoordinator.registerResultListeners() // 회전 안전(P1-A): 결과 리스너를 onViewCreated에서 1회 등록
        showLifeDateQuestions(viewModel.lifeDates)

        if (supplementMode) {
            setupSupplementMode()
        }

        // 복원 원천은 둘이다 (B-169): 회전·프로세스 재생성은 savedInstanceState, **화면 이동
        // 복귀(백스택)는 pendingViewState** — 종전에는 뒤엣것이 없어 뷰어에 갔다 오는 것만으로
        // 폼이 DB로 롤백됐다. 회전은 둘 다 있고 내용이 같다([saveFormState] 한 벌).
        val restoreSource = savedInstanceState ?: pendingViewState
        pendingViewState = null
        formBase = null
        restoredBase = CharacterFormBase.decode(restoreSource?.getString(STATE_BASE))

        // Restore imagePaths from saved state (빈 칸만 뺀다 — restorablePaths KDoc)
        restoreSource?.getStringArrayList("imagePaths")?.let { saved ->
            val validated = CharacterImageStripController.restorablePaths(saved)
            imageStrip.setPaths(validated)
            restoredFromSavedState = true
        }
        // 회전 시점에 동적 폼이 아직 적재되지 않았다면 그때 저장된 빈 Bundle은 "값이 없다"가
        // 아니라 "아직 모른다"다. 그걸 복원값으로 소비하면 DB 적재 경로를 건너뛰어 폼이 빈 채로
        // 남고, 저장이 폼 커버 범위의 필드값을 전량 삭제한다 (N2와 같은 무음 유실의 다른 문).
        pendingFieldValues = if (restoreSource?.getBoolean(STATE_FIELDS_HYDRATED) == true) {
            restoreSource.getBundle("fieldValues")
        } else {
            null
        }
        // 묶음의 주인 작품도 함께 꺼낸다 (B-267) — 이것이 없으면 부트스트랩 콜백이 남의
        // 묶음을 열고 비운다(아래 스피너 콜백의 주석이 그 경로를 적고 있다).
        pendingFieldValuesNovelId = if (pendingFieldValues != null) {
            restoreSource?.getLong(STATE_FIELD_VALUES_NOVEL, -1L) ?: -1L
        } else {
            -1L
        }
        restoredHadUnsaved = restoreSource?.getBoolean(STATE_HAD_UNSAVED, true) ?: true
        pendingFieldValuesClean = pendingFieldValues != null && !restoredHadUnsaved

        binding.toolbar.setNavigationOnClickListener { handleBackPress() }

        // 시스템 뒤로가기 버튼 인터셉트
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner,
            object : androidx.activity.OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBackPress()
                }
            }
        )
        binding.toolbar.title = if (characterId == -1L) getString(R.string.add_character) else getString(R.string.edit_character)

        setupImageButton()
        setupRecommendations()
        setupSaveButton()
        setupNameBankButton()
        setupNameSuggestButton()
        setupLinkedRecords()
        // 적재 판정기는 뷰 수명 단위다 (B-268) — 위젯도 워처도 새것이고 적재도 처음부터
        // 다시 도는데, 지난 뷰에서 만져진 칸 목록을 물려받으면 이번 적재가 통째로 막힌다.
        // **워처를 달기 전에** 세운다. 뒤에 두면 그 사이에 뜬 신호가 지난 뷰의 판정기
        // (이미 `SETTLED`다)를 보고 사용자 편집 행세를 한다.
        hydrationGuard = InitialHydrationGuard()
        setupChangeTracking()

        // Show restored images if any (from rotation)
        if (imageStrip.paths.isNotEmpty()) {
            imageStrip.refresh()
        }

        // 저장 게이트는 뷰 수명 단위로 다시 잠근다. 게이트 3필드는 프래그먼트 필드라
        // 뷰만 재생성되는 복귀(이미지 뷰어 등 전진 내비, 보충 체인 뒤로가기, 탭 전환)에도
        // 살아남는데, 아래의 버튼 비활성화는 뷰마다 다시 실행된다. 지난 뷰에서 열린 래치가
        // 남아 있으면 maybeOpenSaveGate가 첫 줄에서 반환해 버튼이 영영 다시 켜지지 않고,
        // 재적재 더티 억제(initialHydration = !saveGateOpen)도 같은 래치를 보고 어긋난다.
        saveGateOpen = false
        initialLoadsDone = false
        lastHydratedNovelPos = -1
        novelSelectionSettled = false
        formBuildPosition = -1
        novelSpinnerTouched = false

        // 기존 캐릭터는 초기 적재 완료까지 저장 차단 (maybeOpenSaveGate가 다시 연다)
        if (characterId != -1L) {
            if (supplementMode) binding.btnSaveAndNext.isEnabled = false
            else binding.btnSave.isEnabled = false
        } else {
            saveGateOpen = true
        }

        viewLifecycleOwner.lifecycleScope.launch {
            loadNovels()
            if (characterId != -1L) {
                loadExistingCharacter()
                if (_binding == null) return@launch
                initialLoadsDone = true
                maybeOpenSaveGate()
            } else {
                // 신규는 덮을 DB 값이 없다 — 국면만 닫는다 (B-268). 안 닫으면 판정기가
                // 계속 *"적재 전"*이라 여겨 이후 편집을 초기 편집으로 적어 둔다.
                hydrationGuard.endHydration()
            }
            if (restoreSource != null) {
                // **무음 복원** (B-169) — 같은 세션의 상태가 눈앞에 있는데 *되찾겠냐고* 묻는
                // 것이 종전의 마찰이었다(사용자가 잃은 적 없는 것이다 — 원칙 04). DB 적재
                // 뒤에 얹어야 하므로 여기이고, 적용 경로는 드래프트와 같은 한 벌이다.
                restoreFormStateSilently(restoreSource)
            } else {
                // 조각이 새로 났다 = 진짜 새 진입이거나 태스크 종료 후다(설계 물음 ⓒ의
                // 구별) — 영구 드래프트는 세션을 넘은 값이라 종전대로 **묻는다** (B-6).
                maybeOfferDraftRestore()
            }
            // 작품 선택이 이 캐릭터의 것으로 정해졌다(DB 적재·무음 복원 뒤). 그 전에 지어진
            // 폼을 보고 미뤘던 실루엣 편집기 판정을 여기서 한 번 더 본다.
            novelSelectionSettled = true
            formBuilder.dismissOrphanedSilhouetteEditor()
        }
        // 마지막 줄이어야 한다 — 이 뒤로 플랫폼의 뷰 상태 복원만 돈다([restoringViewState]).
        restoringViewState = true
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)
        restoringViewState = false
    }

    /**
     * 화면 이동·회전 복귀의 무음 복원 (B-169·B-170) — [saveFormState]가 담은 것을 되살린다.
     *
     * 이미지·필드값 묶음은 onViewCreated 앞머리가 이미 복원했고([restoredFromSavedState] ·
     * [pendingFieldValues]), 여기서는 나머지를 얹는다: 미저장 입력 전체(있을 때만 — 없으면
     * DB 값이 곧 진실이라 얹을 것이 없다)와 **삭제 예약·대표 지정**(미저장 여부와 무관하게
     * 폼 상태다 — 회전만 해도 ☆이 풀리던 것이 이 두 줄로 닫힌다).
     */
    private fun restoreFormStateSilently(state: Bundle) {
        if (_binding == null) return
        state.getString(STATE_DRAFT)?.let { json ->
            val draft = try {
                gson.fromJson(json, CharacterDraftPrefs.Draft::class.java)
            } catch (_: Exception) {
                null
            }
            draft?.let { applyDraft(it) }
        }
        state.getStringArrayList(STATE_PENDING_DELETES)?.let { pending ->
            imageStrip.restorePendingDeletes(
                CharacterImageStripController.restorablePaths(pending)
            )
        }
        state.getString(STATE_REPRESENTATIVE)?.let { imageStrip.setRepresentativePath(it) }
        // 은행에서 고른 항목 (B-124 ⓐ). `containsKey`로 보는 이유는 **없는 것과 0이 다른
        // 사실**이기 때문이다 — `getLong`의 기본값 0L을 그대로 받으면 고른 적 없는 폼이
        // *id 0번을 골랐다*고 말하게 된다(R-36이 엑셀 열에서 가른 것과 같은 축).
        if (state.containsKey(STATE_NAME_BANK_ENTRY)) {
            pendingNameBankEntryId = state.getLong(STATE_NAME_BANK_ENTRY)
        }
    }

    /**
     * 폼이 아직 안 섰으면 [remember]로 미루고 `true`를 돌려준다.
     *
     * **게이트가 이미 열렸으면 미루지 않는다** — 그때 폼이 비어 있는 것은 *그 작품에 필드가
     * 없다*는 사실이고, 미뤄 두면 꺼낼 자리가 영영 오지 않는다(R-65 ⓑ가 이름 붙인 실패).
     */
    private inline fun deferUntilFormStands(remember: () -> Unit): Boolean {
        if (saveGateOpen || formBuilder.fieldDefinitions.isNotEmpty()) return false
        remember()
        return true
    }

    private fun showNarrativeResult(run: CharacterViewModel.AiNarrativeRun) {
        NarrativeWriteSheet.showResult(this, formBuilder, viewModel, run, characterId) { id ->
            formBuilder.fieldDefinitions.firstOrNull { it.id == id }
        }
    }

    private fun showNarrativeBulkResult(run: CharacterViewModel.AiNarrativeBulkRun) {
        NarrativeBulkSheet.showResult(this, formBuilder, viewModel, run, characterId) { id ->
            formBuilder.fieldDefinitions.firstOrNull { it.id == id }
        }
    }

    /**
     * 초기 적재가 끝나고, 동적 폼이 현재 선택된 작품 기준으로 구성·적재 완료된 순간 저장을 연다.
     * 스피너 콜백 코루틴과 초기 적재 코루틴 중 무엇이 먼저 끝나도 동작한다(양방향 래치).
     */
    private fun maybeOpenSaveGate() {
        if (saveGateOpen || !initialLoadsDone) return
        val b = _binding ?: return
        if (lastHydratedNovelPos != b.spinnerNovel.selectedItemPosition) return
        saveGateOpen = true
        if (supplementMode) b.btnSaveAndNext.isEnabled = true else b.btnSave.isEnabled = true
        // 폼이 다 선 지금이 미뤄 둔 유료 응답을 열 수 있는 첫 시점이다 (R-38).
        if (pendingAiNarrativeShow) {
            pendingAiNarrativeShow = false
            viewModel.aiNarrativeResult.value?.let { showNarrativeResult(it) }
        }
        if (pendingAiNarrativeBulkShow) {
            pendingAiNarrativeBulkShow = false
            viewModel.aiNarrativeBulkResult.value?.let { showNarrativeBulkResult(it) }
        }
        // **폼이 이 캐릭터의 값으로 다 선 시점**이 곧 칸을 잡을 수 있는 시점이고, 이 자리가
        // 그것을 말하는 유일한 신호다(B-259). 더 일찍 잡으면 부트스트랩 콜백의 **전역 필드**
        // 폼에서 찾다가 *없는 칸*이라고 잘못 말한다 — B-267이 그 콜백의 성질을 적어 두었다.
        consumeFieldFocus()
    }

    /**
     * 타입이 안 맞는 값을 고치러 온 요청의 착지 (B-259 · R-61).
     *
     * 통계 › 데이터 건강의 타입 불일치 목록에서 캐릭터 줄을 누르면 여기로 온다. 종전에는
     * **상세**로 보내 칸을 못 잡았고, 같은 목록의 줄이 축마다 다르게 동작했다.
     *
     * **실행한 자리에서 지운다**(R-61). 읽은 자리에서 지우면 폼이 서기 전에 화면이 내려갈 때
     * *요청만* 사라지고 사용자는 다시 부탁할 방법이 없다 — 여기가 곧 실행 자리다.
     * 지우지 않으면 회전할 때마다 초점이 다시 튄다.
     *
     * **칸이 없으면 무엇이 없는지 말한다.** 값은 이 캐릭터에 붙어 있는데 그 정의가 다른
     * 구역(다른 세계관·전역)에 살면 이 폼이 그리지 않는다. 조용히 끝내면 누른 사람은 자기가
     * 잘못 눌렀다고 여긴다.
     */
    private fun consumeFieldFocus() {
        val args = arguments ?: return
        val fieldId = args.getLong(FieldValueFixRoute.ARG_FOCUS_FIELD_ID, 0L)
        if (fieldId <= 0L) return
        // **못 잡는 상태에서는 요청을 남긴다 — 지우기 전에 본다.** 여기서 지우고 반환하면
        // 잡지도 말하지도 못한 채 **요청만 사라지고**, 그것이 R-61이 막으려던 바로 그 모양이다.
        // (실무상 이 자리에 닿을 때 폼은 이미 서 있다 — `onViewCreated`가 만든다. 그래도
        //  *조용히 끝나는* 갈래를 코드가 허용하는 채로 두지 않는다.)
        if (!::formBuilder.isInitialized) return
        val fieldName = args.getString(FieldValueFixRoute.ARG_FOCUS_FIELD_NAME).orEmpty()
        args.remove(FieldValueFixRoute.ARG_FOCUS_FIELD_ID)
        args.remove(FieldValueFixRoute.ARG_FOCUS_FIELD_NAME)
        if (formBuilder.focusField(fieldId)) return
        val ctx = context ?: return
        Toast.makeText(
            ctx, getString(R.string.fix_field_not_in_form, fieldName), Toast.LENGTH_LONG
        ).show()
    }

    private suspend fun loadNovels() {
        // **세계관 이름까지 받는다** — 제목만으로는 세계관이 다른 같은 이름 작품을 구별해 주지
        // 못했다(2026.11.07 워크스루 S25 관찰). 이 스피너의 선택은 그 캐릭터의 **동적 필드
        // 구역을 정하는 선택**이라, 잘못 고르면 폼 자체가 다른 필드로 선다.
        novels = viewModel.getAllNovelsList()
        // 이름표는 **겹치는 제목에만** 세계관을 붙인다 — 순서·길이를 바꾸지 않는 것이 계약이고
        // (고른 자리로 `novels`를 되찾는다) 그 계약은 `NovelPickerLabelsTest`가 잠근다.
        // 작품을 고르는 열네 자리가 같은 경로(`novelPickerLabels`)를 지난다.
        val labels = requireContext().novelPickerLabels(novels)
        if (_binding == null || !isAdded) return
        val novelNames = mutableListOf(getString(R.string.no_novel_selected))
        novelNames.addAll(labels)

        val ctx = context ?: return
        val adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_item, novelNames)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerNovel.adapter = adapter

        // 작품 선택 시 해당 universe의 동적 필드 로드
        binding.spinnerNovel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                // 손가락이 닿은 뒤에 온 선택만 *사용자가 골랐다*로 센다 (B-268). 표식은
                // 여기서 내린다 — 남겨 두면 뒤따르는 프로그램적 `setSelection`까지
                // 사용자 선택 행세를 한다.
                if (novelSpinnerTouched) {
                    novelSpinnerTouched = false
                    hydrationGuard.onFieldChanged(InitialHydrationGuard.KEY_NOVEL)
                }
                // **이미 이 자리로 지어 채운 폼이면 다시 짓지 않는다.** 스피너는 같은 자리의
                // 선택을 두 번 알릴 때가 있다(회전 복원 직후 실측 — 프로그램적 선택과 레이아웃이
                // 겹치는 자리). 첫 콜백이 보존 묶음을 소비하고 나면 둘째 콜백은 묶음이 없으니
                // 폼을 새로 지어 **DB 값으로** 채웠다 — 회전이 편집을 되돌리던 둘째 길이다.
                // 진행 중인 콜백이 있으면 건너뛰지 않는다: 그것이 다른 작품의 폼을 짓는 중이면
                // 이 콜백이 그것을 대신해야 한다.
                if (position == lastHydratedNovelPos && !novelFormLauncher.isRunning) {
                    maybeOpenSaveGate()
                    return
                }
                // **앞선 콜백의 코루틴은 취소한다** — 회전 복원에서 초기 콜백(0번 — 전역 폼)이
                // DB 조회로 멈춘 사이 작품 콜백이 폼을 다시 짓고 보존값을 복원하면, 늦게 깬
                // 앞의 것이 **이미 작품 폼이 된** 위젯에 DB 값을 덮고 `lastHydratedNovelPos`도
                // 0으로 되돌렸다. 묶음 소비(B-267)는 맞았는데 그 뒤에 덮였다 — DB가 차가운 첫
                // 회전에서만 보이는 경쟁이라 재현이 들쭉날쭉했다.
                novelFormLauncher.launch(viewLifecycleOwner.lifecycleScope) {
                    // 어느 목록을 그리는가는 `fieldsForNovel` 한 자리가 정한다 (R-33) —
                    // 세계관 없는 작품·작품 미선택 둘 다 전역 구역의 필드를 받는다
                    // (B-119 확장, 2026.08.07 사용자 확정).
                    val novel = if (position > 0) novels[position - 1] else null
                    // 실루엣 편집기의 상대 생성·분포·작품 평균이 이 작품 축으로 모인다.
                    formBuilder.currentNovelId = novel?.id
                    formBuilder.fieldDefinitions = viewModel.fieldsForNovel(novel)
                    if (_binding == null) return@launch
                    formBuildPosition = position
                    formBuilder.buildForm()
                    // AI 추천은 세계관 필드가 대상 — 렌더된 필드가 있을 때만 진입 버튼 노출
                    binding.btnAiSuggest.visibility =
                        if (formBuilder.fieldDefinitions.isEmpty()) View.GONE else View.VISIBLE

                    // 회전·복귀로 보존된 필드값이 있으면 우선 적용, 없으면 DB에서 로드.
                    //
                    // **주인 작품이 같은 콜백만 소비한다** (B-267). 종전 조건은 *"폼이 비어
                    // 있지 않으면 소비"*였고, 그 밑에는 *스피너 초기(position 0) 콜백의 폼은
                    // 비어 있다*는 전제가 깔려 있었다. 그 전제는 B-119 확장(2026.08.07)이
                    // position 0에도 전역 필드를 그리게 하면서 깨졌다 — 전역 목록은 템플릿이
                    // 있으면 저장소가 심으므로(`DefaultFieldTemplateRepository.globalFields`)
                    // 사실상 늘 비어 있지 않고, 그 id 집합은 작품 폼의 것과 겹치지도 않는다
                    // (`getFieldsByUniverseList`는 `universeId = :universeId`뿐이다).
                    // 그래서 부트스트랩 콜백이 묶음을 열어 **한 줄도 복원하지 못한 채** 비웠고,
                    // 뒤따르는 진짜 작품 콜백은 `saved == null`을 보고 DB 값으로 덮었다 —
                    // 회전 한 번에 적던 동적 필드가 통째로 사라지던 경로다(실기기 보고).
                    //
                    // 주인이 아니면 **DB로 적재하고 묶음은 그대로 둔다** — 이 폼에게는 DB가
                    // 진실이고(id가 겹치지 않으므로 복원할 것이 애초에 없다), 묶음은 곧 올
                    // 제 주인의 콜백이 쓴다.
                    val positionNovelId = if (position > 0) novels[position - 1].id else -1L
                    val saved = pendingFieldValues
                    val belongsHere = pendingFieldValuesNovelId == positionNovelId
                    if (saved != null && belongsHere && formBuilder.fieldDefinitions.isNotEmpty()) {
                        // 미저장 입력이 없던 묶음의 되쓰기는 더티를 세우지 않는다
                        // ([pendingFieldValuesClean] — 회전만 해도 뜨던 미저장 경고).
                        val clean = pendingFieldValuesClean
                        if (clean) suppressFieldDirty = true
                        try {
                            formBuilder.restoreOnto(characterId, saved)
                        } finally {
                            if (clean) suppressFieldDirty = false
                        }
                        pendingFieldValues = null
                    } else if (saved == null || !belongsHere) {
                        val existing = existingCharacter
                        if (existing != null) {
                            // 초기 하이드레이션의 DB 값 적재는 사용자 변경이 아니다 — 워처의
                            // 가짜 미저장(캐릭터를 열기만 해도 더티) 차단. 게이트가 열린 뒤의
                            // 재적재(사용자 작품 변경)는 억제하지 않아 기존 더티 보호를 유지한다.
                            // (드래프트 복원은 복원값이 곧 미저장 입력이므로 억제 없음 — 회전 복원의
                            //  억제 여부는 위 갈래가 [pendingFieldValuesClean]로 가린다)
                            val initialHydration = !saveGateOpen
                            if (initialHydration) suppressFieldDirty = true
                            try {
                                formBuilder.loadFieldValues(existing.id)
                            } finally {
                                if (initialHydration) suppressFieldDirty = false
                            }
                        }
                    }

                    lastHydratedNovelPos = position
                    maybeOpenSaveGate()
                    // 선택이 정해지기 전이라 미뤘던 판정을, 정해진 선택의 폼이 선 지금 마저 본다.
                    formBuilder.dismissOrphanedSilhouetteEditor()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        // 미리 지정된 작품이 있으면 선택
        if (presetNovelId != -1L) {
            val index = novels.indexOfFirst { it.id == presetNovelId }
            if (index >= 0) binding.spinnerNovel.setSelection(index + 1)
        }
    }

    /**
     * 기존 캐릭터의 값을 폼에 얹는다 — **적재 전에 사용자가 만진 칸은 건드리지 않는다**(B-268).
     *
     * 질의를 **둘 다 먼저 끝낸 뒤** 적재 창을 연다. 창 안에 `suspend`가 하나라도 있으면
     * 그 지점에 사용자가 적을 수 있는데, 창 안의 워처 신호는 *프로그램적 쓰기*로 취급되므로
     * **그 입력이 기록되지도 않고 더티도 안 선다** — 막으려던 유실이 판정기 안으로 들어온다.
     */
    private suspend fun loadExistingCharacter() {
        existingCharacter = viewModel.getCharacterByIdSuspend(characterId)
        if (_binding == null) return
        val tags = viewModel.getTagsByCharacterList(characterId)
        if (_binding == null) return

        // ── 적재 창 (안에 suspend 없음) ──────────────────────────────────────
        val tagLine = MultiValueInput.format(tags) { it.tag }
        hydrationGuard.beginHydration()
        existingCharacter?.let { fillForm(it) }
        if (hydrationGuard.mayWrite(InitialHydrationGuard.KEY_TAGS)) binding.editTags.setText(tagLine)
        formBase = existingCharacter?.let { baseOf(CharacterFormBase.of(it, tagLine)) }
        hydrationGuard.endHydration()
        // ────────────────────────────────────────────────────────────────────

        // 적재의 프로그램적 setText가 세운 더티는 가짜 양성이라 끈다. **단, 적재 전에
        // 사용자가 만진 칸이 있으면 끄지 않는다** (B-268) — 그것은 진짜 미저장 입력이고,
        // 여기서 끄면 덮지 않고 지켜 낸 값이 *"저장할 것 없음"*이 되어 뒤로가기 확인창도
        // `onPause`의 드래프트 기록도 사라진다. 유실을 조용하게 만들던 자리가 이 한 줄이었다.
        if (!hydrationGuard.hasEarlyEdits()) hasUnsavedChanges = false
        updateSaveButtonState()
    }

    /** 방금 채운 칸은 지금 값이 기준이고, 되살린 값이 남은 칸은 그 값을 채웠던 때가 기준이다. */
    private fun baseOf(now: CharacterFormBase): CharacterFormBase {
        val restored = restoredBase ?: return now
        val g = hydrationGuard
        fun <T> pick(key: String, value: (CharacterFormBase) -> T): T = value(if (g.mayWrite(key)) now else restored)
        val images = if (restoredFromSavedState || !g.mayWrite(InitialHydrationGuard.KEY_IMAGES)) restored else now
        return CharacterFormBase(
            name = pick(InitialHydrationGuard.KEY_NAME) { it.name },
            firstName = pick(InitialHydrationGuard.KEY_FIRST_NAME) { it.firstName },
            lastName = pick(InitialHydrationGuard.KEY_LAST_NAME) { it.lastName },
            anotherName = pick(InitialHydrationGuard.KEY_ANOTHER_NAME) { it.anotherName },
            memo = pick(InitialHydrationGuard.KEY_MEMO) { it.memo },
            tags = pick(InitialHydrationGuard.KEY_TAGS) { it.tags },
            novelId = pick(InitialHydrationGuard.KEY_NOVEL) { it.novelId },
            imagePaths = images.imagePaths,
            representativePath = images.representativePath
        )
    }

    /**
     * DB 값을 폼에 쓴다 — **칸마다 [InitialHydrationGuard.mayWrite]에게 묻는다**(B-268).
     *
     * 종전에는 조건 없이 썼고, 그래서 적재가 돌아오기 전에 적던 것이 DB 값으로 덮였다.
     * 판정은 칸 단위다: 이름만 적은 사용자의 메모 칸은 DB 값으로 채우는 것이 맞고
     * 이름 칸은 아니다 — 통째로 건너뛰면 나머지 칸이 빈 채로 남는 새 결함이 된다.
     */
    private fun fillForm(character: Character) {
        val g = hydrationGuard
        if (g.mayWrite(InitialHydrationGuard.KEY_NAME)) binding.editName.setText(character.name)
        if (g.mayWrite(InitialHydrationGuard.KEY_FIRST_NAME)) binding.editFirstName.setText(character.firstName)
        if (g.mayWrite(InitialHydrationGuard.KEY_LAST_NAME)) binding.editLastName.setText(character.lastName)
        if (g.mayWrite(InitialHydrationGuard.KEY_ANOTHER_NAME)) binding.editAnotherName.setText(character.anotherName)

        // 작품 선택 — 사용자가 이미 스피너를 만졌으면 그쪽이 진실이다
        if (g.mayWrite(InitialHydrationGuard.KEY_NOVEL)) {
            character.novelId?.let { novelId ->
                val index = novels.indexOfFirst { it.id == novelId }
                if (index >= 0) binding.spinnerNovel.setSelection(index + 1)
            }
        }

        // 이미지 — 회전 복원된 경우, 그리고 적재 전에 사용자가 붙인 경우 보존한다
        if (!restoredFromSavedState && g.mayWrite(InitialHydrationGuard.KEY_IMAGES)) {
            val paths: List<String> = try {
                gson.fromJson(character.imagePaths, com.novelcharacter.app.util.GsonTypes.STRING_LIST) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
            imageStrip.setPaths(paths)
            // 대표 지정도 함께 되살린다(B-103 D7) — 안 하면 편집창을 열 때마다 ☆가 꺼져
            // 있고, 그 상태로 저장하면 지정이 사라진다.
            imageStrip.setRepresentativePath(character.representativeImagePath)
        } else {
            imageStrip.refresh()
        }

        // 메모
        if (g.mayWrite(InitialHydrationGuard.KEY_MEMO)) binding.editMemo.setText(character.memo)
    }

    private fun setupImageButton() {
        binding.btnAddImage.setOnClickListener {
            imagePickerLauncher.launch("image/*")
        }
        binding.btnPickFromLibrary.setOnClickListener { openLibraryPicker() }

        imageStrip.attach()
    }

    /**
     * 라이브러리 피커를 연다 — 추천 스트립과 **같은 첨부 자리**를 지난다.
     *
     * 추천은 태그가 겹칠 때만 열리므로(교집합 0이면 섹션이 숨는다) 태그를 쓰지 않는 사용자에게는
     * 라이브러리로 가는 문이 없었다. 이 버튼이 그 문이고, 목록은 태그와 무관하게 항상 열린다.
     */
    private fun openLibraryPicker() {
        viewLifecycleOwner.lifecycleScope.launch {
            val data = viewModel.getLibraryImages()
            if (!isAdded || _binding == null) return@launch
            // 상태 저장 후면 show()가 IllegalStateException — 생략해도 1탭으로 재시도된다
            // (같은 파일의 형제 둘이 이미 이 가드를 든다. 이 자리만 밖이었다.)
            if (parentFragmentManager.isStateSaved) return@launch
            if (data.images.isEmpty()) {
                Toast.makeText(
                    requireContext(), R.string.image_library_picker_empty, Toast.LENGTH_SHORT
                ).show()
                return@launch
            }
            // 이미 붙어 있는 것은 뺀다 — canonical로 맞춰야 같은 파일의 다른 표기를 걸러낸다
            // (추천 스트립의 excluded 계산과 같은 규칙이다).
            val currentCanon = imageStrip.paths.mapTo(HashSet()) { canonicalOrSelf(it) }
            val exclude = data.images
                .filter { canonicalOrSelf(it.path) in currentCanon }
                .mapTo(HashSet()) { it.path }
            ImageLibraryPickerBottomSheet.newInstance(exclude)
                .show(parentFragmentManager, "image_library_picker")
        }
    }

    /**
     * 고른 라이브러리 이미지를 붙인다.
     *
     * **링크 그룹 확장을 여기서도 한다** — 추천 첨부([attachRecommendedImage])와 같은 규칙이라야
     * "추천으로 붙이면 묶음이 따라오는데 피커로 붙이면 안 따라온다"는 갈림이 생기지 않는다.
     */
    private fun attachLibraryImages(
        paths: List<String>,
        metas: List<com.novelcharacter.app.util.ImageLinkResolver.Meta>
    ) {
        if (paths.isEmpty()) return
        val expansion = com.novelcharacter.app.util.ImageLinkResolver.expand(paths, metas)
        val currentCanon = imageStrip.paths.mapTo(HashSet()) { canonicalOrSelf(it) }
        val toAdd = expansion.allPaths.filter { canonicalOrSelf(it) !in currentCanon }
        if (toAdd.isEmpty()) return
        // 첨부는 미저장 변경 — addPaths가 더티 훅을 호출해 무음 유실을 막는다
        imageStrip.addPaths(toAdd)
        if (isAdded) {
            Toast.makeText(
                requireContext(),
                getString(R.string.image_library_picker_attached, toAdd.size),
                Toast.LENGTH_SHORT
            ).show()
        }
        // 붙인 것은 추천에서 빠져야 한다(추천은 첨부된 경로를 제외한다)
        refreshRecommendations()
    }

    // ===== 추천 이미지 스트립 (G3) =====

    private var recCandidates: List<com.novelcharacter.app.util.ImageRecommendationHelper.Candidate> = emptyList()
    private var recMetas: List<com.novelcharacter.app.util.ImageLinkResolver.Meta> = emptyList()
    private var recFetched = false
    private var recMatchJob: kotlinx.coroutines.Job? = null
    private var recommendedAdapter: RecommendedImageAdapter? = null

    /**
     * 태그 매칭 추천(D9): 후보는 에디터 오픈당 **1회만** 비동기 페치하고,
     * 이후 태그 입력(400ms 디바운스)·첨부·삭제 시에는 인메모리 재매칭만 수행한다.
     */
    private fun setupRecommendations() {
        binding.recommendationRecyclerView.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        recommendedAdapter = RecommendedImageAdapter(viewLifecycleOwner.lifecycleScope) { rec ->
            attachRecommendedImage(rec)
        }
        binding.recommendationRecyclerView.adapter = recommendedAdapter

        viewLifecycleOwner.lifecycleScope.launch {
            val data = viewModel.getRecommendationCandidates()
            if (_binding == null) return@launch
            recCandidates = data.candidates
            recMetas = data.metas
            recFetched = true
            refreshRecommendations()
        }

        binding.editTags.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                recMatchJob?.cancel()
                recMatchJob = viewLifecycleOwner.lifecycleScope.launch {
                    kotlinx.coroutines.delay(400)
                    refreshRecommendations()
                }
            }
        })
    }

    // 경로 정규화의 단일 소스 (B-106 ⓐ) — 실패 시 원본을 들고 간다.
    private fun canonicalOrSelf(path: String): String =
        com.novelcharacter.app.util.ImagePathMatch.canonical(path)

    private fun refreshRecommendations() {
        if (!recFetched || _binding == null) return
        val tags = MultiValueInput.parse(binding.editTags.text.toString())
        val excluded = HashSet<String>()
        for (p in imageStrip.paths) {
            excluded.add(p)
            excluded.add(canonicalOrSelf(p))
        }
        val recs = com.novelcharacter.app.util.ImageRecommendationHelper.recommend(tags, recCandidates, excluded)
        binding.recommendationSection.visibility = if (recs.isEmpty()) View.GONE else View.VISIBLE
        recommendedAdapter?.submitList(recs)
    }

    /**
     * 추천 탭 = 첨부. 링크 그룹은 전원 함께 첨부(D5 — 사용자 명시 요구).
     * DB 쓰기는 저장 시점의 imagePaths 반영으로 일원화 — 편집 취소 시 무해(라이브러리 meta가 파일 보호).
     */
    private fun attachRecommendedImage(rec: com.novelcharacter.app.util.ImageRecommendationHelper.Recommendation) {
        val expansion = com.novelcharacter.app.util.ImageLinkResolver.expand(listOf(rec.candidate.path), recMetas)
        val currentCanon = imageStrip.paths.mapTo(HashSet()) { canonicalOrSelf(it) }
        val toAdd = expansion.allPaths.filter { canonicalOrSelf(it) !in currentCanon }
        if (toAdd.isEmpty()) return
        // 첨부는 미저장 변경 — addPaths가 더티 훅(onChanged)을 호출해 무음 유실을 막는다
        imageStrip.addPaths(toAdd)
        val linkedExtra = toAdd.size - 1
        if (linkedExtra > 0 && isAdded) {
            Toast.makeText(
                requireContext(),
                getString(R.string.image_recommend_attached_with_link, linkedExtra),
                Toast.LENGTH_SHORT
            ).show()
        }
        refreshRecommendations()
    }

    private fun setupSaveButton() {
        binding.btnSave.setOnClickListener {
            saveCoordinator.requestSave()
        }
    }

    /**
     * 이름 줄의 [은행] — 창고에서 꺼내고 넣는 두 방향을 한 창에 연다 (B-124 ⓐ).
     *
     * 고른 것을 **즉시 쓰지 않는다**: 이름 칸만 채우고 [pendingNameBankEntryId]에 담아
     * 저장 시점에 사용 표시가 걸린다(편집 취소 계약). 반대로 **담기는 즉시 쓴다** —
     * 그쪽은 캐릭터 편집과 무관한 창고 조작이라 취소로 되돌릴 대상이 아니다.
     */
    private fun setupNameBankButton() {
        binding.btnNameBank.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val (entries, usedByNames) = viewModel.nameBankPickerData()
                if (_binding == null || !isAdded) return@launch
                // 상태 저장 후면 show()가 IllegalStateException — 생략해도 1탭으로 재시도된다
                // (주입식 시트 공통 계약, `openBulkRegisterSheet`와 같은 가드).
                if (parentFragmentManager.isStateSaved) return@launch
                val sheet = NameBankPickerSheet()
                sheet.setup = NameBankPickerSheet.Setup(
                    entries = entries,
                    usedByNames = usedByNames,
                    preferredGender = currentGenderValue(),
                    currentName = binding.editName.text.toString()
                )
                sheet.onPick = { entry ->
                    if (_binding != null) {
                        binding.editName.setText(entry.name)
                        // 사용 중인 항목은 걸리지 않으므로(빼앗기 금지) 들고 갈 필요가 없다 —
                        // 들고 가면 저장 때 "옮기지 않았습니다" 고지만 한 번 더 뜬다.
                        pendingNameBankEntryId = if (entry.isUsed) null else entry.id
                        hasUnsavedChanges = true
                        updateSaveButtonState()
                    }
                }
                sheet.onSaveCurrent = { name ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        val ctx = context?.applicationContext
                        try {
                            viewModel.saveNameToBank(name, currentGenderValue().orEmpty())
                            ctx?.let {
                                Toast.makeText(it, getString(R.string.name_bank_save_current_done, name), Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: Exception) {
                            android.util.Log.e("CharacterEditFragment", "Failed to save name to bank", e)
                            ctx?.let { Toast.makeText(it, R.string.name_bank_save_current_failed, Toast.LENGTH_SHORT).show() }
                        }
                    }
                }
                sheet.show(parentFragmentManager, NameBankPickerSheet.TAG)
            }
        }
    }

    /**
     * 이름 줄의 ✨ — AI 이름 추천 시트를 연다 (B-123 · 설계 7-1).
     *
     * **필드 ✨과 같은 문법이다**(새 문법을 만들지 않는다): 미설정이면 설정 경로를 안내하고,
     * 결과는 폼 위젯에만 들어간다. 다만 대상이 필드가 아니라 엔티티 컬럼이라 추천기·시트가
     * 따로다 — 필드 추천의 대상식(`bulkTargetsOf`)이 `FieldDefinition` 기반이기 때문이다.
     *
     * 시트는 `childFragmentManager`로 띄운다 — 재생성 뒤 [rebindNameSuggestSheet]가
     * `findFragmentByTag`로 찾아 콜백을 다시 붙일 수 있어야 한다(R-38).
     */
    private fun setupNameSuggestButton() {
        binding.btnNameSuggest.setOnClickListener {
            // 미설정 안내는 두 진입이 같은 함수를 쓴다 — 들어온 문에 따라 다르게 말하지 않는다.
            if (!NameSuggestSheet.guardProvider(this)) return@setOnClickListener
            viewLifecycleOwner.lifecycleScope.launch {
                val aiContext = buildAiContext()
                val universe = viewModel.universeForNovel(selectedNovelId())
                if (_binding == null || !isAdded) return@launch
                if (childFragmentManager.isStateSaved) return@launch
                val sheet = NameSuggestSheet()
                sheet.setup(
                    NameSuggestViewModel.Setup(
                        character = aiContext,
                        universeId = universe?.id,
                        universeName = universe?.name.orEmpty(),
                        title = aiContext.name.ifBlank { getString(R.string.add_character) },
                        gender = currentGenderValue().orEmpty(),
                        fixedSurname = binding.editLastName.text.toString().trim(),
                        fixedGiven = binding.editFirstName.text.toString().trim()
                    )
                )
                sheet.onApply = { mode, name -> applySuggestedName(mode, name) }
                sheet.show(childFragmentManager, NameSuggestSheet.TAG)
            }
        }
        rebindNameSuggestSheet()
    }

    /**
     * 재생성된 시트에 콜백을 다시 붙인다 (R-38).
     *
     * 유료 응답과 표식은 시트의 ViewModel이 들고 회전을 넘지만 **람다는 넘지 않는다** —
     * 다시 붙이지 않으면 [적용]이 눌리는데 아무 일도 안 나는 버튼이 된다
     * (`ImageManagerFragment.bindAiTagReviewCallbacks`가 세운 선례).
     */
    private fun rebindNameSuggestSheet() {
        (childFragmentManager.findFragmentByTag(NameSuggestSheet.TAG) as? NameSuggestSheet)
            ?.onApply = { mode, name -> applySuggestedName(mode, name) }
    }

    /**
     * 고른 이름을 폼 칸에 넣는다 — **모드가 칸을 정한다**(설계 7-3).
     *
     * 이명만 덧붙이기다: `anotherName`은 콤마 목록이라 덮어쓰면 이미 적어 둔 칭호가 사라진다.
     * 나머지 셋은 한 칸에 하나뿐이라 갈아 끼운다.
     *
     * **[은행]에서 고른 항목([pendingNameBankEntryId])은 건드리지 않는다** — 이름을 고쳐
     * 적은 것과 같은 사건이고, 그 처분은 저장 시점의 순수 판정이 이미 정해 두었다
     * (`NameBankMatch.planOnSave` — 이름이 달라진 선택은 조용히 자동 대조로 넘어간다).
     * 여기서 따로 지우면 손으로 고쳐 쓴 경우와 동작이 갈린다.
     */
    private fun applySuggestedName(mode: com.novelcharacter.app.ai.CharacterNameAiSuggester.Mode, name: String) {
        if (_binding == null) return
        when (mode) {
            com.novelcharacter.app.ai.CharacterNameAiSuggester.Mode.FULL ->
                binding.editName.setText(name)
            com.novelcharacter.app.ai.CharacterNameAiSuggester.Mode.GIVEN ->
                binding.editFirstName.setText(name)
            com.novelcharacter.app.ai.CharacterNameAiSuggester.Mode.SURNAME ->
                binding.editLastName.setText(name)
            com.novelcharacter.app.ai.CharacterNameAiSuggester.Mode.ALIAS -> {
                val current = binding.editAnotherName.text.toString()
                val parts = MultiValueInput.parse(current)
                if (parts.none { it.equals(name, ignoreCase = true) }) {
                    binding.editAnotherName.setText(MultiValueInput.format(parts + name))
                }
            }
        }
        hasUnsavedChanges = true
        updateSaveButtonState()
    }

    /**
     * 스피너가 가리키는 작품 id — 미지정이면 null.
     *
     * **이 계산은 이 화면에 네 벌로 흩어져 있었다**(저장 스냅샷 · 드래프트 · 사건 다이얼로그 ·
     * 그리고 B-123이 더한 이름 추천). 같은 스피너를 네 곳이 각자 읽으면 위치 규칙(0번은
     * '미지정')이 한 곳만 어긋나도 **다른 작품으로 저장된다.** 한 자리로 모은다.
     */
    private fun selectedNovelId(): Long? {
        val position = binding.spinnerNovel.selectedItemPosition
        return if (position > 0 && position - 1 < novels.size) novels[position - 1].id else null
    }

    /**
     * 폼에 지금 적혀 있는 성별 값 — 성별 필드는 [GenderFieldResolver][com.novelcharacter.app.util.GenderFieldResolver]가
     * 집는다(역할 먼저, 없으면 `gender` key). 없거나 비면 null이고, 그때 선택 시트의 성별 축은 무효다.
     *
     * **DB가 아니라 폼에서 읽는다** — 편집 중에 성별을 바꾼 사용자에게는 그쪽이 지금의 사실이다.
     * **라벨로 추측하지 않는다**(R-20) — 역할 표식과 프리셋 key만 근거다. 종전에는 역할만 봐서
     * 역할 없는 프리셋 성별 필드의 세계관에서 [은행]의 *"성별이 같은 이름 먼저"*가 조용히
     * 꺼졌다(일괄 등록은 key 폴백으로 같은 필드를 잡고 있었다 — S5 `10-ㄱ`).
     */
    private fun currentGenderValue(): String? {
        if (!::formBuilder.isInitialized) return null
        val genderField = com.novelcharacter.app.util.GenderFieldResolver
            .pick(formBuilder.fieldDefinitions) ?: return null
        return formBuilder.collectFieldValues(characterId)
            .firstOrNull { it.fieldDefinitionId == genderField.id }
            ?.value
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * AI 추천 컨텍스트 조립 — 규칙은 [CharacterAiContextBuilder]가 단일 소스다
     * (보충 랜덤 탭 인라인 편집과 공유 — 복사하면 두 화면의 추천 근거가 갈린다).
     */
    private suspend fun buildAiContext(): com.novelcharacter.app.ai.CharacterFieldAiSuggester.CharacterAiContext =
        CharacterAiContextBuilder.build(object : CharacterAiContextBuilder.Host {
            override fun rawName() = binding.editName.text.toString()
            override fun firstName() = binding.editFirstName.text.toString()
            override fun lastName() = binding.editLastName.text.toString()
            override fun aliasesRaw() = binding.editAnotherName.text.toString()
            override fun tagsRaw() = binding.editTags.text.toString()
            override fun memo() = binding.editMemo.text.toString()
            override fun imagePaths() = imageStrip.paths.toList()
            override fun characterId() = characterId
            override fun formBuilder() = formBuilder
        }, viewModel)

    /** 저장 시점의 폼 입력 스냅샷 — 코디네이터가 최신 폼 기준으로 Character를 조립할 때 사용 */
    private fun formSnapshot(): CharacterSaveCoordinator.FormSnapshot {
        val selectedNovelId = selectedNovelId()
        return CharacterSaveCoordinator.FormSnapshot(
            name = binding.editName.text.toString(),
            firstName = binding.editFirstName.text.toString(),
            lastName = binding.editLastName.text.toString(),
            anotherName = binding.editAnotherName.text.toString(),
            tags = binding.editTags.text.toString(),
            memo = binding.editMemo.text.toString(),
            novelId = selectedNovelId,
            imagePaths = imageStrip.paths.toList(),
            representativeImagePath = imageStrip.representativePath
        )
    }

    /**
     * 연결된 기록 구역 — 소속 세력·관계·사건·명대사·상태변화 (사용자 요청 2026.12.01).
     *
     * 종전에는 이 다섯을 캐릭터 **상세**에서만 고칠 수 있어, 캐릭터 하나를 손보려면 편집과 상세를
     * 오가야 했다. 여기에 상세와 **같은 카드·같은 도우미**를 세운다 — 저장 경로·검증·고지가 두
     * 화면에서 갈리지 않는다(R-46).
     *
     * 이 구역은 폼과 달리 **누르는 즉시 저장된다**(상세에서와 같다). 폼의 '저장'·'나가기'와 묶지
     * 않는 이유: 관계·사건은 상대 캐릭터·다른 사건과 엮인 별도 행이라, 폼 취소로 함께 되돌리려면
     * 그 행들의 되돌리기를 따로 짜야 하고 그 사이 다른 화면이 같은 행을 고칠 수 있다. 대신 머리
     * 문구가 그 사실을 말한다(일일이 확인하지 않으면 알 수 없는 동작을 남기지 않는다 — 원칙 04).
     *
     * 아직 저장하지 않은 새 캐릭터는 붙일 자리(id)가 없다 — 카드 대신 안내 한 줄만 보인다.
     */
    private fun setupLinkedRecords() {
        // 보충 모드는 필드 값을 차례로 채우는 흐름이다 — 종전에도 '사건 추가'를 감췄고 같은 판단을 잇는다.
        if (supplementMode) {
            binding.linkedRecordsTitle.visibility = View.GONE
            binding.linkedRecordsNote.visibility = View.GONE
            binding.linkedRecordsContainer.visibility = View.GONE
            return
        }
        if (characterId == -1L) {
            binding.linkedRecordsContainer.visibility = View.GONE
            binding.linkedRecordsNote.setText(R.string.character_edit_linked_records_new)
            return
        }
        binding.linkedRecordsContainer.visibility = View.VISIBLE
        binding.linkedRecordsNote.setText(R.string.character_edit_linked_records_note)

        CharacterFactionSection(
            fragment = this,
            section = binding.factionSection,
            characterViewModel = viewModel,
            factionViewModel = factionViewModel,
            factionRepository = (requireActivity().application as com.novelcharacter.app.NovelCharacterApp).factionRepository,
            characterId = characterId,
            isBindingAlive = { _binding != null }
        ).setupAndObserve()

        relationshipHelper = RelationshipHelper(
            binding = binding.relationshipsSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) },
            getFormattedString = { id, args -> getString(id, *args) },
            navController = { findNavController() },
            isBindingAlive = { _binding != null },
            // 편집 중에는 상대 캐릭터로 넘어가지 않는다 — 저장 안 한 폼을 두고 떠나게 된다.
            openOtherOnTap = false
        ).also { it.setup(); it.observe() }

        // 새 사건 창의 작품은 **폼에서 고른 작품**이다 — 종전 '사건 추가' 버튼과 같은 판단.
        CharacterEventsSection(
            fragment = this,
            section = binding.eventsSection,
            viewModel = viewModel,
            characterId = characterId,
            novelIdForNewEvent = { selectedNovelId() },
            canAuthorRecords = false
        ).setupAndObserve()

        quoteHelper = QuoteHelper(
            binding = binding.quotesSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) }
        ).also { it.setup(); it.observe() }

        // 상태 변화 창의 '필드' 선택지는 지금 폼이 그린 필드 목록이다 — 상세가 `fieldsForNovel`로
        // 고르는 것과 같은 목록이다(R-33). 이 화면에는 시점 슬라이더가 없어 범위 갱신은 할 일이 없다.
        StateChangeHelper(
            binding = binding.stateChangesSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            fragmentManager = childFragmentManager,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) },
            cachedFieldsGetter = { formBuilder.fieldDefinitions },
            onLifeHistorySaved = { reconcileLifeFieldsWithForm() }
        ).also { it.setup(); it.observe() }
    }

    /**
     * 출생·사망 이력 저장이 바꾼 필드값을 열린 폼에 맞춘다(PR #469 리뷰).
     *
     * 그 저장은 출생연도·나이·생일·사망연도·사망 기준 나이·생존 여부를 DB에서 함께 고친다. 폼이 옛 값을
     * 든 채로 '저장'을 누르면 필드 → 이력 동기화가 방금 저장한 이력을 **조용히 되돌린다**. 그래서 그 여섯
     * 역할의 칸만 DB 값으로 다시 채우고, 다른 칸의 미저장 입력은 그대로 둔다. 화면의 값이 실제로 바뀐
     * 칸이 있으면 어느 칸인지 알린다 — 사용자가 그 칸에 적어 두었던 미저장 값이 있었다면 그 사실을 알아야
     * 한다(원칙 04: 일일이 확인하지 않으면 알 수 없는 변화를 남기지 않는다).
     */
    private fun reconcileLifeFieldsWithForm() {
        if (_binding == null || characterId == -1L) return
        val roles = setOf(
            com.novelcharacter.app.data.model.SemanticRole.BIRTH_YEAR,
            com.novelcharacter.app.data.model.SemanticRole.AGE,
            com.novelcharacter.app.data.model.SemanticRole.BIRTH_DATE,
            com.novelcharacter.app.data.model.SemanticRole.DEATH_YEAR,
            com.novelcharacter.app.data.model.SemanticRole.DEATH_AGE,
            com.novelcharacter.app.data.model.SemanticRole.ALIVE
        )
        val ids = formBuilder.fieldDefinitions
            .filter { com.novelcharacter.app.data.model.SemanticRole.fromConfig(it.config) in roles }
            .map { it.id }.toSet()
        viewLifecycleOwner.lifecycleScope.launch {
            // 폼에 미저장 입력이 없었으면 이 되채움도 사용자 변경이 아니다 — 미저장 경고를 세우지 않는다.
            val wasClean = !hasUnsavedChanges
            if (wasClean) suppressFieldDirty = true
            val changed = try {
                formBuilder.reloadFieldValues(characterId, ids)
            } finally {
                if (wasClean) suppressFieldDirty = false
            }
            if (changed.isNotEmpty() && isAdded) {
                Toast.makeText(
                    requireContext(),
                    getString(R.string.character_edit_life_fields_synced, changed.joinToString(", ") { it.name }),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** 사건 편집 창의 재료 — 상세 화면과 같은 것을 쓴다([CharacterEventsSection.dataProvider]). */
    override fun eventDialogDataProvider(): EventEditDialogFragment.DataProvider =
        CharacterEventsSection.dataProvider(viewModel)

    private fun handleBackPress() {
        if (hasUnsavedChanges) {
            val ctx = context ?: return
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.unsaved_changes_title)
                .setMessage(R.string.unsaved_changes_message)
                .setPositiveButton(R.string.discard) { _, _ ->
                    // 명시적 폐기 — 드래프트도 함께 제거 (재진입 시 되살아나지 않도록)
                    clearDraft()
                    findNavController().popBackStack()
                }
                .setNegativeButton(R.string.stay, null)
                .show()
        } else {
            findNavController().popBackStack()
        }
    }

    /**
     * 정적 여섯 칸의 변화 추적 — **어느 칸인지도 함께 적는다** (B-268).
     *
     * 종전에는 워처 하나를 여섯 칸이 공유해 *"무언가 바뀌었다"*만 알았다. 그 정보로는
     * 초기 적재가 **덮어도 되는 칸과 덮으면 안 되는 칸**을 가를 수 없다 — 적재 전에
     * 이름만 적은 사용자의 메모 칸은 DB 값으로 채워야 맞고, 이름 칸은 아니다.
     * 그래서 칸마다 이름을 붙인 워처를 단다.
     */
    private fun setupChangeTracking() {
        fun watcherFor(key: String) = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // 값을 다 채우기 전에 떠난 화면의 빈 칸이 되살아난 것이다 — 적재가 채우게 둔다. 만진 칸으로
                // 세면 빈 값이 남고, 그대로 저장하면 사용자가 지운 것으로 읽힌다.
                if (restoringViewState && !restoredHadUnsaved && characterId != -1L && restoredBase == null) return
                // 적재 중의 프로그램적 setText는 사용자 편집이 아니다 — 더티도 세우지 않는다
                // (기존 캐릭터를 열기만 해도 미저장이 되던 가짜 양성을 여기서도 막는다).
                if (!hydrationGuard.onFieldChanged(key)) return
                // 뷰 상태 복원의 되쓰기는 담을 때 깨끗했으면 더티가 아니다([restoringViewState]).
                if (restoringViewState && !restoredHadUnsaved) return
                hasUnsavedChanges = true
                updateSaveButtonState()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        }
        binding.editName.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_NAME))
        binding.editFirstName.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_FIRST_NAME))
        binding.editLastName.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_LAST_NAME))
        binding.editAnotherName.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_ANOTHER_NAME))
        binding.editMemo.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_MEMO))
        binding.editTags.addTextChangedListener(watcherFor(InitialHydrationGuard.KEY_TAGS))

        // 작품 스피너는 텍스트가 아니라 **조작**이라 워처가 없다. 덮이는 성질은 같으므로
        // 사용자가 고른 사실만 따로 집는데, **재료가 둘이라야 한다**:
        //
        // - `onItemSelected`만 보면 **프로그램적 `setSelection`에도 떠서** 가를 수 없다.
        // - 터치만 보면 **드롭다운을 열었다 그냥 닫아도 '골랐다'가 된다.** 그러면 적재가
        //   작품 선택을 못 채우고, 게이트가 열린 뒤 저장하면 **작품 배정이 날아간다** —
        //   덮어쓰기를 막으려다 더 큰 유실을 만드는 자리다(콜드 검토 2026.08.19).
        //
        // 그래서 **터치가 있었고 그 뒤에 선택이 바뀐 것**만 사용자 선택으로 센다.
        // (터치 리스너는 소비하지 않는다: 언제나 false를 돌려준다.)
        binding.spinnerNovel.setOnTouchListener { _, _ ->
            novelSpinnerTouched = true
            false
        }
    }

    private fun updateSaveButtonState() {
        if (_binding == null) return
        if (hasUnsavedChanges) {
            binding.btnSave.alpha = 1f
            binding.btnSave.text = getString(R.string.save_unsaved)
        }
    }

    // ===== 보충 모드 =====

    private fun setupSupplementMode() {
        // 배너 표시
        binding.supplementBanner.visibility = View.VISIBLE
        binding.supplementProgressText.text = getString(
            R.string.supplement_progress_format,
            supplementIndex + 1,
            supplementIds.size
        )

        // 미흡 항목 표시
        val labels = supplementIssueLabels
        if (!labels.isNullOrBlank()) {
            binding.supplementIssueText.text = getString(R.string.supplement_banner_issues, labels)
        } else {
            binding.supplementIssueText.text = ""
        }

        // 기존 저장 버튼 숨기기, 보충 버튼 표시 (연결된 기록 구역은 [setupLinkedRecords]가 보충 모드에서 감춘다)
        binding.btnSave.visibility = View.GONE
        binding.supplementButtonLayout.visibility = View.VISIBLE

        // 저장 & 다음 — 공용 코디네이터 사용 (중복 검사 생략은 checkDuplicates=false로 유지)
        binding.btnSaveAndNext.setOnClickListener {
            saveCoordinator.requestSave()
        }

        // 건너뛰기
        binding.btnSkip.setOnClickListener {
            navigateToNextSupplement()
        }

        // 툴바 제목 변경
        binding.toolbar.title = getString(R.string.supplement_title)
    }

    private fun navigateToNextSupplement() {
        val nextIndex = supplementIndex + 1
        if (nextIndex >= supplementIds.size) {
            Toast.makeText(requireContext(), R.string.supplement_queue_done, Toast.LENGTH_SHORT).show()
            findNavController().popBackStack(R.id.supplementFragment, false)
            return
        }
        val issueLabelsArray = arguments?.getStringArray("supplementIssueLabelsArray")
        val bundle = Bundle().apply {
            putLong("characterId", supplementIds[nextIndex])
            putBoolean("supplementMode", true)
            putInt("supplementIndex", nextIndex)
            putLongArray("supplementIds", supplementIds)
            if (issueLabelsArray != null) {
                putStringArray("supplementIssueLabelsArray", issueLabelsArray)
                putString("supplementIssueLabels", issueLabelsArray.getOrNull(nextIndex) ?: "")
            }
        }
        val navOptions = androidx.navigation.NavOptions.Builder()
            .setPopUpTo(R.id.supplementFragment, inclusive = false)
            .build()
        findNavController().navigate(R.id.characterEditFragment, bundle, navOptions)
    }

    override fun onDestroyView() {
        // 화면 이동 복귀(백스택)의 복원 원천을 챙긴다 (B-169·B-170) — 이 조각은 살아남고
        // 뷰만 죽는 경로라 savedInstanceState가 없다. **detach·binding 해제보다 먼저**여야
        // 읽을 것이 남아 있다.
        if (_binding != null) {
            pendingViewState = Bundle().also { saveFormState(it) }
        }
        // 회전 시 액티비티 파괴 전에 진행 다이얼로그를 닫는다 — 파괴된 윈도우 dismiss 크래시 방지.
        // 재생성 뷰의 aiSuggestRunning 관측이 필요하면 다시 띄운다.
        aiProgressDialog?.dismiss()
        aiProgressDialog = null
        aiBulkProgressDialog?.dismiss()
        aiBulkProgressDialog = null
        imageStrip.detach()
        binding.recommendationRecyclerView.adapter = null
        recMatchJob?.cancel()
        // 연결된 기록 구역 — 상세 화면의 정리와 같다(구역이 섰을 때만).
        relationshipHelper?.cancelJob()
        quoteHelper?.teardown()
        binding.eventsSection.eventsRecyclerView.adapter = null
        relationshipHelper = null
        quoteHelper = null
        super.onDestroyView()
        recommendedAdapter = null
        _binding = null
    }

    private companion object {
        /** 회전 저장 시점에 동적 폼이 적재돼 있었는가 — 빈 Bundle의 의미를 가르는 표시 */
        const val STATE_FIELDS_HYDRATED = "fieldsHydrated"

        /**
         * `"fieldValues"` 묶음의 **주인 작품** (B-267) — `-1L`은 무소속.
         *
         * 동적 필드 id는 작품(세계관)마다 다르므로 묶음에는 주인이 있고, 주인이 아닌 폼이
         * 소비하면 한 줄도 복원되지 않은 채 묶음만 없어진다. [STATE_FIELDS_HYDRATED]가
         * *"빈 묶음의 뜻"*을 가르듯, 이 값은 *"누구의 묶음인가"*를 가른다.
         */
        const val STATE_FIELD_VALUES_NOVEL = "fieldValuesNovelId"

        /** "앱에서 삭제" 예약 (B-170) — imagePaths와 같은 수명이어야 하는 폼 상태다. */
        const val STATE_PENDING_DELETES = "pendingDeletePaths"

        /** 대표 이미지 지정 (B-170의 형제) — 회전만 해도 풀리던 ☆. */
        const val STATE_REPRESENTATIVE = "representativePath"

        /** 폼을 연 때 저장돼 있던 값([CharacterFormBase]) — 되살린 칸은 그때의 값과 견준다. */
        const val STATE_BASE = "formBase"

        /** 미저장 입력 전체(드래프트 JSON) — 화면 이동·회전 복귀의 무음 복원 재료 (B-169). */
        const val STATE_DRAFT = "silentRestoreDraft"

        /** [은행]에서 고른 항목 (B-124 ⓐ) — 저장 시점에 쓰이므로 저장 전까지 살아 있어야 한다. */
        const val STATE_NAME_BANK_ENTRY = "nameBankEntryId"

        /**
         * 담는 순간 미저장 입력이 있었는가 — [pendingFieldValuesClean]의 근거.
         *
         * [STATE_DRAFT]의 유무로 대신하지 않는다: 그것은 뷰가 살아 있을 때만 실리므로, 뷰가 이미
         * 죽은 백스택 조각의 저장에서는 더티여도 빠진다. 그때 *깨끗하다*로 읽으면 미저장 입력이
         * 경고 없이 버려진다. **키가 없으면 더티로 읽는다**(옛 번들 — 경고가 한 번 더 뜨는 쪽이 안전하다).
         */
        const val STATE_HAD_UNSAVED = "hadUnsavedChanges"
    }
}
