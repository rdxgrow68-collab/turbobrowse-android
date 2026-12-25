package com.turbobrowse.app.downloader

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

object TurboDownloadManager {

    private const val PREF_FILE = "turbobrowse_downloads.json"
    private const val BUFFER_SIZE = 128 * 1024 // 128 KB per thread for maximum 5G/4G throughput
    private const val MIN_CHUNK_SIZE = 512 * 1024L // 512 KB minimum per chunk

    var defaultThreads: Int = 16

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(32, 5, TimeUnit.MINUTES))
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val _tasks = MutableStateFlow<List<DownloadTask>>(emptyList())
    val tasks: StateFlow<List<DownloadTask>> = _tasks.asStateFlow()

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private var appContext: Context? = null
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        appContext = context.applicationContext
        initialized = true
        loadTasks()
    }

    fun startDownload(
        context: Context,
        url: String,
        suggestedFileName: String? = null,
        referer: String? = null,
        userAgent: String? = null,
        threads: Int = defaultThreads
    ): DownloadTask {
        init(context)
        val cleanName = sanitizeFileName(suggestedFileName ?: guessFileNameFromUrl(url))
        val task = DownloadTask(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = cleanName,
            referer = referer,
            userAgent = userAgent,
            threads = threads.coerceIn(1, 32),
            status = DownloadStatus.QUEUED
        )
        updateTaskList { listOf(task) + it }
        launchTask(task.id)
        ensureServiceRunning(context)
        return task
    }

    fun pauseDownload(id: String) {
        activeJobs.remove(id)?.cancel()
        updateTask(id) {
            if (it.status == DownloadStatus.DOWNLOADING || it.status == DownloadStatus.PROBING || it.status == DownloadStatus.QUEUED) {
                it.copy(status = DownloadStatus.PAUSED, speedBytesPerSec = 0L)
            } else it
        }
        saveTasks()
    }

    fun resumeDownload(context: Context, id: String) {
        init(context)
        val task = _tasks.value.firstOrNull { it.id == id } ?: return
        if (task.status == DownloadStatus.COMPLETED || task.status == DownloadStatus.DOWNLOADING) return
        updateTask(id) { it.copy(status = DownloadStatus.QUEUED, errorMessage = null) }
        launchTask(id)
        ensureServiceRunning(context)
    }

    fun deleteDownload(context: Context, id: String) {
        init(context)
        activeJobs.remove(id)?.cancel()
        partialFile(context, id).delete()
        updateTaskList { list -> list.filterNot { it.id == id } }
        saveTasks()
    }

    private fun launchTask(id: String) {
        activeJobs[id]?.cancel()
        val job = scope.launch {
            try {
                executeDownload(id)
            } catch (_: CancellationException) {
                // Paused or cancelled cleanly
            } catch (e: Exception) {
                updateTask(id) {
                    it.copy(
                        status = DownloadStatus.FAILED,
                        speedBytesPerSec = 0L,
                        errorMessage = e.message ?: "Download failed"
                    )
                }
                saveTasks()
            } finally {
                activeJobs.remove(id)
            }
        }
        activeJobs[id] = job
    }

    private suspend fun executeDownload(id: String) {
        val ctx = appContext ?: return
        var task = _tasks.value.firstOrNull { it.id == id } ?: return

        // Step 1: Probe server if size/ranges unknown
        if (task.totalBytes <= 0L || task.chunks.isEmpty()) {
            updateTask(id) { it.copy(status = DownloadStatus.PROBING) }
            val probe = probeUrl(task)
            val resolvedName = if (probe.fileName != null) sanitizeFileName(probe.fileName) else task.fileName
            val canMultiThread = probe.supportsRanges && probe.totalBytes > MIN_CHUNK_SIZE * 2
            val effectiveThreads = if (canMultiThread) {
                val maxBySize = (probe.totalBytes / MIN_CHUNK_SIZE).toInt().coerceAtLeast(1)
                task.threads.coerceAtMost(maxBySize)
            } else 1

            val chunks = if (canMultiThread && effectiveThreads > 1) {
                val chunkSize = probe.totalBytes / effectiveThreads
                (0 until effectiveThreads).map { i ->
                    val start = i * chunkSize
                    val end = if (i == effectiveThreads - 1) probe.totalBytes - 1 else ((i + 1) * chunkSize) - 1
                    ChunkProgress(i, start, end, 0L)
                }
            } else {
                emptyList()
            }

            task = task.copy(
                fileName = resolvedName,
                totalBytes = probe.totalBytes,
                supportsRanges = canMultiThread,
                threads = effectiveThreads,
                chunks = chunks
            )
            updateTask(id) { task }
            saveTasks()
        }

        val partFile = partialFile(ctx, id)
        partFile.parentFile?.mkdirs()

        updateTask(id) { it.copy(status = DownloadStatus.DOWNLOADING, errorMessage = null) }

        if (task.supportsRanges && task.chunks.isNotEmpty() && task.totalBytes > 0L) {
            downloadMultiThreaded(ctx, task, partFile)
        } else {
            downloadSingleStream(ctx, task, partFile)
        }
    }

    private suspend fun downloadMultiThreaded(ctx: Context, task: DownloadTask, partFile: File) = coroutineScope {
        RandomAccessFile(partFile, "rw").use { raf ->
            if (raf.length() != task.totalBytes) {
                raf.setLength(task.totalBytes)
            }
        }

        val initialDownloaded = task.chunks.sumOf { it.downloadedBytes }
        val totalDownloaded = AtomicLong(initialDownloaded)
        val chunksSnapshot = task.chunks.map { it.copy() }

        // Speed monitor coroutine
        val monitorJob = launch {
            var lastBytes = totalDownloaded.get()
            var lastTime = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis()
                val current = totalDownloaded.get()
                val elapsedMs = (now - lastTime).coerceAtLeast(1L)
                val speed = ((current - lastBytes) * 1000L) / elapsedMs
                lastBytes = current
                lastTime = now

                updateTask(task.id) {
                    it.copy(
                        downloadedBytes = current,
                        speedBytesPerSec = speed,
                        chunks = chunksSnapshot.map { c -> c.copy() }
                    )
                }
                saveTasks()
            }
        }

        try {
            val workers = chunksSnapshot.map { chunk ->
                async(Dispatchers.IO) {
                    val resumeStart = chunk.startByte + chunk.downloadedBytes
                    if (resumeStart > chunk.endByte) return@async

                    val reqBuilder = Request.Builder()
                        .url(task.url)
                        .header("Range", "bytes=$resumeStart-${chunk.endByte}")
                    applyHeaders(reqBuilder, task)

                    client.newCall(reqBuilder.build()).execute().use { response ->
                        if (!response.isSuccessful && response.code != 206) {
                            throw IllegalStateException("HTTP ${response.code} on chunk ${chunk.index}")
                        }
                        val body = response.body ?: throw IllegalStateException("Empty body")
                        val stream = body.byteStream()
                        RandomAccessFile(partFile, "rw").use { raf ->
                            raf.seek(resumeStart)
                            val buffer = ByteArray(BUFFER_SIZE)
                            while (isActive) {
                                val read = stream.read(buffer)
                                if (read == -1) break
                                raf.write(buffer, 0, read)
                                chunk.downloadedBytes += read
                                totalDownloaded.addAndGet(read.toLong())
                            }
                        }
                    }
                }
            }
            workers.awaitAll()
        } finally {
            monitorJob.cancel()
        }

        val finalPath = exportToPublicDownloads(ctx, partFile, task.fileName)
        partFile.delete()
        updateTask(task.id) {
            it.copy(
                downloadedBytes = task.totalBytes,
                speedBytesPerSec = 0L,
                status = DownloadStatus.COMPLETED,
                savedPath = finalPath,
                chunks = chunksSnapshot.map { c -> c.copy() }
            )
        }
        saveTasks()
    }

    private suspend fun downloadSingleStream(ctx: Context, task: DownloadTask, partFile: File) = coroutineScope {
        val reqBuilder = Request.Builder().url(task.url)
        applyHeaders(reqBuilder, task)

        val totalDownloaded = AtomicLong(0L)
        val monitorJob = launch {
            var lastBytes = 0L
            var lastTime = System.currentTimeMillis()
            while (isActive) {
                delay(500)
                val now = System.currentTimeMillis()
                val current = totalDownloaded.get()
                val elapsedMs = (now - lastTime).coerceAtLeast(1L)
                val speed = ((current - lastBytes) * 1000L) / elapsedMs
                lastBytes = current
                lastTime = now
                updateTask(task.id) {
                    it.copy(downloadedBytes = current, speedBytesPerSec = speed)
                }
            }
        }

        try {
            client.newCall(reqBuilder.build()).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IllegalStateException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IllegalStateException("Empty body")
                val knownLength = body.contentLength()
                if (knownLength > 0 && task.totalBytes <= 0) {
                    updateTask(task.id) { it.copy(totalBytes = knownLength) }
                }
                val stream = body.byteStream()
                FileOutputStream(partFile, false).use { out ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (isActive) {
                        val read = stream.read(buffer)
                        if (read == -1) break
                        out.write(buffer, 0, read)
                        totalDownloaded.addAndGet(read.toLong())
                    }
                }
            }
        } finally {
            monitorJob.cancel()
        }

        val finalSize = totalDownloaded.get()
        val finalPath = exportToPublicDownloads(ctx, partFile, task.fileName)
        partFile.delete()
        updateTask(task.id) {
            it.copy(
                totalBytes = if (it.totalBytes > 0) it.totalBytes else finalSize,
                downloadedBytes = finalSize,
                speedBytesPerSec = 0L,
                status = DownloadStatus.COMPLETED,
                savedPath = finalPath
            )
        }
        saveTasks()
    }

    private data class ProbeResult(
        val totalBytes: Long,
        val supportsRanges: Boolean,
        val fileName: String?
    )

    private fun probeUrl(task: DownloadTask): ProbeResult {
        // Try HEAD first
        val headReq = Request.Builder().url(task.url).head()
        applyHeaders(headReq, task)
        runCatching {
            client.newCall(headReq.build()).execute().use { resp ->
                if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    val acceptRanges = resp.header("Accept-Ranges")?.contains("bytes", ignoreCase = true) == true
                    val dispName = parseContentDisposition(resp.header("Content-Disposition"))
                    if (len > 0) {
                        return ProbeResult(len, acceptRanges, dispName)
                    }
                }
            }
        }

        // Fallback: GET with Range: bytes=0-0
        val rangeReq = Request.Builder().url(task.url).header("Range", "bytes=0-0")
        applyHeaders(rangeReq, task)
        runCatching {
            client.newCall(rangeReq.build()).execute().use { resp ->
                val dispName = parseContentDisposition(resp.header("Content-Disposition"))
                if (resp.code == 206) {
                    val contentRange = resp.header("Content-Range") // e.g., bytes 0-0/123456
                    val total = contentRange?.substringAfter('/')?.toLongOrNull() ?: -1L
                    return ProbeResult(total, total > 0, dispName)
                } else if (resp.isSuccessful) {
                    val len = resp.header("Content-Length")?.toLongOrNull() ?: -1L
                    return ProbeResult(len, false, dispName)
                }
            }
        }

        return ProbeResult(-1L, false, null)
    }

    private fun applyHeaders(builder: Request.Builder, task: DownloadTask) {
        builder.header(
            "User-Agent",
            task.userAgent ?: "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
        )
        if (!task.referer.isNullOrBlank()) {
            builder.header("Referer", task.referer)
        }
    }

    private fun exportToPublicDownloads(ctx: Context, source: File, fileName: String): String {
        val ext = fileName.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/TurboBrowse")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = ctx.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create MediaStore entry")

            resolver.openOutputStream(uri)?.use { out ->
                FileInputStream(source).use { input ->
                    input.copyTo(out, BUFFER_SIZE)
                }
            }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            "Downloads/TurboBrowse/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "TurboBrowse"
            )
            dir.mkdirs()
            val dest = uniqueFile(dir, fileName)
            FileInputStream(source).use { input ->
                FileOutputStream(dest).use { out ->
                    input.copyTo(out, BUFFER_SIZE)
                }
            }
            dest.absolutePath
        }
    }

    private fun uniqueFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        if (!candidate.exists()) return candidate
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var counter = 1
        while (candidate.exists()) {
            val next = if (ext.isNotEmpty()) "${base}_$counter.$ext" else "${base}_$counter"
            candidate = File(dir, next)
            counter++
        }
        return candidate
    }

    private fun partialFile(ctx: Context, id: String): File {
        return File(File(ctx.filesDir, "partial"), "$id.part")
    }

    private fun ensureServiceRunning(ctx: Context) {
        val intent = Intent(ctx, DownloadService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(intent)
        } else {
            ctx.startService(intent)
        }
    }

    private fun updateTask(id: String, transform: (DownloadTask) -> DownloadTask) {
        updateTaskList { list ->
            list.map { if (it.id == id) transform(it) else it }
        }
    }

    private fun updateTaskList(transform: (List<DownloadTask>) -> List<DownloadTask>) {
        synchronized(this) {
            _tasks.value = transform(_tasks.value)
        }
    }

    private fun saveTasks() {
        val ctx = appContext ?: return
        runCatching {
            val arr = JSONArray()
            _tasks.value.forEach { arr.put(it.toJson()) }
            File(ctx.filesDir, PREF_FILE).writeText(arr.toString())
        }
    }

    private fun loadTasks() {
        val ctx = appContext ?: return
        runCatching {
            val file = File(ctx.filesDir, PREF_FILE)
            if (!file.exists()) return
            val arr = JSONArray(file.readText())
            val list = ArrayList<DownloadTask>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(DownloadTask.fromJson(arr.getJSONObject(i)))
            }
            _tasks.value = list
        }
    }

    private fun parseContentDisposition(header: String?): String? {
        if (header.isNullOrBlank()) return null
        val match = Regex("filename\\*?=(?:UTF-8''|\"?)([^\";]+)\"?").find(header)
        return match?.groupValues?.getOrNull(1)?.let { Uri.decode(it) }
    }

    fun guessFileNameFromUrl(url: String): String {
        val path = Uri.parse(url).lastPathSegment ?: "download_${System.currentTimeMillis()}"
        return path.substringBefore('?').ifBlank { "download_${System.currentTimeMillis()}.bin" }
    }

    private fun sanitizeFileName(raw: String): String {
        val cleaned = raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
        return cleaned.ifBlank { "file_${System.currentTimeMillis()}" }
    }
}
