package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * The home screen: a clock, and a dot on the right edge. Press the dot and drag:
 * three rings bloom out, slide onto one and its five slots fly out, let go on a slot to open it.
 */
@SuppressLint("ViewConstructor")
class ArcView(context: Context, private val host: Host) : View(context) {

    interface Host {
        fun slotApp(ring: Int, slot: Int): AppEntry?
        fun ringName(ring: Int): String
        fun anySlotFilled(): Boolean
        fun openApp(app: AppEntry, bounds: Rect)
        fun pickForSlot(ring: Int, slot: Int, editing: Boolean)
        fun openSearch()
        fun editRings()
        fun anchorRight(): Boolean
        fun anchorY(): Float
        fun saveAnchor(right: Boolean, y: Float)
    }

    private val d = resources.displayMetrics.density
    private val rings = Store.RINGS
    private val slots = Store.SLOTS

    // Geometry (px). The dot sits on the left or right edge; rings fan toward the middle,
    // tilted up or down when needed so every slot stays on screen.
    private var ax = 0f
    private var ay = 0f
    private var side = 1f // 1 = dot on the right edge, -1 = left
    private var tilt = 0f
    private val edgeInset = 12f * d
    private val catRadius = 150f * d
    private val slotRadius = 272f * d
    private val catAngles = floatArrayOf(45f, 0f, -45f)
    private fun slotAngle(j: Int) = 64f - 128f * j / (slots - 1)

    // Springs
    private val bloom = Spring(0f, 300f, 0.7f)
    private val topFade = Spring(0f, 360f, 0.85f)
    private val press = Spring(0f, 500f, 0.5f)
    private val catP = Array(rings) { Spring(0f, 340f, 0.62f) }
    private val catHi = Array(rings) { Spring(0f, 520f, 0.55f) }
    private val slotP = Array(rings) { Array(slots) { Spring(0f, 320f, 0.58f) } }
    private val slotSel = Array(rings) { Array(slots) { Spring(0f, 560f, 0.5f) } }
    private val revealFade = Spring(0f, 200f, 1f)

    // Moving the dot (from Settings)
    private var placing = false
    private var placingGrab = false
    private val doneRect = android.graphics.RectF()

    // Drag state
    private var dragging = false
    private var fx = 0f
    private var fy = 0f
    private var cat = -1
    private var slot = -1
    private var armSearch = false
    private var editArmed = false
    private var lastFrame = 0L

    // Reveal (open) animation
    private var revealing = false
    private var revealStart = 0L
    private var revealLaunched = false
    private var revealApp: AppEntry? = null
    private var revealRing = 0
    private var revealX = 0f
    private var revealY = 0f
    private val revealMs = 300L

