package com.local.whatsappscheduler

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.local.whatsappscheduler.databinding.ItemScheduleBinding

class ScheduleAdapter(
    private val onToggle: (ScheduleItem, Boolean) -> Unit,
    private val onTest: (ScheduleItem) -> Unit,
    private val onEdit: (ScheduleItem) -> Unit,
    private val onDelete: (ScheduleItem) -> Unit
) : RecyclerView.Adapter<ScheduleAdapter.VH>() {

    private var items: List<ScheduleItem> = emptyList()

    fun submit(list: List<ScheduleItem>) {
        items = list
        notifyDataSetChanged()
    }

    inner class VH(val binding: ItemScheduleBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemScheduleBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val b = holder.binding
        b.tvLabel.text = item.label
        b.tvPhone.text = "+${item.phone}"
        b.tvMessage.text = item.message
        b.tvMeta.text = "${item.formattedTime()} · ${item.formattedDays()}"

        b.swEnabled.setOnCheckedChangeListener(null)
        b.swEnabled.isChecked = item.enabled
        b.root.alpha = if (item.enabled) 1f else 0.58f
        b.swEnabled.setOnCheckedChangeListener { _, checked -> onToggle(item, checked) }

        b.btnTest.setOnClickListener { onTest(item) }
        b.btnEdit.setOnClickListener { onEdit(item) }
        b.btnDelete.setOnClickListener { onDelete(item) }
    }

    override fun getItemCount(): Int = items.size
}
