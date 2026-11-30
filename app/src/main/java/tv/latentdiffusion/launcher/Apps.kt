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

    /** True when the icon is mostly light, so the duotone flips to keep a dark background. */
    var lightIcon: Boolean? = null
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
    /** 0 themed (one-color icon, or a retro duotone of the real icon), 1 duotone for all, 2 full color. */
    var style = 0
    var tintRing = false
    var overrides: Map<String, Int> = emptyMap()
    val fullColor get() = style == 2
    val styleNames = arrayOf("Themed", "Retro duotone", "Full color", "Letters")

    private fun styleFor(app: AppEntry) = overrides[app.key] ?: style
    private fun tone(accent: Int, sel: Float): Int {
        val base = if (tintRing) Retro.blend(Retro.INK, accent, 0.55f) else Retro.INK
        return Retro.blend(base, accent, sel.coerceIn(0f, 1f))
    }

    /** Just the first letter, in the display font. */
    fun drawLetter(c: Canvas, app: AppEntry, cx: Float, cy: Float, size: Float, color: Int) {
        letterPaint.typeface = Fonts.display
        letterPaint.textSize = size * 0.95f
        letterPaint.color = color
        val fm = letterPaint.fontMetrics
        c.drawText(app.letter, cx, cy - (fm.ascent + fm.descent) / 2f, letterPaint)
    }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG)

    private val clip = android.graphics.Path()

    /** Draws [icon] into a circle of radius [r], clipped round (fixes square/squircle legacy icons). */
    private fun drawIconRound(c: Canvas, icon: Drawable, cx: Float, cy: Float, r: Float, alpha: Float, filter: android.graphics.ColorFilter?) {
        val legacy = icon !is AdaptiveIconDrawable
        val k = if (legacy) r * 1.16f else r
        c.save()
        clip.reset()
        clip.addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
        c.clipPath(clip)
        icon.setBounds((cx - k).toInt(), (cy - k).toInt(), (cx + k).toInt(), (cy + k).toInt())
        icon.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        icon.colorFilter = filter
        icon.draw(c)
        icon.colorFilter = null
        c.restore()
    }

    /**
     * Draws just the app's picture, sized to sit inside a disc of [discR]:
     * themed one-color glyph, a duotone of the real icon, or the full-color icon — all the same size.
     */
    fun drawInside(c: Canvas, app: AppEntry, cx: Float, cy: Float, discR: Float, alpha: Float, accent: Int, sel: Float) {
        val icon = app.icon
        val r = discR * 0.74f
        val s = styleFor(app)
        val light = tone(accent, sel)
        when {
            s == 3 -> drawLetter(c, app, cx, cy, discR * 0.95f, Retro.withAlpha(light, alpha))
            s == 2 && icon != null -> drawIconRound(c, icon, cx, cy, r, alpha, null)
            icon != null && (s == 1 || app.mono == null) ->
                drawIconRound(c, icon, cx, cy, r, alpha, duotoneFilter(app, icon, Retro.CHIP, light))
            else -> draw(c, app, cx, cy, discR * 0.95f, Retro.withAlpha(light, alpha))
        }
    }

    /** Draws an app filling a circle of [radius], in the chosen icon style. */
    fun drawStyled(c: Canvas, app: AppEntry, cx: Float, cy: Float, radius: Float, alpha: Float, accent: Int, sel: Float) {
        val icon = app.icon
        val s = styleFor(app)
        when {
            s == 2 && icon != null -> drawIconRound(c, icon, cx, cy, radius, alpha, null)
            s != 3 && icon != null && (s == 1 || app.mono == null) -> {
                drawDuotone(c, app, icon, cx, cy, radius, alpha, Retro.CHIP, tone(accent, sel))
            }
            s == 3 -> {
                chip.color = Retro.withAlpha(Retro.blend(Retro.CHIP, accent, sel), alpha)
                c.drawCircle(cx, cy, radius, chip)
                drawLetter(c, app, cx, cy, radius * 0.9f, Retro.withAlpha(tone(accent, 0f), alpha))
            }
            else -> {
                chip.color = Retro.withAlpha(Retro.blend(Retro.CHIP, accent, sel), alpha)
                c.drawCircle(cx, cy, radius, chip)
                draw(c, app, cx, cy, radius * 0.9f, Retro.withAlpha(Retro.blend(Retro.INK, Retro.BG, sel), alpha))
            }
        }
    }

    /** The app's real icon remapped to two retro tones (dark chip + cream), so any icon fits the theme. */
    private fun drawDuotone(c: Canvas, app: AppEntry, icon: Drawable, cx: Float, cy: Float, radius: Float, alpha: Float, dark: Int, light: Int) {
        drawIconRound(c, icon, cx, cy, radius, alpha, duotoneFilter(app, icon, dark, light))
    }

    private fun duotoneFilter(app: AppEntry, icon: Drawable, dark: Int, light: Int): android.graphics.ColorFilter {
        val invert = app.lightIcon ?: measureLight(icon).also { app.lightIcon = it }
        val lo = if (invert) light else dark
        val hi = if (invert) dark else light
        fun ch(v: Int, shift: Int) = ((v shr shift) and 255).toFloat()
        val m = android.graphics.ColorMatrix()
        val rows = FloatArray(20)
        for ((row, shift) in listOf(0 to 16, 1 to 8, 2 to 0)) {
            val k = (ch(hi, shift) - ch(lo, shift)) / 255f
            rows[row * 5 + 0] = 0.299f * k
            rows[row * 5 + 1] = 0.587f * k
            rows[row * 5 + 2] = 0.114f * k
            rows[row * 5 + 4] = ch(lo, shift)
        }
        rows[18] = 1f
        m.set(rows)
        return android.graphics.ColorMatrixColorFilter(m)
    }

    private fun measureLight(icon: Drawable): Boolean = try {
        val n = 24
        val b = android.graphics.Bitmap.createBitmap(n, n, android.graphics.Bitmap.Config.ARGB_8888)
        val cv = Canvas(b)
        val old = icon.bounds
        icon.setBounds(0, 0, n, n)
        icon.colorFilter = null
        icon.alpha = 255
        icon.draw(cv)
        icon.bounds = old
        val px = IntArray(n * n)
        b.getPixels(px, 0, n, 0, 0, n, n)
        var sum = 0.0
        var cnt = 0
        for (p in px) {
            if ((p ushr 24) < 128) continue
            sum += 0.299 * ((p shr 16) and 255) + 0.587 * ((p shr 8) and 255) + 0.114 * (p and 255)
            cnt++
        }
        cnt > 0 && sum / cnt > 150.0
    } catch (e: Exception) {
        false
    }

    /** Draws the app's full-color icon filling a circle of [radius]. Returns false if there is none (or the toggle is off). */
    fun drawFull(c: Canvas, app: AppEntry, cx: Float, cy: Float, radius: Float, alpha: Float): Boolean {
        val icon = app.icon
        if (style != 2 || icon == null) return false
        drawIconRound(c, icon, cx, cy, radius, alpha, null)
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
