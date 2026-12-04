package com.pj.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.URLUtil
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    companion object {
        const val HOME = "file:///android_asset/home.html"
        const val DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    }

    private val tabs = mutableListOf<Tab>()
    private var current: Tab? = null

    private lateinit var container: FrameLayout
    private lateinit var mainUi: View
    private lateinit var fullscreen: FrameLayout
    private lateinit var urlBar: EditText
    private lateinit var progress: ProgressBar
    private lateinit var btnBack: TextView
    private lateinit var btnForward: TextView
    private lateinit var btnMedia: TextView
    private lateinit var btnTabs: TextView
    private lateinit var bookmarks: UrlStore
    private lateinit var history: UrlStore

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null

    private val fileChooser =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            filePathCallback?.onReceiveValue(
                WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data)
            )
            filePathCallback = null
        }
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        container = findViewById(R.id.webContainer)
        mainUi = findViewById(R.id.mainUi)
        fullscreen = findViewById(R.id.fullscreenContainer)
        urlBar = findViewById(R.id.urlBar)
        progress = findViewById(R.id.progressBar)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnMedia = findViewById(R.id.btnMedia)
        btnTabs = findViewById(R.id.btnTabs)
        bookmarks = UrlStore(this, "bookmarks", 500)
        history = UrlStore(this, "history", 200)

        val prefs = getSharedPreferences("pj_prefs", MODE_PRIVATE)
        AdBlocker.enabled = prefs.getBoolean("adblock", true)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        btnBack.setOnClickListener { current?.webView?.let { if (it.canGoBack()) it.goBack() } }
        btnForward.setOnClickListener { current?.webView?.let { if (it.canGoForward()) it.goForward() } }
        findViewById<View>(R.id.btnHome).setOnClickListener { current?.webView?.loadUrl(HOME) }
        findViewById<View>(R.id.btnReload).setOnClickListener { current?.webView?.reload() }
        btnMedia.setOnClickListener { openMediaSheet() }
        btnTabs.setOnClickListener { showTabs() }
        findViewById<View>(R.id.btnMenu).setOnClickListener { showMenu(it) }

        urlBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) { go(urlBar.text.toString()); true } else false
        }
        urlBar.setOnFocusChangeListener { _, focused -> if (focused) urlBar.post { urlBar.selectAll() } }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val tab = current
                when {
                    customView != null -> hideCustomView()
                    tab != null && tab.webView.canGoBack() -> tab.webView.goBack()
                    tabs.size > 1 && tab != null -> closeTab(tab)
                    else -> finish()
                }
            }
        })

        createTab(intent?.data?.toString() ?: HOME)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { createTab(it.toString()) }
    }

    override fun onPause() {
        super.onPause()
        current?.webView?.onPause()
    }

    override fun onResume() {
        super.onResume()
        current?.webView?.onResume()
        updateUi()
    }

    override fun onDestroy() {
        tabs.forEach { it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ tabs

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTab(url: String, incognito: Boolean = false): Tab {
        val wv = WebView(this)
        val tab = Tab(wv, incognito)
        wv.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, !incognito)

        wv.setDownloadListener { dlUrl, ua, cd, mime, _ ->
            if (dlUrl.startsWith("blob:") || dlUrl.startsWith("data:")) {
                Toast.makeText(this, "This download type isn't supported", Toast.LENGTH_SHORT).show()
            } else {
                val name = Naming.sanitize(URLUtil.guessFileName(dlUrl, cd, mime))
                DownloadEngine.enqueue(
                    dlUrl, name, Naming.kindFromMime(mime, name), tab.url, ua,
                    CookieManager.getInstance().getCookie(dlUrl)
                )
                announceDownloads(1)
            }
        }
        wv.setOnLongClickListener { onLongPress(tab) }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                when (u.scheme) {
                    null, "http", "https", "file", "about", "data", "blob" -> return false
                }
                try {
                    val intent = if (u.scheme == "intent") Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME)
                    else Intent(Intent.ACTION_VIEW, u)
                    intent.addCategory(Intent.CATEGORY_BROWSABLE)
                    intent.component = null
                    intent.selector = null
                    startActivity(intent)
                } catch (_: Exception) {
                }
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host ?: ""
                if (AdBlocker.enabled && AdBlocker.isBlocked(host)) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (request.method == "GET") {
                    val u = request.url.toString()
                    val kind = MediaSniffer.classify(u)
                    if (kind != null && kind != MediaKind.IMAGE) {
                        val m = SniffedMedia(u, kind, MediaSniffer.nameFor(u, kind, tab.title), tab.url)
                        val added = synchronized(tab.media) {
                            tab.media.size < 100 && tab.media.putIfAbsent(u, m) == null
                        }
                        if (added) runOnUiThread { if (tab === current) updateUi() }
                    }
                }
                return null
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                tab.url = url
                synchronized(tab.media) { tab.media.clear() }
                if (tab === current) updateUi()
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                tab.title = view.title?.takeIf { it.isNotBlank() } ?: url
                if (!tab.incognito && url.startsWith("http")) history.add(tab.title, url)
                if (tab === current) updateUi()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val html = "<html><head><meta name='viewport' content='width=device-width,initial-scale=1'></head>" +
                    "<body style='font-family:sans-serif;text-align:center;margin-top:20vh;color:#555'>" +
                    "<h2>Can\u2019t reach this page</h2><p>${android.text.TextUtils.htmlEncode(error.description.toString())}</p></body></html>"
                view.loadDataWithBaseURL(request.url.toString(), html, "text/html", "utf-8", request.url.toString())
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (tab !== current) return
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!title.isNullOrBlank()) tab.title = title
            }

            override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) = showCustomView(view, callback)
            override fun onHideCustomView() = hideCustomView()

            override fun onShowFileChooser(
                webView: WebView, callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams
            ): Boolean {
                filePathCallback?.onReceiveValue(null)
                filePathCallback = callback
                return try {
                    fileChooser.launch(params.createIntent())
                    true
                } catch (_: Exception) {
                    filePathCallback = null
                    false
                }
            }
        }

        tabs.add(tab)
        switchTo(tab)
        wv.loadUrl(url)
        return tab
    }

    private fun switchTo(tab: Tab) {
        current?.webView?.onPause()
        current = tab
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        container.removeAllViews()
        container.addView(tab.webView)
        tab.webView.onResume()
        progress.visibility = View.GONE
        updateUi()
    }

    private fun closeTab(tab: Tab) {
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        tabs.removeAt(idx)
        container.removeView(tab.webView)
        tab.webView.destroy()
        if (tabs.isEmpty()) createTab(HOME) else switchTo(tabs[minOf(idx, tabs.size - 1)])
    }

    private fun updateUi() {
        val tab = current ?: return
        if (!urlBar.hasFocus()) {
            urlBar.setText(if (tab.url == HOME || tab.url.isEmpty()) "" else tab.url)
        }
        btnBack.alpha = if (tab.webView.canGoBack()) 1f else 0.35f
        btnForward.alpha = if (tab.webView.canGoForward()) 1f else 0.35f
        val count = synchronized(tab.media) { tab.media.size }
        btnMedia.text = if (count > 0) "\u2B07$count" else "\u2B07"
        btnMedia.setTextColor(
            if (count > 0) ContextCompat.getColor(this, R.color.pj_blue)
            else resolveTextColor()
        )
        btnTabs.text = "\u25A2${tabs.size}"
    }

    private fun resolveTextColor(): Int {
        val tv = TextView(this)
        return tv.textColors.defaultColor
    }

    private fun showTabs() {
        val titles = tabs.map {
            (if (it === current) "\u25CF " else "\u25CB ") + (if (it.incognito) "\uD83D\uDD76 " else "") +
                it.title.ifBlank { it.url }
        } + listOf("\uFF0B New tab", "\uFF0B New private tab")
        AlertDialog.Builder(this).setTitle("Tabs (${tabs.size})")
            .setItems(titles.toTypedArray()) { _, i ->
                when {
                    i < tabs.size -> switchTo(tabs[i])
                    i == tabs.size -> createTab(HOME)
                    else -> createTab(HOME, true)
                }
            }.show()
    }

    // ------------------------------------------------------------------ navigation

    private fun go(input: String) {
        val q = input.trim()
        if (q.isEmpty()) return
        current?.webView?.loadUrl(resolveInput(q))
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(urlBar.windowToken, 0)
        urlBar.clearFocus()
    }

    private fun resolveInput(q: String): String {
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://.*").matches(q)) return q
        val looksLikeHost = !q.contains(' ') && (q.contains('.') || q.startsWith("localhost"))
        return if (looksLikeHost) "https://$q" else "https://duckduckgo.com/?q=" + Uri.encode(q)
    }

    // ------------------------------------------------------------------ menu

    private fun showMenu(anchor: View) {
        val tab = current ?: return
        val pm = PopupMenu(this, anchor)
        val m = pm.menu
        m.add(0, 1, 0, "New tab")
        m.add(0, 2, 0, "New private tab (no history)")
        m.add(0, 3, 0, "Close tab")
        m.add(0, 4, 0, if (bookmarks.contains(tab.url)) "Remove bookmark" else "Add bookmark")
        m.add(0, 5, 0, "Bookmarks")
        m.add(0, 6, 0, "History")
        m.add(0, 7, 0, "Downloads")
        m.add(0, 8, 0, "Desktop site").apply { isCheckable = true; isChecked = tab.desktop }
        m.add(0, 9, 0, "Block ads & trackers").apply { isCheckable = true; isChecked = AdBlocker.enabled }
        m.add(0, 10, 0, "Share page")
        m.add(0, 11, 0, "Clear browsing data")
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> createTab(HOME)
                2 -> createTab(HOME, true)
                3 -> closeTab(tab)
                4 -> {
                    if (tab.url.startsWith("http")) {
                        if (bookmarks.contains(tab.url)) bookmarks.remove(tab.url) else bookmarks.add(tab.title, tab.url)
                    }
                }
                5 -> showList("Bookmarks", bookmarks)
                6 -> showList("History", history)
                7 -> startActivity(Intent(this, DownloadsActivity::class.java))
                8 -> {
                    tab.desktop = !tab.desktop
                    tab.webView.settings.userAgentString = if (tab.desktop) DESKTOP_UA else null
                    tab.webView.reload()
                }
                9 -> {
                    AdBlocker.enabled = !AdBlocker.enabled
                    getSharedPreferences("pj_prefs", MODE_PRIVATE).edit().putBoolean("adblock", AdBlocker.enabled).apply()
                    tab.webView.reload()
                }
                10 -> startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url), "Share page"
                    )
                )
                11 -> confirmClearData()
            }
            true
        }
        pm.show()
    }

    private fun showList(title: String, store: UrlStore) {
        val items = store.list()
        if (items.isEmpty()) {
            Toast.makeText(this, "Nothing here yet", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this).setTitle(title)
            .setItems(items.map { it.title.ifBlank { it.url } }.toTypedArray()) { _, i ->
                current?.webView?.loadUrl(items[i].url)
            }
            .setNegativeButton("Close", null)
            .setNeutralButton("Clear all") { _, _ -> store.clear() }
            .show()
    }

    private fun confirmClearData() {
        AlertDialog.Builder(this).setTitle("Clear browsing data?")
            .setMessage("Cookies, cache, site data and history will be removed.")
            .setPositiveButton("Clear") { _, _ ->
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
                tabs.forEach { it.webView.clearCache(true); it.webView.clearHistory() }
                history.clear()
                updateUi()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ long-press (images / links)

    private fun onLongPress(tab: Tab): Boolean {
        val r = tab.webView.hitTestResult
        val extra = r.extra ?: return false
        when (r.type) {
            WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                if (!extra.startsWith("http")) {
                    Toast.makeText(this, "Can't download this inline image", Toast.LENGTH_SHORT).show()
                    return true
                }
                AlertDialog.Builder(this)
                    .setItems(arrayOf("Download image", "Open image in new tab", "Copy image link")) { _, i ->
                        when (i) {
                            0 -> {
                                download(SniffedMedia(extra, MediaKind.IMAGE, MediaSniffer.nameFor(extra, MediaKind.IMAGE, ""), tab.url), tab)
                                announceDownloads(1)
                            }
                            1 -> createTab(extra)
                            2 -> copyText(extra)
                        }
                    }.show()
                return true
            }
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                AlertDialog.Builder(this)
                    .setItems(arrayOf("Open in new tab", "Open in private tab", "Download link", "Copy link")) { _, i ->
                        when (i) {
                            0 -> createTab(extra)
                            1 -> createTab(extra, true)
                            2 -> {
                                val kind = MediaSniffer.classify(extra) ?: MediaKind.OTHER
                                download(SniffedMedia(extra, kind, Naming.fromUrl(extra), tab.url), tab)
                                announceDownloads(1)
                            }
                            3 -> copyText(extra)
                        }
                    }.show()
                return true
            }
        }
        return false
    }

    private fun copyText(text: String) {
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("link", text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------ media sniffer UI

    private fun openMediaSheet() {
        val tab = current ?: return
        tab.webView.evaluateJavascript(Scripts.SCAN) { raw ->
            val found = LinkedHashMap<String, SniffedMedia>()
            synchronized(tab.media) { found.putAll(tab.media) }
            try {
                val s = JSONTokener(raw ?: "null").nextValue()
                if (s is String) {
                    val arr = JSONArray(s)
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val u = o.getString("url")
                        val kind = when (o.getString("kind")) {
                            "VIDEO" -> MediaKind.VIDEO
                            "AUDIO" -> MediaKind.AUDIO
                            "IMAGE" -> MediaKind.IMAGE
                            else -> MediaSniffer.classify(u)
                        } ?: continue
                        found.putIfAbsent(u, SniffedMedia(u, kind, MediaSniffer.nameFor(u, kind, tab.title), tab.url))
                    }
                }
            } catch (_: Exception) {
            }
            showMediaSheet(tab, found.values.sortedBy { it.kind.ordinal }.take(300))
        }
    }

    private fun showMediaSheet(tab: Tab, items: List<SniffedMedia>) {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_media, null)
        val title = view.findViewById<TextView>(R.id.sheetTitle)
        val list = view.findViewById<RecyclerView>(R.id.mediaList)
        val empty = view.findViewById<TextView>(R.id.emptyText)
        val all = view.findViewById<TextView>(R.id.btnDownloadAll)

        title.text = "Media on this page (${items.size})"
        empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        all.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        if (items.size > 4) list.layoutParams.height = (360 * resources.displayMetrics.density).toInt()
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = MediaAdapter(
            items,
            onPlay = { m ->
                startActivity(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra("uri", m.url).putExtra("kind", m.kind.name)
                        .putExtra("referer", tab.url)
                        .putExtra("ua", tab.webView.settings.userAgentString)
                        .putExtra("cookie", CookieManager.getInstance().getCookie(m.url))
                )
            },
            onDownload = { m -> download(m, tab); announceDownloads(1) }
        )
        all.setOnClickListener {
            items.forEach { download(it, tab) }
            announceDownloads(items.size)
            dialog.dismiss()
        }
        dialog.setContentView(view)
        dialog.show()
    }

    private fun download(m: SniffedMedia, tab: Tab?) {
        DownloadEngine.enqueue(
            m.url, m.name, m.kind,
            referer = tab?.url ?: m.pageUrl,
            userAgent = tab?.webView?.settings?.userAgentString,
            cookie = CookieManager.getInstance().getCookie(m.url)
        )
    }

    private fun announceDownloads(count: Int) {
        Snackbar.make(container, if (count == 1) "Download started" else "$count downloads started", Snackbar.LENGTH_LONG)
            .setAction("View") { startActivity(Intent(this, DownloadsActivity::class.java)) }
            .show()
    }

    // ------------------------------------------------------------------ fullscreen video

    private fun showCustomView(view: View, cb: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            cb.onCustomViewHidden()
            return
        }
        customView = view
        customViewCallback = cb
        fullscreen.addView(view)
        fullscreen.visibility = View.VISIBLE
        mainUi.visibility = View.GONE
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun hideCustomView() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        mainUi.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
        WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
    }
}
