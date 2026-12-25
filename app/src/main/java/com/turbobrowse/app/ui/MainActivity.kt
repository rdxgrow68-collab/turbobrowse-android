package com.turbobrowse.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.EditText
import android.widget.PopupWindow
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.turbobrowse.app.R
import com.turbobrowse.app.browser.AdBlocker
import com.turbobrowse.app.databinding.ActivityMainBinding
import com.turbobrowse.app.databinding.BottomSheetDownloadsBinding
import com.turbobrowse.app.databinding.PopupChromeMenuBinding
import com.turbobrowse.app.downloader.DownloadStatus
import com.turbobrowse.app.downloader.DownloadTask
import com.turbobrowse.app.downloader.TurboDownloadManager
import com.turbobrowse.app.updater.AppUpdater
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var stealthAdBlockEnabled = true
    private var desktopSiteEnabled = false
    private var mobileUserAgent: String = ""
    private var lastSniffedMediaUrl: String? = null

    private val tabs = mutableListOf(HOME_URL)
    private var activeTabIndex = 0

    private var downloadsAdapter: DownloadsAdapter? = null
    private var downloadsSheetBinding: BottomSheetDownloadsBinding? = null
    private var activeDownloadFilter = "ALL"

    companion object {
        private const val HOME_URL = "https://www.google.com"
        private val MEDIA_EXTENSIONS = listOf(
            ".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v",
            ".mp3", ".m4a", ".zip", ".rar", ".apk", ".pdf"
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        TurboDownloadManager.init(this)
        requestPermissionsIfNeeded()
        setupWebView()
        setupControls()
        observeDownloads()
        AppUpdater.checkForUpdate(this, manual = false)

        val incomingUrl = intent?.dataString
        if (!incomingUrl.isNullOrBlank()) {
            tabs[0] = incomingUrl
        }
        loadUrlOrSearch(tabs[0])

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    finish()
                }
            }
        })
    }

    private fun requestPermissionsIfNeeded() {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        if (perms.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, perms.toTypedArray(), 101)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val wv = binding.webView
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        wv.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
            userAgentString = userAgentString.replace("; wv)", ")")
            mobileUserAgent = userAgentString
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(wv, true)
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress in 1..99) {
                    binding.pageProgress.visibility = View.VISIBLE
                    binding.pageProgress.progress = newProgress
                } else {
                    binding.pageProgress.visibility = View.GONE
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                val currentHost = wv.url?.let { Uri.parse(it).host?.lowercase() }
                val tempWebView = WebView(this@MainActivity).apply {
                    settings.javaScriptEnabled = true
                }
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val targetUrl = req?.url?.toString()
                        if (!targetUrl.isNullOrBlank() && (targetUrl.startsWith("http://") || targetUrl.startsWith("https://"))) {
                            if (stealthAdBlockEnabled && AdBlocker.isSpamPopupDomain(targetUrl, currentHost)) {
                                // Silently block spam ad popup without leaving the page
                                tempWebView.destroy()
                                return true
                            }
                            wv.loadUrl(targetUrl)
                        }
                        tempWebView.destroy()
                        return true
                    }
                }
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (stealthAdBlockEnabled) {
                    view?.evaluateJavascript(AdBlocker.STEALTH_JS, null)
                }
                if (!url.isNullOrBlank()) {
                    binding.tvSiteIcon.text = if (url.startsWith("https://")) "🔒" else "🌐"
                    if (!binding.etUrl.hasFocus()) {
                        binding.etUrl.setText(url)
                    }
                }
            }

            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (stealthAdBlockEnabled && AdBlocker.isAdRequest(url)) {
                    return AdBlocker.stealthResponse(url)
                }
                val lower = url.substringBefore('?').lowercase()
                if (MEDIA_EXTENSIONS.any { lower.endsWith(it) }) {
                    runOnUiThread {
                        lastSniffedMediaUrl = url
                        binding.btnSniffedDownload.visibility = View.VISIBLE
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (stealthAdBlockEnabled) {
                    view?.evaluateJavascript(AdBlocker.STEALTH_JS, null)
                }
                if (!url.isNullOrBlank()) {
                    binding.etUrl.setText(url)
                    if (activeTabIndex in tabs.indices) {
                        tabs[activeTabIndex] = url
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                    return true
                }
                lastSniffedMediaUrl = null
                binding.btnSniffedDownload.visibility = View.GONE
                return false
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    val failUrl = request.url?.toString() ?: ""
                    val desc = error?.description?.toString() ?: "Connection failed"
                    val html = """
                        <html><body style="background:#121212;color:#E8EAED;font-family:sans-serif;padding:28px;text-align:center;">
                        <h3 style="color:#F28B82;">Page could not load</h3>
                        <p style="color:#9AA0A6;font-size:13px;word-break:break-all;">$failUrl</p>
                        <p style="background:#202124;padding:12px;border-radius:10px;font-size:14px;">Error: $desc</p>
                        <button onclick="location.reload()" style="background:#8AB4F8;color:#121212;border:none;padding:12px 24px;border-radius:20px;font-weight:bold;font-size:14px;margin-top:10px;">Retry</button>
                        </body></html>
                    """.trimIndent()
                    view?.loadDataWithBaseURL(failUrl, html, "text/html", "UTF-8", failUrl)
                }
            }
        }

        wv.setDownloadListener { url, userAgent, contentDisposition, _, _ ->
            val name = URLUtil.guessFileName(url, contentDisposition, null)
            startTurboDownload(url, name, wv.url, userAgent)
        }

        wv.setOnLongClickListener {
            val hit = wv.hitTestResult
            val extra = hit.extra
            if (!extra.isNullOrBlank() && (extra.startsWith("http://") || extra.startsWith("https://"))) {
                AlertDialog.Builder(this)
                    .setTitle("TurboBrowse")
                    .setMessage("Download with ${TurboDownloadManager.defaultThreads}x Turbo Engine?\n\n$extra")
                    .setPositiveButton("⚡ Fast Download") { _, _ ->
                        startTurboDownload(extra, null, wv.url, wv.settings.userAgentString)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
                true
            } else {
                false
            }
        }
    }

    private fun setupControls() {
        binding.etUrl.setOnEditorActionListener { _, actionId, event ->
            val isAction = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                actionId == EditorInfo.IME_ACTION_NEXT ||
                actionId == EditorInfo.IME_ACTION_SEND ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isAction) {
                submitAddressBar()
                true
            } else false
        }

        binding.btnClearUrl.setOnClickListener {
            binding.etUrl.setText("")
            binding.etUrl.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etUrl, InputMethodManager.SHOW_IMPLICIT)
        }
        binding.btnGo.setOnClickListener { submitAddressBar() }
        binding.btnHome.setOnClickListener { loadUrlOrSearch(HOME_URL) }
        binding.btnTabs.setOnClickListener { showTabsDialog() }
        binding.btnMenu.setOnClickListener { showChromeMenu() }

        binding.btnSniffedDownload.setOnClickListener {
            val url = lastSniffedMediaUrl ?: return@setOnClickListener
            startTurboDownload(url, null, binding.webView.url, binding.webView.settings.userAgentString)
            binding.btnSniffedDownload.visibility = View.GONE
        }
    }

    private fun showChromeMenu() {
        val menuBinding = PopupChromeMenuBinding.inflate(layoutInflater)
        val popup = PopupWindow(
            menuBinding.root,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 16f
        }

        menuBinding.menuThreads.text = "⚡${TurboDownloadManager.defaultThreads}x"
        menuBinding.menuStealthAdBlock.text = if (stealthAdBlockEnabled) "🛡   Stealth Ad-Block: ON" else "🛡   Stealth Ad-Block: OFF"
        menuBinding.menuStealthAdBlock.setTextColor(
            ContextCompat.getColor(this, if (stealthAdBlockEnabled) R.color.accent_green else R.color.text_secondary)
        )
        menuBinding.menuDesktopSite.text = if (desktopSiteEnabled) "🖥   Desktop site: ON ✓" else "🖥   Desktop site: OFF"

        menuBinding.menuBack.setOnClickListener {
            popup.dismiss()
            if (binding.webView.canGoBack()) binding.webView.goBack()
        }
        menuBinding.menuForward.setOnClickListener {
            popup.dismiss()
            if (binding.webView.canGoForward()) binding.webView.goForward()
        }
        menuBinding.menuReload.setOnClickListener {
            popup.dismiss()
            binding.webView.reload()
        }
        menuBinding.menuQuickDownloads.setOnClickListener {
            popup.dismiss()
            showDownloadsSheet()
        }
        menuBinding.menuThreads.setOnClickListener {
            popup.dismiss()
            showThreadsDialog()
        }
        menuBinding.menuNewTab.setOnClickListener {
            popup.dismiss()
            openNewTab(HOME_URL)
        }
        menuBinding.menuPasteUrl.setOnClickListener {
            popup.dismiss()
            showAddDirectLinkDialog()
        }
        menuBinding.menuDownloads.setOnClickListener {
            popup.dismiss()
            showDownloadsSheet()
        }
        menuBinding.menuStealthAdBlock.setOnClickListener {
            stealthAdBlockEnabled = !stealthAdBlockEnabled
            popup.dismiss()
            Toast.makeText(
                this,
                if (stealthAdBlockEnabled) "Stealth Ad-Block ON (Undetectable)" else "Stealth Ad-Block OFF",
                Toast.LENGTH_SHORT
            ).show()
            binding.webView.reload()
        }
        menuBinding.menuDesktopSite.setOnClickListener {
            desktopSiteEnabled = !desktopSiteEnabled
            binding.webView.settings.userAgentString = if (desktopSiteEnabled) {
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            } else {
                mobileUserAgent
            }
            popup.dismiss()
            binding.webView.reload()
        }
        menuBinding.menuShare.setOnClickListener {
            popup.dismiss()
            val url = binding.webView.url ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            startActivity(Intent.createChooser(shareIntent, "Share link"))
        }
        menuBinding.menuClearData.setOnClickListener {
            popup.dismiss()
            binding.webView.clearCache(true)
            binding.webView.clearHistory()
            CookieManager.getInstance().removeAllCookies(null)
            Toast.makeText(this, "Browsing data cleared", Toast.LENGTH_SHORT).show()
        }
        menuBinding.menuCheckUpdate.setOnClickListener {
            popup.dismiss()
            AppUpdater.checkForUpdate(this, manual = true)
        }

        popup.showAsDropDown(binding.btnMenu, -20, 8)
    }

    private fun openNewTab(url: String) {
        tabs.add(url)
        activeTabIndex = tabs.lastIndex
        binding.btnTabs.text = tabs.size.toString()
        loadUrlOrSearch(url)
    }

    private fun showTabsDialog() {
        val labels = tabs.mapIndexed { index, url ->
            val clean = url.removePrefix("https://").removePrefix("http://").take(38)
            if (index == activeTabIndex) "● Tab ${index + 1}: $clean" else "Tab ${index + 1}: $clean"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Tabs (${tabs.size})")
            .setItems(labels) { _, which ->
                activeTabIndex = which
                loadUrlOrSearch(tabs[which])
            }
            .setPositiveButton("+ New Tab") { _, _ -> openNewTab(HOME_URL) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showThreadsDialog() {
        val options = arrayOf("4 Threads", "8 Threads", "16 Threads (Recommended)", "32 Threads (Max 5G)")
        val values = intArrayOf(4, 8, 16, 32)
        AlertDialog.Builder(this)
            .setTitle("Download Speed Threads")
            .setItems(options) { _, which ->
                TurboDownloadManager.defaultThreads = values[which]
                Toast.makeText(this, "Turbo Engine set to ${values[which]} threads", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun observeDownloads() {
        lifecycleScope.launch {
            TurboDownloadManager.tasks.collect { list ->
                refreshDownloadsSheet(list)
            }
        }
    }

    private fun filterTasks(list: List<DownloadTask>): List<DownloadTask> {
        return when (activeDownloadFilter) {
            "VIDEOS" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov") || n.endsWith(".avi") } }
            "AUDIO" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".wav") || n.endsWith(".aac") } }
            "FILES" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".apk") || n.endsWith(".zip") || n.endsWith(".pdf") || n.endsWith(".rar") } }
            else -> list
        }
    }

    private fun refreshDownloadsSheet(list: List<DownloadTask>) {
        val filtered = filterTasks(list)
        downloadsAdapter?.submitList(filtered)
        downloadsSheetBinding?.tvEmptyDownloads?.visibility =
            if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showDownloadsSheet() {
        val dialog = BottomSheetDialog(this)
        val sheetBinding = BottomSheetDownloadsBinding.inflate(layoutInflater)
        downloadsSheetBinding = sheetBinding

        val adapter = DownloadsAdapter(
            onPauseResume = { task ->
                if (task.status == DownloadStatus.DOWNLOADING || task.status == DownloadStatus.PROBING || task.status == DownloadStatus.QUEUED) {
                    TurboDownloadManager.pauseDownload(task.id)
                } else {
                    TurboDownloadManager.resumeDownload(this, task.id)
                }
            },
            onDelete = { task ->
                TurboDownloadManager.deleteDownload(this, task.id)
            }
        )
        downloadsAdapter = adapter
        sheetBinding.rvDownloads.layoutManager = LinearLayoutManager(this)
        sheetBinding.rvDownloads.adapter = adapter

        fun updateChipStyles() {
            val activeColor = ContextCompat.getColor(this, R.color.accent_cyan)
            val normalColor = ContextCompat.getColor(this, R.color.text_primary)
            sheetBinding.chipAll.setTextColor(if (activeDownloadFilter == "ALL") activeColor else normalColor)
            sheetBinding.chipVideos.setTextColor(if (activeDownloadFilter == "VIDEOS") activeColor else normalColor)
            sheetBinding.chipAudio.setTextColor(if (activeDownloadFilter == "AUDIO") activeColor else normalColor)
            sheetBinding.chipDocs.setTextColor(if (activeDownloadFilter == "FILES") activeColor else normalColor)
        }

        sheetBinding.chipAll.setOnClickListener { activeDownloadFilter = "ALL"; updateChipStyles(); refreshDownloadsSheet(TurboDownloadManager.tasks.value) }
        sheetBinding.chipVideos.setOnClickListener { activeDownloadFilter = "VIDEOS"; updateChipStyles(); refreshDownloadsSheet(TurboDownloadManager.tasks.value) }
        sheetBinding.chipAudio.setOnClickListener { activeDownloadFilter = "AUDIO"; updateChipStyles(); refreshDownloadsSheet(TurboDownloadManager.tasks.value) }
        sheetBinding.chipDocs.setOnClickListener { activeDownloadFilter = "FILES"; updateChipStyles(); refreshDownloadsSheet(TurboDownloadManager.tasks.value) }

        updateChipStyles()
        refreshDownloadsSheet(TurboDownloadManager.tasks.value)

        sheetBinding.btnAddDirect.setOnClickListener {
            dialog.dismiss()
            showAddDirectLinkDialog()
        }

        dialog.setOnDismissListener {
            downloadsSheetBinding = null
            downloadsAdapter = null
        }
        dialog.setContentView(sheetBinding.root)
        dialog.show()
    }

    private fun submitAddressBar() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etUrl.windowToken, 0)
        binding.etUrl.clearFocus()
        loadUrlOrSearch(binding.etUrl.text.toString())
    }

    private fun showAddDirectLinkDialog() {
        val input = EditText(this).apply {
            hint = getString(R.string.add_url_hint)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Paste URL")
            .setView(input)
            .setPositiveButton("⚡ Fast Download") { _, _ ->
                val url = input.text.toString().trim()
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    startTurboDownload(url, null, null, binding.webView.settings.userAgentString)
                    showDownloadsSheet()
                } else {
                    Toast.makeText(this, "Enter a valid http/https URL", Toast.LENGTH_SHORT).show()
                }
            }
            .setNeutralButton("🌐 Open in Browser") { _, _ ->
                val url = input.text.toString().trim()
                if (url.isNotEmpty()) {
                    loadUrlOrSearch(url)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startTurboDownload(url: String, fileName: String?, referer: String?, userAgent: String?) {
        TurboDownloadManager.startDownload(
            context = this,
            url = url,
            suggestedFileName = fileName,
            referer = referer,
            userAgent = userAgent,
            threads = TurboDownloadManager.defaultThreads
        )
        Toast.makeText(
            this,
            "⚡ Downloading with ${TurboDownloadManager.defaultThreads} threads…",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun loadUrlOrSearch(raw: String) {
        val trimmed = raw.replace("\n", "").replace("\r", "").trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        binding.webView.loadUrl(target)
    }
}
