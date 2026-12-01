package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.transition.AutoTransition
import android.transition.TransitionManager
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The glass bar while you arrange the home screen. Chips along the top pick any piece (even one
 * hidden under the bar — then drag anywhere to move it). With one picked: its look, its lettering,
 * and where it sits (with 1dp nudge arrows). "+ Add" opens the library of pieces. The bar folds
 * down to a slim strip, and hops to the top of the screen when the piece you're moving needs the room.
 */
@SuppressLint("ViewConstructor")
class WidgetBar(
    ctx: Context,
    private val store: Store,
    private val glassSource: () -> Pair<Bitmap, Bitmap>?,
    private val listener: Listener,
) : LinearLayout(ctx) {

    interface Listener {
        fun pieces(): List<HomeWidgets.Piece>?
        fun select(uid: Int)
        /** A style changed (already set on the piece): save and redraw. */
        fun changed()
        fun add(type: Int)
        fun remove()
        fun nudge(dx: Int, dy: Int)
        fun nudgeDone()
        fun align(v: Int)
        fun moveTo(where: Int)
        fun reset()
        fun done()
        /** Change the words of a "Your words" piece. */
        fun editText(p: HomeWidgets.Piece)
        /** Ask for Health Connect steps. */
        fun connectSteps()
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = (v * d).roundToInt()
    private var sel = -1
    private var tab = 0
    private var adding = false
    private var collapsed = false
    private var atTop = false
    private var flipping = false
    private var dragAlpha = 1f
    private var topInset = 0
    private var bottomInset = 0
    private var glass: GlassDrawable? = null

    private val grab = View(ctx)
    private val head = LinearLayout(ctx)
    private val chipScroll = HorizontalScrollView(ctx)
    private val chips = LinearLayout(ctx)
    private val body = LinearLayout(ctx)

    var isOpen = false
        private set

    init {
        orientation = VERTICAL
        isClickable = true
        visibility = GONE
        setOnApplyWindowInsetsListener { _, insets ->
            topInset = max(insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()).top,
                insets.getInsetsIgnoringVisibility(WindowInsets.Type.displayCutout()).top)
            bottomInset = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            applyPadding()
            insets
        }
        applyPadding()

        // The grabber: tap (or flick) to fold the bar down to a strip and back.
        val grabRow = FrameLayout(ctx)
        grab.background = GradientDrawable().apply { cornerRadius = 3f * d; setColor(Retro.withAlpha(Retro.INK, 0.35f)) }
        grabRow.addView(grab, FrameLayout.LayoutParams(dp(36f), dp(4f), Gravity.CENTER))
        grabRow.setOnClickListener { tick(); setCollapsed(!collapsed) }
        var downY = 0f
        grabRow.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> downY = e.rawY
                MotionEvent.ACTION_UP -> {
                    val dy = e.rawY - downY
                    val towardEdge = if (atTop) -dy else dy
                    if (towardEdge > 24f * d && !collapsed) { tick(); setCollapsed(true); return@setOnTouchListener true }
                    if (towardEdge < -24f * d && collapsed) { tick(); setCollapsed(false); return@setOnTouchListener true }
                    if (kotlin.math.abs(dy) < 10f * d) v.performClick()
                }
            }
            true
        }
        addView(grabRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(22f)))

        head.orientation = HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        addView(head, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        chipScroll.isHorizontalScrollBarEnabled = false
        chipScroll.overScrollMode = OVER_SCROLL_NEVER
        chips.orientation = HORIZONTAL
        chips.setPadding(0, dp(10f), 0, dp(2f))
        chipScroll.addView(chips)
        addView(chipScroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        body.orientation = VERTICAL
        addView(body, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun applyPadding() {
        if (atTop) setPadding(dp(22f), topInset + dp(4f), dp(22f), dp(10f))
        else setPadding(dp(22f), dp(4f), dp(22f), bottomInset + dp(10f))
    }

    fun show() {
        isOpen = true
        sel = -1
        tab = 0
        adding = false
        collapsed = false
        visibility = VISIBLE
        val src = glassSource()
        glass = if (src != null) GlassDrawable(this, src.first, src.second, 26f * d, d).also { it.flipped = atTop } else null
        background = glass ?: ColorDrawable(Retro.withAlpha(Retro.SHEET, 0.97f))
        rebuild(false)
        alpha = 0f
        translationY = (if (atTop) -80f else 80f) * d
        animate().translationY(0f).alpha(1f).setDuration(300L).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        animate().translationY((if (atTop) -80f else 80f) * d).alpha(0f).setDuration(200L)
            .withEndAction { if (!isOpen) visibility = GONE }.start()
    }

    /** A piece was picked on the home screen (-1: none). */
    fun select(uid: Int) {
        if (uid == sel && !adding) return
        val kindChanged = selKind() != kindOf(uid)
        sel = uid
        adding = false
        if (kindChanged || sel < 0) tab = 0
        rebuild(true)
    }

    /** The pieces changed (one added or removed): refresh the chips. */
    fun piecesChanged() {
        if (!isOpen) return
        val pls = listener.pieces()
        val uids = pls?.joinToString(",") { it.uid.toString() } ?: ""
        if (uids == shownUids) return
        if (pls?.none { it.uid == sel } == true) sel = -1
        rebuild(true)
    }

    private var shownUids = ""

    /** How much of the bottom of the screen the bar covers (0 when it's up top or closed). */
    fun coverBottom(): Int = if (isOpen && !atTop && visibility == VISIBLE) height else 0

    /** While a piece is moved the bar steps back a little. */
    fun dragging(on: Boolean) {
        dragAlpha = if (on) 0.55f else 1f
        if (!flipping) animate().alpha(dragAlpha).setDuration(160L).start()
    }

    /** Keeps the bar clear of [r] (the piece you're working on): hops to the other end of the screen if it's in the way. */
    fun avoid(r: RectF?) {
        if (r == null || !isOpen || flipping || height == 0) return
        val parentH = (parent as? View)?.height ?: return
        val m = 14f * d
        val myTop = if (atTop) 0f else (parentH - height).toFloat()
        val myBottom = myTop + height
        val covered = r.bottom + m > myTop && r.top - m < myBottom
        if (!covered) return
        val otherTop = if (atTop) (parentH - height).toFloat() else 0f
        val otherCovered = r.bottom + m > otherTop && r.top - m < otherTop + height
        if (!otherCovered) flipTo(!atTop)
    }

    private fun flipTo(top: Boolean) {
        if (top == atTop) return
        flipping = true
        val out = (if (atTop) -46f else 46f) * d
        animate().cancel()
        animate().alpha(0f).translationY(out).setDuration(130L).setInterpolator(DecelerateInterpolator()).withEndAction {
            atTop = top
            val lp = layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.gravity = if (atTop) Gravity.TOP else Gravity.BOTTOM
                layoutParams = lp
            }
            glass?.flipped = atTop
            applyPadding()
            translationY = (if (atTop) -46f else 46f) * d
            animate().alpha(dragAlpha).translationY(0f).setDuration(240L).setInterpolator(DecelerateInterpolator(2f))
                .withEndAction { flipping = false }.start()
        }.start()
    }

    private fun setCollapsed(on: Boolean) {
        if (collapsed == on) return
        collapsed = on
        rebuild(true)
    }

    private fun tick() {
        if (store.haptics != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun selPiece(): HomeWidgets.Piece? = listener.pieces()?.firstOrNull { it.uid == sel }
    private fun kindOf(uid: Int): Int = listener.pieces()?.firstOrNull { it.uid == uid }?.type ?: -1
    private fun selKind(): Int = selPiece()?.type ?: -1

    private fun animateNext() {
        val root = parent as? ViewGroup ?: return
        TransitionManager.beginDelayedTransition(root, AutoTransition().setDuration(200L).apply {
            excludeChildren(chipScroll, true)
        })
    }

    private fun rebuild(animated: Boolean) {
        if (animated && isLaidOut) animateNext()
        buildHead()
        buildChips()
        body.removeAllViews()
        chipScroll.visibility = if (collapsed || adding) GONE else VISIBLE
        body.visibility = if (collapsed) GONE else VISIBLE
        if (collapsed) return
        when {
            adding -> buildLibrary()
            selPiece() != null -> buildPiece(selPiece()!!)
            else -> buildNone()
        }
    }

    // ---------------------------------------------------------------- head

    private fun buildHead() {
        head.removeAllViews()
        val p = selPiece()
        val title = TextView(context)
        title.text = when {
            adding -> "Add a piece"
            p != null -> nameOf(p)
            else -> "Home widgets"
        }
        title.typeface = Fonts.display
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
        title.setTextColor(Retro.INK)
        title.maxLines = 1
        title.ellipsize = android.text.TextUtils.TruncateAt.END
        head.addView(title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        when {
            adding -> head.addView(action("Cancel", Retro.INK) { adding = false; rebuild(true) })
            collapsed -> Unit
            p != null -> head.addView(action("Remove", Retro.RING[3]) { listener.remove() })
            else -> head.addView(pillAction("+ Add") { adding = true; rebuild(true) })
        }
        head.addView(action("Done", Retro.RING[1]) { listener.done() })
    }

    private fun action(text: String, color: Int, onTap: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(color)
        setPadding(dp(14f), dp(8f), dp(2f), dp(8f))
        setOnClickListener { tick(); onTap() }
    }

    private fun pillAction(text: String, onTap: () -> Unit): TextView = TextView(context).apply {
        this.text = text
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(Retro.BG)
        background = GradientDrawable().apply { cornerRadius = 40f * d; setColor(Retro.INK) }
        setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
        setOnClickListener { tick(); onTap() }
        layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8f) }
    }

    /** "Clock", or "Clock 2" when there are two. */
    private fun nameOf(p: HomeWidgets.Piece): String {
        val list = listener.pieces() ?: return HomeWidgets.kind(p.type).name
        val same = list.filter { it.type == p.type }
        val base = HomeWidgets.kind(p.type).name
        return if (same.size > 1) "$base ${same.indexOf(p) + 1}" else base
    }

    // ---------------------------------------------------------------- chips

    private fun buildChips() {
        chips.removeAllViews()
        val list = listener.pieces() ?: return
        shownUids = list.joinToString(",") { it.uid.toString() }
        var selView: View? = null
        for (p in list) {
            val t = TextView(context)
            t.text = nameOf(p)
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            t.setPadding(dp(12f), dp(6f), dp(12f), dp(6f))
            Controls.paintPill(t, p.uid == sel, Retro.RING[1])
            t.setOnClickListener {
                tick()
                listener.select(if (p.uid == sel) -1 else p.uid)
            }
            if (p.uid == sel) selView = t
            chips.addView(t, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(6f) })
        }
        val sv = selView
        if (sv != null) chipScroll.post {
            val x = sv.left - (chipScroll.width - sv.width) / 2
            chipScroll.smoothScrollTo(max(0, x), 0)
        }
    }

    // ---------------------------------------------------------------- nothing picked

    private fun buildNone() {
        val hint = TextView(context)
        hint.text = "Drag a piece to move it — it snaps to the sides, the middle, other pieces and equal gaps. " +
            "Tap one (or its chip) to style it; the corner handle sizes it. Two fingers moves it slowly."
        hint.typeface = Fonts.body
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        hint.setTextColor(Retro.DIM)
        hint.setPadding(0, dp(10f), 0, 0)
        body.addView(hint)
        val pls = listener.pieces()
        if (!pls.isNullOrEmpty()) {
            val all = pls.map { it.style }.distinct().singleOrNull() ?: -1
            body.addView(Controls.pillsRow(context, "Style for everything", HomeWidgets.STYLES.toList(), all, ::tick) { v ->
                for (p in pls) p.style = v
                listener.changed()
            })
        }
        val reset = TextView(context)
        reset.text = "Back to the built-in layout"
        reset.typeface = Fonts.bodyMedium
        reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        reset.setTextColor(Retro.RING[0])
        reset.setPadding(0, dp(16f), 0, dp(4f))
        reset.setOnClickListener { tick(); listener.reset() }
        body.addView(reset)
    }

    // ---------------------------------------------------------------- a piece

    private fun buildPiece(p: HomeWidgets.Piece) {
        val k = HomeWidgets.kind(p.type)
        val tabs = ArrayList<String>()
        tabs.add("Look")
        if (k.text) tabs.add("Letters")
        if (p.type in OPTION_KINDS) tabs.add("Options")
        tabs.add("Place")
        if (tab >= tabs.size) tab = 0
        val tabRow = Controls.pills(context, tabs, tab, ::tick) { v ->
            tab = v
            rebuild(true)
        }
        body.addView(tabRow, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        when (tabs[tab]) {
            "Look" -> {
                body.addView(Controls.pillsRow(context, "Backing", HomeWidgets.STYLES.toList(), p.style, ::tick) { v ->
                    p.style = v; listener.changed()
                })
                body.addView(Controls.sliderRow(context, "Opacity", 15, 100, (p.opacity * 100).roundToInt(), { "$it%" }, ::tick) { v, _ ->
                    p.opacity = v / 100f; listener.changed()
                })
                if (k.text || p.type in TINTED) {
                    val cols = intArrayOf(0, Retro.INK, Retro.DIM, Retro.RING[0], Retro.RING[1], Retro.RING[2], Retro.RING[3], Retro.RING[4])
                    val box = LinearLayout(context)
                    box.orientation = VERTICAL
                    box.setPadding(0, dp(12f), 0, 0)
                    box.addView(Controls.label(context, "Color"))
                    box.addView(Controls.swatches(context, cols, p.color, ::tick) { v -> p.color = v; listener.changed() })
                    body.addView(box)
                }
            }
            "Letters" -> {
                body.addView(Controls.pillsRow(context, "Font", HomeWidgets.FONTS.toList(), p.font, ::tick) { v ->
                    p.font = v; listener.changed()
                })
                body.addView(Controls.pillsRow(context, "Letters", HomeWidgets.CASES.toList(), p.case, ::tick) { v ->
                    p.case = v; listener.changed()
                })
            }
            "Options" -> buildOptions(p)
            else -> buildPlace(p)
        }
    }

    private fun optRow(name: String, options: List<String>, current: Int, onPick: (Int) -> Unit) =
        body.addView(Controls.pillsRow(context, name, options, current, ::tick) { v -> onPick(v); listener.changed() })

    /** Things particular to one kind of piece. */
    private fun buildOptions(p: HomeWidgets.Piece) {
        val o = p.opt
        when (p.type) {
            HomeWidgets.CLOCK -> optRow("Face", HomeWidgets.FACES.toList(), o.optInt("face", 0)) { v -> o.put("face", v) }
            HomeWidgets.NEXT_EVENT -> optRow("Show", listOf("Next one", "Next two", "Next three"), o.optInt("n", 1) - 1) { v -> o.put("n", v + 1) }
            HomeWidgets.WEEK -> optRow("Starts on", HomeWidgets.WEEK_STARTS.toList(), o.optInt("start", 0)) { v -> o.put("start", v) }
            HomeWidgets.MOON -> optRow("Show", listOf("With its name", "Just the moon"), if (o.optBoolean("label", true)) 0 else 1) { v -> o.put("label", v == 0) }
            HomeWidgets.DIVIDER -> {
                optRow("Line", HomeWidgets.DIVIDER_LINES.toList(), o.optInt("line", 0)) { v -> o.put("line", v) }
                optRow("Weight", HomeWidgets.DIVIDER_WEIGHTS.toList(), o.optInt("weight", 1)) { v -> o.put("weight", v) }
            }
            HomeWidgets.STEPS -> {
                val goals = HomeWidgets.STEP_GOALS
                val cur = goals.indexOf(o.optInt("goal", 8000)).coerceAtLeast(0)
                optRow("Daily goal", goals.map { String.format(java.util.Locale.getDefault(), "%,d", it) }, cur) { v -> o.put("goal", goals[v]) }
                if (!PieceData.hasSteps(context)) body.addView(wideAction("Connect Health Connect") { listener.connectSteps() })
            }
            HomeWidgets.TEXT -> body.addView(wideAction("Edit the words") { listener.editText(p) })
            HomeWidgets.BUTTONS -> {
                val box = LinearLayout(context)
                box.orientation = VERTICAL
                box.setPadding(0, dp(12f), 0, 0)
                box.addView(Controls.label(context, "Buttons · tap to add or take away"))
                val row = LinearLayout(context)
                row.orientation = HORIZONTAL
                row.setPadding(0, dp(8f), 0, 0)
                val have = o.optString("items", "torch,dnd").split(',').map { it.trim() }.toMutableList()
                HomeWidgets.BUTTON_KEYS.forEachIndexed { i, key ->
                    val t = TextView(context)
                    t.text = HomeWidgets.BUTTON_NAMES[i]
                    t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    t.setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
                    Controls.paintPill(t, key in have, Retro.RING[1])
                    t.setOnClickListener {
                        tick()
                        if (key in have) have.remove(key) else have.add(key)
                        // Keep them in the usual order.
                        val ordered = HomeWidgets.BUTTON_KEYS.filter { it in have }
                        o.put("items", ordered.joinToString(","))
                        Controls.paintPill(t, key in have, Retro.RING[1])
                        listener.changed()
                    }
                    row.addView(t, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8f) })
                }
                val hs = HorizontalScrollView(context)
                hs.isHorizontalScrollBarEnabled = false
                hs.addView(row)
                box.addView(hs)
                body.addView(box)
                if ("dnd" in have) body.addView(TextView(context).apply {
                    text = "Do Not Disturb needs Bloom to be allowed to change it; the first tap takes you there."
                    typeface = Fonts.body
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setTextColor(Retro.DIM)
                    setPadding(0, dp(10f), 0, 0)
                })
            }
        }
    }

    private fun wideAction(text: String, onTap: () -> Unit): View = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Retro.BG)
        background = GradientDrawable().apply { cornerRadius = 40f * d; setColor(Retro.INK) }
        setPadding(dp(16f), dp(11f), dp(16f), dp(11f))
        setOnClickListener { tick(); onTap() }
        layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14f) }
    }

    private fun buildPlace(p: HomeWidgets.Piece) {
        // Nudge: 1dp a tap; hold to keep going (it speeds up).
        val box = LinearLayout(context)
        box.orientation = VERTICAL
        box.setPadding(0, dp(12f), 0, 0)
        box.addView(Controls.label(context, "Nudge · 1dp a tap, hold to keep going"))
        val row = LinearLayout(context)
        row.orientation = HORIZONTAL
        row.setPadding(0, dp(8f), 0, 0)
        row.addView(nudgeButton("←", -1, 0))
        row.addView(nudgeButton("↑", 0, -1))
        row.addView(nudgeButton("↓", 0, 1))
        row.addView(nudgeButton("→", 1, 0))
        box.addView(row)
        body.addView(box)
        body.addView(Controls.pillsRow(context, "Grows from", HomeWidgets.ALIGNS.toList(), p.align, ::tick) { v -> listener.align(v) })
        val moveBox = LinearLayout(context)
        moveBox.orientation = VERTICAL
        moveBox.setPadding(0, dp(12f), 0, 0)
        moveBox.addView(Controls.label(context, "Move to"))
        val moves = LinearLayout(context)
        moves.orientation = HORIZONTAL
        moves.setPadding(0, dp(8f), 0, 0)
        listOf("Left edge", "Middle", "Right edge").forEachIndexed { i, s ->
            val t = TextView(context)
            t.text = s
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
            Controls.paintPill(t, false)
            t.setOnClickListener { tick(); listener.moveTo(i) }
            moves.addView(t, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8f) })
        }
        moveBox.addView(moves)
        body.addView(moveBox)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun nudgeButton(label: String, dx: Int, dy: Int): View {
        val t = TextView(context)
        t.text = label
        t.gravity = Gravity.CENTER
        t.typeface = Fonts.bodyMedium
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        t.setTextColor(Retro.INK)
        t.background = GradientDrawable().apply {
            cornerRadius = 14f * d
            setColor(Retro.withAlpha(Retro.INK, 0.08f))
            setStroke(dp(1f).coerceAtLeast(1), Retro.withAlpha(Retro.INK, 0.2f))
        }
        var interval = 120L
        val repeat = object : Runnable {
            override fun run() {
                listener.nudge(dx, dy)
                interval = max(24L, (interval * 0.86f).toLong())
                t.postDelayed(this, interval)
            }
        }
        t.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    tick()
                    v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(90L).start()
                    listener.nudge(dx, dy)
                    interval = 120L
                    t.postDelayed(repeat, 380L)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    t.removeCallbacks(repeat)
                    v.animate().scaleX(1f).scaleY(1f).setDuration(220L).setInterpolator(OvershootInterpolator(3f)).start()
                    listener.nudgeDone()
                }
            }
            true
        }
        t.layoutParams = LayoutParams(dp(54f), dp(46f)).apply { rightMargin = dp(8f) }
        return t
    }

    // ---------------------------------------------------------------- the library

    private fun buildLibrary() {
        val have = listener.pieces()?.map { it.type }?.toSet() ?: emptySet()
        val groups = LinkedHashMap<String, MutableList<HomeWidgets.Kind>>()
        for (k in HomeWidgets.KINDS) groups.getOrPut(k.group) { ArrayList() }.add(k)
        val scroll = android.widget.ScrollView(context)
        scroll.isVerticalScrollBarEnabled = false
        scroll.overScrollMode = OVER_SCROLL_NEVER
        val col = LinearLayout(context)
        col.orientation = VERTICAL
        for ((g, kinds) in groups) {
            col.addView(Controls.label(context, g).apply { setPadding(0, dp(14f), 0, dp(6f)) })
            var row: LinearLayout? = null
            kinds.forEachIndexed { i, k ->
                if (i % 2 == 0) {
                    val r = LinearLayout(context).apply { orientation = HORIZONTAL }
                    row = r
                    col.addView(r, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                row!!.addView(libraryCell(k, k.type in have), LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = if (i % 2 == 0) dp(8f) else 0
                    bottomMargin = dp(8f)
                })
            }
            if (kinds.size % 2 == 1) row?.addView(View(context), LayoutParams(0, 1, 1f))
        }
        scroll.addView(col)
        val maxH = (resources.displayMetrics.heightPixels * 0.42f).roundToInt()
        body.addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH))
    }

    private fun libraryCell(k: HomeWidgets.Kind, onScreen: Boolean): View {
        val cell = LinearLayout(context)
        cell.orientation = VERTICAL
        cell.setPadding(dp(14f), dp(11f), dp(12f), dp(11f))
        cell.background = GradientDrawable().apply {
            cornerRadius = 16f * d
            setColor(Retro.withAlpha(Retro.INK, 0.06f))
            setStroke(dp(1f).coerceAtLeast(1), Retro.withAlpha(Retro.INK, 0.16f))
        }
        cell.addView(TextView(context).apply {
            text = k.name
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Retro.INK)
        })
        cell.addView(TextView(context).apply {
            text = if (onScreen) "${k.blurb} · on screen" else k.blurb
            typeface = Fonts.body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setTextColor(Retro.DIM)
            setPadding(0, dp(2f), 0, 0)
        })
        cell.setOnClickListener {
            tick()
            cell.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).withEndAction {
                cell.animate().scaleX(1f).scaleY(1f).setDuration(160L).start()
                adding = false
                listener.add(k.type)
            }.start()
        }
        return cell
    }

    companion object {
        private val OPTION_KINDS = setOf(HomeWidgets.CLOCK, HomeWidgets.NEXT_EVENT, HomeWidgets.WEEK, HomeWidgets.MOON,
            HomeWidgets.DIVIDER, HomeWidgets.STEPS, HomeWidgets.TEXT, HomeWidgets.BUTTONS)
        private val TINTED = setOf(HomeWidgets.BATTERY, HomeWidgets.GLUCOSE_GRAPH, HomeWidgets.BUTTONS, HomeWidgets.DIVIDER)
    }
}
