package com.turbobrowse.app.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.turbobrowse.app.databinding.ItemDownloadBinding
import com.turbobrowse.app.downloader.DownloadStatus
import com.turbobrowse.app.downloader.DownloadTask
import java.util.Locale

class DownloadsAdapter(
    private val onPauseResume: (DownloadTask) -> Unit,
    private val onDelete: (DownloadTask) -> Unit
) : RecyclerView.Adapter<DownloadsAdapter.VH>() {

    private var items: List<DownloadTask> = emptyList()

    fun submitList(newItems: List<DownloadTask>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val binding = ItemDownloadBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return VH(binding)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class VH(private val b: ItemDownloadBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(task: DownloadTask) {
            b.tvFileName.text = task.fileName
            b.tvThreadsBadge.text = if (task.supportsRanges) "⚡${task.threads}T" else "1T"

            if (task.totalBytes > 0) {
                b.pbDownload.isIndeterminate = false
                b.pbDownload.progress = task.progressPercent
            } else {
                b.pbDownload.isIndeterminate = task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.PROBING
                b.pbDownload.progress = if (task.status == DownloadStatus.COMPLETED) 100 else 0
            }

            val dlStr = formatSize(task.downloadedBytes)
            val totalStr = if (task.totalBytes > 0) formatSize(task.totalBytes) else "?"
            val speedStr = formatSpeed(task.speedBytesPerSec)

            b.tvStats.text = when (task.status) {
                DownloadStatus.COMPLETED -> "Done ($dlStr) • ${task.savedPath ?: "Downloads/TurboBrowse"}"
                DownloadStatus.FAILED -> "Failed: ${task.errorMessage ?: "Error"}"
                DownloadStatus.PAUSED -> "Paused • $dlStr / $totalStr (${task.progressPercent}%)"
                DownloadStatus.PROBING -> "Probing server for multi-thread…"
                DownloadStatus.QUEUED -> "Queued…"
                DownloadStatus.DOWNLOADING -> "$dlStr / $totalStr • $speedStr (${task.progressPercent}%)"
            }

            b.btnPauseResume.text = when (task.status) {
                DownloadStatus.DOWNLOADING, DownloadStatus.PROBING, DownloadStatus.QUEUED -> "Pause"
                DownloadStatus.PAUSED, DownloadStatus.FAILED -> "Resume"
                DownloadStatus.COMPLETED -> "Done"
            }
            b.btnPauseResume.isEnabled = task.status != DownloadStatus.COMPLETED
            b.btnPauseResume.setOnClickListener { onPauseResume(task) }
            b.btnDelete.setOnClickListener { onDelete(task) }
        }

        private fun formatSize(bytes: Long): String {
            val mb = bytes / (1024.0 * 1024.0)
            return if (mb >= 1024.0) {
                String.format(Locale.US, "%.2f GB", mb / 1024.0)
            } else if (mb >= 1.0) {
                String.format(Locale.US, "%.1f MB", mb)
            } else {
                String.format(Locale.US, "%.0f KB", bytes / 1024.0)
            }
        }

        private fun formatSpeed(bytesPerSec: Long): String {
            val mb = bytesPerSec / (1024.0 * 1024.0)
            return if (mb >= 1.0) {
                String.format(Locale.US, "%.2f MB/s", mb)
            } else {
                String.format(Locale.US, "%.0f KB/s", bytesPerSec / 1024.0)
            }
        }
    }
}
