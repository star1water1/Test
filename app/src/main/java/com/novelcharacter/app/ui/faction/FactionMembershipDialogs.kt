package com.novelcharacter.app.ui.faction

import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.Faction
import com.novelcharacter.app.data.repository.MemberAddResult
import com.novelcharacter.app.ui.adapter.FactionMemberItem
import com.novelcharacter.app.util.FactionStanding
import com.novelcharacter.app.util.MembershipTimeline
import com.novelcharacter.app.util.factionSpanLabel
import com.novelcharacter.app.util.setValidatedPositiveButton
import com.novelcharacter.app.util.showInlineError
import kotlinx.coroutines.launch

/**
 * 한 사람의 **한 세력 소속**을 고치는 창들 — 세력 화면과 캐릭터 화면(상세·편집)이 함께 쓴다.
 *
 * ## 왜 꺼냈는가 (사용자 요청 2026.12.01)
 *
 * 캐릭터의 소속은 종전에 **세력 관리 화면에서만** 고칠 수 있었다 — 캐릭터 화면의 소속 칩은
 * 그 화면으로 넘어가는 링크였다. 캐릭터 편집 안에서 소속을 고치게 하려면 같은 창들이 그쪽에도
 * 서야 하는데, 창을 복붙하면 검증(구간 겹침·재가입 연도 — [MembershipTimeline])과 고지
 * (관계 변화 이동 건수·건너뛴 자동 관계)가 두 벌이 되어 한쪽만 낡는다(R-46). 그래서 창은
 * 여기 한 자리에 두고 두 화면이 부른다. 저장은 어느 쪽에서 불러도 [FactionViewModel]의
 * 같은 경로(자동 관계 생성·삭제 규칙 포함)를 지난다.
 *
 * 창은 [fragment]의 화면 수명에 묶인다 — 대기(코루틴)는 `viewLifecycleOwner`에서 돌고, 돌아온
 * 뒤 화면이 사라졌으면 창을 세우지 않는다.
 */
