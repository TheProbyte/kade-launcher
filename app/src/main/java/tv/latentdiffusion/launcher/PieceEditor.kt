package tv.latentdiffusion.launcher

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import tv.latentdiffusion.launcher.HomeWidgets.Piece
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Arranging the home screen's pieces, like a design app:
 *  - drag a piece (or, with one chosen, drag anywhere) and it snaps to the side margins, the middle,
 *    other pieces' edges and middles, equal gaps (pink markers show the matching distances) and to
 *    just clear of the dot, the quick apps and the camera;
 *  - letting go of a snap never jumps: it carries on from where it is, and that same line stays
 *    quiet until you've moved well away, so you can still leave a hair's gap;
 *  - a second finger down slows the drag to a quarter for fine placing;
 *  - the corner handle sizes a piece; side and bottom handles stretch the ones that can.
 */
class PieceEditor(private val view: View, private val pieces: HomePieces, private val env: Env) {

    interface Env {
        val store: Store
        /** 0 tick, 1 long, 2 confirm, 3 soft. */
        fun buzz(kind: Int)
        fun selected(uid: Int)
        fun dragging(on: Boolean)
        fun changed()
        /** Where the chosen piece is now (the bar keeps clear of it); null when none. */
        fun selectedBox(r: RectF?)
        /** Spots to keep clear: the dot with its quick apps, and the camera. */
        fun keepClear(out: MutableList<RectF>)
        fun safeTop(): Float
        fun safeBottom(): Float
        fun removed(p: Piece, index: Int)
    }

    private val d = view.resources.displayMetrics.density
    private val padX get() = pieces.padX
    private val list get() = pieces.pieces

    var selected = -1
        private set

    // ------------------------------------------------------------------ gesture state
    private var mode = NONE
    private var target: Piece? = null
    private var driver = -1
    private var lastX = 0f
    private var lastY = 0f
    private var travel = 0f
    private var fine = false
    private var rawL = 0f
    private var rawT = 0f
    private val ax = Axis()
    private val ay = Axis()
    private val sa = Axis()
    private val start = RectF()
    private var s0 = 1f
    private var nw0 = 0f
    private var nh0 = 0f
    private var anchorX = 0f
    private var anchorY = 0f
    private var handleX0 = 0f
    private var handleY0 = 0f
    private var vfx = 0f
    private var vfy = 0f
    private var grabX = 0f
    private var grabY = 0f
    private var resizeLabel = ""

    private val others = ArrayList<RectF>()
    private val rowGaps = ArrayList<Gap>()
    private val colGaps = ArrayList<Gap>()
    private val zones = ArrayList<RectF>()
    private var readoutUntil = 0L
    private var lastSaveAt = 0L

    private class Gap(val a: RectF, val b: RectF, val g: Float)

    /** A line to snap to. [edge]: which of ours meets it (0 start, 1 middle, 2 end). */
    private class Cand(
        val v: Float, val edge: Int, val kind: Int,
        val a: RectF? = null, val b: RectF? = null, val c: RectF? = null,
        /** For a resize: the screen line it snaps to, and whether it's upright. */
        val line: Float = Float.NaN, val vert: Boolean = true,
    )

    private class Axis {
        var lock: Cand? = null
        var bias = 0f
        val muted = ArrayList<FloatArray>()
        fun reset() { lock = null; bias = 0f; muted.clear() }
    }

    // ------------------------------------------------------------------ animation
    private val selA = Spring(0f, 380f, 0.78f)
    private val handleA = Spring(0f, 420f, 0.66f)
    private val guideA = Spring(0f, 520f, 1f)
    private val zoneA = Spring(0f, 300f, 1f)
    private val fineA = Spring(0f, 420f, 1f)
    private val readA = Spring(0f, 400f, 1f)
    /** The last snaps, kept so the lines can fade out after you let go. */
    private var shownX: Cand? = null
    private var shownY: Cand? = null
    private var shownS: Cand? = null

    // ------------------------------------------------------------------ paints
    private val pink = Color.parseColor("#FF6FAE")
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dash = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    private val fm = Paint.FontMetrics()
    private val r1 = RectF()
    private val r2 = RectF()

    private fun selPiece(): Piece? = list?.firstOrNull { it.uid == selected }

    // ================================================================== public

    fun begin() {
        selected = -1
        mode = NONE
        selA.snap(0f)
        handleA.snap(0f)
        guideA.snap(0f)
        zoneA.snap(0f)
        shownX = null; shownY = null; shownS = null
    }

    fun end() {
        if (mode != NONE) finishGesture(false)
        selected = -1
        pieces.draggingUid = -1
    }

    fun select(uid: Int) {
        if (uid == selected) return
        selected = uid
        if (uid >= 0) {
            selA.snap(0f); selA.to(1f)
            handleA.snap(0f); handleA.to(1f)
        } else {
            selA.to(0f)
            handleA.to(0f)
        }
        env.selected(uid)
        env.selectedBox(selPiece()?.let { pieces.liveOrNull(it.uid)?.box })
        view.invalidate()
    }

