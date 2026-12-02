package tv.latentdiffusion.launcher

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Keeps Vault (the password manager, which has no internet on purpose) up to date for it. Every few
 * hours Bloom looks at Vault's public releases; a newer Vault is downloaded in the background and
 * installed the next time the home screen is showing, so it never happens while you're in Vault.
 * Before installing, Bloom checks the download is Vault, newer, and signed with the same key as the
 * Vault on the phone (Android checks that too, and refuses anything else). The first time, Android
 * asks you to confirm (Bloom isn't yet the app that installed Vault); after that it's quiet.
 */
object VaultUpdates {
    const val PKG = "com.theprobyte.vault"
    private const val LATEST = "https://api.github.com/repos/TheProbyte/vault/releases/latest"
    private const val EVERY_MS = 3L * 60 * 60 * 1000

    @Volatile private var busy = false
    /** A checked Vault update, waiting for the home screen to show. */
    @Volatile private var waiting: File? = null

    /** Vault's build number, or null when it isn't on this phone. */
    fun installedBuild(ctx: Context): Long? = try {
        ctx.packageManager.getPackageInfo(PKG, 0).longVersionCode
    } catch (e: Exception) {
        null
    }

    /** Every few hours, when Vault is installed and the setting is on: look for a newer Vault and fetch it. */
    fun check(ctx: Context, store: Store) {
        val app = ctx.applicationContext
        if (!store.vaultUpdates) return
        val have = installedBuild(app) ?: return
        val now = System.currentTimeMillis()
        if (busy || waiting != null || now - store.vaultCheckedAt < EVERY_MS) return
        busy = true
        store.vaultCheckedAt = now
        val main = Handler(Looper.getMainLooper())
        Thread {
            try {
                val json = JSONObject(get(LATEST))
                val remote = json.optString("tag_name").substringAfter("build-").toLongOrNull() ?: 0L
                if (remote > have) {
                    val assets = json.getJSONArray("assets")
                    var url: String? = null
                    for (i in 0 until assets.length()) {
                        val a = assets.getJSONObject(i)
                        if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
                    }
                    if (url != null) {
                        val f = File(app.cacheDir, "vault-update.apk")
                        download(url, f)
                        if (fits(app, f)) main.post { waiting = f } else f.delete()
                    }
                }
            } catch (e: Exception) {
            } finally {
                busy = false
            }
        }.start()
    }

    /** The home screen is showing (so Vault isn't): install a downloaded Vault update now. */
    fun installWaiting(ctx: Context, store: Store) {
        val f = waiting ?: return
        if (!store.vaultUpdates) return
        val app = ctx.applicationContext
        // Not allowed to install apps yet: keep it for later rather than pop a settings screen up.
        if (!app.packageManager.canRequestPackageInstalls()) return
        waiting = null
        if (!f.exists() || !fits(app, f)) { f.delete(); return }
        try {
            val installer = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(PKG)
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                session.openWrite("vault.apk", 0, f.length()).use { out ->
                    f.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val status = Intent(app, InstallReceiver::class.java).putExtra(InstallReceiver.EXTRA_APP, "Vault")
                val pending = PendingIntent.getBroadcast(app, id, status, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
                session.commit(pending.intentSender)
            }
        } catch (e: Exception) {
        } finally {
            f.delete()
        }
    }

    /** The download is Vault, newer than the one on the phone, and signed with the same key. */
    private fun fits(ctx: Context, apk: File): Boolean = try {
        val pm = ctx.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val incoming: PackageInfo? = pm.getPackageArchiveInfo(apk.path, flags)
        val installed = pm.getPackageInfo(PKG, flags)
        val a = incoming?.signingInfo?.apkContentsSigners?.toSet()
        val b = installed.signingInfo?.apkContentsSigners?.toSet()
        incoming != null && incoming.packageName == PKG && incoming.longVersionCode > installed.longVersionCode &&
            !a.isNullOrEmpty() && a == b
    } catch (e: Exception) {
        false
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
}
