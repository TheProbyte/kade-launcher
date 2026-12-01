package tv.latentdiffusion.launcher

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.View
import tv.latentdiffusion.launcher.HomeWidgets.Piece
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/**
 * Draws your own home screen layout: every piece at its spot and size, in its own style, with the
 * small animations (popping in when added, shrinking away when removed, lifting while dragged).
 * Each piece lays itself out at its own natural size and is then scaled into place, so it looks
 * the same at any size.
 */
class HomePieces(private val view: View, private val env: Env) {

    interface Env {
        val store: Store
        val glance: Glance
        val glucose: Glucose
        fun countdown(): Countdowns.Line?
        fun verse(): String?
        fun verseRef(): String?
        fun showWeather(): Boolean
        fun showBattery(): Boolean
        fun showMusic(): Boolean
        fun glucoseOn(): Boolean
        fun glucoseColor(v: Int?): Int
        fun glassPanel(c: Canvas, r: RectF, rad: Float, a: Float)
        /** How much shade the photo needs behind [r] (screen coordinates); 0 for none. */
        fun shadeFor(uid: Int, r: RectF): Float
        fun drawShade(c: Canvas, s: Float, r: RectF)
        fun subjectOverClock(c: Canvas, a: Float, top: Float, bottom: Float)
        fun snapshotting(): Boolean
        fun redrawIn(ms: Long)
        fun layoutChanged()
    }

    /** What we know about one piece while it's on screen. */
    class Live {
        /** Where it is (screen), before any animation. */
        val box = RectF()
        /** Its own size at scale 1 (px). */
        var nw = 0f
        var nh = 0f
        /** Nothing to show right now (it's just a placeholder while editing). */
        var empty = false
        val appear = Spring(1f, 260f, 0.62f)
        val lift = Spring(0f, 520f, 0.72f)
        var removing = false
        /** Music + countdown: which one is up now. */
        var showsMusic = false
        var day: java.time.LocalDate? = null
        var lay: StaticLayout? = null
        var layKey = ""
    }

    private val d = view.resources.displayMetrics.density
    val padX get() = 32f * d
    val topY get() = 84f * d
    private val live = HashMap<Int, Live>()
    fun live(uid: Int): Live = live.getOrPut(uid) { Live() }
    fun liveOrNull(uid: Int): Live? = live[uid]

    /** The layout being drawn (null: the built-in one). */
    var pieces: MutableList<Piece>? = null
        private set
    /** Editing: empty pieces show what they are, so you can still grab them. */
    var editing = false
    /** The piece being dragged (its subject cut-out is skipped while it moves). */
    var draggingUid = -1
    /** A glucose number is urgently low (the host keeps redrawing for the pulse). */
    var urgent = false
        private set

