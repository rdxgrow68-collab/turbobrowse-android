package com.turbobrowse.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.*
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.turbobrowse.app.R
import com.turbobrowse.app.browser.AdBlocker
import com.turbobrowse.app.databinding.ActivityMainBinding
import com.turbobrowse.app.databinding.PopupChromeMenuBinding
import com.turbobrowse.app.downloader.DownloadStatus
import com.turbobrowse.app.downloader.DownloadTask
import com.turbobrowse.app.downloader.TurboDownloadManager
import com.turbobrowse.app.updater.AppUpdater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.util.Locale
import java.util.UUID

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var stealthAdBlockEnabled = true
    private var desktopSiteEnabled = false
    private var lastSniffedMediaUrl: String? = null

    private val tabs = mutableListOf<BrowserTab>()
    private var activeTabIndex = 0
    private lateinit var tabsAdapter: TabsAdapter

    private val historyList = mutableListOf<Pair<String, String>>() // title, url
    private val bookmarksList = mutableListOf<Pair<String, String>>()

    private lateinit var downloadsAdapter: DownloadsAdapter
    private lateinit var historyAdapter: HistoryAdapter
    private lateinit var shortcutsAdapter: ShortcutsAdapter
    private lateinit var newsFeedAdapter: NewsFeedAdapter
    private val shortcuts = mutableListOf<ShortcutItem>()
    private var activeDownloadFilter = "ALL"

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null

    private lateinit var mobileUserAgent: String

    companion object {
        private const val HOME_URL = "about:turbobrowse"
        private const val CHROME_DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
        private val MEDIA_EXTENSIONS = listOf(
            ".mp4", ".mkv", ".webm", ".mov", ".avi", ".m4v",
            ".mp3", ".m4a", ".zip", ".rar", ".apk", ".pdf"
        )
    }

    private val currentWebView: WebView
        get() = tabs[activeTabIndex].webView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        TurboDownloadManager.init(this)
        mobileUserAgent = WebSettings.getDefaultUserAgent(this).replace("; wv)", ")")
        requestPermissionsIfNeeded()
        setupTabSwitcher()
        setupHomeNtp()
        setupHistoryScreen()
        setupDownloadsScreen()
        setupControls()
        observeDownloads()
        AppUpdater.checkForUpdate(this, manual = false)

        val incomingUrl = intent?.dataString
        createNewTab(incomingUrl ?: HOME_URL, isIncognito = false)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    customView != null -> hideCustomFullscreen()
                    binding.tabSwitcher.tabSwitcherOverlay.visibility == View.VISIBLE -> closeTabSwitcher()
                    binding.historyScreen.historyOverlay.visibility == View.VISIBLE ->
                        binding.historyScreen.historyOverlay.visibility = View.GONE
                    binding.downloadsScreen.downloadsOverlay.visibility == View.VISIBLE ->
                        binding.downloadsScreen.downloadsOverlay.visibility = View.GONE
                    tabs.isNotEmpty() && currentWebView.canGoBack() -> currentWebView.goBack()
                    else -> finish()
                }
            }
        })
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && tabs.isNotEmpty()) {
            val url = tabs[activeTabIndex].url
            if (url.contains("youtube.com/watch")) {
                runCatching {
                    val params = PictureInPictureParams.Builder()
                        .setAspectRatio(Rational(16, 9))
                        .build()
                    enterPictureInPictureMode(params)
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode)
        binding.topBar.visibility = if (isInPictureInPictureMode) View.GONE else View.VISIBLE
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
    private fun createConfiguredWebView(isIncognito: Boolean): WebView {
        val wv = WebView(this)
        wv.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        wv.settings.apply {
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(false)
            domStorageEnabled = !isIncognito
            databaseEnabled = !isIncognito
            allowFileAccess = true
            allowContentAccess = true
            loadsImagesAutomatically = true
            cacheMode = if (isIncognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
            builtInZoomControls = true
            displayZoomControls = false
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                safeBrowsingEnabled = false
            }
            userAgentString = if (desktopSiteEnabled) CHROME_DESKTOP_UA else mobileUserAgent
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(!isIncognito)
            setAcceptThirdPartyCookies(wv, !isIncognito)
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (tabs.getOrNull(activeTabIndex)?.webView != view) return
                if (newProgress in 1..99) {
                    binding.pageProgress.visibility = View.VISIBLE
                    binding.pageProgress.progress = newProgress
                } else {
                    binding.pageProgress.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                val tab = tabs.firstOrNull { it.webView == view } ?: return
                if (!title.isNullOrBlank()) {
                    tab.title = title
                }
            }

            override fun getDefaultVideoPoster(): Bitmap {
                return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (view == null) return
                if (customView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customView = view
                customViewCallback = callback
                binding.fullscreenContainer.removeAllViews()
                binding.fullscreenContainer.addView(view)
                binding.fullscreenContainer.visibility = View.VISIBLE
                binding.topBar.visibility = View.GONE
                binding.webViewContainer.visibility = View.GONE
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                @Suppress("DEPRECATION")
                window.decorView.systemUiVisibility = (
                    View.SYSTEM_UI_FLAG_FULLSCREEN
                        or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    )
            }

            override fun onJsPrompt(
                view: WebView?,
                url: String?,
                message: String?,
                defaultValue: String?,
                result: JsPromptResult?
            ): Boolean {
                val input = EditText(this@MainActivity).apply {
                    setText(defaultValue ?: "")
                    setSingleLine(true)
                }
                AlertDialog.Builder(this@MainActivity)
                    .setTitle(message ?: "Input")
                    .setView(input)
                    .setPositiveButton("OK") { _, _ -> result?.confirm(input.text.toString()) }
                    .setNegativeButton("Cancel") { _, _ -> result?.cancel() }
                    .setOnCancelListener { result?.cancel() }
                    .show()
                return true
            }

            override fun onHideCustomView() {
                hideCustomFullscreen()
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val tab = tabs.firstOrNull { it.webView == view }
                if (!url.isNullOrBlank()) {
                    val isVerify = url.contains("recaptcha") || url.contains("challenges.cloudflare.com") || url.contains("hcaptcha.com")
                    if (!isVerify) {
                        view?.evaluateJavascript(AdBlocker.CHROME_COMPAT_JS, null)
                        if (stealthAdBlockEnabled) {
                            view?.evaluateJavascript(AdBlocker.STEALTH_JS, null)
                        }
                    }
                    if (stealthAdBlockEnabled && (url.contains("youtube.com") || url.contains("youtu.be"))) {
                        view?.evaluateJavascript(AdBlocker.YOUTUBE_ADBLOCK_JS, null)
                    }
                    if (tab != null) {
                        tab.url = url
                        if (tabs.getOrNull(activeTabIndex) == tab) {
                            binding.tvSiteIcon.text = if (tab.isIncognito) "🕵" else if (url.startsWith("https://")) "🔒" else "🌐"
                            if (!binding.etUrl.hasFocus()) {
                                binding.etUrl.setText(url)
                            }
                        }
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
                        if (tabs.getOrNull(activeTabIndex)?.webView == view) {
                            lastSniffedMediaUrl = url
                            binding.btnSniffedDownload.visibility = View.VISIBLE
                        }
                    }
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                if (stealthAdBlockEnabled && !url.isNullOrBlank()) {
                    val isVerify = url.contains("recaptcha") || url.contains("challenges.cloudflare.com") || url.contains("hcaptcha.com")
                    if (!isVerify) {
                        view?.evaluateJavascript(AdBlocker.STEALTH_JS, null)
                    }
                    if (url.contains("youtube.com") || url.contains("youtu.be")) {
                        view?.evaluateJavascript(AdBlocker.YOUTUBE_ADBLOCK_JS, null)
                    }
                }
                val tab = tabs.firstOrNull { it.webView == view } ?: return
                if (!url.isNullOrBlank()) {
                    tab.url = url
                    if (!tab.isIncognito && !url.startsWith("data:")) {
                        historyList.add(0, Pair(tab.title.ifBlank { url }, url))
                        if (historyList.size > 100) historyList.removeLast()
                    }
                    if (tabs.getOrNull(activeTabIndex) == tab && !binding.etUrl.hasFocus()) {
                        binding.etUrl.setText(url)
                    }
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("intent://")) {
                    runCatching {
                        val intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                        val fallback = intent.getStringExtra("browser_fallback_url")
                        val dataUrl = intent.dataString
                        when {
                            !fallback.isNullOrBlank() -> view?.loadUrl(fallback)
                            !dataUrl.isNullOrBlank() && (dataUrl.startsWith("http://") || dataUrl.startsWith("https://")) ->
                                view?.loadUrl(dataUrl)
                            else -> startActivity(intent)
                        }
                    }
                    return true
                }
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

        return wv
    }

    private fun createNewTab(url: String, isIncognito: Boolean) {
        val wv = createConfiguredWebView(isIncognito)
        val tab = BrowserTab(
            id = UUID.randomUUID().toString(),
            webView = wv,
            url = url,
            title = if (isIncognito) "Incognito" else "New tab",
            isIncognito = isIncognito
        )
        tabs.add(tab)
        switchToTab(tabs.lastIndex)
        loadUrlOrSearch(url)
    }

    private fun switchToTab(index: Int) {
        if (index !in tabs.indices) return
        activeTabIndex = index
        binding.webViewContainer.removeAllViews()
        val tab = tabs[index]
        binding.webViewContainer.addView(tab.webView)
        binding.btnTabs.text = tabs.size.toString()
        binding.tvSiteIcon.text = if (tab.isIncognito) "🕵" else if (tab.url.startsWith("https://")) "🔒" else "🌐"
        val isHome = tab.url == HOME_URL
        binding.homeNtp.homeNtpView.visibility = if (isHome) View.VISIBLE else View.GONE
        binding.etUrl.setText(if (isHome) "" else tab.url)
        lastSniffedMediaUrl = null
        binding.btnSniffedDownload.visibility = View.GONE
    }

    private fun captureTabThumbnail(tab: BrowserTab) {
        runCatching {
            val w = tab.webView.width
            val h = tab.webView.height
            if (w > 0 && h > 0) {
                val bmp = Bitmap.createBitmap(w / 2, h / 2, Bitmap.Config.RGB_565)
                val canvas = Canvas(bmp)
                canvas.scale(0.5f, 0.5f)
                tab.webView.draw(canvas)
                tab.thumbnail = bmp
            }
        }
    }

    private fun setupTabSwitcher() {
        tabsAdapter = TabsAdapter(
            onSelectTab = { tab ->
                val idx = tabs.indexOfFirst { it.id == tab.id }
                if (idx != -1) {
                    switchToTab(idx)
                }
                closeTabSwitcher()
            },
            onCloseTab = { tab ->
                val idx = tabs.indexOfFirst { it.id == tab.id }
                if (idx != -1) {
                    tab.webView.destroy()
                    tabs.removeAt(idx)
                    if (tabs.isEmpty()) {
                        createNewTab(HOME_URL, isIncognito = false)
                        closeTabSwitcher()
                    } else {
                        val nextIdx = activeTabIndex.coerceAtMost(tabs.lastIndex)
                        switchToTab(nextIdx)
                        refreshTabGrid()
                    }
                }
            }
        )
        binding.tabSwitcher.rvTabGrid.layoutManager = GridLayoutManager(this, 2)
        binding.tabSwitcher.rvTabGrid.adapter = tabsAdapter

        binding.tabSwitcher.btnSwitcherNewTab.setOnClickListener {
            closeTabSwitcher()
            createNewTab(HOME_URL, isIncognito = false)
        }
        binding.tabSwitcher.btnSwitcherDone.setOnClickListener { closeTabSwitcher() }
        binding.tabSwitcher.btnSwitcherCloseAll.setOnClickListener {
            tabs.forEach { it.webView.destroy() }
            tabs.clear()
            createNewTab(HOME_URL, isIncognito = false)
            closeTabSwitcher()
        }
        binding.tabSwitcher.etSearchTabs.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshTabGrid(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun openTabSwitcher() {
        tabs.getOrNull(activeTabIndex)?.let { captureTabThumbnail(it) }
        binding.tabSwitcher.etSearchTabs.setText("")
        refreshTabGrid()
        binding.tabSwitcher.tabSwitcherOverlay.visibility = View.VISIBLE
    }

    private fun closeTabSwitcher() {
        binding.tabSwitcher.tabSwitcherOverlay.visibility = View.GONE
    }

    private fun refreshTabGrid(query: String = "") {
        val activeId = tabs.getOrNull(activeTabIndex)?.id ?: ""
        binding.tabSwitcher.btnSwitcherDone.text = tabs.size.toString()
        val filtered = if (query.isBlank()) tabs else tabs.filter {
            it.title.contains(query, ignoreCase = true) || it.url.contains(query, ignoreCase = true)
        }
        tabsAdapter.submitList(filtered, activeId)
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
        binding.btnTabs.setOnClickListener { openTabSwitcher() }
        binding.btnMenu.setOnClickListener { showChromeMenu() }

        binding.btnSniffedDownload.setOnClickListener {
            val url = lastSniffedMediaUrl ?: return@setOnClickListener
            startTurboDownload(url, null, currentWebView.url, currentWebView.settings.userAgentString)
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

        menuBinding.menuDesktopSite.text = if (desktopSiteEnabled) "🖥   Desktop site  ✓" else "🖥   Desktop site"

        menuBinding.menuBack.setOnClickListener {
            popup.dismiss()
            if (currentWebView.canGoBack()) currentWebView.goBack()
        }
        menuBinding.menuForward.setOnClickListener {
            popup.dismiss()
            if (currentWebView.canGoForward()) currentWebView.goForward()
        }
        menuBinding.menuBookmark.setOnClickListener {
            popup.dismiss()
            val tab = tabs[activeTabIndex]
            bookmarksList.add(0, Pair(tab.title.ifBlank { tab.url }, tab.url))
            Toast.makeText(this, "Bookmarked ★", Toast.LENGTH_SHORT).show()
        }
        menuBinding.menuQuickDownloads.setOnClickListener {
            popup.dismiss()
            showDownloadsSheet()
        }
        menuBinding.menuReload.setOnClickListener {
            popup.dismiss()
            currentWebView.reload()
        }
        menuBinding.menuNewTab.setOnClickListener {
            popup.dismiss()
            createNewTab(HOME_URL, isIncognito = false)
        }
        menuBinding.menuIncognitoTab.setOnClickListener {
            popup.dismiss()
            createNewTab(HOME_URL, isIncognito = true)
        }
        menuBinding.menuHistory.setOnClickListener {
            popup.dismiss()
            openHistoryScreen()
        }
        menuBinding.menuClearData.setOnClickListener {
            popup.dismiss()
            currentWebView.clearCache(true)
            currentWebView.clearHistory()
            historyList.clear()
            CookieManager.getInstance().removeAllCookies(null)
            Toast.makeText(this, "Browsing data deleted", Toast.LENGTH_SHORT).show()
        }
        menuBinding.menuSiteControls.setOnClickListener {
            popup.dismiss()
            showSiteControlsDialog()
        }
        menuBinding.menuDownloads.setOnClickListener {
            popup.dismiss()
            showDownloadsSheet()
        }
        menuBinding.menuBookmarks.setOnClickListener {
            popup.dismiss()
            showListDialog("Bookmarks", bookmarksList)
        }
        menuBinding.menuPasteUrl.setOnClickListener {
            popup.dismiss()
            showAddDirectLinkDialog()
        }
        menuBinding.menuAskGemini.setOnClickListener {
            popup.dismiss()
            loadUrlOrSearch("https://gemini.google.com")
        }
        menuBinding.menuShare.setOnClickListener {
            popup.dismiss()
            val url = currentWebView.url ?: return@setOnClickListener
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, url)
            }
            startActivity(Intent.createChooser(shareIntent, "Share…"))
        }
        menuBinding.menuFindInPage.setOnClickListener {
            popup.dismiss()
            showFindInPageDialog()
        }
        menuBinding.menuDesktopSite.setOnClickListener {
            desktopSiteEnabled = !desktopSiteEnabled
            currentWebView.settings.userAgentString = if (desktopSiteEnabled) CHROME_DESKTOP_UA else mobileUserAgent
            popup.dismiss()
            currentWebView.reload()
        }
        menuBinding.menuSettings.setOnClickListener {
            popup.dismiss()
            showSettingsDialog()
        }

        popup.showAsDropDown(binding.btnMenu, -20, 8)
    }

    private fun showSiteControlsDialog() {
        val status = if (stealthAdBlockEnabled) "ON (Stealth + YouTube AdBlock)" else "OFF"
        AlertDialog.Builder(this)
            .setTitle("Site controls")
            .setMessage("Stealth Ad-Blocker is currently $status.\n\nTip: If any link shortener asks to disable adblock, toggle it OFF here.")
            .setPositiveButton(if (stealthAdBlockEnabled) "Turn OFF" else "Turn ON") { _, _ ->
                stealthAdBlockEnabled = !stealthAdBlockEnabled
                currentWebView.reload()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSettingsDialog() {
        val options = arrayOf(
            "Download Speed: ${TurboDownloadManager.defaultThreads} Threads (Change)",
            "Stealth Ad-Block: ${if (stealthAdBlockEnabled) "ON" else "OFF"} (Toggle)",
            "Check for updates"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showThreadsDialog()
                    1 -> {
                        stealthAdBlockEnabled = !stealthAdBlockEnabled
                        currentWebView.reload()
                    }
                    2 -> AppUpdater.checkForUpdate(this, manual = true)
                }
            }
            .show()
    }

    private fun showListDialog(title: String, items: List<Pair<String, String>>) {
        if (items.isEmpty()) {
            Toast.makeText(this, "No $title yet", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = items.map { "${it.first}\n${it.second}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, which -> loadUrlOrSearch(items[which].second) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showFindInPageDialog() {
        val input = EditText(this).apply {
            hint = "Find in page…"
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Find in page")
            .setView(input)
            .setPositiveButton("Find") { _, _ ->
                val q = input.text.toString()
                if (q.isNotBlank()) currentWebView.findAllAsync(q)
            }
            .setNegativeButton("Clear") { _, _ -> currentWebView.clearMatches() }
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

    private fun setupHomeNtp() {
        loadShortcuts()
        shortcutsAdapter = ShortcutsAdapter(
            onClickShortcut = { item ->
                if (item.isAddButton) {
                    showAddShortcutDialog()
                } else {
                    loadUrlOrSearch(item.url)
                }
            },
            onLongClickShortcut = { item ->
                AlertDialog.Builder(this)
                    .setTitle("Remove shortcut")
                    .setMessage("Remove ${item.name}?")
                    .setPositiveButton("Remove") { _, _ ->
                        shortcuts.removeAll { it.name == item.name && it.url == item.url }
                        saveShortcuts()
                        shortcutsAdapter.submitList(shortcuts)
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )
        binding.homeNtp.rvShortcuts.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.homeNtp.rvShortcuts.adapter = shortcutsAdapter
        shortcutsAdapter.submitList(shortcuts)

        newsFeedAdapter = NewsFeedAdapter { article ->
            loadUrlOrSearch(article.url)
        }
        binding.homeNtp.rvDiscoverFeed.layoutManager = LinearLayoutManager(this)
        binding.homeNtp.rvDiscoverFeed.adapter = newsFeedAdapter

        binding.homeNtp.ntpSearchBar.setOnClickListener {
            binding.etUrl.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etUrl, InputMethodManager.SHOW_IMPLICIT)
        }
        binding.homeNtp.btnNtpAiMode.setOnClickListener {
            loadUrlOrSearch("https://www.google.com/search?udm=50")
        }
        binding.homeNtp.btnNtpIncognito.setOnClickListener {
            createNewTab(HOME_URL, isIncognito = true)
        }

        fetchDiscoverNews()
    }

    private fun showAddShortcutDialog() {
        val pad = (18 * resources.displayMetrics.density).toInt()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val etName = EditText(this).apply {
            hint = "Name"
            setSingleLine(true)
        }
        val etLink = EditText(this).apply {
            hint = "URL (https://example.com)"
            setSingleLine(true)
        }
        container.addView(etName)
        container.addView(etLink)

        AlertDialog.Builder(this)
            .setTitle("Add shortcut")
            .setView(container)
            .setPositiveButton("Save") { _, _ ->
                val name = etName.text.toString().trim()
                val rawUrl = etLink.text.toString().trim()
                if (rawUrl.isNotEmpty()) {
                    val finalUrl = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) rawUrl else "https://$rawUrl"
                    val label = name.ifBlank { Uri.parse(finalUrl).host ?: "Site" }
                    shortcuts.add(ShortcutItem(label, finalUrl))
                    saveShortcuts()
                    shortcutsAdapter.submitList(shortcuts)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun saveShortcuts() {
        val arr = JSONArray()
        shortcuts.forEach {
            arr.put(JSONObject().apply {
                put("name", it.name)
                put("url", it.url)
            })
        }
        getSharedPreferences("turbobrowse_prefs", Context.MODE_PRIVATE)
            .edit().putString("shortcuts", arr.toString()).apply()
    }

    private fun loadShortcuts() {
        shortcuts.clear()
        val raw = getSharedPreferences("turbobrowse_prefs", Context.MODE_PRIVATE)
            .getString("shortcuts", null) ?: return
        runCatching {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                shortcuts.add(ShortcutItem(o.getString("name"), o.getString("url")))
            }
        }
    }

    private fun fetchDiscoverNews() {
        lifecycleScope.launch(Dispatchers.IO) {
            val articles = runCatching {
                val client = OkHttpClient()
                val req = Request.Builder()
                    .url("https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en")
                    .header("User-Agent", mobileUserAgent)
                    .build()
                val xml = client.newCall(req).execute().use { it.body?.string() } ?: return@runCatching emptyList()
                parseRssArticles(xml)
            }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (articles.isNotEmpty()) {
                    newsFeedAdapter.submitList(articles)
                }
            }
        }
    }

    private fun parseRssArticles(xml: String): List<NewsArticle> {
        val list = mutableListOf<NewsArticle>()
        val factory = XmlPullParserFactory.newInstance()
        val parser = factory.newPullParser()
        parser.setInput(StringReader(xml))
        var insideItem = false
        var title = ""
        var link = ""
        var source = "Top News"
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && list.size < 18) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    when (parser.name) {
                        "item" -> {
                            insideItem = true
                            title = ""
                            link = ""
                            source = "Top News"
                        }
                        "title" -> if (insideItem) title = parser.nextText()
                        "link" -> if (insideItem) link = parser.nextText()
                        "source" -> if (insideItem) source = parser.nextText()
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "item" && insideItem) {
                        insideItem = false
                        if (title.isNotBlank() && link.isNotBlank()) {
                            list.add(NewsArticle(title.trim(), source.trim(), link.trim()))
                        }
                    }
                }
            }
            event = parser.next()
        }
        return list
    }

    private fun hideCustomFullscreen() {
        if (customView == null) return
        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.visibility = View.GONE
        binding.topBar.visibility = View.VISIBLE
        binding.webViewContainer.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    private fun setupHistoryScreen() {
        historyAdapter = HistoryAdapter(
            onClickItem = { url ->
                binding.historyScreen.historyOverlay.visibility = View.GONE
                loadUrlOrSearch(url)
            },
            onRemoveItem = { pos ->
                if (pos in historyList.indices) {
                    historyList.removeAt(pos)
                    refreshHistoryScreen()
                }
            }
        )
        binding.historyScreen.rvHistory.layoutManager = LinearLayoutManager(this)
        binding.historyScreen.rvHistory.adapter = historyAdapter
        binding.historyScreen.btnCloseHistory.setOnClickListener {
            binding.historyScreen.historyOverlay.visibility = View.GONE
        }
        binding.historyScreen.btnHistoryClearAll.setOnClickListener {
            historyList.clear()
            currentWebView.clearHistory()
            refreshHistoryScreen()
            Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openHistoryScreen() {
        refreshHistoryScreen()
        binding.historyScreen.historyOverlay.visibility = View.VISIBLE
    }

    private fun refreshHistoryScreen() {
        historyAdapter.submitList(historyList)
        binding.historyScreen.tvHistoryEmpty.visibility =
            if (historyList.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setupDownloadsScreen() {
        downloadsAdapter = DownloadsAdapter(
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
        binding.downloadsScreen.rvDownloadsFull.layoutManager = LinearLayoutManager(this)
        binding.downloadsScreen.rvDownloadsFull.adapter = downloadsAdapter
        binding.downloadsScreen.btnCloseDownloads.setOnClickListener {
            binding.downloadsScreen.downloadsOverlay.visibility = View.GONE
        }
        binding.downloadsScreen.btnDownloadsAdd.setOnClickListener {
            showAddDirectLinkDialog()
        }
        binding.downloadsScreen.btnDownloadsThreads.setOnClickListener {
            showThreadsDialog()
        }
        binding.downloadsScreen.chipAll.setOnClickListener { activeDownloadFilter = "ALL"; updateDownloadChips(); refreshDownloadsScreen(TurboDownloadManager.tasks.value) }
        binding.downloadsScreen.chipVideos.setOnClickListener { activeDownloadFilter = "VIDEOS"; updateDownloadChips(); refreshDownloadsScreen(TurboDownloadManager.tasks.value) }
        binding.downloadsScreen.chipAudio.setOnClickListener { activeDownloadFilter = "AUDIO"; updateDownloadChips(); refreshDownloadsScreen(TurboDownloadManager.tasks.value) }
        binding.downloadsScreen.chipImages.setOnClickListener { activeDownloadFilter = "FILES"; updateDownloadChips(); refreshDownloadsScreen(TurboDownloadManager.tasks.value) }
    }

    private fun updateDownloadChips() {
        val activeColor = ContextCompat.getColor(this, R.color.accent_cyan)
        val normalColor = ContextCompat.getColor(this, R.color.text_primary)
        binding.downloadsScreen.chipAll.setTextColor(if (activeDownloadFilter == "ALL") activeColor else normalColor)
        binding.downloadsScreen.chipVideos.setTextColor(if (activeDownloadFilter == "VIDEOS") activeColor else normalColor)
        binding.downloadsScreen.chipAudio.setTextColor(if (activeDownloadFilter == "AUDIO") activeColor else normalColor)
        binding.downloadsScreen.chipImages.setTextColor(if (activeDownloadFilter == "FILES") activeColor else normalColor)
    }

    private fun observeDownloads() {
        lifecycleScope.launch {
            TurboDownloadManager.tasks.collect { list ->
                refreshDownloadsScreen(list)
            }
        }
    }

    private fun filterTasks(list: List<DownloadTask>): List<DownloadTask> {
        return when (activeDownloadFilter) {
            "VIDEOS" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".mp4") || n.endsWith(".mkv") || n.endsWith(".webm") || n.endsWith(".mov") || n.endsWith(".avi") } }
            "AUDIO" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".mp3") || n.endsWith(".m4a") || n.endsWith(".wav") || n.endsWith(".aac") } }
            "FILES" -> list.filter { it.fileName.lowercase().let { n -> n.endsWith(".apk") || n.endsWith(".zip") || n.endsWith(".pdf") || n.endsWith(".rar") || n.endsWith(".png") || n.endsWith(".jpg") } }
            else -> list
        }
    }

    private fun refreshDownloadsScreen(list: List<DownloadTask>) {
        val totalMb = list.sumOf { it.downloadedBytes } / (1024.0 * 1024.0)
        binding.downloadsScreen.tvStorageUsed.text =
            String.format(Locale.US, "Using %.2f MB • %d-Thread Turbo Engine", totalMb, TurboDownloadManager.defaultThreads)
        val filtered = filterTasks(list)
        downloadsAdapter.submitList(filtered)
        binding.downloadsScreen.tvEmptyDownloadsFull.visibility =
            if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun showDownloadsSheet() {
        updateDownloadChips()
        refreshDownloadsScreen(TurboDownloadManager.tasks.value)
        binding.downloadsScreen.downloadsOverlay.visibility = View.VISIBLE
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
                    startTurboDownload(url, null, null, currentWebView.settings.userAgentString)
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
        if (trimmed == HOME_URL) {
            tabs.getOrNull(activeTabIndex)?.url = HOME_URL
            binding.homeNtp.homeNtpView.visibility = View.VISIBLE
            binding.etUrl.setText("")
            return
        }
        binding.homeNtp.homeNtpView.visibility = View.GONE
        val target = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.contains(".") && !trimmed.contains(" ") -> "https://$trimmed"
            else -> "https://www.google.com/search?q=${Uri.encode(trimmed)}"
        }
        currentWebView.loadUrl(target)
    }
}
