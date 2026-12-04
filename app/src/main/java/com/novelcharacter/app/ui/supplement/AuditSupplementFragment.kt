package com.novelcharacter.app.ui.supplement

import android.graphics.drawable.GradientDrawable
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.slider.Slider
import com.google.android.material.materialswitch.MaterialSwitch
import com.novelcharacter.app.R
import com.novelcharacter.app.databinding.FragmentSupplementAuditBinding
import com.novelcharacter.app.databinding.ItemSupplementCharacterBinding
import com.novelcharacter.app.util.navigateSafe
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.novelcharacter.app.ui.common.filterChip

/**
 * 완성도 검사 탭 — 보충 화면의 두 내부 탭 중 하나 (기존 SupplementFragment 본문 이동).
 * 미흡 항목 감사 결과를 필터/정렬해 보여주고 순차 편집("저장 & 다음")을 시작한다.
 * 세계관/작품 필터는 호스트(SupplementFragment)의 공유 헤더가 담당한다.
 */
class AuditSupplementFragment : Fragment() {

    private var _binding: FragmentSupplementAuditBinding? = null
    private val binding get() = _binding!!

    // 호스트 프래그먼트 스코프 공유 — 두 탭과 호스트가 같은 데이터를 본다
    private val viewModel: SupplementViewModel by viewModels(ownerProducer = { requireParentFragment() })

    private var adapter: SupplementAdapter? = null
    private var criteria: SupplementCriteria = SupplementCriteria()

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSupplementAuditBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        criteria = SupplementCriteria.load(requireContext())