    /** Moves the chosen piece by whole dp (the arrows in the bar). */
    fun nudge(dxDp: Int, dyDp: Int) {
        val p = selPiece() ?: return
        val lv = pieces.measure(p)
        val left = lv.box.left + dxDp * d
        val top = lv.box.top + dyDp * d
        applyBox(p, lv, left, top)
        readoutUntil = SystemClock.uptimeMillis() + 1400L
        readA.to(1f)
        collectOthers(p)
        env.selectedBox(lv.box)
        val now = SystemClock.uptimeMillis()
        if (now - lastSaveAt > 250L) save()
        view.invalidate()
    }

    fun nudgeDone() {
        save()
        env.changed()
    }

    /** Which side it grows from, keeping it exactly where it is. */
    fun setAlign(v: Int) {
        val p = selPiece() ?: return
        val lv = pieces.measure(p)
        p.align = v
        applyBox(p, lv, lv.box.left, lv.box.top)
        save()
        env.changed()
        view.invalidate()
    }

    /** Moves it to the left margin, the middle or the right margin (and lines it up that way). */
    fun moveTo(where: Int) {
        val p = selPiece() ?: return
        val lv = pieces.measure(p)
        val w = view.width.toFloat()
        p.align = where
        p.x = when (where) { 1 -> 0.5f; 2 -> (w - padX) / w; else -> padX / w }
        pieces.place(p, lv)
        env.buzz(TICK)
        save()
        env.changed()
        env.selectedBox(lv.box)
        view.invalidate()
    }

    fun removeSelected() {
        val l = list ?: return
        val p = selPiece() ?: return
        val i = l.indexOf(p)
        env.removed(p.copy(), i)
        pieces.shrinkAway(p.uid)
        env.buzz(CONFIRM)
        select(-1)
        view.invalidate()
    }

    /** Puts a removed piece back (undo). */
    fun restore(p: Piece, index: Int) {
        val l = list ?: return
        if (l.any { it.uid == p.uid }) p.uid = HomeWidgets.nextUid(l)
        l.add(index.coerceIn(0, l.size), p)
        pieces.popIn(p.uid)
        save()
        env.changed()
        select(p.uid)
    }

    /** Adds a new piece from the library, somewhere free, and picks it. */
    fun add(type: Int, setup: (Piece) -> Unit = {}): Piece? {
        val l = list ?: return null
        val k = HomeWidgets.kind(type)
        val p = Piece(HomeWidgets.nextUid(l), type, padX / view.width, 0.3f)
        if (k.defW > 0f) p.w = k.defW
        if (k.defH > 0f) p.h = k.defH
        when (type) {
            HomeWidgets.VERSE -> p.w = (view.width - 2f * padX) * 0.84f / d
            HomeWidgets.TEXT -> p.opt.put("text", "Your words")
            HomeWidgets.BUTTONS -> p.opt.put("items", "torch,dnd")
        }
        setup(p)
        l.add(p)
        placeFree(p)
        pieces.popIn(p.uid)
        env.buzz(CONFIRM)
        save()
        env.changed()
        select(p.uid)
        view.invalidate()
        return p
    }

    fun selectedPiece(): Piece? = selPiece()

    fun save() {
        val l = list ?: return
        lastSaveAt = SystemClock.uptimeMillis()
        HomeWidgets.save(env.store, l)
    }

    // ================================================================== touch

    fun onTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                driver = e.getPointerId(0)
                lastX = e.x
                lastY = e.y
                travel = 0f
                fine = false
                fineA.to(0f)
                val sel = selPiece()
                if (sel != null) {
                    val h = handleAt(sel, e.x, e.y)
                    if (h != 0) {
                        beginResize(sel, h, e.x, e.y)
                        return
                    }
                }
                val hit = pieces.hit(e.x, e.y, 10f * d)
                if (hit != null) {
                    if (hit.uid != selected) env.buzz(TICK)
                    select(hit.uid)
                    target = hit
                    mode = PRESS
                } else if (sel != null) {
                    target = sel
                    mode = EMPTY
                } else {
                    target = null
                    mode = NONE
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (mode != NONE && !fine) {
                    fine = true
                    fineA.to(1f)
                    env.buzz(SOFT)
                    view.invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val i = e.findPointerIndex(driver)
                if (i < 0) return
                val x = e.getX(i)
                val y = e.getY(i)
                var dx = x - lastX
                var dy = y - lastY
                lastX = x
                lastY = y
                travel += hypot(dx, dy)
                val k = if (fine) 0.25f else 1f
                dx *= k
                dy *= k
                when (mode) {
                    PRESS, EMPTY -> if (travel > SLOP * d) startMove()
                    MOVE -> moveBy(dx, dy)
                    SCALE, WIDE, TALL -> resizeBy(dx, dy)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                if (e.getPointerId(idx) == driver) {
                    val ni = if (idx == 0) 1 else 0
                    driver = e.getPointerId(ni)
                    lastX = e.getX(ni)
                    lastY = e.getY(ni)
                }
                val left = e.pointerCount - 1
                if (fine && left < 2) {
                    fine = false
                    fineA.to(0f)
                    view.invalidate()
                }
            }
            MotionEvent.ACTION_UP -> finishGesture(true)
            MotionEvent.ACTION_CANCEL -> finishGesture(false)
        }
    }

