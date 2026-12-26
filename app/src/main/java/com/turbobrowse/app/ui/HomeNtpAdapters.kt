package com.turbobrowse.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.turbobrowse.app.databinding.ItemNewsCardBinding
import com.turbobrowse.app.databinding.ItemShortcutBinding

data class ShortcutItem(
    val name: String,
    val url: String,
    val isAddButton: Boolean = false
)

data class NewsArticle(
    val title: String,
    val source: String,
    val url: String
)

class ShortcutsAdapter(
    private val onClickShortcut: (ShortcutItem) -> Unit,
    private val onLongClickShortcut: (ShortcutItem) -> Unit
) : RecyclerView.Adapter<ShortcutsAdapter.VH>() {

    private var items: List<ShortcutItem> = emptyList()

    fun submitList(shortcuts: List<ShortcutItem>) {
        // Always append "Add new" button at the end (when empty, only "Add new" is shown!)
        items = shortcuts + ShortcutItem(name = "Add new", url = "", isAddButton = true)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemShortcutBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemShortcutBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: ShortcutItem) {
            if (item.isAddButton) {
                b.tvShortcutIcon.text = "＋"
                b.tvShortcutName.text = "Add new"
            } else {
                b.tvShortcutIcon.text = item.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "🌐"
                b.tvShortcutName.text = item.name
            }
            b.root.setOnClickListener { onClickShortcut(item) }
            b.root.setOnLongClickListener {
                if (!item.isAddButton) {
                    onLongClickShortcut(item)
                    true
                } else false
            }
        }
    }
}

class NewsFeedAdapter(
    private val onClickArticle: (NewsArticle) -> Unit
) : RecyclerView.Adapter<NewsFeedAdapter.VH>() {

    private var items: List<NewsArticle> = emptyList()

    fun submitList(articles: List<NewsArticle>) {
        items = articles
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemNewsCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemNewsCardBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(article: NewsArticle) {
            b.tvNewsTitle.text = article.title
            b.tvNewsSource.text = article.source
            b.root.setOnClickListener { onClickArticle(article) }
        }
    }
}
