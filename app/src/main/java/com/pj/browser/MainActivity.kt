package com.pj.browser

import android.Manifest
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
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
    private lateinit var topBar: View
    private lateinit var fullscreen: FrameLayout
    private lateinit var urlBar: EditText
    private lateinit var siteIcon: ImageView
    private lateinit var btnReload: ImageButton
    private lateinit var btnExitFs: ImageButton
    private lateinit var progress: ProgressBar
    private lateinit var mediaBadge: TextView
    private lateinit var tabCount: TextView
    private lateinit var tabSwitcher: View
    private lateinit var tabList: RecyclerView
    private lateinit var tabAdapter: TabAdapter
    private lateinit var bookmarks: UrlStore
    private lateinit var history: UrlStore

    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var filePathCallback: ValueCallback<Array<Uri>>? = null
    private val handler = Handler(Looper.getMainLooper())
    private var internalNav = false
    private var mediaTab: Tab? = null
    private var shortcutVersion = ShortcutStore.version

    private val fileChooser =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
            filePathCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res.resultCode, res.data))
            filePathCallback = null
        }
    private val libraryLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val url = r.data?.getStringExtra(LibraryActivity.RESULT_URL) ?: return@registerForActivityResult
            when (r.data?.getStringExtra(LibraryActivity.RESULT_HOW)) {
                "tab" -> createTab(url)
                "private" -> createTab(url, true)
                else -> current?.webView?.loadUrl(url)
            }
        }
    private val playerLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
            val pos = r.data?.getLongExtra("pos", -1L) ?: -1L
            if (pos > 0) current?.webView?.evaluateJavascript(Scripts.seek(pos / 1000.0), null)
        }
    private val notifPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        Anim.pressAll(findViewById(android.R.id.content))
        buildPlayChip()
        container = findViewById(R.id.webContainer)
        mainUi = findViewById(R.id.mainUi)
        topBar = findViewById(R.id.topBar)
        fullscreen = findViewById(R.id.fullscreenContainer)
        urlBar = findViewById(R.id.urlBar)
        siteIcon = findViewById(R.id.siteIcon)
        btnReload = findViewById(R.id.btnReload)
        btnExitFs = findViewById(R.id.btnExitFs)
        progress = findViewById(R.id.progressBar)
        mediaBadge = findViewById(R.id.mediaBadge)
        tabCount = findViewById(R.id.tabCount)
        tabSwitcher = findViewById(R.id.tabSwitcher)
        tabList = findViewById(R.id.tsList)
        // the address bar opens the big search / address overlay; long-press copies the address; the lock shows site details
        urlBar.isFocusable = false
        urlBar.isFocusableInTouchMode = false
        urlBar.isCursorVisible = false
        omnibox = Omnibox(omniHost, findViewById<View>(R.id.mainUi).parent as ViewGroup)
        urlBar.setOnClickListener { omnibox.open() }
        urlBar.setOnLongClickListener { showAddressMenu(); true }
        siteIcon.setOnClickListener { current?.let { t -> SiteInfo.show(this, t, history) { u -> createTab(u) } } }

        bookmarks = UrlStore(this, "bookmarks", 5000)
        history = UrlStore(this, "history", 2000)

        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)

        NetConfig.apply()

        findViewById<View>(R.id.btnHome).setOnClickListener { current?.webView?.let { loadUrlOrHome(it, Prefs.home) } }
        findViewById<View>(R.id.btnMedia).setOnClickListener { openMediaSheet() }
        findViewById<View>(R.id.btnMenu).setOnClickListener { showMenu(it) }
        findViewById<View>(R.id.btnTabs).setOnClickListener { openTabSwitcher() }
        btnReload.setOnClickListener {
            val t = current ?: return@setOnClickListener
            if (t.loading) t.webView.stopLoading() else t.webView.reload()
        }
        btnExitFs.setOnClickListener { setFullscreenPref(false) }

        urlBar.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) { go(urlBar.text.toString()); true } else false
        }
        urlBar.setOnFocusChangeListener { _, focused -> if (focused) urlBar.post { urlBar.selectAll() } }

        // multi-tab grid
        tabAdapter = TabAdapter(
            tabs = { shownTabs() },
            current = { current },
            onSelect = { switchTo(it); closeTabSwitcher() },
            onClose = { closeTab(it); tabAdapter.notifyDataSetChanged() },
            onMute = { toggleMute(it) }
        )
        tabList.layoutManager = GridLayoutManager(this, 2)
        tabList.adapter = tabAdapter

        // long-press anywhere in the fullscreen video view = hold-to-speed fallback
        fullscreen.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> handler.postDelayed(holdOn, 450)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(holdOn)
                    current?.webView?.evaluateJavascript("window.__pjHoldOff&&window.__pjHoldOff()", null)
                }
            }
            false
        }

        BgPlay.pauseAll = { tabs.forEach { it.webView.evaluateJavascript(Scripts.PAUSE_ALL, null) } }
        BgPlay.toggle = { (mediaTab ?: current)?.webView?.evaluateJavascript(Scripts.TOGGLE, null) }
        BgPlay.query = { cb -> queryPlayback(cb) }
        BgPlay.command = { cmd, arg ->
            (mediaTab ?: current)?.webView?.evaluateJavascript(
                when (cmd) { "next" -> Scripts.NEXT; "prev" -> Scripts.PREV; else -> Scripts.seek(arg) }, null
            )
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val tab = current
                // Back pressed twice within a second (button or gesture) = "force go back": leaves stuck / ad pages
                val now = android.os.SystemClock.uptimeMillis()
                val quick = now - lastBackPress < 1000
                lastBackPress = now
                when {
                    inPage?.isFull == true -> inPage?.exitFull()
                    omnibox.isOpen -> omnibox.close()
                    tabSwitcher.visibility == View.VISIBLE -> closeTabSwitcher()
                    customView != null -> hideCustomView()
                    tab != null && tab.webView.canGoBack() -> if (quick) forceBack(tab) else smartBack(tab)
                    tabs.size > 1 && tab != null -> closeTab(tab)
                    else -> finish()
                }
            }
        })

        val launchUrl = intent?.data?.toString()
        val previous = if (Prefs.restoreSession && !Prefs.clearOnExit) SessionStore.load(this) else null
        if (previous != null) {
            // continue where the browser was left: all tabs, the active one and each tab's history
            restoringSession = true
            previous.tabs.forEach { createTab(it.url, saved = it) }
            restoringSession = false
            switchTo(tabs[previous.current.coerceIn(0, tabs.size - 1)])
            if (launchUrl != null) createTab(launchUrl)
        } else {
            createTab(launchUrl ?: Prefs.home)
        }
        applyFullscreen()
        NewsFeed.prefetch()
    }

    private val holdOn = Runnable {
        if (Prefs.holdEnabled) current?.webView?.evaluateJavascript("window.__pjHoldOn&&window.__pjHoldOn()", null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.data?.let { createTab(it.toString()) }
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(saveRun)
        saveSessionNow()
        inPage?.onHostPause()
        closeInPage(true)
        if (Prefs.bgPlay) {
            // keep the page alive; the foreground service + notification keep audio/video playing
            if (!internalNav) {
                try {
                    ContextCompat.startForegroundService(this, Intent(this, BackgroundPlayService::class.java))
                } catch (_: Exception) {
                }
            }
        } else {
            current?.webView?.onPause()
        }
    }

    override fun onResume() {
        super.onResume()
        internalNav = false
        stopService(Intent(this, BackgroundPlayService::class.java))
        NetConfig.apply()
        if (Prefs.bool("pending_clear", false)) {
            Prefs.put("pending_clear", false)
            tabs.forEach { it.webView.clearCache(true); it.webView.clearHistory() }
        }
        if (ShortcutStore.version != shortcutVersion) { shortcutVersion = ShortcutStore.version; refreshHome() }
        if (NewsFeed.signature() != newsSig) { newsSig = NewsFeed.signature(); NewsFeed.prefetch(); refreshHome() }
        tabs.forEach { t -> if (applyTabSettings(t) && t === current && t.url.startsWith("http")) t.webView.reload() }
        current?.webView?.onResume()
        applyFullscreen()
        updateUi()
    }

    private fun parsePlayState(raw: String?, fallbackTitle: String): PlayState? {
        return try {
            val str = JSONTokener(raw ?: "null").nextValue() as? String ?: return null
            val o = JSONObject(str)
            PlayState(
                playing = o.optBoolean("p"),
                posMs = (o.optDouble("pos", 0.0) * 1000).toLong(),
                durMs = (o.optDouble("dur", 0.0) * 1000).toLong(),
                rate = o.optDouble("rate", 1.0).toFloat(),
                title = o.optString("title").ifBlank { fallbackTitle },
                artist = o.optString("artist"),
                art = o.optString("art"),
                hasNext = o.optBoolean("next"),
                hasPrev = o.optBoolean("prev"),
                hasMedia = o.optBoolean("has")
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun isHomeUrl(u: String) = u == HOME || u.startsWith("data:text/html")

    private fun loadUrlOrHome(wv: WebView, url: String) {
        if (url.startsWith("http")) NetBoost.prewarm(hostOf(url))
        tabs.firstOrNull { it.webView === wv }?.gesture?.add(stripHash(url))
        if (url == HOME) wv.loadDataWithBaseURL(HOME, HomePage.render(this), "text/html", "utf-8", HOME)
        else wv.loadUrl(url)
    }

    private var newsSig = NewsFeed.signature()

    private fun refreshHome() {
        tabs.filter { isHomeUrl(it.url) }.forEach { loadUrlOrHome(it.webView, HOME) }
    }

    private fun showShortcutDialog(existing: Shortcut?) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(10), dp(22), 0) }
        val name = EditText(this).apply { setText(existing?.name ?: ""); hint = "Name"; setSingleLine() }
        val url = EditText(this).apply {
            setText(existing?.url ?: ""); hint = "Website address (https://...)"; setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        box.addView(name); box.addView(url)
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add shortcut" else "Edit shortcut")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val u = url.text.toString().trim()
                if (u.isEmpty()) return@setPositiveButton
                val fixed = ShortcutStore.normalizeUrl(u)
                val n = name.text.toString().trim().ifEmpty { Uri.parse(fixed).host ?: fixed }
                if (existing == null) ShortcutStore.add(this, n, fixed) else ShortcutStore.update(this, existing, n, fixed)
                shortcutVersion = ShortcutStore.version
                refreshHome()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun shortcutMenu(sc: Shortcut) {
        AlertDialog.Builder(this).setTitle(sc.name)
            .setItems(arrayOf("Open in new tab", "Open in private tab", "Edit", "Delete", "Copy link")) { _, i ->
                when (i) {
                    0 -> createTab(sc.url)
                    1 -> createTab(sc.url, true)
                    2 -> showShortcutDialog(sc)
                    3 -> AlertDialog.Builder(this).setTitle("Delete shortcut?").setMessage(sc.name)
                        .setPositiveButton("Delete") { _, _ ->
                            ShortcutStore.remove(this, sc)
                            shortcutVersion = ShortcutStore.version
                            refreshHome()
                        }
                        .setNegativeButton("Cancel", null).show()
                    4 -> copyText(sc.url)
                }
            }.show()
    }

    private fun startInternal(i: Intent) {
        internalNav = true
        startActivity(i)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun primaryTextColor(): Int {
        val tv = TypedValue()
        theme.resolveAttribute(android.R.attr.textColorPrimary, tv, true)
        return if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
    }

    override fun onDestroy() {
        BgPlay.pauseAll = null
        BgPlay.toggle = null
        BgPlay.query = null
        BgPlay.command = null
        if (isFinishing && Prefs.clearOnExit) {
            SessionStore.clear(this)
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
            history.clear()
            tabs.firstOrNull()?.webView?.clearCache(true)
        }
        handler.removeCallbacksAndMessages(null)
        tabs.forEach { it.scriptHandler?.remove(); it.webView.destroy() }
        tabs.clear()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ tabs

    /** Default mobile user agent without the "; wv" / "Version/x" WebView markers, so sites treat it like Chrome. */
    private val blankPoster: android.graphics.Bitmap by lazy { android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888) }

    private val passFlow by lazy { PassFlow(this) }

    /**
     * Modern Chrome also tells websites who it is through "client hints" (Sec-CH-UA headers and navigator.userAgentData).
     * A WebView with a changed user agent sends none, which makes banks, Google, Cloudflare etc. say "this browser is not secure".
     * This gives the same brand list a real Chrome sends.
     */
    private fun applyUaMetadata(wv: WebView, desktop: Boolean) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        try {
            val ua = wv.settings.userAgentString ?: return
            val m = Regex("Chrome/((\\d+)\\.[\\d.]+)").find(ua) ?: return
            val full = m.groupValues[1]
            val major = m.groupValues[2]
            fun brand(b: String, ver: String, fullVer: String) =
                UserAgentMetadata.BrandVersion.Builder().setBrand(b).setMajorVersion(ver).setFullVersion(fullVer).build()
            val md = UserAgentMetadata.Builder()
                .setBrandVersionList(listOf(brand("Not.A/Brand", "24", "24.0.0.0"), brand("Chromium", major, full), brand("Google Chrome", major, full)))
                .setFullVersion(full)
                .setPlatform(if (desktop) "Linux" else "Android")
                .setMobile(!desktop)
                .build()
            WebSettingsCompat.setUserAgentMetadata(wv.settings, md)
        } catch (_: Throwable) {
        }
    }

    private val chromeUa: String? by lazy {
        try {
            WebSettings.getDefaultUserAgent(this).replace("; wv", "").replace(Regex("Version/\\d+(\\.\\d+)? "), "").takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createTab(url: String, incognito: Boolean = false, popup: android.os.Message? = null, opener: Tab? = null, saved: SavedTab? = null): Tab {
        val wv = PJWebView(this)
        val tab = Tab(wv, incognito)
        wv.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

        wv.settings.apply {
            domStorageEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            javaScriptEnabled = true
            javaScriptCanOpenWindowsAutomatically = false
            databaseEnabled = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = if (incognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            setSupportMultipleWindows(true)   // sign-in pop-ups (Google, Facebook...) need a real window.opener
        }
        if (Prefs.desktopDefault) {
            tab.desktop = true
            wv.settings.userAgentString = DESKTOP_UA
        } else {
            chromeUa?.let { wv.settings.userAgentString = it }
        }
        applyUaMetadata(wv, tab.desktop)
        // do not tell websites this is an embedded WebView (Google blocks sign-in from those)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try { WebSettingsCompat.setRequestedWithHeaderOriginAllowList(wv.settings, emptySet()) } catch (_: Exception) {}
        }
        applyTabSettings(tab)

        wv.setDownloadListener { dlUrl, ua, cd, mime, _ -> startWebDownload(tab, dlUrl, ua, cd, mime) }
        wv.setOnLongClickListener { onLongPress(tab) }

        // playback-position bridge (remember where videos / music stopped)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try {
                WebViewCompat.addWebMessageListener(wv, "PJMedia", setOf("*")) { _, message, _, isMainFrame, reply ->
                    val d = try { JSONObject(message.data ?: return@addWebMessageListener) } catch (_: Exception) { return@addWebMessageListener }
                    val k = d.optString("key")
                    when (d.optString("t")) {
                        // auto-skip fallback: real screen tap on the "Skip" button (only trusted sites, main frame only)
                        "tap" -> if (isMainFrame && Prefs.autoSkip) nativeTap(tab, d.optDouble("fx", -1.0), d.optDouble("fy", -1.0), d.optInt("s", 0) == 1)
                        "vrect" -> if (isMainFrame) onVideoRect(tab, d)
                        "wp" -> {
                            tab.webPos = d.optDouble("pos", 0.0)
                            tab.webPosAt = android.os.SystemClock.elapsedRealtime()
                        }
                        "vinfo" -> {
                            val w = d.optInt("w", 0)
                            val h = d.optInt("h", 0)
                            tab.vinfo = VInfo(
                                d.optString("src"), d.optDouble("pos", 0.0), w, h, d.optBoolean("live"),
                                d.optString("ref"), d.optString("title"), d.optBoolean("fs"), android.os.SystemClock.elapsedRealtime()
                            )
                            if (customView != null && tab === current) applyOrientation(w, h)
                        }
                        "get" -> if (Prefs.resume) ResumeStore.get(k)?.let {
                            reply.postMessage(JSONObject().put("t", "pos").put("key", k).put("pos", it / 1000.0).toString())
                        }
                        "set" -> if (Prefs.resume && !tab.incognito) {
                            ResumeStore.set(k, (d.optDouble("pos") * 1000).toLong(), (d.optDouble("dur") * 1000).toLong(), d.optString("title"))
                        }
                        "clear" -> if (Prefs.resume) ResumeStore.clear(k)
                        "bchunk" -> WebDownloads.onChunk(this@MainActivity, d)
                        "bfail" -> WebDownloads.onFail(this@MainActivity, d)
                    }
                }
            } catch (_: Exception) {
            }
        }

        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                // login / change-password forms (https pages, top frame only)
                WebViewCompat.addWebMessageListener(wv, "PJPass", setOf("*")) { _, message, origin, isMainFrame, _ ->
                    if (!isMainFrame || tab.incognito || !Prefs.savePasswords) return@addWebMessageListener
                    val o = Vault.originOf(origin) ?: return@addWebMessageListener
                    val d = try { JSONObject(message.data ?: return@addWebMessageListener) } catch (_: Exception) { return@addWebMessageListener }
                    when (d.optString("t")) {
                        "cred" -> passFlow.onCred(tab, o, d)
                        "form" -> passFlow.onForm(tab, o)
                    }
                }
            }
        } catch (_: Exception) {
        }

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                when (u.scheme) {
                    null, "http", "https", "file", "about", "data", "blob" -> {
                        if (request.isForMainFrame && request.hasGesture() && !request.isRedirect) tab.gesture.add(stripHash(u.toString()))
                        if (request.isForMainFrame && (u.scheme == "http" || u.scheme == "https")) {
                            val ph = tab.pageHost.ifEmpty { hostOf(tab.url) }
                            if (AdBlocker.navigationBlocked(u, ph, request.hasGesture())) {
                                if (tab.opener != null && !view.canGoBack()) handler.post { if (tabs.contains(tab)) closeTab(tab) }
                                notifyAdBlocked()
                                return true
                            }
                        }
                        return false
                    }
                    "pj" -> {
                        if (u.host == "search") view.loadUrl(Prefs.searchUrl(u.getQueryParameter("q") ?: ""))
                        if (u.host == "addshortcut") showShortcutDialog(null)
                        if (u.host == "news") {
                            val off = (u.getQueryParameter("offset") ?: "0").toIntOrNull() ?: 0
                            NewsFeed.run {
                                val json = try { NewsFeed.pageJson(off) } catch (_: Throwable) { "{\"offset\":$off,\"items\":[],\"done\":true,\"error\":true}" }
                                runOnUiThread { try { view.evaluateJavascript("window.__pjNews&&window.__pjNews($json)", null) } catch (_: Exception) {} }
                            }
                        }
                        if (u.host == "newsimg") {
                            val idx = (u.getQueryParameter("i") ?: "").split(',').mapNotNull { it.toIntOrNull() }
                            NewsFeed.run {
                                NewsFeed.resolveImages(idx) { i, img ->
                                    runOnUiThread { try { view.evaluateJavascript("window.__pjNewsImg&&window.__pjNewsImg($i,${JSONObject.quote(img)})", null) } catch (_: Exception) {} }
                                }
                            }
                        }
                        if (u.host == "retry") {
                            val target = u.getQueryParameter("u")
                            if (!target.isNullOrBlank()) { tab.gesture.add(stripHash(target)); view.loadUrl(target) }
                        }
                        if (u.host == "back") { if (view.canGoBack()) smartBack(tab) else loadUrlOrHome(view, Prefs.home) }
                        if (u.host == "home") loadUrlOrHome(view, Prefs.home)
                        return true
                    }
                }
                // stay in the browser instead of jumping to another app
                if (u.scheme == "intent" || u.scheme == "market") {
                    val web = try { Intent.parseUri(u.toString(), Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") } catch (_: Exception) { null }
                    if (web != null && web.startsWith("http")) { view.loadUrl(web); return true }
                    if (u.toString().contains("scheme=upi").not()) return true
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
                if (request.isForMainFrame && request.url.toString() == HOME) {
                    return WebResourceResponse("text/html", "utf-8", ByteArrayInputStream(HomePage.render(this@MainActivity).toByteArray()))
                }
                val host = request.url.host ?: ""
                if (host == "accounts.google.com" && !tab.gsiCookies && !tab.incognito) {
                    // Google sign-in (One Tap / "Sign in with Google") needs third-party cookies to finish
                    tab.gsiCookies = true
                    view.post { CookieManager.getInstance().setAcceptThirdPartyCookies(view, true) }
                }
                if (!request.isForMainFrame && !isHomeUrl(tab.url) && AdBlocker.shouldBlock(request.url, tab.pageHost) && !AdBlocker.fromYoutube(request.requestHeaders["Referer"])) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                if (request.method == "GET") {
                    val u = request.url.toString()
                    val kind = MediaSniffer.classify(u)
                    if (kind != null && kind != MediaKind.IMAGE) {
                        val m = SniffedMedia(u, kind, MediaSniffer.nameFor(u, kind, tab.title), tab.url)
                        val added = synchronized(tab.media) { tab.media.size < 100 && tab.media.putIfAbsent(u, m) == null }
                        if (added) runOnUiThread { if (tab === current) updateUi() }
                    }
                }
                return null
            }

            // pages that change without loading again (single-page sites, back / forward): the in-page player belongs to the old page
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (url.substringBefore('#') != tab.mediaPage) {
                    if (tab.mediaPage.isNotEmpty() && !isReload) synchronized(tab.media) { tab.media.clear() }
                    tab.mediaPage = url.substringBefore('#')
                }
                val ip = inPage
                if (ip != null && ip.tab === tab && url.substringBefore('#') != inPageUrl.substringBefore('#')) closeInPage(true)
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                tab.url = url
                tab.pageHost = hostOf(url)
                if (inPage?.tab === tab) closeInPage(true)
                NetBoost.prewarm(tab.pageHost)
                NetBoost.pageStarted()
                tab.slowScripted = false
                tab.loading = true
                synchronized(tab.media) { tab.media.clear() }
                // text first: hold network images back until the page is mostly loaded
                if (Prefs.fastLoad && Prefs.pageImages && !isHomeUrl(url)) view.settings.blockNetworkImage = true
                if (tab === current) updateUi()
            }

            override fun onPageFinished(view: WebView, url: String) {
                tab.url = url
                tab.loading = false
                tab.slowScripted = false
                passFlow.pageFinished(tab)
                if (tab.muted) applyMute(tab)
                if (Prefs.bool("autofill_forms", false) && !tab.incognito && url.startsWith("https://")) view.evaluateJavascript(AUTOFILL, null)
                scheduleSessionSave()
                NetBoost.pageFinished()
                NetBoost.prewarmLinks(view)
                if (url.startsWith("https://accounts.google.com/gsi/transform") && tab.opener == null) {
                    // this helper page only works inside a sign-in pop-up; if it ended up alone, don't leave the user stranded
                    handler.postDelayed({
                        if (tabs.contains(tab) && (tab.webView.url ?: "").startsWith("https://accounts.google.com/gsi/transform")) {
                            Toast.makeText(this@MainActivity, "Google sign-in could not finish here - going back, please try again", Toast.LENGTH_LONG).show()
                            forceBack(tab)
                        }
                    }, 4000)
                }
                view.settings.blockNetworkImage = false
                if (!tab.incognito) view.settings.cacheMode = WebSettings.LOAD_DEFAULT
                tab.title = view.title?.takeIf { it.isNotBlank() } ?: url
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                    view.evaluateJavascript(Scripts.init(), null)
                }
                if (!tab.incognito && url.startsWith("http")) {
                    val ti = tab.title
                    Bg.io.execute { history.add(ti, url) }
                }
                if (tab === current) updateUi()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (!request.isForMainFrame) return
                val d = error.description?.toString() ?: ""
                if (error.errorCode == WebViewClient.ERROR_UNKNOWN && d.contains("ERR_ABORTED")) return // user left the page / a download started
                showErrorPage(view, request.url.toString(), error.errorCode, d)
            }

            override fun onReceivedSslError(view: WebView, handler: android.webkit.SslErrorHandler, error: android.net.http.SslError) {
                handler.cancel()
                val failing = error.url ?: view.url ?: return
                if (failing == (view.originalUrl ?: view.url)) showErrorPage(view, failing, WebViewClient.ERROR_FAILED_SSL_HANDSHAKE, "")
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                // text first; on a slow connection the pictures wait until the page is almost complete so they do not slow the text down
                val imgAt = if (NetBoost.isSlow(this@MainActivity)) 92 else 65
                if (newProgress >= imgAt && view.settings.blockNetworkImage) view.settings.blockNetworkImage = false
                if (newProgress in 15..60 && NetBoost.isSlow(this@MainActivity) && !tab.slowScripted) { tab.slowScripted = true; view.evaluateJavascript(NetBoost.SLOW_JS, null) }
                if (tab !== current) return
                progress.progress = newProgress
                progress.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onReceivedIcon(view: WebView, icon: Bitmap?) {
                if (!tab.incognito) Favicons.save(applicationContext, Uri.parse(view.url ?: tab.url).host, icon)
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                if (!title.isNullOrBlank()) tab.title = title
            }

            // no grey "default poster" - pages get the animated loading thumbnail from the injected script instead
            override fun getDefaultVideoPoster(): android.graphics.Bitmap? = blankPoster

            override fun getVideoLoadingProgressView(): View? = android.widget.FrameLayout(this@MainActivity).apply {
                addView(
                    android.widget.ProgressBar(this@MainActivity).apply {
                        isIndeterminate = true
                        indeterminateTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.pj_blue))
                    },
                    android.widget.FrameLayout.LayoutParams(dp(44), dp(44), android.view.Gravity.CENTER)
                )
            }

            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: android.os.Message): Boolean {
                if (!isUserGesture) { sniffPopupDownload(tab, resultMsg); return true }   // pop-ups the page opens on its own: only a file in them is used
                createTab("", tab.incognito, resultMsg, tab)
                return true
            }

            override fun onCloseWindow(window: WebView) {
                tabs.firstOrNull { it.webView === window }?.let { closeTab(it) }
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
        tab.opener = opener
        if (saved != null) {
            // a tab from the previous session: it keeps its title / picture and loads (with its history) when it is first shown
            tab.pendingRestore = saved
            tab.title = saved.title
            tab.url = saved.url
            tab.desktop = saved.desktop
            tab.thumb = saved.thumb
            if (saved.desktop) { wv.settings.userAgentString = DESKTOP_UA; applyUaMetadata(wv, true) }
            return tab
        }
        switchTo(tab)
        scheduleSessionSave()
        if (popup != null) {
            (popup.obj as android.webkit.WebView.WebViewTransport).webView = wv
            popup.sendToTarget()
        } else {
            if (url.startsWith("http")) tab.gesture.add(stripHash(url))
            loadUrlOrHome(wv, url)
        }
        return tab
    }

    /** (Re)applies Browser Settings to one tab. */
    private fun applyTabSettings(tab: Tab): Boolean {
        val s = tab.webView.settings
        s.javaScriptEnabled = Prefs.javascript
        s.textZoom = Prefs.textSize
        s.loadsImagesAutomatically = Prefs.pageImages
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, Prefs.darkWeb)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(tab.webView, !tab.incognito && !Prefs.blockThirdPartyCookies)

        // page script: hold-to-speed, default speed, background-play spoof, resume playback
        var changed = false
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            val src = Scripts.init()
            val sig = src.hashCode()
            val core = Scripts.init(false).hashCode()
            if (tab.scriptHandler == null || tab.scriptSig != sig) {
                val existed = tab.scriptHandler != null
                changed = existed && tab.coreSig != core
                tab.scriptHandler?.remove()
                tab.scriptHandler = WebViewCompat.addDocumentStartJavaScript(tab.webView, src, setOf("*"))
                tab.scriptSig = sig
                tab.coreSig = core
                // only the auto-skip rules changed: update the page that is already open, no reload
                if (existed && !changed && tab.url.startsWith("http")) {
                    tab.webView.evaluateJavascript("window.__pjSkipRules=" + SkipRules.toJson(), null)
                }
            }
        }
        return changed
    }

    private fun setKeepAlive(t: Tab, on: Boolean) {
        t.keepAlive = on
        (t.webView as? PJWebView)?.keepAlive = on
    }

    /** Detach a tab from the screen and pause it (it is not playing anything). */
    private fun suspendTab(t: Tab) {
        setKeepAlive(t, false)
        (t.webView.parent as? ViewGroup)?.removeView(t.webView)
        t.webView.onPause()
        t.paused = true
    }

    private fun switchTo(tab: Tab) {
        if (inPage != null && inPage?.tab !== tab) closeInPage(true)
        val prev = current
        if (prev != null && prev !== tab && tabs.contains(prev)) {
            captureThumb(prev)
            if (Prefs.bgPlay) {
                // Background play: keep the tab running (hidden). If nothing is playing, pause it.
                setKeepAlive(prev, true)
                prev.webView.evaluateJavascript(Scripts.IS_PLAYING) { r ->
                    if (r != "true" && prev !== current && tabs.contains(prev)) suspendTab(prev)
                }
            } else {
                suspendTab(prev)
            }
        }
        current = tab
        setKeepAlive(tab, false)
        tab.paused = false

        for (i in container.childCount - 1 downTo 0) {
            val c = container.getChildAt(i)
            val owner = tabs.firstOrNull { it.webView === c }
            if (c !== tab.webView && (owner == null || !owner.keepAlive)) container.removeViewAt(i)
        }
        (tab.webView.parent as? ViewGroup)?.let { if (it !== container) it.removeView(tab.webView) }
        if (tab.webView.parent == null) container.addView(tab.webView)
        tab.webView.visibility = View.VISIBLE
        tab.webView.bringToFront()
        tabs.forEach { if (it !== tab && it.keepAlive) it.webView.visibility = View.INVISIBLE }
        tab.webView.onResume()
        tab.pendingRestore?.let { st ->
            tab.pendingRestore = null
            val restored = st.state != null && try { tab.webView.restoreState(st.state) != null } catch (_: Throwable) { false }
            if (!restored) loadUrlOrHome(tab.webView, if (st.url.isBlank()) Prefs.home else st.url)
        }
        scheduleSessionSave()
        progress.visibility = View.GONE
        updateUi()
    }

    private fun closeTab(tab: Tab) {
        val idx = tabs.indexOf(tab)
        if (idx < 0) return
        val wasCurrent = tab === current
        tabs.removeAt(idx)
        if (!tab.incognito && tab.url.startsWith("http")) { recentClosed.add(0, tab.title to tab.url); if (recentClosed.size > 20) recentClosed.removeAt(20) }
        if (mediaTab === tab) mediaTab = null
        (tab.webView.parent as? ViewGroup)?.removeView(tab.webView)
        tab.scriptHandler?.remove()
        tab.webView.destroy()
        scheduleSessionSave()
        tabs.forEach { if (it.opener === tab) it.opener = null }
        val back = tab.opener?.takeIf { tabs.contains(it) }
        if (tabs.isEmpty()) createTab(Prefs.home)
        else if (wasCurrent) switchTo(back ?: tabs[minOf(idx, tabs.size - 1)])
        else updateUi()
    }

    private fun goBackFast(tab: Tab) {
        if (Prefs.fastLoad && !tab.incognito) tab.webView.settings.cacheMode = WebSettings.LOAD_CACHE_ELSE_NETWORK
        tab.webView.goBack()
    }

    private var restoringSession = false
    private val saveRun = Runnable { saveSessionNow() }

    private fun scheduleSessionSave() {
        if (restoringSession) return
        handler.removeCallbacks(saveRun)
        handler.postDelayed(saveRun, 12000)   // every tab is written each time: not after every small change
    }

    private fun saveSessionNow() {
        if (restoringSession || !Prefs.restoreSession || Prefs.clearOnExit || tabs.isEmpty()) return
        SessionStore.save(this, tabs, current)
    }

    private var lastBackPress = 0L
    private var backAt = 0L
    private var backFrom = ""

    /**
     * Normal back, but it notices a "trap": if the user presses Back and ends up on the very same page again
     * (ad pages that push fake history or redirect forward), the next Back leaves the stuck page for good.
     */
    private fun smartBack(tab: Tab) {
        val now = android.os.SystemClock.uptimeMillis()
        val here = tab.webView.url ?: tab.url
        if (now - backAt < 3500 && here == backFrom) {
            forceBack(tab)
            return
        }
        backAt = now
        backFrom = here
        goBackFast(tab)
    }

    private fun stripHash(u: String): String = u.substringBefore('#')

    private fun hostOf(u: String?): String = try { Uri.parse(u ?: "").host?.lowercase() ?: "" } catch (_: Exception) { "" }

    /**
     * Leaves a page that will not let go: skips fake history entries and automatic redirect hops, returns to the last
     * page the user really opened, closes pop-up/ad tabs, and as a last resort loads the home page.
     */
    private fun forceBack(tab: Tab) {
        val wv = tab.webView
        val list = wv.copyBackForwardList()
        val cur = list.currentIndex
        val curHost = hostOf(list.currentItem?.url ?: wv.url)
        backAt = 0L
        var target = -1
        // 1) step off this site (history spam keeps adding same-site entries)
        var j = cur - 1
        while (j >= 0 && hostOf(list.getItemAtIndex(j).url) == curHost) j--
        if (j >= 0) {
            // 2) walk back over automatic hops until the page the user really opened
            var x = j
            while (x > 0 && !tab.gesture.contains(stripHash(list.getItemAtIndex(x).url ?: ""))) x--
            // 3) a chain of hops means the page the user opened is itself the redirector: go one further
            target = if (cur - x >= 2) maxOf(0, x - 1) else x
        }
        wv.stopLoading()
        when {
            target >= 0 && target != cur -> wv.goBackOrForward(target - cur)
            tab.opener.let { it != null && tabs.contains(it) } -> closeTab(tab)
            tabs.size > 1 -> closeTab(tab)
            else -> loadUrlOrHome(wv, Prefs.home)
        }
        Toast.makeText(this, "Left the stuck page", Toast.LENGTH_SHORT).show()
    }

    private fun showErrorPage(view: WebView, url: String, code: Int, desc: String) {
        val html = ErrorPage.render(this, url, code, desc)
        view.loadDataWithBaseURL(url, html, "text/html", "utf-8", url)
    }

    /** Looks at every running tab (not just the visible one) and reports the one that is playing. */
    private fun queryPlayback(cb: (PlayState?) -> Unit) {
        val list = tabs.filter { !it.paused }
        if (list.isEmpty()) { cb(null); return }
        val results = arrayOfNulls<PlayState>(list.size)
        var remaining = list.size
        list.forEachIndexed { i, t ->
            t.webView.evaluateJavascript(Scripts.STATE) { r ->
                results[i] = parsePlayState(r, t.title)
                remaining--
                if (remaining == 0) {
                    var idx = results.indexOfFirst { it?.playing == true }
                    if (idx < 0) {
                        val mi = mediaTab?.let { list.indexOf(it) } ?: -1
                        idx = if (mi >= 0 && results[mi]?.hasMedia == true) mi else (current?.let { list.indexOf(it) } ?: -1)
                    }
                    if (idx < 0) idx = 0
                    mediaTab = list[idx]
                    cb(results[idx])
                }
            }
        }
    }

    private fun captureThumb(tab: Tab) {
        val wv = tab.webView
        if (wv.width <= 0 || wv.height <= 0) return
        try {
            val scale = 0.4f
            val bmp = Bitmap.createBitmap((wv.width * scale).toInt().coerceAtLeast(1), (wv.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.RGB_565)
            val c = Canvas(bmp)
            c.scale(scale, scale)
            wv.draw(c)
            tab.thumb = bmp
        } catch (_: Throwable) {
        }
    }

    private var tabQuery = ""
    private var tabMenuReady = false

    private var tabFilter = 0
    private val recentClosed = ArrayList<Pair<String, String>>()

    private val voiceSearch = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            createTab(resolveInput(it)); closeTabSwitcher()
        }
    }

    private fun shownTabs(): List<Tab> = tabs.filter {
        (tabFilter == 0 || (tabFilter == 1 && !it.incognito) || (tabFilter == 2 && it.incognito) || (tabFilter == 3 && it.group.isNotEmpty())) &&
            (tabQuery.isEmpty() || it.title.contains(tabQuery, true) || it.url.contains(tabQuery, true))
    }.let { l -> if (tabFilter == 3) l.sortedBy { it.group } else l }

    private fun refreshTabs() {
        findViewById<android.widget.TextView>(R.id.tsTitle).text = "${tabs.size} Open Tabs"
        listOf(R.id.tsChip0, R.id.tsChip1, R.id.tsChip2, R.id.tsChip3, R.id.tsChip4).forEachIndexed { i, id ->
            val chip = findViewById<android.widget.TextView>(id)
            chip.setBackgroundResource(if (i == tabFilter) R.drawable.bg_ts_chip_on else R.drawable.bg_ts_chip)
            chip.setTextColor(if (i == tabFilter) 0xFF0B2A5B.toInt() else 0xFFE3E5EC.toInt())
            if (i == 0) chip.text = "All (${tabs.size})"
            chip.setOnClickListener { if (i == 4) showRecent() else { tabFilter = i; tabAdapter.notifyDataSetChanged(); refreshTabs() } }
        }
    }

    private fun showRecent() {
        if (recentClosed.isEmpty()) { Toast.makeText(this, "No recently closed tabs", Toast.LENGTH_SHORT).show(); return }
        android.app.AlertDialog.Builder(this).setTitle("Recently closed")
            .setItems(recentClosed.map { it.first.ifBlank { it.second } }.toTypedArray()) { _, i ->
                createTab(recentClosed.removeAt(i).second); closeTabSwitcher()
            }.show()
    }

    private fun groupTabs() {
        val list = tabs.toList()
        val picked = BooleanArray(list.size)
        val name = android.widget.EditText(this).apply { hint = "Group name (empty removes)" }
        android.app.AlertDialog.Builder(this).setTitle("Tab Groups").setView(name)
            .setMultiChoiceItems(list.map { it.title.ifBlank { it.url } }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("Save") { _, _ ->
                list.forEachIndexed { i, t -> if (picked[i]) t.group = name.text.toString().trim() }
                tabFilter = 3; tabAdapter.notifyDataSetChanged(); refreshTabs()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun applyMute(t: Tab) = t.webView.evaluateJavascript(
        "window.__pjMute=${t.muted};document.querySelectorAll('video,audio').forEach(function(m){m.muted=window.__pjMute});" +
            "if(!window.__pjMuteOn){window.__pjMuteOn=1;document.addEventListener('play',function(e){if(window.__pjMute)e.target.muted=true},true)}", null)

    private fun toggleMute(t: Tab) { t.muted = !t.muted; applyMute(t); tabAdapter.notifyDataSetChanged() }

    private fun setupTabTools() {
        if (tabMenuReady) return
        tabMenuReady = true
        findViewById<android.widget.EditText>(R.id.tsSearch).addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) { tabQuery = s.toString().trim(); tabAdapter.notifyDataSetChanged() }
        })
        fun newTab(incognito: Boolean) { createTab(Prefs.home, incognito); closeTabSwitcher() }
        findViewById<View>(R.id.tsNew).setOnClickListener { newTab(false) }
        tabAdapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onChanged() { refreshTabs() }
        })
        findViewById<View>(R.id.tsNewB).setOnClickListener { newTab(false) }
        findViewById<View>(R.id.tsPrivateB).setOnClickListener { newTab(true) }
        findViewById<View>(R.id.tsGroupB).setOnClickListener { groupTabs() }
        findViewById<View>(R.id.tsCloseB).setOnClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Close all tabs?")
                .setPositiveButton("Close all") { _, _ -> tabs.toList().forEach { closeTab(it) }; closeTabSwitcher() }
                .setNegativeButton("Cancel", null).show()
        }
        findViewById<View>(R.id.tsMic).setOnClickListener {
            try {
                voiceSearch.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
            } catch (_: Exception) { Toast.makeText(this, "Voice search is not available", Toast.LENGTH_SHORT).show() }
        }
        findViewById<android.widget.EditText>(R.id.tsSearch).setOnEditorActionListener { v, action, _ ->
            val q = v.text.toString().trim()
            if (action == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH && q.isNotEmpty()) {
                (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                createTab(resolveInput(q)); closeTabSwitcher(); true
            } else false
        }
        findViewById<View>(R.id.tsMenu).setOnClickListener { v ->
            val menu = android.widget.PopupMenu(this, v)
            listOf("New tab", "New Incognito tab", "Close all tabs", "Select tabs", "Delete browsing data", "Settings")
                .forEachIndexed { i, t -> menu.menu.add(0, i, i, t) }
            menu.setOnMenuItemClickListener {
                when (it.itemId) {
                    0 -> newTab(false)
                    1 -> newTab(true)
                    2 -> { tabs.toList().forEach { t -> closeTab(t) }; closeTabSwitcher() }
                    3 -> selectTabs()
                    else -> startInternal(Intent(this, SettingsActivity::class.java))
                }
                true
            }
            menu.show()
        }
    }

    private fun selectTabs() {
        val list = tabs.toList()
        val picked = BooleanArray(list.size)
        android.app.AlertDialog.Builder(this)
            .setTitle("Select tabs")
            .setMultiChoiceItems(list.map { it.title.ifBlank { it.url } }.toTypedArray(), picked) { _, i, on -> picked[i] = on }
            .setPositiveButton("Close selected") { _, _ ->
                list.forEachIndexed { i, t -> if (picked[i]) closeTab(t) }
                tabAdapter.notifyDataSetChanged()
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun openTabSwitcher() {
        setupTabTools()
        findViewById<android.widget.EditText>(R.id.tsSearch).setText("")
        current?.let { captureThumb(it) }
        tabAdapter.notifyDataSetChanged()
        mainUi.visibility = View.INVISIBLE
        pjChip?.visibility = View.GONE
        Anim.fadeIn(tabSwitcher, 240, 0.94f)
    }

    private fun closeTabSwitcher() {
        mainUi.alpha = 0f
        mainUi.visibility = View.VISIBLE
        mainUi.animate().alpha(1f).setDuration(220).start()
        Anim.fadeOut(tabSwitcher, 170)
        updateUi()
    }

    private fun updateUi() {
        val tab = current ?: return
        if (!urlBar.hasFocus()) {
            urlBar.setText(if (isHomeUrl(tab.url) || tab.url.isEmpty()) "" else tab.url)
        }
        siteIcon.setImageResource(if (tab.url.startsWith("https")) R.drawable.ic_lock else R.drawable.ic_tune)
        btnReload.setImageResource(if (tab.loading) R.drawable.ic_close else R.drawable.ic_refresh)
        btnReload.contentDescription = if (tab.loading) "Stop" else "Refresh"
        val count = synchronized(tab.media) { tab.media.size }
        mediaBadge.visibility = View.GONE   // no number on the download button of the toolbar
        tabCount.text = tabs.size.toString()
        updatePlayChip(tab)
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
        return if (looksLikeHost) "https://$q" else Prefs.searchUrl(q)
    }

    // ------------------------------------------------------------------ full screen

    private fun setFullscreenPref(on: Boolean) {
        Prefs.put("fullscreen", on)
        applyFullscreen()
    }

    private fun applyFullscreen() {
        val on = Prefs.fullscreen
        topBar.visibility = if (on) View.GONE else View.VISIBLE
        btnExitFs.visibility = if (on && customView == null) View.VISIBLE else View.GONE
        val c = WindowInsetsControllerCompat(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // ------------------------------------------------------------------ speed

    private fun showSpeedDialog() {
        val rates = floatArrayOf(0.5f, 1f, 1.25f, 1.5f, 2f, 3f, 4f)
        AlertDialog.Builder(this)
            .setTitle("Video speed")
            .setItems(rates.map { "${Prefs.fmt(it)}x" }.toTypedArray()) { _, i ->
                current?.webView?.evaluateJavascript(Scripts.setRate(rates[i]), null)
                Toast.makeText(
                    this,
                    "Speed ${Prefs.fmt(rates[i])}x. Tip: touch and hold a video for ${Prefs.fmt(Prefs.holdSpeed)}x.",
                    Toast.LENGTH_LONG
                ).show()
            }.show()
    }

    // ------------------------------------------------------------------ menu (popup like Chrome)

    private fun showMenu(anchor: View) {
        val tab = current ?: return
        val view = layoutInflater.inflate(R.layout.popup_menu, null)
        val top = view.findViewById<LinearLayout>(R.id.menuTop)
        val list = view.findViewById<LinearLayout>(R.id.menuList)
        val dm = resources.displayMetrics
        val popup = PopupWindow(view, dp(292), (dm.heightPixels * 0.80f).toInt(), true)
        popup.elevation = dp(12).toFloat()
        popup.animationStyle = R.style.PJPopupAnim
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        fun circle(icon: Int, desc: String, enabled: Boolean = true, tint: Int? = null, action: () -> Unit) {
            top.addView(ImageButton(this).apply {
                setImageResource(icon)
                setBackgroundResource(R.drawable.bg_menu_circle)
                contentDescription = desc
                alpha = if (enabled) 1f else 0.4f
                if (tint != null) imageTintList = ColorStateList.valueOf(tint)
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginStart = dp(3); marginEnd = dp(3) }
                Anim.press(this)
                setOnClickListener { if (enabled) { popup.dismiss(); action() } }
            })
        }

        fun row(icon: Int, title: String, checked: Boolean? = null, action: () -> Unit) {
            val v = layoutInflater.inflate(R.layout.item_menu_row, list, false)
            v.findViewById<ImageView>(R.id.menuIcon).setImageResource(icon)
            v.findViewById<TextView>(R.id.menuTitle).text = title
            if (checked == true) v.findViewById<View>(R.id.menuCheck).visibility = View.VISIBLE
            v.setOnClickListener { popup.dismiss(); action() }
            list.addView(v)
        }

        fun divider() {
            list.addView(View(this).apply {
                setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.divider))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                    setMargins(dp(18), dp(6), dp(18), dp(6))
                }
            })
        }

        val bookmarked = bookmarks.contains(tab.url)
        circle(R.drawable.ic_arrow_back, "Back", tab.webView.canGoBack()) { smartBack(tab) }
        circle(R.drawable.ic_arrow_forward, "Forward", tab.webView.canGoForward()) { tab.webView.goForward() }
        circle(
            if (bookmarked) R.drawable.ic_star else R.drawable.ic_star_border, "Bookmark",
            tab.url.startsWith("http"), if (bookmarked) ContextCompat.getColor(this, R.color.pj_blue) else null
        ) {
            if (bookmarked) bookmarks.remove(tab.url) else bookmarks.add(tab.title, tab.url)
            Toast.makeText(this, if (bookmarked) "Bookmark removed" else "Bookmark added", Toast.LENGTH_SHORT).show()
        }
        circle(R.drawable.ic_download, "Download media") { openMediaSheet() }
        circle(R.drawable.ic_refresh, "Refresh") { tab.webView.reload() }

        row(R.drawable.ic_add_box, "New tab") { createTab(Prefs.home) }
        row(R.drawable.ic_incognito, "New private tab") { createTab(Prefs.home, true) }
        divider()
        row(R.drawable.ic_history, "History") {
            internalNav = true
            libraryLauncher.launch(Intent(this, LibraryActivity::class.java).putExtra(LibraryActivity.MODE, LibraryActivity.HISTORY))
        }
        row(R.drawable.ic_delete, "Delete browsing data") { confirmClearData() }
        divider()
        row(R.drawable.ic_download, "Downloads") { startInternal(Intent(this, DownloadsActivity::class.java)) }
        row(R.drawable.ic_star, "Bookmarks") {
            internalNav = true
            libraryLauncher.launch(Intent(this, LibraryActivity::class.java).putExtra(LibraryActivity.MODE, LibraryActivity.BOOKMARKS))
        }
        divider()
        row(R.drawable.ic_share, "Share\u2026") {
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, tab.url), "Share page"
                )
            )
        }
        row(R.drawable.ic_play, "Open video in PJ Player") { openVideoInPjPlayer(tab) }
        row(R.drawable.ic_close, "Exit browser (kill switch)") {
            saveSessionNow()
            stopService(Intent(this, BackgroundPlayService::class.java))
            finishAndRemoveTask()
            handler.postDelayed({ android.os.Process.killProcess(android.os.Process.myPid()) }, 400)
        }
        row(R.drawable.ic_speed, "Video speed") { showSpeedDialog() }
        row(R.drawable.ic_desktop, "Desktop site", tab.desktop) {
            tab.desktop = !tab.desktop
            tab.webView.settings.userAgentString = if (tab.desktop) DESKTOP_UA else chromeUa
            applyUaMetadata(tab.webView, tab.desktop)
            tab.webView.reload()
        }
        row(R.drawable.ic_fullscreen, "Full screen") { setFullscreenPref(true) }
        row(
            R.drawable.ic_shield,
            "Ad blocker: " + when (AdBlocker.mode) { "strong" -> "Strong"; "light" -> "Light"; else -> "Off" },
            AdBlocker.enabled
        ) { showAdBlockDialog(tab) }
        row(R.drawable.ic_headset, "Background play", Prefs.bgPlay) {
            Prefs.put("bg_play", !Prefs.bgPlay)
            applyTabSettings(tab)
            tab.webView.reload()
        }
        divider()
        row(R.drawable.ic_settings, "Browser Settings") { startInternal(Intent(this, SettingsActivity::class.java)) }

        popup.showAsDropDown(anchor, 0, 0, Gravity.END)
    }

    private fun confirmClearData() {
        AlertDialog.Builder(this).setTitle("Delete browsing data?")
            .setMessage("Cookies, cache, site data and history will be removed.")
            .setPositiveButton("Delete") { _, _ ->
                WebStorage.getInstance().deleteAllData()
                CookieManager.getInstance().removeAllCookies(null)
                tabs.forEach { it.webView.clearCache(true); it.webView.clearHistory() }
                history.clear()
                Favicons.clear(this)
                updateUi()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ------------------------------------------------------------------ long-press (images / links)

    private fun onLongPress(tab: Tab): Boolean {
        val r = tab.webView.hitTestResult
        val type = r.type
        val extra = r.extra
        if (type != WebView.HitTestResult.IMAGE_TYPE && type != WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE &&
            type != WebView.HitTestResult.SRC_ANCHOR_TYPE
        ) return false
        // the start page's own shortcuts keep their menu
        if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE && isHomeUrl(tab.url) && extra != null) {
            if (extra.startsWith("pj://")) return true
            val sc = ShortcutStore.find(this, extra)
            if (sc != null) { shortcutMenu(sc); return true }
        }
        // ask the page what is really under the finger: a link, an image, or both (video thumbnail)
        val wv = tab.webView
        val pw = wv as? PJWebView
        val fx = if (wv.width > 0) (pw?.lastX ?: (wv.width / 2f)) / wv.width else 0.5f
        val fy = if (wv.height > 0) (pw?.lastY ?: (wv.height / 2f)) / wv.height else 0.5f
        wv.evaluateJavascript(LinkMenu.js(fx, fy)) { raw ->
            val hit = LinkMenu.parse(raw)
            if (hit != null && (hit.hasLink || hit.hasImage || hit.vsrc.startsWith("http"))) LinkMenu.show(linkHost, hit, tab.title)
            else if (extra != null) legacyLongPress(tab, type, extra)
        }
        return true
    }

    /** Simple menus, used only if the page cannot tell what is under the finger. */
    private fun legacyLongPress(tab: Tab, type: Int, extra: String) {
        when (type) {
            WebView.HitTestResult.IMAGE_TYPE, WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                if (!extra.startsWith("http")) {
                    Toast.makeText(this, "Can't download this inline image", Toast.LENGTH_SHORT).show()
                    return
                }
                AlertDialog.Builder(this)
                    .setItems(arrayOf("Download image", "Open image in new tab", "Copy image link")) { _, i ->
                        when (i) {
                            0 -> linkHost.downloadImage(extra)
                            1 -> createTab(extra)
                            2 -> copyText(extra)
                        }
                    }.show()
            }
            WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                AlertDialog.Builder(this)
                    .setItems(arrayOf("Open in new tab", "Open in private tab", "Download link", "Copy link")) { _, i ->
                        when (i) {
                            0 -> createTab(extra)
                            1 -> createTab(extra, true)
                            2 -> linkHost.downloadLink(extra)
                            3 -> copyText(extra)
                        }
                    }.show()
            }
        }
    }

    private val linkHost = object : LinkHost {
        override val activity: android.app.Activity get() = this@MainActivity
        override fun openTab(url: String, incognito: Boolean, background: Boolean) {
            val prev = current
            createTab(url, incognito)
            if (background && prev != null) switchTo(prev)
        }
        override fun copy(text: String) = copyText(text)
        override fun share(text: String) = omniHost.share(text)
        override fun downloadLink(url: String) {
            val tab = current
            val kind = MediaSniffer.classify(url) ?: MediaKind.OTHER
            download(SniffedMedia(url, kind, Naming.fromUrl(url), tab?.url ?: ""), tab)
            announceDownloads(1)
        }
        override fun downloadImage(url: String) {
            val tab = current
            download(SniffedMedia(url, MediaKind.IMAGE, MediaSniffer.nameFor(url, MediaKind.IMAGE, ""), tab?.url ?: ""), tab)
            announceDownloads(1)
        }
        override fun canPlayInPj(url: String) = playableByPjPlayer(url)
        override fun playInPj(url: String, floating: Boolean) {
            val tab = current ?: return
            openInPjPlayer(tab, VideoInfo(url, 0L, tab.title, tab.url), floating)
        }
    }

    // ------------------------------------------------------------------ address bar: overlay, long-press menu, site details

    private lateinit var omnibox: Omnibox

    private val omniHost = object : OmniHost {
        override val activity: android.app.Activity get() = this@MainActivity
        override fun pageUrl(): String = current?.let { it.webView.url ?: it.url }?.takeUnless { isHomeUrl(it) } ?: ""
        override fun pageTitle(): String = current?.title ?: ""
        override fun isIncognito(): Boolean = current?.incognito == true
        override fun navigate(text: String) = go(text)
        override fun newTab(textOrUrl: String?) { createTab(if (textOrUrl == null) Prefs.home else resolveInput(textOrUrl.trim())) }
        override fun history(): List<Entry> = history.list()
        override fun bookmarks(): List<Entry> = bookmarks.list()
        override fun copy(text: String) = copyText(text)
        override fun share(text: String) {
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Share link"))
        }
    }

    /** Press and hold the address bar: copy / share the address, or paste something and go there. */
    private fun showAddressMenu() {
        val url = omniHost.pageUrl()
        val clip = try { (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString() } catch (_: Exception) { null }
        val pm = PopupMenu(this, urlBar)
        if (url.isNotEmpty()) {
            pm.menu.add(0, 1, 1, "Copy link")
            pm.menu.add(0, 2, 2, "Share link")
        }
        if (!clip.isNullOrBlank()) pm.menu.add(0, 3, 3, "Paste and go")
        if (pm.menu.size() == 0) return
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> copyText(url)
                2 -> omniHost.share(url)
                3 -> go(clip ?: "")
            }
            true
        }
        pm.show()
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
            showMediaSheet(tab, found.values.filter { Prefs.mediaImages || it.kind != MediaKind.IMAGE }.distinctBy { it.url.replace(Regex("([?&])(range|bytes|bytestart|byteend|rn|rbuf)=[^&]*"), "$1").replace(Regex("[?&]+(?=&|$)"), "") }.sortedBy { it.kind.ordinal }.take(300))
        }
    }

    private fun showMediaSheet(tab: Tab, initial: List<SniffedMedia>) {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_media, null)
        val sub = view.findViewById<TextView>(R.id.sheetSub)
        val list = view.findViewById<RecyclerView>(R.id.mediaList)
        val empty = view.findViewById<TextView>(R.id.emptyText)
        val btnAll = view.findViewById<TextView>(R.id.btnDownloadAll)
        val chips = linkedMapOf<MediaKind?, TextView>(
            null to view.findViewById<TextView>(R.id.chipAll),
            MediaKind.VIDEO to view.findViewById<TextView>(R.id.chipVideo),
            MediaKind.AUDIO to view.findViewById<TextView>(R.id.chipAudio),
            MediaKind.IMAGE to view.findViewById<TextView>(R.id.chipImage)
        )
        val labels = mapOf<MediaKind?, String>(null to "All", MediaKind.VIDEO to "Video", MediaKind.AUDIO to "Audio", MediaKind.IMAGE to "Images")

        val all = ArrayList(initial)
        var shown: List<SniffedMedia> = emptyList()
        var filter: MediaKind? = null
        val ua = tab.webView.settings.userAgentString
        val host = Uri.parse(tab.url).host?.lowercase() ?: ""
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val sem = Semaphore(4)
        lateinit var adapter: MediaAdapter

        var dirty = false

        fun visible(m: SniffedMedia): Boolean = !Prefs.mediaOnlyWorking || MediaInfo.cached(m.url)?.ok != false

        /** working + known size first (largest on top), then working streams, then still checking, then broken. */
        fun rank(m: SniffedMedia): Int {
            val i = MediaInfo.cached(m.url)
            return when { i == null -> 2; !i.ok -> 3; i.size > 0 -> 0; else -> 1 }
        }
        val order = compareBy<SniffedMedia>(
            { rank(it) },
            { -(MediaInfo.cached(it.url)?.size ?: 0L) },
            { -(MediaInfo.cached(it.url)?.durationSec ?: 0) },
            { it.kind.ordinal }
        )

        fun refreshHeader() {
            val known = shown.mapNotNull { MediaInfo.cached(it.url)?.size?.takeIf { s -> s > 0 } }
            val total = known.sum()
            val hidden = all.count { !visible(it) }
            sub.text = if (shown.isEmpty() && hidden == 0) "" else
                "${shown.size} item(s)" +
                    (if (total > 0) "  \u2022  ${Naming.fmtBytes(total)}" + (if (known.size < shown.size) "+" else "") else "") +
                    (if (hidden > 0) "  \u2022  $hidden unavailable hidden" else "")
            btnAll.text = "Download all (${shown.size})"
            btnAll.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        }

        fun applyFilter() {
            val newShown = all.filter { (filter == null || it.kind == filter) && visible(it) }.sortedWith(order)
            val changed = newShown.map { it.url } != shown.map { it.url }
            shown = newShown
            if (changed) adapter.submit(shown)
            val selectedColor = Color.WHITE
            chips.forEach { (k, tv) ->
                val count = all.count { visible(it) && (k == null || it.kind == k) }
                tv.text = "${labels[k]} $count"
                tv.visibility = if (k != null && count == 0) View.GONE else View.VISIBLE
                val sel = k == filter
                tv.setBackgroundResource(if (sel) R.drawable.bg_chip_sel else R.drawable.bg_tabchip)
                tv.setTextColor(if (sel) selectedColor else primaryTextColor())
            }
            empty.text = if (all.isNotEmpty() && shown.isEmpty()) "No working media links found on this page."
            else "No media found yet.\nPlay a video or audio on the page, then tap the download button again."
            empty.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
            if (all.isEmpty() && SiteExtractors.isYouTube(host)) {
                empty.text = "YouTube videos can't be downloaded in PJ Browser (YouTube's terms don't allow it).\nUse YouTube Premium's offline feature instead."
            }
            list.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
            refreshHeader()
        }

        fun loadSizes(items: List<SniffedMedia>) {
            items.forEach { m ->
                if (MediaInfo.cached(m.url) == null) {
                    scope.launch {
                        sem.withPermit { MediaInfo.load(m, tab.url, ua, CookieManager.getInstance().getCookie(m.url)) }
                        adapter.notifyInfo(m.url)
                        dirty = true
                    }
                }
            }
        }

        fun openSaved(m: SniffedMedia, task: DownloadTask) {
            startInternal(
                Intent(this, PlayerActivity::class.java)
                    .putExtra("uri", task.savedUri).putExtra("kind", task.kind.name).putExtra("title", task.fileName)
            )
        }

        adapter = MediaAdapter(
            shown,
            onPlay = { m, task ->
                if (task != null && task.state == DlState.DONE && task.savedUri != null) openSaved(m, task)
                else startInternal(
                    Intent(this, PlayerActivity::class.java)
                        .putExtra("uri", m.url).putExtra("kind", m.kind.name).putExtra("title", m.name)
                        .putExtra("referer", tab.url).putExtra("ua", ua)
                        .putExtra("cookie", CookieManager.getInstance().getCookie(m.url))
                )
            },
            onAction = { m, task ->
                when (task?.state) {
                    DlState.RUNNING, DlState.QUEUED -> DownloadEngine.pause(task!!.id)
                    DlState.PAUSED, DlState.FAILED -> DownloadEngine.resume(task!!.id)
                    DlState.DONE -> {
                        if (task!!.savedUri != null) openSaved(m, task)
                    }
                    else -> download(m, tab)
                }
            },
            onAudio = { m, task ->
                when (task?.state) {
                    DlState.RUNNING, DlState.QUEUED -> DownloadEngine.pause(task!!.id)
                    DlState.PAUSED, DlState.FAILED -> DownloadEngine.resume(task!!.id)
                    DlState.DONE -> {
                        if (task!!.savedUri != null) openSaved(m, task)
                    }
                    else -> {
                        downloadAudio(m, tab)
                        Toast.makeText(this, "Extracting audio\u2026 (saved to Music / PJ Browser)", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
        scope.launch { DownloadEngine.tasks.collect { adapter.submitTasks(it.filter { t -> !t.temp }) } }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.layoutParams.height = if (all.size > 4) dp(380) else ViewGroup.LayoutParams.WRAP_CONTENT
        chips.forEach { (k, tv) -> tv.setOnClickListener { filter = k; applyFilter() } }
        btnAll.setOnClickListener {
            val todo = shown.filter { DownloadEngine.taskFor(it.url)?.state != DlState.DONE }
            todo.forEach { download(it, tab) }
            announceDownloads(todo.size)
            dialog.dismiss()
        }
        dialog.setOnDismissListener { scope.cancel() }

        applyFilter()
        loadSizes(all)
        // re-sort a few times per second while sizes / link checks arrive (no jumping on every result)
        scope.launch {
            while (true) {
                kotlinx.coroutines.delay(700)
                if (dirty) { dirty = false; applyFilter() }
            }
        }

        // Dailymotion / Vimeo / Facebook / Instagram helpers (public videos only)
        fun runExtractor(html: String?) {
            scope.launch {
                val extra = SiteExtractors.extract(tab.url, tab.title, html)
                val fresh = extra.filter { e -> all.none { it.url == e.url } }
                if (fresh.isNotEmpty()) {
                    all.addAll(0, fresh)
                    all.sortBy { it.kind.ordinal }
                    list.layoutParams.height = if (all.size > 4) dp(380) else ViewGroup.LayoutParams.WRAP_CONTENT
                    applyFilter()
                    loadSizes(fresh)
                }
            }
        }
        if (SiteExtractors.needsHtml(host)) {
            tab.webView.evaluateJavascript("document.documentElement.outerHTML") { raw ->
                val html = try { JSONTokener(raw ?: "null").nextValue() as? String } catch (_: Exception) { null }
                runExtractor(html)
            }
        } else {
            runExtractor(null)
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

    /** Every download a page starts: normal links, files the page built itself (blob:), data: addresses. */
    private fun startWebDownload(tab: Tab, dlUrl: String, ua: String?, cd: String?, mime: String?) {
        when {
            dlUrl.startsWith("blob:") -> WebDownloads.startBlob(this, tab, dlUrl, cd, mime)
            dlUrl.startsWith("data:") -> WebDownloads.saveData(this, dlUrl, cd, mime)
            dlUrl.startsWith("http", ignoreCase = true) -> {
                val name = Naming.sanitize(URLUtil.guessFileName(dlUrl, cd, mime))
                DownloadEngine.enqueue(
                    dlUrl, name, Naming.kindFromMime(mime, name), tab.url, ua ?: tab.webView.settings.userAgentString,
                    CookieManager.getInstance().getCookie(dlUrl)
                )
                announceDownloads(1)
            }
        }
    }

    /**
     * "Please wait 5 seconds ..." download pages open the file in a pop-up from a timer (no tap = "not user initiated").
     * The pop-up goes to a hidden, script-free browser that only watches where it ends up: a file is downloaded, anything else
     * (ads) is dropped.
     */
    private fun sniffPopupDownload(tab: Tab, resultMsg: android.os.Message) {
        val tmp = WebView(this)
        tmp.settings.javaScriptEnabled = false
        tmp.settings.domStorageEnabled = false
        tmp.settings.userAgentString = tab.webView.settings.userAgentString
        var done = false
        val kill = Runnable { if (!done) { done = true; try { tmp.stopLoading(); tmp.destroy() } catch (_: Exception) {} } }
        tmp.setDownloadListener { u, ua, cd, mime, _ ->
            if (!done) { startWebDownload(tab, u, ua, cd, mime); handler.post(kill) }
        }
        tmp.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url.toString()
                if (WebDownloads.looksLikeFile(u)) { startWebDownload(tab, u, null, null, null); handler.post(kill); return true }
                return false   // a redirect: follow it, it may end in a file
            }
        }
        (resultMsg.obj as WebView.WebViewTransport).webView = tmp
        resultMsg.sendToTarget()
        handler.postDelayed(kill, 20000)
    }

    private fun announceDownloads(count: Int) {
        Snackbar.make(container, if (count == 1) "Download started" else "$count downloads started", Snackbar.LENGTH_LONG)
            .setAction("View") { startInternal(Intent(this, DownloadsActivity::class.java)) }
            .show()
    }

    // ------------------------------------------------------------------ fullscreen web video

    private class VideoInfo(val src: String, val posMs: Long, val title: String, val ref: String? = null)

    private fun parseVideoInfo(raw: String?): VideoInfo? {
        return try {
            val str = JSONTokener(raw ?: "null").nextValue() as? String ?: return null
            val o = JSONObject(str)
            VideoInfo(o.optString("src"), (o.optDouble("pos", 0.0) * 1000).toLong(), o.optString("title"))
        } catch (_: Exception) {
            null
        }
    }

    /** Direct MP4 / WebM / HLS links can be played by PJ Player; blob: (protected / MSE) streams cannot. */
    private fun playableByPjPlayer(src: String): Boolean =
        src.startsWith("http", ignoreCase = true) && !src.substringBefore('?').lowercase().endsWith(".mpd")

    private fun openInPjPlayer(tab: Tab, info: VideoInfo, pip: Boolean = false, keepPos: Boolean = false) {
        tab.webView.evaluateJavascript(Scripts.PAUSE_ALL, null)
        internalNav = true
        playerLauncher.launch(
            Intent(this, PlayerActivity::class.java)
                .putExtra("uri", info.src).putExtra("kind", MediaKind.VIDEO.name).putExtra("title", info.title)
                .putExtra("referer", info.ref ?: tab.url).putExtra("ua", tab.webView.settings.userAgentString)
                .putExtra("cookie", CookieManager.getInstance().getCookie(info.src))
                .putExtra("start", if ((Prefs.continueWebPos || keepPos) && info.posMs >= 3000) info.posMs else -1L)
                .putExtra("pip", pip)
        )
    }

    private var lastAdToast = 0L

    private fun notifyAdBlocked() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastAdToast < 3000) return
        lastAdToast = now
        Toast.makeText(this, "Blocked an ad redirect", Toast.LENGTH_SHORT).show()
    }

    private fun showAdBlockDialog(tab: Tab) {
        val host = hostOf(tab.url)
        val site = host.isNotEmpty() && !isHomeUrl(tab.url)
        val allowed = site && AdBlocker.siteAllowed(host)
        val items = arrayListOf("Strong - ads, trackers, pop-ups, overlays", "Light - only well-known ad servers (partly off)", "Off")
        if (site) items.add(if (allowed) "Block ads on $host again" else "Turn off for $host only")
        val checked = when (AdBlocker.mode) { "strong" -> 0; "light" -> 1; else -> 2 }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Ad blocker")
            .setSingleChoiceItems(items.toTypedArray(), checked) { d, i ->
                when (i) {
                    0 -> Prefs.put("adblock_mode", "strong")
                    1 -> Prefs.put("adblock_mode", "light")
                    2 -> Prefs.put("adblock_mode", "off")
                    3 -> if (allowed) AdBlocker.blockSiteAgain(host) else AdBlocker.allowSite(host)
                }
                d.dismiss()
                tabs.forEach { applyTabSettings(it) } // page scripts depend on the level and the allowed sites
                tab.webView.reload()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    // ------------------------------------------------------------------ floating "Play in PJ Player" button

    // ------------------------------------------------------------------ PJ Player inside the web page (replaces the site's player)

    private var inPage: InPagePlayer? = null
    private var inPageUrl: String = ""

    /** The in-page player went full screen (hide the system bars, keep the screen on) or came back into the page. */
    private fun onInPageFull(full: Boolean) {
        if (full) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            WindowInsetsControllerCompat(window, window.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            applyFullscreen()
        }
    }

    /** The browser (not the user) ends the in-page player: tab switch, new page, app paused ... */
    private fun closeInPage(restoreWeb: Boolean) {
        val ip = inPage ?: return
        inPage = null
        ip.close(restoreWeb, byUser = false)
    }

    private fun onVideoRect(tab: Tab, d: JSONObject) {
        if (!Prefs.inPagePlayer || tab !== current || customView != null || tabSwitcher.visibility == View.VISIBLE || omnibox.isOpen) return
        val vw = d.optDouble("vw", 0.0)
        val vh = d.optDouble("vh", 0.0)
        if (vw <= 0 || vh <= 0 || container.width == 0 || container.height == 0) return
        val root = findViewById<View>(R.id.mainUi).parent as ViewGroup
        val cl = IntArray(2); container.getLocationInWindow(cl)
        val rl = IntArray(2); root.getLocationInWindow(rl)
        val ox = (cl[0] - rl[0]).toFloat()
        val oy = (cl[1] - rl[1]).toFloat()
        val sx = container.width / vw
        val sy = container.height / vh
        val x = (d.optDouble("x") * sx + ox).toFloat()
        val y = (d.optDouble("y") * sy + oy).toFloat()
        val w = (d.optDouble("w") * sx).toFloat()
        val h = (d.optDouble("h") * sy).toFloat()
        val moving = d.optBoolean("moving")
        val ip = inPage
        if (ip != null) {
            if (ip.tab !== tab) return
            if (moving) ip.hideForMove() else ip.place(x, y, w, h, oy, oy + container.height)
            return
        }
        if (moving || tab.embedClosedFor == tab.url) return
        val host = hostOf(tab.url)
        if (noPjPlayerHosts.any { host == it || host.endsWith(".$it") }) return
        val i = d.optJSONObject("i") ?: return
        val live = i.optBoolean("live")
        val main = VideoInfo(
            i.optString("src"), if (live) 0L else (i.optDouble("pos", 0.0) * 1000).toLong(),
            i.optString("title"), i.optString("ref").ifBlank { null }
        )
        val pick = pickPjSource(tab, main) ?: bestSniffedStream(tab)?.let { VideoInfo(it.url, main.posMs, main.title, main.ref) } ?: return
        val p = InPagePlayer(
            this, root, tab, pick.src,
            if (pick.posMs > 3000 && (Prefs.continueWebPos || !(i.optBoolean("paused", false)))) pick.posMs else 0L,
            pick.ref ?: tab.url,
            onClosed = { restore, byUser ->
                if (inPage?.tab === tab) inPage = null
                if (restore) {
                    // only when the USER sent it back to the site's player: do not put PJ Player on it again on this page
                    if (byUser) tab.embedClosedFor = tab.url
                    tab.webView.evaluateJavascript("window.__pjEmbedApply&&window.__pjEmbedApply(false)", null)
                }
            },
            onFullscreen = { pos ->
                closeInPage(true)
                openInPjPlayer(tab, VideoInfo(pick.src, pos, pick.title, pick.ref), false, true)
            },
            onFullChanged = { full -> onInPageFull(full) },
            onNeedRect = { reveal -> tab.webView.evaluateJavascript("window.__pjEmbedRefresh&&window.__pjEmbedRefresh($reveal)", null) },
            autoPlay = !(d.optJSONObject("i")?.optBoolean("paused", false) ?: false)
        )
        inPage = p
        inPageUrl = tab.url
        p.place(x, y, w, h, oy, oy + container.height)
        tab.webView.evaluateJavascript("window.__pjEmbedApply&&window.__pjEmbedApply(true)", null)
    }

    private var pjChip: View? = null
    private var pjPlayBtn: View? = null
    private var chipTab: Tab? = null
    private val hideChip = Runnable { pjChip?.let { if (it.visibility == View.VISIBLE) Anim.fadeOut(it, 160) } }

    private fun roundButton(icon: Int, size: Int, color: Int, onClick: () -> Unit): ImageButton = ImageButton(this).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(size / 4), dp(size / 4), dp(size / 4), dp(size / 4))
        background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(color) }
        elevation = dp(8).toFloat()
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size)).apply { topMargin = dp(10) }
        Anim.press(this)
        setOnClickListener { onClick() }
    }

    /** A round play button that appears for a few seconds when a page has a playable video. */
    private fun buildPlayChip() {
        val root = findViewById<View>(R.id.mainUi).parent as ViewGroup
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        // the button always exists; Browser Settings decides whether it is shown (takes effect at once, no restart)
        pjPlayBtn = roundButton(R.drawable.ic_play, 54, 0xF01E6FE8.toInt()) {
            handler.removeCallbacks(hideChip); box.visibility = View.GONE
            current?.let { openVideoInPjPlayer(it, false) }
        }
        box.addView(pjPlayBtn)
        root.addView(
            box, 1,
            android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END
            ).apply { setMargins(0, 0, dp(14), dp(80)) }
        )
        pjChip = box
    }

    private fun playableCount(tab: Tab): Int {
        val sniffed = synchronized(tab.media) { tab.media.values.count { it.kind == MediaKind.VIDEO && playableByPjPlayer(it.url) } }
        val direct = tab.vinfo?.let { android.os.SystemClock.elapsedRealtime() - it.at < 8000 && playableByPjPlayer(it.src) } == true
        return sniffed + (if (direct) 1 else 0)
    }

    private fun updatePlayChip(tab: Tab) {
        val chip = pjChip ?: return
        val host = hostOf(tab.url)
        pjPlayBtn?.visibility = if (Prefs.pjPlayButton) View.VISIBLE else View.GONE
        val n = if (Prefs.pjPlayButton && customView == null && tabSwitcher.visibility != View.VISIBLE &&
            noPjPlayerHosts.none { host == it || host.endsWith(".$it") }
        ) playableCount(tab) else 0
        if (chipTab !== tab) {
            chipTab = tab
            handler.removeCallbacks(hideChip)
            chip.visibility = View.GONE
        }
        if (n == 0) {
            tab.chipSeen = 0
            if (chip.visibility == View.VISIBLE) { handler.removeCallbacks(hideChip); Anim.fadeOut(chip, 140) }
            return
        }
        if (n != tab.chipSeen) { // a new playable video appeared: show the button for a few seconds
            tab.chipSeen = n
            if (chip.visibility != View.VISIBLE) Anim.fadeIn(chip, 220, 0.8f)
            handler.removeCallbacks(hideChip)
            handler.postDelayed(hideChip, 5000)
        }
    }

    private fun openVideoInPjPlayer(tab: Tab, pip: Boolean = false) {
        tab.webView.evaluateJavascript(Scripts.VIDEO_SRC) { raw ->
            val info = pickPjSource(tab, parseVideoInfo(raw)) ?: bestSniffedStream(tab)?.let { VideoInfo(it.url, 0L, tab.title, null) }
            if (info != null) openInPjPlayer(tab, info, pip)
            else Toast.makeText(
                this, "This page's video uses a protected stream that PJ Player can't open. Try the download button or the site's own player.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun downloadAudio(m: SniffedMedia, tab: Tab?) {
        DownloadEngine.enqueue(
            m.url, m.name, MediaKind.AUDIO,
            referer = tab?.url ?: m.pageUrl,
            userAgent = tab?.webView?.settings?.userAgentString,
            cookie = CookieManager.getInstance().getCookie(m.url),
            audioOnly = true
        )
    }

    /** Sites whose players use protected / adaptive streams that the built-in player cannot open. */
    private val noPjPlayerHosts = listOf(
        "youtube.com", "youtu.be", "netflix.com", "primevideo.com", "hotstar.com", "jiocinema.com",
        "disneyplus.com", "hbomax.com", "max.com", "spotify.com", "sonyliv.com", "zee5.com"
    )

    private fun showCustomView(view: View, cb: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            cb.onCustomViewHidden()
            return
        }
        val tab = current
        val host = hostOf(tab?.url)
        if (Prefs.usePjPlayer && tab != null && noPjPlayerHosts.none { host == it || host.endsWith(".$it") }) {
            // Replace the website's full-screen player with PJ Player whenever a playable source can be found
            tab.webView.evaluateJavascript(Scripts.VIDEO_SRC) { raw ->
                val info = pickPjSource(tab, parseVideoInfo(raw))
                if (info != null) {
                    cb.onCustomViewHidden()
                    openInPjPlayer(tab, info)
                } else {
                    displayCustomView(view, cb)
                }
            }
        } else {
            displayCustomView(view, cb)
        }
    }

    /**
     * Where can PJ Player get this video from?
     *  1. a plain file / HLS link on the page itself,
     *  2. the same, but inside an embedded player frame,
     *  3. players that stream through the browser (blob:) - use the stream address the page itself loaded.
     */
    private fun pickPjSource(tab: Tab, main: VideoInfo?): VideoInfo? {
        if (main != null && playableByPjPlayer(main.src)) return main
        val vi = tab.vinfo?.takeIf { android.os.SystemClock.elapsedRealtime() - it.at < 8000 }
        if (vi != null && playableByPjPlayer(vi.src)) {
            return VideoInfo(vi.src, if (vi.live) 0L else freshPos(tab, main, vi.pos), vi.title.ifBlank { tab.title }, vi.ref.takeIf { it.startsWith("http") })
        }
        if (main == null && vi == null) return null // no video element involved
        val s = bestSniffedStream(tab) ?: return null
        val pos = if (vi?.live == true) 0L else freshPos(tab, main, vi?.pos ?: 0.0)
        return VideoInfo(s.url, pos, (vi?.title ?: tab.title).ifBlank { tab.title }, vi?.ref?.takeIf { it.startsWith("http") })
    }

    /** The web page's current position: the video that was just read, else the last "playing" report of any frame, else the report's own. */
    private fun freshPos(tab: Tab, main: VideoInfo?, reported: Double): Long {
        if (main != null && main.posMs > 0) return main.posMs
        if (android.os.SystemClock.elapsedRealtime() - tab.webPosAt < 6000 && tab.webPos > 0) return (tab.webPos * 1000).toLong()
        return (reported * 1000).toLong()
    }

    /** Prefers HLS playlists (the real stream) over plain files (often ads / previews). */
    private fun bestSniffedStream(tab: Tab): SniffedMedia? {
        val vids = tab.media.values.filter { it.kind == MediaKind.VIDEO && playableByPjPlayer(it.url) }
        if (vids.isEmpty()) return null
        val hls = vids.filter { it.url.substringBefore('?').lowercase().endsWith(".m3u8") }
        if (hls.isNotEmpty()) return hls.firstOrNull { Regex("master|index|playlist|main|manifest", RegexOption.IGNORE_CASE).containsMatchIn(it.url) } ?: hls.first()
        return vids.last()
    }

    private fun applyOrientation(w: Int, h: Int) {
        if (customView == null || w <= 0 || h <= 0) return
        requestedOrientation = if (w >= h) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    }

    /** Rotates to landscape or portrait to match the video's shape - also for players inside embedded frames. */
    private fun checkOrientation(tries: Int) {
        if (customView == null) return
        val tab = current
        val vi = tab?.vinfo?.takeIf { it.w > 0 && it.h > 0 && android.os.SystemClock.elapsedRealtime() - it.at < 15000 }
        if (vi != null) {
            applyOrientation(vi.w, vi.h)
            return
        }
        tab?.webView?.evaluateJavascript(Scripts.VIDEO_SIZE) { r ->
            val parts = (r ?: "").trim('"').split("x")
            val w = parts.getOrNull(0)?.toIntOrNull() ?: 0
            val h = parts.getOrNull(1)?.toIntOrNull() ?: 0
            if (w > 0 && h > 0) applyOrientation(w, h)
            else if (tries < 24) handler.postDelayed({ checkOrientation(tries + 1) }, 250)
        }
    }

    private fun displayCustomView(view: View, cb: WebChromeClient.CustomViewCallback) {
        if (customView != null) {
            cb.onCustomViewHidden()
            return
        }
        closeInPage(true)
        customView = view
        pjChip?.visibility = View.GONE
        customViewCallback = cb
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR // follow the phone until the video size is known
        fullscreen.addView(view)
        fullscreen.visibility = View.VISIBLE
        mainUi.visibility = View.GONE
        btnExitFs.visibility = View.GONE
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        checkOrientation(0)
    }

    private var lastTap = 0L

    /**
     * Sends a real touch (trusted by the website) to the visible page at a fractional position.
     * Used when a site ignores the script's synthetic click on its ad "Skip" button.
     */
    private fun nativeTap(tab: Tab, fx: Double, fy: Double, strong: Boolean = false) {
        if (tab !== current || !hasWindowFocus() || fx !in 0.0..1.0 || fy !in 0.0..1.0) return
        val host = Uri.parse(tab.url).host?.lowercase() ?: return
        if (!strong && !SkipRules.allowsNativeTap(host)) return   // arbitrary sites: only for exact ad-player skip buttons (strong match)
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastTap < 1000) return
        lastTap = now
        val target: View = customView ?: tab.webView
        if (target.width <= 0 || target.height <= 0) return
        val x = (fx * target.width).toFloat()
        val y = (fy * target.height).toFloat()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0)
        target.dispatchTouchEvent(down)
        down.recycle()
        handler.postDelayed({
            val t = android.os.SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(t - 60, t, MotionEvent.ACTION_UP, x, y, 0)
            target.dispatchTouchEvent(up)
            up.recycle()
        }, 60)
    }

    private fun hideCustomView() {
        val v = customView ?: return
        fullscreen.removeView(v)
        fullscreen.visibility = View.GONE
        mainUi.visibility = View.VISIBLE
        customViewCallback?.onCustomViewHidden()
        customView = null
        customViewCallback = null
        requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        applyFullscreen()
    }
}