    private fun finishGesture(up: Boolean) {
        val was = mode
        mode = NONE
        fine = false
        fineA.to(0f)
        when (was) {
            EMPTY -> if (up && travel <= SLOP * d) select(-1)
            MOVE, SCALE, WIDE, TALL -> {
                target?.let { pieces.liveOrNull(it.uid)?.lift?.to(0f) }
                pieces.draggingUid = -1
                save()
                env.changed()
                env.dragging(false)
                readoutUntil = SystemClock.uptimeMillis() + 600L
                guideA.to(0f)
                zoneA.to(0f)
                handleA.to(1f)
                selPiece()?.let { env.selectedBox(pieces.liveOrNull(it.uid)?.box) }
            }
        }
        target = null
        view.invalidate()
    }

    // ================================================================== moving

    private fun startMove() {
        val p = target ?: return
        val lv = pieces.measure(p)
        mode = MOVE
        rawL = lv.box.left
        rawT = lv.box.top
        ax.reset()
        ay.reset()
        collectOthers(p)
        lv.lift.to(1f)
        pieces.draggingUid = p.uid
        env.dragging(true)
        guideA.to(1f)
        zoneA.to(1f)
        readA.to(1f)
        handleA.to(0f)
        view.invalidate()
    }

    private fun moveBy(dx: Float, dy: Float) {
        val p = target ?: return
        val lv = pieces.measure(p)
        val bw = lv.box.width()
        val bh = lv.box.height()
        rawL += dx
        rawT += dy
        val thr = (if (fine) 2.5f else 6f) * d
        val topNow = rawT + ay.bias
        var left = solve(ax, rawL, bw, candsX(rawL + ax.bias, topNow, bw, bh), thr, dx)
        var top = solve(ay, rawT, bh, candsY(left, topNow, bw, bh), thr, dy)
        left = left.coerceIn(min(0f, view.width - bw), max(0f, view.width - bw))
        top = top.coerceIn(min(0f, view.height - bh), max(0f, view.height - bh))
        applyBox(p, lv, left, top)
        shownX = ax.lock
        shownY = ay.lock
        guideA.to(1f)
        env.selectedBox(lv.box)
        view.invalidate()
    }

    private fun applyBox(p: Piece, lv: HomePieces.Live, left: Float, top: Float) {
        val bw = lv.nw * p.scale
        val w = view.width.toFloat().coerceAtLeast(1f)
        p.x = when (p.align) {
            1 -> (left + bw / 2f) / w
            2 -> (left + bw) / w
            else -> left / w
        }
        p.y = top / view.height.toFloat().coerceAtLeast(1f)
        pieces.place(p, lv)
    }

    /** Everything that isn't moving, and the gaps between neighbours (for equal spacing). */
    private fun collectOthers(me: Piece) {
        others.clear()
        rowGaps.clear()
        colGaps.clear()
        val l = list ?: return
        for (p in l) {
            if (p.uid == me.uid) continue
            val lv = pieces.liveOrNull(p.uid) ?: continue
            if (lv.removing || lv.box.isEmpty) continue
            others.add(RectF(lv.box))
        }
        for (a in others) {
            // Nearest neighbour to the right in the same row, and below in the same column.
            var right: RectF? = null
            var below: RectF? = null
            for (b in others) {
                if (b === a) continue
                if (b.left >= a.right - 0.5f && b.top < a.bottom && b.bottom > a.top && (right == null || b.left < right.left)) right = b
                if (b.top >= a.bottom - 0.5f && b.left < a.right && b.right > a.left && (below == null || b.top < below.top)) below = b
            }
            if (right != null && right.left - a.right > 1f) rowGaps.add(Gap(a, right, right.left - a.right))
            if (below != null && below.top - a.bottom > 1f) colGaps.add(Gap(a, below, below.top - a.bottom))
        }
        zones.clear()
        env.keepClear(zones)
    }

    private fun candsX(left: Float, top: Float, w: Float, h: Float): List<Cand> {
        val out = ArrayList<Cand>()
        val vw = view.width.toFloat()
        out.add(Cand(padX, 0, MARGIN))
        out.add(Cand(vw - padX, 2, MARGIN))
        out.add(Cand(vw / 2f, 1, CENTER))
        for (o in others) {
            out.add(Cand(o.left, 0, EDGE, o)); out.add(Cand(o.left, 2, EDGE, o))
            out.add(Cand(o.right, 0, EDGE, o)); out.add(Cand(o.right, 2, EDGE, o))
            out.add(Cand(o.centerX(), 1, EDGE, o))
        }
        val mid = left + w / 2f
        var lN: RectF? = null
        var rN: RectF? = null
        for (o in others) {
            if (o.bottom <= top || o.top >= top + h) continue
            if (o.centerX() < mid && (lN == null || o.right > lN.right)) lN = o
            if (o.centerX() > mid && (rN == null || o.left < rN.left)) rN = o
        }
        if (lN != null && rN != null && rN.left - lN.right > w + 2f) out.add(Cand((lN.right + rN.left) / 2f, 1, EQUAL, lN, rN))
        for (gp in rowGaps) {
            if (lN != null && gp.a !== lN) out.add(Cand(lN.right + gp.g, 0, EQUAL, gp.a, gp.b, lN))
            if (rN != null && gp.b !== rN) out.add(Cand(rN.left - gp.g, 2, EQUAL, gp.a, gp.b, rN))
        }
        val m = 10f * d
        for (z in zones) {
            if (z.bottom <= top || z.top >= top + h) continue
            out.add(Cand(z.left - m, 2, CLEAR, z))
            out.add(Cand(z.right + m, 0, CLEAR, z))
        }
        return out
    }

