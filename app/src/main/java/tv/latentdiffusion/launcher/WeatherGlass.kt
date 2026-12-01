package tv.latentdiffusion.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import java.util.Random
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Weather on the glass: when it's raining, drops sit on the screen and bend the photo behind them
 * (upside down and shrunk, like real drops); now and then one runs down, picking up the small ones
 * and leaving a trail. Fog adds a soft haze and a clear sunset a warm glow from below.
 *
 * Nothing animates while the drops are still: the screen only redraws while one is running.
 */
class WeatherGlass(private val d: Float) {

    enum class Kind { NONE, DRIZZLE, RAIN, STORM, FOG }

    /** How the weather looks (from Settings): amount 0..1, size/runs/shine/fog/glow 0..2. */
    data class Style(
        val amount: Float = 0.5f, val size: Int = 1, val runs: Int = 1, val trails: Boolean = true,
        val shine: Int = 1, val fog: Int = 1, val glow: Int = 1,
    ) {
        companion object {
            fun from(s: Store) = Style(
                s.rainAmount.coerceIn(0, 100) / 100f, s.rainSize.coerceIn(0, 2), s.rainRuns.coerceIn(0, 2), s.rainTrails,
                s.rainShine.coerceIn(0, 2), s.fogLevel.coerceIn(0, 2), s.sunsetGlow.coerceIn(0, 2),
            )
        }
    }

    var style = Style()

    private class Drop(var x: Float, var y: Float, var r: Float, val born: Long) {
        var vy = 0f
        var sliding = false
        var trailY = 0f
        var wob = 0f
        var gone = false
    }

    private val drops = ArrayList<Drop>()
    private var kind = Kind.NONE
    private var w = 0
    private var h = 0
    private val rnd = Random()
    private var nextRunAt = 0L
    private var lastStep = 0L

    private val lens = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val m = Matrix()
    private val oval = RectF()
    private var shader: BitmapShader? = null
    private var shaderFor: Bitmap? = null
    private val haze = Paint()
    private var hazeKey = ""

    val raining get() = kind == Kind.DRIZZLE || kind == Kind.RAIN || kind == Kind.STORM

    private var laidOutFor: Style? = null

    /** Sets the weather (and screen size); a change (or a new amount or drop size) starts fresh. */
    fun setup(k: Kind, width: Int, height: Int, now: Long) {
        val st = style
        val same = laidOutFor?.let { it.amount == st.amount && it.size == st.size } ?: false
        if (k == kind && width == w && height == h && same) return
        laidOutFor = st
        kind = k
        w = width
        h = height
        drops.clear()
        lastStep = 0L
        if (raining && w > 0 && h > 0) {
            repeat(target()) { drops.add(bead(now - FADE_MS)) }
            nextRunAt = now + 1200L
        }
    }

    private fun target(): Int {
        val base = when (kind) {
            Kind.DRIZZLE -> 28
            Kind.RAIN -> 52
            Kind.STORM -> 76
            else -> 0
        }
        return (base * (0.25f + 1.5f * style.amount)).toInt()
    }

    private fun gap(): Long {
        val base = when (kind) {
            Kind.DRIZZLE -> 5000L + rnd.nextInt(5000)
            Kind.RAIN -> 2200L + rnd.nextInt(3000)
            else -> 900L + rnd.nextInt(1600)
        }
        return (base * RUN_GAP[style.runs.coerceIn(0, 2)]).toLong()
    }

    private val sizeK get() = SIZE[style.size.coerceIn(0, 2)]

    /** A new still drop somewhere: mostly small, a few big ones. */
    private fun bead(now: Long): Drop {
        val u = rnd.nextFloat()
        val r = (1.3f + 4.4f * u * u * u) * d * sizeK
        return Drop(rnd.nextFloat() * w, rnd.nextFloat() * h, r, now)
    }

    /** How long until something next moves (for waking the screen just in time). */
    fun msUntilNext(now: Long): Long = max(16L, nextRunAt - now)