/** Remembers ordinary form fields per site and fills empty ones next time. Passwords, cards and OTPs are skipped. */
private val AUTOFILL = """
(function(){
if(window.__pjaf)return;window.__pjaf=1;
var K='__pj_autofill',skip=/pass|pwd|otp|cvv|cvc|card|\bpin|captcha|account|aadhaar|\bpan|ssn/i;
function load(){try{return JSON.parse(localStorage.getItem(K))||{}}catch(e){return {}}}
function key(el){var k=el.name||el.id;if(!k||el.disabled||el.readOnly)return null;
if(!/^(text|email|tel|url|number|textarea|select-one)$/.test(el.type))return null;
return skip.test(k+' '+el.autocomplete+' '+(el.placeholder||''))||/cc-|one-time/.test(el.autocomplete)?null:k}
function fill(){var d=load();document.querySelectorAll('input,textarea,select').forEach(function(el){
var k=key(el);if(!k||!d[k]||el.__pj)return;
if(el.tagName==='SELECT'?el.selectedIndex>0:el.value)return;
el.__pj=1;el.value=d[k];['input','change'].forEach(function(n){el.dispatchEvent(new Event(n,{bubbles:true}))})})}
document.addEventListener('change',function(e){var el=e.target,k=el&&key(el);if(!k||!e.isTrusted)return;
var d=load();d[k]=el.value;try{localStorage.setItem(K,JSON.stringify(d))}catch(x){}},true);
document.addEventListener('focusin',fill,true);fill();
})();
"""