    private fun candsY(left: Float, top: Float, w: Float, h: Float): List<Cand> {
        val out = ArrayList<Cand>()
        out.add(Cand(env.safeTop(), 0, MARGIN))
        out.add(Cand(env.safeBottom(), 2, MARGIN))
        out.add(Cand(view.height / 2f, 1, CENTER))
        for (o in others) {
            out.add(Cand(o.top, 0, EDGE, o)); out.add(Cand(o.top, 2, EDGE, o))
            out.add(Cand(o.bottom, 0, EDGE, o)); out.add(Cand(o.bottom, 2, EDGE, o))
            out.add(Cand(o.centerY(), 1, EDGE, o))
        }
        val mid = top + h / 2f
        var tN: RectF? = null
        var bN: RectF? = null
        for (o in others) {
            if (o.right <= left || o.left >= left + w) continue
            if (o.centerY() < mid && (tN == null || o.bottom > tN.bottom)) tN = o
            if (o.centerY() > mid && (bN == null || o.top < bN.top)) bN = o
        }
        if (tN != null && bN != null && bN.top - tN.bottom > h + 2f) out.add(Cand((tN.bottom + bN.top) / 2f, 1, EQUAL, tN, bN))
        for (gp in colGaps) {
            if (tN != null && gp.a !== tN) out.add(Cand(tN.bottom + gp.g, 0, EQUAL, gp.a, gp.b, tN))
            if (bN != null && gp.b !== bN) out.add(Cand(bN.top - gp.g, 2, EQUAL, gp.a, gp.b, bN))
        }
        val m = 10f * d
        for (z in zones) {
            if (z.right <= left || z.left >= left + w) continue
            out.add(Cand(z.top - m, 2, CLEAR, z))
            out.add(Cand(z.bottom + m, 0, CLEAR, z))
        }
        return out
    }

    private fun edgeAt(pos: Float, size: Float, edge: Int) = when (edge) {
        1 -> pos + size / 2f
        2 -> pos + size
        else -> pos
    }

    private fun same(a: Cand, b: Cand) = a.edge == b.edge && a.kind == b.kind && abs(a.v - b.v) < 1f

    /**
     * One axis of a drag: [raw] is where the finger says the piece's start edge is. Snaps within
     * [thr]; when a snap lets go it carries on from the snapped spot (no jump) and that line stays
     * quiet until you're well clear of it. Any leftover offset from that eases away as you move.
     */
    private fun solve(axis: Axis, raw: Float, size: Float, cands: List<Cand>, thr: Float, delta: Float): Float {
        if (axis.lock == null && !fine && axis.bias != 0f && delta != 0f) {
            val dec = min(abs(axis.bias), abs(delta) * 0.25f)
            axis.bias -= sign(axis.bias) * dec
        }
        var pos = raw + axis.bias
        val lk = axis.lock
        if (lk != null) {
            val cur = cands.firstOrNull { same(it, lk) }
            if (cur != null) {
                val want = cur.v - edgeAt(0f, size, cur.edge)
                if (abs(pos - want) <= thr) {
                    axis.lock = cur
                    return want
                }
                axis.bias += want - pos
                pos = want
            }
            axis.muted.add(floatArrayOf(lk.v, lk.edge.toFloat()))
            axis.lock = null
        }
        axis.muted.removeAll { abs(edgeAt(pos, size, it[1].toInt()) - it[0]) > thr * 2.5f }
        var best: Cand? = null
        var bestD = thr
        for (cd in cands) {
            if (axis.muted.any { abs(it[0] - cd.v) < 1f && it[1].toInt() == cd.edge }) continue
            val dd = abs(edgeAt(pos, size, cd.edge) - cd.v)
            if (dd < bestD || (best != null && dd == bestD && cd.kind == EQUAL)) { bestD = dd; best = cd }
        }
        if (best != null) {
            axis.lock = best
            env.buzz(if (best.kind == EQUAL) SOFT else TICK)
            return best.v - edgeAt(0f, size, best.edge)
        }
        return pos
    }

    // ================================================================== resizing

