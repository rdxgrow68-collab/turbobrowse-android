package com.turbobrowse.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Message
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.EditText
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.turbobrowse.app.browser.AdBlocker
import com.turbobrowse.app.databinding.ActivityMainBinding
import com.turbobrowse.app.databinding.BottomSheetDownloadsBinding
import com.turbobrowse.app.downloader.DownloadStatus
import com.turbobrowse.app.downloader.TurboDownloadManager
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var adBlockEnabled = true
    private var lastSniffedMediaUrl: String? = null
    private var downloadsAdapter: DownloadsAdapter? = null
    private var downloadsSheetBinding: BottomSheetDownloadsBinding? = null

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

        val incomingUrl = intent?.dataString
        loadUrlOrSearch(incomingUrl ?: HOME_URL)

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
            userAgentString = userAgentString.replace("; wv)", ")")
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
                val tempWebView = WebView(this@MainActivity)
                tempWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                        val targetUrl = req?.url?.toString()
                        if (!targetUrl.isNullOrBlank() && (targetUrl.startsWith("http://") || targetUrl.startsWith("https://"))) {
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
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val url = request?.url?.toString() ?: return null
                if (adBlockEnabled && AdBlocker.isAdRequest(url)) {
                    return AdBlocker.emptyResponse()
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
                if (!url.isNullOrBlank()) {
                    binding.etUrl.setText(url)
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
                    Toast.makeText(
                        this@MainActivity,
                        "Load error: ${error?.description ?: "Check connection"}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // Intercept standard file downloads and route to 16-Thread Turbo Engine
        wv.setDownloadListener { url, userAgent, contentDisposition, _, _ ->
            val name = URLUtil.guessFileName(url, contentDisposition, null)
            startTurboDownload(url, name, wv.url, userAgent)
        }

        // Long-press on link or image/video to download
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

        binding.btnGo.setOnClickListener { submitAddressBar() }

        binding.btnReload.setOnClickListener { binding.webView.reload() }
        binding.btnBack.setOnClickListener { if (binding.webView.canGoBack()) binding.webView.goBack() }
        binding.btnForward.setOnClickListener { if (binding.webView.canGoForward()) binding.webView.goForward() }
        binding.btnHome.setOnClickListener { loadUrlOrSearch(HOME_URL) }

        binding.btnAdBlock.setOnClickListener {
            adBlockEnabled = !adBlockEnabled
            binding.btnAdBlock.text = if (adBlockEnabled) "🛡️ ON" else "🛡️ OFF"
            Toast.makeText(
                this,
                if (adBlockEnabled) "Ad-Blocker ON (Faster Page Loads)" else "Ad-Blocker OFF",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnThreads.setOnClickListener {
            val options = arrayOf("4 Threads", "8 Threads", "16 Threads (Recommended)", "32 Threads (Max 5G)")
            val values = intArrayOf(4, 8, 16, 32)
            AlertDialog.Builder(this)
                .setTitle("Download Speed Threads")
                .setItems(options) { _, which ->
                    TurboDownloadManager.defaultThreads = values[which]
                    binding.btnThreads.text = "⚡${values[which]}x"
                    Toast.makeText(this, "Set to ${values[which]} parallel threads", Toast.LENGTH_SHORT).show()
                }
                .show()
        }

        binding.btnSniffedDownload.setOnClickListener {
            val url = lastSniffedMediaUrl ?: return@setOnClickListener
            startTurboDownload(url, null, binding.webView.url, binding.webView.settings.userAgentString)
            binding.btnSniffedDownload.visibility = View.GONE
        }

        binding.btnDownloads.setOnClickListener { showDownloadsSheet() }
        binding.btnPasteLink.setOnClickListener { showAddDirectLinkDialog() }
    }

    private fun observeDownloads() {
        lifecycleScope.launch {
            TurboDownloadManager.tasks.collect { list ->
                val activeCount = list.count {
                    it.status == DownloadStatus.DOWNLOADING ||
                        it.status == DownloadStatus.PROBING ||
                        it.status == DownloadStatus.QUEUED
                }
                binding.btnDownloads.text = if (activeCount > 0) "⬇ ($activeCount)" else "⬇ Downloads"
                downloadsAdapter?.submitList(list)
                downloadsSheetBinding?.tvEmptyDownloads?.visibility =
                    if (list.isEmpty()) View.VISIBLE else View.GONE
            }
        }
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
        adapter.submitList(TurboDownloadManager.tasks.value)
        sheetBinding.tvEmptyDownloads.visibility =
            if (TurboDownloadManager.tasks.value.isEmpty()) View.VISIBLE else View.GONE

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
            hint = getString(com.turbobrowse.app.R.string.add_url_hint)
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
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        binding.webView.loadUrl(target)
    }
}
