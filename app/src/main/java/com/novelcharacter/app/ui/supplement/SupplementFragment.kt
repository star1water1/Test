package com.novelcharacter.app.ui.supplement

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.viewpager2.adapter.FragmentStateAdapter
import com.google.android.material.tabs.TabLayout
import com.google.android.material.tabs.TabLayoutMediator
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Novel
import com.novelcharacter.app.data.model.Universe
import com.novelcharacter.app.databinding.FragmentSupplementBinding

/**
 * 편집 중 이탈 가드 — 랜덤 보충 탭이 인라인 편집 중일 때 탭 전환·필터 변경 등
 * 화면 상태를 바꾸는 조작을 가로채 미저장 변경 확인을 거치게 한다 (변수 제어: 무음 유실 방지).
 */
interface RandomEditGuard {
    /** 현재 이탈을 막아야 하는 상태인가 (편집 모드 + 미저장 변경) */
    fun isBlocking(): Boolean

    /** 이탈 확인 절차(저장/버리기/계속 편집)를 거친 뒤, 진행이 허용되면 [onProceed]를 호출한다 */
    fun requestLeave(onProceed: () -> Unit)
}

/**
 * 보충 화면 호스트 — 상단 공유 필터(세계관/작품 스피너) + 내부 탭 2개(랜덤 보충 / 완성도 검사).
 * 기존 완성도 검사 본문은 AuditSupplementFragment로, 신규 랜덤 카드는 RandomSupplementFragment로 분리.
 */
class SupplementFragment : Fragment() {

    private var _binding: FragmentSupplementBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SupplementViewModel by viewModels()

    private var criteria: SupplementCriteria = SupplementCriteria()

    // 스피너 상태 관리
    private var universes: List<Universe> = emptyList()
    private var filteredNovels: List<Novel> = emptyList()
    private var suppressSpinnerEvents = false
    private var lastUniversePos = 0
    private var lastNovelPos = 0

    /** 랜덤 탭이 인라인 편집 중일 때 등록하는 이탈 가드 (onDestroyView에서 해제) */
    var editGuard: RandomEditGuard? = null

    // 가드를 통과해 확정된 탭 위치 — 가드 우회 선택(접근성 클릭 등)의 사후 복귀 기준
    private var committedTabPos = 0

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSupplementBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        criteria = SupplementCriteria.load(requireContext())

        // 푸시 목적지로 승격 — 업 버튼은 popBackStack 직결이 아니라 뒤로가기 디스패처를
        // 경유해야 랜덤 탭의 미저장 편집 가드(변수 제어)를 우회하지 않는다.
        binding.toolbar.setNavigationIcon(R.drawable.ic_arrow_back)
        binding.toolbar.setNavigationOnClickListener {
            requireActivity().onBackPressedDispatcher.onBackPressed()
        }

