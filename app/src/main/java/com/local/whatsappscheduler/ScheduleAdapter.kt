package com.local.whatsappscheduler

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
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
        val ctx = b.root.context

        b.tvTimeBig.text = item.formattedTime()
        b.tvLabel.text = item.label
        b.tvPhone.text = item.displayRecipient()
        b.tvMessage.text = item.message
        b.tvNextRun.text = item.formattedNextRun()

        when {
            item.completed -> {
                b.tvModeBadge.text = "SENT"
                b.tvModeBadge.setBackgroundResource(R.drawable.bg_pill_muted)
                b.tvModeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_green_text))
                b.tvNextRun.setTextColor(ContextCompat.getColor(ctx, R.color.accent_green_text))
            }
            item.isOneTime() -> {
                val datePart = ScheduleItem.formatShortDate(item.onceDate)
                b.tvModeBadge.text = if (datePart.isNotEmpty()) "ONCE · $datePart" else "ONCE"
                b.tvModeBadge.setBackgroundResource(R.drawable.bg_pill_blue)
                b.tvModeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_blue_text))
                b.tvNextRun.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
            else -> {
                b.tvModeBadge.text = item.formattedDays().uppercase()
                b.tvModeBadge.setBackgroundResource(R.drawable.bg_pill_emerald)
                b.tvModeBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_green_text))
                b.tvNextRun.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
        }

        b.swEnabled.setOnCheckedChangeListener(null)
        b.swEnabled.isChecked = item.enabled && !item.completed
        b.root.alpha = when {
            item.completed -> 0.72f
            item.enabled -> 1f
            else -> 0.56f
        }
        b.swEnabled.setOnCheckedChangeListener { _, checked -> onToggle(item, checked) }

        b.root.setOnClickListener { onEdit(item) }
        b.btnTest.setOnClickListener { onTest(item) }
        b.btnDelete.setOnClickListener { onDelete(item) }
    }

    override fun getItemCount(): Int = items.size
}