    /** 1 corner (size), 2 side (wider), 3 bottom (taller); 0 for none. */
    private fun handleAt(p: Piece, x: Float, y: Float): Int {
        val lv = pieces.liveOrNull(p.uid) ?: return 0
        if (lv.box.isEmpty) return 0
        var best = 0
        var bestD = 26f * d
        for (h in 1..3) {
            val pt = handlePoint(p, lv, h) ?: continue
            val dd = hypot(x - pt[0], y - pt[1])
            if (dd < bestD) { bestD = dd; best = h }
        }
        return best
    }

    private fun outline(lv: HomePieces.Live, out: RectF) {
        out.set(lv.box)
        out.inset(-10f * d, -8f * d)
    }

    private fun handlePoint(p: Piece, lv: HomePieces.Live, h: Int): FloatArray? {
        outline(lv, r1)
        val grow = HomeWidgets.growOf(p)
        val sideX = if (p.align == 2) r1.left else r1.right
        return when (h) {
            1 -> floatArrayOf(sideX, max(r1.bottom, r1.centerY() + 22f * d))
            2 -> if (grow == HomeWidgets.GROW_WIDE || grow == HomeWidgets.GROW_BOTH) floatArrayOf(sideX, r1.centerY()) else null
            3 -> if (grow == HomeWidgets.GROW_TALL || grow == HomeWidgets.GROW_BOTH) floatArrayOf(r1.centerX(), r1.bottom) else null
            else -> null
        }
    }

    private fun beginResize(p: Piece, h: Int, x: Float, y: Float) {
        val lv = pieces.measure(p)
        target = p
        mode = when (h) { 2 -> WIDE; 3 -> TALL; else -> SCALE }
        start.set(lv.box)
        s0 = p.scale
        nw0 = lv.nw
        nh0 = lv.nh
        anchorX = when (p.align) { 1 -> start.centerX(); 2 -> start.right; else -> start.left }
        anchorY = start.top
        handleX0 = if (p.align == 2) start.left else start.right
        handleY0 = start.bottom
        vfx = x
        vfy = y
        // Where on the handle you took hold of it, so it doesn't jump to the finger.
        grabX = x - handleX0
        grabY = y - handleY0
        sa.reset()
        collectOthers(p)
        pieces.draggingUid = p.uid
        env.dragging(true)
        env.buzz(TICK)
        guideA.to(1f)
        readA.to(1f)
        resizeLabel = ""
        view.invalidate()
    }

    /** Lines a resized edge can snap to: across (margins, middle, others' edges) or down (others' tops and bottoms). */
    private fun xLines(): List<Float> {
        val out = ArrayList<Float>()
        out.add(padX); out.add(view.width - padX); out.add(view.width / 2f)
        for (o in others) { out.add(o.left); out.add(o.right); out.add(o.centerX()) }
        return out
    }

    private fun yLines(): List<Float> {
        val out = ArrayList<Float>()
        out.add(env.safeBottom())
        for (o in others) { out.add(o.top); out.add(o.bottom); out.add(o.centerY()) }
        return out
    }

    private fun resizeBy(dx: Float, dy: Float) {
        val p = target ?: return
        val k = HomeWidgets.kind(p.type)
        vfx += dx
        vfy += dy
        val thr = (if (fine) 2.5f else 6f) * d
        when (mode) {
            SCALE -> {
                val hx = handleX0 - anchorX
                val hy = handleY0 - anchorY
                val len2 = max(1f, hx * hx + hy * hy)
                val ratio = ((vfx - grabX - anchorX) * hx + (vfy - grabY - anchorY) * hy) / len2
                val sRaw = (s0 * ratio).coerceIn(k.minScale, k.maxScale)
                // Snap in "width" units: the moving edge meeting a line, or the same size as a twin.
                val cands = ArrayList<Cand>()
                val w1 = nw0
                for (v in xLines()) {
                    val s = when (p.align) {
                        2 -> (start.right - v) / w1
                        1 -> 2f * (v - start.centerX()) / w1
                        else -> (v - start.left) / w1
                    }
                    if (s > 0f) cands.add(Cand(s * w1, 0, EDGE, line = v, vert = true))
                }
                for (v in yLines()) {
                    val s = (v - start.top) / max(1f, nh0)
                    if (s > 0f) cands.add(Cand(s * w1, 0, EDGE, line = v, vert = false))
                }
                list?.forEach { o -> if (o !== p && o.type == p.type) cands.add(Cand(o.scale * w1, 0, SIZE)) }
                val s = (solve(sa, sRaw * w1, 0f, cands, thr, dx + dy) / w1).coerceIn(k.minScale, k.maxScale)
                p.scale = s
                resizeLabel = "${(s * 100).roundToInt()}%"
            }
            WIDE -> {
                val fx = vfx - grabX
                val raw = when (p.align) {
                    2 -> start.right - fx
                    1 -> 2f * (fx - start.centerX())
                    else -> fx - start.left
                }
                val minW = k.minW * d * s0
                val cands = ArrayList<Cand>()
                for (v in xLines()) {
                    val w = when (p.align) { 2 -> start.right - v; 1 -> 2f * (v - start.centerX()); else -> v - start.left }
                    if (w >= minW) cands.add(Cand(w, 0, EDGE, line = v, vert = true))
                }
                val w = max(minW, solve(sa, raw, 0f, cands, thr, dx))
                p.w = w / s0 / d
                resizeLabel = "${(w / d).roundToInt()} wide"
            }
            TALL -> {
                val raw = vfy - grabY - start.top
                val minH = k.minH * d * s0
                val cands = ArrayList<Cand>()
                for (v in yLines()) {
                    val hh = v - start.top
                    if (hh >= minH) cands.add(Cand(hh, 0, EDGE, line = v, vert = false))
                }
                val hh = max(minH, solve(sa, raw, 0f, cands, thr, dy))
                p.h = hh / s0 / d
                resizeLabel = "${(hh / d).roundToInt()} tall"
            }
        }
        val lv = pieces.measure(p)
        shownS = sa.lock
        env.selectedBox(lv.box)
        view.invalidate()
    }

