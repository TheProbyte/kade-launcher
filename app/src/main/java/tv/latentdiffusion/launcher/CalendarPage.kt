package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Swipe right from home: this month on a pane of frosted glass that slides over the home screen,
 * which stays visible through it (heavily blurred) and stays put while the pane moves.
 * The month sits low, under your thumb; the selected day's plans sit above it.
 * Tap a day for what's on, hold one to add something, swipe up/down on the month to change it,
 * swipe left (or back) to return home.
 */
@SuppressLint("ViewConstructor")
class CalendarPage(
    ctx: Context,
    private val store: Store,
    /** Draws the home screen as it looks right now, in screen coordinates (wallpaper included). */
    private val drawHome: (Canvas) -> Unit,
    private val askPermission: () -> Unit,
) : FrameLayout(ctx) {

    class Ev(val id: Long, val title: String, val begin: Long, val end: Long, val allDay: Boolean, val where: String?, val color: Int)

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())

    private val panel = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val year = TextView(ctx)
    private val todayBtn = TextView(ctx)
    private val weekRow = LinearLayout(ctx)
    private val month = MonthView(ctx)
    private val dayLabel = TextView(ctx)
    private val list = LinearLayout(ctx)
    private val scroll = ScrollView(ctx)

    private var shown: YearMonth = YearMonth.now()
    private var selected: LocalDate = LocalDate.now()
    private var byDay: Map<LocalDate, List<Ev>> = emptyMap()
    private var loadedFor: YearMonth? = null
    private var loadGen = 0
    private val weekStart = WeekFields.of(Locale.getDefault()).firstDayOfWeek

    var isOpen = false
        private set

    /** The pane's width (the screen), its clear bevelled edge, and the soft shadow it casts past that. */
    private val paneW get() = resources.displayMetrics.widthPixels
    private val bevel = 0
    private val shadowW = (26f * d).toInt()
    /** How far in from the pane's edge the frost thins out into clear glass. */
    private val clearW = 34f * d
    private val fullW get() = (paneW + bevel + shadowW).toFloat()

    init {
        visibility = INVISIBLE
        translationX = -(resources.displayMetrics.widthPixels + 40f * d)

        panel.orientation = LinearLayout.VERTICAL
        panel.isClickable = true
        addView(panel, LayoutParams(resources.displayMetrics.widthPixels, LayoutParams.MATCH_PARENT, Gravity.START))
        setWillNotDraw(false)
        clipChildren = true

        // Top: the selected day's plans, settled toward the month below so they're close to your thumb.
        list.orientation = LinearLayout.VERTICAL
        list.gravity = Gravity.BOTTOM
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        scroll.isFillViewport = true
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // Month and year, and a way back to today.
        val head = LinearLayout(ctx)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.BOTTOM
        title.typeface = Fonts.display
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 36f)
        title.setTextColor(Retro.INK)
        title.isSingleLine = true
        head.addView(title)
        year.typeface = Fonts.body
        year.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        year.setTextColor(Retro.DIM)
        year.setPadding(dp(10), 0, 0, dp(6))
        head.addView(year, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        todayBtn.text = "Today"
        todayBtn.typeface = Fonts.bodyMedium
        todayBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        todayBtn.setTextColor(Retro.INK)
        todayBtn.background = GradientDrawable().apply {
            cornerRadius = 40f * d
            setStroke(dp(1).coerceAtLeast(1), Retro.withAlpha(Retro.INK, 0.3f))
        }
        todayBtn.setPadding(dp(14), dp(6), dp(14), dp(6))
        todayBtn.setOnClickListener { goTo(YearMonth.now(), LocalDate.now(), 0) }
        head.addView(todayBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8)
        })
        panel.addView(head, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        })

        // S M T W T F S
        weekRow.orientation = LinearLayout.HORIZONTAL
        for (k in 0 until 7) {
            val t = TextView(ctx)
            t.text = weekStart.plus(k.toLong()).getDisplayName(TextStyle.NARROW, Locale.getDefault())
            t.typeface = Fonts.bodyMedium
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            t.letterSpacing = 0.12f
            t.setTextColor(Retro.DIM)
            t.gravity = Gravity.CENTER
            weekRow.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        panel.addView(weekRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(18); bottomMargin = dp(6)
        })
        panel.addView(month, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dayLabel.typeface = Fonts.bodyMedium
        dayLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        dayLabel.letterSpacing = 0.16f
        dayLabel.setTextColor(Retro.DIM)
        dayLabel.setPadding(0, 0, 0, dp(4))

        setOnApplyWindowInsetsListener { _, insets ->
            // Clear of the camera and the status bar even when it's hidden, and of the gesture bar.
            val top = max(
                insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top,
                insets.getInsets(WindowInsets.Type.displayCutout()).top,
            )
            val bottom = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            panel.setPadding(dp(24), top + dp(20), dp(24), bottom + dp(18))
            insets
        }
        showMonth()
    }

    // ---------------------------------------------------------------- opening and closing

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Wider than the screen: the bevel and shadow sit just past the pane's edge (off screen once it's open).
        super.onMeasure(MeasureSpec.makeMeasureSpec(fullW.toInt(), MeasureSpec.EXACTLY), heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // How much room the day's plans take when the month is compact (the month grows into it).
        if (expand == 0f && scroll.height > 0) agendaH = scroll.height.toFloat()
    }

    /** The pane follows a spring, so it keeps the speed you let go at and settles without a jolt. */
    private val slide = Spring(230f, 0.9f, 0.4f) { x -> setPane(x) }
    /** How far the pane has to move per finger movement, so it's fully out by the time your finger reaches the edge. */
    private var dragGain = 1f

    /** How far out the pane is, 0 (hidden) to 1 (covering the screen). */
    private val progress get() = (1f + translationX / fullW).coerceIn(0f, 1f)

    private fun setPane(x: Float) {
        translationX = x
        // The calendar drifts in a little behind the glass, and comes into view as it does.
        val p = progress
        panel.translationX = -(1f - p) * paneW * 0.07f
        panel.alpha = 0.3f + 0.7f * p
        invalidate()
    }

    /** The first move of a swipe right on home ([fromX]: where the finger is): get ready off-screen to the left. */
    fun beginDrag(fromX: Float) {
        slide.stop()
        refreshGlass()
        if (!isOpen) {
            loadedFor = null // fresh events each time it opens
            val now = YearMonth.now()
            if (shown != now || selected != LocalDate.now()) { shown = now; selected = LocalDate.now(); showMonth() }
            setPane(-fullW)
        }
        dragGain = (fullW / max(1f, paneW - fromX)).coerceIn(1f, 1.9f)
        visibility = VISIBLE
        load(shown)
    }

    /** Follows the finger: [dx] is how far it has moved right. */
    fun dragTo(dx: Float) {
        setPane(min(0f, -fullW + dx * dragGain))
    }

    /** Let go: open if it's mostly out or flicked open, otherwise slide back. */
    fun release(vx: Float) {
        val v = vx * dragGain
        if (vx > 500f * d || (progress > 0.42f && vx > -300f * d)) open(v) else close(v)
    }

    fun open(v: Float = 0f) {
        isOpen = true
        visibility = VISIBLE
        slide.start(translationX, v, 0f) {}
    }

    fun close(v: Float = 0f) {
        isOpen = false
        slide.start(translationX, min(v, 0f), -fullW) { if (!isOpen) visibility = INVISIBLE }
    }

    /** Closes straight away (pressing Home). */
    fun closeNow() {
        isOpen = false
        slide.stop()
        setPane(-fullW)
        visibility = INVISIBLE
    }

    /** A small spring (stiffness in 1/s², damping ratio), stepped each frame; never overshoots past fully open. */
    private inner class Spring(
        val k: Float,
        val zeta: Float,
        /** How close counts as there, and how slow counts as stopped, in this spring's own units. */
        val eps: Float,
        val apply: (Float) -> Unit,
    ) : android.view.Choreographer.FrameCallback {
        private var x = 0f
        private var v = 0f
        private var target = 0f
        private var last = 0L
        private var running = false
        private var done: () -> Unit = {}
        var maxX = 0f
        var minX = -Float.MAX_VALUE

        fun start(from: Float, velocity: Float, to: Float, onDone: () -> Unit) {
            x = from; v = velocity; target = to; done = onDone
            if (!running) {
                running = true
                last = 0L
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }

        /** Keeps going from wherever it is now (same speed), just toward a new target. */
        fun chase(to: Float, cur: Float) {
            target = to
            if (!running) {
                x = cur
                v = 0f
                running = true
                last = 0L
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }

        fun stop() {
            if (!running) return
            running = false
            android.view.Choreographer.getInstance().removeFrameCallback(this)
        }

        override fun doFrame(t: Long) {
            if (!running) return
            val dt = if (last == 0L) 1f / 60f else ((t - last) / 1e9f).coerceIn(0f, 1f / 24f)
            last = t
            val c = 2f * zeta * sqrt(k)
            val h = dt / 4f
            repeat(4) {
                v += (-k * (x - target) - c * v) * h
                x += v * h
                if (x > maxX) { x = maxX; if (v > 0f) v = 0f }
                if (x < minX) { x = minX; if (v < 0f) v = 0f }
            }
            if (abs(x - target) < eps && abs(v) < eps * 30f) {
                x = target
                running = false
                apply(x)
                done()
                return
            }
            apply(x)
            android.view.Choreographer.getInstance().postFrameCallback(this)
        }
    }

    // ---------------------------------------------------------------- the glass

    /** The home screen as it was when the pane came out (sharp), and the same deeply blurred and smoked. */
    private val content = android.graphics.RenderNode("calendar-home")
    private val behind = android.graphics.RenderNode("calendar-glass")
    private var behindOk = false
    private val loc = IntArray(2)
    private val veil = Paint()
    private val frost = Paint().apply { shader = GlassDrawable.noise(); alpha = 22 }
    private val clearMask = Paint()
    private val sheen = Paint()
    private val spec = Paint()
    private val specM = android.graphics.Matrix()
    private val shade = Paint()
    private var shadersFor = -1

    private fun refreshGlass() {
        val dm = HomeBackdrop.screenSize(context)
        val w = max(1, dm.first)
        val h = max(1, dm.second)
        content.setPosition(0, 0, w, h)
        val rc = content.beginRecording(w, h)
        try {
            drawHome(rc)
        } catch (e: Exception) {
        } finally {
            content.endRecording()
        }
        behind.setPosition(0, 0, w, h)
        val bc = behind.beginRecording(w, h)
        bc.drawRenderNode(content)
        behind.endRecording()
        val r = 34f * d
        behind.setRenderEffect(android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createColorFilterEffect(GLASS_TINT),
            android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP),
        ))
        behindOk = true
        background = null
        invalidate()
    }

    private fun edgeShaders(h: Int) {
        if (shadersFor == h) return
        shadersFor = h
        val x1 = paneW.toFloat()
        val x0 = x1 - clearW
        // The frost thins out smoothly toward the edge (no line where it changes).
        clearMask.shader = android.graphics.LinearGradient(x0, 0f, x1, 0f,
            intArrayOf(Color.TRANSPARENT, Retro.withAlpha(Color.BLACK, 0.14f), Retro.withAlpha(Color.BLACK, 0.5f), Retro.withAlpha(Color.BLACK, 0.78f)),
            floatArrayOf(0f, 0.4f, 0.78f, 1f), android.graphics.Shader.TileMode.CLAMP)
        clearMask.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
        // A soft sheen gathering at the edge, where the glass catches the light.
        sheen.shader = android.graphics.LinearGradient(x0 + clearW * 0.5f, 0f, x1, 0f,
            Color.TRANSPARENT, Retro.withAlpha(Color.WHITE, 0.09f), android.graphics.Shader.TileMode.CLAMP)
        // A fine highlight that slides along the edge as the pane moves.
        spec.shader = android.graphics.LinearGradient(0f, -h * 0.5f, 0f, h * 0.5f,
            intArrayOf(Retro.withAlpha(Color.WHITE, 0.06f), Retro.withAlpha(Color.WHITE, 0.32f), Retro.withAlpha(Color.WHITE, 0.06f)),
            floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP)
        shade.shader = android.graphics.LinearGradient(x1, 0f, x1 + shadowW, 0f,
            intArrayOf(Retro.withAlpha(Retro.BG, 0.24f), Retro.withAlpha(Retro.BG, 0.08f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.35f, 1f), android.graphics.Shader.TileMode.CLAMP)
    }

    override fun dispatchDraw(c: Canvas) {
        val w = paneW.toFloat()
        val h = height.toFloat()
        val glass = behindOk && c.isHardwareAccelerated
        if (glass) {
            // Keep what's behind exactly where it is on screen while the pane slides.
            getLocationOnScreen(loc)
            c.save()
            c.clipRect(0f, 0f, w, h)
            c.translate(-loc[0].toFloat(), -loc[1].toFloat())
            c.drawRenderNode(behind)
            c.restore()
            veil.color = Retro.withAlpha(Retro.BG, 0.2f)
        } else {
            veil.color = Retro.withAlpha(Retro.SHEET, 0.97f)
        }
        c.drawRect(0f, 0f, w, h, veil)
        c.drawRect(0f, 0f, w, h, frost)

        // The leading edge, while it's on screen: the frost thins into clear glass (the home screen shows
        // through sharper there, bent a touch), with a soft sheen and a fine highlight right at the edge.
        val edgeA = ((1f - progress) / 0.1f).coerceIn(0f, 1f)
        if (edgeA > 0.01f) {
            edgeShaders(height)
            if (glass) {
                val x0 = kotlin.math.floor(w - clearW)
                val sc = c.saveLayer(x0, 0f, w, h, null)
                c.save()
                c.translate(-loc[0].toFloat(), -loc[1].toFloat())
                c.scale(1.05f, 1f, loc[0] + w, 0f)
                c.drawRenderNode(content)
                c.restore()
                clearMask.alpha = (255 * edgeA).toInt()
                c.drawRect(x0 - 4f, 0f, w + 1f, h, clearMask) // covers the layer's every pixel
                c.restoreToCount(sc)
            }
            sheen.alpha = (255 * edgeA).toInt()
            c.drawRect(w - clearW, 0f, w, h, sheen)
            specM.setTranslate(0f, h * (0.25f + 0.5f * progress))
            spec.shader?.setLocalMatrix(specM)
            spec.alpha = (255 * edgeA).toInt()
            c.drawRect(w - 0.8f * d, 0f, w, h, spec)
            c.drawRect(w, 0f, w + shadowW, h, shade)
        }
        super.dispatchDraw(c)
    }

    // ---------------------------------------------------------------- touch: swipe left to close, pinch to expand

    private var downX = 0f
    private var downY = 0f
    private var closing = false
    private var lastX = 0f
    private var lastT = 0L
    private var vx = 0f
    private var pinchOwns = false

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        scaler.onTouchEvent(e)
        if (pinching || e.pointerCount > 1 || pinchOwns) {
            // Two fingers: the pinch owns this touch (what's under the fingers gets a cancel, once).
            if (!pinchOwns) {
                pinchOwns = true
                val cancel = MotionEvent.obtain(e)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
                closing = false
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) pinchOwns = false
            return true
        }
        return super.dispatchTouchEvent(e)
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; closing = false; lastX = e.rawX; lastT = e.eventTime; vx = 0f
                slide.stop()
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                if (!closing && dx < -16f * d && abs(dx) > abs(dy) * 1.3f) {
                    closing = true
                    downX = e.rawX - translationX
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!closing) {
            // A touch that started off the content (or after a pinch): don't leave the pane half-way.
            if ((e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) && isOpen && translationX != 0f) open()
            return super.onTouchEvent(e)
        }
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (e.eventTime > lastT) vx = (e.rawX - lastX) / ((e.eventTime - lastT) / 1000f) * 0.6f + vx * 0.4f
                lastX = e.rawX
                lastT = e.eventTime
                setPane(min(0f, e.rawX - downX))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                closing = false
                if (vx < -450f * d || (progress < 0.6f && vx < 300f * d)) close(vx) else open(vx)
            }
        }
        return true
    }

    // ---------------------------------------------------------------- pinch: the month fills the page with every day's plans

    /** 0 compact month (plans for one day below it) … 1 the whole page, with what's on in every day. */
    private var expand = 0f
    private var agendaH = 0f
    private var pinching = false
    private var pinchFrom = 0f
    private var pinchAcc = 1f
    /** Where the pinch says the month should be (the spring glides there). */
    private var pinchGoal = 0f
    private val grow = Spring(150f, 0.92f, 0.002f) { e -> setExpand(e) }.apply { maxX = 1f; minX = 0f }

    private val scaler = android.view.ScaleGestureDetector(ctx, object : android.view.ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(det: android.view.ScaleGestureDetector): Boolean {
            pinching = true
            pinchFrom = pinchGoal
            pinchAcc = 1f
            return true
        }

        override fun onScale(det: android.view.ScaleGestureDetector): Boolean {
            pinchAcc *= det.scaleFactor
            // The month follows the pinch through a spring: slow pinches track closely, quick ones still glide.
            pinchGoal = (pinchFrom + ln(pinchAcc) * 1.5f).coerceIn(0f, 1f)
            grow.chase(pinchGoal, expand)
            return true
        }

        override fun onScaleEnd(det: android.view.ScaleGestureDetector) {
            pinching = false
            val target = when {
                pinchAcc > 1.08f -> 1f
                pinchAcc < 0.93f -> 0f
                else -> if (expand > 0.5f) 1f else 0f
            }
            if (store.haptics != 0 && target != pinchFrom) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            pinchGoal = target
            grow.chase(target, expand) // carries on smoothly from where it is, whether or not you're still holding
        }
    }).apply { isQuickScaleEnabled = false }

    private fun setExpand(e: Float) {
        if (e == expand) return
        expand = e
        scroll.alpha = (1f - e * 1.6f).coerceIn(0f, 1f)
        month.requestLayout()
        month.invalidate()
    }

    /** From the full-page month, tapping a day brings back the compact month with that day's plans. */
    private fun collapse() {
        pinchGoal = 0f
        if (expand > 0f) grow.chase(0f, expand)
    }

    // ---------------------------------------------------------------- months

    private fun goTo(m: YearMonth, day: LocalDate, dir: Int) {
        if (m == shown && day == selected) return
        if (store.haptics != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        if (m == shown) { selected = day; showDay(); month.invalidate(); return }
        shown = m
        selected = day
        // The new month slides in from the side you swiped toward.
        month.animate().cancel()
        month.alpha = 0f
        month.translationY = dir * 28f * d
        month.animate().alpha(1f).translationY(0f).setDuration(260L).setInterpolator(DecelerateInterpolator(2f)).start()
        showMonth()
        load(m)
    }

    private fun showMonth() {
        title.text = shown.month.getDisplayName(TextStyle.FULL, Locale.getDefault())
        year.text = shown.year.toString()
        todayBtn.visibility = if (shown == YearMonth.now() && selected == LocalDate.now()) INVISIBLE else VISIBLE
        month.invalidate()
        showDay()
    }

    /** The first day shown in the grid (a full week row before the 1st if needed). */
    private fun gridStart(m: YearMonth): LocalDate {
        val first = m.atDay(1)
        val back = (first.dayOfWeek.value - weekStart.value + 7) % 7
        return first.minusDays(back.toLong())
    }

    // ---------------------------------------------------------------- events

    private fun hasPermission() = context.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Called after the calendar permission is granted (or anything changes). */
    fun reload() {
        loadedFor = null
        load(shown)
    }

    private fun load(m: YearMonth) {
        if (!hasPermission()) { byDay = emptyMap(); showDay(); month.invalidate(); return }
        if (loadedFor == m) return
        val gen = ++loadGen
        val start = gridStart(m)
        val zone = ZoneId.systemDefault()
        val begin = start.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = start.plusDays(42).atStartOfDay(zone).toInstant().toEpochMilli()
        val cr = context.contentResolver
        WORKER.execute {
            val map = HashMap<LocalDate, ArrayList<Ev>>()
            try {
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                    .appendPath(begin.toString()).appendPath(end.toString()).build()
                cr.query(uri, PROJ, "${CalendarContract.Instances.VISIBLE}=1", null, "${CalendarContract.Instances.BEGIN} ASC")?.use { cur ->
                    while (cur.moveToNext()) {
                        val allDay = cur.getInt(4) != 0
                        val col = cur.getInt(6).let { if (it == 0) Retro.RING[1] else it or 0xFF000000.toInt() }
                        val ev = Ev(cur.getLong(0), cur.getString(1)?.takeIf { it.isNotBlank() } ?: "(No title)",
                            cur.getLong(2), cur.getLong(3), allDay, cur.getString(5)?.takeIf { it.isNotBlank() }, col)
                        // All-day events are stored in UTC; timed ones in your time zone. Multi-day events mark each day.
                        val z = if (allDay) ZoneOffset.UTC else zone
                        var day = Instant.ofEpochMilli(ev.begin).atZone(z).toLocalDate()
                        val last = Instant.ofEpochMilli(max(ev.begin, ev.end - 1)).atZone(z).toLocalDate()
                        var n = 0
                        while (!day.isAfter(last) && n++ < 42) {
                            map.getOrPut(day) { ArrayList() }.add(ev)
                            day = day.plusDays(1)
                        }
                    }
                }
            } catch (e: Exception) { }
            main.post {
                if (gen != loadGen) return@post
                byDay = map
                loadedFor = m
                month.invalidate()
                showDay()
            }
        }
    }

    private val timeFmt: DateTimeFormatter
        get() = DateTimeFormatter.ofPattern(if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm a")

    /** What's on the selected day, under the month. */
    private fun showDay() {
        dayLabel.text = selected.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.getDefault())).uppercase()
        list.removeAllViews()
        list.addView(dayLabel)
        if (!hasPermission()) {
            list.addView(row("Show your events here", "Tap to allow calendar access", Retro.RING[1]) { askPermission() })
            return
        }
        val evs = byDay[selected].orEmpty()
        val zone = ZoneId.systemDefault()
        if (evs.isEmpty() && loadedFor != null) {
            val t = TextView(context)
            t.text = "Nothing planned."
            t.typeface = Fonts.body
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            t.setTextColor(Retro.FAINT)
            t.setPadding(0, dp(10), 0, dp(10))
            list.addView(t)
        }
        for (ev in evs) {
            val whenText = if (ev.allDay) "All day" else {
                val a = Instant.ofEpochMilli(ev.begin).atZone(zone)
                val b = Instant.ofEpochMilli(ev.end).atZone(zone)
                val from = if (a.toLocalDate() != selected) "…" else a.format(timeFmt)
                val to = if (b.toLocalDate() != selected) "…" else b.format(timeFmt)
                "$from – $to"
            }
            val sub = listOfNotNull(whenText, ev.where).joinToString("  ·  ")
            list.addView(row(ev.title, sub, Retro.blend(ev.color, Retro.INK, 0.35f)) { openEvent(ev) })
        }
        val add = TextView(context)
        add.text = "+  Add something"
        add.typeface = Fonts.bodyMedium
        add.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        add.setTextColor(Retro.RING[1])
        add.setPadding(0, dp(14), 0, dp(14))
        add.setOnClickListener { addEvent(selected) }
        list.addView(add)
        todayBtn.visibility = if (shown == YearMonth.now() && selected == LocalDate.now()) INVISIBLE else VISIBLE
    }

    private fun row(titleText: String, sub: String, color: Int, onTap: () -> Unit): View {
        val r = LinearLayout(context)
        r.orientation = LinearLayout.HORIZONTAL
        r.setPadding(0, dp(10), 0, dp(10))
        val bar = View(context)
        bar.background = GradientDrawable().apply { setColor(color); cornerRadius = 2f * d }
        r.addView(bar, LinearLayout.LayoutParams(dp(3), ViewGroup.LayoutParams.MATCH_PARENT).apply { rightMargin = dp(14) })
        val col = LinearLayout(context)
        col.orientation = LinearLayout.VERTICAL
        val t = TextView(context)
        t.text = titleText
        t.typeface = Fonts.bodyMedium
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        t.setTextColor(Retro.INK)
        t.maxLines = 2
        t.ellipsize = TextUtils.TruncateAt.END
        col.addView(t)
        val s = TextView(context)
        s.text = sub
        s.typeface = Fonts.body
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        s.setTextColor(Retro.DIM)
        s.isSingleLine = true
        s.ellipsize = TextUtils.TruncateAt.END
        s.setPadding(0, dp(2), 0, 0)
        col.addView(s)
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.setOnClickListener { onTap() }
        return r
    }

    private fun openEvent(ev: Ev) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW)
                .setData(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, ev.id))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, ev.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, ev.end)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { }
    }

    private fun addEvent(day: LocalDate) {
        val zone = ZoneId.systemDefault()
        val start = day.atTime(LocalTime.of(9, 0)).atZone(zone).toInstant().toEpochMilli()
        try {
            context.startActivity(Intent(Intent.ACTION_INSERT)
                .setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 60 * 60 * 1000L)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { }
    }

    // ---------------------------------------------------------------- the month grid

    /**
     * Six weeks of days, drawn in one go. Compact: numbers with small dots for days with plans.
     * Pinched out: it grows to fill the page and each day lists what's on (all-day plans filled in,
     * timed ones with a dot), "+2" when there's more than fits. Tap a day, hold to add, swipe up/down
     * for the next/previous month.
     */
    private inner class MonthView(ctx: Context) : View(ctx) {
        private val num = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val chipText = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val circ = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val line = Paint()
        private val chip = Paint(Paint.ANTI_ALIAS_FLAG)
        private val chipRect = android.graphics.RectF()
        private val fitted = HashMap<String, String>()
        private var compactH = 0f

        private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val day = dayAt(e.x, e.y) ?: return false
                val m = YearMonth.from(day)
                val wasExpanded = expand > 0.5f
                goTo(m, day, if (m.isAfter(shown)) 1 else -1)
                if (wasExpanded) collapse()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                val day = dayAt(e.x, e.y) ?: return
                if (store.haptics != 0) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                addEvent(day)
            }
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
                if (abs(velocityY) < 500f * d || abs(velocityY) < abs(velocityX) * 1.2f) return false
                val next = velocityY < 0
                val m = if (next) shown.plusMonths(1) else shown.minusMonths(1)
                val today = LocalDate.now()
                goTo(m, if (YearMonth.from(today) == m) today else m.atDay(1), if (next) 1 else -1)
                return true
            }
        })

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            compactH = w / 7f * 0.9f * 6
            setMeasuredDimension(w, (compactH + expand * agendaH).toInt())
        }

        private fun dayAt(x: Float, y: Float): LocalDate? {
            if (width == 0 || height == 0) return null
            val col = (x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = (y / (height / 6f)).toInt().coerceIn(0, 5)
            return gridStart(shown).plusDays((row * 7 + col).toLong())
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

        private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        /** [text] cut to fit [w] (kept, so pinching doesn't measure the same titles every frame). */
        private fun fit(text: String, w: Float): String {
            val key = "${w.toInt()}|$text"
            fitted[key]?.let { return it }
            if (fitted.size > 600) fitted.clear()
            val out = TextUtils.ellipsize(text, chipText, w, TextUtils.TruncateAt.END).toString()
            fitted[key] = out
            return out
        }

        override fun onDraw(c: Canvas) {
            val e = expand
            val cw = width / 7f
            val ch = height / 6f
            val start = gridStart(shown)
            val today = LocalDate.now()
            val compactCh = if (compactH > 0f) compactH / 6f else ch
            val r = lerp(min(cw, compactCh) * 0.36f, 11.5f * d, e)
            num.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, lerp(17f, 12.5f, e), resources.displayMetrics)
            val fm = num.fontMetrics
            val dotsA = (1f - e * 2f).coerceIn(0f, 1f)
            val chipsA = (e * 2f - 1f).coerceIn(0f, 1f)

            // Light lines between the days once it's a full page, like a wall calendar.
            if (e > 0.01f) {
                line.color = Retro.withAlpha(Retro.INK, 0.08f * e)
                for (row in 0 until 6) c.drawRect(0f, row * ch, width.toFloat(), row * ch + 1f, line)
                for (col in 1 until 7) c.drawRect(col * cw, 0f, col * cw + 1f, height.toFloat(), line)
            }
            chipText.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
            chipText.typeface = Fonts.bodyMedium
            val chipH = 15f * d
            val chipGap = 2f * d

            for (i in 0 until 42) {
                val day = start.plusDays(i.toLong())
                val rowTop = (i / 7) * ch
                val cx = (i % 7 + 0.5f) * cw
                val cy = lerp(rowTop + ch * 0.42f, rowTop + 14f * d, e)
                val inMonth = YearMonth.from(day) == shown
                val isToday = day == today
                val isSel = day == selected
                if (isToday) {
                    circ.color = Retro.RING[1]
                    c.drawCircle(cx, cy, r, circ)
                } else if (isSel && e < 0.99f) {
                    ring.strokeWidth = 1.5f * d
                    ring.color = Retro.withAlpha(Retro.INK, 0.55f * (1f - e))
                    c.drawCircle(cx, cy, r, ring)
                }
                num.typeface = if (isToday || isSel) Fonts.bodyMedium else Fonts.body
                num.color = when {
                    isToday -> Retro.BG
                    inMonth -> Retro.INK
                    else -> Retro.FAINT
                }
                c.drawText(day.dayOfMonth.toString(), cx, cy - (fm.ascent + fm.descent) / 2f, num)
                val evs = byDay[day] ?: continue
                if (dotsA > 0.01f) {
                    // Compact: up to three dots for what's on that day.
                    val n = min(3, evs.size)
                    val gap = 7f * d
                    val y = rowTop + compactCh * 0.86f
                    for (k in 0 until n) {
                        dot.color = Retro.withAlpha(Retro.blend(evs[k].color, Retro.INK, 0.35f), (if (inMonth) 1f else 0.45f) * dotsA)
                        c.drawCircle(cx + (k - (n - 1) / 2f) * gap, y, 2.3f * d, dot)
                    }
                }
                if (chipsA > 0.01f) {
                    // Full page: what's on, by name.
                    val left = (i % 7) * cw + 2.5f * d
                    val right = (i % 7 + 1) * cw - 2.5f * d
                    var y = rowTop + 29f * d
                    val room = ((ch - 31f * d) / (chipH + chipGap)).toInt().coerceAtLeast(0)
                    val show = if (evs.size > room) (room - 1).coerceAtLeast(0) else evs.size
                    val fade = chipsA * (if (inMonth) 1f else 0.5f)
                    for (k in 0 until show) {
                        val ev = evs[k]
                        val col = Retro.blend(ev.color, Retro.INK, 0.3f)
                        chipRect.set(left, y, right, y + chipH)
                        var tx = left + 4f * d
                        if (ev.allDay) {
                            chip.color = Retro.withAlpha(Retro.blend(ev.color, Retro.BG, 0.35f), 0.9f * fade)
                            c.drawRoundRect(chipRect, 3f * d, 3f * d, chip)
                        } else {
                            dot.color = Retro.withAlpha(col, fade)
                            c.drawCircle(left + 3f * d, y + chipH / 2f, 2.4f * d, dot)
                            tx = left + 8f * d
                        }
                        chipText.color = Retro.withAlpha(Retro.INK, fade)
                        val t = fit(ev.title, right - tx - 2f * d)
                        c.drawText(t, tx, y + chipH / 2f - (chipText.ascent() + chipText.descent()) / 2f, chipText)
                        y += chipH + chipGap
                    }
                    if (show < evs.size) {
                        chipText.color = Retro.withAlpha(Retro.DIM, fade)
                        c.drawText("+${evs.size - show}", left + 4f * d, y + chipH / 2f - (chipText.ascent() + chipText.descent()) / 2f, chipText)
                    }
                }
            }
        }
    }

    companion object {
        private val WORKER = Executors.newSingleThreadExecutor()
        /** Smoked glass: a little less color and light than what's behind. */
        private val GLASS_TINT = android.graphics.ColorMatrixColorFilter(android.graphics.ColorMatrix().apply {
            setSaturation(0.8f)
            postConcat(android.graphics.ColorMatrix(floatArrayOf(
                0.78f, 0f, 0f, 0f, 10f,
                0f, 0.78f, 0f, 0f, 9f,
                0f, 0f, 0.78f, 0f, 8f,
                0f, 0f, 0f, 1f, 0f,
            )))
        })
        private val PROJ = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DISPLAY_COLOR,
        )
    }
}