    // Long presses
    private val editRunnable = Runnable {
        if (dragging && cat >= 0 && slot >= 0 && host.slotApp(cat, slot) != null) {
            editArmed = true
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    }
    private var clockDownX = 0f
    private var clockDownY = 0f
    private var clockPressing = false
    private val clockRunnable = Runnable {
        if (clockPressing) {
            clockPressing = false
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            host.editRings()
        }
    }

    // Paints
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * d
        pathEffect = DashPathEffect(floatArrayOf(4f * d, 4f * d), 0f)
    }
    private val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 88f * d }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f * d }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; letterSpacing = 0.16f }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 58f * d }
    private val catPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f * d; textAlign = Paint.Align.CENTER }
    private val revealPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 56f * d; textAlign = Paint.Align.CENTER }

    init {
        isHapticFeedbackEnabled = true
        applyFonts()
    }

    fun applyFonts() {
        clockPaint.typeface = Fonts.displayBig
        labelPaint.typeface = Fonts.display
        catPaint.typeface = Fonts.display
        revealPaint.typeface = Fonts.display
        datePaint.typeface = Fonts.body
        hintPaint.typeface = Fonts.bodyMedium
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = loadAnchor()

    /** Re-reads the dot's saved spot. */
    fun loadAnchor() {
        if (width == 0) return
        val right = host.anchorRight()
        side = if (right) 1f else -1f
        ax = if (right) width - edgeInset else edgeInset
        ay = (host.anchorY() * height).coerceIn(minY(), maxY())
        tilt = bestTilt()
        invalidate()
    }

    private fun minY() = height * 0.28f
    private fun maxY() = height - 70f * d

    private fun pt(r: Float, deg: Float): PointF {
        val a = Math.toRadians((deg + tilt).toDouble())
        return PointF(ax - side * r * cos(a).toFloat(), ay - r * sin(a).toFloat())
    }

    /** Smallest tilt (degrees) that keeps all slots and ring names on screen. */
    private fun bestTilt(): Float {
        val top = 40f * d
        val bottom = height - 40f * d
        val pad = 30f * d
        var best = 0f
        var bestOver = Float.MAX_VALUE
        for (k in 0..120) {
            val t = if (k % 2 == 0) k / 2f else -(k + 1) / 2f // 0, -1, 1, -2, 2, ...
            var over = 0f
            fun check(r: Float, deg: Float) {
                val a = Math.toRadians((deg + t).toDouble())
                val x = ax - side * r * cos(a).toFloat()
                val y = ay - r * sin(a).toFloat()
                over += max(0f, top - (y - pad)) + max(0f, (y + pad) - bottom)
                over += max(0f, pad - x) + max(0f, x + pad - width)
            }
            for (j in 0 until slots) check(slotRadius, slotAngle(j))
            for (i in 0 until rings) check(catRadius, catAngles[i])
            if (over < 0.5f) return t
            if (over < bestOver) { bestOver = over; best = t }
        }
        return best
    }

    private fun catPt(i: Int) = pt(catRadius, catAngles[i])
    private fun slotPt(j: Int) = pt(slotRadius, slotAngle(j))
    private fun near(x: Float, y: Float, p: PointF, r: Float) = hypot(x - p.x, y - p.y) < r

    private fun tick() {
        val c = if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
        performHapticFeedback(c)
    }

    // ---------------------------------------------------------------- touch

    /** Shows the rings faintly and lets you drag the dot anywhere; it snaps to the nearest edge. */
    fun startPlacing() {
        reset()
        placing = true
        placingGrab = false
        bloom.to(1f)
        invalidate()
    }

    private fun stopPlacing() {
        placing = false
        placingGrab = false
        bloom.to(0f)
        host.saveAnchor(side > 0f, ay / height)
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
    }

    private fun onPlacingTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (doneRect.contains(e.x, e.y)) { stopPlacing(); return }
                placingGrab = true
                press.to(1f)
                movePlacing(e.x, e.y)
            }
            MotionEvent.ACTION_MOVE -> if (placingGrab) movePlacing(e.x, e.y)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!placingGrab) return
                placingGrab = false
                press.to(0f)
                ax = if (side > 0f) width - edgeInset else edgeInset
                tilt = bestTilt()
                tick()
                invalidate()
            }
        }
    }

    private fun movePlacing(x: Float, y: Float) {
        val newSide = if (x > width / 2f) 1f else -1f
        if (newSide != side) tick()
        side = newSide
        ax = x.coerceIn(edgeInset, width - edgeInset)
        ay = y.coerceIn(minY(), maxY())
        tilt = bestTilt()
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        if (placing) { onPlacingTouch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (revealing) return true
                if (hypot(e.x - ax, e.y - ay) < 84f * d) {
                    startDrag(e.x, e.y, now)
                } else {
                    clockPressing = true
                    clockDownX = e.x
                    clockDownY = e.y
                    postDelayed(clockRunnable, 650L)
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (clockPressing && hypot(e.x - clockDownX, e.y - clockDownY) > 12f * d) cancelClock()
                if (dragging) onDragMove(e.x, e.y, now)
                return true
            }
            MotionEvent.ACTION_UP -> {
                cancelClock()
                if (dragging) onDragEnd(now)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelClock()
                if (dragging) endDrag(now)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun cancelClock() {
        clockPressing = false
        removeCallbacks(clockRunnable)
    }

    private fun startDrag(x: Float, y: Float, now: Long) {
        dragging = true
        fx = x
        fy = y
        cat = -1
        slot = -1
        armSearch = false
        editArmed = false
        bloom.to(1f)
        topFade.to(1f)
        press.to(1f)
        for (i in 0 until rings) catP[i].to(1f, i * 45L, now)
        tick()
        invalidate()
    }

    private fun onDragMove(x: Float, y: Float, now: Long) {
        fx = x
        fy = y
        var newCat = cat
        for (i in 0 until rings) if (near(x, y, catPt(i), 54f * d)) newCat = i
        var newSlot = -1
        if (newCat >= 0) for (j in 0 until slots) if (near(x, y, slotPt(j), 42f * d)) newSlot = j
        val newArm = newCat < 0 && y < ay - 130f * d && x > ax - 84f * d

        if (newCat != cat) {
            if (cat >= 0) {
                catHi[cat].to(0f)
                for (j in 0 until slots) { slotP[cat][j].to(0f); slotSel[cat][j].to(0f) }
            }
            if (newCat >= 0) {
                catHi[newCat].to(1f)
                for (j in 0 until slots) slotP[newCat][j].to(1f, j * 35L, now)
            }
            cat = newCat
            slot = -1
            tick()
        }
        if (newSlot != slot) {
            removeCallbacks(editRunnable)
            editArmed = false
            if (cat >= 0) {
                if (slot >= 0) slotSel[cat][slot].to(0f)
                if (newSlot >= 0) slotSel[cat][newSlot].to(1f)
            }
            slot = newSlot
            if (slot >= 0) {
                tick()
                if (host.slotApp(cat, slot) != null) postDelayed(editRunnable, 650L)
            }
        }
        if (newArm != armSearch) {
            armSearch = newArm
            if (armSearch) tick()
        }
        invalidate()
    }

    private fun onDragEnd(now: Long) {
        removeCallbacks(editRunnable)
        val c = cat
        val s = slot
        val arm = armSearch
        val edit = editArmed
        if (c >= 0) {
            val j = if (s >= 0) s else 0
            val app = host.slotApp(c, j)
            val origin = if (s >= 0) slotPt(s) else catPt(c)
            endDrag(now)
            when {
                edit && s >= 0 -> host.pickForSlot(c, s, true)
                app != null -> startReveal(app, c, origin, now)
                else -> host.pickForSlot(c, j, false)
            }
        } else {
            endDrag(now)
            if (arm) host.openSearch()
        }
    }

    private fun endDrag(now: Long) {
        removeCallbacks(editRunnable)
        dragging = false
        editArmed = false
        armSearch = false
        bloom.to(0f)
        topFade.to(0f)
        press.to(0f)
        for (i in 0 until rings) {
            catP[i].to(0f, (rings - 1 - i) * 30L, now)
            catHi[i].to(0f)
            for (j in 0 until slots) { slotP[i][j].to(0f); slotSel[i][j].to(0f) }
        }
        cat = -1
        slot = -1
        invalidate()
    }

    private fun startReveal(app: AppEntry, ring: Int, origin: PointF, now: Long) {
        revealing = true
        revealLaunched = false
        revealStart = now
        revealApp = app
        revealRing = ring
        revealX = origin.x
        revealY = origin.y
        revealFade.snap(1f)
        performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        invalidate()
    }

    /** Called when the launcher comes back to the front. */
    fun onReturned() {
        if (revealing && revealLaunched) {
            revealing = false
            revealFade.to(0f)
            invalidate()
        }
    }

    /** Home pressed while already home: put everything away. */
    fun reset() {
        val now = SystemClock.uptimeMillis()
        if (placing) stopPlacing()
        if (dragging) endDrag(now)
        if (revealing) { revealing = false; revealFade.to(0f) }
        invalidate()
    }

    // ---------------------------------------------------------------- drawing

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 1f / 60f else min((now - lastFrame) / 1000f, 1f / 20f)
        lastFrame = now
        var moving = false
        moving = bloom.step(dt, now) or moving
        moving = topFade.step(dt, now) or moving
        moving = press.step(dt, now) or moving
        moving = revealFade.step(dt, now) or moving
        for (i in 0 until rings) {
            moving = catP[i].step(dt, now) or moving
            moving = catHi[i].step(dt, now) or moving
            for (j in 0 until slots) {
                moving = slotP[i][j].step(dt, now) or moving
                moving = slotSel[i][j].step(dt, now) or moving
            }
        }

        canvas.drawColor(Retro.BG)
        if (placing) {
            drawPlacing(canvas)
        } else {
            drawRestTop(canvas)
            drawDragTop(canvas)
        }
        drawRings(canvas)
        drawCategories(canvas)
        drawSlots(canvas)
        drawFinger(canvas)
        drawPuck(canvas)
        if (drawReveal(canvas, now)) moving = true

        if (moving) postInvalidateOnAnimation() else lastFrame = 0L
    }

    private val padX get() = 32f * d
    private val topY get() = 84f * d

    private fun drawPlacing(c: Canvas) {
        datePaint.color = Retro.DIM
        datePaint.textSize = 13f * d
        c.drawText("SETTINGS", padX, topY + 14f * d, datePaint)
        labelPaint.color = Retro.INK
        c.drawText("Move the dot", padX - 2f * d, topY + 76f * d, labelPaint)
        datePaint.textSize = 15f * d
        c.drawText("Drag it to where your thumb rests.", padX, topY + 110f * d, datePaint)
        c.drawText("Left or right edge, any height.", padX, topY + 132f * d, datePaint)
        datePaint.textSize = 16f * d
        // Done pill
        val w = 104f * d
        val h = 48f * d
        doneRect.set(padX, topY + 156f * d, padX + w, topY + 156f * d + h)
        fill.color = Retro.RING[0]
        c.drawRoundRect(doneRect, h / 2f, h / 2f, fill)
        hintPaint.color = Retro.BG
        hintPaint.textAlign = Paint.Align.CENTER
        hintPaint.textSize = 15f * d
        hintPaint.letterSpacing = 0.04f
        val fm = hintPaint.fontMetrics
        c.drawText("Done", doneRect.centerX(), doneRect.centerY() - (fm.ascent + fm.descent) / 2f, hintPaint)
        hintPaint.textAlign = Paint.Align.LEFT
        hintPaint.textSize = 12f * d
        hintPaint.letterSpacing = 0.16f
        // Faint preview of where the rings and slots will land
        for (i in 0 until rings) {
            val p = catPt(i)
            catPaint.color = Retro.withAlpha(Retro.RING[i], 0.7f)
            val cfm = catPaint.fontMetrics
            c.drawText(host.ringName(i), p.x, p.y - (cfm.ascent + cfm.descent) / 2f, catPaint)
        }
        for (j in 0 until slots) {
            val p = slotPt(j)
            dashed.color = Retro.DASH
            c.drawCircle(p.x, p.y, 28f * d, dashed)
        }
    }

    private fun drawRestTop(c: Canvas) {
        val a = 1f - topFade.value.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        c.save()
        c.translate(0f, -14f * d * (1f - a))
        val is24 = DateFormat.is24HourFormat(context)
        val time = SimpleDateFormat(if (is24) "H:mm" else "h:mm", Locale.getDefault()).format(Date())
        val date = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())
        clockPaint.color = Retro.withAlpha(Retro.INK, a)
        val clockBase = topY + 74f * d
        c.drawText(time, padX - 4f * d, clockBase, clockPaint)
        datePaint.color = Retro.withAlpha(Retro.DIM, a)
        c.drawText(date, padX, clockBase + 34f * d, datePaint)
        val sy = clockBase + 56f * d
        for (k in Retro.STRIPE.indices) {
            fill.color = Retro.withAlpha(Retro.STRIPE[k], a)
            c.drawRect(padX + k * 30f * d, sy, padX + (k + 1) * 30f * d, sy + 6f * d, fill)
        }
        if (!host.anySlotFilled()) {
            hintPaint.color = Retro.withAlpha(Retro.FAINT, a)
            c.drawText("HOLD THE DOT · DRAG TO A RING", padX, sy + 40f * d, hintPaint)
            c.drawText("FLICK UP FROM IT TO SEARCH", padX, sy + 60f * d, hintPaint)
            c.drawText("HOLD ANYWHERE ELSE FOR SETTINGS", padX, sy + 80f * d, hintPaint)
        }
        c.restore()
    }

    private fun drawDragTop(c: Canvas) {
        val a = topFade.value.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        c.save()
        c.translate(0f, 14f * d * (1f - a))
        val time = SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm", Locale.getDefault()).format(Date())
        val slotApp = if (cat >= 0 && slot >= 0) host.slotApp(cat, slot) else null
        val crumb = when {
            cat >= 0 -> host.ringName(cat)
            armSearch -> "search"
            else -> "choose a ring"
        }
        val label = when {
            cat >= 0 && slot >= 0 -> slotApp?.label ?: "Empty"
            cat >= 0 -> host.ringName(cat)
            armSearch -> "Search"
            else -> "· · ·"
        }
        val sub = when {
            cat >= 0 && slot >= 0 && slotApp != null && editArmed -> "let go to swap or clear"
            cat >= 0 && slot >= 0 && slotApp != null -> "let go to open · hold to change"
            cat >= 0 && slot >= 0 -> "let go to pick an app for this slot"
            cat >= 0 -> host.slotApp(cat, 0)?.let { "let go: ${it.label} · or slide out" } ?: "slide out to fill a slot"
            armSearch -> "let go to search"
            else -> "slide to a ring · flick up to search"
        }
        datePaint.color = Retro.withAlpha(Retro.DIM, a)
        datePaint.textSize = 13f * d
        c.drawText("$time · $crumb", padX, topY + 14f * d, datePaint)
        labelPaint.color = Retro.withAlpha(if (cat >= 0) Retro.RING[cat] else Retro.INK, a)
        val maxW = width - 2 * padX
        val shown = TextUtils.ellipsize(label, labelPaint, maxW, TextUtils.TruncateAt.END).toString()
        c.drawText(shown, padX - 2f * d, topY + 82f * d, labelPaint)
        datePaint.textSize = 15f * d
        c.drawText(sub, padX, topY + 116f * d, datePaint)
        datePaint.textSize = 16f * d
        c.restore()
    }

    private fun drawRings(c: Canvas) {
        val b = bloom.value
        if (b <= 0.005f) return
        val a = b.coerceIn(0f, 1f)
        stroke.color = Retro.withAlpha(Retro.BAND, a)
        stroke.strokeWidth = 60f * d
        c.drawCircle(ax, ay, slotRadius * (0.5f + 0.5f * b), stroke)
        stroke.color = Retro.withAlpha(Retro.GUIDE, a)
        stroke.strokeWidth = 1f * d
        c.drawCircle(ax, ay, catRadius * (0.4f + 0.6f * b), stroke)
    }

    private fun drawCategories(c: Canvas) {
        for (i in 0 until rings) {
            val p = catP[i].value
            if (p <= 0.01f) continue
            val target = catPt(i)
            val x = lerp(ax, target.x, p)
            val y = lerp(ay, target.y, p)
            val hi = catHi[i].value
            val scale = (0.3f + 0.7f * p) * (1f + 0.14f * hi)
            val base = if (cat >= 0 && cat != i) Retro.FAINT else Retro.INK
            catPaint.color = Retro.withAlpha(Retro.blend(base, Retro.RING[i], hi), p.coerceIn(0f, 1f))
            c.save()
            c.scale(scale, scale, x, y)
            val fm = catPaint.fontMetrics
            c.drawText(host.ringName(i), x, y - (fm.ascent + fm.descent) / 2f, catPaint)
            c.restore()
        }
    }

    private fun drawSlots(c: Canvas) {
        val r0 = 28f * d
        for (r in 0 until rings) for (j in 0 until slots) {
            val p = slotP[r][j].value
            if (p <= 0.01f) continue
            val from = catPt(r)
            val to = slotPt(j)
            val x = lerp(from.x, to.x, p)
            val y = lerp(from.y, to.y, p)
            val sel = slotSel[r][j].value
            val radius = r0 * (0.4f + 0.6f * p) * (1f + 0.22f * sel)
            val a = p.coerceIn(0f, 1f)
            val ringColor = Retro.RING[r]
            val app = host.slotApp(r, j)
            if (app != null && Glyph.fullColor && app.icon != null) {
                Glyph.drawFull(c, app, x, y, radius, a)
                if (sel > 0.01f) {
                    stroke.color = Retro.withAlpha(ringColor, a * sel.coerceIn(0f, 1f))
                    stroke.strokeWidth = 3f * d
                    c.drawCircle(x, y, radius + 4f * d, stroke)
                }
            } else if (app != null) {
                fill.color = Retro.withAlpha(Retro.blend(Retro.CHIP, ringColor, sel), a)
                c.drawCircle(x, y, radius, fill)
                stroke.color = Retro.withAlpha(ringColor, a * (0.35f + 0.65f * sel))
                stroke.strokeWidth = 1.5f * d
                c.drawCircle(x, y, radius, stroke)
                Glyph.draw(c, app, x, y, radius * 0.9f, Retro.withAlpha(Retro.blend(Retro.INK, Retro.BG, sel), a))
            } else {
                if (sel > 0.01f) {
                    fill.color = Retro.withAlpha(ringColor, a * sel.coerceIn(0f, 1f))
                    c.drawCircle(x, y, radius, fill)
                }
                dashed.color = Retro.withAlpha(Retro.DASH, a * (1f - sel.coerceIn(0f, 1f)))
                c.drawCircle(x, y, radius, dashed)
                stroke.color = Retro.withAlpha(Retro.blend(Retro.FAINT, Retro.BG, sel), a)
                stroke.strokeWidth = 1.6f * d
                val k = radius * 0.32f
                c.drawLine(x - k, y, x + k, y, stroke)
                c.drawLine(x, y - k, x, y + k, stroke)
            }
        }
    }

    private fun drawFinger(c: Canvas) {
        val a = bloom.value.coerceIn(0f, 1f)
        if (!dragging || a <= 0.01f) return
        val col = if (cat >= 0) Retro.RING[cat] else Retro.INK
        stroke.color = Retro.withAlpha(col, 0.4f * a)
        stroke.strokeWidth = 2f * d
        c.drawLine(ax, ay, fx, fy, stroke)
        fill.color = Retro.withAlpha(Retro.INK, 0.14f * a)
        c.drawCircle(fx, fy, 23f * d, fill)
        stroke.color = Retro.withAlpha(Retro.INK, 0.45f * a)
        stroke.strokeWidth = 1f * d
        c.drawCircle(fx, fy, 23f * d, stroke)
    }

    private fun drawPuck(c: Canvas) {
        val b = bloom.value.coerceIn(0f, 1f)
        stroke.color = Retro.withAlpha(Retro.DASH, 1f - b)
        stroke.strokeWidth = 1.5f * d
        c.drawCircle(ax, ay, 44f * d, stroke)
        val col = if (cat >= 0) Retro.blend(Retro.INK, Retro.RING[cat], catHi[cat].value) else Retro.INK
        fill.color = col
        c.drawCircle(ax, ay, 32f * d * (1f - 0.18f * press.value), fill)
    }

    /** Returns true while the reveal is animating. */
    private fun drawReveal(c: Canvas, now: Long): Boolean {
        val app = revealApp ?: return false
        val alpha = if (revealing) 1f else revealFade.value.coerceIn(0f, 1f)
        if (alpha <= 0.01f) return false
        val t = if (revealing) ((now - revealStart).toFloat() / revealMs).coerceIn(0f, 1f) else 1f
        val eased = 1f - (1f - t).pow(3)
        val maxR = hypot(max(revealX, width - revealX), max(revealY, height - revealY))
        fill.color = Retro.withAlpha(Retro.RING[revealRing], alpha)
        c.drawCircle(revealX, revealY, lerp(28f * d, maxR, eased), fill)
        val ta = ((t - 0.4f) / 0.6f).coerceIn(0f, 1f) * alpha
        if (ta > 0f) {
            revealPaint.color = Retro.withAlpha(Retro.BG, ta)
            val shown = TextUtils.ellipsize(app.label, revealPaint, width - 64f * d, TextUtils.TruncateAt.END).toString()
            c.drawText(shown, width / 2f, height / 2f + 8f * d * (1f - ta), revealPaint)
        }
        if (revealing && t >= 1f && !revealLaunched) {
            revealLaunched = true
            val size = (56f * d).toInt()
            val bounds = Rect((revealX - size / 2).toInt(), (revealY - size / 2).toInt(), (revealX + size / 2).toInt(), (revealY + size / 2).toInt())
            post { host.openApp(app, bounds) }
            // Safety: if we never get paused (launch failed), fade back after a moment.
            postDelayed({ if (revealing) { revealing = false; revealFade.to(0f); invalidate() } }, 1500L)
        }
        return revealing || alpha > 0.01f
    }
}
