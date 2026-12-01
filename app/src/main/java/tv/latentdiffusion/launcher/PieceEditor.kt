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
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Arranging the home screen's pieces, like a design app:
 *  - a piece stays right under your finger. Near a line it snaps (to the side margins, the middle,
 *    other pieces' edges and middles, equal gaps, the grid, or just clear of the dot and camera),
 *    easing on and off it so nothing jumps. Moving fast slides past lines; slow down to catch one.
 *    A line you've just left stays quiet until you're well away, so you can still leave a hair's gap;
 *  - a second finger down slows the drag to a quarter for fine placing;
 *  - drag a piece up against another and they join into one pill (and move together after);
 *  - the corner handle sizes a piece (or, for an exact-size pill, the pill); side and bottom handles
 *    stretch the ones that can. Sizes snap to match other pieces.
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
        /** Something you might want back (a join): offer to undo it; [before] is the layout as it was. */
        fun undoable(message: String, before: String)
    }

    private val d = view.resources.displayMetrics.density
    private val padX get() = pieces.padX
    private val list get() = pieces.pieces

    var selected = -1
        private set

    // ------------------------------------------------------------------ gesture state
    private var mode = NONE
    private var target: Piece? = null
    private var movers: List<Piece> = emptyList()
    private var driver = -1
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastT = 0L
    private var travel = 0f
    private var fine = false
    private var speed = 0f
    private var rawL = 0f
    private var rawT = 0f
    private var curL = 0f
    private var curT = 0f
    private var moveW = 0f
    private var moveH = 0f
    private val ax = Axis()
    private val ay = Axis()
    private val sa = Axis()
    private val sb = Axis()
    private val startB = RectF()
    private val startC = RectF()
    private var s0 = 1f
    private var nw0 = 0f
    private var nh0 = 0f
    private var vfx = 0f
    private var vfy = 0f
    private var grabX = 0f
    private var grabY = 0f
    private var resizeLabel = ""
    private var lastBuzz = 0L

    private class Other(val r: RectF, val uid: Int, val group: Int, val styled: Boolean)

    private val others = ArrayList<RectF>()
    private val otherInfo = ArrayList<Other>()
    private val rowGaps = ArrayList<Gap>()
    private val colGaps = ArrayList<Gap>()
    private val zones = ArrayList<RectF>()
    private var joinCand: Other? = null
    private var joinVertical = false
    private var readoutUntil = 0L
    private var lastSaveAt = 0L

    private class Gap(val a: RectF, val b: RectF, val g: Float)

    /** How far a finger goes before a press becomes a drag (the phone's own touch slop). */
    private val touchSlop = android.view.ViewConfiguration.get(view.context).scaledTouchSlop.toFloat()
    /** How the moving pieces were when the gesture started (put back if it's cancelled), and the saved layout then. */
    private var startState: List<Piece> = emptyList()
    private var gestureBefore = ""
    /** A pill that only became exact because you took hold of its handle. */
    private var madeExact = false
    /** Who a removed piece was joined with, so undo can join them again. */
    private val lastPartners = HashMap<Int, List<Int>>()

    /** A line to snap to. [edge]: which of ours meets it (0 start, 1 middle, 2 end). */
    private class Cand(
        val v: Float, val edge: Int, val kind: Int,
        val a: RectF? = null, val b: RectF? = null, val c: RectF? = null,
        /** For a resize: the screen line it snaps to, and whether it's upright. */
        val line: Float = Float.NaN, val vert: Boolean = true,
    )

    private class Axis {
        var lock: Cand? = null
        val muted = ArrayList<FloatArray>()
        fun reset() { lock = null; muted.clear() }
    }

    // ------------------------------------------------------------------ animation
    private val selA = Spring(0f, 380f, 0.78f)
    private val handleA = Spring(0f, 420f, 0.66f)
    private val guideA = Spring(0f, 520f, 1f)
    private val zoneA = Spring(0f, 300f, 1f)
    private val fineA = Spring(0f, 420f, 1f)
    private val readA = Spring(0f, 400f, 1f)
    private val joinA = Spring(0f, 420f, 0.7f)
    private val gridA = Spring(0f, 300f, 1f)
    /** The last snaps, kept so the lines can fade out after you let go. */
    private var shownX: Cand? = null
    private var shownY: Cand? = null
    private var shownS: Cand? = null
    private var shownS2: Cand? = null
    private val joinShown = RectF()

    // ------------------------------------------------------------------ paints
    private val pink = Color.parseColor("#FF6FAE")
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val dash = DashPathEffect(floatArrayOf(6f, 6f), 0f)
    private val fm = Paint.FontMetrics()
    private val r1 = RectF()
    private val r2 = RectF()
    private val r3 = RectF()

    private fun selPiece(): Piece? = list?.firstOrNull { it.uid == selected }

    private fun resizing() = mode == SCALE || mode == WIDE || mode == TALL || mode == FRAME || mode == FRAME_W || mode == FRAME_H

    private fun snapReach() = HomeWidgets.SNAP_REACH.getOrElse(env.store.homeSnap) { 1f }

    private fun grid(): Float {
        val g = HomeWidgets.GRIDS.getOrElse(env.store.homeGrid) { 0 }
        return g * d
    }

    /** The chosen piece's pill as you see it (a joined pill's whole outline). */
    private fun selBox(): RectF? {
        val p = selPiece() ?: return null
        val l = list ?: return null
        if (p.group != 0 && pieces.groupBox(l, p.group, r3)) return r3
        return pieces.liveOrNull(p.uid)?.box
    }

    private fun buzz(kind: Int) {
        val now = SystemClock.uptimeMillis()
        if (kind == TICK || kind == SOFT) {
            if (now - lastBuzz < 45L) return
        }
        lastBuzz = now
        env.buzz(kind)
    }

    // ================================================================== public

    fun begin() {
        selected = -1
        mode = NONE
        selA.snap(0f)
        handleA.snap(0f)
        guideA.snap(0f)
        zoneA.snap(0f)
        joinA.snap(0f)
        gridA.snap(0f)
        gridA.to(1f)
        shownX = null; shownY = null; shownS = null; shownS2 = null
    }

    fun end() {
        if (mode != NONE) finishGesture(false)
        // Any slide still settling lands now, so nothing's left nudged on the home screen.
        list?.forEach { p -> pieces.liveOrNull(p.uid)?.let { it.offX = 0f; it.offY = 0f } }
        selected = -1
        pieces.draggingUid = -1
        pieces.dragSet.clear()
        gridA.to(0f)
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
        env.selectedBox(selBox())
        view.invalidate()
    }

    /** Moves the chosen piece (and whatever it's joined to) by whole dp — the arrows in the bar. */
    fun nudge(dxDp: Int, dyDp: Int) {
        val p = selPiece() ?: return
        val l = list ?: return
        for (m in HomeWidgets.members(l, p)) {
            val lv = pieces.measure(m)
            pieces.moveBoxTo(m, lv, lv.box.left + dxDp * d, lv.box.top + dyDp * d)
        }
        keepOnScreen(HomeWidgets.members(l, p))
        readoutUntil = SystemClock.uptimeMillis() + 1400L
        readA.to(1f)
        collectOthers(HomeWidgets.members(l, p))
        env.selectedBox(selBox())
        val now = SystemClock.uptimeMillis()
        if (now - lastSaveAt > 250L) save()
        view.invalidate()
    }

    /** Shifts [ms] (one piece, or a joined pill) back onto the screen if it's gone past an edge. */
    private fun keepOnScreen(ms: List<Piece>) {
        if (ms.isEmpty()) return
        val u = RectF()
        var any = false
        for (m in ms) { val b = pieces.measure(m).box; if (!any) u.set(b) else u.union(b); any = true }
        val w = view.width.toFloat()
        val top = env.safeTop()
        val bottom = env.safeBottom()
        var dx = 0f
        var dy = 0f
        if (u.left < 0f) dx = -u.left else if (u.right > w) dx = max(-u.left, w - u.right)
        if (u.top < top) dy = top - u.top else if (u.bottom > bottom) dy = max(top - u.top, bottom - u.bottom)
        if (dx == 0f && dy == 0f) return
        for (m in ms) { val lv = pieces.measure(m); pieces.moveBoxTo(m, lv, lv.box.left + dx, lv.box.top + dy) }
    }

    fun nudgeDone() {
        save()
        env.changed()
    }

    /** Which side it grows from, keeping its pill exactly where it is. */
    fun setAlign(v: Int) {
        val p = selPiece() ?: return
        val lv = pieces.measure(p)
        val l0 = lv.box.left
        val t0 = lv.box.top
        val w = view.width.toFloat().coerceAtLeast(1f)
        p.align = v
        p.x = when (v) { 1 -> lv.content.centerX(); 2 -> lv.content.right; else -> lv.content.left } / w
        pieces.place(p, lv)
        pieces.moveBoxTo(p, lv, l0, t0)
        save()
        env.changed()
        view.invalidate()
    }

    /** Which way it grows up and down (0 down from its top, 2 up from its bottom), keeping it where it is. */
    fun setVAlign(v: Int) {
        val p = selPiece() ?: return
        val lv = pieces.measure(p)
        val l0 = lv.box.left
        val t0 = lv.box.top
        p.vAlign = v
        pieces.place(p, lv)
        pieces.moveBoxTo(p, lv, l0, t0)
        save()
        env.changed()
        view.invalidate()
    }

    /** Slides it (or its joined pill) to the left margin, the middle or the right margin. */
    fun moveTo(where: Int) {
        val p = selPiece() ?: return
        val l = list ?: return
        val group = HomeWidgets.members(l, p)
        val box = RectF(selBox() ?: return)
        val w = view.width.toFloat()
        if (group.size == 1) {
            // On its own it also grows from that side from now on.
            val lv = pieces.measure(p)
            p.align = where
            pieces.place(p, lv)
            val want = when (where) { 1 -> w / 2f - lv.box.width() / 2f; 2 -> w - padX - lv.box.width(); else -> padX }
            pieces.moveBoxTo(p, lv, want, box.top)
            lv.offX += box.left - lv.box.left
        } else {
            val dx = when (where) { 1 -> w / 2f - box.centerX(); 2 -> w - padX - box.right; else -> padX - box.left }
            for (m in group) {
                val lv = pieces.measure(m)
                pieces.moveBoxTo(m, lv, lv.box.left + dx, lv.box.top)
                lv.offX -= dx
            }
        }
        buzz(TICK)
        save()
        env.changed()
        env.selectedBox(selBox())
        view.invalidate()
    }

    fun removeSelected() {
        val l = list ?: return
        val p = selPiece() ?: return
        val i = l.indexOf(p)
        lastPartners[p.uid] = if (p.group != 0) l.filter { it.group == p.group && it.uid != p.uid }.map { it.uid } else emptyList()
        env.removed(p.copy(), i)
        pieces.shrinkAway(p.uid)
        buzz(CONFIRM)
        select(-1)
        view.invalidate()
    }

    /** Puts a removed piece back (undo). */
    fun restore(p: Piece, index: Int) {
        val l = list ?: return
        val oldUid = p.uid
        if (l.any { it.uid == p.uid }) p.uid = HomeWidgets.nextUid(l)
        if (p.group != 0 && l.none { it.group == p.group }) {
            // Its pill-mate was left on its own when it went: join them up again.
            val mates = lastPartners[oldUid]?.mapNotNull { u -> l.firstOrNull { it.uid == u && it.group == 0 } } ?: emptyList()
            if (mates.isNotEmpty()) {
                val g = HomeWidgets.nextGroup(l)
                for (m in mates) m.group = g
                p.group = g
            } else p.group = 0
        }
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
        buzz(CONFIRM)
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

    // ------------------------------------------------------------------ exact sizes (the bar's Size tab)

    /** Its text size, as a share (1 = 100%). */
    fun setScale(p: Piece, s: Float) {
        val k = HomeWidgets.kind(p.type)
        val b0 = RectF(pieces.measure(p).box)
        p.scale = s.coerceIn(k.minScale, k.maxScale)
        syncStretch(p)
        if (p.style != 0) keepBox(p, b0)
        sized(p)
    }

    /** Stretch (dp) for pieces that can be wider or taller. */
    fun setStretch(p: Piece, wDp: Float?, hDp: Float?) {
        val k = HomeWidgets.kind(p.type)
        if (wDp != null) p.w = max(k.minW, wDp)
        if (hDp != null) p.h = max(k.minH, hDp)
        sized(p)
    }

    /** An exact pill size (dp), or null to let the pill fit what's inside. Its top stays put. */
    fun setPill(p: Piece, wDp: Float?, hDp: Float?) {
        val b0 = RectF(pieces.measure(p).box)
        if (wDp == null || hDp == null) {
            p.bw = 0f; p.bh = 0f
        } else {
            p.bw = max(20f, wDp); p.bh = max(16f, hDp)
            syncStretch(p)
        }
        keepBox(p, b0)
        sized(p)
    }

    /** Room inside the pill (dp), or null for the usual amount. */
    fun setPadding(p: Piece, xDp: Float?, yDp: Float?) {
        val b0 = RectF(pieces.measure(p).box)
        // Below 0: back to the usual room for its size.
        if (xDp != null) p.padX = if (xDp < 0f) -1f else xDp.coerceIn(0f, 60f)
        if (yDp != null) p.padY = if (yDp < 0f) -1f else yDp.coerceIn(0f, 60f)
        if (p.fixed) {
            // An exact pill: what stretches gets less room inside; anything else gets a pill that fits it plus the padding.
            val grow = HomeWidgets.growOf(p)
            val lv = pieces.measure(p)
            if (xDp != null && grow != HomeWidgets.GROW_WIDE && grow != HomeWidgets.GROW_BOTH)
                p.bw = max(20f, (pieces.ownW(p, lv) + 2f * pieces.padH(p)) / d)
            if (yDp != null && grow != HomeWidgets.GROW_TALL && grow != HomeWidgets.GROW_BOTH)
                p.bh = max(16f, (pieces.ownH(p, lv) + 2f * pieces.padV(p)) / d)
            syncStretch(p)
        }
        keepBox(p, b0)
        sized(p)
    }

    /** After a change of size or shape: the pill keeps its top, and the edge it grows from. */
    private fun keepBox(p: Piece, b0: RectF) {
        val lv = pieces.measure(p)
        val w = lv.box.width()
        val left = when (p.align) {
            1 -> b0.centerX() - w / 2f
            2 -> b0.right - w
            else -> b0.left
        }
        pieces.moveBoxTo(p, lv, left, b0.top)
    }

    /** Which way it reads (see [HomeWidgets.TURNS]); it stays where it is. */
    fun setTurn(p: Piece, v: Int) {
        val b0 = RectF(pieces.measure(p).box)
        p.turn = v
        syncStretch(p)
        keepBox(p, b0)
        buzz(TICK)
        sized(p)
        sizeDone()
    }

    fun padding(p: Piece): Pair<Float, Float> = pieces.padH(p) / d to pieces.padV(p) / d

    /** Its own width and height (dp) at scale 1, as it lays itself out now. */
    fun naturalSize(p: Piece): Pair<Float, Float> {
        val lv = pieces.measure(p)
        return lv.nw / d to lv.nh / d
    }

    /** The pill's size right now (dp), whether exact or fitted. */
    fun pillSize(p: Piece): Pair<Float, Float> {
        val lv = pieces.measure(p)
        return lv.box.width() / d to lv.box.height() / d
    }

    /** Makes [p]'s pill and [o]'s pill exactly the same size (the bigger of the two). */
    fun matchPill(p: Piece, o: Piece) {
        if (p.style == 0) p.style = if (o.style != 0) o.style else 2
        if (o.style == 0) o.style = p.style
        // The size [o] has now (exact if it's been given one), grown to fit [p] if [p]'s bigger.
        val pb = RectF(pieces.measure(p).box)
        val ob = RectF(pieces.measure(o).box)
        val w = max(pb.width(), ob.width()) / d
        val h = max(pb.height(), ob.height()) / d
        p.bw = w; p.bh = h
        o.bw = w; o.bh = h
        syncStretch(p); syncStretch(o)
        keepBox(o, ob)
        keepBox(p, pb)
        sized(o)
        sized(p)
        buzz(CONFIRM)
    }

    /** Gives [p] the same text size as [o]. */
    fun matchText(p: Piece, o: Piece) {
        setScale(p, o.scale)
        buzz(CONFIRM)
    }

    private fun sized(p: Piece) {
        pieces.measure(p)
        readoutUntil = SystemClock.uptimeMillis() + 900L
        readA.to(1f)
        val now = SystemClock.uptimeMillis()
        if (now - lastSaveAt > 200L) save()
        env.selectedBox(selBox())
        view.invalidate()
    }

    fun sizeDone() {
        save()
        env.changed()
    }

    // ------------------------------------------------------------------ joining

    /** The pieces [p] is joined with (not counting itself). */
    fun partners(p: Piece): List<Piece> {
        val l = list ?: return emptyList()
        if (p.group == 0) return emptyList()
        return l.filter { it.group == p.group && it.uid != p.uid }
    }

    /** Joins [p] (and anything it's joined to) to [o]'s pill, tucked up beside it. */
    fun joinWith(p: Piece, o: Piece) {
        val l = list ?: return
        val before = env.store.homeWidgetsJson
        joinPieces(HomeWidgets.members(l, p), HomeWidgets.members(l, o))
        save()
        env.changed()
        env.undoable("Joined into one pill", before)
        env.selectedBox(selBox())
        view.invalidate()
    }

    /** Takes [p] out of its pill (and slides it out so the two pills part). */
    fun separate(p: Piece) {
        val l = list ?: return
        val g = p.group
        if (g == 0) return
        p.group = 0
        val rest = l.filter { it.group == g }
        if (rest.size < 2) rest.forEach { it.group = 0 }
        val lv = pieces.measure(p)
        val u = RectF()
        var any = false
        for (q in rest) {
            val qv = pieces.measure(q)
            if (!any) u.set(qv.box) else u.union(qv.box)
            any = true
        }
        if (any && RectF.intersects(u, RectF(lv.box).apply { inset(-6f * d, -6f * d) })) {
            // Slide it out the way it was joined: sideways from a row, up or down from a stack.
            val overlapX = min(u.right, lv.box.right) - max(u.left, lv.box.left)
            val overlapY = min(u.bottom, lv.box.bottom) - max(u.top, lv.box.top)
            val stacked = overlapX / max(1f, lv.box.width()) > overlapY / max(1f, lv.box.height())
            if (stacked) {
                val dy = if (lv.box.centerY() >= u.centerY()) u.bottom + 12f * d - lv.box.top else u.top - 12f * d - lv.box.bottom
                pieces.moveBoxTo(p, lv, lv.box.left, lv.box.top + dy)
                lv.offY -= dy
            } else {
                val dx = if (lv.box.centerX() >= u.centerX()) u.right + 12f * d - lv.box.left else u.left - 12f * d - lv.box.right
                pieces.moveBoxTo(p, lv, lv.box.left + dx, lv.box.top)
                lv.offX -= dx
            }
            // Never slid off the screen.
            val b = RectF(lv.box)
            keepOnScreen(listOf(p))
            lv.offX += b.left - lv.box.left
            lv.offY += b.top - lv.box.top
        }
        buzz(CONFIRM)
        save()
        env.changed()
        env.selectedBox(selBox())
        view.invalidate()
    }

    private fun joinPieces(mine: List<Piece>, theirs: List<Piece>, stack: Boolean? = null) {
        val l = list ?: return
        if (mine.isEmpty() || theirs.isEmpty()) return
        val gid = theirs.firstOrNull { it.group != 0 }?.group ?: mine.firstOrNull { it.group != 0 }?.group ?: HomeWidgets.nextGroup(l)
        val style = theirs.firstOrNull { it.style != 0 }?.style ?: mine.firstOrNull { it.style != 0 }?.style ?: 2
        // Where theirs sits, and which side we're on.
        val tc = RectF()
        var first = true
        for (q in theirs) {
            val qv = pieces.measure(q)
            if (first) tc.set(qv.content) else tc.union(qv.content)
            first = false
        }
        val mc = RectF()
        first = true
        for (q in mine) {
            val qv = pieces.measure(q)
            if (first) mc.set(qv.content) else mc.union(qv.content)
            first = false
        }
        // Stacked (one above the other) or side by side: whichever way they already sit.
        val vertical = stack ?: (abs(mc.centerY() - tc.centerY()) / max(1f, mc.height() + tc.height()) >
            abs(mc.centerX() - tc.centerX()) / max(1f, mc.width() + tc.width()))
        val dx: Float
        val dy: Float
        if (vertical) {
            val gap = 6f * d
            dy = if (mc.centerY() >= tc.centerY()) tc.bottom + gap - mc.top else tc.top - gap - mc.bottom
            // Line up the way theirs grows: left edges, middles or right edges.
            dx = when (theirs.first().align) {
                1 -> tc.centerX() - mc.centerX()
                2 -> tc.right - mc.right
                else -> tc.left - mc.left
            }
        } else {
            val gap = 12f * d
            dx = if (mc.centerX() >= tc.centerX()) tc.right + gap - mc.left else tc.left - gap - mc.right
            dy = tc.centerY() - mc.centerY()
        }
        for (q in mine) {
            val qv = pieces.measure(q)
            pieces.moveBoxTo(q, qv, qv.box.left + dx, qv.box.top + dy)
            qv.offX -= dx
            qv.offY -= dy
        }
        // Kept on screen (the slide still eases over from where it was).
        val before = mine.map { RectF(pieces.measure(it).box) }
        keepOnScreen(mine)
        mine.forEachIndexed { i, q ->
            val qv = pieces.measure(q)
            qv.offX += before[i].left - qv.box.left
            qv.offY += before[i].top - qv.box.top
        }
        for (q in mine + theirs) {
            // Only the newcomers merge in; a pill that was already one doesn't come apart and back.
            if (q.group != gid) pieces.live(q.uid).joinA.snap(0f)
            q.group = gid
            q.style = style
            pieces.measure(q)
        }
        buzz(CONFIRM)
    }

    // ================================================================== touch

    fun onTouch(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A touch that never finished (no lift or cancel came) is closed off first.
                if (mode != NONE) finishGesture(false)
                driver = e.getPointerId(0)
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                lastT = e.eventTime
                travel = 0f
                speed = 0f
                fine = false
                fineA.to(0f)
                val sel = selPiece()
                val hit0 = pieces.hit(e.x, e.y, 10f * d)
                if (sel != null) {
                    // Its handles win, unless you've clearly pressed on another piece.
                    val mine = hit0 == null || hit0.uid == sel.uid || (sel.group != 0 && hit0.group == sel.group)
                    val h = if (mine) handleAt(sel, e.x, e.y) else 0
                    if (h != 0) {
                        beginResize(sel, h, e.x, e.y)
                        return
                    }
                }
                // The chosen piece stays chosen when you press on it, even under another one.
                val inSel = sel != null && selBox()?.contains(e.x, e.y) == true
                val hit = if (inSel) sel else hit0
                if (hit != null) {
                    if (hit.uid != selected) buzz(TICK)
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
                    buzz(SOFT)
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
                val dtMs = (e.eventTime - lastT).coerceAtLeast(1L).toFloat()
                lastX = x
                lastY = y
                lastT = e.eventTime
                // How far from where you pressed (not the wiggle along the way).
                travel = max(travel, hypot(x - downX, y - downY))
                // How fast you're going (dp a millisecond), smoothed.
                speed = speed * 0.65f + (hypot(dx, dy) / d / dtMs) * 0.35f
                val k = if (fine) 0.25f else 1f
                dx *= k
                dy *= k
                when (mode) {
                    PRESS, EMPTY -> if (travel > touchSlop) startMove()
                    MOVE -> moveBy(dx, dy)
                    SCALE, WIDE, TALL, FRAME, FRAME_W, FRAME_H -> resizeBy(dx, dy)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val idx = e.actionIndex
                if (e.getPointerId(idx) == driver) {
                    val ni = if (idx == 0) 1 else 0
                    driver = e.getPointerId(ni)
                    // Carry on from the other finger without a jump.
                    downX += e.getX(ni) - lastX
                    downY += e.getY(ni) - lastY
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
            EMPTY -> if (up && travel <= touchSlop) select(-1)
            MOVE, SCALE, WIDE, TALL, FRAME, FRAME_W, FRAME_H -> {
                val before = gestureBefore.ifEmpty { env.store.homeWidgetsJson }
                if (!up) {
                    // Cancelled (the system took the touch, say a back swipe): everything goes back how it was.
                    for (o in startState) {
                        val m = list?.firstOrNull { it.uid == o.uid } ?: continue
                        m.x = o.x; m.y = o.y; m.scale = o.scale; m.w = o.w; m.h = o.h
                        m.bw = o.bw; m.bh = o.bh; m.align = o.align; m.topV2 = o.topV2
                        pieces.liveOrNull(m.uid)?.let { it.offX = 0f; it.offY = 0f }
                        pieces.measure(m)
                    }
                } else if (was != MOVE && madeExact && travel <= touchSlop) {
                    // Only took hold of a handle: the pill goes back to fitting what's inside.
                    target?.let { it.bw = 0f; it.bh = 0f; syncStretch(it); pieces.measure(it) }
                }
                madeExact = false
                val jc = joinCand
                var joined = false
                if (was == MOVE && up && jc != null) {
                    val l = list
                    val theirs = l?.let { lst -> if (jc.group != 0) lst.filter { it.group == jc.group } else lst.filter { it.uid == jc.uid } }
                    if (!theirs.isNullOrEmpty()) {
                        joinPieces(movers, theirs, joinVertical)
                        joined = true
                    }
                }
                joinCand = null
                joinA.to(0f)
                for (m in movers) pieces.liveOrNull(m.uid)?.lift?.to(0f)
                pieces.draggingUid = -1
                pieces.dragSet.clear()
                if (up) save()
                env.changed()
                env.dragging(false)
                if (joined) env.undoable("Joined into one pill", before)
                else if (up && env.store.homeWidgetsJson != before) env.undoable(if (was == MOVE) "Moved" else "Resized", before)
                readoutUntil = SystemClock.uptimeMillis() + 600L
                guideA.to(0f)
                zoneA.to(0f)
                handleA.to(1f)
                env.selectedBox(selBox())
            }
        }
        target = null
        movers = emptyList()
        startState = emptyList()
        gestureBefore = ""
        view.invalidate()
    }

    // ================================================================== moving

    /** What's moving: the piece, or its whole joined pill. */
    private fun movingBox(out: RectF): RectF {
        var first = true
        for (m in movers) {
            val lv = pieces.measure(m)
            if (first) out.set(lv.box) else out.union(lv.box)
            first = false
        }
        return out
    }

    private fun startMove() {
        val p = target ?: return
        val l = list ?: return
        movers = HomeWidgets.members(l, p)
        startState = movers.map { it.copy() }
        gestureBefore = env.store.homeWidgetsJson
        shownS = null; shownS2 = null
        val r = movingBox(r3)
        mode = MOVE
        curL = r.left
        curT = r.top
        moveW = r.width()
        moveH = r.height()
        // You've already moved a little: it catches up to your finger (smoothly), and from now on stays under it.
        val cdx = lastX - downX
        val cdy = lastY - downY
        rawL = r.left + cdx
        rawT = r.top + cdy
        ax.reset()
        ay.reset()
        collectOthers(movers)
        pieces.draggingUid = p.uid
        pieces.dragSet.clear()
        for (m in movers) pieces.dragSet.add(m.uid)
        if (movers.size == 1) pieces.liveOrNull(p.uid)?.lift?.to(1f)
        env.dragging(true)
        guideA.to(1f)
        zoneA.to(1f)
        readA.to(1f)
        handleA.to(0f)
        shift(rawL - curL, rawT - curT, true)
        view.invalidate()
    }

    /** Moves everything that's moving by (dx, dy); [smooth] keeps it looking where it was and eases it over. */
    private fun shift(dx: Float, dy: Float, smooth: Boolean) {
        if (dx == 0f && dy == 0f) return
        for (m in movers) {
            val lv = pieces.measure(m)
            pieces.moveBoxTo(m, lv, lv.box.left + dx, lv.box.top + dy)
            if (smooth) {
                lv.offX -= dx
                lv.offY -= dy
            }
        }
        curL += dx
        curT += dy
    }

    private fun moveBy(dx: Float, dy: Float) {
        rawL += dx
        rawT += dy
        // Going fast slides past lines; slowing down catches them. Matching a spacing that's already
        // there reaches further and holds on even when you're moving, since that's the hard one to hit.
        val slow = (1.25f - 0.6f * speed).coerceIn(0.35f, 1f)
        val reach = snapReach()
        val thr = (if (fine) 2.5f else 5f) * d * slow * reach
        val eqThr = (if (fine) 3.5f else 8f) * d * max(slow, 0.75f) * reach
        val lockX = ax.lock
        val lockY = ay.lock
        var left = if (reach > 0f) solve(ax, rawL, moveW, candsX(rawL, rawT, moveW, moveH), thr, eqThr) else { ax.reset(); rawL }
        var top = if (reach > 0f) solve(ay, rawT, moveH, candsY(left, rawT, moveW, moveH), thr, eqThr) else { ay.reset(); rawT }
        left = left.coerceIn(min(0f, view.width - moveW), max(0f, view.width - moveW))
        top = top.coerceIn(min(0f, view.height - moveH), max(0f, view.height - moveH))
        // Hopping onto (or off) a line eases over instead of jumping; otherwise it's exactly with your finger.
        val hopX = !sameLock(lockX, ax.lock)
        val hopY = !sameLock(lockY, ay.lock)
        val ddx = left - curL
        val ddy = top - curT
        for (m in movers) {
            val lv = pieces.measure(m)
            pieces.moveBoxTo(m, lv, lv.box.left + ddx, lv.box.top + ddy)
            if (hopX) lv.offX += dx - ddx
            if (hopY) lv.offY += dy - ddy
        }
        curL = left
        curT = top
        shownX = ax.lock
        shownY = ay.lock
        guideA.to(1f)
        updateJoin()
        env.selectedBox(selBox())
        view.invalidate()
    }

    private fun sameLock(a: Cand?, b: Cand?): Boolean {
        if (a == null || b == null) return a == null && b == null
        return same(a, b)
    }

    /** Dragged up against another piece (and one of them has a pill): offer to join them. */
    private fun updateJoin() {
        if (!env.store.joinPills) { joinCand = null; return }
        val me = RectF(curL, curT, curL + moveW, curT + moveH)
        val meStyled = movers.any { it.style != 0 }
        var best: Other? = null
        var bestGap = Float.MAX_VALUE
        var vertical = false
        for (o in otherInfo) {
            if (!meStyled && !o.styled) continue
            // Side by side…
            val overlapY = min(me.bottom, o.r.bottom) - max(me.top, o.r.top)
            if (overlapY >= 0.55f * min(me.height(), o.r.height())) {
                val gap = if (me.centerX() >= o.r.centerX()) me.left - o.r.right else o.r.left - me.right
                if (gap <= 8f * d && gap >= -0.45f * min(me.width(), o.r.width()) && abs(gap) < bestGap) {
                    bestGap = abs(gap); best = o; vertical = false
                }
            }
            // …or one above the other.
            val overlapX = min(me.right, o.r.right) - max(me.left, o.r.left)
            if (overlapX >= 0.55f * min(me.width(), o.r.width())) {
                val gap = if (me.centerY() >= o.r.centerY()) me.top - o.r.bottom else o.r.top - me.bottom
                if (gap <= 8f * d && gap >= -0.45f * min(me.height(), o.r.height()) && abs(gap) < bestGap) {
                    bestGap = abs(gap); best = o; vertical = true
                }
            }
        }
        joinVertical = vertical
        if (best !== joinCand) {
            joinCand = best
            if (best != null) {
                buzz(SOFT)
                joinA.to(1f)
            } else {
                joinA.to(0f)
            }
        }
        joinCand?.let { joinShown.set(me); joinShown.union(it.r) }
    }

    /** Everything that isn't moving (a joined pill counts once), and the gaps between neighbours. */
    private fun collectOthers(moving: List<Piece>) {
        others.clear()
        otherInfo.clear()
        rowGaps.clear()
        colGaps.clear()
        val l = list ?: return
        val ids = moving.map { it.uid }.toHashSet()
        // A joined pill that's moving (or being resized) doesn't count as something to snap to.
        val groups = moving.map { it.group }.filter { it != 0 }.toHashSet()
        for (p in l) {
            if (p.uid in ids) continue
            val lv = pieces.liveOrNull(p.uid) ?: continue
            if (lv.removing || lv.box.isEmpty) continue
            if (p.group != 0) {
                if (!groups.add(p.group)) continue
                val r = RectF()
                if (!pieces.groupBox(l, p.group, r)) continue
                otherInfo.add(Other(r, p.uid, p.group, l.any { it.group == p.group && it.style != 0 }))
            } else {
                otherInfo.add(Other(RectF(lv.box), p.uid, 0, p.style != 0))
            }
        }
        for (o in otherInfo) others.add(o.r)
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
        val g = grid()
        if (g > 0f) {
            out.add(Cand(gridNear(left, padX, g), 0, GRID))
            out.add(Cand(gridNear(left + w, padX, g), 2, GRID))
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
        // Nothing straight above or below: the nearest one still sets a spacing to match (stacks often
        // don't line up side to side).
        if (tN == null) for (o in others) if (o.bottom <= top + 0.5f && (tN == null || o.bottom > tN.bottom)) tN = o
        if (bN == null) for (o in others) if (o.top >= top + h - 0.5f && (bN == null || o.top < bN.top)) bN = o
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
        val g = grid()
        if (g > 0f) {
            out.add(Cand(gridNear(top, env.safeTop(), g), 0, GRID))
            out.add(Cand(gridNear(top + h, env.safeTop(), g), 2, GRID))
        }
        return out
    }

    private fun gridNear(v: Float, origin: Float, g: Float) = origin + Math.round((v - origin) / g) * g

    private fun edgeAt(pos: Float, size: Float, edge: Int) = when (edge) {
        1 -> pos + size / 2f
        2 -> pos + size
        else -> pos
    }

    private fun same(a: Cand, b: Cand) = a.edge == b.edge && a.kind == b.kind && abs(a.v - b.v) < 1f

    /**
     * One axis: [raw] is where your finger puts the piece's start edge. Within [thr] of a line it
     * snaps; it lets go a little further out, and that line then stays quiet until you're well
     * away from it (so you can still leave a hair's gap). Grid lines give way to real alignments.
     */
    private fun solve(axis: Axis, raw: Float, size: Float, cands: List<Cand>, thr: Float, eqThr: Float = thr): Float {
        val lk = axis.lock
        if (lk != null) {
            val cur = cands.firstOrNull { same(it, lk) }
            if (cur != null) {
                val want = cur.v - edgeAt(0f, size, cur.edge)
                val hold = (if (cur.kind == EQUAL) eqThr else thr) * 1.3f + 0.5f * d
                if (abs(raw - want) <= hold) {
                    // An even spacing close by takes over from an edge line it was sitting on.
                    if (cur.kind != EQUAL) {
                        val eq = cands.firstOrNull { cd ->
                            cd.kind == EQUAL && !same(cd, cur) && abs(edgeAt(raw, size, cd.edge) - cd.v) <= eqThr * 0.8f &&
                                axis.muted.none { abs(it[0] - cd.v) < 1f && it[1].toInt() == cd.edge }
                        }
                        if (eq != null) {
                            axis.lock = eq
                            buzz(SOFT)
                            return eq.v - edgeAt(0f, size, eq.edge)
                        }
                    }
                    axis.lock = cur
                    return want
                }
            }
            if (lk.kind != GRID) axis.muted.add(floatArrayOf(lk.v, lk.edge.toFloat()))
            axis.lock = null
        }
        val quiet = 12f * d
        axis.muted.removeAll { abs(edgeAt(raw, size, it[1].toInt()) - it[0]) > quiet }
        var best: Cand? = null
        var bestD = Float.MAX_VALUE
        for (cd in cands) {
            if (axis.muted.any { abs(it[0] - cd.v) < 1f && it[1].toInt() == cd.edge }) continue
            val dd = abs(edgeAt(raw, size, cd.edge) - cd.v)
            if (dd > (if (cd.kind == EQUAL) eqThr else thr)) continue
            // Even spacing first, then real lines, the grid last.
            val rank = dd + when (cd.kind) { EQUAL -> -3f * d; GRID -> 1.5f * d; else -> 0f }
            if (rank < bestD) { bestD = rank; best = cd }
        }
        if (best != null) {
            axis.lock = best
            if (best.kind != GRID) buzz(if (best.kind == EQUAL) SOFT else TICK)
            return best.v - edgeAt(0f, size, best.edge)
        }
        return raw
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
        out.inset(-8f * d, -7f * d)
    }

    private fun handlePoint(p: Piece, lv: HomePieces.Live, h: Int): FloatArray? {
        outline(lv, r1)
        r1.offset(lv.offX, lv.offY)
        // A pill reshapes from all three: corner (freely), side (wider) and bottom (taller). Turned on
        // its side without one, it just sizes from the corner.
        val grow = when {
            p.style != 0 -> HomeWidgets.GROW_BOTH
            lv.rot != 0 -> HomeWidgets.GROW_SCALE
            else -> HomeWidgets.growOf(p)
        }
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
        movers = listOf(p)
        mode = when {
            p.style != 0 && h == 2 -> FRAME_W
            p.style != 0 && h == 3 -> FRAME_H
            p.style != 0 -> FRAME
            h == 2 -> WIDE
            h == 3 -> TALL
            else -> SCALE
        }
        startState = listOf(p.copy())
        gestureBefore = env.store.homeWidgetsJson
        shownX = null; shownY = null; shownS = null; shownS2 = null
        // Reshaping a pill gives it an exact size, starting from the one it has now (undone if you don't move).
        madeExact = p.style != 0 && !p.fixed
        if (madeExact) {
            p.bw = lv.box.width() / d
            p.bh = lv.box.height() / d
            pieces.measure(p)
        }
        startB.set(lv.box)
        startC.set(lv.content)
        s0 = p.scale
        // Its own size as it sits (turned on its side, that's the other way round).
        nw0 = if (lv.rot != 0) lv.nh else lv.nw
        nh0 = if (lv.rot != 0) lv.nw else lv.nh
        vfx = x
        vfy = y
        // Where on the handle you took hold of it (against the pill's own edge), so it doesn't jump.
        grabX = x - (if (p.align == 2) startB.left else startB.right)
        grabY = y - startB.bottom
        sa.reset()
        sb.reset()
        collectOthers(movers)
        pieces.draggingUid = p.uid
        pieces.dragSet.clear()
        pieces.dragSet.add(p.uid)
        env.dragging(true)
        buzz(TICK)
        guideA.to(1f)
        readA.to(1f)
        resizeLabel = ""
        view.invalidate()
    }

    /** Lines a resized edge can snap to: across (margins, middle, others' edges, the grid) or down. */
    private fun xLines(): List<Float> {
        val out = ArrayList<Float>()
        out.add(padX); out.add(view.width - padX); out.add(view.width / 2f)
        for (o in others) { out.add(o.left); out.add(o.right); out.add(o.centerX()) }
        val g = grid()
        if (g > 0f) { var v = padX - ((padX / g).toInt()) * g; while (v < view.width) { out.add(v); v += g } }
        return out
    }

    private fun yLines(): List<Float> {
        val out = ArrayList<Float>()
        out.add(env.safeBottom())
        for (o in others) { out.add(o.top); out.add(o.bottom); out.add(o.centerY()) }
        val g = grid()
        if (g > 0f) { val t = env.safeTop(); var v = t - ((t / g).toInt()) * g; while (v < view.height) { out.add(v); v += g } }
        return out
    }

    /** Where the moving side edge is at scale [s] (the pill's edge when it has one). */
    private fun edgeXAt(p: Piece, s: Float): Float {
        val pad = if (p.style != 0) pieces.padHAt(p, s) else 0f
        return when (p.align) {
            2 -> startC.right - nw0 * s - pad
            1 -> startC.centerX() + nw0 * s / 2f + pad
            else -> startC.left + nw0 * s + pad
        }
    }

    private fun edgeYAt(p: Piece, s: Float): Float {
        val pad = if (p.style != 0) pieces.padVAt(p, s) else 0f
        return startC.top + nh0 * s + pad
    }

    /** The scale where [f] (rising or falling with scale) reaches [v]. */
    private fun scaleFor(f: (Float) -> Float, v: Float, lo: Float, hi: Float): Float {
        val rising = f(hi) >= f(lo)
        var a = lo
        var b = hi
        repeat(22) {
            val m = (a + b) / 2f
            val fv = f(m)
            if ((fv < v) == rising) a = m else b = m
        }
        return (a + b) / 2f
    }

    private fun resizeBy(dx: Float, dy: Float) {
        val p = target ?: return
        val k = HomeWidgets.kind(p.type)
        vfx += dx
        vfy += dy
        val thr = (if (fine) 2.5f else 5f) * d * snapReach()
        val fx = vfx - grabX
        val fy = vfy - grabY
        when (mode) {
            SCALE -> {
                // Follow the finger along the corner's diagonal…
                val ax0 = if (p.align == 2) startB.right else if (p.align == 1) startB.centerX() else startB.left
                val hx = (if (p.align == 2) startB.left else startB.right) - ax0
                val hy = startB.bottom - startB.top
                val len2 = max(1f, hx * hx + hy * hy)
                val ratio = ((fx - ax0) * hx + (fy - startB.top) * hy) / len2
                val sRaw = (s0 * ratio).coerceIn(k.minScale, k.maxScale)
                // …and snap the moving edge to lines, or to the same size as other pieces' pills.
                val fX: (Float) -> Float = { s -> edgeXAt(p, s) }
                val cands = ArrayList<Cand>()
                for (v in xLines()) cands.add(Cand(v, 0, EDGE, line = v, vert = true))
                // (Only lines and sizes it can actually reach between its smallest and biggest.)
                for (v in yLines()) {
                    val s = scaleFor({ edgeYAt(p, it) }, v, k.minScale, k.maxScale)
                    if (abs(edgeYAt(p, s) - v) < 1f) cands.add(Cand(fX(s), 0, EDGE, line = v, vert = false))
                }
                for (o in others) {
                    // Same width or height as another pill.
                    val sw = scaleFor({ footW(p, it) }, o.width(), k.minScale, k.maxScale)
                    if (abs(footW(p, sw) - o.width()) < 1f) cands.add(Cand(fX(sw), 0, SIZE, a = o))
                    val sh = scaleFor({ footH(p, it) }, o.height(), k.minScale, k.maxScale)
                    if (abs(footH(p, sh) - o.height()) < 1f) cands.add(Cand(fX(sh), 0, SIZE, a = o, vert = false))
                }
                val edge = solve(sa, fX(sRaw), 0f, cands, thr)
                val s = scaleFor(fX, edge, k.minScale, k.maxScale).coerceIn(k.minScale, k.maxScale)
                p.scale = s
                resizeLabel = "${(s * 100).roundToInt()}%"
            }
            FRAME, FRAME_W, FRAME_H -> {
                // A pill reshapes freely: its top stays put, and its side grows the way the piece does.
                var w = startB.width()
                var h = startB.height()
                if (mode != FRAME_H) {
                    val rawW = when (p.align) {
                        2 -> startB.right - fx
                        1 -> 2f * (fx - startB.centerX())
                        else -> fx - startB.left
                    }
                    val cw = ArrayList<Cand>()
                    for (v in xLines()) {
                        val ww = when (p.align) { 2 -> startB.right - v; 1 -> 2f * (v - startB.centerX()); else -> v - startB.left }
                        if (ww > 20f * d) cw.add(Cand(ww, 0, EDGE, line = v, vert = true))
                    }
                    for (o in others) cw.add(Cand(o.width(), 0, SIZE, a = o))
                    // Narrower than what's inside shrinks it to fit, down to a point.
                    w = max(max(20f * d, 2f * pieces.padH(p) + nw0 * p.scale * HomePieces.MIN_FIT), solve(sa, rawW, 0f, cw, thr))
                }
                if (mode != FRAME_W) {
                    val rawH = fy - startB.top
                    val ch = ArrayList<Cand>()
                    for (v in yLines()) {
                        val hh = v - startB.top
                        if (hh > 16f * d) ch.add(Cand(hh, 0, EDGE, line = v, vert = false))
                    }
                    for (o in others) ch.add(Cand(o.height(), 0, SIZE, a = o, vert = false))
                    h = max(max(16f * d, 2f * pieces.padV(p) + nh0 * p.scale * HomePieces.MIN_FIT), solve(sb, rawH, 0f, ch, thr))
                }
                p.bw = w / d
                p.bh = h / d
                keepTop(p, startB.top)
                syncStretch(p)
                resizeLabel = when (mode) {
                    FRAME_W -> "${(w / d).roundToInt()} wide"
                    FRAME_H -> "${(h / d).roundToInt()} tall"
                    else -> "${(w / d).roundToInt()} × ${(h / d).roundToInt()}"
                }
            }
            WIDE -> {
                val pad = if (p.style != 0) pieces.padH(p) else 0f
                val raw = when (p.align) {
                    2 -> startB.right - fx
                    1 -> 2f * (fx - startB.centerX())
                    else -> fx - startB.left
                }
                val minW = min(k.minW * d * s0 + 2f * pad, startB.width())
                val cands = ArrayList<Cand>()
                for (v in xLines()) {
                    val w = when (p.align) { 2 -> startB.right - v; 1 -> 2f * (v - startB.centerX()); else -> v - startB.left }
                    if (w >= minW) cands.add(Cand(w, 0, EDGE, line = v, vert = true))
                }
                for (o in others) if (o.width() >= minW) cands.add(Cand(o.width(), 0, SIZE, a = o))
                val w = max(minW, solve(sa, raw, 0f, cands, thr))
                p.w = (w - 2f * pad) / s0 / d
                resizeLabel = "${(w / d).roundToInt()} wide"
            }
            TALL -> {
                val pad = if (p.style != 0) pieces.padV(p) else 0f
                val raw = fy - startB.top
                val minH = k.minH * d * s0 + 2f * pad
                val cands = ArrayList<Cand>()
                for (v in yLines()) {
                    val hh = v - startB.top
                    if (hh >= minH) cands.add(Cand(hh, 0, EDGE, line = v, vert = false))
                }
                for (o in others) if (o.height() >= minH) cands.add(Cand(o.height(), 0, SIZE, a = o, vert = false))
                val hh = max(minH, solve(sa, raw, 0f, cands, thr))
                p.h = (hh - 2f * pad) / s0 / d
                resizeLabel = "${(hh / d).roundToInt()} tall"
            }
        }
        // While you size it, its top stays under control even if it grows upward.
        if (p.vAlign == 2) keepTop(p, startB.top)
        pieces.measure(p)
        shownS = sa.lock
        shownS2 = sb.lock
        env.selectedBox(selBox())
        view.invalidate()
    }

    /** Keeps the pill's top at [top] (after its size changed). */
    private fun keepTop(p: Piece, top: Float) {
        val lv = pieces.measure(p)
        pieces.moveBoxTo(p, lv, lv.box.left, top)
    }

    /** Things that stretch (the verse, a widget, a graph…) fill their exact pill. */
    private fun syncStretch(p: Piece) {
        if (!p.fixed) return
        val k = HomeWidgets.kind(p.type)
        val grow = HomeWidgets.growOf(p)
        val s = p.scale.coerceAtLeast(0.1f)
        // On its side, its own width runs up the pill.
        val turned = pieces.measure(p).rot != 0
        val roomW = if (turned) p.bh * d - 2f * pieces.padV(p) else p.bw * d - 2f * pieces.padH(p)
        val roomH = if (turned) p.bw * d - 2f * pieces.padH(p) else p.bh * d - 2f * pieces.padV(p)
        if (grow == HomeWidgets.GROW_WIDE || grow == HomeWidgets.GROW_BOTH) p.w = max(k.minW, roomW / s / d)
        if (grow == HomeWidgets.GROW_TALL || grow == HomeWidgets.GROW_BOTH) p.h = max(k.minH, roomH / s / d)
        pieces.measure(p)
    }

    /** Its pill's width and height at scale [s], fitting what's inside. */
    private fun footW(p: Piece, s: Float) = nw0 * s + (if (p.style != 0) 2f * pieces.padHAt(p, s) else 0f)
    private fun footH(p: Piece, s: Float) = nh0 * s + (if (p.style != 0) 2f * pieces.padVAt(p, s) else 0f)

    // ================================================================== placing new pieces

    private fun placeFree(p: Piece) {
        collectOthers(listOf(p))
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
                pieces.moveBoxTo(p, lv, padX, y)
                return
            }
            y += step
        }
        pieces.moveBoxTo(p, lv, (view.width - bw) / 2f, view.height * 0.35f)
    }

    // ================================================================== drawing

    private var gridPts: FloatArray? = null
    private var gridKey = ""

    /** The editing overlay: grid, outlines, snap lines, pink gap markers, distances, joins and handles. */
    fun draw(c: Canvas, dt: Float, now: Long): Boolean {
        val l = list ?: return false
        var moving = false
        moving = selA.step(dt, now) or moving
        moving = handleA.step(dt, now) or moving
        moving = guideA.step(dt, now) or moving
        moving = zoneA.step(dt, now) or moving
        moving = fineA.step(dt, now) or moving
        moving = joinA.step(dt, now) or moving
        moving = gridA.step(dt, now) or moving
        val active = mode == MOVE || resizing()
        val reading = active || now < readoutUntil
        readA.to(if (reading) 1f else 0f)
        moving = readA.step(dt, now) or moving
        if (now < readoutUntil) moving = true

        // Hops onto snap lines melt away quickly.
        val decay = exp(-dt / 0.045f)
        for (p in l) {
            val lv = pieces.liveOrNull(p.uid) ?: continue
            if (lv.offX != 0f || lv.offY != 0f) {
                lv.offX *= decay
                lv.offY *= decay
                if (abs(lv.offX) < 0.3f) lv.offX = 0f
                if (abs(lv.offY) < 0.3f) lv.offY = 0f
                moving = true
            }
        }

        drawGrid(c, active)

        // Every piece (a joined pill once): a faint dashed outline, fainter while one moves.
        val groupsDone = HashSet<Int>()
        for (p in l) {
            val lv = pieces.liveOrNull(p.uid) ?: continue
            if (lv.box.isEmpty || lv.removing) continue
            if (p.group != 0) {
                if (!groupsDone.add(p.group)) continue
                if (!pieces.groupBox(l, p.group, r1)) continue
                if (l.any { it.group == p.group && it.uid == selected }) continue
                r1.inset(-8f * d, -7f * d)
                r1.offset(lv.offX, lv.offY)
            } else {
                if (p.uid == selected) continue
                outline(lv, r1)
                r1.offset(lv.offX, lv.offY)
            }
            line.strokeWidth = 1f * d
            line.pathEffect = dash
            line.color = Retro.withAlpha(Retro.INK, (if (active) 0.16f else 0.38f) * lv.appear.value.coerceIn(0f, 1f))
            c.drawRoundRect(r1, 14f * d, 14f * d, line)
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

        // About to join: a warm glow around both, and a word on what letting go does.
        val ja = joinA.value.coerceIn(0f, 1f)
        if (ja > 0.01f && !joinShown.isEmpty) {
            r1.set(joinShown)
            val grow = 6f * d * ja
            r1.inset(-grow, -grow)
            line.strokeWidth = 2f * d
            line.color = Retro.withAlpha(Retro.RING[1], 0.85f * ja)
            c.drawRoundRect(r1, r1.height() / 2f, r1.height() / 2f, line)
            fill.color = Retro.withAlpha(Retro.RING[1], 0.08f * ja)
            c.drawRoundRect(r1, r1.height() / 2f, r1.height() / 2f, fill)
            bubble(c, "Let go to join", r1.centerX(), r1.top - 16f * d - 6f * d * (1f - ja), ja, Retro.RING[1], Retro.BG)
        }

        val sel = l.firstOrNull { it.uid == selected }
        val slv = sel?.let { pieces.liveOrNull(it.uid) }
        val ga = guideA.value.coerceIn(0f, 1f)
        if (sel != null && slv != null && !slv.box.isEmpty) {
            val me = RectF(selBox() ?: slv.box)
            if (ga > 0.01f) {
                if (resizing() || (shownS != null || shownS2 != null) && mode == NONE) {
                    shownS?.let { drawResizeGuide(c, it, slv.box, ga) }
                    shownS2?.let { drawResizeGuide(c, it, slv.box, ga) }
                } else {
                    shownX?.let { drawGuide(c, it, me, true, ga) }
                    shownY?.let { drawGuide(c, it, me, false, ga) }
                }
            }
            val ra = readA.value.coerceIn(0f, 1f)
            if (ra > 0.01f && !resizing() && ja < 0.5f) drawDistances(c, me, ra)

            // The chosen one: a solid outline that pops in (round its joined pill, with its own part dashed).
            val selV = selA.value
            r1.set(me)
            r1.inset(-8f * d, -7f * d)
            r1.offset(slv.offX, slv.offY)
            val grow = 1f - 0.06f * (1f - selV)
            r2.set(r1.centerX() - r1.width() / 2f * grow, r1.centerY() - r1.height() / 2f * grow,
                r1.centerX() + r1.width() / 2f * grow, r1.centerY() + r1.height() / 2f * grow)
            line.strokeWidth = 1.6f * d
            line.color = Retro.withAlpha(Retro.RING[1], selV.coerceIn(0f, 1f))
            c.drawRoundRect(r2, 14f * d, 14f * d, line)
            if (sel.group != 0) {
                r1.set(slv.content)
                r1.inset(-4f * d, -3f * d)
                r1.offset(slv.offX, slv.offY)
                line.pathEffect = dash
                line.strokeWidth = 1.2f * d
                c.drawRoundRect(r1, 8f * d, 8f * d, line)
                line.pathEffect = null
            }

            // Handles (not while moving).
            val ha = handleA.value
            if (ha > 0.01f && mode != MOVE) {
                for (h in 1..3) {
                    val pt = handlePoint(sel, slv, h) ?: continue
                    val hot = (mode == SCALE || mode == FRAME) && h == 1 || (mode == WIDE || mode == FRAME_W) && h == 2 ||
                        (mode == TALL || mode == FRAME_H) && h == 3
                    drawHandle(c, pt[0], pt[1], h, ha, hot)
                }
            }
            if (resizeLabel.isNotEmpty() && resizing()) {
                // Above the piece, where your thumb isn't (below it when it's right at the top).
                val by = if (me.top - 34f * d > env.safeTop()) me.top - 30f * d else me.bottom + 30f * d
                bubble(c, resizeLabel, me.centerX().coerceIn(60f * d, view.width - 60f * d), by, 1f, Retro.INK, Retro.BG)
            }
            val fa = fineA.value.coerceIn(0f, 1f)
            if (fa > 0.01f) bubble(c, "Fine · ¼ speed", me.centerX(), me.top - 22f * d - 6f * d * (1f - fa), fa, pink, Color.WHITE)
        }
        if (ga <= 0.01f && mode == NONE) { shownX = null; shownY = null; shownS = null; shownS2 = null }
        return moving
    }

    /** Faint dots where the grid lines cross; a bit stronger while you're moving something. */
    private fun drawGrid(c: Canvas, active: Boolean) {
        val g = grid()
        val ga = gridA.value.coerceIn(0f, 1f)
        if (g <= 0f || ga <= 0.01f) return
        val top = env.safeTop()
        val key = "${view.width}x${view.height}|$g|$top"
        var pts = gridPts
        if (pts == null || key != gridKey) {
            val xs = ArrayList<Float>()
            var x = padX - ((padX / g).toInt()) * g
            while (x <= view.width) { xs.add(x); x += g }
            val ys = ArrayList<Float>()
            var y = top - ((top / g).toInt()) * g
            while (y <= view.height) { ys.add(y); y += g }
            pts = FloatArray(xs.size * ys.size * 2)
            var i = 0
            for (yy in ys) for (xx in xs) { pts[i++] = xx; pts[i++] = yy }
            gridPts = pts
            gridKey = key
        }
        dot.strokeWidth = (if (g < 12f * d) 1.6f else 2.2f) * d
        dot.color = Retro.withAlpha(Retro.INK, ga * (if (active) 0.26f else 0.13f))
        c.drawPoints(pts, dot)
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
            GRID -> {
                line.color = Retro.withAlpha(pink, 0.35f * a)
                line.pathEffect = dash
                if (across) c.drawLine(cd.v, me.top - 24f * d, cd.v, me.bottom + 24f * d, line)
                else c.drawLine(me.left - 24f * d, cd.v, me.right + 24f * d, cd.v, line)
                line.pathEffect = null
            }
            CLEAR -> Unit // the spot itself lights up
        }
    }

    private fun drawResizeGuide(c: Canvas, cd: Cand, me: RectF, a: Float) {
        if (cd.kind == SIZE) {
            // Same size as another pill: outline that one too.
            val o = cd.a ?: return
            line.strokeWidth = 1.4f * d
            line.color = Retro.withAlpha(pink, 0.85f * a)
            r2.set(o)
            r2.inset(-3f * d, -3f * d)
            c.drawRoundRect(r2, 12f * d, 12f * d, line)
            bubble(c, if (cd.vert) "same width" else "same height", o.centerX(), o.top - 14f * d, a, pink, Color.WHITE)
            return
        }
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
        private const val FRAME = 7
        private const val FRAME_W = 8
        private const val FRAME_H = 9
        private const val SLOP = 5f

        private const val MARGIN = 0
        private const val CENTER = 1
        private const val EDGE = 2
        private const val EQUAL = 3
        private const val CLEAR = 4
        private const val SIZE = 5
        private const val GRID = 6

        private const val TICK = 0
        private const val CONFIRM = 2
        private const val SOFT = 3
    }
}