    // ================================================================== placing new pieces

    private fun placeFree(p: Piece) {
        collectOthers(p)
        val lv = pieces.measure(p)
        val bw = lv.box.width()
        val bh = lv.box.height()
        val top0 = env.safeTop() + 40f * d
        val bottom = env.safeBottom() - bh
        var y = top0
        val step = 8f * d
        val room = 12f * d
        while (y <= bottom) {
            r2.set(padX - room, y - room, padX + bw + room, y + bh + room)
            if (others.none { RectF.intersects(it, r2) } && zones.none { RectF.intersects(it, r2) }) {
                applyBox(p, lv, padX, y)
                return
            }
            y += step
        }
        applyBox(p, lv, (view.width - bw) / 2f, view.height * 0.35f)
    }

    // ================================================================== drawing

    /** The editing overlay: outlines, snap lines, pink gap markers, distances and handles. */
    fun draw(c: Canvas, dt: Float, now: Long): Boolean {
        val l = list ?: return false
        var moving = false
        moving = selA.step(dt, now) or moving
        moving = handleA.step(dt, now) or moving
        moving = guideA.step(dt, now) or moving
        moving = zoneA.step(dt, now) or moving
        moving = fineA.step(dt, now) or moving
        val reading = mode == MOVE || mode == SCALE || mode == WIDE || mode == TALL || now < readoutUntil
        readA.to(if (reading) 1f else 0f)
        moving = readA.step(dt, now) or moving
        if (now < readoutUntil) moving = true

        val active = mode == MOVE || mode == SCALE || mode == WIDE || mode == TALL
        // Every piece: a faint dashed outline (fainter while one moves).
        for (p in l) {
            val lv = pieces.liveOrNull(p.uid) ?: continue
            if (lv.box.isEmpty || lv.removing || p.uid == selected) continue
            outline(lv, r1)
            line.strokeWidth = 1f * d
            line.pathEffect = dash
            line.color = Retro.withAlpha(Retro.INK, (if (active) 0.18f else 0.4f) * lv.appear.value.coerceIn(0f, 1f))
            c.drawRoundRect(r1, 12f * d, 12f * d, line)
            line.pathEffect = null
        }

        // Keep-clear spots while moving.
        val za = zoneA.value.coerceIn(0f, 1f)
        if (za > 0.01f) {
            for (z in zones) {
                line.strokeWidth = 1f * d
                line.pathEffect = dash
                val hot = shownX?.kind == CLEAR && shownX?.a === z || shownY?.kind == CLEAR && shownY?.a === z
                line.color = Retro.withAlpha(if (hot) pink else Retro.INK, za * (if (hot) 0.9f else 0.22f))
                val rad = min(z.width(), z.height()) / 2f
                c.drawRoundRect(z, rad, rad, line)
                line.pathEffect = null
            }
        }

        val sel = l.firstOrNull { it.uid == selected }
        val slv = sel?.let { pieces.liveOrNull(it.uid) }
        val ga = guideA.value.coerceIn(0f, 1f)
        if (sel != null && slv != null && !slv.box.isEmpty) {
            val me = slv.box
            if (ga > 0.01f) {
                if (mode == SCALE || mode == WIDE || mode == TALL || shownS != null && mode == NONE) {
                    shownS?.let { drawResizeGuide(c, it, me, ga) }
                } else {
                    shownX?.let { drawGuide(c, it, me, true, ga) }
                    shownY?.let { drawGuide(c, it, me, false, ga) }
                }
            }
            val ra = readA.value.coerceIn(0f, 1f)
            if (ra > 0.01f && mode != SCALE && mode != WIDE && mode != TALL) drawDistances(c, me, ra)

            // The chosen one: a solid outline that pops in.
            val selV = selA.value
            outline(slv, r1)
            val grow = 1f - 0.06f * (1f - selV)
            r2.set(r1.centerX() - r1.width() / 2f * grow, r1.centerY() - r1.height() / 2f * grow,
                r1.centerX() + r1.width() / 2f * grow, r1.centerY() + r1.height() / 2f * grow)
            line.strokeWidth = 1.6f * d
            line.color = Retro.withAlpha(Retro.RING[1], selV.coerceIn(0f, 1f))
            c.drawRoundRect(r2, 12f * d, 12f * d, line)

            // Handles (not while moving).
            val ha = handleA.value
            if (ha > 0.01f && mode != MOVE) {
                for (h in 1..3) {
                    val pt = handlePoint(sel, slv, h) ?: continue
                    drawHandle(c, pt[0], pt[1], h, ha, mode == SCALE && h == 1 || mode == WIDE && h == 2 || mode == TALL && h == 3)
                }
            }
            if (resizeLabel.isNotEmpty() && (mode == SCALE || mode == WIDE || mode == TALL)) {
                val pt = handlePoint(sel, slv, when (mode) { WIDE -> 2; TALL -> 3; else -> 1 })
                if (pt != null) bubble(c, resizeLabel, pt[0], pt[1] + 26f * d, 1f, Retro.INK, Retro.BG)
            }
            val fa = fineA.value.coerceIn(0f, 1f)
            if (fa > 0.01f) bubble(c, "Fine · ¼ speed", me.centerX(), me.top - 22f * d - 6f * d * (1f - fa), fa, pink, Color.WHITE)
        }
        if (ga <= 0.01f && mode == NONE) { shownX = null; shownY = null; shownS = null }
        return moving
    }

