package com.turbobrowse.app.ui

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.ViewGroup
import android.webkit.WebView
import androidx.recyclerview.widget.RecyclerView
import com.turbobrowse.app.R
import com.turbobrowse.app.databinding.ItemTabCardBinding

data class BrowserTab(
    val id: String,
    val webView: WebView,
    var url: String,
    var title: String = "New tab",
    var thumbnail: Bitmap? = null,
    val isIncognito: Boolean = false
)

class TabsAdapter(
    private val onSelectTab: (BrowserTab) -> Unit,
    private val onCloseTab: (BrowserTab) -> Unit
) : RecyclerView.Adapter<TabsAdapter.VH>() {

    private var items: List<BrowserTab> = emptyList()
    private var activeTabId: String = ""

    fun submitList(newItems: List<BrowserTab>, activeId: String) {
        items = newItems
        activeTabId = activeId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemTabCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemTabCardBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(tab: BrowserTab) {
            b.tvTabTitle.text = tab.title.ifBlank { tab.url }
            b.tvTabFavicon.text = if (tab.isIncognito) "🕵" else if (tab.url.startsWith("https://")) "🌐" else "📄"

            val isActive = tab.id == activeTabId
            b.tabCardRoot.setBackgroundResource(
                if (isActive) R.drawable.bg_tab_card_active else R.drawable.bg_tab_card_inactive
            )

            if (tab.thumbnail != null) {
                b.ivTabPreview.setImageBitmap(tab.thumbnail)
            } else {
                b.ivTabPreview.setImageDrawable(null)
            }

            b.tabCardRoot.setOnClickListener { onSelectTab(tab) }
            b.btnCloseTab.setOnClickListener { onCloseTab(tab) }
        }
    }
}