    private val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.16f }
    private val versePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fm = Paint.FontMetrics()
    private val tmp = RectF()
    private val back = RectF()
    private val drop = Path()
    private val arc = RectF()
    private val bars = floatArrayOf(0.55f, 1f, 0.75f)
    private var italic: Typeface? = null
    private var italicOf: Typeface? = null
    private var frameNow = 0L

    private fun italicDisplay(): Typeface {
        if (italicOf !== Fonts.display || italic == null) {
            italicOf = Fonts.display
            italic = Typeface.create(Fonts.display, Typeface.ITALIC)
        }
        return italic!!
    }

    // ---------------------------------------------------------------- per-piece text style

    private fun face(p: Piece, def: Typeface): Typeface = when (p.font) {
        in 1..5 -> Fonts.clock(p.font - 1)
        6 -> Fonts.body
        7 -> italicDisplay()
        else -> def
    }

    private fun tint(p: Piece, def: Int): Int = when (p.color) {
        1 -> Retro.INK
        2 -> Retro.DIM
        in 3..7 -> Retro.RING[p.color - 3]
        else -> def
    }

    private fun cased(p: Piece, s: String): String = when (p.case) {
        1 -> s.uppercase()
        2 -> s.lowercase()
        else -> s
    }

    private fun style(tp: TextPaint, p: Piece, def: Typeface, size: Float) {
        tp.typeface = face(p, def)
        tp.textSize = size
        tp.letterSpacing = when {
            tp === small -> 0.16f
            p.case == 1 -> 0.06f
            else -> 0f
        }
    }

    // ---------------------------------------------------------------- time (once a minute)

    private var timeKey = -1L
    private var timeStr = ""
    private var dateStr = ""
    private var timeFmt: SimpleDateFormat? = null
    private var timeFmt24 = false
    private var dateFmt: SimpleDateFormat? = null

    fun timeChanged() {
        timeFmt = null
        dateFmt = null
        timeKey = -1L
    }

    private fun refreshTime() {
        val ms = System.currentTimeMillis()
        val key = ms / 60000L
        if (key == timeKey) return
        timeKey = key
        val h24 = DateFormat.is24HourFormat(view.context)
        if (timeFmt == null || h24 != timeFmt24) {
            timeFmt = SimpleDateFormat(if (h24) "H:mm" else "h:mm", Locale.getDefault())
            timeFmt24 = h24
        }
        val df = dateFmt ?: SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).also { dateFmt = it }
        val date = Date(ms)
        timeStr = timeFmt!!.format(date)
        dateStr = df.format(date)
    }

    // ---------------------------------------------------------------- drawing

    /**
     * Draws every piece of [list] at alpha [a]. Returns true while something is animating.
     * Clocks go first so the photo's subject can sit over them, then the rest in list order.
     */
    fun draw(c: Canvas, list: MutableList<Piece>, a: Float, dt: Float, now: Long): Boolean {
        pieces = list
        frameNow = now
        urgent = false
        refreshTime()
        resolveFlow(list)
        var moving = false
        for (pass in 0..1) {
            for (p in list) {
                if ((p.type == HomeWidgets.CLOCK) != (pass == 0)) continue
                val lv = live(p.uid)
                moving = lv.appear.step(dt, now) or moving
                moving = lv.lift.step(dt, now) or moving
                render(null, p, 1f, lv)
                place(p, lv)
                if (lv.nw <= 0f || lv.nh <= 0f) continue
                val ap = lv.appear.value
                val alpha = a * p.opacity.coerceIn(0.05f, 1f) * ap.coerceIn(0f, 1f)
                if (alpha < 0.01f) continue
                val b = lv.box
                val k = (0.72f + 0.28f * ap) * (1f + 0.035f * lv.lift.value)
                c.save()
                if (k != 1f) c.scale(k, k, b.centerX(), b.centerY())
                val sh = backing(c, p, lv, alpha)
                if (sh > 0.01f) setShadows(sh)
                c.translate(b.left, b.top)
                c.scale(p.scale, p.scale)
                if (render(c, p, alpha, lv)) moving = true
                if (sh > 0.01f) clearShadows()
                c.restore()
                if (p.type == HomeWidgets.CLOCK && draggingUid != p.uid && ap > 0.98f)
                    env.subjectOverClock(c, a, b.top - 22f * d, b.bottom + 18f * d)
            }
        }
        // Pieces that finished shrinking away leave the layout.
        var gone = false
        val it = list.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val lv = live[p.uid] ?: continue
            if (lv.removing && lv.appear.value < 0.04f) {
                it.remove()
                live.remove(p.uid)
                gone = true
            }
        }
        if (gone) {
            HomeWidgets.save(env.store, list)
            env.layoutChanged()
        }
        return moving
    }

    /** Works out where [p] is on screen from its anchor, alignment and size. */
    fun place(p: Piece, lv: Live) {
        val bw = lv.nw * p.scale
        val bh = lv.nh * p.scale
        val ax = p.x * view.width
        val left = when (p.align) {
            1 -> ax - bw / 2f
            2 -> ax - bw
            else -> ax
        }
        val top = p.y * view.height
        lv.box.set(left, top, left + bw, top + bh)
    }

    /** Measures [p] (and places it) without drawing. */
    fun measure(p: Piece): Live {
        refreshTime()
        val lv = live(p.uid)
        render(null, p, 1f, lv)
        place(p, lv)
        return lv
    }

    /** Its backing (pill or glass), or for Plain a soft shade if the photo is bright behind it. Returns the halo strength. */
    private fun backing(c: Canvas, p: Piece, lv: Live, a: Float): Float {
        val b = lv.box
        val k = p.scale.coerceIn(0.7f, 1.6f)
        back.set(b.left - 14f * d * k, b.top - 9f * d * k, b.right + 14f * d * k, b.bottom + 9f * d * k)
        val rad = min(back.height() / 2f, 24f * d * k)
        when (p.style) {
            1 -> {
                fill.color = Retro.withAlpha(Retro.BG, 0.42f * a)
                c.drawRoundRect(back, rad, rad, fill)
                stroke.color = Retro.withAlpha(Retro.INK, 0.13f * a)
                stroke.strokeWidth = 1f * d
                c.drawRoundRect(back, rad, rad, stroke)
            }
            2 -> env.glassPanel(c, back, rad, a)
            else -> {
                if (lv.empty) return 0f
                val s = env.shadeFor(p.uid, b) * a
                if (s > 0.01f) {
                    tmp.set(b.left, b.top - 4f * d, b.right, b.bottom + 4f * d)
                    env.drawShade(c, s, tmp)
                    return s
                }
            }
        }
        return 0f
    }

    private var shadowS = 0f

    private fun setShadows(s: Float) {
        shadowS = s
        val col = Retro.withAlpha(Retro.BG, min(0.8f, s * 1.5f))
        text.setShadowLayer(7f * d, 0f, 1f * d, col)
        small.setShadowLayer(6f * d, 0f, 1f * d, col)
        versePaint.setShadowLayer(7f * d, 0f, 1f * d, col)
    }

    /** A line that's fading takes its halo down with it (or the halo pops when it's gone). */
    private fun haloFade(f: Float) {
        if (shadowS <= 0.01f) return
        text.setShadowLayer(7f * d, 0f, 1f * d, Retro.withAlpha(Retro.BG, min(0.8f, shadowS * 1.5f) * f.coerceIn(0f, 1f)))
    }

    private fun clearShadows() {
        shadowS = 0f
        text.clearShadowLayer()
        small.clearShadowLayer()
        versePaint.clearShadowLayer()
    }

    /**
     * Lays out piece [p] at its own size into [lv] (nw, nh) and, given a canvas, draws it with its
     * top-left at the origin. Returns true while it's animating.
     */
    private fun render(c: Canvas?, p: Piece, a: Float, lv: Live): Boolean {
        lv.empty = false
        val g = env.glance
        when (p.type) {
            HomeWidgets.CLOCK -> {
                val cf = env.store.clockFont
                val idx = if (p.font == 0) cf else p.font - 1
                clockPaint.typeface = if (p.font == 0) Fonts.clock(cf) else face(p, Fonts.displayBig)
                clockPaint.textSize = (if (idx == 1 || idx == 3) 76f else 88f) * d
                val asc = clockPaint.textSize * 0.74f
                lv.nw = clockPaint.measureText(timeStr)
                lv.nh = asc + 2f * d
                if (c != null) return drawClock(c, asc, tint(p, Retro.INK), a, lv.nw)
            }
            HomeWidgets.DATE -> {
                style(text, p, Fonts.body, 16f * d)
                val s = cased(p, dateStr)
                lv.nw = text.measureText(s)
                lv.nh = 17f * d
                if (c != null) {
                    text.color = Retro.withAlpha(tint(p, Retro.DIM), a)
                    c.drawText(s, 0f, 13f * d, text)
                }
            }
            HomeWidgets.WEATHER -> {
                val w = if (env.showWeather()) g.weather else null
                if (w == null) return placeholder(c, p, lv, a, "Weather")
                style(text, p, Fonts.body, 16f * d)
                val s = cased(p, w)
                lv.nw = text.measureText(s)
                lv.nh = 17f * d
                if (c != null) {
                    val fresh = g.weatherAge < 2L * 60 * 60 * 1000
                    text.color = Retro.withAlpha(tint(p, Retro.INK), a * (if (fresh) 0.9f else 0.45f))
                    c.drawText(s, 0f, 13f * d, text)
                }
            }
            HomeWidgets.STRIPE -> {
                val tw = (if (p.w > 0f) p.w else 120f) * d
                lv.nw = tw
                lv.nh = 6f * d
                if (c != null) {
                    val n = Retro.STRIPE.size
                    for (k in 0 until n) {
                        fill.color = Retro.withAlpha(Retro.STRIPE[k], a)
                        c.drawRect(tw * k / n, 0f, tw * (k + 1) / n, 6f * d, fill)
                    }
                }
            }
            HomeWidgets.BATTERY -> {
                if (!env.showBattery() || g.batteryPct < 0) return placeholder(c, p, lv, a, "Battery")
                style(small, p, Fonts.bodyMedium, 12f * d)
                val pct = cased(p, g.batteryText)
                val bw = 22f * d
                val bh = 10f * d
                lv.nw = bw + 9f * d + small.measureText(pct)
                lv.nh = bh
                if (c != null) {
                    val low = g.batteryPct <= 15 && !g.charging
                    val col = when { g.charging -> Retro.RETRO_RING[2]; low -> Retro.RETRO_RING[3]; else -> tint(p, Retro.INK) }
                    val edge = tint(p, Retro.INK)
                    stroke.color = Retro.withAlpha(edge, a * 0.55f)
                    stroke.strokeWidth = 1.2f * d
                    tmp.set(0f, 0f, bw, bh)
                    c.drawRoundRect(tmp, 3f * d, 3f * d, stroke)
                    fill.color = Retro.withAlpha(edge, a * 0.55f)
                    tmp.set(bw + 1.5f * d, 3f * d, bw + 3.5f * d, bh - 3f * d)
                    c.drawRoundRect(tmp, 1f * d, 1f * d, fill)
                    fill.color = Retro.withAlpha(col, a)
                    val inner = (bw - 4f * d) * (g.batteryPct / 100f)
                    tmp.set(2f * d, 2f * d, 2f * d + max(1.5f * d, inner), bh - 2f * d)
                    c.drawRoundRect(tmp, 1.5f * d, 1.5f * d, fill)
                    small.color = Retro.withAlpha(tint(p, Retro.DIM), a)
                    c.drawText(pct, bw + 9f * d, bh - 0.5f * d, small)
                }
            }
            HomeWidgets.GLUCOSE -> {
                if (!env.glucoseOn()) return placeholder(c, p, lv, a, "Glucose")
                val gl = env.glucose
                val gv = gl.value
                val ageMin = if (gv == null) 0 else ((System.currentTimeMillis() - gl.takenAt) / 60000L).toInt()
                val stale = gv == null || ageMin >= 15
                style(text, p, Fonts.body, 15f * d)
                val txt = cased(p, glucoseText(gl, stale, ageMin))
                val dr = 4.2f * d
                val cy = 9f * d
                val tx = 2f * dr + 7f * d
                lv.nw = tx + text.measureText(txt)
                lv.nh = 16f * d
                if (c != null) {
                    val warn = env.glucoseColor(gv)
                    val col = if (warn == Retro.INK) tint(p, Retro.INK) else warn
                    var ga = a * (if (stale) 0.45f else 1f)
                    var anim = false
                    if (gl.urgent) {
                        urgent = true
                        val ph = (frameNow % 1600L) / 1600f
                        val pulse = 0.5f - 0.5f * cos(ph * 2.0 * Math.PI).toFloat()
                        fill.color = Retro.withAlpha(Retro.RETRO_RING[3], a * 0.22f * (0.5f + 0.5f * pulse))
                        c.drawCircle(dr, cy, dr * (2.4f + 1.3f * pulse), fill)
                        ga *= 0.72f + 0.28f * pulse
                        anim = true
                    }
                    drop.reset()
                    drop.addCircle(dr, cy + 1.2f * d, dr, Path.Direction.CW)
                    drop.moveTo(dr - dr * 0.86f, cy - 0.6f * d)
                    drop.lineTo(dr, cy - dr * 2.1f)
                    drop.lineTo(dr + dr * 0.86f, cy - 0.6f * d)
                    drop.close()
                    fill.color = Retro.withAlpha(col, ga)
                    c.drawPath(drop, fill)
                    text.color = Retro.withAlpha(col, ga)
                    c.drawText(txt, tx, cy + 5.5f * d, text)
                    return anim
                }
            }
            HomeWidgets.MUSIC -> {
                if (!hasMusic()) return placeholder(c, p, lv, a, "Music shows here")
                lv.showsMusic = true
                lv.nw = musicLine(c, p, g, 15f * d, a)
                lv.nh = 19f * d
            }
            HomeWidgets.COUNTDOWN -> {
                val cd = env.countdown() ?: return placeholder(c, p, lv, a, "A pinned countdown shows here")
                lv.day = cd.day
                lv.showsMusic = false
                lv.nw = countdownLine(c, p, cd, 15f * d, a, 0f)
                lv.nh = 19f * d
            }
            HomeWidgets.NOW -> return renderNow(c, p, a, lv)
            HomeWidgets.VERSE -> {
                val v = env.verse() ?: return placeholder(c, p, lv, a, "Turn on the daily verse in Settings")
                val w = if (p.w > 0f) p.w * d else (view.width - 2f * padX) * 0.84f / max(1f, p.scale)
                style(versePaint, p, italicDisplay(), 15f * d)
                val shown = cased(p, v)
                val key = "$shown|${w.toInt()}|${p.align}|${System.identityHashCode(versePaint.typeface)}|${p.case}"
                var lay = lv.lay
                if (lay == null || lv.layKey != key) {
                    lay = StaticLayout.Builder.obtain(shown, 0, shown.length, versePaint, max(1, w.toInt()))
                        .setAlignment(when (p.align) { 1 -> Layout.Alignment.ALIGN_CENTER; 2 -> Layout.Alignment.ALIGN_OPPOSITE; else -> Layout.Alignment.ALIGN_NORMAL })
                        .setLineSpacing(3f * d, 1f)
                        .setMaxLines(6)
                        .setEllipsize(TextUtils.TruncateAt.END)
                        .build()
                    lv.lay = lay
                    lv.layKey = key
                }
                val refBase = 2f * d + lay!!.height + 18f * d
                lv.nw = w
                lv.nh = refBase + 4f * d
                if (c != null) {
                    versePaint.color = Retro.withAlpha(tint(p, Retro.INK), a * 0.78f)
                    c.save()
                    c.translate(0f, 2f * d)
                    lay.draw(c)
                    c.restore()
                    style(small, p, Fonts.bodyMedium, 12f * d)
                    if (p.font == 7) small.typeface = Fonts.bodyMedium
                    val ref = when (p.case) { 2 -> (env.verseRef() ?: "").lowercase(); else -> env.verseRef() ?: "" }
                    val rw = small.measureText(ref)
                    val rx = when (p.align) { 1 -> (w - rw) / 2f; 2 -> w - rw; else -> 0f }
                    small.color = Retro.withAlpha(tint(p, Retro.DIM), a)
                    c.drawText(ref, rx, refBase, small)
                }
            }
            else -> return placeholder(c, p, lv, a, HomeWidgets.kind(p.type).name)
        }
        return false
    }

    /** An empty piece: nothing at all on the home screen; while editing, a faint note of what it is. */
    private fun placeholder(c: Canvas?, p: Piece, lv: Live, a: Float, label: String): Boolean {
        lv.empty = true
        if (!editing) {
            lv.nw = 0f
            lv.nh = 0f
            return false
        }
        style(text, p, Fonts.body, 14f * d)
        lv.nw = text.measureText(label)
        lv.nh = 19f * d
        if (c != null) {
            text.color = Retro.withAlpha(Retro.FAINT, a)
            c.drawText(label, 0f, 15f * d, text)
        }
        return false
    }

    private fun hasMusic(): Boolean {
        val g = env.glance
        // Paused music stays (dimmed) for ten minutes, so you can hold it to resume.
        val recently = g.playing || (g.pausedAt > 0L && System.currentTimeMillis() - g.pausedAt < 10L * 60 * 1000)
        return env.showMusic() && recently && !g.trackTitle.isNullOrBlank()
    }

    private val period = 8000L

    /** Music and the countdown on one line, rolling gently between them every few seconds. */
    private fun renderNow(c: Canvas?, p: Piece, a: Float, lv: Live): Boolean {
        val g = env.glance
        val music = hasMusic()
        val cd = env.countdown()
        lv.nh = 19f * d
        if (!music && cd == null) return placeholder(c, p, lv, a, "Music and countdowns show here")
        lv.day = cd?.day
        if (!music || cd == null) {
            lv.showsMusic = music
            lv.nw = if (music) musicLine(c, p, g, 15f * d, a) else countdownLine(c, p, cd!!, 15f * d, a, 0f)
            return false
        }
        val now = System.currentTimeMillis()
        val curMusic = (now / period) % 2 == 0L
        val into = now % period
        val t = if (into < 560L) easeOut(into / 560f) else 1f
        lv.showsMusic = curMusic
        lv.nw = max(musicLine(null, p, g, 0f, 0f), countdownLine(null, p, cd, 0f, 0f, 0f))
        if (c == null) return false
        if (t < 1f) {
            if (curMusic) countdownLine(c, p, cd, 15f * d - 12f * d * t, a * (1f - t), 0f)
            else musicLine(c, p, g, 15f * d - 12f * d * t, a * (1f - t))
        } else if (!env.snapshotting()) {
            env.redrawIn(period - into)
        }
        if (curMusic) musicLine(c, p, g, 15f * d + 12f * d * (1f - t), a * t)
        else countdownLine(c, p, cd, 15f * d + 12f * d * (1f - t), a * t, 0f)
        return t < 1f
    }

    private fun lineMax(p: Piece): Float = max(80f * d, (view.width - 2f * padX) / max(0.3f, p.scale) - 24f * d)

    /** What's playing: little bars and the song. Returns its width. */
    private fun musicLine(c: Canvas?, p: Piece, g: Glance, y: Float, alpha: Float): Float {
        style(text, p, Fonts.body, 14f * d)
        val shown = ell(cased(p, g.trackLine), text, lineMax(p))
        val w = 22f * d + text.measureText(shown)
        if (c == null || alpha <= 0.01f) return w
        haloFade(alpha)
        val ma = if (g.playing) 1f else 0.45f
        val accent = if (p.color == 0) Retro.RING[1] else tint(p, Retro.RING[1])
        for (k in bars.indices) {
            fill.color = Retro.withAlpha(accent, alpha * ma)
            val h = 12f * d * bars[k]
            tmp.set(k * 5f * d, y - h, k * 5f * d + 3f * d, y)
            c.drawRoundRect(tmp, 1.5f * d, 1.5f * d, fill)
        }
        text.color = Retro.withAlpha(tint(p, Retro.INK), alpha * 0.9f * (0.4f + 0.6f * ma))
        c.drawText(shown, 22f * d, y, text)
        haloFade(1f)
        return w
    }

    /** A pinned countdown: a small ring that fills as the day nears, and a quiet line. Returns its width. */
    private fun countdownLine(c: Canvas?, p: Piece, cd: Countdowns.Line, y: Float, alpha: Float, slide: Float): Float {
        style(text, p, Fonts.body, 14f * d)
        val shown = ell(cased(p, cd.text), text, lineMax(p))
        val w = 20f * d + text.measureText(shown)
        if (c == null || alpha <= 0.01f) return w
        haloFade(alpha)
        val rx = 6f * d
        val ry = y - 5.5f * d
        val rr = 5.5f * d * (1f - 0.4f * slide)
        stroke.strokeWidth = 1.6f * d
        stroke.color = Retro.withAlpha(Retro.INK, alpha * 0.22f)
        c.drawCircle(rx, ry, rr, stroke)
        stroke.color = Retro.withAlpha(if (p.color == 0) Retro.RING[1] else tint(p, Retro.RING[1]), alpha)
        arc.set(rx - rr, ry - rr, rx + rr, ry + rr)
        c.drawArc(arc, -90f, 360f * max(0.04f, cd.progress) * (1f - slide), false, stroke)
        text.color = Retro.withAlpha(tint(p, Retro.INK), alpha * 0.84f)
        c.drawText(shown, 20f * d, y, text)
        haloFade(1f)
        return w
    }

    // The clock: when the minute changes, the digits that changed roll over like a flip counter.
    private var clockShown = ""
    private var clockPrev = ""
    private var clockRollAt = 0L

    private fun drawClock(c: Canvas, base: Float, color: Int, a: Float, w: Float): Boolean {
        val time = timeStr
        if (time != clockShown) {
            if (clockShown.isNotEmpty()) {
                clockPrev = clockShown
                clockRollAt = frameNow
            }
            clockShown = time
        }
        clockPaint.color = Retro.withAlpha(color, a)
        val el = frameNow - clockRollAt
        if (clockPrev.isEmpty() || el >= ROLL_MS) {
            c.drawText(time, 0f, base, clockPaint)
            return false
        }
        clockPaint.getFontMetrics(fm)
        val h = -fm.ascent * 0.92f
        val n = max(time.length, clockPrev.length)
        c.save()
        c.clipRect(-12f * d, base + fm.ascent - 2f * d, w + 80f * d, base + fm.descent)
        for (k in 0 until n) {
            // Line both times up on the right, so "9:59" → "10:00" rolls the right digits.
            val ni = k - (n - time.length)
            val oi = k - (n - clockPrev.length)
            val nc = if (ni >= 0) time[ni] else ' '
            val oc = if (oi >= 0) clockPrev[oi] else ' '
            val nx = if (ni >= 0) clockPaint.measureText(time, 0, ni) else 0f
            val ox = if (oi >= 0) clockPaint.measureText(clockPrev, 0, oi) else 0f
            if (nc == oc) {
                if (ni >= 0) c.drawText(time, ni, ni + 1, nx, base, clockPaint)
                continue
            }
            val delay = (n - 1 - k) * 90L
            val t = ((el - delay) / 430f).coerceIn(0f, 1f)
            val e = easeOutBack(t)
            if (oi >= 0 && oc != ' ') {
                clockPaint.color = Retro.withAlpha(color, a * (1f - t))
                c.drawText(clockPrev, oi, oi + 1, ox, base - h * e, clockPaint)
            }
            if (ni >= 0 && nc != ' ') {
                clockPaint.color = Retro.withAlpha(color, a * min(1f, t * 1.6f))
                c.drawText(time, ni, ni + 1, nx, base + h * (1f - e), clockPaint)
            }
            clockPaint.color = Retro.withAlpha(color, a)
        }
        c.restore()
        return true
    }

    private var gKey = ""
    private var gText = ""
    private fun glucoseText(gl: Glucose, stale: Boolean, ageMin: Int): String {
        val key = "${gl.value}|${gl.trend}|$stale|${if (stale) ageMin else 0}"
        if (key != gKey) { gKey = key; gText = gl.label(stale, ageMin) }
        return gText
    }

    private val ellCache = HashMap<String, String>()
    private fun ell(s: String, tp: TextPaint, w: Float): String {
        val key = "${w.toInt()}|${tp.textSize.toInt()}|${System.identityHashCode(tp.typeface)}|$s"
        ellCache[key]?.let { return it }
        if (ellCache.size > 64) ellCache.clear()
        return TextUtils.ellipsize(s, tp, w, TextUtils.TruncateAt.END).toString().also { ellCache[key] = it }
    }

    private fun easeOut(t: Float): Float { val u = 1f - t; return 1f - u * u * u }
    private fun easeOutBack(t: Float): Float {
        val c1 = 1.2f
        val c3 = c1 + 1f
        val u = t - 1f
        return 1f + c3 * u * u * u + c1 * u * u
    }

    // ---------------------------------------------------------------- layout helpers

    /** An old layout moved over: pieces that were part of one row sit just after the one before them. */
    private fun resolveFlow(list: MutableList<Piece>) {
        if (list.none { it.after != 0 } || view.width == 0) return
        for (p in list) {
            if (p.after == 0) continue
            val t = list.firstOrNull { it.uid == p.after }
            if (t == null) { p.after = 0; continue }
            val tl = measure(t)
            val lv = measure(p)
            val left = tl.box.right + p.afterGap * d * p.scale
            val top = tl.box.centerY() - lv.nh * p.scale / 2f
            p.align = 0
            p.x = left / view.width
            p.y = top / view.height
            p.after = 0
            place(p, lv)
        }
        HomeWidgets.save(env.store, list)
    }

    /** The topmost piece under (x, y), with [slop] to spare around small ones. */
    fun hit(x: Float, y: Float, slop: Float): Piece? {
        val list = pieces ?: return null
        for (pass in 0..1) {
            for (i in list.indices.reversed()) {
                val p = list[i]
                if ((p.type == HomeWidgets.CLOCK) != (pass == 1)) continue
                val lv = live[p.uid] ?: continue
                if (lv.removing || lv.box.isEmpty) continue
                val b = lv.box
                val sx = max(slop, (44f * d - b.width()) / 2f)
                val sy = max(slop, (44f * d - b.height()) / 2f)
                if (x >= b.left - sx && x <= b.right + sx && y >= b.top - sy && y <= b.bottom + sy) return p
            }
        }
        return null
    }

    /** The first piece of [type] that's showing something, as a tap area. */
    fun rectOf(type: Int, out: RectF, music: Boolean? = null): Boolean {
        val list = pieces ?: return false
        for (p in list) {
            if (p.type != type) continue
            val lv = live[p.uid] ?: continue
            if (lv.empty || lv.box.isEmpty || lv.removing) continue
            if (music != null && lv.showsMusic != music) continue
            out.set(lv.box)
            out.inset(-8f * d, -8f * d)
            return true
        }
        return false
    }

    /** Lowest point of the pieces in the top part of the screen (for hints under them). */
    fun bottomOfTop(): Float {
        val list = pieces ?: return 0f
        var b = 0f
        for (p in list) {
            val lv = live[p.uid] ?: continue
            if (!lv.box.isEmpty && lv.box.top < view.height * 0.5f) b = max(b, lv.box.bottom)
        }
        return b
    }

    fun popIn(uid: Int) {
        val lv = live(uid)
        lv.appear.snap(0f)
        lv.appear.to(1f)
        lv.removing = false
    }

    fun shrinkAway(uid: Int) {
        val lv = live(uid)
        lv.removing = true
        lv.appear.to(0f)
    }

    /**
     * The built-in layout as pieces, in the same spots, for a first edit: tidy keeps music and
     * countdown on one line that takes turns; the verse sits low beside the dot when there's room.
     */
    fun defaultLayout(tidy: Boolean, dotX: Float, roomBeside: Float): MutableList<Piece> {
        val wd = view.width.toFloat().coerceAtLeast(1f)
        val ht = view.height.toFloat().coerceAtLeast(1f)
        val out = ArrayList<Piece>()
        var uid = 1
        live.clear()
        val wasEditing = editing
        editing = false
        fun add(type: Int, left: Float, top: Float, w: Float = 0f): Piece {
            val p = Piece(uid++, type, left / wd, top / ht)
            p.w = w
            out.add(p)
            return p
        }
        refreshTime()
        val clockBase = topY + 74f * d
        val clock = add(HomeWidgets.CLOCK, padX - 4f * d, 0f)
        val cl = measure(clock)
        clock.y = (clockBase - (cl.nh - 2f * d)) / ht
        val dy = clockBase + 34f * d
        val date = add(HomeWidgets.DATE, padX, dy - 13f * d)
        val dl = measure(date)
        if (env.showWeather()) add(HomeWidgets.WEATHER, padX + dl.nw + 14f * d, dy - 13f * d)
        val sy = clockBase + 56f * d
        add(HomeWidgets.STRIPE, padX, sy)
        var after = padX + 120f * d + 14f * d
        if (env.showBattery()) {
            val b = add(HomeWidgets.BATTERY, after, sy + 3f * d - 5f * d)
            val bl = measure(b)
            after += max(bl.nw, 50f * d) + 18f * d
        }
        if (env.glucoseOn()) add(HomeWidgets.GLUCOSE, after, sy + 3f * d - 9f * d)
        val nowTop = sy + 40f * d - 15f * d
        var lines = 0
        if (tidy) {
            add(HomeWidgets.NOW, padX, nowTop)
            lines = 1
        } else {
            if (env.showMusic()) { add(HomeWidgets.MUSIC, padX, nowTop); lines++ }
            add(HomeWidgets.COUNTDOWN, padX, nowTop + lines * 34f * d)
            lines++
        }
        if (env.verse() != null) {
            val low = tidy && dotX > wd * 0.6f && roomBeside >= 170f * d
            val full = (wd - 2f * padX) * 0.84f
            if (low) {
                val v = add(HomeWidgets.VERSE, padX, 0f, min(roomBeside, full) / d)
                v.scale = 14.5f / 15f
                val vl = measure(v)
                v.y = (ht - 78f * d - vl.nh * v.scale) / ht
            } else {
                val y = sy + 40f * d + lines * 34f * d
                add(HomeWidgets.VERSE, padX, y - 6f * d, full / d)
            }
        }
        editing = wasEditing
        return out
    }

    companion object {
        private const val ROLL_MS = 900L
    }
}