    private fun drawHandle(c: Canvas, x: Float, y: Float, h: Int, a: Float, hot: Boolean) {
        val s = a * (if (hot) 1.25f else 1f)
        fill.color = Retro.withAlpha(Retro.BG, 0.55f * a.coerceIn(0f, 1f))
        when (h) {
            2, 3 -> {
                val vertical = h == 2
                val hw = (if (vertical) 3.5f else 11f) * d * s
                val hh = (if (vertical) 11f else 3.5f) * d * s
                r2.set(x - hw - 2f * d, y - hh - 2f * d, x + hw + 2f * d, y + hh + 2f * d)
                c.drawRoundRect(r2, 6f * d, 6f * d, fill)
                fill.color = Retro.withAlpha(Retro.INK, a.coerceIn(0f, 1f))
                r2.set(x - hw, y - hh, x + hw, y + hh)
                c.drawRoundRect(r2, 4f * d, 4f * d, fill)
            }
            else -> {
                c.drawCircle(x, y, 9f * d * s, fill)
                fill.color = Retro.withAlpha(Retro.INK, a.coerceIn(0f, 1f))
                c.drawCircle(x, y, 6.5f * d * s, fill)
                line.strokeWidth = 1.5f * d
                line.color = Retro.withAlpha(Retro.RING[1], a.coerceIn(0f, 1f))
                c.drawCircle(x, y, 6.5f * d * s, line)
            }
        }
    }

    /** An alignment line (or the pink equal-gap markers) for a snap on one axis. */
    private fun drawGuide(c: Canvas, cd: Cand, me: RectF, across: Boolean, a: Float) {
        line.strokeWidth = 1f * d
        when (cd.kind) {
            MARGIN, CENTER -> {
                line.color = Retro.withAlpha(pink, 0.7f * a)
                line.pathEffect = if (cd.kind == CENTER) dash else null
                if (across) c.drawLine(cd.v, env.safeTop() - 20f * d, cd.v, env.safeBottom() + 20f * d, line)
                else c.drawLine(0f, cd.v, view.width.toFloat(), cd.v, line)
                line.pathEffect = null
            }
            EDGE -> {
                val o = cd.a ?: return
                line.color = Retro.withAlpha(pink, 0.85f * a)
                if (across) c.drawLine(cd.v, min(me.top, o.top) - 10f * d, cd.v, max(me.bottom, o.bottom) + 10f * d, line)
                else c.drawLine(min(me.left, o.left) - 10f * d, cd.v, max(me.right, o.right) + 10f * d, cd.v, line)
            }
            EQUAL -> {
                val ra = cd.a ?: return
                val rb = cd.b ?: return
                val n = cd.c
                if (n == null) {
                    // Exactly between two: both gaps the same.
                    if (across) { gapH(c, ra.right, me.left, ra, me, a); gapH(c, me.right, rb.left, me, rb, a) }
                    else { gapV(c, ra.bottom, me.top, ra, me, a); gapV(c, me.bottom, rb.top, me, rb, a) }
                } else {
                    // Same gap as another pair: show both.
                    if (across) {
                        if (n.right <= me.left + 1f) gapH(c, n.right, me.left, n, me, a) else gapH(c, me.right, n.left, me, n, a)
                        gapH(c, ra.right, rb.left, ra, rb, a)
                    } else {
                        if (n.bottom <= me.top + 1f) gapV(c, n.bottom, me.top, n, me, a) else gapV(c, me.bottom, n.top, me, n, a)
                        gapV(c, ra.bottom, rb.top, ra, rb, a)
                    }
                }
            }
            CLEAR -> Unit // the spot itself lights up
        }
    }

