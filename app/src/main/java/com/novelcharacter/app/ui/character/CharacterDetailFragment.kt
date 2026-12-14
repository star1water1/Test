package com.novelcharacter.app.ui.character

import android.content.Intent
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.graphics.Bitmap
import android.os.Bundle
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.asLiveData
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.catch
import com.novelcharacter.app.data.repository.TemporalRecordRepository
import com.novelcharacter.app.data.repository.TimelineFact
import com.novelcharacter.app.ui.common.showLifeDateQuestions
import com.novelcharacter.app.ui.timeline.EventDetailSheet
import androidx.lifecycle.lifecycleScope
import androidx.core.os.bundleOf
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.novelcharacter.app.util.DetailListSort
import com.novelcharacter.app.util.dismissSafely
import com.novelcharacter.app.util.navigateSafe
import com.novelcharacter.app.util.notifyResult
import com.novelcharacter.app.util.logOperation
import com.novelcharacter.app.util.OpResult
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import android.graphics.Color
import com.novelcharacter.app.NovelCharacterApp
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Character
import com.novelcharacter.app.data.repository.FactionRepository
import com.novelcharacter.app.databinding.FragmentCharacterDetailBinding
import com.novelcharacter.app.data.repository.CharacterAtYear
import com.novelcharacter.app.data.repository.SharedRelationship
import com.novelcharacter.app.share.CardTheme
import com.novelcharacter.app.share.CharacterCardRenderer
import com.novelcharacter.app.share.PdfConfig
import com.novelcharacter.app.share.PdfExporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.novelcharacter.app.data.model.FieldDefinition
import com.novelcharacter.app.data.model.FieldType
import com.novelcharacter.app.util.stringOr

class CharacterDetailFragment : Fragment(), com.novelcharacter.app.ui.timeline.EventEditDialogFragment.Host {

    /**
     * 이 화면 진입의 랜덤 시드(B-103 D3) — 대표가 없는 캐릭터의 그림을 고른다.
     * 같은 시드가 유지되는 동안에는 재바인드에도 그림이 튀지 않는다.
     */
    private val imageSeed: Long = com.novelcharacter.app.util.CharacterRepresentativeImage.newSeed()

    /**
     * ☆ 상태를 현재 장에 맞추는 콜백(B-103 D7). 재등록 전에 반드시 해제한다 —
     * `setupImages`는 캐릭터가 갱신될 때마다 다시 불리므로, 쌓이면 한 번 넘길 때
     * 같은 일이 여러 번 돈다.
     */
    private var representativePageCallback: androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback =
        object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {}

    private var _binding: FragmentCharacterDetailBinding? = null
    private val binding get() = _binding!!
    private val viewModel: CharacterViewModel by viewModels()

    /**
     * 체형 분석 설정(⚙)에서 고친 필드를 저장하는 자리 — 필드 관리 화면과 **같은 뷰모델**이다.
     * 키 변경 시의 수식·상태변화 이력 이관이 거기 들어 있으므로 별도 저장 경로를 만들지 않는다.
     */
    private val fieldViewModel: com.novelcharacter.app.ui.field.FieldViewModel by viewModels()

    private var characterId: Long = -1L

    private var cachedCharacter: Character? = null

    /**
     * 같은 작품 캐릭터의 체형 수치 — 순위 계산이 모아 둔 것을 실루엣 크게 보기의
     * 작품 평균 오버레이가 재사용한다(같은 조회를 두 번 하지 않는다).
     */
    private var bodyPeerMeasurements: List<com.novelcharacter.app.util.BodyMeasurements> = emptyList()

    // Helpers
    private lateinit var fieldRenderer: DynamicFieldRenderer
    private lateinit var timeSliderHelper: TimeSliderHelper
    private var timeViewState = TimeSliderHelper.ViewState()
    private lateinit var stateChangeHelper: StateChangeHelper

    /**
     * [상태 변화 추가] 창의 '필드' 선택지 — **시점 슬라이더의 목록과 다른 채널이다** (2026.08.22).
     *
     * 종전에는 둘이 `timeSliderHelper.cachedFields` 하나를 함께 봤다. 그런데 두 소비처가
     * 원하는 것이 다르다: 슬라이더는 *그릴 값이 있는 필드*를 원하고, 이 창은 *상태 변화를
     * 달 수 있는 필드*를 원한다. 무소속 캐릭터에서 그 차이가 드러난다 — 그 갈래는 값이
     * 가리키는 정의를 직접 찾아 손수 그리므로 슬라이더 쪽은 비워 두어야 하는데, 창은
     * **전역 구역의 필드**를 골라야 한다(2026.08.07 사용자 확정).
     *
     * 한 변수에 묶어 둔 채 창만 고치면 슬라이더가 값 없는 필드로 화면을 덮는다.
     */
    private var stateChangeFieldChoices: List<FieldDefinition> = emptyList()
    private lateinit var relationshipHelper: RelationshipHelper
    private lateinit var quoteHelper: QuoteHelper
    private lateinit var eventsSection: CharacterEventsSection
    private lateinit var factionSection: CharacterFactionSection

    /** 소속 세력 카드의 가입·탈퇴 저장 — 세력 화면과 같은 뷰모델·같은 경로다. */
    private val factionViewModel: com.novelcharacter.app.ui.faction.FactionViewModel by viewModels()

    private val factionRepository: FactionRepository by lazy {
        (requireActivity().application as NovelCharacterApp).factionRepository
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        savedInstanceState?.let {
            timeViewState = TimeSliderHelper.ViewState(
                year = if (it.containsKey(SELECTED_TIME_YEAR)) it.getInt(SELECTED_TIME_YEAR) else null,
                sliderExpanded = it.getBoolean(TIME_SLIDER_EXPANDED)
            )
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCharacterDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        showLifeDateQuestions(viewModel.lifeDates)

        characterId = arguments?.getLong("characterId", -1L) ?: -1L
        appDir = requireContext().filesDir

        binding.toolbar.setNavigationOnClickListener { findNavController().popBackStack() }
        binding.toolbar.inflateMenu(R.menu.character_detail_menu)
        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_growth_chart -> { navigateToGrowthChart(); true }
                R.id.action_share_card -> { chooseSharedYear(::shareCharacterCard); true }
                R.id.action_share_pdf -> { chooseSharedYear(::sharePdf); true }
                R.id.action_representative_image_help -> {
                    com.novelcharacter.app.ui.common.HelpDialog.showHelp(
                        requireContext(),
                        com.novelcharacter.app.ui.common.HelpDialog.Topic.REPRESENTATIVE_IMAGE
                    )
                    true
                }
                else -> false
            }
        }

        binding.fabEdit.setOnClickListener {
            val bundle = Bundle().apply { putLong("characterId", characterId) }
            findNavController().navigateSafe(R.id.characterDetailFragment, R.id.characterEditFragment, bundle)
        }

