package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Outline
import android.os.Bundle
import android.util.SizeF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.widget.FrameLayout

/**
 * Real Android widgets on the home screen: each one is a live view laid exactly over its piece's
 * spot (the home screen draws the glass frame underneath), following it as it moves, sizes and
 * fades. While you're arranging, touches pass straight through to the arranging.
 */
@SuppressLint("ViewConstructor")
class WidgetLayer(ctx: Context, private val host: AppWidgetHost, private val mgr: AppWidgetManager) : FrameLayout(ctx) {

    /** One widget's spot: its own size (px) at [scale], an extra [pop] for animations, and its alpha. */
    class Spot(
        val id: Int, val left: Float, val top: Float, val w: Int, val h: Int,
        val scale: Float, val pop: Float, val alpha: Float, val wDp: Int, val hDp: Int,
    )

    private val d = resources.displayMetrics.density
    private val views = HashMap<Int, AppWidgetHostView>()
    private val sizes = HashMap<Int, String>()
    private val pendingSize = HashMap<Int, Runnable>()

    /** Arranging: touches go to the home screen underneath instead. */
    var passThrough = false
    /** Held still on a widget: the home menu opens there (x, y on screen). */
    var onHold: ((Float, Float) -> Unit)? = null
    /** The rest of a touch after a hold, for the home menu to follow your finger. */
    var onHoldTouch: ((MotionEvent) -> Unit)? = null

    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private var downX = 0f
    private var downY = 0f
    private var held = false
    private val holdRun = Runnable {
        held = true
        // The widget lets go of this touch; the menu takes it from here.
        val now = SystemClock.uptimeMillis()
        val c = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, downX, downY, 0)
        toWidgets(c)
        c.recycle()
        onHold?.invoke(downX, downY)
    }

    private fun toWidgets(ev: MotionEvent): Boolean = super.dispatchTouchEvent(ev)

    init {
        clipChildren = false
        clipToPadding = false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (passThrough) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Only touches that land on a widget belong here; the rest go to the home screen.
                if (views.values.none { hits(it, ev.x, ev.y) }) return false
                downX = ev.x
                downY = ev.y
                held = false
                removeCallbacks(holdRun)
                postDelayed(holdRun, 600L)
            }
            MotionEvent.ACTION_MOVE -> if (!held && Math.hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > slop) removeCallbacks(holdRun)
            MotionEvent.ACTION_POINTER_DOWN -> removeCallbacks(holdRun)
        }
        if (held) {
            onHoldTouch?.invoke(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) held = false
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) removeCallbacks(holdRun)
        return super.dispatchTouchEvent(ev)
    }

    private fun hits(v: View, x: Float, y: Float): Boolean {
        if (v.visibility != VISIBLE || v.alpha < 0.05f) return false
        val l = v.translationX
        val t = v.translationY
        return x >= l && x <= l + v.width * v.scaleX && y >= t && y <= t + v.height * v.scaleY
    }

    fun sync(spots: List<Spot>) {
        val keep = HashSet<Int>()
        for (s in spots) {
            keep.add(s.id)
            var v = views[s.id]
            if (v == null) {
                val info = try { mgr.getAppWidgetInfo(s.id) } catch (e: Exception) { null } ?: continue
                v = try { host.createView(context, s.id, info) } catch (e: Exception) { null } ?: continue
                v.clipToOutline = true
                v.outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, 18f * d)
                    }
                }
                v.pivotX = 0f
                v.pivotY = 0f
                views[s.id] = v
                addView(v, LayoutParams(s.w, s.h))
            }
            val lp = v.layoutParams
            if (lp.width != s.w || lp.height != s.h) {
                lp.width = s.w
                lp.height = s.h
                v.layoutParams = lp
            }
            val key = "${s.wDp}x${s.hDp}"
            if (sizes[s.id] != key) {
                val first = sizes[s.id] == null
                sizes[s.id] = key
                // While it's being resized, tell the widget's app its new size once it settles (not every dp).
                val hv: AppWidgetHostView = v
                val wDp = s.wDp
                val hDp = s.hDp
                pendingSize.remove(s.id)?.let { removeCallbacks(it) }
                val send = Runnable {
                    try {
                        hv.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp.toFloat(), hDp.toFloat())))
                    } catch (e: Exception) { }
                }
                if (first) send.run() else { pendingSize[s.id] = send; postDelayed(send, 300L) }
            }
            // Scaled about its own middle for the pop, and to its size from the top-left.
            val k = s.scale * s.pop
            val bw = s.w * s.scale
            val bh = s.h * s.scale
            v.scaleX = k
            v.scaleY = k
            v.translationX = s.left + (bw - s.w * k) / 2f
            v.translationY = s.top + (bh - s.h * k) / 2f
            v.alpha = s.alpha
            v.visibility = if (s.alpha < 0.01f) INVISIBLE else VISIBLE
        }
        val it = views.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.key !in keep) {
                removeView(e.value)
                sizes.remove(e.key)
                it.remove()
            }
        }
    }

    /** Fades every widget out (or back) with the rest of the home screen's pieces. */
    fun fadeAll(alpha: Float) {
        for (v in views.values) {
            v.alpha = alpha
            v.visibility = if (alpha < 0.01f) INVISIBLE else VISIBLE
        }
    }
}
