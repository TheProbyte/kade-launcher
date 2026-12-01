package tv.latentdiffusion.launcher

import android.app.PendingIntent
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks this repo's GitHub Releases for a newer build, downloads it, and installs it over itself.
 * The first update asks you to confirm; after that Android lets the launcher update itself quietly.
 * Needs the repo's releases to be readable without signing in (a public repo).
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/TheProbyte/kade-launcher/releases/latest"
    private const val EVERY_MS = 3L * 60 * 60 * 1000

    @Volatile private var busy = false
    /** An update downloaded in the background, waiting until you leave the home screen to install. */
    @Volatile private var pending: File? = null

    /** Installs a waiting update. Called when the launcher goes to the background (an app opens, the screen turns off). */
    fun installPending(ctx: Context) {
        val f = pending ?: return
        pending = null
        if (f.exists()) install(ctx.applicationContext, f, null)
    }

    fun versionName(ctx: Context): String =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "?"

    private fun versionCode(ctx: Context): Long =
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    /** [report] gets a short status line (only when the user asked). */
    fun check(ctx: Context, force: Boolean, report: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        val prefs = app.getSharedPreferences("kade_launcher", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && now - prefs.getLong("last_update_check", 0L) < EVERY_MS) return
        if (busy) return
        busy = true
        prefs.edit().putLong("last_update_check", now).apply()
        val main = Handler(Looper.getMainLooper())
        report?.invoke("Checking…")
        Thread {
            try {
                val json = JSONObject(get(LATEST))
                val remote = json.optString("tag_name").substringAfter("build-").toLongOrNull() ?: 0L
                if (remote <= versionCode(app)) {
                    main.post { report?.invoke("You're on the latest version.") }
                } else {
                    val assets = json.getJSONArray("assets")
                    var url: String? = null
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
                    }
                    if (url == null) throw IllegalStateException("no apk")
                    main.post { report?.invoke("Downloading 0.1.$remote…") }
                    val file = File(app.cacheDir, "update.apk")
                    download(url, file)
                    // Asked for: install now. Found on its own: wait until the home screen isn't showing,
                    // so the launcher never restarts while you're using it.
                    main.post { if (report != null) install(app, file, report) else pending = file }
                }
            } catch (e: Exception) {
                main.post { report?.invoke("Couldn't reach the updates page.") }
            } finally {
                busy = false
            }
        }.start()
    }

    private fun open(url: String): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.setRequestProperty("User-Agent", "KadeLauncher")
        c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
        c.connectTimeout = 15000
        c.readTimeout = 30000
        c.instanceFollowRedirects = true
        return c
    }

    private fun get(url: String): String {
        val c = open(url)
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    private fun download(url: String, to: File) {
        var c = open(url)
        // Follow GitHub's redirect to its file host by hand, in case the hop isn't followed.
        var hops = 0
        while (c.responseCode in 300..399 && hops < 5) {
            val next = c.getHeaderField("Location") ?: break
            c.disconnect()
            c = open(next)
            hops++
        }
        try {
            if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }

    private fun install(ctx: Context, apk: File, report: ((String) -> Unit)?) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            // In the background (nobody asked just now): keep it waiting rather than pop a settings screen up.
            if (report == null) { pending = apk; return }
            report.invoke("Allow Bloom to install updates, then check again.")
            val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try { ctx.startActivity(i) } catch (e: Exception) { }
            return
        }
        try {
            val installer = ctx.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) {
                params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("update.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = Intent(ctx, InstallReceiver::class.java)
                val pending = PendingIntent.getBroadcast(
                    ctx, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
                )
                session.commit(pending.intentSender)
            }
            report?.invoke("Installing… the launcher will restart.")
        } catch (e: Exception) {
            report?.invoke("Update failed to install.")
        }
    }

    /** Paints the home-screen wallpaper the launcher's background color, so going home doesn't flash the old one. */
    /**
     * Makes the system (home) wallpaper an exact copy of the home screen's background. Android
     * shows the wallpaper while it animates an app closing, so the app shrinks over your photo
     * and the home screen appears on top with nothing changing underneath.
     */
    fun matchWallpaper(ctx: Context, photo: Bitmap?, mode: Int, done: ((Boolean, Int) -> Unit)? = null) {
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val bounds = try {
            ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        } catch (e: Exception) {
            null
        }
        val w = bounds?.width() ?: ctx.resources.displayMetrics.widthPixels
        val h = bounds?.height() ?: ctx.resources.displayMetrics.heightPixels
        Thread {
            val id = try {
                val bmp = HomeBackdrop.render(photo, mode, w, h)
                val wm = WallpaperManager.getInstance(app)
                try { wm.suggestDesiredDimensions(w, h) } catch (e: Exception) { }
                wm.setBitmap(bmp, null, true, WallpaperManager.FLAG_SYSTEM)
            } catch (e: Exception) {
                0
            }
            main.post { done?.invoke(id > 0, id) }
        }.start()
    }
}

class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { context.startActivity(confirm) } catch (e: Exception) { }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unknown error"
                Toast.makeText(context, "Update didn't install: $msg", Toast.LENGTH_LONG).show()
            }
        }
    }
}
