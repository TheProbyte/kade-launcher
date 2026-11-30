package tv.latentdiffusion.launcher

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherApps
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Process
import android.os.UserHandle
import android.widget.Toast

class AppEntry(
    val key: String,
    val label: String,
    val component: ComponentName,
    val user: UserHandle,
    /** The app's themed (monochrome) icon layer, if it ships one. */
    val mono: Drawable?,
    /** The app's normal full-color icon. */
    val icon: Drawable?,
) {
    val letter: String = label.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?"
}

class AppRepo(private val ctx: Context) {
    private val launcherApps = ctx.getSystemService(LauncherApps::class.java)
    private val byKey = HashMap<String, AppEntry>()

    var apps: List<AppEntry> = emptyList()
        private set

    fun reload() {
        val user = Process.myUserHandle()
        val raw = try {
            launcherApps.getActivityList(null, user)
        } catch (e: Exception) {
            emptyList()
        }
        val list = raw
            .filter { it.componentName.packageName != ctx.packageName }
            .map { info ->
                val icon = try { info.getIcon(0) } catch (e: Exception) { null }
                val mono = (icon as? AdaptiveIconDrawable)?.monochrome?.mutate()
                AppEntry(info.componentName.flattenToString(), info.label.toString(), info.componentName, user, mono, icon?.mutate())
            }
            .sortedBy { it.label.lowercase() }
        apps = list
        byKey.clear()
        list.forEach { byKey[it.key] = it }
    }

    fun get(key: String?): AppEntry? = if (key == null) null else byKey[key]

    fun launch(app: AppEntry, bounds: Rect?, opts: Bundle?) {
        try {
            launcherApps.startMainActivity(app.component, app.user, bounds, opts)
        } catch (e: Exception) {
            Toast.makeText(ctx, "Couldn't open ${app.label}", Toast.LENGTH_SHORT).show()
        }
    }
}

/** Draws an app as a single-color glyph: its themed icon, or its first letter in Fraunces. */
object Glyph {
    /** Settings toggle: draw apps with their real full-color icons instead. */
    var fullColor = false

    /** Draws the app's full-color icon filling a circle of [radius]. Returns false if there is none (or the toggle is off). */
    fun drawFull(c: Canvas, app: AppEntry, cx: Float, cy: Float, radius: Float, alpha: Float): Boolean {
        val icon = app.icon
        if (!fullColor || icon == null) return false
        icon.setBounds((cx - radius).toInt(), (cy - radius).toInt(), (cx + radius).toInt(), (cy + radius).toInt())
        icon.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        icon.colorFilter = null
        icon.draw(c)
        return true
    }

    private val letterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    fun draw(c: Canvas, app: AppEntry, cx: Float, cy: Float, size: Float, color: Int) {
        val mono = app.mono
        if (mono != null) {
            // Monochrome layers are drawn on a 108-unit canvas with the glyph in the middle ~60%.
            val half = size * 0.85f
            mono.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
            mono.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            mono.draw(c)
        } else {
            letterPaint.typeface = Fonts.display
            letterPaint.textSize = size * 0.95f
            letterPaint.color = color
            val fm = letterPaint.fontMetrics
            c.drawText(app.letter, cx, cy - (fm.ascent + fm.descent) / 2f, letterPaint)
        }
    }
}