        initHelpers()
        childFragmentManager.setFragmentResultListener(CharacterTimeYearDialog.TAG, viewLifecycleOwner) { _, result ->
            timeSliderHelper.selectYear(result.getInt(CharacterTimeYearDialog.YEAR))
        }
        timeSliderHelper.setup(
            onChooseYear = { year ->
                if (!childFragmentManager.isStateSaved &&
                    childFragmentManager.findFragmentByTag(CharacterTimeYearDialog.TAG) == null
                ) {
                    CharacterTimeYearDialog.newInstance(year).showNow(childFragmentManager, CharacterTimeYearDialog.TAG)
                }
            },
            onOpenRecords = {
                val section = binding.stateChangesSection.root
                val bounds = android.graphics.Rect(0, 0, section.width, section.height)
                binding.scrollView.offsetDescendantRectToMyCoords(section, bounds)
                binding.scrollView.smoothScrollTo(0, bounds.top)
            }
        )
        stateChangeHelper.setup()
        bindTemporalHistory()
        relationshipHelper.setup()
        quoteHelper.setup()
        observeCharacter()
        eventsSection.setupAndObserve()
        stateChangeHelper.observe()
        relationshipHelper.observe()
        quoteHelper.observe()
        factionSection.setupAndObserve()
        openRequestedOriginal()
        loadCharacterStats()
    }

    private fun bindTemporalHistory() {
        val button = binding.stateChangesSection.btnTemporalHistory
        button.isVisible = true
        childFragmentManager.setFragmentResultListener(TemporalHistorySheet.AUTHOR, viewLifecycleOwner) { _, result ->
            findNavController().navigateSafe(R.id.characterDetailFragment, R.id.temporalChangeFragment, result)
        }
        childFragmentManager.setFragmentResultListener(EventDetailSheet.OPEN_ORIGINAL, viewLifecycleOwner) { _, original ->
            if (original.getLong("characterId") == characterId) {
                arguments?.putAll(original)
                openRequestedOriginal()
            } else findNavController().navigateSafe(R.id.characterDetailFragment, R.id.characterDetailFragment, original)
        }
        button.setOnClickListener {
            if (!childFragmentManager.isStateSaved &&
                childFragmentManager.findFragmentByTag(TemporalHistorySheet.TAG) == null
            ) TemporalHistorySheet.newInstance(characterId).showNow(childFragmentManager, TemporalHistorySheet.TAG)
        }
        val records = TemporalRecordRepository((requireActivity().application as NovelCharacterApp).database)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                records.observeHeldProfiles(characterId)
                    .catch { error -> android.util.Log.e("CharacterDetail", "Reading held profile values", error) }
                    .collect { held ->
                        button.text = if (held == 0) getString(R.string.temporal_history_open)
                            else getString(R.string.temporal_profile_held_count, held)
                    }
            }
        }
    }

    private fun initHelpers() {
        fieldRenderer = DynamicFieldRenderer(
            containerGetter = { binding.dynamicFieldsContainer },
            contextGetter = { requireContext() },
            resourcesGetter = { resources },
            getString = { id -> getString(id) },
            getStringWithArg = { id, arg -> getString(id, arg) }
        )
        // ⚙ — 체형 분석 설정(대상 필드의 편집 다이얼로그). 저장은 필드 관리 화면과 **같은
        // 경로**를 탄다(키 변경 시의 수식·이력 이관까지) — 여기만 다른 저장을 쓰면 갈린다.
        fieldRenderer.onOpenBodySettings = { field ->
            com.novelcharacter.app.ui.field.FieldEditDialog
                // 전역 구역 필드(universeId null — B-119 확장)는 0을 넘긴다 — 이 다이얼로그의
                // 기존 관례(0 = 세계관 문맥 없음)이고, 편집 저장은 existingField.copy라
                // 필드의 실제 구역(null)이 그대로 보존된다. 세계관 전용 섹션(대결 등급 산정)이
                // 0에서 꺼지는 것도 옳다 — 전역 필드는 그것을 가질 수 없다(설계 1-2).
                //
                // **다만 그 0이 '전역 구역'인지 '프리셋 편집'인지는 밝혀야 한다** — 종전에는
                // 겸직이라 전역 필드의 **키 점유 확인이 통째로 건너뛰어졌고**, 그 구역의
                // 유니크 색인은 `universeId`가 NULL이라 DB도 막지 못한다(NULL끼리는 다르게
                // 본다). 즉 키를 바꾸는 이 경로만 마지막 빗장이 없었다(R-57).
                .newInstance(
                    field.universeId ?: 0L, field,
                    globalScope = field.universeId == null
                )
                .show(childFragmentManager, "body_analysis_settings")
        }
        // 실루엣 탭 — 크게 보기. 작품 평균은 순위 계산이 이미 모아 둔 이웃 수치를 재사용한다.
        fieldRenderer.onOpenSilhouette = { _, measured, config ->
            // **그림은 arguments로 넘긴다** — 인스턴스에 꽂으면 회전·다크모드 전환에서
            // 무인자 생성자로 되살아난 창이 빈 화면이 된다(B-201과 같은 축).
            SilhouetteLargeDialog
                .newInstance(cachedCharacter?.name.orEmpty(), measured, config, bodyPeerMeasurements)
                .show(childFragmentManager, SilhouetteLargeDialog.TAG)
        }
        setupBodyFieldEditResultListener()

        timeSliderHelper = TimeSliderHelper(
            binding = binding,
            viewLifecycleOwner = viewLifecycleOwner,
            fieldRenderer = fieldRenderer,
            initialState = timeViewState
        )

        stateChangeHelper = StateChangeHelper(
            binding = binding.stateChangesSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            fragmentManager = childFragmentManager,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) },
            cachedFieldsGetter = { stateChangeFieldChoices },
            onChanges = timeSliderHelper::bindChanges
        )
        viewLifecycleOwner.lifecycleScope.launch {
            TemporalRecordRepository((requireActivity().application as NovelCharacterApp).database)
                .observeRecordedCharacter(characterId).collect { it?.let(timeSliderHelper::bindRecorded) }
        }

        quoteHelper = QuoteHelper(
            binding = binding.quotesSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) }
        )

        relationshipHelper = RelationshipHelper(
            binding = binding.relationshipsSection,
            viewModel = viewModel,
            viewLifecycleOwner = viewLifecycleOwner,
            characterId = characterId,
            contextGetter = { requireContext() },
            getString = { id -> getString(id) },
            getFormattedString = { id, args -> getString(id, *args) },
            navController = { findNavController() },
            isBindingAlive = { _binding != null }
        )

        eventsSection = CharacterEventsSection(
            fragment = this,
            section = binding.eventsSection,
            viewModel = viewModel,
            characterId = characterId,
            novelIdForNewEvent = { cachedCharacter?.novelId },
            canAuthorRecords = true
        )

        factionSection = CharacterFactionSection(
            fragment = this,
            section = binding.factionSection,
            characterViewModel = viewModel,
            factionViewModel = factionViewModel,
            factionRepository = factionRepository,
            characterId = characterId,
            isBindingAlive = { _binding != null },
            // 상세에서는 그 세력의 관리 화면으로 가는 길을 남긴다 — 종전에 칩이 하던 일이다.
            extraItems = { faction ->
                listOf(getString(R.string.character_faction_open_manage) to {
                    val bundle = Bundle().apply { putLong("universeId", faction.universeId) }
                    findNavController().navigateSafe(
                        R.id.characterDetailFragment, R.id.factionManageFragment, bundle
                    )
                })
            }
        )
    }

    /** 연표에서 고른 생애·관계·소속의 원본을 한 번 연다. 돌아오거나 화면을 돌려도 다시 열지 않는다. */
    private fun openRequestedOriginal() {
        val requested = arguments ?: return
        val kind = requested.getString(OPEN_KIND)?.let { name -> TimelineFact.Kind.entries.firstOrNull { it.name == name } } ?: return
        requested.remove(OPEN_KIND)
        val id = requested.getLong(OPEN_ID)
        viewLifecycleOwner.lifecycleScope.launch {
            val found = when (kind) {
                TimelineFact.Kind.LIFE -> stateChangeHelper.open(id)
                TimelineFact.Kind.RELATIONSHIP -> relationshipHelper.openChange(id)
                TimelineFact.Kind.FACTION -> factionSection.open(id)
            }
            if (!found) context?.let { Toast.makeText(it, R.string.timeline_fact_gone, Toast.LENGTH_LONG).show() }
        }
    }

    /**
     * ⚙로 연 체형 분석 설정의 저장 결과를 받는다.
     *
     * 저장은 [fieldViewModel]에 맡기고(필드 관리 화면과 같은 경로), 화면은 다시 그린다 —
     * 토글·파트 연결을 바꾼 사용자가 카드가 그대로인 것을 보면 안 먹은 줄 안다(원칙 04).
     */
    private fun setupBodyFieldEditResultListener() {
        childFragmentManager.setFragmentResultListener(
            com.novelcharacter.app.ui.field.FieldEditDialog.RESULT_KEY, viewLifecycleOwner
        ) { _, bundle ->
            val json = bundle.getString(
                com.novelcharacter.app.ui.field.FieldEditDialog.RESULT_FIELD_JSON
            ) ?: return@setFragmentResultListener
            val savedField = com.google.gson.Gson()
                .fromJson(json, com.novelcharacter.app.data.model.FieldDefinition::class.java)
            if (savedField.id == 0L) return@setFragmentResultListener   // 이 화면은 생성 경로가 없다
            // **저장이 끝난 뒤에 다시 그린다** — 종전에는 쓰기를 띄워 놓고 곧바로 다시 그려,
            // 다시 읽은 필드가 아직 옛 config라 카드가 다시 열기 전까지 옛 설정으로 섰다
            // (S8 관찰 · `8-ㄹ-6`). 실패도 같은 자리에서 다시 그려 화면이 DB와 어긋나지 않는다.
            val saving = fieldViewModel.updateField(savedField)
            viewLifecycleOwner.lifecycleScope.launch {
                saving.join()
                if (_binding == null) return@launch
                cachedCharacter?.let { displayCharacter(it) }
            }
        }
    }

    // ===== Character display =====

    private fun observeCharacter() {
        // 데이터 처리 결과 알림 (관계·관계변화·상태변화 등 즉시 통보 + 작업 이력 기록)
        viewModel.result.observe(viewLifecycleOwner) { result ->
            result?.let {
                notifyResult(it)
                viewModel.clearResult()
            }
        }

        viewModel.getCharacterById(characterId).observe(viewLifecycleOwner) { character ->
            character?.let {
                cachedCharacter = it
                displayCharacter(it)
            }
        }

        // 캐릭터의 색 짝 — 글자 값은 그대로인 채 색만 바뀌어도 견본을 다시 그린다(설계 color_owner_override 5-1).
        val overrideDao = (requireActivity().application as com.novelcharacter.app.NovelCharacterApp)
            .database.characterColorOverrideDao()
        overrideDao.observeByOwner(characterId).asLiveData().observe(viewLifecycleOwner) { rows ->
            val grouped = rows.groupBy { it.fieldDefinitionId }
            if (grouped == fieldRenderer.colorOverrides) return@observe
            fieldRenderer.colorOverrides = grouped
            cachedCharacter?.let { displayCharacter(it) }
        }

        viewModel.getTagsByCharacter(characterId).observe(viewLifecycleOwner) { tags ->
            if (tags.isNotEmpty()) {
                binding.detailTags.visibility = View.VISIBLE
                binding.detailTags.text = tags.joinToString("  ") { "#${it.tag}" }
            } else {
                binding.detailTags.visibility = View.GONE
            }
        }
    }

    /**
     * 사건 편집 창의 재료 — 편집 화면과 같은 것을 쓴다([CharacterEventsSection.dataProvider]).
     */
    override fun eventDialogDataProvider(): com.novelcharacter.app.ui.timeline.EventEditDialogFragment.DataProvider =
        CharacterEventsSection.dataProvider(viewModel)


    private fun displayCharacter(character: Character) {
        binding.toolbar.title = character.name

        binding.detailName.text = character.name

        // firstName/lastName 표시
        if (character.firstName.isNotBlank() || character.lastName.isNotBlank()) {
            binding.detailFullName.visibility = View.VISIBLE
            val parts = listOf(character.lastName, character.firstName).filter { it.isNotBlank() }
            binding.detailFullName.text = parts.joinToString(" ")
        } else {
            binding.detailFullName.visibility = View.GONE
        }

        // 별칭 칩 표시
        val aliases = character.aliases
        if (aliases.isNotEmpty()) {
            binding.aliasChipGroup.visibility = View.VISIBLE
            binding.aliasChipGroup.removeAllViews()
            for (alias in aliases) {
                val chip = Chip(requireContext()).apply {
                    text = alias
                    isClickable = false
                    isCheckable = false
                }
                binding.aliasChipGroup.addView(chip)
            }
        } else {
            binding.aliasChipGroup.visibility = View.GONE
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val novel = character.novelId?.let { viewModel.getNovelById(it) }
            if (_binding == null) return@launch
            binding.detailNovel.text = getString(R.string.novel_label_format, novel?.title ?: getString(R.string.novel_unassigned))

            if (character.memo.isNotBlank()) {
                binding.memoCard.visibility = View.VISIBLE
                binding.detailMemo.text = character.memo
            } else {
                binding.memoCard.visibility = View.GONE
            }

            if (_binding == null) return@launch
            // 표준 년도 연동 토글
            if (novel?.standardYear != null) {
                binding.stdYearLinkSwitch.visibility = View.VISIBLE
                val stdHelper = com.novelcharacter.app.util.StandardYearSyncHelper(
                    (requireActivity().application as com.novelcharacter.app.NovelCharacterApp).characterRepository,
                    (requireActivity().application as com.novelcharacter.app.NovelCharacterApp).universeRepository
                )
                val isLinked = stdHelper.isLinked(character.id)
                if (_binding == null) return@launch
                binding.stdYearLinkSwitch.setOnCheckedChangeListener(null)
                binding.stdYearLinkSwitch.isChecked = isLinked
                binding.stdYearLinkSwitch.setOnCheckedChangeListener { _, checked ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        stdHelper.setLinked(character.id, checked)
                    }
                }
            } else {
                binding.stdYearLinkSwitch.visibility = View.GONE
            }

            val universeId = novel?.universeId
            if (universeId != null) {
                // 어느 목록인가는 `fieldsForNovel` 한 자리가 정한다 (R-33) — 세계관이 있으면
                // 그 세계관의 필드이므로 종전과 같은 값이다.
                val fields = viewModel.fieldsForNovel(novel)
                if (_binding == null) return@launch
                val values = viewModel.getValuesByCharacterList(character.id)
                if (_binding == null) return@launch
                stateChangeFieldChoices = fields

                // CALCULATED 필드 사전 계산 (단일 계산, 결과 공유)
                val valueMap = values.associateBy { it.fieldDefinitionId }
                val calculatedResults = evaluateCalculatedFields(fields, valueMap)

                // 백분위 계산 (사전 계산된 CALCULATED 결과 사용)
                val percentileData = computePercentileData(fields, values, character, novel, universeId, calculatedResults)

                // 체형 분석 순위 데이터 계산
                fieldRenderer.bodyRankingInfo = computeBodyRanking(fields, values, character, novel)
                // 목표 비율 '작품 평균' 기준의 재료 (B-94) — 위 계산이 모아 둔 이웃 수치를
                // 그대로 쓴다(같은 조회를 두 번 하지 않는다. 크게 보기의 오버레이와 같은 자리).
                fieldRenderer.bodyPeerAverage =
                    com.novelcharacter.app.util.BodyEditorModel.peerAverageBody(bodyPeerMeasurements)

                // 값 라이브러리 표시 라벨 — 통계·칩과 카드 표기 일치 (검토 A12)
                fieldRenderer.valueResolvers = runCatching {
                    (requireActivity().application as com.novelcharacter.app.NovelCharacterApp)
                        .fieldValueLibraryRepository.resolversForFields(fields.map { it.id })
                }.getOrDefault(emptyMap())

                if (_binding == null) return@launch
                timeSliderHelper.bindFields(character, novel, fields, values, percentileData, calculatedResults)
            } else {
                // 작품 미배정(미분류) 캐릭터도 필드값을 **보관**한다 — 저장 경로가 더 이상 지우지
                // 않기 때문이다(N2). 여기서 아무것도 그리지 않으면 그 값은 '일일이 확인하지 않으면
                // 존재를 알 수 없는 데이터'가 된다(원칙 04 위반). 그래서 값이 가리키는 정의를
                // 세계관을 가리지 않고 직접 찾아 그대로 보여 준다.
                val values = viewModel.getValuesByCharacterList(character.id)
                if (_binding == null) return@launch
                // CALCULATED는 저장값이 없고 여기서는 참조 필드가 갖춰지지 않아 수식을 평가할 수
                // 없다 — 부분 집합으로 평가하면 사실이 아닌 숫자를 보여주므로 아예 제외한다.
                val orphanFields = viewModel
                    .getFieldsByIds(values.map { it.fieldDefinitionId }.distinct())
                    .filter { it.fieldType != FieldType.CALCULATED }
                if (_binding == null) return@launch
                // **상태 변화 선택지는 전역 구역의 필드다** — 편집·보충 탭과 같은 함수가
                // 정한다(R-33). 종전에는 이 자리가 그 판정의 **세 번째 사본**이었고 하필
                // null 갈래가 정반대(`emptyList()`)라, 편집 화면에서는 정상으로 뜨는 전역
                // 필드를 **상세의 [상태 변화 추가]에서는 고를 수 없었다**(출생·사망·생존
                // 여부 셋만 떴다). 전역 필드는 타 세계관이 아니라 2026.08.07 사용자 확정
                // (*"전역필드라면 세계관 소속이 없더라도 가지게"*)이 이 캐릭터에게 주기로 한
                // 바로 그 필드다. `orphanFields`(옛 세계관 정의를 가리킬 수 있다)는 여기
                // 넣지 않는다 — 소속되지도 않은 세계관의 필드가 선택 가능해진다.
                stateChangeFieldChoices = viewModel.fieldsForNovel(novel)
                if (_binding == null) return@launch
                fieldRenderer.valueResolvers = emptyMap()
                fieldRenderer.bodyRankingInfo = null
                fieldRenderer.bodyPeerAverage = null
                // 다른 세계관의 보관 필드는 키만으로 이력을 귀속할 수 없다.
                val globalDefinitions = stateChangeFieldChoices.filter { it.fieldType != FieldType.CALCULATED }
                val globalIds = globalDefinitions.mapTo(mutableSetOf()) { it.id }
                val usesGlobalFields = orphanFields.all { it.id in globalIds } && globalDefinitions.isNotEmpty()
                timeSliderHelper.bindFields(
                    character, novel, if (usesGlobalFields) globalDefinitions else orphanFields,
                    values, supportsTimeView = usesGlobalFields
                )
            }
        }

        setupImages(character)
    }

    /**
     * CALCULATED 필드의 수식을 FormulaEvaluator로 평가하여 결과를 반환.
     * displayCharacter에서 한 번만 계산하여 백분위 계산과 표시 양쪽에 공유한다.
     * @return fieldDefinitionId → 계산된 값 문자열
     */
    private fun evaluateCalculatedFields(
        fields: List<com.novelcharacter.app.data.model.FieldDefinition>,
        valueMap: Map<Long, com.novelcharacter.app.data.model.CharacterFieldValue>
    ): Map<Long, String> {
        val calculatedFields = fields.filter { it.fieldType == FieldType.CALCULATED }
        if (calculatedFields.isEmpty()) return emptyMap()
        val fieldKeyValues = mutableMapOf<String, String>()
        for (field in fields) {
            val v = valueMap[field.id]?.value ?: ""
            if (v.isNotBlank()) fieldKeyValues[field.key] = v
        }
        val evaluator = com.novelcharacter.app.util.FormulaEvaluator(fieldKeyValues, fields)
        val results = mutableMapOf<Long, String>()
        for (field in calculatedFields) {
            val formula = try {
                org.json.JSONObject(field.config).stringOr("formula", "")
            } catch (_: Exception) { "" }
            if (formula.isBlank()) continue
            // 평가 실패도 값으로 남긴다 — 종전에는 결과에서 빠져 칸이 비어 보였고,
            // 사용자는 수식이 고장 났다는 것 자체를 알 수 없었다(U-9).
            results[field.id] = com.novelcharacter.app.util.FormulaDisplay
                .evaluateForDisplay(formula, evaluator::evaluate)
        }
        return results
    }

    /**
     * 백분위 데이터 계산.
     * 각 숫자형 필드에 대해 config의 percentile 설정을 확인하고,
     * 활성화된 스코프(작품/세계관)에 대해 상위 %를 계산한다.
     * CALCULATED 필드는 사전 계산된 결과(calculatedResults)를 사용하여
     * 표시 값과 백분위 값의 일관성을 보장한다.
     */
    private suspend fun computePercentileData(
        fields: List<com.novelcharacter.app.data.model.FieldDefinition>,
        values: List<com.novelcharacter.app.data.model.CharacterFieldValue>,
        character: Character,
        novel: com.novelcharacter.app.data.model.Novel?,
        universeId: Long,
        calculatedResults: Map<Long, String> = emptyMap()
    ): Map<Long, DynamicFieldRenderer.PercentileInfo> {
        val result = mutableMapOf<Long, DynamicFieldRenderer.PercentileInfo>()
        val valueMap = values.associateBy { it.fieldDefinitionId }

        for (field in fields) {
            // "이 타입이 수를 내는가"는 앱에 한 벌뿐이다 (B-55) — 종전에는 여기 · 목록 정렬 ·
            // 통계 순위가 같은 집합을 따로 적고 있었고, 갈리면 같은 필드가 화면마다 다른 축으로 읽힌다.
            if (!com.novelcharacter.app.util.FieldValueSorter.isNumericSortType(field.fieldType)) continue

            // Parse percentile config
            val percentileConfig = try {
                org.json.JSONObject(field.config).optJSONObject("percentile")
            } catch (_: Exception) { null }
            if (percentileConfig == null || !percentileConfig.optBoolean("enabled", false)) continue

            val scopes = try {
                val arr = percentileConfig.optJSONArray("scopes")
                if (arr != null) (0 until arr.length()).map { arr.getString(it) } else emptyList()
            } catch (_: Exception) { emptyList() }
            if (scopes.isEmpty()) continue

            // GRADE 필드: 등급 문자 → 수치 매핑 추출
            val gradeMap: Map<String, Double>? = if (field.fieldType == FieldType.GRADE) {
                try {
                    val cfg = org.json.JSONObject(field.config)
                    val gradesObj = cfg.optJSONObject("grades")
                    if (gradesObj != null) {
                        gradesObj.keys().asSequence().associateWith { gradesObj.getDouble(it) }
                    } else null
                } catch (_: Exception) { null }
            } else null

            // Get current character's numeric value
            // CALCULATED: 사전 계산된 결과 사용 (display와 동일한 값 보장)
            val myValue: Double? = when (field.fieldType) {
                FieldType.CALCULATED -> calculatedResults[field.id]?.toDoubleOrNull()
                FieldType.GRADE -> {
                    val rawVal = valueMap[field.id]?.value ?: ""
                    gradeMap?.get(rawVal)
                }
                // NUMBER·BODY_SIZE는 저장 원문이 곧 수다. 나머지 타입은 위 `isNumericSortType`이
                // 이미 걸러 여기 못 온다 — 그래도 적는 것은 `when`을 전부 덮게 하기 위해서다.
                FieldType.COLOR -> null
                FieldType.NUMBER, FieldType.BODY_SIZE,
                FieldType.TEXT, FieldType.SELECT, FieldType.MULTI_TEXT, null ->
                    valueMap[field.id]?.value?.toDoubleOrNull()
            }

            if (myValue == null || myValue.isNaN() || myValue.isInfinite()) continue

            var novelPercentile: Float? = null
            var universePercentile: Float? = null

            val isCalculated = field.fieldType == FieldType.CALCULATED
            val isGrade = field.fieldType == FieldType.GRADE

            // 문자열 값을 수치로 변환하는 함수 (GRADE는 등급 매핑 사용)
            val toNumeric: (String) -> Double? = if (isGrade && gradeMap != null) {
                { s -> gradeMap[s] }
            } else {
                { s -> s.toDoubleOrNull() }
            }

            if ("novel" in scopes && novel != null) {
                val allValues: List<Double> = if (isCalculated) {
                    try {
                        computeCalculatedValuesForScope(field, novel.id, universeId)
                    } catch (_: Exception) { emptyList() }
                } else {
                    viewModel.getFieldValuesForNovel(novel.id, field.id)
                        .mapNotNull(toNumeric)
                }
                if (allValues.isNotEmpty()) {
                    val higher = allValues.count { it > myValue }
                    novelPercentile = ((higher.toFloat() / allValues.size) * 100f)
                    novelPercentile = novelPercentile.coerceIn(0f, 100f)
                    if (novelPercentile < 1f) novelPercentile = 1f
                }
            }

            if ("universe" in scopes) {
                val allValues: List<Double> = if (isCalculated) {
                    try {
                        computeCalculatedValuesForScope(field, null, universeId)
                    } catch (_: Exception) { emptyList() }
                } else {
                    viewModel.getFieldValuesForUniverse(universeId, field.id)
                        .mapNotNull(toNumeric)
                }
                if (allValues.isNotEmpty()) {
                    val higher = allValues.count { it > myValue }
                    universePercentile = ((higher.toFloat() / allValues.size) * 100f)
                    universePercentile = universePercentile.coerceIn(0f, 100f)
                    if (universePercentile < 1f) universePercentile = 1f
                }
            }

            if (novelPercentile != null || universePercentile != null) {
                result[field.id] = DynamicFieldRenderer.PercentileInfo(novelPercentile, universePercentile)
            }
        }
        return result
    }

    /**
     * CALCULATED 필드의 백분위 계산을 위해 범위 내 모든 캐릭터의 수식 결과를 계산한다.
     * DB에 저장되지 않는 CALCULATED 값을 각 캐릭터별로 FormulaEvaluator로 평가한다.
     */
    private suspend fun computeCalculatedValuesForScope(
        field: com.novelcharacter.app.data.model.FieldDefinition,
        novelId: Long?,
        universeId: Long?
    ): List<Double> {
        val formula = try {
            org.json.JSONObject(field.config).stringOr("formula", "")
        } catch (_: Exception) { "" }
        if (formula.isBlank()) return emptyList()

        val characters = if (novelId != null) {
            viewModel.getCharactersByNovelList(novelId)
        } else if (universeId != null) {
            viewModel.getCharactersByUniverseList(universeId)
        } else return emptyList()

        val universeIdForFields = universeId
            ?: characters.firstOrNull()?.let { c ->
                c.novelId?.let { viewModel.getNovelById(it)?.universeId }
            }
        if (universeIdForFields == null) return emptyList()

        val allFields = viewModel.getFieldsByUniverseList(universeIdForFields)

        // 캐릭터당 개별 쿼리(N+1) 대신 범위 전체 값을 1회 배치 조회 후 인메모리 그룹핑
        val fieldIdToKey = allFields.associateBy({ it.id }, { it.key })
        val valuesByChar = viewModel.getValuesForCharacters(characters.map { it.id })
            .groupBy { it.characterId }

        // **평가는 배경에서 돈다.** 이 루프는 세계관(또는 작품) **전원**의 수식을 한 명씩
        // 평가한다 — 캐릭터 수백 명 저장소에서 상세 화면을 열 때마다 그만큼의 파싱·계산이
        // 붙는데, 부르는 쪽이 `viewLifecycleOwner.lifecycleScope`(= 주 스레드)라 그 시간이
        // 그대로 화면 멈춤이었다. 뷰를 만지지 않는 순수 계산이라 그대로 옮길 수 있다.
        return withContext(Dispatchers.Default) {
            characters.mapNotNull { char ->
                val charKeyValues = mutableMapOf<String, String>()
                for (v in valuesByChar[char.id].orEmpty()) {
                    val key = fieldIdToKey[v.fieldDefinitionId] ?: continue
                    if (v.value.isNotBlank()) charKeyValues[key] = v.value
                }
                val eval = com.novelcharacter.app.util.FormulaEvaluator(charKeyValues, allFields)
                try { eval.evaluate(formula).takeIf { it.isFinite() } } catch (_: Exception) { null }
            }
        }
    }

    // ===== Images =====

    private fun setupImages(character: com.novelcharacter.app.data.model.Character) {
        // 캐릭터를 통째로 받는다 — 시작 위치를 대표로 잡으려면 포인터와 id가 함께 필요하다(B-103 D4).
        val imagePaths: List<String> = try {
            GSON.fromJson(character.imagePaths, IMAGE_PATHS_TYPE) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }

        if (imagePaths.isEmpty()) {
            binding.imageCarouselContainer.visibility = View.GONE
            binding.representativeMissingNotice.visibility = View.GONE
            return
        }

        binding.imageCarouselContainer.visibility = View.VISIBLE
        binding.imageViewPager.visibility = View.VISIBLE
        binding.imageViewPager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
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
                // Cancel previous image loading job for this ViewHolder
                (imageView.getTag(R.id.image_load_job) as? kotlinx.coroutines.Job)?.cancel()
                imageView.setImageResource(R.drawable.ic_character_placeholder)
                val path = imagePaths[position]
                imageView.setOnClickListener {
                    val bundle = Bundle().apply {
                        putString("imagePaths", character.imagePaths)
                        putInt("startPosition", position)
                    }
                    findNavController().navigateSafe(R.id.characterDetailFragment, R.id.imageViewerFragment, bundle)
                }
                val boundPosition = position
                val job = viewLifecycleOwner.lifecycleScope.launch {
                    val bitmap = withContext(Dispatchers.IO) {
                        com.novelcharacter.app.util.CharacterImageLoader.decodeThumbnail(path, getAppDir(), 1024)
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

        val pick = com.novelcharacter.app.util.CharacterRepresentativeImage.pickFrom(
            imagePaths, character.representativeImagePath, imageSeed, character.id
        )

        // 시작 위치: **대표가 있으면 그 장**, 없으면 시드 랜덤 (B-103 D4).
        // 종전에는 무조건 랜덤이라 대표를 지정해도 상세만 다른 장에서 열렸다.
        if (imagePaths.size > 1) {
            binding.imageViewPager.setCurrentItem(pick.index.coerceAtLeast(0), false)
        }

        setupRepresentativeStar(character, imagePaths, pick)
    }

    /**
     * 대표 지정 ☆ (B-103 D7) + 사후 고지 (D6ⓑ).
     *
     * 탭 = 지금 보고 있는 그 장을 대표로, 다시 탭 = 해제. **1탭이다**(원칙 04).
     * 이미지 탭(=뷰어 열기)과 스와이프는 그대로 둔다 — 기존 제스처를 뺏지 않는다.
     */
    private fun setupRepresentativeStar(
        character: com.novelcharacter.app.data.model.Character,
        imagePaths: List<String>,
        pick: com.novelcharacter.app.util.CharacterRepresentativeImage.Pick
    ) {
        // 지정한 대표를 목록에서 못 찾았다 — 앱 밖 삭제·폴더 왕복처럼 사전 고지가 불가능한
        // 자리다. **포인터를 조용히 지우지 않는다**(D6ⓑ) — 폴더 왕복은 파일을 되돌려 놓을 수
        // 있어서, 잠깐 안 보인다고 지우면 돌아왔을 때 지정이 사라져 있다.
        binding.representativeMissingNotice.visibility =
            if (pick.pinnedMissing) View.VISIBLE else View.GONE

        fun currentPathIsRepresentative(): Boolean {
            val position = binding.imageViewPager.currentItem
            val path = imagePaths.getOrNull(position) ?: return false
            return com.novelcharacter.app.util.ImagePathMatch.same(path, character.representativeImagePath)
        }

        fun renderStar() {
            val pinned = currentPathIsRepresentative()
            binding.btnRepresentativeImage.setImageResource(
                if (pinned) R.drawable.ic_star else R.drawable.ic_star_outline
            )
            binding.btnRepresentativeImage.contentDescription = getString(
                if (pinned) R.string.representative_image_clear else R.string.representative_image_set
            )
        }

        renderStar()

        // 스와이프로 장을 넘기면 ☆도 그 장의 상태를 말해야 한다 — 아니면 지정 여부를
        // 알려면 일일이 눌러 봐야 한다(원칙 04가 금지하는 상태다).
        binding.imageViewPager.unregisterOnPageChangeCallback(representativePageCallback)
        representativePageCallback =
            object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) = renderStar()
            }
        binding.imageViewPager.registerOnPageChangeCallback(representativePageCallback)

        binding.btnRepresentativeImage.setOnClickListener {
            val position = binding.imageViewPager.currentItem
            val path = imagePaths.getOrNull(position) ?: return@setOnClickListener
            val clearing = currentPathIsRepresentative()
            // 저장은 이 자리에서 곧바로 한다(원칙 04 — 저장 버튼을 거치지 않는다).
            // 상세는 편집 폼이 아니므로 취소 계약에 걸리지 않는다.
            viewModel.updateCharacter(
                character.copy(
                    representativeImagePath = if (clearing) "" else path,
                    updatedAt = System.currentTimeMillis()
                )
            )
            Toast.makeText(
                requireContext(),
                if (clearing) R.string.representative_image_cleared else R.string.representative_image_set_done,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private var appDir: java.io.File? = null
    private fun getAppDir(): java.io.File {
        return appDir ?: requireContext().filesDir.also { appDir = it }
    }

    /**
     * 같은 작품 내 다른 캐릭터들의 BODY_SIZE 데이터를 조회하여
     * 현재 캐릭터의 가슴/허리/엉덩이/키 순위를 계산한다.
     *
     * **부위 해석은 [com.novelcharacter.app.util.BodyMeasurements]가 든다**(설계 3-3).
     * 종전에는 여기 인라인 파서(`parseBwh`)가 따로 있어 **파트 라벨도 파트 연결 설정도
     * 보지 않고 늘 앞 세 값을 B/W/H로 봤다** — 같은 화면의 분석 카드는 이미 해석 사다리를
     * 쓰고 있었으므로, 순위만 다른 부위를 세는 일이 실제로 가능했다.
     *
     * 모아 둔 이웃 수치는 [bodyPeerMeasurements]에 남겨 실루엣 크게 보기의 작품 평균
     * 오버레이가 재사용한다(같은 조회를 두 번 하지 않는다).
     * **그 목록은 자기를 뺀 것이다** — 평균은 *다른 캐릭터들*의 평균이고, 자기가 섞이면
     * 이웃이 없는 캐릭터가 자기 대 자기를 재게 된다. 순위의 모집단은 그것과 달리
     * 자기를 포함한다("N명 중 K위").
     */
    private suspend fun computeBodyRanking(
        fields: List<com.novelcharacter.app.data.model.FieldDefinition>,
        values: List<com.novelcharacter.app.data.model.CharacterFieldValue>,
        character: Character,
        novel: com.novelcharacter.app.data.model.Novel?
    ): com.novelcharacter.app.util.RankingInfo? {
        bodyPeerMeasurements = emptyList()
        val novelId = novel?.id ?: return null

        // BODY_SIZE 필드 찾기
        val bodySizeField = fields.find {
            com.novelcharacter.app.data.model.SemanticRole.fromConfig(it.config) ==
                com.novelcharacter.app.data.model.SemanticRole.BODY_SIZE
        } ?: fields.find { it.fieldType == FieldType.BODY_SIZE } ?: return null

        val config = com.novelcharacter.app.data.model.BodyAnalysisConfig.fromConfig(bodySizeField.config)
        val heightField = fields.find {
            com.novelcharacter.app.data.model.SemanticRole.fromConfig(it.config) ==
                com.novelcharacter.app.data.model.SemanticRole.HEIGHT
        }
        val weightField = fields.find {
            com.novelcharacter.app.data.model.SemanticRole.fromConfig(it.config) ==
                com.novelcharacter.app.data.model.SemanticRole.WEIGHT
        }

        fun resolve(
            valuesById: Map<Long, com.novelcharacter.app.data.model.CharacterFieldValue>
        ): com.novelcharacter.app.util.BodyMeasurements? {
            val raw = valuesById[bodySizeField.id]?.value ?: return null
            if (raw.isBlank()) return null
            return com.novelcharacter.app.util.BodyMeasurements.resolve(
                field = bodySizeField,
                rawValue = raw,
                heightText = heightField?.let { valuesById[it.id]?.value },
                weightText = weightField?.let { valuesById[it.id]?.value },
                config = config
            )
        }

        val mine = resolve(values.associateBy { it.fieldDefinitionId }) ?: return null

        // 같은 작품의 모든 캐릭터 수치 수집
        val allCharacters = viewModel.getCharactersByNovelList(novelId)
        if (allCharacters.size <= 1) return null

        // 순위의 모집단([peers])과 '작품 평균'의 재료([others])는 **다른 집합**이다.
        // 순위는 "N명 중 K위"라 자기를 포함해야 하고, 평균은 *다른 캐릭터들*의 평균이라
        // 자기가 들어가면 안 된다. 종전에는 한 목록을 둘 다 썼고, 게다가 그것을
        // `peers.size <= 1` 가드보다 **먼저** 내보내서 — 순위는 접히는데 평균 재료만
        // 살아남아 — 체형을 적은 이웃이 하나도 없는 캐릭터가 **자기 대 자기**를 재고
        // 편차 0.0%·점수 100을 조용히 받았다(기준 문장은 그것을 '작품 평균'이라 불렀다).
        val peers = mutableListOf<com.novelcharacter.app.util.BodyMeasurements>()
        val others = mutableListOf<com.novelcharacter.app.util.BodyMeasurements>()
        // **값을 캐릭터마다 묻지 않는다** — 작품의 캐스트 전원을 도는 루프라 질의 수가
        // 인원에 비례한다(R-53·R-54). 실루엣 편집기의 이웃 조회와 같은 처방이다.
        val valuesByChar = viewModel.getValuesForCharacters(allCharacters.map { it.id })
            .groupBy { it.characterId }
        // 같은 이유로 배경에서 돈다 — 작품의 캐스트 전원을 도는 루프이고 `resolve`는
        // 필드 설정 파싱을 지난다. 뷰를 만지지 않는다.
        withContext(Dispatchers.Default) {
            for (char in allCharacters) {
                val charValues = valuesByChar[char.id].orEmpty().associateBy { it.fieldDefinitionId }
                resolve(charValues)?.let {
                    peers.add(it)
                    if (char.id != character.id) others.add(it)
                }
            }
        }
        // 이웃이 없으면 빈 목록이다 — `peerAverageBody`가 null을 내고, 화면은 '작품 평균'
        // 칩을 아예 내지 않으며 고른 적이 있으면 못 쓴 사실을 먼저 말한다(이미 서 있는 폴백).
        bodyPeerMeasurements = others
        if (peers.size <= 1) return null

        // 부위별로 **값이 있는 캐릭터만** 센다 — 빈 칸을 0으로 세면 순위가 무너진다.
        fun rankOf(pick: (com.novelcharacter.app.util.BodyMeasurements) -> Double?): Int? {
            val my = pick(mine) ?: return null
            val all = peers.mapNotNull(pick)
            if (all.size <= 1) return null
            return com.novelcharacter.app.util.BodyAnalysisHelper.computeRank(my, all)
        }

        val total = peers.count { it.bust != null || it.waist != null || it.hip != null }
        if (total <= 1) return null

        return com.novelcharacter.app.util.RankingInfo(
            bustRank = rankOf { it.bust },
            waistRank = rankOf { it.waist },
            hipRank = rankOf { it.hip },
            heightRank = rankOf { it.heightCm },
            totalCharacters = total
        )
    }

    private fun loadCharacterStats() {
        viewLifecycleOwner.lifecycleScope.launch {
            val character = viewModel.getCharacterByIdSuspend(characterId) ?: return@launch
            val relationships = viewModel.getRelationshipsForCharacterList(characterId)
            val events = viewModel.getEventsForCharacterSuspend(characterId)
            val stateChanges = viewModel.getChangesByCharacterList(characterId)
            val quoteCount = viewModel.countQuotes(characterId)

            // 필드 완성도 — 판정은 [CompletionRate] 하나다(B-100). 종전에는 이 화면만
            // 분모에서 CALCULATED를 빼지 않고 분자로 값을 통째로 세어, **같은 캐릭터가
            // 통계 화면과 다른 %로 보였다.**
            val statsCtx = context ?: return@launch
            val novel = character.novelId?.let { viewModel.getNovelById(it) }
            // **어느 목록인가는 `fieldsForNovel` 한 자리가 정한다**(R-33). 종전에는 세계관이
            // 없으면 곧장 `0f`였다 — 미배정 캐릭터의 완성도가 **전역 구역 필드를 다 채워도
            // 언제나 0%**였고, 그 0이 아래 복잡도 점수·잠재력 등급·특화 유형까지 끌어내렸다.
            // 전역 필드는 2026.08.07 사용자 확정이 그 캐릭터에게 주기로 한 바로 그 필드다.
            val fields = viewModel.fieldsForNovel(novel)
            val fieldCompletion = if (fields.isEmpty()) 0f else {
                val filledDefIds = viewModel.getValuesByCharacterList(characterId)
                    .filter { it.value.isNotBlank() }
                    .map { it.fieldDefinitionId }
                    .toSet()
                com.novelcharacter.app.util.CompletionRate.percentOf(
                    fields, filledDefIds,
                    com.novelcharacter.app.ui.stats.CompletionWeightPrefs.weights(statsCtx)
                ) ?: 0f
            }

            // 복잡도 점수 (StatsDataProvider와 동일한 가중치)
            val relWeight = relationships.size * 2f
            val evtWeight = events.size * 1.5f
            val fieldWeight = (fieldCompletion / 100f) * 5f
            val stateWeight = stateChanges.size * 1f
            val complexity = relWeight + evtWeight + fieldWeight + stateWeight

            // 잠재력 등급 및 특화 유형 계산
            val grade = com.novelcharacter.app.ui.stats.CharacterComplexity.PotentialGrade.fromScore(complexity)
            val specialization = com.novelcharacter.app.ui.stats.CharacterComplexity.Specialization.determine(
                relWeight, evtWeight, fieldWeight, stateWeight
            )

            if (_binding == null) return@launch

            val container = binding.characterStatsContainer
            container.removeAllViews()
            val ctx = context ?: return@launch
            val density = resources.displayMetrics.density

            // 잠재력 등급 + 특화 유형 헤더
            val gradeText = buildString {
                append("${grade.label}")
                if (specialization != com.novelcharacter.app.ui.stats.CharacterComplexity.Specialization.NONE) {
                    append("  ${specialization.icon} ${specialization.label}")
                }
            }
            container.addView(android.widget.TextView(ctx).apply {
                text = gradeText
                textSize = 20f
                setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.primary))
                setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
            })

            val stats = listOf(
                getString(R.string.char_stats_relationship_count, relationships.size),
                getString(R.string.char_stats_event_count, events.size),
                getString(R.string.char_stats_field_completion, fieldCompletion),
                getString(R.string.char_stats_state_changes, stateChanges.size),
                // 명대사 (사용자 요청 2026.08.20) — 세는 것만 더한다. **복잡도 점수에는
                // 넣지 않는다**: 그 가중치는 `StatsDataProvider`와 같은 벌이어야 하고
                // (바로 위 주석의 계약), 한쪽만 고치면 상세와 통계가 다른 등급을 말한다.
                getString(R.string.char_stats_quotes, quoteCount),
                getString(R.string.char_stats_alias_count, character.aliases.size),
                getString(R.string.char_stats_complexity, complexity)
            )

            stats.forEach { text ->
                val tv = android.widget.TextView(ctx).apply {
                    this.text = text
                    textSize = 14f
                    setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.on_surface))
                    setPadding(0, (2 * density).toInt(), 0, (2 * density).toInt())
                }
                container.addView(tv)
            }
        }
    }

    // ===== Menu actions =====

    private fun navigateToGrowthChart() {
        val bundle = Bundle().apply { putLong("characterId", characterId) }
        findNavController().navigateSafe(
            R.id.characterDetailFragment, R.id.characterGrowthFragment, bundle
        )
    }

    /** 다른 해를 보고 있으면 어느 시점을 공유할지 먼저 고른다. null은 기준 프로필이다. */
    private fun chooseSharedYear(then: (Int?) -> Unit) {
        val year = timeSliderHelper.state.year ?: return then(null)
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.share_time_title)
            .setItems(arrayOf(getString(R.string.share_time_year, year), getString(R.string.share_time_baseline))) { _, which ->
                then(year.takeIf { which == 0 })
            }
            .show()
    }

    private fun shareCharacterCard(year: Int?) {
        val character = cachedCharacter ?: return
        val app = requireActivity().application as NovelCharacterApp

        val themes = arrayOf(
            getString(R.string.share_card_theme_light),
            getString(R.string.share_card_theme_dark),
            getString(R.string.share_card_theme_fantasy),
            getString(R.string.share_card_theme_modern)
        )
        val themeValues = CardTheme.entries.toTypedArray()

        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.share_card_theme)
            .setItems(themes) { _, which ->
                val selectedTheme = themeValues[which]
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val fieldValues = withContext(Dispatchers.IO) {
                            app.characterRepository.getValuesByCharacterList(characterId)
                        }
                        val novelId = character.novelId
                        val universeId = if (novelId != null) {
                            withContext(Dispatchers.IO) { app.novelRepository.getNovelById(novelId) }?.universeId
                        } else null
                        val fieldDefs = if (universeId != null) {
                            withContext(Dispatchers.IO) { app.universeRepository.getFieldsByUniverseList(universeId) }
                        } else emptyList()
                        val relationships = withContext(Dispatchers.IO) { SharedRelationship.load(app.database, character, year) }
                        val then = year?.let { withContext(Dispatchers.IO) { CharacterAtYear.load(app.database, character, fieldDefs, it) } }
                        val shown = then?.applyTo(character) ?: character

                        val charBitmap = withContext(Dispatchers.IO) {
                            // 풀사이즈·무가드 디코드는 대용량 이미지에서 OOM 위험 → 공용 유틸로 다운샘플+경로가드.
                            // 카드에 박히는 그림도 대표를 따른다 (B-103 D4) — 종전에는 0번 고정이라
                            // 대표를 지정해도 내보낸 카드만 다른 사람처럼 보였다.
                            com.novelcharacter.app.util.CharacterRepresentativeImage.path(
                                shown.imagePaths, shown.representativeImagePath,
                                imageSeed, character.id
                            )?.let { com.novelcharacter.app.util.CharacterImageLoader.decodeThumbnail(it, getAppDir(), 1024) }
                        }

                        val records = then?.notes ?: com.novelcharacter.app.data.repository.ProfileRecordNotes.of(
                            TemporalRecordRepository(app.database).readProfiles(listOf(characterId)))
                        // 카드는 계산 필드를 싣지 않는다 — 어느 시점을 고르든 같은 항목이 나오게 한다.
                        val shownDefs = if (then == null) fieldDefs else fieldDefs.filter { it.fieldType != FieldType.CALCULATED }
                        val shownValues = then?.fieldValues(characterId, shownDefs) ?: fieldValues
                        if (then?.unreadRecords == true) Toast.makeText(requireContext(), R.string.share_time_unread, Toast.LENGTH_LONG).show()
                        val config = CharacterCardRenderer.CardConfig(theme = selectedTheme)
                        val renderer = CharacterCardRenderer(requireContext())
                        val cardBitmap = withContext(Dispatchers.Default) {
                            renderer.render(shown, shownValues, shownDefs, relationships, charBitmap, config, records)
                        }

                        // Save to cache/exports and share
                        val exportsDir = java.io.File(requireContext().cacheDir, "exports")
                        exportsDir.mkdirs()
                        val file = java.io.File(exportsDir, "character_card_${character.id}.png")
                        withContext(Dispatchers.IO) {
                            file.outputStream().use { cardBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        }
                        val uri = FileProvider.getUriForFile(requireContext(), "${requireContext().packageName}.fileprovider", file)
                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(Intent.createChooser(shareIntent, getString(R.string.share_character_card)))
                    } catch (e: Exception) {
                        if (isAdded) Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun sharePdf(year: Int?) {
        val character = cachedCharacter ?: return
        val app = requireActivity().application as NovelCharacterApp

        // HTML 생성이 오래 걸릴 수 있어 진행 표시 — 조용한 실패와 구분(변수 제어)
        val progress = com.novelcharacter.app.util.createProgressDialog(
            requireContext(), R.string.pdf_generating
        )
        progress.show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val novelId = character.novelId ?: run {
                    Toast.makeText(requireContext(), "작품이 지정되지 않은 캐릭터입니다", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val novel = withContext(Dispatchers.IO) { app.novelRepository.getNovelById(novelId) }
                val universeId = novel?.universeId ?: run {
                    Toast.makeText(requireContext(), "세계관을 찾을 수 없습니다", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val pdfExporter = PdfExporter(requireContext())
                val config = PdfConfig(
                    universeId = universeId,
                    novelIds = listOf(novelId),
                    characterIds = listOf(characterId),
                    profileYear = year
                )
                val html = withContext(Dispatchers.IO) { pdfExporter.generateHtml(config) }

                // **콜백이 프래그먼트를 붙들지 않게 미리 굳힌다.** 페이지 적재는 비동기라
                // 사용자가 그 사이에 화면을 나가면 `requireContext()`·`getString()`이
                // `IllegalStateException`을 던지는데, 그 예외는 **콜백 스레드에서** 나므로
                // 이 코루틴의 `try/catch`가 원리적으로 못 잡는다(앱이 그대로 죽는다).
                // 인쇄 관리자는 앱 컨텍스트로 충분하다.
                val appCtx = requireContext().applicationContext
                val jobName = "${character.name}_${getString(R.string.share_pdf_export)}"
                // **이력 문구도 미리 굳힌다** — 아래 콜백은 화면보다 오래 살 수 있고,
                // 그때 `getString`은 프래그먼트를 거치므로 쓸 수 없다(`jobName`과 같은 이유).
                val shareOk = getString(R.string.result_pdf_shared, character.name)
                val shareFailed = getString(R.string.result_pdf_share_failed)
                val logRepo = (appCtx as com.novelcharacter.app.NovelCharacterApp).operationLogRepository

                // Use WebView to print as PDF
                val webView = WebView(requireContext())
                // **뷰가 사라지면 함께 정리한다** — 종전에는 지역 변수뿐이라 적재 중 화면을
                // 나가면 프래그먼트를 붙든 채 살아남았다(누수).
                pdfWebView?.destroy()
                pdfWebView = webView
                // **주 프레임이 실패한 뒤의 `onPageFinished`를 성공으로 세지 않는다.**
                // WebView는 주 프레임이 죽어도 오류 페이지를 얹고 `onPageFinished`를 부른다 —
                // 빗장이 없으면 이력에 *"공유 실패"*와 *"PDF로 공유했습니다"*가 **나란히**
                // 남고, 인쇄 대화상자에는 캐릭터 대신 **오류 페이지가 PDF로** 올라간다.
                //
                // 빗장이 클로저에 사는 것이 맞다(R-65의 '뷰가 든 빗장'이 아니다): 수명이
                // 화면이 아니라 **이번 적재**이고, 회전하면 `onDestroyView`가 WebView째
                // 파괴해 이 적재 자체가 사라지므로 넘겨야 할 상태가 남지 않는다.
                var mainFrameFailed = false
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String?) {
                        // **진행 표시는 여기서 내린다** — 종전에는 `finally`가 적재를 걸자마자
                        // 내려, 아직 아무것도 안 된 상태에서 창이 사라졌다.
                        progress.dismissSafely()
                        if (mainFrameFailed) return
                        val printManager = appCtx.getSystemService(android.content.Context.PRINT_SERVICE) as PrintManager
                        view.createPrintDocumentAdapter(jobName).let { adapter ->
                            printManager.print(jobName, adapter, PrintAttributes.Builder().build())
                        }
                        // **성공은 여기서 적는다.** 종전에는 `loadDataWithBaseURL`을 걸자마자
                        // 적어서, 적재가 실패해도 이력에는 *"PDF로 공유했습니다"*가 남았다 —
                        // 인쇄 대화상자는 뜬 적도 없는데 기록만 성공이었다(거짓 고지).
                        // `Fragment.logOperation`을 쓰지 않는 것은 그쪽이 화면이 사라지면
                        // 조용히 아무것도 안 적기 때문이다 — 이 콜백은 화면 밖에서 온다.
                        logRepo.logAsync(OpResult.success(OpResult.CAT_SHARE, shareOk))
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: android.webkit.WebResourceRequest,
                        error: android.webkit.WebResourceError
                    ) {
                        // 못 그렸으면 그 자리에서 내린다 — 안 내리면 창이 영영 남는다.
                        progress.dismissSafely()
                        // **주 프레임이 실패했을 때만 적는다** — 나중에 HTML이 이미지를
                        // 물고 오는 날 하위 리소스 오류마다 실패가 쌓이면 이력이 못 쓰게 된다.
                        if (request.isForMainFrame) {
                            mainFrameFailed = true
                            logRepo.logAsync(
                                OpResult.failure(OpResult.CAT_SHARE, shareFailed, error.description?.toString())
                            )
                            // **조용히 실패하지 않는다**(개발 의도 2번). 위 빗장이 인쇄
                            // 대화상자까지 막으므로, 말하지 않으면 사용자에게는 *아무 일도
                            // 안 일어난 것*이다 — 종전에는 오류 페이지라도 대화상자가 떴다.
                            if (isAdded) {
                                Toast.makeText(requireContext(), shareFailed, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                // PDF는 시스템 인쇄 대화상자로 넘어가므로 성공 통보는 그쪽이 담당 —
                // 이력은 **적재가 끝난 뒤** 위 `onPageFinished`가 적는다.
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            } catch (e: Exception) {
                progress.dismissSafely()
                if (isAdded) Toast.makeText(requireContext(), e.message, Toast.LENGTH_SHORT).show()
                logOperation(OpResult.failure(OpResult.CAT_SHARE,
                    getString(R.string.result_pdf_share_failed), e.message))
            }
        }
    }

    /**
     * PDF 공유가 쓰는 WebView — **적재가 비동기라 화면보다 오래 산다.**
     * 뷰가 사라질 때 함께 정리하지 않으면 프래그먼트를 붙든 채 남고, 그때 도착한
     * 콜백이 이미 떨어져 나간 화면을 만진다.
     */
    private var pdfWebView: WebView? = null

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val state = if (_binding != null) timeSliderHelper.state else timeViewState
        state.year?.let { outState.putInt(SELECTED_TIME_YEAR, it) }
        outState.putBoolean(TIME_SLIDER_EXPANDED, state.sliderExpanded)
    }

    override fun onDestroyView() {
        pdfWebView?.destroy()
        pdfWebView = null
        relationshipHelper.cancelJob()
        timeViewState = timeSliderHelper.state
        binding.imageViewPager.adapter = null
        binding.eventsSection.eventsRecyclerView.adapter = null
        quoteHelper.teardown()
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val OPEN_KIND = "openOriginalKind"
        private const val OPEN_ID = "openOriginalId"

        /** 이 원본의 편집 창을 바로 여는 인자. */
        internal fun openOriginal(fact: TimelineFact) =
            bundleOf("characterId" to fact.characterId, OPEN_KIND to fact.kind.name, OPEN_ID to fact.id)

        private const val SELECTED_TIME_YEAR = "selectedTimeYear"
        private const val TIME_SLIDER_EXPANDED = "timeSliderExpanded"
        private val GSON = Gson()
        private val IMAGE_PATHS_TYPE = object : TypeToken<List<String>>() {}.type
    }
}
