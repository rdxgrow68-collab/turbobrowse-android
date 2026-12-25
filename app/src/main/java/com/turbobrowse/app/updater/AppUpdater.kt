package com.turbobrowse.app.updater

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/rdxgrow68-collab/turbobrowse-android/releases/latest"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    data class UpdateInfo(
        val versionCode: Long,
        val tagName: String,
        val apkUrl: String,
        val releaseNotes: String
    )

    fun checkForUpdate(activity: Activity, manual: Boolean = false) {
        val currentVersion = getCurrentVersionCode(activity)
        CoroutineScope(Dispatchers.IO).launch {
            val update = fetchLatestRelease()
            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                if (update == null) {
                    if (manual) {
                        Toast.makeText(activity, "Could not check updates", Toast.LENGTH_SHORT).show()
                    }
                    return@withContext
                }
                if (update.versionCode > currentVersion) {
                    showUpdateDialog(activity, update)
                } else if (manual) {
                    Toast.makeText(
                        activity,
                        "Already on latest version (${update.tagName})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun getCurrentVersionCode(activity: Activity): Long {
        return runCatching {
            val info = activity.packageManager.getPackageInfo(activity.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        }.getOrDefault(1L)
    }

    private fun fetchLatestRelease(): UpdateInfo? {
        return runCatching {
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TurboBrowse-Updater")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val json = JSONObject(body)
                val tag = json.optString("tag_name", "")
                val remoteCode = tag.substringAfterLast('.').toLongOrNull() ?: return null
                val notes = json.optString("body", "").take(300)
                val assets = json.optJSONArray("assets") ?: return null
                var apkUrl: String? = null
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    val name = asset.optString("name", "")
                    if (name.endsWith(".apk", ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
                if (apkUrl.isNullOrBlank()) return null
                UpdateInfo(remoteCode, tag, apkUrl, notes)
            }
        }.getOrNull()
    }

    private fun showUpdateDialog(activity: Activity, info: UpdateInfo) {
        val msg = buildString {
            append("New version ${info.tagName} is ready!\n")
            if (info.releaseNotes.isNotBlank()) {
                append("\n${info.releaseNotes}")
            }
        }
        AlertDialog.Builder(activity)
            .setTitle("⚡ Update Available")
            .setMessage(msg)
            .setPositiveButton("Install Now") { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !activity.packageManager.canRequestPackageInstalls()
                ) {
                    Toast.makeText(
                        activity,
                        "Please allow 'Install unknown apps' once for in-app updates",
                        Toast.LENGTH_LONG
                    ).show()
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(intent)
                } else {
                    downloadAndInstall(activity, info)
                }
            }
            .setNegativeButton("Later", null)
            .show()
    }

    private fun downloadAndInstall(activity: Activity, info: UpdateInfo) {
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val tvStatus = TextView(activity).apply {
            text = "Downloading ${info.tagName}… 0%"
            textSize = 14f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
        }
        container.addView(tvStatus)
        container.addView(progressBar)

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Updating TurboBrowse")
            .setView(container)
            .setCancelable(false)
            .create()
        dialog.show()

        CoroutineScope(Dispatchers.IO).launch {
            val resultFile = runCatching {
                val updateDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(updateDir, "TurboBrowse-update.apk")
                val req = Request.Builder().url(info.apkUrl).build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IllegalStateException("HTTP ${resp.code}")
                    val body = resp.body ?: throw IllegalStateException("Empty body")
                    val total = body.contentLength()
                    val input = body.byteStream()
                    FileOutputStream(apkFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastPct = -1
                        while (true) {
                            val r = input.read(buf)
                            if (r == -1) break
                            out.write(buf, 0, r)
                            downloaded += r
                            if (total > 0) {
                                val pct = ((downloaded * 100L) / total).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    withContext(Dispatchers.Main) {
                                        progressBar.progress = pct
                                        tvStatus.text = "Downloading ${info.tagName}… $pct%"
                                    }
                                }
                            }
                        }
                    }
                }
                apkFile
            }

            withContext(Dispatchers.Main) {
                dialog.dismiss()
                if (activity.isFinishing || activity.isDestroyed) return@withContext
                val file = resultFile.getOrNull()
                if (file == null || !file.exists()) {
                    Toast.makeText(activity, "Update download failed", Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                installApk(activity, file)
            }
        }
    }

    private fun installApk(activity: Activity, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            activity,
            "${activity.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }
}
