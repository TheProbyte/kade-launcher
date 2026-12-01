package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** A website added as an app: opens full screen in its own window, with its own icon. */
class WebApp(val id: Int, val name: String, val url: String) {
    val key get() = "web:$id"
}

/** Saved web apps (in the launcher's settings) and their icons (in its files). */
object WebApps {
    fun list(store: Store): List<WebApp> = try {
        val a = JSONArray(store.webAppsJson)
        (0 until a.length()).map { val o = a.getJSONObject(it); WebApp(o.getInt("id"), o.getString("name"), o.getString("url")) }
    } catch (e: Exception) {
        emptyList()
    }

    private fun save(store: Store, apps: List<WebApp>) {
        val a = JSONArray()
        apps.forEach { a.put(JSONObject().put("id", it.id).put("name", it.name).put("url", it.url)) }
        store.webAppsJson = a.toString()
    }

    fun add(store: Store, name: String, url: String): WebApp {
        val apps = list(store)
        val id = (apps.maxOfOrNull { it.id } ?: 0) + 1
        val app = WebApp(id, name, url)
        save(store, apps + app)
        return app
    }

    fun remove(ctx: android.content.Context, store: Store, id: Int) {
        save(store, list(store).filter { it.id != id })
        iconFile(ctx, id).delete()
    }

    fun iconFile(ctx: android.content.Context, id: Int) = File(File(ctx.filesDir, "webicons").apply { mkdirs() }, "$id.png")

    fun saveIcon(ctx: android.content.Context, id: Int, bmp: Bitmap) {
        try { iconFile(ctx, id).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (e: Exception) { }
    }

    fun loadIcon(ctx: android.content.Context, id: Int): Bitmap? {
        val f = iconFile(ctx, id)
        return if (f.exists()) BitmapFactory.decodeFile(f.absolutePath) else null
    }

    fun launchIntent(ctx: android.content.Context, app: WebApp): Intent =
        Intent(ctx, WebAppActivity::class.java)
            .setData(Uri.parse("kadeweb://app/${app.id}"))
            .putExtra(WebAppActivity.EXTRA_URL, app.url)
            .putExtra(WebAppActivity.EXTRA_NAME, app.name)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or Intent.FLAG_ACTIVITY_NO_ANIMATION)
}

/**
 * Reads what a site says about itself as an app (its web app manifest: name and icons), or
 * falls back to the page title and touch icon / favicon. Network work: call off the main thread.
 */
object WebMeta {
    class Info(val name: String?, val icon: Bitmap?, val startUrl: String?)

    fun fetch(pageUrl: String): Info {
        val html = try { getText(pageUrl, 600_000) } catch (e: Exception) { null } ?: return Info(null, iconFrom(listOf(resolve(pageUrl, "/favicon.ico"))), null)
        var name: String? = Regex("<title[^>]*>([^<]{1,120})</title>", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)?.trim()?.let { unescape(it) }
        var startUrl: String? = null
        val icons = ArrayList<Pair<String, Int>>() // url, size
        val links = Regex("<link\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html).map { it.value }.toList()
        fun attr(tag: String, a: String) = Regex("\\b$a\\s*=\\s*[\"']([^\"']*)[\"']", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
        // 1) The web app manifest: the site's own app name and icons.
        links.firstOrNull { (attr(it, "rel") ?: "").lowercase().split(' ').contains("manifest") }?.let { tag ->
            val href = attr(tag, "href") ?: return@let
            val mUrl = resolve(pageUrl, href)
            try {
                val m = JSONObject(getText(mUrl, 200_000))
                (m.optString("short_name").ifBlank { null } ?: m.optString("name").ifBlank { null })?.let { name = it }
                m.optString("start_url").ifBlank { null }?.let { startUrl = resolve(mUrl, it) }
                val arr = m.optJSONArray("icons")
                if (arr != null) for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val src = o.optString("src").ifBlank { null } ?: continue
                    val size = o.optString("sizes").split(' ', 'x', 'X').mapNotNull { it.toIntOrNull() }.maxOrNull() ?: 0
                    icons.add(resolve(mUrl, src) to size)
                }
            } catch (e: Exception) { }
        }
        // 2) Touch icons and page icons.
        for (tag in links) {
            val rel = (attr(tag, "rel") ?: "").lowercase()
            if (!rel.contains("icon")) continue
            val href = attr(tag, "href") ?: continue
            val size = (attr(tag, "sizes") ?: "").split(' ', 'x', 'X').mapNotNull { it.toIntOrNull() }.maxOrNull()
                ?: if (rel.contains("apple-touch")) 180 else 32
            icons.add(resolve(pageUrl, href) to size)
        }
        icons.add(resolve(pageUrl, "/favicon.ico") to 16)
        val ordered = icons.distinctBy { it.first }.sortedByDescending { it.second }.map { it.first }
        return Info(name, iconFrom(ordered), startUrl)
    }

    private fun iconFrom(urls: List<String>): Bitmap? {
        for (u in urls.take(5)) {
            if (u.endsWith(".svg", ignoreCase = true)) continue
            try {
                val bytes = getBytes(u, 2_000_000)
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null && bmp.width >= 16) return bmp
            } catch (e: Exception) { }
        }
        return null
    }

