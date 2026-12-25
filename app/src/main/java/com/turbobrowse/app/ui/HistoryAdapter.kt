package com.turbobrowse.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.turbobrowse.app.databinding.ItemHistoryBinding

class HistoryAdapter(
    private val onClickItem: (String) -> Unit,
    private val onRemoveItem: (Int) -> Unit
) : RecyclerView.Adapter<HistoryAdapter.VH>() {

    private var items: List<Pair<String, String>> = emptyList()

    fun submitList(newItems: List<Pair<String, String>>) {
        items = newItems.toList()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position], position)
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemHistoryBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(entry: Pair<String, String>, position: Int) {
            b.tvHistTitle.text = entry.first
            b.tvHistUrl.text = entry.second
            b.root.setOnClickListener { onClickItem(entry.second) }
            b.btnHistRemove.setOnClickListener { onRemoveItem(position) }
        }
    }
}