        setupFilterCollapse()
        setupPager(savedInstanceState)
        observeViewModel()
    }

    /** 필터 카드 접기/펼치기 — 접힘 상태 영속(재방문 시 복원), 접힌 동안은 한 줄 요약이 조건을 대신 보여준다 */
    private fun setupFilterCollapse() {
        applyFilterCollapsed(viewModel.isFilterCollapsed)
        updateFilterSummary()
        val toggle = View.OnClickListener {
            val next = !viewModel.isFilterCollapsed
            viewModel.setFilterCollapsed(next)
            applyFilterCollapsed(next)
        }
        binding.filterHeaderRow.setOnClickListener(toggle)
        binding.btnToggleFilter.setOnClickListener(toggle)
    }

    private fun applyFilterCollapsed(collapsed: Boolean) {
        val b = _binding ?: return
        b.filterContent.visibility = if (collapsed) View.GONE else View.VISIBLE
        b.btnToggleFilter.rotation = if (collapsed) 180f else 0f
    }

    /** 접힌 헤더의 한 줄 요약 — 스피너 선택이 바뀌는 모든 경로(복원 포함)에서 갱신된다 */
    private fun updateFilterSummary() {
        val b = _binding ?: return
        val universeText = (b.spinnerUniverse.selectedItem as? String)
            ?: getString(R.string.supplement_filter_all_universes)
        val novelText = (b.spinnerNovel.selectedItem as? String)
            ?: getString(R.string.supplement_filter_all_novels)
        b.filterSummaryText.text =
            getString(R.string.supplement_filter_summary, universeText, novelText)
    }

    override fun onResume() {
        super.onResume()
        // 최초 로드 + 보충 편집 후 돌아왔을 때 데이터 갱신
        criteria = SupplementCriteria.load(requireContext())
        viewModel.loadData(criteria)
    }

    /** 랜덤 탭 편집 모드 진입/이탈 시 좌우 스와이프 잠금 (실수로 탭이 넘어가는 것 방지) */
    fun setSwipeLocked(locked: Boolean) {
        _binding?.viewPager?.isUserInputEnabled = !locked
    }

    /** 세계관·작품 필터 해제 — 랜덤 탭의 빈 상태 교정 경로(변수 제어)에서 호출 */
    fun clearFilters() {
        viewModel.setNovelFilter(null)
        applyUniverseSelection(0, universes)
    }

    private fun setupPager(savedInstanceState: Bundle?) {
        binding.viewPager.adapter = SupplementPagerAdapter(this)
        // 두 탭을 모두 살려둔다 — 랜덤 탭의 편집 상태가 탭 전환으로 파괴되지 않도록
        binding.viewPager.offscreenPageLimit = 1

        val titles = listOf(
            getString(R.string.supplement_tab_random),
            getString(R.string.supplement_tab_audit)
        )
        TabLayoutMediator(binding.tabLayout, binding.viewPager) { tab, position ->
            tab.text = titles[position]
        }.attach()

        // 마지막 탭 복원 — 콜드 스타트에서만. 이 시점엔 자식 프래그먼트가 아직 생성 전이라
        // editGuard == null — 우회할 편집 상태 자체가 없어 가드에 안전하다.
        // 회전(savedInstanceState != null) 시에는 ViewPager2 자체 복원에 맡긴다(충돌 방지).
        if (savedInstanceState == null) {
            binding.viewPager.setCurrentItem(viewModel.lastTabPosition, false)
        }

        committedTabPos = binding.viewPager.currentItem
        setupTabGuard()
    }

    /**
     * 탭 전환을 편집 이탈 가드에 태운다. 클릭 리스너 교체로는 막을 수 없다 —
     * TabView.performClick()은 커스텀 리스너 실행 후에도 무조건 tab.select()를 호출하므로,
     * 터치 단계에서 제스처를 소비해 선택 자체를 차단하고 가드 통과 시에만 전환한다.
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupTabGuard() {
        for (i in 0 until binding.tabLayout.tabCount) {
            val tabView = binding.tabLayout.getTabAt(i)?.view ?: continue
            tabView.setOnTouchListener { _, event ->
                val b = _binding ?: return@setOnTouchListener false
                val guard = editGuard
                if (guard == null || !guard.isBlocking() || b.viewPager.currentItem == i) {
                    return@setOnTouchListener false
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    guard.requestLeave { _binding?.viewPager?.setCurrentItem(i, true) }
                }
                true
            }
        }
        // 터치를 거치지 않는 선택(접근성 클릭 등)은 사후 복귀로 방어 —
        // 확정 탭으로 되돌린 뒤 가드 통과 시에만 목표 탭으로 이동한다
        binding.tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                val target = tab.position
                val guard = editGuard
                if (guard != null && guard.isBlocking() && target != committedTabPos) {
                    val b = _binding ?: return
                    b.tabLayout.getTabAt(committedTabPos)?.select()
                    guard.requestLeave { _binding?.viewPager?.setCurrentItem(target, true) }
                } else {
                    // 가드를 통과해 확정된 탭만 저장 — 가드의 사후 복귀(select)는 같은 값 재저장이라 무해
                    committedTabPos = target
                    viewModel.setLastTab(target)
                }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) {}
            override fun onTabReselected(tab: TabLayout.Tab) {}
        })
    }

    private fun observeViewModel() {
        viewModel.universeList.observe(viewLifecycleOwner) { univs ->
            universes = univs
            setupUniverseSpinner(univs)
            // 동명 작품의 이름표는 세계관 이름을 재료로 쓴다 — 세계관 목록이 바뀌면 다시 짓는다.
            if (com.novelcharacter.app.util.NovelPickerLabels.hasDuplicateTitle(filteredNovels)) {
                setupNovelSpinner(filteredNovels)
            }
        }

        viewModel.novelList.observe(viewLifecycleOwner) { novels ->
            // 초기 로드 시 작품 스피너도 설정
            val uId = viewModel.selectedUniverseId
            filteredNovels = if (uId != null) novels.filter { it.universeId == uId } else novels
            setupNovelSpinner(filteredNovels)
        }
    }

    private fun setupUniverseSpinner(univs: List<Universe>) {
        val items = mutableListOf(getString(R.string.supplement_filter_all_universes))
        items.addAll(univs.map { it.name })

        val spinnerAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        suppressSpinnerEvents = true
        binding.spinnerUniverse.adapter = spinnerAdapter

        // 저장된 세계관 필터 복원
        val savedUniverseId = viewModel.selectedUniverseId
        val restoredPos = if (savedUniverseId != null) {
            val idx = univs.indexOfFirst { it.id == savedUniverseId }
            if (idx >= 0) idx + 1 else 0
        } else 0
        binding.spinnerUniverse.setSelection(restoredPos)
        lastUniversePos = restoredPos
        suppressSpinnerEvents = false
        updateFilterSummary()

        // 작품 스피너는 novelList 옵저버에서 복원됨 (이 시점에 novelList 미로드)

        binding.spinnerUniverse.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerEvents) return
                val guard = editGuard
                if (guard != null && guard.isBlocking() && position != lastUniversePos) {
                    // 편집 중 — 선택을 되돌리고 가드 통과 시 다시 적용
                    suppressSpinnerEvents = true
                    binding.spinnerUniverse.setSelection(lastUniversePos)
                    suppressSpinnerEvents = false
                    guard.requestLeave { applyUniverseSelection(position, univs) }
                    return
                }
                applyUniverseSelection(position, univs)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun applyUniverseSelection(position: Int, univs: List<Universe>) {
        val b = _binding ?: return
        lastUniversePos = position
        if (b.spinnerUniverse.selectedItemPosition != position) {
            suppressSpinnerEvents = true
            b.spinnerUniverse.setSelection(position)
            suppressSpinnerEvents = false
        }
        val selectedUniverse = if (position == 0) null else univs[position - 1]
        // **세계관을 고르면 '작품 미배정' 선택은 거둔다** — 그 범위는 *그 세계관의 작품들*이라
        // 작품이 없는 캐릭터는 어차피 걸리지 않는다. 남겨 두면 목록이 빈 채로 서고, 그 이유를
        // 말해 주는 자리가 없다(아래 스피너도 그 상태에서는 그 항목을 내지 않는다).
        if (selectedUniverse != null &&
            viewModel.selectedNovelId == com.novelcharacter.app.util.UnassignedFilter.NO_NOVEL_ID
        ) {
            viewModel.setNovelFilter(null)
        }
        viewModel.setUniverseFilter(selectedUniverse?.id)

        // 작품 스피너 갱신
        filteredNovels = if (selectedUniverse != null) {
            viewModel.getNovelsForUniverse(selectedUniverse.id)
        } else {
            viewModel.novelList.value ?: emptyList()
        }
        setupNovelSpinner(filteredNovels)
    }

    /**
     * 작품 필터 스피너. 0=전체 · 1='작품 미배정' · 2부터 실제 작품.
     *
     * **'작품 미배정'이 있어야 하는 이유**는 이 탭의 일이 *빈 데이터를 채우는 것*이라서다 —
     * 작품에 배정되지 않은 캐릭터가 바로 손볼 거리인데, 종전에는 그들만 모아 볼 길이 없어
     * 전체 목록에서 눈으로 찾아야 했다(원칙 04). 캐릭터 목록은 같은 선택을 이미 제공하고
     * 있었고, sentinel·술어도 그쪽과 **같은 단일 소스**를 쓴다([UnassignedFilter]).
     */
    private fun setupNovelSpinner(novels: List<Novel>) {
        // 세계관을 고른 상태에서는 내지 않는다 — 그 범위에서는 늘 빈 결과인 죽은 선택지다.
        novelSpinnerHasUnassigned = viewModel.selectedUniverseId == null
        val items = mutableListOf(getString(R.string.supplement_filter_all_novels))
        if (novelSpinnerHasUnassigned) items.add(getString(R.string.stats_no_novel_assigned))
        // 동명 작품은 세계관으로 구별한다(NovelPickerLabels) — 이름 재료는 이미 든 세계관 목록이다.
        items.addAll(
            com.novelcharacter.app.util.NovelPickerLabels.forNovels(
                novels, universes.associate { it.id to it.name }
            )
        )

        val spinnerAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_item, items)
        spinnerAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)

        suppressSpinnerEvents = true
        binding.spinnerNovel.adapter = spinnerAdapter

        // 저장된 작품 필터 복원
        val savedNovelId = viewModel.selectedNovelId
        val restoredNovelPos = when {
            savedNovelId == null -> 0
            savedNovelId == com.novelcharacter.app.util.UnassignedFilter.NO_NOVEL_ID ->
                if (novelSpinnerHasUnassigned) 1 else 0
            else -> {
                val idx = novels.indexOfFirst { it.id == savedNovelId }
                if (idx >= 0) idx + novelItemOffset() else 0
            }
        }
        binding.spinnerNovel.setSelection(restoredNovelPos)
        lastNovelPos = restoredNovelPos
        suppressSpinnerEvents = false
        updateFilterSummary()

        binding.spinnerNovel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (suppressSpinnerEvents) return
                val guard = editGuard
                if (guard != null && guard.isBlocking() && position != lastNovelPos) {
                    suppressSpinnerEvents = true
                    binding.spinnerNovel.setSelection(lastNovelPos)
                    suppressSpinnerEvents = false
                    guard.requestLeave { applyNovelSelection(position, novels) }
                    return
                }
                applyNovelSelection(position, novels)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun applyNovelSelection(position: Int, novels: List<Novel>) {
        val b = _binding ?: return
        lastNovelPos = position
        if (b.spinnerNovel.selectedItemPosition != position) {
            suppressSpinnerEvents = true
            b.spinnerNovel.setSelection(position)
            suppressSpinnerEvents = false
        }
        val selectedId = when {
            position == 0 -> null
            position == 1 && novelSpinnerHasUnassigned ->
                com.novelcharacter.app.util.UnassignedFilter.NO_NOVEL_ID
            // 목록이 줄어든 사이에 옛 위치가 들어오면 '전체'로 떨어진다(빈 목록으로 서지 않는다).
            else -> novels.getOrNull(position - novelItemOffset())?.id
        }
        viewModel.setNovelFilter(selectedId)
        updateFilterSummary()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    /** 지금 작품 스피너가 '작품 미배정' 항목을 들고 있는가 — 위치 계산의 단일 소스. */
    private var novelSpinnerHasUnassigned: Boolean = true

    /** 스피너에서 실제 작품이 시작하는 위치. */
    private fun novelItemOffset(): Int = if (novelSpinnerHasUnassigned) 2 else 1

    private inner class SupplementPagerAdapter(fragment: Fragment) : FragmentStateAdapter(fragment) {
        override fun getItemCount(): Int = 2
        override fun createFragment(position: Int): Fragment = when (position) {
            0 -> RandomSupplementFragment()
            else -> AuditSupplementFragment()
        }
    }
}