    private fun resolve(base: String, href: String): String = try { URL(URL(base), href).toString() } catch (e: Exception) { href }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) KadeLauncher")
        return c
    }

    private fun getBytes(url: String, max: Int): ByteArray {
        val c = open(url)
        try {
            if (c.responseCode !in 200..299) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16384)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0 || total > max) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }

    private fun getText(url: String, max: Int) = String(getBytes(url, max), Charsets.UTF_8)
}

/**
 * A web app's own window: the site full screen with no browser bar, in its own entry in recents.
 * Links to other sites open in your browser; back goes back within the app.
 */
class WebAppActivity : Activity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    private var home: Uri = Uri.EMPTY

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null) { finish(); return }
        val name = intent.getStringExtra(EXTRA_NAME) ?: ""
        home = Uri.parse(url)
        window.setDecorFitsSystemWindows(false)
        setTaskDescription(ActivityManager.TaskDescription.Builder().setLabel(name).setPrimaryColor(Retro.BG).build())

        web = WebView(this)
        web.setBackgroundColor(Retro.BG)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportZoom(false)
            // Sites treat the app view like a real browser (some refuse "embedded" views).
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val u = request.url
                if (u.scheme == "http" || u.scheme == "https") {
                    // Same site, redirects and script-driven hops (sign-in with Google/Apple, payments)
                    // stay in the app so they can come back; only links you tap to another site leave.
                    if (sameSite(u) || request.isRedirect || !request.hasGesture()) return false
                    openOutside(u)
                    return true
                }
                openOutside(u) // tel:, mailto:, intent:, app links…
                return true
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
                // Only the web app's own site, and only if the launcher itself has location permission.
                val ok = Uri.parse(origin).host?.let { h -> h == home.host || h.endsWith(".${home.host}") } == true
                callback.invoke(origin, ok, false)
            }

            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                return try {
                    startActivityForResult(params.createIntent(), REQ_FILE)
                    true
                } catch (e: Exception) {
                    fileCallback = null
                    false
                }
            }
        }
        web.setDownloadListener { dl, _, _, _, _ -> openOutside(Uri.parse(dl)) }

        val root = FrameLayout(this)
        root.setBackgroundColor(Retro.BG)
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.setOnApplyWindowInsetsListener { v, insets ->
            val b = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsets.CONSUMED
        }
        setContentView(root)

        if (savedInstanceState != null) web.restoreState(savedInstanceState) else web.loadUrl(url)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            if (web.canGoBack()) web.goBack() else moveTaskToBack(true)
        }
    }

    /** The same site (or one of its subdomains) stays in the app; anything else goes to the browser. */
    private fun sameSite(u: Uri): Boolean {
        val h = u.host ?: return false
        val base = home.host ?: return false
        return h == base || h.endsWith(".$base") || base.endsWith(".$h")
    }

    private fun openOutside(u: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, u).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
    }

    @Deprecated("Activity result API is fine for one file picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::web.isInitialized) web.saveState(outState)
    }

    override fun onPause() {
        super.onPause()
        if (::web.isInitialized) web.onPause()
        CookieManager.getInstance().flush()
    }

    override fun onResume() {
        super.onResume()
        if (::web.isInitialized) web.onResume()
    }

    override fun onDestroy() {
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_NAME = "name"
        private const val REQ_FILE = 71
    }
}
