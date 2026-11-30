package tv.latentdiffusion.launcher

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.animation.DecelerateInterpolator
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/** Bottom sheet used to pick an app for a slot, swap/clear a slot, or search everything. */
@SuppressLint("ViewConstructor")
class PickerSheet(ctx: Context, private val repo: AppRepo) : FrameLayout(ctx) {

    enum class Mode { PICK, EDIT, SEARCH }

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val scrim = View(ctx)
    private val panel = LinearLayout(ctx)
    private val kicker = TextView(ctx)
    private val title = TextView(ctx)
    private val cancel = TextView(ctx)
    private val clear = TextView(ctx)
    private val search = EditText(ctx)
    private val grid = GridView(ctx)
    private val adapter = AppAdapter()

    private var mode = Mode.PICK
    private var onChoose: ((AppEntry) -> Unit)? = null
    private var onClear: (() -> Unit)? = null
    private var filtered: List<AppEntry> = emptyList()

    var isOpen = false
        private set

    init {
        visibility = GONE
        scrim.setBackgroundColor(Color.argb(160, 13, 11, 9))
        scrim.alpha = 0f
        scrim.setOnClickListener { hide() }
        addView(scrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        panel.orientation = LinearLayout.VERTICAL
        panel.isClickable = true
        val r = 28f * d
        panel.background = GradientDrawable().apply {
            setColor(Retro.SHEET)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
        panel.setPadding(dp(24), dp(12), dp(24), dp(16))

        val handle = View(ctx).apply {
            background = GradientDrawable().apply { setColor(Color.parseColor("#3A3026")); cornerRadius = 2f * d }
        }
        panel.addView(handle, LinearLayout.LayoutParams(dp(44), dp(4)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(16)
        })

        val header = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val titles = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        kicker.typeface = Fonts.bodyMedium
        kicker.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        kicker.letterSpacing = 0.16f
        title.typeface = Fonts.display
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
        title.setTextColor(Retro.INK)
        titles.addView(kicker)
        titles.addView(title)
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cancel.text = "Cancel"
        cancel.typeface = Fonts.body
        cancel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        cancel.setTextColor(Retro.DIM)
        cancel.setPadding(dp(8), dp(14), dp(4), dp(14))
        cancel.setOnClickListener { hide() }
        header.addView(cancel)
        panel.addView(header)

        search.hint = "search apps…"
        search.typeface = Fonts.body
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        search.setTextColor(Retro.INK)
        search.setHintTextColor(Retro.FAINT)
        search.isSingleLine = true
        search.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        search.imeOptions = EditorInfo.IME_ACTION_GO
        search.background = GradientDrawable().apply { setColor(Retro.BG); cornerRadius = 14f * d }
        search.setPadding(dp(16), dp(14), dp(16), dp(14))
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refilter(s?.toString() ?: "")
        })
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                filtered.firstOrNull()?.let { choose(it) }
                true
            } else {
                false
            }
        }
        panel.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(14)
        })

        clear.text = "Clear this slot"
        clear.typeface = Fonts.bodyMedium
        clear.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        clear.setTextColor(Retro.RING[0])
        clear.setPadding(0, dp(14), 0, dp(4))
        clear.setOnClickListener {
            val cb = onClear
            hide()
            cb?.invoke()
        }
        panel.addView(clear)

        grid.numColumns = 4
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.verticalSpacing = dp(14)
        grid.selector = ColorDrawable(Color.TRANSPARENT)
        grid.isVerticalScrollBarEnabled = false
        grid.clipToPadding = false
        grid.setPadding(0, dp(16), 0, dp(16))
        grid.adapter = adapter
        grid.setOnItemClickListener { _, _, position, _ -> filtered.getOrNull(position)?.let { choose(it) } }
        panel.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        addView(panel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT, Gravity.BOTTOM))

        setOnApplyWindowInsetsListener { _, insets ->
            val ime = insets.getInsets(WindowInsets.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsets.Type.systemBars()).bottom
            panel.setPadding(dp(24), dp(12), dp(24), max(ime, bars) + dp(8))
            insets
        }
    }

    fun show(
        mode: Mode,
        kickerText: String,
        color: Int,
        titleText: String,
        onChoose: (AppEntry) -> Unit,
        onClear: (() -> Unit)? = null,
    ) {
        this.mode = mode
        this.onChoose = onChoose
        this.onClear = onClear
        kicker.text = kickerText
        kicker.setTextColor(color)
        title.text = titleText
        clear.visibility = if (mode == Mode.EDIT) VISIBLE else GONE
        search.setText("")
        refilter("")
        grid.setSelection(0)

        val h = resources.displayMetrics.heightPixels
        (panel.layoutParams as LayoutParams).topMargin = (h * if (mode == Mode.SEARCH) 0.16f else 0.30f).toInt()
        panel.requestLayout()

        visibility = VISIBLE
        isOpen = true
        scrim.animate().alpha(1f).setDuration(200L).start()
        panel.translationY = h.toFloat()
        panel.animate().translationY(0f).setDuration(360L).setInterpolator(DecelerateInterpolator(2.4f)).start()

        if (mode == Mode.SEARCH) {
            search.requestFocus()
            search.postDelayed({
                context.getSystemService(InputMethodManager::class.java)?.showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
            }, 120L)
        }
    }

    fun hide() {
        if (!isOpen) return
        isOpen = false
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(search.windowToken, 0)
        search.clearFocus()
        scrim.animate().alpha(0f).setDuration(200L).start()
        panel.animate().translationY(max(panel.height, dp(600)).toFloat()).setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!isOpen) visibility = GONE }
            .start()
    }

    fun refresh() = refilter(search.text?.toString() ?: "")

    private fun choose(app: AppEntry) {
        val cb = onChoose
        hide()
        cb?.invoke(app)
    }

    private fun refilter(q: String) {
        val needle = q.trim().lowercase()
        filtered = if (needle.isEmpty()) repo.apps else {
            val starts = repo.apps.filter { it.label.lowercase().startsWith(needle) }
            val contains = repo.apps.filter { !it.label.lowercase().startsWith(needle) && it.label.lowercase().contains(needle) }
            starts + contains
        }
        adapter.notifyDataSetChanged()
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = filtered.size
        override fun getItem(position: Int): Any = filtered[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? AppCell) ?: AppCell(context)
            cell.bind(filtered[position])
            return cell
        }
    }

    private class AppCell(ctx: Context) : LinearLayout(ctx) {
        private val glyph = GlyphView(ctx)
        private val label = TextView(ctx)

        init {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val d = resources.displayMetrics.density
            addView(glyph, LayoutParams((56 * d).toInt(), (56 * d).toInt()))
            label.typeface = Fonts.body
            label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            label.setTextColor(Color.parseColor("#D8CBB6"))
            label.gravity = Gravity.CENTER_HORIZONTAL
            label.isSingleLine = true
            label.ellipsize = TextUtils.TruncateAt.END
            addView(label, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = (6 * d).toInt() })
        }

        fun bind(app: AppEntry) {
            glyph.app = app
            label.text = app.label
            contentDescription = app.label
        }
    }

    private class GlyphView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.CHIP }
        var app: AppEntry? = null
            set(v) { field = v; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val r = width / 2f
            val a = app ?: return
            if (Glyph.drawFull(canvas, a, r, height / 2f, r, 1f)) return
            canvas.drawCircle(r, height / 2f, r, paint)
            Glyph.draw(canvas, a, r, height / 2f, r * 0.9f, Retro.INK)
        }
    }
}
