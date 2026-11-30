package com.novelcharacter.app.ui.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.novelcharacter.app.R

data class RelationshipDisplayItem(
    val relationshipId: Long,
    val otherCharacterName: String,
    val otherCharacterId: Long,
    val relationshipType: String,
    val description: String,
    val intensity: Int = 5,
    val isBidirectional: Boolean = true,
    /**
     * 호칭 한 줄 — `외사촌 ⇄ 고종사촌`. **보고 있는 캐릭터 축으로 돌려 둔 글자**이고,
     * 돌리는 판정은 [com.novelcharacter.app.util.RelationshipLabels]가 든다(여기서 다시
     * 뒤집지 않는다 — 뒤집힘은 아무 신호도 내지 않는 부류의 사고다).
     *
     * null이면 양쪽 다 비어 있다는 뜻이고 줄 자체를 감춘다.
     */
    val labelSummary: String? = null
)

class RelationshipAdapter(
    private val onClick: (RelationshipDisplayItem) -> Unit,
    private val onLongClick: (RelationshipDisplayItem) -> Unit
) : ListAdapter<RelationshipDisplayItem, RelationshipAdapter.RelationshipViewHolder>(RelationshipDiffCallback()) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RelationshipViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_relationship, parent, false)
        return RelationshipViewHolder(view)
    }

    override fun onBindViewHolder(holder: RelationshipViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RelationshipViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val characterName: TextView = itemView.findViewById(R.id.relationCharacterName)
        private val relationType: TextView = itemView.findViewById(R.id.relationType)
        private val relationDescription: TextView = itemView.findViewById(R.id.relationDescription)
        private val relationLabels: TextView = itemView.findViewById(R.id.relationLabels)
        private val directionIcon: TextView = itemView.findViewById(R.id.relationDirectionIcon)
        private val intensityBar: View = itemView.findViewById(R.id.relationIntensityBar)

        fun bind(item: RelationshipDisplayItem) {
            characterName.text = item.otherCharacterName
            relationType.text = item.relationshipType
            directionIcon.text = if (item.isBidirectional) "↔" else "→"

            // 강도에 비례하여 바 너비 조정 (1~10 → 8dp~80dp)
            val barWidth = (8 + (item.intensity - 1) * 8)
            val density = itemView.context.resources.displayMetrics.density
            intensityBar.layoutParams = intensityBar.layoutParams.apply {
                width = (barWidth * density).toInt()
            }

            if (item.description.isNotBlank()) {
                relationDescription.visibility = View.VISIBLE
                relationDescription.text = item.description
            } else {
                relationDescription.visibility = View.GONE
            }

            // 호칭은 **열어 보지 않아도 보여야 한다**(원칙 04 — 일일이 확인해야 알 수 있는
            // 데이터를 두지 않는다). 둘 다 비면 줄을 감춘다.
            if (item.labelSummary != null) {
                relationLabels.visibility = View.VISIBLE
                relationLabels.text = item.labelSummary
            } else {
                relationLabels.visibility = View.GONE
            }
            itemView.setOnClickListener { onClick(item) }
            itemView.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }

    class RelationshipDiffCallback : DiffUtil.ItemCallback<RelationshipDisplayItem>() {
        override fun areItemsTheSame(oldItem: RelationshipDisplayItem, newItem: RelationshipDisplayItem) =
            oldItem.relationshipId == newItem.relationshipId
        override fun areContentsTheSame(oldItem: RelationshipDisplayItem, newItem: RelationshipDisplayItem) =
            oldItem == newItem
    }
}