class FactionMembershipDialogs(
    private val fragment: Fragment,
    private val viewModel: FactionViewModel
) {
    private fun getString(id: Int, vararg args: Any): String = fragment.getString(id, *args)
    private val density get() = fragment.resources.displayMetrics.density

    private fun formContainer(): LinearLayout = LinearLayout(fragment.requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding((24 * density).toInt(), (16 * density).toInt(), (24 * density).toInt(), 0)
    }

    private fun yearInput(hintRes: Int, initial: Int? = null): EditText =
        EditText(fragment.requireContext()).apply {
            hint = getString(hintRes)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(initial?.toString() ?: "")
        }

    private fun note(textRes: Int): TextView = TextView(fragment.requireContext()).apply {
        text = getString(textRes)
        textSize = 12f
        setPadding(0, (8 * density).toInt(), 0, 0)
    }

    /**
     * 소속 한 줄의 선택지. 지금 소속이면 가입 연도·순수 제거·설정상 탈퇴, 끝난 소속이면
     * 탈퇴 기록 편집·재가입·기록 삭제.
     *
     * 종전에는 탈퇴한 멤버를 누르면 **아무 일도 일어나지 않았다**(조용한 무동작) —
     * 끝난 소속에는 끝난 소속에 맞는 선택지를 준다.
     *
     * @param extraItems 부르는 화면만의 선택지(예: 캐릭터 상세의 '세력 관리에서 보기') — 맨 뒤에 붙는다
     */
    fun showMemberOptions(
        faction: Faction,
        item: FactionMemberItem,
        title: String = item.characterName,
        extraItems: List<Pair<String, () -> Unit>> = emptyList()
    ) {
        val current = FactionStanding.isCurrent(item.membership)
        val base: List<Pair<String, () -> Unit>> = if (current) listOf(
            getString(R.string.faction_join_year_edit) to { showJoinYearEdit(faction, item) },
            getString(R.string.faction_member_remove) to { confirmRemove(faction, item) },
            getString(R.string.faction_member_depart) to { showDeparture(faction, item) }
        ) else listOf(
            getString(R.string.faction_departure_edit) to { showDepartureEdit(faction, item) },
            getString(R.string.faction_member_rejoin) to { showRejoin(faction, item) },
            getString(R.string.faction_membership_delete) to { confirmDeleteRecord(item) }
        )
        val all = base + extraItems
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(title)
            .setItems(all.map { it.first }.toTypedArray()) { _, which -> all[which].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmRemove(faction: Faction, item: FactionMemberItem) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.faction_member_remove)
            .setMessage(getString(R.string.faction_member_remove_confirm, item.characterName, faction.name))
            .setPositiveButton(R.string.delete) { _, _ ->
                viewModel.removeMember(faction.id, item.membership.characterId)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteRecord(item: FactionMemberItem) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.faction_membership_delete)
            .setMessage(getString(R.string.faction_membership_delete_confirm, item.characterName))
            .setPositiveButton(R.string.delete) { _, _ ->
                viewModel.deleteMembershipRecord(item.membership.id)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /**
     * 소속 구간을 사람이 읽는 말로 — 겹침 고지에 쓴다.
     * 표기는 캐릭터 화면의 세력 칩과 **같은 자리**에서 가져온다(각자 조립하면 갈라진다).
     */
    private fun spanLabel(span: MembershipTimeline.Span): String =
        fragment.requireContext().factionSpanLabel(span.joinYear, span.leaveYear)
            ?: getString(R.string.faction_span_unknown)

    /**
     * 끝난 소속(탈퇴) 기록 편집 — 네 값 전부.
     * 활성 멤버는 가입 연도만 고치면 되지만, 끝난 소속에는 사용자가 정한 값이 넷 있고
     * 종전에는 **하나도 고칠 수 없었다**(잘못 적었으면 지우고 처음부터 다시).
     */
    fun showDepartureEdit(faction: Faction, item: FactionMemberItem) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val others = viewModel.otherSpansFor(
                faction.id, item.membership.characterId, item.membership.id)
            if (!fragment.isAdded) return@launch
            val ctx = fragment.requireContext()
            val container = formContainer()
            val editJoin = yearInput(R.string.faction_join_year_optional, item.membership.joinYear)
            container.addView(editJoin)
            val editLeave = yearInput(R.string.faction_leave_year, item.membership.leaveYear)
            container.addView(editLeave)
            val editRelType = EditText(ctx).apply {
                hint = getString(R.string.faction_departed_relation)
                setText(item.membership.departedRelationType ?: "전 ${faction.autoRelationType}")
            }
            container.addView(editRelType)
            container.addView(TextView(ctx).apply {
                text = getString(R.string.faction_auto_relation_intensity)
                setPadding(0, (12 * density).toInt(), 0, 0)
            })
            val sliderIntensity = Slider(ctx).apply {
                valueFrom = 1f; valueTo = 10f; stepSize = 1f
                value = (item.membership.departedIntensity ?: 1).coerceIn(1, 10).toFloat()
            }
            container.addView(sliderIntensity)
            container.addView(note(R.string.faction_departure_edit_hint))

            val dialog = MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.faction_departure_edit)
                .setView(container)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.cancel, null)
                .create()

            dialog.setValidatedPositiveButton {
                val joinText = editJoin.text.toString().trim()
                val join = if (joinText.isEmpty()) null else joinText.toIntOrNull()
                if (joinText.isNotEmpty() && join == null) {
                    editJoin.showInlineError(getString(R.string.faction_join_year_invalid))
                    return@setValidatedPositiveButton false
                }
                val leave = editLeave.text.toString().trim().toIntOrNull()
                if (leave == null) {
                    editLeave.showInlineError(getString(R.string.faction_leave_year_required))
                    return@setValidatedPositiveButton false
                }
                // 만들 때와 달리 앞뒤 양쪽에 다른 소속이 있을 수 있어 구간 겹침으로 본다.
                when (val v = MembershipTimeline.validateSpan(
                    MembershipTimeline.Span(join, leave), others)) {
                    is MembershipTimeline.SpanVerdict.JoinNotBeforeLeave -> {
                        editJoin.showInlineError(getString(
                            R.string.faction_join_not_before_leave, v.joinYear, v.leaveYear))
                        return@setValidatedPositiveButton false
                    }
                    is MembershipTimeline.SpanVerdict.OverlapsOther -> {
                        editLeave.showInlineError(getString(
                            R.string.faction_span_overlaps, spanLabel(v.other)))
                        return@setValidatedPositiveButton false
                    }
                    MembershipTimeline.SpanVerdict.Ok -> Unit
                }
                val relType = editRelType.text.toString().trim()
                    .ifEmpty { "전 ${faction.autoRelationType}" }
                viewModel.updateDepartedMembership(
                    item.membership.id, join, leave, relType, sliderIntensity.value.toInt()
                ) { moved ->
                    if (!fragment.isAdded || moved <= 0) return@updateDepartedMembership
                    Toast.makeText(ctx, getString(
                        R.string.faction_departure_relation_changes_moved, moved),
                        Toast.LENGTH_LONG).show()
                }
                true
            }
            dialog.show()
        }
    }

    /**
     * 가입 연도 편집 — 비우면 '시점 불명'으로 되돌린다. 검증 실패 시 창을 유지한다(R-27).
     * 겹침 판정은 탈퇴 기록 편집과 **같은 규칙**을 쓴다 — 이 캐릭터가 같은 세력에 여러 번
     * 소속됐다면 가입 연도를 앞으로 당기다 옛 소속을 침범할 수 있다.
     */
    fun showJoinYearEdit(faction: Faction, item: FactionMemberItem) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val others = viewModel.otherSpansFor(faction.id, item.membership.characterId, item.membership.id)
            if (!fragment.isAdded) return@launch
            val container = formContainer()
            val editYear = yearInput(R.string.faction_join_year_optional, item.membership.joinYear)
            container.addView(editYear)
            container.addView(note(R.string.faction_join_year_edit_hint))

            val dialog = MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.faction_join_year_edit)
                .setView(container)
                .setPositiveButton(R.string.save, null)
                .setNegativeButton(R.string.cancel, null)
                .create()

            dialog.setValidatedPositiveButton {
                val text = editYear.text.toString().trim()
                val year = if (text.isEmpty()) null else text.toIntOrNull()
                if (text.isNotEmpty() && year == null) {
                    editYear.showInlineError(getString(R.string.faction_join_year_invalid))
                    return@setValidatedPositiveButton false
                }
                when (val v = MembershipTimeline.validateSpan(
                    MembershipTimeline.Span(year, item.membership.leaveYear), others)) {
                    is MembershipTimeline.SpanVerdict.JoinNotBeforeLeave -> {
                        editYear.showInlineError(getString(
                            R.string.faction_join_not_before_leave, v.joinYear, v.leaveYear))
                        return@setValidatedPositiveButton false
                    }
                    is MembershipTimeline.SpanVerdict.OverlapsOther -> {
                        editYear.showInlineError(getString(
                            R.string.faction_span_overlaps, spanLabel(v.other)))
                        return@setValidatedPositiveButton false
                    }
                    MembershipTimeline.SpanVerdict.Ok -> Unit
                }
                viewModel.updateJoinYear(item.membership.id, year)
                true
            }
            dialog.show()
        }
    }

    /** 재가입 — 새 소속을 만든다. 이전 탈퇴 기록은 이력으로 남는다. */
    fun showRejoin(faction: Faction, item: FactionMemberItem) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            // 새 소속은 **마지막 탈퇴 뒤**여야 한다 — 앞이면 같은 해에 나가 있으면서 들어와 있게 된다.
            // 사용자가 옛 탈퇴 줄을 눌러 재가입할 수 있으므로 그 줄이 아니라 가장 늦은 탈퇴를 본다.
            val previousLeave = viewModel.latestLeaveYearFor(faction.id, item.membership.characterId)
            if (!fragment.isAdded) return@launch
            showJoinYearDialog(
                title = getString(R.string.faction_member_rejoin),
                noteRes = R.string.faction_member_rejoin_notice,
                previousLeave = previousLeave
            ) { year -> addOne(faction, item.membership.characterId, year, rejoin = true) }
        }
    }

    /**
     * **캐릭터 쪽에서** 세력에 넣는 창 (사용자 요청 2026.12.01 — 캐릭터 편집에서 소속을 고친다).
     *
     * 세력 화면의 [멤버 추가]는 *세력 하나에 여럿*을 넣는 창이고, 이것은 *사람 하나를 세력 하나에*
     * 넣는 창이다. 저장은 같은 경로(`addMembers`)이므로 자동 관계 생성 규칙·재가입 연도 규칙이
     * 그대로 따라온다. 후보 목록은 그 사람의 세계관의 세력이며, 이미 소속 중인 세력은 그렇다고
     * 보이고 고를 수 없다(골라도 건너뛸 뿐이라 조용한 무동작이 된다).
     */
    fun showJoinForCharacter(characterId: Long, characterName: String, universeId: Long) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val factions = viewModel.getFactionsForUniverse(universeId)
            if (!fragment.isAdded) return@launch
            val ctx = fragment.requireContext()
            if (factions.isEmpty()) {
                Toast.makeText(ctx, R.string.character_faction_none_in_universe, Toast.LENGTH_LONG).show()
                return@launch
            }
            val summaries = factions.associate { f ->
                f.id to viewModel.getMembershipSummaryForFaction(f.id)[characterId]
            }
            if (!fragment.isAdded) return@launch
            val labels = factions.map { f ->
                when (summaries[f.id]?.state) {
                    MemberState.ACTIVE -> "${f.name} · ${getString(R.string.faction_member_state_active)}"
                    MemberState.DEPARTED -> "${f.name} · ${getString(R.string.faction_member_state_departed)}"
                    null -> f.name
                }
            }
            MaterialAlertDialogBuilder(ctx)
                .setTitle(getString(R.string.character_faction_join_title, characterName))
                .setItems(labels.toTypedArray()) { _, which ->
                    val faction = factions[which]
                    val summary = summaries[faction.id]
                    if (summary?.state == MemberState.ACTIVE) {
                        Toast.makeText(ctx, getString(R.string.character_faction_already_member, faction.name), Toast.LENGTH_SHORT).show()
                        return@setItems
                    }
                    showJoinYearDialog(
                        title = getString(R.string.character_faction_join_year_title, faction.name),
                        noteRes = if (summary?.state == MemberState.DEPARTED) R.string.faction_member_rejoin_notice else null,
                        previousLeave = summary?.latestLeaveYear
                    ) { year -> addOne(faction, characterId, year, rejoin = summary != null) }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    /** 가입 연도 하나를 받는 창 — 재가입이면 이전 탈퇴 뒤인지 본다([MembershipTimeline.validateJoinYear]). */
    private fun showJoinYearDialog(title: String, noteRes: Int?, previousLeave: Int?, onOk: (Int?) -> Unit) {
        val container = formContainer()
        val editYear = yearInput(R.string.faction_join_year_optional)
        container.addView(editYear)
        if (noteRes != null) container.addView(note(noteRes))

        val dialog = MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setValidatedPositiveButton {
            val text = editYear.text.toString().trim()
            val year = if (text.isEmpty()) null else text.toIntOrNull()
            if (text.isNotEmpty() && year == null) {
                editYear.showInlineError(getString(R.string.faction_join_year_invalid))
                return@setValidatedPositiveButton false
            }
            when (val verdict = MembershipTimeline.validateJoinYear(year, previousLeave)) {
                is MembershipTimeline.JoinYearVerdict.Required -> {
                    editYear.showInlineError(getString(
                        R.string.faction_join_year_required_after_leave, verdict.previousLeaveYear))
                    return@setValidatedPositiveButton false
                }
                is MembershipTimeline.JoinYearVerdict.BeforePreviousLeave -> {
                    editYear.showInlineError(getString(
                        R.string.faction_join_year_before_leave,
                        verdict.joinYear, verdict.previousLeaveYear))
                    return@setValidatedPositiveButton false
                }
                MembershipTimeline.JoinYearVerdict.Ok -> Unit
            }
            onOk(year)
            true
        }
        dialog.show()
    }

    /** 한 사람을 넣는다 — 멤버 추가와 같은 경로라 자동 관계 생성 규칙도 그대로 따라간다. */
    private fun addOne(faction: Faction, characterId: Long, year: Int?, rejoin: Boolean) {
        val ctx = fragment.requireContext()
        viewModel.addMembers(faction.id, listOf(characterId), year) { result: MemberAddResult ->
            if (!fragment.isAdded) return@addMembers
            val parts = mutableListOf<String>()
            if (result.added > 0) {
                parts.add(if (rejoin) getString(R.string.faction_member_rejoined)
                else getString(R.string.character_faction_joined, faction.name))
            }
            // 탈퇴는 관계를 지우지 않고 변화 이력만 남기므로, 재가입 때 자동 관계가 이미 있는 것이
            // 정상이다 — '수동 관계 우선'(처음 가입)과 사유가 달라 문구를 가른다.
            if (result.autoRelationsSkipped > 0) {
                parts.add(
                    if (rejoin) getString(R.string.faction_auto_relation_kept, result.autoRelationsSkipped)
                    else getString(R.string.faction_auto_relation_skipped, result.autoRelationsSkipped)
                )
            }
            if (result.alreadyMember > 0) {
                parts.add(getString(R.string.faction_members_already, result.alreadyMember))
            }
            if (parts.isNotEmpty()) {
                Toast.makeText(ctx, parts.joinToString("\n"), Toast.LENGTH_LONG).show()
            }
        }
    }

    fun showDeparture(faction: Faction, item: FactionMemberItem) {
        val ctx = fragment.requireContext()
        val container = formContainer()
        val editYear = yearInput(R.string.faction_leave_year)
        container.addView(editYear)
        val editRelType = EditText(ctx).apply {
            hint = getString(R.string.faction_departed_relation)
            setText("전 ${faction.autoRelationType}")
        }
        container.addView(editRelType)
        container.addView(TextView(ctx).apply {
            text = getString(R.string.faction_auto_relation_intensity)
            setPadding(0, (12 * density).toInt(), 0, 0)
        })
        val sliderIntensity = Slider(ctx).apply {
            valueFrom = 1f
            valueTo = 10f
            stepSize = 1f
            value = 1f
        }
        container.addView(sliderIntensity)

        // B-28: 연도 검증 둘 다 토스트 후 닫힘이라, 연도를 잘못 적으면 고쳐 쓴 관계 유형·강도까지
        // 함께 사라졌다. 실패 시 창을 유지하고 연도 칸에 오류를 건다.
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(getString(R.string.faction_member_depart))
            .setView(container)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()

        dialog.setValidatedPositiveButton {
            val year = editYear.text.toString().trim().toIntOrNull()
            if (year == null) {
                editYear.showInlineError(getString(R.string.faction_leave_year_required))
                return@setValidatedPositiveButton false
            }
            val joinYear = item.membership.joinYear
            if (joinYear != null && year < joinYear) {
                editYear.showInlineError(
                    getString(R.string.faction_leave_year_before_join, year, joinYear)
                )
                return@setValidatedPositiveButton false
            }
            val relType = editRelType.text.toString().trim().ifEmpty { "전 ${faction.autoRelationType}" }
            viewModel.departMember(faction.id, item.membership.characterId, year, relType, sliderIntensity.value.toInt())
            true
        }
        dialog.show()
    }
}
