package tv.latentdiffusion.launcher

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import java.time.LocalDate

/**
 * Your Daily Portrait app, as far as the home screen needs it: is today's pic in yet? It asks the
 * app's little read-only status (never any photos) and is told the moment a pic is saved or the
 * day is skipped. Everything here quietly does nothing when Daily Portrait isn't installed (or is
 * an older version without the status).
 */
class DailyPortrait(ctx: Context, private val onChange: () -> Unit) {

    class Today(val day: LocalDate, val taken: Boolean, val skipped: Boolean, val dayNumber: Long) {
        /** Taken or skipped: nothing left to nudge about. */
        val done get() = taken || skipped
    }

    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private var watching = false
    @Volatile private var asking = false

    /** Today's status, or null when it isn't known (not installed, or yesterday's answer). */
    var today: Today? = null
        private set
        get() = field?.takeIf { it.day == LocalDate.now() }

    private val observer = object : ContentObserver(main) {
        override fun onChange(selfChange: Boolean) = refresh()
    }

    /** Asks again (on the way home, at midnight, or when the app says something changed). */
    fun refresh() {
        if (asking) return
        asking = true
        Thread {
            val t = query()
            main.post {
                asking = false
                today = t
                if (t != null) watch()
                onChange()
            }
        }.start()
    }

    private fun query(): Today? = try {
        app.contentResolver.query(URI, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) null else Today(
                LocalDate.parse(c.getString(c.getColumnIndexOrThrow("day"))),
                c.getInt(c.getColumnIndexOrThrow("taken")) == 1,
                c.getInt(c.getColumnIndexOrThrow("skipped")) == 1,
                c.getLong(c.getColumnIndexOrThrow("day_number")),
            )
        }
    } catch (e: Exception) { null }

    private fun watch() {
        if (watching) return
        try {
            app.contentResolver.registerContentObserver(URI, false, observer)
            watching = true
        } catch (e: Exception) { }
    }

    /** Opens Daily Portrait straight to its camera. False if it isn't there. */
    fun openCamera(from: Context): Boolean = try {
        from.startActivity(Intent(ACTION_CAMERA).setClassName(PKG, ACTIVITY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        true
    } catch (e: Exception) { false }

    companion object {
        const val PKG = "com.latentdiffusion.dailyportrait"
        private const val ACTIVITY = "com.theprobyte.picsofselfdaily.MainActivity"
        private const val ACTION_CAMERA = "com.theprobyte.picsofselfdaily.OPEN_CAMERA"
        private val URI: Uri = Uri.parse("content://com.latentdiffusion.dailyportrait.today/today")

        /** "Remind me when I come home" choices: hour of the day it starts (0 = off). */
        val NUDGE_NAMES = arrayOf("Off", "After noon", "After 6 pm", "After 9 pm")
        val NUDGE_HOURS = intArrayOf(0, 12, 18, 21)
    }
}
