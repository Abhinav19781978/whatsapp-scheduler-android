package com.local.whatsappscheduler

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.local.whatsappscheduler.databinding.ItemGroupBinding

data class GroupItem(
    val jid: String,
    val name: String,
    val members: Int
) {
    fun initials(): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "G"
            parts.size == 1 -> parts[0].take(1).uppercase()
            else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
        }
    }
}

class GroupAdapter(
    private val onPick: (GroupItem) -> Unit
) : RecyclerView.Adapter<GroupAdapter.VH>() {

    private var items: List<GroupItem> = emptyList()

    fun submit(list: List<GroupItem>) {
        items = list
        notifyDataSetChanged()
    }

    inner class VH(val binding: ItemGroupBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemGroupBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val g = items[position]
        val b = holder.binding
        b.tvGroupAvatar.text = g.initials()
        b.tvGroupName.text = g.name
        b.tvGroupMeta.text = if (g.members > 0) "${g.members} members" else "WhatsApp group"
        b.root.setOnClickListener { onPick(g) }
    }

    override fun getItemCount(): Int = items.size
}