    /** Moves running drops along; true while anything is moving (keep redrawing). */
    fun step(now: Long): Boolean {
        if (!raining || w == 0) return false
        val dt = if (lastStep == 0L) 1f / 60f else ((now - lastStep) / 1000f).coerceIn(0f, 0.05f)
        lastStep = now
        var running = false
        var fading = false
        for (dr in drops) {
            if (now - dr.born < FADE_MS) fading = true
            if (dr.sliding) running = true
        }
        if (!running && now >= nextRunAt) {
            startRun(now)
            running = true
        }
        if (running) {
            val n = drops.size
            for (i in 0 until n) {
                val dr = drops[i]
                if (!dr.sliding || dr.gone) continue
                // Heavier drops run faster; each wobbles a little side to side.
                val top = (280f + 60f * dr.r / d) * d
                dr.vy = min(dr.vy + 700f * d * dt, top)
                dr.y += dr.vy * dt
                dr.x += sin(dr.wob + dr.y / (26f * d)) * 0.35f * d
                // Picks up the small drops it runs into.
                for (j in 0 until n) {
                    val o = drops[j]
                    if (o === dr || o.gone || o.sliding) continue
                    if (hypot(o.x - dr.x, o.y - dr.y) < dr.r + o.r * 0.7f) {
                        dr.r = min(7f * d * sizeK, sqrt(dr.r * dr.r + o.r * o.r * 0.55f))
                        o.gone = true
                    }
                }
                // ...and leaves a trail of tiny ones, getting smaller as it goes.
                if (dr.y - dr.trailY > 15f * d) {
                    dr.trailY = dr.y
                    if (style.trails && rnd.nextFloat() < 0.6f) {
                        drops.add(Drop(dr.x + (rnd.nextFloat() - 0.5f) * 1.5f * d, dr.y - dr.r * 1.4f, (0.8f + rnd.nextFloat() * 0.8f) * d, now - FADE_MS))
                    }
                    dr.r *= 0.982f
                }
                if (dr.y - dr.r > h) dr.gone = true
                else if (dr.r < 2.2f * d * sizeK) { dr.sliding = false; dr.vy = 0f }
            }
            drops.removeAll { it.gone }
            if (drops.none { it.sliding }) {
                nextRunAt = now + gap()
                // New drops land (fading in), and the oldest tiny ones dry up.
                var add = 1 + rnd.nextInt(3)
                while (add-- > 0 && drops.size < target()) drops.add(bead(now))
                while (drops.size > target() + 26) {
                    val i = drops.indexOfFirst { it.r < 1.8f * d }
                    if (i < 0) break
                    drops.removeAt(i)
                }
            }
        }
        if (!running && !fading) lastStep = 0L
        return running || fading
    }

    private fun startRun(now: Long) {
        // A big drop in the upper part of the screen gives way, or a fresh one lands and runs.
        var pick: Drop? = null
        var best = 0f
        for (dr in drops) {
            if (dr.sliding || dr.y > h * 0.7f || dr.r < 3.2f * d * sizeK) continue
            val score = dr.r + rnd.nextFloat() * 2f * d
            if (score > best) { best = score; pick = dr }
        }
        val dr = pick ?: Drop(rnd.nextFloat() * w, rnd.nextFloat() * h * 0.45f, (3.8f + rnd.nextFloat() * 1.6f) * d * sizeK, now - FADE_MS).also { drops.add(it) }
        dr.sliding = true
        dr.vy = 0f
        dr.trailY = dr.y
        dr.wob = rnd.nextFloat() * 6.28f
    }