    private fun drawResizeGuide(c: Canvas, cd: Cand, me: RectF, a: Float) {
        if (cd.line.isNaN()) return
        line.strokeWidth = 1f * d
        line.color = Retro.withAlpha(pink, 0.85f * a)
        if (cd.vert) c.drawLine(cd.line, 0f, cd.line, view.height.toFloat(), line)
        else c.drawLine(0f, cd.line, view.width.toFloat(), cd.line, line)
    }

    /** A pink measured gap across (x1 → x2), centred on where the two overlap. */
    private fun gapH(c: Canvas, x1: Float, x2: Float, ra: RectF, rb: RectF, a: Float, faint: Boolean = false) {
        if (x2 - x1 < 1f) return
        val top = max(ra.top, rb.top)
        val bottom = min(ra.bottom, rb.bottom)
        val y = if (bottom > top) (top + bottom) / 2f else (ra.centerY() + rb.centerY()) / 2f
        val col = Retro.withAlpha(pink, a * (if (faint) 0.55f else 1f))
        line.color = col
        line.strokeWidth = 1.2f * d
        c.drawLine(x1, y, x2, y, line)
        c.drawLine(x1, y - 4f * d, x1, y + 4f * d, line)
        c.drawLine(x2, y - 4f * d, x2, y + 4f * d, line)
        val txt = "${((x2 - x1) / d).roundToInt()}"
        bubble(c, txt, (x1 + x2) / 2f, y - (if (x2 - x1 < 30f * d) 14f * d else 0f), a * (if (faint) 0.75f else 1f), col, Color.WHITE)
    }

    private fun gapV(c: Canvas, y1: Float, y2: Float, ra: RectF, rb: RectF, a: Float, faint: Boolean = false) {
        if (y2 - y1 < 1f) return
        val left = max(ra.left, rb.left)
        val right = min(ra.right, rb.right)
        val x = if (right > left) (left + right) / 2f else (ra.centerX() + rb.centerX()) / 2f
        val col = Retro.withAlpha(pink, a * (if (faint) 0.55f else 1f))
        line.color = col
        line.strokeWidth = 1.2f * d
        c.drawLine(x, y1, x, y2, line)
        c.drawLine(x - 4f * d, y1, x + 4f * d, y1, line)
        c.drawLine(x - 4f * d, y2, x + 4f * d, y2, line)
        val txt = "${((y2 - y1) / d).roundToInt()}"
        bubble(c, txt, x + (if (y2 - y1 < 22f * d) 22f * d else 0f), (y1 + y2) / 2f, a * (if (faint) 0.75f else 1f), col, Color.WHITE)
    }

    /** While moving or nudging: the distance to the nearest neighbour on each side. */
    private fun drawDistances(c: Canvas, me: RectF, a: Float) {
        val limit = 240f * d
        var l: RectF? = null; var r: RectF? = null; var t: RectF? = null; var b: RectF? = null
        for (o in others) {
            val rowShare = o.bottom > me.top && o.top < me.bottom
            val colShare = o.right > me.left && o.left < me.right
            if (rowShare && o.right <= me.left + 0.5f && me.left - o.right < limit && (l == null || o.right > l.right)) l = o
            if (rowShare && o.left >= me.right - 0.5f && o.left - me.right < limit && (r == null || o.left < r.left)) r = o
            if (colShare && o.bottom <= me.top + 0.5f && me.top - o.bottom < limit && (t == null || o.bottom > t.bottom)) t = o
            if (colShare && o.top >= me.bottom - 0.5f && o.top - me.bottom < limit && (b == null || o.top < b.top)) b = o
        }
        val skipX = shownX?.kind == EQUAL
        val skipY = shownY?.kind == EQUAL
        if (!skipX) {
            l?.let { gapH(c, it.right, me.left, it, me, a, true) }
            r?.let { gapH(c, me.right, it.left, me, it, a, true) }
        }
        if (!skipY) {
            t?.let { gapV(c, it.bottom, me.top, it, me, a, true) }
            b?.let { gapV(c, me.bottom, it.top, me, it, a, true) }
        }
    }

    /** A small rounded label. */
    private fun bubble(c: Canvas, s: String, cx: Float, cy: Float, a: Float, bg: Int, fg: Int) {
        if (a <= 0.01f) return
        label.typeface = Fonts.bodyMedium
        label.textSize = 11f * d
        val w = label.measureText(s) + 12f * d
        val h = 18f * d
        r2.set(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        fill.color = Retro.withAlpha(bg, a.coerceIn(0f, 1f))
        c.drawRoundRect(r2, h / 2f, h / 2f, fill)
        label.getFontMetrics(fm)
        label.color = Retro.withAlpha(fg, a.coerceIn(0f, 1f))
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, label)
    }

    companion object {
        private const val NONE = 0
        private const val PRESS = 1
        private const val MOVE = 2
        private const val SCALE = 3
        private const val WIDE = 4
        private const val TALL = 5
        private const val EMPTY = 6
        private const val SLOP = 7f

        private const val MARGIN = 0
        private const val CENTER = 1
        private const val EDGE = 2
        private const val EQUAL = 3
        private const val CLEAR = 4
        private const val SIZE = 5

        private const val TICK = 0
        private const val CONFIRM = 2
        private const val SOFT = 3
    }
}
