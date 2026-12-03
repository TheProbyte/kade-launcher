package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.TextView

/** A small pill near the bottom for a few seconds after a layout change: "Removed   UNDO". */
@SuppressLint("ViewConstructor")
class UndoPill(ctx: Context, private val haptics: () -> Boolean) : TextView(ctx) {

    private val d = resources.displayMetrics.density
    private var onUndo: (() -> Unit)? = null
    private val hideLater = Runnable { dismiss() }
    private var stayMs = HIDE_MS

    init {
        typeface = Fonts.bodyMedium
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setTextColor(Retro.INK)
        gravity = Gravity.CENTER
        isSingleLine = true
        setPadding((22 * d).toInt(), (13 * d).toInt(), (22 * d).toInt(), (13 * d).toInt())
        background = GradientDrawable().apply {
            setColor(Retro.withAlpha(Retro.SHEET, 0.97f))
            cornerRadius = 40f * d
            setStroke((1 * d).toInt().coerceAtLeast(1), Retro.withAlpha(Retro.INK, 0.14f))
        }
        elevation = 10f * d
        visibility = GONE
        setOnClickListener {
            val cb = onUndo ?: return@setOnClickListener
            onUndo = null
            if (haptics()) performHapticFeedback(HapticFeedbackConstants.CONFIRM)
            cb()
            dismiss()
        }
    }

    /** Something covering the bottom of the screen (the widget bar): sit above it. */
    var above: () -> Int = { 0 }

    fun show(message: String, color: Int, action: String = "UNDO", forMs: Long = HIDE_MS, undo: () -> Unit) {
        onUndo = undo
        stayMs = forMs
        val s = SpannableStringBuilder(message).append("    ")
        val start = s.length
        s.append(action)
        s.setSpan(ForegroundColorSpan(color), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        text = s
        reposition()
        removeCallbacks(hideLater)
        animate().cancel()
        if (visibility != VISIBLE) {
            alpha = 0f
            translationY = 18f * d
            visibility = VISIBLE
        }
        animate().alpha(1f).translationY(0f).setDuration(Motion.ms(220)).setInterpolator(DecelerateInterpolator()).start()
        postDelayed(hideLater, stayMs)
    }

    /** Clear of the gesture bar, or above whatever covers the bottom (the widget bar, as it changes). */
    fun reposition() {
        val bottom = rootWindowInsets?.getInsets(WindowInsets.Type.systemBars())?.bottom ?: (24 * d).toInt()
        (layoutParams as? FrameLayout.LayoutParams)?.let {
            val cover = above()
            val want = if (cover > 0) cover + (14 * d).toInt() else bottom + (28 * d).toInt()
            if (it.bottomMargin != want) { it.bottomMargin = want; layoutParams = it }
        }
    }

    /** Waiting for a tap on Undo. */
    val showing get() = visibility == VISIBLE && onUndo != null

    fun dismiss() {
        removeCallbacks(hideLater)
        onUndo = null
        if (visibility != VISIBLE) return
        animate().cancel()
        animate().alpha(0f).translationY(14f * d).setDuration(Motion.ms(180)).withEndAction { visibility = GONE }.start()
    }

    companion object {
        const val HIDE_MS = 5000L
    }
}