    /**
     * Draws the drops. [photoM] maps the photo onto the screen exactly as the wallpaper shows it;
     * [dim] is the photo's dim, so the view through each drop matches around it.
     */
    fun draw(c: Canvas, photo: Bitmap, photoM: Matrix, dim: Float, now: Long) {
        if (drops.isEmpty()) return
        if (shaderFor !== photo) {
            shader = BitmapShader(photo, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shaderFor = photo
        }
        val sh = shader ?: return
        for (dr in drops) {
            val fade = ((now - dr.born) / FADE_MS.toFloat()).coerceIn(0f, 1f)
            val r = dr.r * (0.55f + 0.45f * fade)
            // Running drops stretch a little, more the faster they go.
            val stretch = if (dr.sliding) 1f + min(0.4f, dr.vy / (800f * d)) else 1f
            oval.set(dr.x - r, dr.y - r * stretch * 1.15f, dr.x + r, dr.y + r)
            // The scene through a drop: what's around it, shrunk and upside down.
            m.set(photoM)
            m.postTranslate(-dr.x, -dr.y)
            m.postScale(-0.42f, -0.42f)
            m.postTranslate(dr.x, dr.y)
            sh.setLocalMatrix(m)
            lens.shader = sh
            lens.alpha = (255 * fade).toInt()
            c.drawOval(oval, lens)
            // The same dim as the photo around it, a touch lighter (drops catch the light).
            val sh2 = style.shine.coerceIn(0, 2)
            fill.color = Retro.withAlpha(Retro.BG, dim * SHINE_DIM[sh2] * fade)
            c.drawOval(oval, fill)
            // A soft dark edge and a small bright glint.
            rim.strokeWidth = max(0.7f * d, r * 0.24f)
            rim.color = Retro.withAlpha(Retro.BG, 0.32f * fade)
            c.drawOval(oval, rim)
            if (r > 1.7f * d) {
                fill.color = Retro.withAlpha(Color.WHITE, SHINE_GLINT[sh2] * fade)
                c.drawCircle(dr.x - r * 0.34f, dr.y - r * 0.38f * stretch, max(0.55f * d, r * 0.2f), fill)
            }
        }
        lens.shader = null
    }

    /** Fog: a soft haze rising from below. A clear sunset: a warm glow from the bottom. */
    fun drawAtmosphere(c: Canvas, fog: Boolean, glowIn: Float) {
        val glow = glowIn * GLOW[style.glow.coerceIn(0, 2)]
        if (w == 0 || (!fog && glow < 0.02f)) return
        val fk = FOG[style.fog.coerceIn(0, 2)]
        val key = "$fog|${(glow * 20).toInt()}|$w|$h|$fk"
        if (key != hazeKey) {
            hazeKey = key
            haze.shader = if (fog) {
                LinearGradient(0f, h * 0.15f, 0f, h.toFloat(),
                    intArrayOf(Color.TRANSPARENT, Retro.withAlpha(0xFFC9C3B8.toInt(), 0.13f * fk), Retro.withAlpha(0xFFC9C3B8.toInt(), min(0.6f, 0.24f * fk))),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            } else {
                val g = (glow * 20).toInt() / 20f
                LinearGradient(0f, h.toFloat(), 0f, h * 0.42f,
                    intArrayOf(Retro.withAlpha(Retro.RETRO_RING[0], min(0.45f, 0.2f * g)), Retro.withAlpha(Retro.RETRO_RING[1], min(0.2f, 0.07f * g)), Color.TRANSPARENT),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            }
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), haze)
    }

    companion object {
        private const val FADE_MS = 700L
        private val SIZE = floatArrayOf(0.7f, 1f, 1.4f)
        private val RUN_GAP = floatArrayOf(2.2f, 1f, 0.45f)
        private val SHINE_DIM = floatArrayOf(0.95f, 0.78f, 0.55f)
        private val SHINE_GLINT = floatArrayOf(0.3f, 0.5f, 0.78f)
        private val FOG = floatArrayOf(0.6f, 1f, 1.7f)
        private val GLOW = floatArrayOf(0f, 1f, 1.7f)

        fun kindFor(code: Int) = when (code) {
            45, 48 -> Kind.FOG
            51, 53, 55, 56, 57 -> Kind.DRIZZLE
            61, 63, 66, 80 -> Kind.RAIN
            65, 67, 81, 82, 95, 96, 99 -> Kind.STORM
            else -> Kind.NONE
        }
    }
}
