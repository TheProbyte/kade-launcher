package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The bar under the home screen while you arrange its widgets: tap one on the home screen to
 * choose its style, size and side (or hide it); with none picked, style them all or start over.
 */
@SuppressLint("ViewConstructor")
class WidgetBar(
    ctx: Context,
    private val store: Store,
    private val glassSource: () -> Pair<Bitmap, Bitmap>?,
    private val listener: Listener,
) : LinearLayout(ctx) {

    interface Listener {
        fun changed()
        fun reset()
        fun done()
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private var sel = -1
    private var bottomInset = 0

    var isOpen = false
        private set

    init {
        orientation = VERTICAL
        isClickable = true
        visibility = GONE
        setOnApplyWindowInsetsListener { _, insets ->
            bottomInset = insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
            setPadding(dp(22), dp(16), dp(22), bottomInset + dp(10))
            insets
        }
        setPadding(dp(22), dp(16), dp(22), dp(10))
    }

    fun show() {
        isOpen = true
        sel = -1
        visibility = VISIBLE
        val src = glassSource()
        background = if (src != null) GlassDrawable(this, src.first, src.second, 26f * d, d) else ColorDrawable(Retro.withAlpha(Retro.SHEET, 0.97f))
        build()
        translationY = 80f * d
        alpha = 0f
        animate().translationY(0f).alpha(1f).setDuration(280L).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        animate().translationY(80f * d).alpha(0f).setDuration(200L).withEndAction { if (!isOpen) visibility = GONE }.start()
    }

    /** A widget was picked on the home screen (-1: none). */
    fun select(id: Int) {
        if (id == sel) return
        sel = id
        build()
    }

    /** While a widget is dragged the bar steps back, so you can drop things down low too. */
    fun dragging(on: Boolean) {
        animate().cancel()
        animate().alpha(if (on) 0.12f else 1f).setDuration(160L).start()
    }

    private fun tick() {
        if (store.haptics != 0) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun build() {
        removeAllViews()
        val head = LinearLayout(context)
        head.orientation = HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        val title = TextView(context)
        title.text = if (sel >= 0) HomeWidgets.NAMES[sel] else "Home widgets"
        title.typeface = Fonts.display
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
        title.setTextColor(Retro.INK)
        head.addView(title, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val done = TextView(context)
        done.text = "Done"
        done.typeface = Fonts.bodyMedium
        done.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        done.setTextColor(Retro.RING[1])
        done.setPadding(dp(14), dp(6), 0, dp(6))
        done.setOnClickListener { listener.done() }
        head.addView(done)
        addView(head)

        val pls = HomeWidgets.load(store)
        if (sel < 0 || pls == null) {
            val hint = TextView(context)
            hint.text = "Drag anything to move it; it snaps to the middle, the sides and the other pieces. Tap one to style it."
            hint.typeface = Fonts.body
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            hint.setTextColor(Retro.DIM)
            hint.setPadding(0, dp(8), 0, 0)
            addView(hint)
            if (pls != null) {
                val all = pls.map { it.style }.distinct().singleOrNull() ?: -1
                addView(pills("Style for everything", HomeWidgets.STYLES.toList(), all) { v ->
                    for (p in pls) p.style = v
                    HomeWidgets.save(store, pls)
                    listener.changed()
                })
            }
            val reset = TextView(context)
            reset.text = "Back to the built-in layout"
            reset.typeface = Fonts.bodyMedium
            reset.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            reset.setTextColor(Retro.RING[0])
            reset.setPadding(0, dp(16), 0, dp(6))
            reset.setOnClickListener { tick(); listener.reset() }
            addView(reset)
            return
        }
        val p = pls[sel]
        addView(pills("Style", HomeWidgets.STYLES.toList(), p.style) { v -> p.style = v; commit(pls) })
        val sizes = if (sel == HomeWidgets.VERSE) listOf("Narrow", "Medium", "Wide") else HomeWidgets.SIZES.toList()
        addView(pills("Size", sizes, p.size) { v -> p.size = v; commit(pls) })
        addView(pills("Side", HomeWidgets.ALIGNS.toList(), p.align) { v ->
            // Moves it to that side (or the middle), keeping its height.
            val margin = 32f * d / resources.displayMetrics.widthPixels
            p.align = v
            p.x = when (v) { 1 -> 0.5f; 2 -> 1f - margin; else -> margin }
            commit(pls)
        })
        addView(pills("Show", listOf("Shown", "Hidden"), if (p.hidden) 1 else 0) { v -> p.hidden = v == 1; commit(pls) })
    }

    private fun commit(pls: Array<HomeWidgets.Place>) {
        HomeWidgets.save(store, pls)
        listener.changed()
    }

    private fun pills(name: String, options: List<String>, current: Int, onPick: (Int) -> Unit): View {
        val box = LinearLayout(context)
        box.orientation = VERTICAL
        box.setPadding(0, dp(12), 0, 0)
        box.addView(TextView(context).apply {
            text = name.uppercase()
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.16f
            setTextColor(Retro.DIM)
        })
        val hs = HorizontalScrollView(context)
        hs.isHorizontalScrollBarEnabled = false
        hs.overScrollMode = OVER_SCROLL_NEVER
        val row = LinearLayout(context)
        row.orientation = HORIZONTAL
        var cur = current
        fun paint() {
            for (i in 0 until row.childCount) {
                val t = row.getChildAt(i) as TextView
                val on = i == cur
                t.typeface = if (on) Fonts.bodyMedium else Fonts.body
                t.setTextColor(if (on) Retro.BG else Retro.INK)
                t.background = GradientDrawable().apply {
                    cornerRadius = 40f * d
                    if (on) setColor(Retro.INK) else setStroke(dp(1).coerceAtLeast(1), Retro.withAlpha(Retro.INK, 0.25f))
                }
            }
        }
        options.forEachIndexed { i, o ->
            val t = TextView(context)
            t.text = o
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            t.setPadding(dp(14), dp(7), dp(14), dp(7))
            t.setOnClickListener {
                if (cur == i) return@setOnClickListener
                tick()
                cur = i
                onPick(i)
                paint()
            }
            row.addView(t, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { rightMargin = dp(8) })
        }
        paint()
        hs.addView(row)
        box.addView(hs, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        return box
    }
}
