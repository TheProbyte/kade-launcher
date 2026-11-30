package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** First-launch screen, and later the Settings screen (hold anywhere on the home screen). */
@SuppressLint("ViewConstructor")
class SetupView(
    ctx: Context,
    private val store: Store,
    private val onDone: () -> Unit,
    private val onCheckUpdates: ((String) -> Unit) -> Unit,
    private val onMatchWallpaper: ((String) -> Unit) -> Unit,
    private val onMoveDot: () -> Unit,
    private val onIconsChanged: () -> Unit,
) : ScrollView(ctx) {

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val content = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val body = TextView(ctx)
    private val fields = Array(Store.RINGS) { EditText(ctx) }
    private val start = TextView(ctx)
    private val extras = LinearLayout(ctx)
    private val status = TextView(ctx)
    private lateinit var iconsLink: TextView

    init {
        setBackgroundColor(Retro.BG)
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        visibility = GONE

        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(32), dp(96), dp(32), dp(40))

        val stripe = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        Retro.STRIPE.forEach { c ->
            stripe.addView(View(ctx).apply { setBackgroundColor(c) }, LinearLayout.LayoutParams(dp(34), dp(8)))
        }
        content.addView(stripe)

        title.typeface = Fonts.display
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 44f)
        title.setTextColor(Retro.INK)
        title.setLineSpacing(0f, 0.95f)
        content.addView(title, lp().apply { topMargin = dp(24) })

        body.typeface = Fonts.body
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        body.setTextColor(Retro.DIM)
        body.setLineSpacing(0f, 1.25f)
        content.addView(body, lp().apply { topMargin = dp(16) })

        for (i in 0 until Store.RINGS) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val dot = View(ctx).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Retro.RING[i]) }
            }
            row.addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(14) })
            val f = fields[i]
            f.typeface = Fonts.display
            f.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            f.setTextColor(Retro.INK)
            f.setHintTextColor(Retro.FAINT)
            f.hint = Retro.DEFAULT_NAMES[i]
            f.isSingleLine = true
            f.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            f.imeOptions = if (i < Store.RINGS - 1) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
            f.background = null
            f.setPadding(0, dp(8), 0, dp(8))
            row.addView(f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            content.addView(row, lp().apply { topMargin = dp(if (i == 0) 28 else 10) })
            val line = View(ctx).apply { setBackgroundColor(Retro.GUIDE) }
            content.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply { marginStart = dp(28) })
        }

        extras.orientation = LinearLayout.VERTICAL
        fun link(text: String, onClick: () -> Unit) = TextView(ctx).apply {
            this.text = text
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Retro.INK)
            setPadding(0, dp(12), 0, dp(12))
            setOnClickListener { onClick() }
        }
        val section = TextView(ctx).apply {
            text = "SETTINGS"
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            letterSpacing = 0.16f
            setTextColor(Retro.DIM)
            setPadding(0, 0, 0, dp(4))
        }
        extras.addView(section)
        extras.addView(link("Move the dot") { saveNames(); hide(); onMoveDot() })
        iconsLink = link("") {
            store.fullColorIcons = !store.fullColorIcons
            refreshIconsLink()
            onIconsChanged()
        }
        extras.addView(iconsLink)
        extras.addView(link("Check for updates") { onCheckUpdates { status.text = it } })
        extras.addView(link("Match home wallpaper to the launcher") { onMatchWallpaper { status.text = it } })
        status.typeface = Fonts.body
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        status.setTextColor(Retro.DIM)
        extras.addView(status)
        content.addView(extras, lp().apply { topMargin = dp(28) })

        content.addView(View(ctx), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(32) })

        start.typeface = Fonts.bodyMedium
        start.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        start.setTextColor(Retro.BG)
        start.background = GradientDrawable().apply { setColor(Retro.RING[0]); cornerRadius = 30f * d }
        start.setPadding(dp(28), dp(16), dp(28), dp(16))
        start.setOnClickListener { finish() }
        content.addView(start, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))


        addView(content, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        setOnApplyWindowInsetsListener { _, insets ->
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsets.Type.systemBars()).bottom
            content.setPadding(dp(32), dp(96), dp(32), maxOf(ime, bars) + dp(32))
            insets
        }
    }

    private fun lp() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    val isShowing get() = visibility == VISIBLE

    fun show(first: Boolean) {
        title.text = if (first) "Name your\nthree rings." else "Your rings."
        body.text = if (first) {
            "Apps start empty. The first time you drag to a slot, you pick what lives there. " +
                "Hold on a filled slot to swap it. Hold anywhere on the home screen for settings."
        } else {
            "Rename your rings, or change how the launcher works below."
        }
        refreshIconsLink()
        start.text = if (first) "Start  →" else "Done"
        for (i in 0 until Store.RINGS) fields[i].setText(store.rawName(i))
        extras.visibility = if (first) GONE else VISIBLE
        status.text = "Version ${Updater.versionName(context)}"
        visibility = VISIBLE
        alpha = 0f
        translationY = 24f * d
        animate().alpha(1f).translationY(0f).setDuration(320L).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun hide() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        animate().alpha(0f).translationY(-16f * d).setDuration(240L).withEndAction { visibility = GONE }.start()
    }

    private fun refreshIconsLink() {
        iconsLink.text = if (store.fullColorIcons) "Icons: full color  ·  tap for themed" else "Icons: themed  ·  tap for full color"
    }

    private fun saveNames() {
        for (i in 0 until Store.RINGS) store.setName(i, fields[i].text?.toString() ?: "")
    }

    private fun finish() {
        saveNames()
        store.setupDone = true
        hide()
        onDone()
    }
}
