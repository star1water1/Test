package com.novelcharacter.app.ui.character

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Faction
import com.novelcharacter.app.data.model.FactionMembership
import com.novelcharacter.app.data.repository.FactionRepository
import com.novelcharacter.app.databinding.SectionCharacterFactionsBinding
import com.novelcharacter.app.ui.adapter.FactionMemberItem
import com.novelcharacter.app.ui.faction.FactionMembershipDialogs
import com.novelcharacter.app.ui.faction.FactionViewModel
import com.novelcharacter.app.util.factionSpanLabel
import com.novelcharacter.app.util.notifyResult
import kotlinx.coroutines.launch

/**
 * 캐릭터의 **소속 세력** 카드 — 캐릭터 상세와 캐릭터 편집이 함께 쓴다.
 *
 * 종전 카드는 칩을 보여 주고 누르면 세력 관리 화면으로 넘어갈 뿐이라, 이 캐릭터를 세력에 넣거나
 * 탈퇴시키려면 세력 화면에서 그 세력을 찾아 멤버 목록을 열어야 했다(사용자 요청 2026.12.01).
 * 이제 카드의 ⊕가 이 캐릭터를 세계관의 세력에 넣고, 칩을 누르면 그 소속의 선택지(가입 연도 ·
 * 순수 제거 · 설정상 탈퇴 / 탈퇴 기록 · 재가입 · 기록 삭제)가 뜬다. 창과 저장은 세력 화면과
 * **같은 것**이다([FactionMembershipDialogs] — 자동 관계 생성·삭제 규칙이 그대로 따라온다).
 *
 * 소속은 **저장된 캐릭터**의 세계관을 기준으로 한다 — 이 카드는 누르는 즉시 저장되는 구역이라
 * 편집 폼에서 아직 저장하지 않은 작품 변경과 섞지 않는다.
 *
 * @param extraItems 부르는 화면만의 선택지(상세의 '세력 관리에서 보기' 등)
 */
class CharacterFactionSection(
    private val fragment: Fragment,
    private val section: SectionCharacterFactionsBinding,
    private val characterViewModel: CharacterViewModel,
    private val factionViewModel: FactionViewModel,
    private val factionRepository: FactionRepository,
    private val characterId: Long,
    private val isBindingAlive: () -> Boolean,
    private val extraItems: (Faction) -> List<Pair<String, () -> Unit>> = { emptyList() }
) {
    private val dialogs = FactionMembershipDialogs(fragment, factionViewModel)

    fun setupAndObserve() {
        section.btnAddFaction.setOnClickListener { startJoin() }

        // 세력 조작의 결과(성공·실패)는 세력 뷰모델의 알림 채널로 온다 — 세력 화면과 같은 처리.
        factionViewModel.result.observe(fragment.viewLifecycleOwner) { result ->
            result?.let {
                fragment.notifyResult(it)
                factionViewModel.clearResult()
            }
        }

        factionRepository.getMembershipsByCharacter(characterId).observe(fragment.viewLifecycleOwner) { memberships ->
            // 앞 그리기를 끊는다 — 가입 직후처럼 갱신이 연달아 오면 두 그리기가 칩을 겹쳐 붙인다.
            renderJob?.cancel()
            renderJob = fragment.viewLifecycleOwner.lifecycleScope.launch { render(memberships) }
        }
    }

    /** 다른 화면이 고른 소속의 선택지를 연다. @return 그 소속이 아직 있는가. */
    suspend fun open(membershipId: Long): Boolean {
        val membership = factionRepository.getMembershipsByCharacterList(characterId).find { it.id == membershipId } ?: return false
        val faction = factionRepository.getFactionById(membership.factionId) ?: return false
        val name = characterViewModel.getCharacterByIdSuspend(characterId)?.name.orEmpty()
        dialogs.showMemberOptions(faction, FactionMemberItem(membership, name), title = faction.name, extraItems = extraItems(faction))
        return true
    }

    private var renderJob: kotlinx.coroutines.Job? = null

    private fun startJoin() {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val character = characterViewModel.getCharacterByIdSuspend(characterId) ?: return@launch
            val universeId = character.novelId?.let { characterViewModel.getNovelById(it) }?.universeId
            if (!fragment.isAdded) return@launch
            if (universeId == null) {
                // 세력은 세계관에 속한다 — 무소속 캐릭터에게는 고를 후보가 없다. 조용히 아무것도
                // 안 하면 눌러도 반응이 없는 버튼이 되므로 사유를 말한다.
                Toast.makeText(fragment.requireContext(), R.string.character_faction_needs_universe, Toast.LENGTH_LONG).show()
                return@launch
            }
            dialogs.showJoinForCharacter(characterId, character.name, universeId)
        }
    }

    private suspend fun render(memberships: List<FactionMembership>) {
        if (!isBindingAlive()) return
        section.factionChipGroup.removeAllViews()

        if (memberships.isEmpty()) {
            section.factionChipGroup.visibility = View.GONE
            section.factionEmptyText.visibility = View.VISIBLE
            return
        }
        section.factionChipGroup.visibility = View.VISIBLE
        section.factionEmptyText.visibility = View.GONE

        val characterName = characterViewModel.getCharacterByIdSuspend(characterId)?.name.orEmpty()
        for (membership in memberships) {
            val faction = factionRepository.getFactionById(membership.factionId) ?: continue
            if (!isBindingAlive()) return
            val ctx = fragment.context ?: return

            val isDeparted = membership.leaveType == FactionMembership.LEAVE_DEPARTED
            // 세력 멤버 목록은 '1000년~' · '탈퇴 (1500년)'을 보여 주는데 이쪽은 이름뿐이라,
            // 같은 소속이 어디서 보느냐에 따라 아는 것이 달랐다. 표기는 세력 화면과 같은
            // 자리(factionSpanLabel)에서 가져온다.
            val span = ctx.factionSpanLabel(membership.joinYear, membership.leaveYear)
            val chipText = when {
                isDeparted && span != null ->
                    fragment.getString(R.string.faction_chip_departed_span, faction.name, span)
                isDeparted -> fragment.getString(R.string.faction_chip_departed, faction.name)
                span != null -> fragment.getString(R.string.faction_chip_span, faction.name, span)
                else -> faction.name
            }

            val chip = Chip(ctx).apply {
                text = chipText
                isClickable = true
                isCheckable = false

                val factionColor = try {
                    Color.parseColor(faction.color)
                } catch (_: Exception) {
                    Color.parseColor("#2196F3")
                }

                if (isDeparted) {
                    // Outlined style for departed members
                    chipBackgroundColor = ColorStateList.valueOf(Color.TRANSPARENT)
                    chipStrokeColor = ColorStateList.valueOf(factionColor)
                    chipStrokeWidth = 2f * fragment.resources.displayMetrics.density
                    setTextColor(factionColor)
                } else {
                    chipBackgroundColor = ColorStateList.valueOf(factionColor)
                    // Determine text color based on background luminance
                    val luminance = (0.299 * Color.red(factionColor) +
                            0.587 * Color.green(factionColor) +
                            0.114 * Color.blue(factionColor)) / 255.0
                    setTextColor(if (luminance > 0.5) Color.BLACK else Color.WHITE)
                }

                setOnClickListener {
                    dialogs.showMemberOptions(
                        faction,
                        FactionMemberItem(membership, characterName),
                        title = chipText,
                        extraItems = extraItems(faction)
                    )
                }
            }
            section.factionChipGroup.addView(chip)
        }
    }
}