        setupRecyclerView()
        setupFilterChips()
        setupSortChips()
        setupButtons()
        observeViewModel()
    }

    private fun setupRecyclerView() {
        adapter = SupplementAdapter { target ->
            // 개별 캐릭터 클릭 → 편집 화면으로 이동
            val bundle = Bundle().apply {
                putLong("characterId", target.character.id)
            }
            findNavController().navigateSafe(R.id.supplementFragment, R.id.characterEditFragment, bundle)
        }
        binding.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerView.adapter = adapter
    }

    private fun setupFilterChips() {
        val chipGroup = binding.issueFilterChipGroup
        chipGroup.removeAllViews()

        // 각 이슈 타입 칩 (활성화된 기준만)
        val issueChips = mutableListOf<Pair<SupplementIssue, String>>()
        if (criteria.checkImages) issueChips.add(SupplementIssue.NO_IMAGE to getString(R.string.supplement_check_image))
        if (criteria.checkMemo) issueChips.add(SupplementIssue.NO_MEMO to getString(R.string.supplement_check_memo))
        if (criteria.checkAliases) issueChips.add(SupplementIssue.NO_ALIASES to getString(R.string.supplement_check_aliases))
        if (criteria.checkNovel) issueChips.add(SupplementIssue.NO_NOVEL to getString(R.string.supplement_check_novel))
        if (criteria.checkTags) issueChips.add(SupplementIssue.NO_TAGS to getString(R.string.supplement_check_tags))
        if (criteria.checkCustomFields) issueChips.add(SupplementIssue.INCOMPLETE_FIELDS to getString(R.string.supplement_check_fields))
        if (criteria.checkRelationships) issueChips.add(SupplementIssue.NO_RELATIONSHIPS to getString(R.string.supplement_check_relationships))
        if (criteria.checkEvents) issueChips.add(SupplementIssue.NO_EVENTS to getString(R.string.supplement_check_events))
        if (criteria.checkFactions) issueChips.add(SupplementIssue.NO_FACTIONS to getString(R.string.supplement_check_factions))

        // 복원된 필터가 기준 설정에서 꺼진 이슈면 해제 — 보이는 컨트롤 없는 무음 필터가
        // 목록을 조용히 줄이는 것을 막는다(변수 제어). 기준 다이얼로그 dismiss 후 재호출 경로도 커버.
        val restored = viewModel.issueFilter
        if (restored != null && issueChips.none { it.first == restored }) {
            viewModel.setIssueFilter(null)
        }

        // "전체" 칩 — 저장된 필터가 없을 때만 선택 (singleSelection 그룹)
        val allChip = createFilterChip(getString(R.string.supplement_filter_all), null)
        allChip.isChecked = viewModel.issueFilter == null
        chipGroup.addView(allChip)

        for ((issue, label) in issueChips) {
            val chip = createFilterChip(label, issue)
            chip.isChecked = issue == viewModel.issueFilter
            chipGroup.addView(chip)
        }
    }

    private fun createFilterChip(text: String, issue: SupplementIssue?): Chip {
        return filterChip(requireContext()).apply {
            this.text = text
            isCheckable = true
            setOnCheckedChangeListener { _, isChecked ->
                if (isChecked) {
                    viewModel.setIssueFilter(issue)
                }
            }
        }
    }

    private fun setupSortChips() {
        val sortGroup = binding.sortChipGroup
        sortGroup.removeAllViews()

        val sortOptions = listOf(
            SupplementViewModel.SortMode.ISSUES_DESC to getString(R.string.supplement_sort_issues),
            SupplementViewModel.SortMode.NAME_ASC to getString(R.string.supplement_sort_name),
            SupplementViewModel.SortMode.COMPLETION_ASC to getString(R.string.supplement_sort_completion)
        )

        for ((mode, label) in sortOptions) {
            val chip = filterChip(requireContext()).apply {
                text = label
                isCheckable = true
                isChecked = mode == viewModel.sortMode
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        viewModel.setSortMode(mode)
                    }
                }
            }
            sortGroup.addView(chip)
        }
    }

    private fun setupButtons() {
        binding.btnSettings.setOnClickListener { showSettingsDialog() }
        binding.btnStartSupplement.setOnClickListener { startSupplement() }
    }

    private fun observeViewModel() {
        viewModel.isLoading.observe(viewLifecycleOwner) { loading ->
            binding.loadingProgress.visibility = if (loading) View.VISIBLE else View.GONE
        }

        viewModel.targets.observe(viewLifecycleOwner) { targets ->
            adapter?.submitList(targets)
            updateUI(targets)
        }

        viewModel.totalCount.observe(viewLifecycleOwner) {
            updateUI(viewModel.targets.value ?: emptyList())
        }
        // 범위 총수·범위 내 미완료 수도 화면을 다시 그린다 — 필터를 바꾸면 이 둘이 바뀐다.
        viewModel.scopedTotal.observe(viewLifecycleOwner) {
            updateUI(viewModel.targets.value ?: emptyList())
        }
        viewModel.scopedTargetCount.observe(viewLifecycleOwner) {
            updateUI(viewModel.targets.value ?: emptyList())
        }
    }

    private fun updateUI(targets: List<SupplementTarget>) {
        // 목록에 보이는 수(이슈 필터까지 걸린 것)와 **완료율의 분자·분모**는 다른 수다.
        // 종전에는 분모가 필터 밖 전수(totalCount)라, 손댈 것이 산더미인 작품을 골라도
        // 완료율이 90%대로 떠 화면이 사실이 아닌 진척도를 말했다(B-100 결).
        val total = viewModel.scopedTotal.value ?: 0
        val targetCount = targets.size
        // 분자는 **이슈 필터를 걸기 전** 미완료 수로 잰다 — 이슈로 좁힐 때마다 완료율이
        // 뛰면 그 수는 아무것도 뜻하지 않는다.
        val scopedTargets = viewModel.scopedTargetCount.value ?: targetCount
        val completedCount = (total - scopedTargets).coerceAtLeast(0)
        // **분모가 0인 것은 '완료'가 아니라 '잴 것이 없음'이다**(콜드 검토 2026.08.21).
        // 종전에는 100%로 접혀, 캐릭터를 아직 안 붙인 작품을 고르면 "100% (0/0)"과
        // "모든 캐릭터의 정보가 완성되었습니다!"가 함께 떴다 — 없는 사실을 다 끝났다고 말한다.
        val completionRate = if (total > 0) completedCount * 100 / total else 0

        // **빈 화면 판정은 전수로 남긴다** — 필터가 아무것도 못 고른 것과 앱에 캐릭터가
        // 하나도 없는 것은 다른 사실이고, "캐릭터를 먼저 추가해 보세요"는 뒤엣것의 안내다.
        if ((viewModel.totalCount.value ?: 0) == 0) {
            binding.contentLayout.visibility = View.GONE
            binding.emptyText.visibility = View.VISIBLE
            binding.emptyText.text = getString(R.string.supplement_no_characters)
            return
        }

        binding.contentLayout.visibility = View.VISIBLE
        binding.emptyText.visibility = View.GONE

        binding.targetCountText.text = targetCount.toString()
        binding.totalCountText.text = total.toString()
        binding.completionRateText.text = getString(R.string.supplement_completion_format, completionRate, completedCount, total)
        binding.completionProgressBar.progress = completionRate

        if (total == 0) {
            // 앱이 빈 것과 **필터가 빈 것**은 다른 사실이라 문구도 다르다.
            binding.startDescText.text = getString(R.string.supplement_scope_empty)
            binding.btnStartSupplement.isEnabled = false
            binding.listHeaderText.text = getString(R.string.supplement_scope_empty)
        } else if (targetCount == 0) {
            binding.startDescText.text = getString(R.string.supplement_all_complete)
            binding.btnStartSupplement.isEnabled = false
            binding.listHeaderText.text = getString(R.string.supplement_no_targets)
        } else {
            binding.startDescText.text = getString(R.string.supplement_start_desc, targetCount)
            binding.btnStartSupplement.isEnabled = true
            binding.listHeaderText.text = getString(R.string.supplement_target_count) + " ($targetCount)"
        }
    }

    private fun startSupplement() {
        val targets = viewModel.targets.value ?: return
        if (targets.isEmpty()) return

        val ids = targets.map { it.character.id }.toLongArray()
        // 각 캐릭터별 이슈 라벨을 직렬화하여 전달
        val issueLabelsArray = targets.map { t ->
            t.issues.joinToString(", ") { it.label }
        }.toTypedArray()
        val bundle = Bundle().apply {
            putLong("characterId", ids[0])
            putBoolean("supplementMode", true)
            putInt("supplementIndex", 0)
            putLongArray("supplementIds", ids)
            putStringArray("supplementIssueLabelsArray", issueLabelsArray)
            putString("supplementIssueLabels", issueLabelsArray.getOrNull(0) ?: "")
        }

        findNavController().navigateSafe(R.id.supplementFragment, R.id.characterEditFragment, bundle)
    }

    private fun showSettingsDialog() {
        val dialogView = LayoutInflater.from(requireContext())
            .inflate(R.layout.dialog_supplement_settings, null)

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(getString(R.string.supplement_settings_title))
            .setView(dialogView)
            .setCancelable(true)
            .create()

        // 스위치 바인딩
        val switchImage = dialogView.findViewById<MaterialSwitch>(R.id.switchImage)
        val switchMemo = dialogView.findViewById<MaterialSwitch>(R.id.switchMemo)
        val switchAliases = dialogView.findViewById<MaterialSwitch>(R.id.switchAliases)
        val switchNovel = dialogView.findViewById<MaterialSwitch>(R.id.switchNovel)
        val switchTags = dialogView.findViewById<MaterialSwitch>(R.id.switchTags)
        val switchFields = dialogView.findViewById<MaterialSwitch>(R.id.switchFields)
        val switchRelationships = dialogView.findViewById<MaterialSwitch>(R.id.switchRelationships)
        val switchEvents = dialogView.findViewById<MaterialSwitch>(R.id.switchEvents)
        val switchFactions = dialogView.findViewById<MaterialSwitch>(R.id.switchFactions)
        val thresholdSlider = dialogView.findViewById<Slider>(R.id.thresholdSlider)
        val thresholdLayout = dialogView.findViewById<View>(R.id.thresholdLayout)
        val thresholdLabel = dialogView.findViewById<android.widget.TextView>(R.id.thresholdLabel)

        // 현재 값 설정
        switchImage.isChecked = criteria.checkImages
        switchMemo.isChecked = criteria.checkMemo
        switchAliases.isChecked = criteria.checkAliases
        switchNovel.isChecked = criteria.checkNovel
        switchTags.isChecked = criteria.checkTags
        switchFields.isChecked = criteria.checkCustomFields
        switchRelationships.isChecked = criteria.checkRelationships
        switchEvents.isChecked = criteria.checkEvents
        switchFactions.isChecked = criteria.checkFactions
        thresholdSlider.value = criteria.fieldCompletionThreshold.toFloat()
        thresholdLayout.visibility = if (criteria.checkCustomFields) View.VISIBLE else View.GONE
        thresholdLabel.text = getString(R.string.supplement_field_threshold_format, criteria.fieldCompletionThreshold)

        // 슬라이더 연동
        switchFields.setOnCheckedChangeListener { _, isChecked ->
            thresholdLayout.visibility = if (isChecked) View.VISIBLE else View.GONE
        }
        thresholdSlider.addOnChangeListener { _, value, _ ->
            thresholdLabel.text = getString(R.string.supplement_field_threshold_format, value.toInt())
        }

        // 기본값 초기화
        dialogView.findViewById<View>(R.id.btnResetDefaults).setOnClickListener {
            val defaults = SupplementCriteria()
            switchImage.isChecked = defaults.checkImages
            switchMemo.isChecked = defaults.checkMemo
            switchAliases.isChecked = defaults.checkAliases
            switchNovel.isChecked = defaults.checkNovel
            switchTags.isChecked = defaults.checkTags
            switchFields.isChecked = defaults.checkCustomFields
            switchRelationships.isChecked = defaults.checkRelationships
            switchEvents.isChecked = defaults.checkEvents
            switchFactions.isChecked = defaults.checkFactions
            thresholdSlider.value = defaults.fieldCompletionThreshold.toFloat()
        }

        // 저장은 dismiss 리스너로 일원화 — 닫기 버튼·바깥 탭·뒤로가기 어느 경로로 닫아도
        // 변경이 조용히 버려지지 않는다 (변수 제어: 무음 폐기 금지)
        dialog.setOnDismissListener {
            val ctx = context ?: return@setOnDismissListener
            criteria = SupplementCriteria(
                checkImages = switchImage.isChecked,
                checkMemo = switchMemo.isChecked,
                checkAliases = switchAliases.isChecked,
                checkNovel = switchNovel.isChecked,
                checkTags = switchTags.isChecked,
                checkCustomFields = switchFields.isChecked,
                fieldCompletionThreshold = thresholdSlider.value.toInt(),
                checkRelationships = switchRelationships.isChecked,
                checkEvents = switchEvents.isChecked,
                checkFactions = switchFactions.isChecked
            )
            SupplementCriteria.save(ctx, criteria)

            // 필터 칩 재생성 및 데이터 리로드
            if (_binding != null && isAdded) {
                setupFilterChips()
                viewModel.loadData(criteria)
            }
        }

        dialogView.findViewById<View>(R.id.btnClose).setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ========== 내부 어댑터 ==========

    private class SupplementAdapter(
        private val onClick: (SupplementTarget) -> Unit
    ) : RecyclerView.Adapter<SupplementAdapter.ViewHolder>() {

        private var items: List<SupplementTarget> = emptyList()
        private val gson = com.google.gson.Gson()
        private val imagePathsType = object : com.google.gson.reflect.TypeToken<List<String>>() {}.type
        private var scope: kotlinx.coroutines.CoroutineScope? = null

        fun submitList(list: List<SupplementTarget>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
            super.onAttachedToRecyclerView(recyclerView)
            scope?.cancel()
            // 썸네일 디코딩 실패가 어댑터 스코프 전체를 죽이지 않도록 예외 핸들러 장착 (기술부채 R2-8)
            val handler = CoroutineExceptionHandler { _, e ->
                Log.w("SupplementAdapter", "thumbnail load failed", e)
            }
            scope = kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.Dispatchers.Main + kotlinx.coroutines.SupervisorJob() + handler
            )
        }

        override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
            super.onDetachedFromRecyclerView(recyclerView)
            scope?.cancel()
            scope = null
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemSupplementCharacterBinding.inflate(
                LayoutInflater.from(parent.context), parent, false
            )
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            holder.bind(items[position], position + 1)
        }

        override fun getItemCount() = items.size

        inner class ViewHolder(
            private val binding: ItemSupplementCharacterBinding
        ) : RecyclerView.ViewHolder(binding.root) {

            fun bind(target: SupplementTarget, index: Int) {
                binding.indexText.text = index.toString()
                binding.characterName.text = target.character.displayName

                // 미흡 항목 요약
                val issueLabels = target.issues.joinToString(", ") { it.label }
                binding.issueText.text = itemView.context.getString(R.string.supplement_issue_summary, issueLabels)

                // 이미지 — IO 스레드에서 비동기 디코딩
                val imagePaths = try {
                    gson.fromJson<List<String>>(target.character.imagePaths, imagePathsType) ?: emptyList()
                } catch (_: Exception) { emptyList() }

                binding.characterImage.setImageResource(R.drawable.ic_character_placeholder)
                if (imagePaths.isNotEmpty()) {
                    val path = imagePaths[0]
                    val appDir = itemView.context.filesDir
                    val charId = target.character.id
                    scope?.launch {
                        val targetSize = (48 * itemView.context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
                        // 공용 유틸 위임 — filesDir 경로 가드 + 총 픽셀 상한(파노라마 OOM 방지, P2-6).
                        val bitmap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            com.novelcharacter.app.util.CharacterImageLoader.decodeThumbnail(path, appDir, targetSize)
                        }
                        // ViewHolder가 재활용되었을 수 있으므로 검증
                        if (bitmap != null && bindingAdapterPosition != RecyclerView.NO_POSITION) {
                            val item = items.getOrNull(bindingAdapterPosition)
                            if (item?.character?.id == charId) {
                                binding.characterImage.setImageBitmap(bitmap)
                            }
                        }
                    }
                }

                // 완성률 배지
                val ctx = itemView.context
                if (target.fieldCompletion >= 0) {
                    val pct = target.fieldCompletion.toInt()
                    binding.completionBadge.text = "${pct}%"
                    val color = when {
                        pct < 30 -> ContextCompat.getColor(ctx, R.color.supplement_badge_high)
                        pct < 70 -> ContextCompat.getColor(ctx, R.color.supplement_badge_mid)
                        else -> ContextCompat.getColor(ctx, R.color.supplement_badge_low)
                    }
                    val bg = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(color)
                    }
                    binding.completionBadge.background = bg
                    binding.completionBadge.setTextColor(com.novelcharacter.app.util.ContrastText.on(color))
                } else {
                    binding.completionBadge.text = ctx.getString(R.string.supplement_field_na)
                    val naColor = ContextCompat.getColor(ctx, R.color.text_secondary)
                    val bg = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(naColor)
                    }
                    binding.completionBadge.background = bg
                    binding.completionBadge.setTextColor(com.novelcharacter.app.util.ContrastText.on(naColor))
                }

                itemView.setOnClickListener { onClick(target) }
            }
        }
    }
}
