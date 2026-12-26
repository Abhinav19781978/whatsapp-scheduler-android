package com.local.whatsappscheduler

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.local.whatsappscheduler.databinding.ItemContactBinding

data class ContactItem(
    val name: String,
    val phone: String, // digits only (with country code when known)
    val isWhatsApp: Boolean
) {
    fun initials(): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "#"
            parts.size == 1 -> parts[0].take(1).uppercase()
            else -> (parts[0].take(1) + parts[1].take(1)).uppercase()
        }
    }
}

class ContactAdapter(
    private val onPick: (ContactItem) -> Unit
) : RecyclerView.Adapter<ContactAdapter.VH>() {

    private var items: List<ContactItem> = emptyList()

    fun submit(list: List<ContactItem>) {
        items = list
        notifyDataSetChanged()
    }

    inner class VH(val binding: ItemContactBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemContactBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val c = items[position]
        val b = holder.binding
        b.tvAvatar.text = c.initials()
        b.tvContactName.text = c.name
        b.tvContactPhone.text = "+${c.phone}"
        b.tvWaBadge.visibility = if (c.isWhatsApp) View.VISIBLE else View.GONE
        b.root.setOnClickListener { onPick(c) }
    }

    override fun getItemCount(): Int = items.size
}
