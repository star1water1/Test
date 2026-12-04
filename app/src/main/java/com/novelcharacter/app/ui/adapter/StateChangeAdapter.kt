package com.novelcharacter.app.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.novelcharacter.app.R
import com.novelcharacter.app.data.model.CharacterStateChange
import com.novelcharacter.app.databinding.ItemStateChangeBinding
import com.novelcharacter.app.ui.common.shownValue
import com.novelcharacter.app.util.StateChangeDisplay

class StateChangeAdapter(
    private val onClick: (CharacterStateChange) -> Unit,
    private val onLongClick: (CharacterStateChange) -> Unit,
    /** 필드 이름 — 호스트가 폼의 필드와 폼 밖에서 찾은 이름으로 짓는다(행과 창이 같은 이름을 쓴다). */
    private val labelOf: (android.content.Context, String) -> String = { ctx, key ->
        com.novelcharacter.app.ui.common.StateChangeFieldLabel.of(ctx, key)
    }
) : ListAdapter<CharacterStateChange, StateChangeAdapter.StateChangeViewHolder>(StateChangeDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StateChangeViewHolder {
        val binding = ItemStateChangeBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return StateChangeViewHolder(binding)
    }

    override fun onBindViewHolder(holder: StateChangeViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class StateChangeViewHolder(
        private val binding: ItemStateChangeBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(change: CharacterStateChange) {
            // Year label with optional month/day
            val yearText = buildString {
                append(change.year)
                if (change.month != null) {
                    append(".${change.month}")
                    if (change.day != null) {
                        append(".${change.day}")
                    }
                }
            }
            val context = binding.root.context
            // 연도 없는 생존 표식 행은 0년의 일이 아니라 기본 상태다(`StateChangeDisplay`).
            binding.textYear.text =
                if (StateChangeDisplay.isAliveBaseline(change)) context.getString(R.string.state_change_year_baseline)
                else yearText

            // 필드 이름 — 번역은 한 자리가 든다(`StateChangeFieldLabel`). 종전에는 이 자리와
            // 수정·삭제 창이 따로 적어, 같은 행이 목록에서는 '출생'이고 창에서는 `__birth`였다.
            binding.textFieldKey.text = labelOf(context, change.fieldKey)

            // 값 — 생존 표식의 원본 어휘(alive·dead·unknown)는 번역해 적는다.
            binding.textNewValue.text = StateChangeDisplay.shownValue(context, change)

            // Description
            if (change.description.isNotBlank()) {
                binding.textDescription.visibility = View.VISIBLE
                binding.textDescription.text = change.description
            } else {
                binding.textDescription.visibility = View.GONE
            }

            binding.root.setOnClickListener { onClick(change) }
            binding.root.setOnLongClickListener {
                onLongClick(change)
                true
            }
        }
    }

    class StateChangeDiffCallback : DiffUtil.ItemCallback<CharacterStateChange>() {
        override fun areItemsTheSame(oldItem: CharacterStateChange, newItem: CharacterStateChange) =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: CharacterStateChange, newItem: CharacterStateChange) =
            oldItem == newItem
    }
}
