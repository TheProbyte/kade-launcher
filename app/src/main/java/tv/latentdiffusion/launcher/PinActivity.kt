package tv.latentdiffusion.launcher

import android.app.Activity
import android.content.pm.LauncherApps
import android.os.Bundle
import android.widget.Toast

/**
 * Chrome (and other apps) ask the home screen to "pin" a shortcut when you add something to it,
 * like a website that can't install as a full app. This accepts it, so it shows up in search and
 * can go in any slot, quick spot or folder like an app.
 */
class PinActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val launcherApps = getSystemService(LauncherApps::class.java)
        val req = try { launcherApps?.getPinItemRequest(intent) } catch (e: Exception) { null }
        if (req == null || !req.isValid || req.requestType != LauncherApps.PinItemRequest.REQUEST_TYPE_SHORTCUT) {
            finish()
            return
        }
        val label = req.shortcutInfo?.shortLabel?.toString() ?: "it"
        val ok = try { req.accept() } catch (e: Exception) { false }
        Toast.makeText(
            this,
            if (ok) "Added “$label”. Swipe up to find it, or put it in a slot." else "Couldn't add “$label”.",
            Toast.LENGTH_LONG,
        ).show()
        finish()
    }
}
