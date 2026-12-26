package com.local.whatsappscheduler

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.local.whatsappscheduler.databinding.ItemLogBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class LogAdapter(private var items: List<LogEntry>) : RecyclerView.Adapter<LogAdapter.VH>() {

    private val timeFmt = SimpleDateFormat("dd MMM, hh:mm a", Locale.US)

    fun submit(list: List<LogEntry>) {
        items = list
        notifyDataSetChanged()
    }

    inner class VH(val binding: ItemLogBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemLogBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val entry = items[position]
        val b = holder.binding
        val ctx = b.root.context

        b.tvLogLabel.text = entry.label.ifBlank { entry.phone }
        b.tvLogTime.text = timeFmt.format(Date(entry.timestamp))
        b.tvLogDetail.text = entry.detail

        when (entry.status) {
            "success" -> {
                b.tvLogStatus.text = "SENT"
                b.tvLogStatus.setBackgroundResource(R.drawable.bg_pill_emerald)
                b.tvLogStatus.setTextColor(ContextCompat.getColor(ctx, R.color.accent_green_text))
            }
            "error" -> {
                b.tvLogStatus.text = "FAILED"
                b.tvLogStatus.setBackgroundResource(R.drawable.bg_pill_amber)
                b.tvLogStatus.setTextColor(ContextCompat.getColor(ctx, R.color.danger_red))
            }
            else -> {
                b.tvLogStatus.text = "QUEUED"
                b.tvLogStatus.setBackgroundResource(R.drawable.bg_pill_blue)
                b.tvLogStatus.setTextColor(ContextCompat.getColor(ctx, R.color.accent_blue_text))
            }
        }
    }

    override fun getItemCount(): Int = items.size
}
