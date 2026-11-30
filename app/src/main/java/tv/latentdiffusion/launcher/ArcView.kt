package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.TextPaint
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * The home screen: a clock, a dot, and a small arc of quick apps around the dot.
 * Tap a quick app to open it. Press the dot and drag: rings bloom out; slide onto one and its
 * slots fly out (the ring locks once you're past the names); let go on a slot to open it,
 * or slide back onto the dot to cancel.
 */
@SuppressLint("ViewConstructor")
class ArcView(context: Context, private val host: Host) : View(context) {

    interface Host {
        val prefs: Store
        fun slotApp(ring: Int, slot: Int): AppEntry?
        fun quickApp(index: Int): AppEntry?
        fun openApp(app: AppEntry, bounds: Rect)
        fun pickForSlot(ring: Int, slot: Int, editing: Boolean)
        fun pickForQuick(index: Int, editing: Boolean)
        fun openSearch()
        fun openSettings()
        fun backdropBitmap(): Bitmap?
    }

    private val d = resources.displayMetrics.density
    private val maxRings = Store.MAX_RINGS
    private val maxSlots = Store.MAX_SLOTS

    // Settings (refreshed by applySettings)
    private var rings = 3
    private var slots = 5
    private var quickN = 5
    private var speed = 1f
    private var catRadius = 150f * d
    private var slotRadius = 272f * d
    private val quickRadius = 100f * d
    private val slotR0 = 28f * d
    private val quickR0 = 24f * d
    private val cancelR = 52f * d

    // Geometry (px). Rings fan from the dot toward the middle of the screen,
    // tilted up or down when needed so everything stays on screen.
    private var ax = 0f
    private var ay = 0f
    private var side = 1f // 1 = rings fan left (dot on right half), -1 = fan right
    private var tilt = 0f
    private val edgeInset = 12f * d

    private fun catSpan() = when (rings) { 3 -> 45f; 4 -> 54f; else -> 60f }
    private fun catAngle(i: Int) = catSpan() - 2f * catSpan() * i / (rings - 1)
    private fun slotSpan() = 64f + 4f * (slots - 5)
    private fun slotAngle(j: Int) = slotSpan() - 2f * slotSpan() * j / (slots - 1)
    private fun quickAngle(i: Int) = if (quickN <= 1) 0f else { val s = if (quickN == 3) 50f else 72f; s - 2f * s * i / (quickN - 1) }

    // Springs
    private val bloom = Spring(0f, 300f, 0.7f)
    private val topFade = Spring(0f, 360f, 0.85f)
    private val press = Spring(0f, 500f, 0.5f)
    private val quickVis = Spring(1f, 320f, 0.75f)
    private val quickPressS = Array(Store.MAX_QUICK) { Spring(0f, 600f, 0.5f) }
    private val catP = Array(maxRings) { Spring(0f, 340f, 0.62f) }
    private val catHi = Array(maxRings) { Spring(0f, 520f, 0.55f) }
    private val slotP = Array(maxRings) { Array(maxSlots) { Spring(0f, 320f, 0.58f) } }
    private val slotSel = Array(maxRings) { Array(maxSlots) { Spring(0f, 560f, 0.5f) } }
    private val revealFade = Spring(0f, 200f, 1f)

    // Moving the dot (from Settings)
    private var placing = false
    private var placingGrab = false
    private val doneRect = RectF()

    // Drag state
    private var dragging = false
    private var fx = 0f
    private var fy = 0f
    private var fingerDist = 0f
    private var movedOut = false
    private var cat = -1
    private var slot = -1
    private var armSearch = false
    private var editArmed = false
    private var lastFrame = 0L

    // Quick-app press state
    private var quickDown = -1
    private var quickDownX = 0f
    private var quickDownY = 0f

    // Reveal (open) animation
    private var revealing = false
    private var revealStart = 0L
    private var revealLaunched = false
    private var revealApp: AppEntry? = null
    private var revealColor = Retro.RING[0]
    private var revealX = 0f
    private var revealY = 0f

    // Long presses
    private val editRunnable = Runnable {
        if (dragging && cat >= 0 && slot >= 0 && host.slotApp(cat, slot) != null) {
            editArmed = true
            buzz(LONG)
            invalidate()
        }
    }
    private val quickLongRunnable = Runnable {
        val i = quickDown
        if (i >= 0) {
            quickDown = -1
            quickPressS[i].to(0f)
            buzz(LONG)
            host.pickForQuick(i, host.quickApp(i) != null)
            invalidate()
        }
    }
    private var bgDownX = 0f
    private var bgDownY = 0f
    private var bgPressing = false
    private val bgRunnable = Runnable {
        if (bgPressing) {
            bgPressing = false
            buzz(LONG)
            host.openSettings()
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
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val grainPaint = Paint()
    private var grainReady = false
    private val clockPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 88f * d }
    private val datePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 16f * d }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 12f * d; letterSpacing = 0.16f }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 58f * d }
    private val catPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f * d; textAlign = Paint.Align.CENTER }
    private val revealPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 56f * d; textAlign = Paint.Align.CENTER }
    private val vibrator: Vibrator? = context.getSystemService(Vibrator::class.java)

    init {
        isHapticFeedbackEnabled = true
        applySettings()
    }

    /** Re-reads fonts, sizes, counts and the dot's spot from Settings. */
    fun applySettings() {
        val p = host.prefs
        rings = p.ringCount
        slots = p.slotCount
        quickN = p.quickCount
        speed = when (p.animSpeed) { 0 -> 0.72f; 2 -> 1.4f; else -> 1f }
        val scale = when (p.ringSize) { 0 -> 0.86f; 2 -> 1.12f; else -> 1f }
        catRadius = 150f * d * scale
        slotRadius = 272f * d * scale
        clockPaint.typeface = Fonts.clock(p.clockFont)
        clockPaint.textSize = (if (p.clockFont == 3 || p.clockFont == 1) 76f else 88f) * d
        labelPaint.typeface = Fonts.display
        catPaint.typeface = Fonts.display
        revealPaint.typeface = Fonts.display
        datePaint.typeface = Fonts.body
        hintPaint.typeface = Fonts.bodyMedium
        loadAnchor()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = loadAnchor()

    private fun loadAnchor() {
        if (width == 0) return
        val fxs = host.prefs.anchorX
        ax = when {
            fxs == -1f -> width - edgeInset
            fxs < 0f -> edgeInset
            else -> (fxs * width).coerceIn(edgeInset, width - edgeInset)
        }
        side = if (ax >= width / 2f) 1f else -1f
        ay = (host.prefs.anchorY * height).coerceIn(minY(), maxY())
        tilt = bestTilt()
        invalidate()
    }

    private fun minY() = height * 0.22f
    private fun maxY() = height - 70f * d

    private fun pt(r: Float, deg: Float, t: Float = tilt): PointF {
        val a = Math.toRadians((deg + t).toDouble())
        return PointF(ax - side * r * cos(a).toFloat(), ay - r * sin(a).toFloat())
    }

    private fun catPt(i: Int) = pt(catRadius, catAngle(i))
    private fun slotPt(j: Int) = pt(slotRadius, slotAngle(j))
    private fun quickPt(i: Int) = pt(quickRadius, quickAngle(i))

    /** Smallest tilt (degrees) that keeps every slot, ring name and quick app on screen. */
    private fun bestTilt(): Float {
        val top = 40f * d
        val bottom = height - 40f * d
        val pad = 30f * d
        var best = 0f
        var bestOver = Float.MAX_VALUE
        for (k in 0..140) {
            val t = if (k % 2 == 0) k / 2f else -(k + 1) / 2f // 0, -1, 1, -2, 2, ...
            var over = 0f
            fun check(r: Float, deg: Float) {
                val p = pt(r, deg, t)
                over += max(0f, top - (p.y - pad)) + max(0f, (p.y + pad) - bottom)
                over += max(0f, pad - p.x) + max(0f, p.x + pad - width)
            }
            for (j in 0 until slots) check(slotRadius, slotAngle(j))
            for (i in 0 until rings) check(catRadius, catAngle(i))
            for (i in 0 until quickN) check(quickRadius, quickAngle(i))
            if (over < 0.5f) return t
            if (over < bestOver) { bestOver = over; best = t }
        }
        return best
    }

    /** The finger's angle in the fan's own frame (0 = straight toward the middle, + = up). */
    private fun fanAngle(x: Float, y: Float): Float {
        val dx = side * (ax - x)
        val dy = ay - y
        return Math.toDegrees(atan2(dy, dx).toDouble()).toFloat() - tilt
    }

    private fun nearestCat(ang: Float): Int {
        val gap = if (rings > 1) 2f * catSpan() / (rings - 1) else 90f
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 0 until rings) {
            val dd = abs(ang - catAngle(i))
            if (dd < bestD) { bestD = dd; best = i }
        }
        return if (bestD <= max(22f, gap / 2f + 6f)) best else -1
    }

    private fun nearestSlot(ang: Float): Int {
        val gap = 2f * slotSpan() / (slots - 1)
        var best = -1
        var bestD = Float.MAX_VALUE
        for (j in 0 until slots) {
            val dd = abs(ang - slotAngle(j))
            if (dd < bestD) { bestD = dd; best = j }
        }
        return if (bestD <= gap / 2f + 8f) best else -1
    }

    // ---------------------------------------------------------------- haptics

    private fun buzz(kind: Int) {
        when (host.prefs.haptics) {
            0 -> return
            2 -> {
                val effect = when (kind) {
                    TICK -> VibrationEffect.EFFECT_CLICK
                    LONG -> VibrationEffect.EFFECT_HEAVY_CLICK
                    else -> VibrationEffect.EFFECT_DOUBLE_CLICK
                }
                try { vibrator?.vibrate(VibrationEffect.createPredefined(effect)) } catch (e: Exception) { }
            }
            else -> {
                val c = when (kind) {
                    TICK -> if (Build.VERSION.SDK_INT >= 34) HapticFeedbackConstants.SEGMENT_TICK else HapticFeedbackConstants.CLOCK_TICK
                    LONG -> HapticFeedbackConstants.LONG_PRESS
                    else -> HapticFeedbackConstants.CONFIRM
                }
                performHapticFeedback(c)
            }
        }
    }

    // ---------------------------------------------------------------- touch

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val now = SystemClock.uptimeMillis()
        if (placing) { onPlacingTouch(e); return true }
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (revealing) return true
                if (hypot(e.x - ax, e.y - ay) < cancelR + 6f * d) {
                    startDrag(e.x, e.y, now)
                    return true
                }
                val qi = quickHit(e.x, e.y)
                if (qi >= 0) {
                    quickDown = qi
                    quickDownX = e.x
                    quickDownY = e.y
                    quickPressS[qi].to(1f)
                    postDelayed(quickLongRunnable, 550L)
                    invalidate()
                    return true
                }
                bgPressing = true
                bgDownX = e.x
                bgDownY = e.y
                postDelayed(bgRunnable, 600L)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (bgPressing && hypot(e.x - bgDownX, e.y - bgDownY) > 12f * d) cancelBg()
                if (quickDown >= 0 && hypot(e.x - quickDownX, e.y - quickDownY) > 16f * d) cancelQuick()
                if (dragging) onDragMove(e.x, e.y, now)
                return true
            }
            MotionEvent.ACTION_UP -> {
                cancelBg()
                if (quickDown >= 0) {
                    val i = quickDown
                    cancelQuick()
                    val app = host.quickApp(i)
                    if (app != null) startReveal(app, Retro.QUICK, quickPt(i), now) else host.pickForQuick(i, false)
                }
                if (dragging) onDragEnd(now)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelBg()
                cancelQuick()
                if (dragging) endDrag(now)
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun quickHit(x: Float, y: Float): Int {
        if (quickN <= 0) return -1
        for (i in 0 until quickN) if (hypot(x - quickPt(i).x, y - quickPt(i).y) < quickR0 + 8f * d) return i
        return -1
    }

    private fun cancelBg() {
        bgPressing = false
        removeCallbacks(bgRunnable)
    }

    private fun cancelQuick() {
        if (quickDown >= 0) quickPressS[quickDown].to(0f)
        quickDown = -1
        removeCallbacks(quickLongRunnable)
        invalidate()
    }

    private fun startDrag(x: Float, y: Float, now: Long) {
        dragging = true
        fx = x
        fy = y
        fingerDist = 0f
        movedOut = false
        cat = -1
        slot = -1
        armSearch = false
        editArmed = false
        bloom.to(1f)
        topFade.to(1f)
        press.to(1f)
        quickVis.to(0f)
        for (i in 0 until rings) catP[i].to(1f, i * 40L, now)
        buzz(TICK)
        invalidate()
    }

    private fun onDragMove(x: Float, y: Float, now: Long) {
        fx = x
        fy = y
        fingerDist = hypot(x - ax, y - ay)
        if (fingerDist > 90f * d) movedOut = true
        val ang = fanAngle(x, y)
        val switchR = (catRadius + slotRadius) / 2f

        var newCat: Int
        var newSlot = -1
        when {
            fingerDist < cancelR -> newCat = -1 // back on the dot: cancel
            fingerDist < switchR -> newCat = nearestCat(ang) // inner band: choose a ring
            else -> {
                // Outer band: the ring is locked, so you can sweep across to any of its slots.
                newCat = if (cat >= 0) cat else nearestCat(ang)
                if (newCat >= 0) newSlot = nearestSlot(ang)
            }
        }
        val screenAng = ang + tilt
        val newArm = newCat < 0 && fingerDist > 130f * d && screenAng > 66f && screenAng < 114f

        if (newCat != cat) {
            if (cat >= 0) {
                catHi[cat].to(0f)
                for (j in 0 until slots) { slotP[cat][j].to(0f); slotSel[cat][j].to(0f) }
            }
            if (newCat >= 0) {
                catHi[newCat].to(1f)
                for (j in 0 until slots) slotP[newCat][j].to(1f, j * 30L, now)
            }
            cat = newCat
            slot = -1
            removeCallbacks(editRunnable)
            editArmed = false
            buzz(TICK)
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
                buzz(TICK)
                if (host.slotApp(cat, slot) != null) postDelayed(editRunnable, 650L)
            }
        }
        if (newArm != armSearch) {
            armSearch = newArm
            if (armSearch) buzz(TICK)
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
                app != null -> startReveal(app, Retro.RING[c], origin, now)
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
        quickVis.to(1f, 120L, now)
        for (i in 0 until maxRings) {
            catP[i].to(0f, (rings - 1 - i).coerceAtLeast(0) * 25L, now)
            catHi[i].to(0f)
            for (j in 0 until maxSlots) { slotP[i][j].to(0f); slotSel[i][j].to(0f) }
        }
        cat = -1
        slot = -1
        invalidate()
    }

    private fun startReveal(app: AppEntry, color: Int, origin: PointF, now: Long) {
        revealing = true
        revealLaunched = false
        revealStart = now
        revealApp = app
        revealColor = color
        revealX = origin.x
        revealY = origin.y
        revealFade.snap(1f)
        buzz(CONFIRM)
        invalidate()
    }

    /** Called when the launcher comes back to the front: never replay the open animation. */
    fun onReturned() {
        if (revealLaunched) clearReveal()
    }

    /** Drops the color flood instantly (the app it opened now covers us). */
    fun clearReveal() {
        revealing = false
        revealApp = null
        revealFade.snap(0f)
        invalidate()
    }

    /** Home pressed while already home: put everything away. */
    fun reset() {
        val now = SystemClock.uptimeMillis()
        if (placing) stopPlacing()
        if (dragging) endDrag(now)
        if (revealing) { revealing = false; revealFade.to(0f) }
        invalidate()
    }

    // ---------------------------------------------------------------- moving the dot

    /** Shows the rings faintly and lets you drag the dot anywhere on the screen. */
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
        host.prefs.anchorX = ax / width
        host.prefs.anchorY = ay / height
        buzz(CONFIRM)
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
                buzz(TICK)
                invalidate()
            }
        }
    }

    private fun movePlacing(x: Float, y: Float) {
        ax = x.coerceIn(edgeInset, width - edgeInset)
        ay = y.coerceIn(minY(), maxY())
        val newSide = if (ax >= width / 2f) 1f else -1f
        if (newSide != side) buzz(TICK)
        side = newSide
        tilt = bestTilt()
        invalidate()
    }

    // ---------------------------------------------------------------- drawing

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
    private val padX get() = 32f * d
    private val topY get() = 84f * d

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        val raw = if (lastFrame == 0L) 1f / 60f else min((now - lastFrame) / 1000f, 1f / 20f)
        val dt = raw * speed
        lastFrame = now
        var moving = false
        moving = bloom.step(dt, now) or moving
        moving = topFade.step(dt, now) or moving
        moving = press.step(dt, now) or moving
        moving = quickVis.step(dt, now) or moving
        moving = revealFade.step(dt, now) or moving
        for (q in quickPressS) moving = q.step(dt, now) or moving
        for (i in 0 until maxRings) {
            moving = catP[i].step(dt, now) or moving
            moving = catHi[i].step(dt, now) or moving
            for (j in 0 until maxSlots) {
                moving = slotP[i][j].step(dt, now) or moving
                moving = slotSel[i][j].step(dt, now) or moving
            }
        }

        canvas.drawColor(Retro.BG)
        drawBackdrop(canvas)
        if (placing) {
            drawPlacing(canvas)
        } else {
            drawRestTop(canvas)
            drawDragTop(canvas)
        }
        drawRings(canvas)
        drawCategories(canvas)
        drawSlots(canvas)
        drawQuick(canvas)
        drawFinger(canvas)
        drawPuck(canvas)
        if (drawReveal(canvas, now)) moving = true

        if (moving) postInvalidateOnAnimation() else lastFrame = 0L
    }

    private fun drawBackdrop(c: Canvas) {
        val mode = host.prefs.backdrop
        if (mode == 0) return
        if (mode == 2) {
            val bmp = host.backdropBitmap()
            if (bmp != null) {
                val vw = width.toFloat()
                val vh = height.toFloat()
                val scale = max(vw / bmp.width, vh / bmp.height)
                val sw = vw / scale
                val sh = vh / scale
                val sx = (bmp.width - sw) / 2f
                val sy = (bmp.height - sh) / 2f
                c.drawBitmap(bmp, Rect(sx.toInt(), sy.toInt(), (sx + sw).toInt(), (sy + sh).toInt()), RectF(0f, 0f, vw, vh), bmpPaint)
                fill.color = Retro.withAlpha(Retro.BG, 0.55f)
                c.drawRect(0f, 0f, vw, vh, fill)
            }
        }
        if (!grainReady) {
            val n = 192
            val g = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            val px = IntArray(n * n) { val v = Random.nextInt(256); Color.argb(255, v, v, v) }
            g.setPixels(px, 0, n, 0, 0, n, n)
            grainPaint.shader = BitmapShader(g, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
            grainPaint.alpha = 22
            grainReady = true
        }
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), grainPaint)
    }

    private fun timeText(): String =
        SimpleDateFormat(if (DateFormat.is24HourFormat(context)) "H:mm" else "h:mm", Locale.getDefault()).format(Date())

    private fun drawPlacing(c: Canvas) {
        datePaint.color = Retro.DIM
        datePaint.textSize = 13f * d
        c.drawText("SETTINGS", padX, topY + 14f * d, datePaint)
        labelPaint.color = Retro.INK
        c.drawText("Move the dot", padX - 2f * d, topY + 76f * d, labelPaint)
        datePaint.textSize = 15f * d
        c.drawText("Drag it anywhere your thumb rests.", padX, topY + 110f * d, datePaint)
        c.drawText("The rings fan toward the middle.", padX, topY + 132f * d, datePaint)
        datePaint.textSize = 16f * d
        val w = 104f * d
        val h = 48f * d
        doneRect.set(padX, topY + 156f * d, padX + w, topY + 156f * d + h)
        fill.color = Retro.RING[0]
        c.drawRoundRect(doneRect, h / 2f, h / 2f, fill)
        hintPaint.textAlign = Paint.Align.CENTER
        hintPaint.textSize = 15f * d
        hintPaint.letterSpacing = 0.04f
        hintPaint.color = Retro.BG
        val fm = hintPaint.fontMetrics
        c.drawText("Done", doneRect.centerX(), doneRect.centerY() - (fm.ascent + fm.descent) / 2f, hintPaint)
        hintPaint.textAlign = Paint.Align.LEFT
        hintPaint.textSize = 12f * d
        hintPaint.letterSpacing = 0.16f
        for (i in 0 until rings) {
            val p = catPt(i)
            catPaint.color = Retro.withAlpha(Retro.RING[i], 0.7f)
            val cfm = catPaint.fontMetrics
            c.drawText(host.prefs.name(i), p.x, p.y - (cfm.ascent + cfm.descent) / 2f, catPaint)
        }
        dashed.color = Retro.DASH
        for (j in 0 until slots) { val p = slotPt(j); c.drawCircle(p.x, p.y, slotR0, dashed) }
    }

    private fun drawRestTop(c: Canvas) {
        val a = 1f - topFade.value.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        c.save()
        c.translate(0f, -14f * d * (1f - a))
        val date = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date())
        clockPaint.color = Retro.withAlpha(Retro.INK, a)
        val clockBase = topY + 74f * d
        c.drawText(timeText(), padX - 4f * d, clockBase, clockPaint)
        datePaint.color = Retro.withAlpha(Retro.DIM, a)
        c.drawText(date, padX, clockBase + 34f * d, datePaint)
        val sy = clockBase + 56f * d
        for (k in Retro.STRIPE.indices) {
            fill.color = Retro.withAlpha(Retro.STRIPE[k], a)
            c.drawRect(padX + k * 30f * d, sy, padX + (k + 1) * 30f * d, sy + 6f * d, fill)
        }
        if (!host.prefs.anySlotFilled()) {
            hintPaint.color = Retro.withAlpha(Retro.FAINT, a)
            c.drawText("TAP A SMALL CIRCLE TO ADD A QUICK APP", padX, sy + 40f * d, hintPaint)
            c.drawText("HOLD THE DOT · DRAG TO A RING", padX, sy + 60f * d, hintPaint)
            c.drawText("FLICK UP FROM IT TO SEARCH", padX, sy + 80f * d, hintPaint)
            c.drawText("HOLD ANYWHERE ELSE FOR SETTINGS", padX, sy + 100f * d, hintPaint)
        }
        c.restore()
    }

    private fun drawDragTop(c: Canvas) {
        val a = topFade.value.coerceIn(0f, 1f)
        if (a <= 0.01f) return
        c.save()
        c.translate(0f, 14f * d * (1f - a))
        val slotApp = if (cat >= 0 && slot >= 0) host.slotApp(cat, slot) else null
        val canceling = cat < 0 && !armSearch && movedOut && fingerDist < cancelR
        val crumb = when {
            cat >= 0 -> host.prefs.name(cat)
            armSearch -> "search"
            else -> "choose a ring"
        }
        val label = when {
            cat >= 0 && slot >= 0 -> slotApp?.label ?: "Empty"
            cat >= 0 -> host.prefs.name(cat)
            armSearch -> "Search"
            canceling -> "Cancel"
            else -> "· · ·"
        }
        val sub = when {
            cat >= 0 && slot >= 0 && slotApp != null && editArmed -> "let go to swap or clear"
            cat >= 0 && slot >= 0 && slotApp != null -> "let go to open · hold to change"
            cat >= 0 && slot >= 0 -> "let go to pick an app for this slot"
            cat >= 0 -> host.slotApp(cat, 0)?.let { "let go: ${it.label} · or slide out" } ?: "slide out to fill a slot"
            armSearch -> "let go to search"
            canceling -> "let go to close"
            else -> "slide to a ring · flick up to search"
        }
        datePaint.color = Retro.withAlpha(Retro.DIM, a)
        datePaint.textSize = 13f * d
        c.drawText("${timeText()} · $crumb", padX, topY + 14f * d, datePaint)
        labelPaint.color = Retro.withAlpha(if (cat >= 0) Retro.RING[cat] else Retro.INK, a)
        val shown = TextUtils.ellipsize(label, labelPaint, width - 2 * padX, TextUtils.TruncateAt.END).toString()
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
        stroke.color = Retro.withAlpha(Retro.BAND, a * 0.92f)
        stroke.strokeWidth = 60f * d
        c.drawCircle(ax, ay, slotRadius * (0.5f + 0.5f * b), stroke)
        stroke.color = Retro.withAlpha(Retro.GUIDE, a)
        stroke.strokeWidth = 1f * d
        c.drawCircle(ax, ay, catRadius * (0.4f + 0.6f * b), stroke)
        if (dragging) {
            stroke.color = Retro.withAlpha(Retro.GUIDE, a * 0.8f)
            c.drawCircle(ax, ay, cancelR, stroke)
        }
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
            c.drawText(host.prefs.name(i), x, y - (fm.ascent + fm.descent) / 2f, catPaint)
            c.restore()
        }
    }

    private fun drawAppCircle(c: Canvas, app: AppEntry?, x: Float, y: Float, radius: Float, a: Float, sel: Float, ringColor: Int) {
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

    private fun drawSlots(c: Canvas) {
        for (r in 0 until rings) for (j in 0 until slots) {
            val p = slotP[r][j].value
            if (p <= 0.01f) continue
            val from = catPt(r)
            val to = slotPt(j)
            val sel = slotSel[r][j].value
            val radius = slotR0 * (0.4f + 0.6f * p) * (1f + 0.22f * sel)
            drawAppCircle(c, host.slotApp(r, j), lerp(from.x, to.x, p), lerp(from.y, to.y, p), radius, p.coerceIn(0f, 1f), sel, Retro.RING[r])
        }
    }

    private fun drawQuick(c: Canvas) {
        val v = quickVis.value
        if (quickN <= 0 || v <= 0.01f || placing) return
        for (i in 0 until quickN) {
            val target = quickPt(i)
            val x = lerp(ax, target.x, v)
            val y = lerp(ay, target.y, v)
            val pr = quickPressS[i].value
            val radius = quickR0 * (0.5f + 0.5f * v) * (1f - 0.12f * pr)
            drawAppCircle(c, host.quickApp(i), x, y, radius, v.coerceIn(0f, 1f), pr * 0.5f, Retro.QUICK)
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
        if (quickN <= 0) {
            stroke.color = Retro.withAlpha(Retro.DASH, 1f - b)
            stroke.strokeWidth = 1.5f * d
            c.drawCircle(ax, ay, 44f * d, stroke)
        }
        val col = if (cat >= 0) Retro.blend(Retro.INK, Retro.RING[cat], catHi[cat].value) else Retro.INK
        fill.color = col
        c.drawCircle(ax, ay, 30f * d * (1f - 0.18f * press.value), fill)
    }

    /** Returns true while the reveal is animating. */
    private fun drawReveal(c: Canvas, now: Long): Boolean {
        val app = revealApp ?: return false
        val alpha = if (revealing) 1f else revealFade.value.coerceIn(0f, 1f)
        if (alpha <= 0.01f) return false
        val ms = 300f / speed
        val t = if (revealing) ((now - revealStart) / ms).coerceIn(0f, 1f) else 1f
        val eased = 1f - (1f - t).pow(3)
        val maxR = hypot(max(revealX, width - revealX), max(revealY, height - revealY))
        fill.color = Retro.withAlpha(revealColor, alpha)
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
            postDelayed({ if (revealing) { revealing = false; revealFade.to(0f); invalidate() } }, 1500L)
        }
        return revealing || alpha > 0.01f
    }

    companion object {
        private const val TICK = 0
        private const val LONG = 1
        private const val CONFIRM = 2
    }
}
