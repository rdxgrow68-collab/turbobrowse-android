package com.turbobrowse.app.downloader

import org.json.JSONArray
import org.json.JSONObject

enum class DownloadStatus {
    QUEUED,
    PROBING,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED
}

data class ChunkProgress(
    val index: Int,
    val startByte: Long,
    val endByte: Long,
    var downloadedBytes: Long = 0L
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("index", index)
        put("startByte", startByte)
        put("endByte", endByte)
        put("downloadedBytes", downloadedBytes)
    }

    companion object {
        fun fromJson(obj: JSONObject): ChunkProgress = ChunkProgress(
            index = obj.getInt("index"),
            startByte = obj.getLong("startByte"),
            endByte = obj.getLong("endByte"),
            downloadedBytes = obj.optLong("downloadedBytes", 0L)
        )
    }
}

data class DownloadTask(
    val id: String,
    val url: String,
    val fileName: String,
    val referer: String? = null,
    val userAgent: String? = null,
    val totalBytes: Long = -1L,
    val downloadedBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val threads: Int = 16,
    val supportsRanges: Boolean = false,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val errorMessage: String? = null,
    val savedPath: String? = null,
    val chunks: List<ChunkProgress> = emptyList(),
    val createdAt: Long = System.currentTimeMillis()
) {
    val progressPercent: Int
        get() = if (totalBytes > 0) ((downloadedBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("url", url)
        put("fileName", fileName)
        put("referer", referer ?: "")
        put("userAgent", userAgent ?: "")
        put("totalBytes", totalBytes)
        put("downloadedBytes", downloadedBytes)
        put("threads", threads)
        put("supportsRanges", supportsRanges)
        put("status", status.name)
        put("errorMessage", errorMessage ?: "")
        put("savedPath", savedPath ?: "")
        put("createdAt", createdAt)
        val arr = JSONArray()
        chunks.forEach { arr.put(it.toJson()) }
        put("chunks", arr)
    }

    companion object {
        fun fromJson(obj: JSONObject): DownloadTask {
            val chunksArr = obj.optJSONArray("chunks") ?: JSONArray()
            val chunkList = ArrayList<ChunkProgress>(chunksArr.length())
            for (i in 0 until chunksArr.length()) {
                chunkList.add(ChunkProgress.fromJson(chunksArr.getJSONObject(i)))
            }
            val rawStatus = runCatching {
                DownloadStatus.valueOf(obj.optString("status", DownloadStatus.PAUSED.name))
            }.getOrDefault(DownloadStatus.PAUSED)
            // If app was killed mid-download, restore as PAUSED so user can resume cleanly
            val restoredStatus = if (rawStatus == DownloadStatus.DOWNLOADING || rawStatus == DownloadStatus.PROBING || rawStatus == DownloadStatus.QUEUED) {
                DownloadStatus.PAUSED
            } else rawStatus

            return DownloadTask(
                id = obj.getString("id"),
                url = obj.getString("url"),
                fileName = obj.getString("fileName"),
                referer = obj.optString("referer").takeIf { it.isNotEmpty() },
                userAgent = obj.optString("userAgent").takeIf { it.isNotEmpty() },
                totalBytes = obj.optLong("totalBytes", -1L),
                downloadedBytes = obj.optLong("downloadedBytes", 0L),
                threads = obj.optInt("threads", 16),
                supportsRanges = obj.optBoolean("supportsRanges", false),
                status = restoredStatus,
                errorMessage = obj.optString("errorMessage").takeIf { it.isNotEmpty() },
                savedPath = obj.optString("savedPath").takeIf { it.isNotEmpty() },
                chunks = chunkList,
                createdAt = obj.optLong("createdAt", System.currentTimeMillis())
            )
        }
    }
}
