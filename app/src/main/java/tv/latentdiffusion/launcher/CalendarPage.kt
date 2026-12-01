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
import kotlin.math.min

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

    init {
        visibility = INVISIBLE
        translationX = -resources.displayMetrics.widthPixels.toFloat()

        panel.orientation = LinearLayout.VERTICAL
        panel.isClickable = true
        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        setWillNotDraw(false)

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

    private val screenW get() = (if (width > 0) width else resources.displayMetrics.widthPixels).toFloat()

    /** The first move of a swipe right on home: get ready off-screen to the left. */
    fun beginDrag() {
        animate().cancel()
        refreshGlass()
        if (!isOpen) {
            loadedFor = null // fresh events each time it opens
            val now = YearMonth.now()
            if (shown != now || selected != LocalDate.now()) { shown = now; selected = LocalDate.now(); showMonth() }
            translationX = -screenW
        }
        visibility = VISIBLE
        load(shown)
    }

    /** Follows the finger: [dx] is how far it has moved right. */
    fun dragTo(dx: Float) {
        translationX = min(0f, -screenW + dx)
        invalidate() // the glass keeps the home screen still behind it as the pane moves
    }

    /** Let go: open if it's mostly out or flicked open, otherwise slide back. */
    fun release(vx: Float) {
        val out = 1f + translationX / screenW
        if (vx > 600f * d || (out > 0.4f && vx > -400f * d)) open() else close()
    }

    fun open() {
        isOpen = true
        visibility = VISIBLE
        val dist = abs(translationX) / screenW
        animate().translationX(0f).setDuration((140 + 220 * dist).toLong()).setInterpolator(DecelerateInterpolator(2f))
            .setUpdateListener { invalidate() }.start()
    }

    fun close() {
        isOpen = false
        val dist = 1f - abs(translationX) / screenW
        animate().translationX(-screenW).setDuration((120 + 200 * dist).toLong()).setInterpolator(DecelerateInterpolator(1.6f))
            .setUpdateListener { invalidate() }
            .withEndAction { if (!isOpen) visibility = INVISIBLE }.start()
    }

    /** Closes straight away (pressing Home). */
    fun closeNow() {
        isOpen = false
        animate().cancel()
        translationX = -screenW
        visibility = INVISIBLE
    }

    // ---------------------------------------------------------------- the glass

    /** The home screen as it was when the pane came out, blurred deeply and tinted like smoked glass. */
    private val behind = android.graphics.RenderNode("calendar-glass")
    private var behindOk = false
    private val loc = IntArray(2)
    private val veil = Paint()
    private val frost = Paint().apply { shader = GlassDrawable.noise(); alpha = 22 }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun refreshGlass() {
        val dm = HomeBackdrop.screenSize(context)
        val w = max(1, dm.first)
        val h = max(1, dm.second)
        behind.setPosition(0, 0, w, h)
        val rc = behind.beginRecording(w, h)
        try {
            drawHome(rc)
        } catch (e: Exception) {
        } finally {
            behind.endRecording()
        }
        val r = 34f * d
        behind.setRenderEffect(android.graphics.RenderEffect.createChainEffect(
            android.graphics.RenderEffect.createColorFilterEffect(GLASS_TINT),
            android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP),
        ))
        behindOk = true
        background = null
        invalidate()
    }

    override fun dispatchDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (behindOk && c.isHardwareAccelerated) {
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
        // The pane's leading edge: a fine bright line and a soft shadow on the home screen beside it.
        if (translationX < -1f) {
            edge.color = Retro.withAlpha(Color.WHITE, 0.32f)
            c.drawRect(w - 1.2f * d, 0f, w, h, edge)
        }
        super.dispatchDraw(c)
    }

    // Swipe left anywhere on the page to close it, following the finger.
    private var downX = 0f
    private var downY = 0f
    private var closing = false
    private var lastX = 0f
    private var lastT = 0L
    private var vx = 0f

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; closing = false; lastX = e.rawX; lastT = e.eventTime; vx = 0f }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                if (!closing && dx < -16f * d && abs(dx) > abs(dy) * 1.3f) {
                    closing = true
                    downX = e.rawX
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!closing) return super.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                if (e.eventTime > lastT) vx = (e.rawX - lastX) / ((e.eventTime - lastT) / 1000f) * 0.6f + vx * 0.4f
                lastX = e.rawX
                lastT = e.eventTime
                translationX = min(0f, e.rawX - downX)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                closing = false
                if (vx < -500f * d || translationX < -screenW * 0.3f) close() else open()
            }
        }
        return true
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

    /** Six weeks of days, drawn in one go. Tap a day, hold to add, swipe up/down for the next/previous month. */
    private inner class MonthView(ctx: Context) : View(ctx) {
        private val num = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        private val circ = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                val day = dayAt(e.x, e.y) ?: return false
                val m = YearMonth.from(day)
                goTo(m, day, if (m.isAfter(shown)) 1 else -1)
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
            setMeasuredDimension(w, (w / 7f * 0.9f * 6).toInt())
        }

        private fun dayAt(x: Float, y: Float): LocalDate? {
            if (width == 0 || height == 0) return null
            val col = (x / (width / 7f)).toInt().coerceIn(0, 6)
            val row = (y / (height / 6f)).toInt().coerceIn(0, 5)
            return gridStart(shown).plusDays((row * 7 + col).toLong())
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(event: MotionEvent): Boolean = gestures.onTouchEvent(event)

        override fun onDraw(c: Canvas) {
            val cw = width / 7f
            val ch = height / 6f
            val start = gridStart(shown)
            val today = LocalDate.now()
            val r = min(cw, ch) * 0.36f
            num.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 17f, resources.displayMetrics)
            val fm = num.fontMetrics
            for (i in 0 until 42) {
                val day = start.plusDays(i.toLong())
                val cx = (i % 7 + 0.5f) * cw
                val cy = (i / 7) * ch + ch * 0.42f
                val inMonth = YearMonth.from(day) == shown
                val isToday = day == today
                val isSel = day == selected
                if (isToday) {
                    circ.color = Retro.RING[1]
                    c.drawCircle(cx, cy, r, circ)
                } else if (isSel) {
                    ring.strokeWidth = 1.5f * d
                    ring.color = Retro.withAlpha(Retro.INK, 0.55f)
                    c.drawCircle(cx, cy, r, ring)
                }
                num.typeface = if (isToday || isSel) Fonts.bodyMedium else Fonts.body
                num.color = when {
                    isToday -> Retro.BG
                    inMonth -> Retro.INK
                    else -> Retro.FAINT
                }
                c.drawText(day.dayOfMonth.toString(), cx, cy - (fm.ascent + fm.descent) / 2f, num)
                // Up to three dots for what's on that day.
                val evs = byDay[day] ?: continue
                val n = min(3, evs.size)
                val gap = 7f * d
                val y = (i / 7) * ch + ch * 0.86f
                for (k in 0 until n) {
                    dot.color = Retro.withAlpha(Retro.blend(evs[k].color, Retro.INK, 0.35f), if (inMonth) 1f else 0.45f)
                    c.drawCircle(cx + (k - (n - 1) / 2f) * gap, y, 2.3f * d, dot)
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
