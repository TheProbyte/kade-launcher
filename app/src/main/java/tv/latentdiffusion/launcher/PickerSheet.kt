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
class PickerSheet(ctx: Context, private val repo: AppRepo, private val store: Store) : FrameLayout(ctx) {

    enum class Mode { PICK, EDIT, SEARCH, HIDDEN }

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val scrim = View(ctx)
    private val panel = LinearLayout(ctx)
    private val kicker = TextView(ctx)
    private val title = TextView(ctx)
    private val cancel = TextView(ctx)
    private val action = TextView(ctx)
    private val selected = LinkedHashSet<String>()
    private var selecting = false
    private var baseKicker = ""
    private var baseColor = Retro.INK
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
        action.typeface = Fonts.bodyMedium
        action.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        action.setTextColor(Retro.BG)
        action.background = GradientDrawable().apply { setColor(Retro.RING[0]); cornerRadius = 22f * d }
        action.setPadding(dp(18), dp(12), dp(18), dp(12))
        action.visibility = GONE
        action.setOnClickListener { applySelection() }
        header.addView(action)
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
        grid.setOnItemClickListener { _, _, position, _ ->
            val app = filtered.getOrNull(position) ?: return@setOnItemClickListener
            if (selecting || mode == Mode.HIDDEN) toggle(app) else choose(app)
        }
        grid.setOnItemLongClickListener { _, _, position, _ ->
            val app = filtered.getOrNull(position)
            if (app != null && (mode == Mode.SEARCH || mode == Mode.HIDDEN)) {
                selecting = true
                toggle(app)
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                true
            } else {
                false
            }
        }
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
        baseKicker = kickerText
        baseColor = color
        selected.clear()
        selecting = false
        title.text = titleText
        clear.visibility = if (mode == Mode.EDIT) VISIBLE else GONE
        search.setText("")
        refilter("")
        updateHeader()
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

    private fun toggle(app: AppEntry) {
        if (!selected.add(app.key)) selected.remove(app.key)
        if (selected.isEmpty() && mode != Mode.HIDDEN) selecting = false
        adapter.notifyDataSetChanged()
        updateHeader()
    }

    private fun updateHeader() {
        val n = selected.size
        if (n > 0) {
            kicker.text = "$n SELECTED · TAP MORE"
            kicker.setTextColor(Retro.RING[1])
            action.text = if (mode == Mode.HIDDEN) "Unhide $n" else "Hide $n"
            action.visibility = VISIBLE
        } else {
            kicker.text = when {
                mode == Mode.HIDDEN && filtered.isEmpty() -> "NOTHING HIDDEN YET"
                mode == Mode.HIDDEN -> "TAP APPS TO SELECT · THEN UNHIDE"
                mode == Mode.SEARCH -> "$baseKicker · HOLD AN APP TO HIDE IT"
                else -> baseKicker
            }
            kicker.setTextColor(baseColor)
            action.visibility = GONE
        }
    }

    private fun applySelection() {
        val now = store.hidden.toMutableSet()
        if (mode == Mode.HIDDEN) now.removeAll(selected) else now.addAll(selected)
        store.hidden = now
        selected.clear()
        selecting = false
        refresh()
        updateHeader()
    }

    private fun choose(app: AppEntry) {
        val cb = onChoose
        hide()
        cb?.invoke(app)
    }

    private fun refilter(q: String) {
        val needle = q.trim().lowercase()
        val hidden = store.hidden
        val base = if (mode == Mode.HIDDEN) repo.apps.filter { it.key in hidden } else repo.apps.filter { it.key !in hidden }
        filtered = if (needle.isEmpty()) base else {
            val starts = base.filter { it.label.lowercase().startsWith(needle) }
            val contains = base.filter { !it.label.lowercase().startsWith(needle) && it.label.lowercase().contains(needle) }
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
            val app = filtered[position]
            cell.bind(app, app.key in selected)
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

        fun bind(app: AppEntry, isSelected: Boolean) {
            glyph.app = app
            glyph.picked = isSelected
            label.text = app.label
            label.setTextColor(if (isSelected) Retro.RING[1] else Color.parseColor("#D8CBB6"))
            contentDescription = app.label
        }
    }

    private class GlyphView(ctx: Context) : View(ctx) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Retro.CHIP }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Retro.RING[1]
            strokeWidth = 3f * resources.displayMetrics.density
        }
        var app: AppEntry? = null
            set(v) { field = v; invalidate() }
        var picked = false
            set(v) { field = v; invalidate() }

        override fun onDraw(canvas: Canvas) {
            val a = app ?: return
            val inset = if (picked) 6f * resources.displayMetrics.density else 0f
            val r = width / 2f - inset
            if (!Glyph.drawFull(canvas, a, width / 2f, height / 2f, r, if (picked) 0.6f else 1f)) {
                canvas.drawCircle(width / 2f, height / 2f, r, paint)
                Glyph.draw(canvas, a, width / 2f, height / 2f, r * 0.9f, Retro.INK)
            }
            if (picked) canvas.drawCircle(width / 2f, height / 2f, width / 2f - ring.strokeWidth / 2f, ring)
        }
    }
}
