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
class SetupView(ctx: Context, private val store: Store, private val actions: Actions) : ScrollView(ctx) {

    interface Actions {
        fun onDone()
        fun settingsChanged()
        fun checkUpdates(report: (String) -> Unit)
        fun matchWallpaper(report: (String) -> Unit)
        fun moveDot()
        fun openHidden()
        fun pickPhoto()
        fun fillRings(report: (String) -> Unit)
        fun requestWeather(report: (String) -> Unit)
        fun pickWeatherApp()
        fun requestMusic(report: (String) -> Unit)
        fun requestLock(report: (String) -> Unit)
        fun appFontChanged()
        fun appLabel(key: String?): String?
        fun setupGlucose(report: (String) -> Unit)
        fun glucoseOn(): Boolean
        fun glucoseState(): String
        fun lockReady(): Boolean
        fun musicReady(): Boolean
        fun weatherReady(): Boolean
        fun ringColorsChanged()
        fun liveWallpaperOn(): Boolean
        fun webAppCount(): Int
        fun manageWebApps()
        fun setupLiveWallpaper(report: (String) -> Unit)
        /** The color a ring gets when you haven't picked one (retro, or from the photo). */
        fun autoRingColor(ring: Int): Int
        fun photoColorsReady(): Boolean
        fun exportBackup(report: (String) -> Unit)
        fun importBackup(report: (String) -> Unit)
        /** A wallpaper look setting changed; [regrade] when the photo itself needs reworking (color, blur). */
        fun lookChanged(regrade: Boolean)
        fun clockBehindChanged()
        fun photoIsTall(): Boolean?
    }

    /** The backdrop photo and its blur, when there is one: Settings sits on the same frosted glass. */
    var glassSource: (() -> Pair<android.graphics.Bitmap, android.graphics.Bitmap>?)? = null
    private val cards = ArrayList<LinearLayout>()
    private val nameDots = ArrayList<GradientDrawable>()
    private val stripeViews = ArrayList<View>()
    private val swatchRows = ArrayList<View>()
    private val lookRows = ArrayList<View>()
    private val dividers = ArrayList<View>()
    private val underlines = ArrayList<View>()

    private val d = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val content = LinearLayout(ctx)
    private val title = TextView(ctx)
    private val body = TextView(ctx)
    private val fieldRows = ArrayList<View>()
    private val fields = Array(Store.MAX_RINGS) { EditText(ctx) }
    private val start = TextView(ctx)
    private val extras = LinearLayout(ctx)
    private val status = TextView(ctx)
    private val refreshers = ArrayList<() -> Unit>()

    init {
        setBackgroundColor(Retro.BG)
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        visibility = GONE

        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(32), dp(96), dp(32), dp(40))

        val stripe = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        Retro.STRIPE.forEach { c ->
            val v = View(ctx).apply { setBackgroundColor(c) }
            stripeViews.add(v)
            stripe.addView(v, LinearLayout.LayoutParams(dp(34), dp(8)))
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

        for (i in 0 until Store.MAX_RINGS) {
            val group = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val dotBg = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Retro.RING[i]) }
            nameDots.add(dotBg)
            val dot = View(ctx).apply { background = dotBg }
            row.addView(dot, LinearLayout.LayoutParams(dp(14), dp(14)).apply { marginEnd = dp(14) })
            val f = fields[i]
            f.typeface = Fonts.display
            f.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            f.setTextColor(Retro.INK)
            f.setHintTextColor(Retro.FAINT)
            f.hint = Retro.DEFAULT_NAMES[i]
            f.isSingleLine = true
            f.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            f.imeOptions = EditorInfo.IME_ACTION_NEXT
            f.background = null
            f.setPadding(0, dp(8), 0, dp(8))
            row.addView(f, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            group.addView(row)
            group.addView(View(ctx).apply { setBackgroundColor(Retro.GUIDE); underlines.add(this) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply { marginStart = dp(28) })
            fieldRows.add(group)
            content.addView(group, lp().apply { topMargin = dp(if (i == 0) 28 else 10) })
        }

        buildExtras()
        content.addView(extras, lp().apply { topMargin = dp(32) })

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

    private var card: LinearLayout? = null

    /** Starts a new rounded card of settings under a small heading. */
    private fun section(text: String) {
        extras.addView(TextView(context).apply {
            this.text = text
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            letterSpacing = 0.16f
            setTextColor(Retro.DIM)
            setPadding(dp(6), dp(26), 0, dp(10))
        })
        val c = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Retro.SHEET); cornerRadius = 22f * d }
            setPadding(dp(18), dp(4), dp(18), dp(4))
        }
        extras.addView(c, lp())
        cards.add(c)
        card = c
    }

    private fun addRow(v: View) {
        val c = card ?: extras
        if (c.childCount > 0 && c !== extras) {
            c.addView(View(context).apply { setBackgroundColor(Retro.withAlpha(Retro.GUIDE, 0.7f)); dividers.add(this) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))
        }
        c.addView(v, lp())
    }

    /** A row like "Rings ........ 4" that changes when tapped. */
    private fun choice(label: String, value: () -> String, styleValue: ((TextView) -> Unit)? = null, onTap: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(0, dp(12), 0, dp(12))
            isClickable = true
        }
        val l = TextView(context).apply {
            text = label
            typeface = Fonts.body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Retro.INK)
            setPadding(0, 0, dp(12), 0)
        }
        val v = TextView(context).apply {
            typeface = Fonts.bodyMedium
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Retro.RING[1])
        }
        row.addView(l, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(v)
        refreshers.add {
            v.text = value()
            styleValue?.invoke(v)
            Unit
        }
        row.setOnClickListener {
            onTap()
            refreshAll()
            actions.settingsChanged()
        }
        addRow(row)
        return row
    }

    private fun link(text: () -> String, onTap: () -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(0, dp(12), 0, dp(12))
            isClickable = true
            setOnClickListener { onTap() }
        }
        val t = TextView(context).apply {
            typeface = Fonts.body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTextColor(Retro.INK)
        }
        row.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(TextView(context).apply {
            this.text = "›"
            typeface = Fonts.body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTextColor(Retro.FAINT)
        })
        refreshers.add { t.text = text() }
        addRow(row)
        return row
    }

    private lateinit var photoRow: View
    private lateinit var grainRow: View

    private fun buildExtras() {
        extras.orientation = LinearLayout.VERTICAL

        section("RINGS")
        choice("Rings", { "${store.ringCount}" }) { store.ringCount = if (store.ringCount >= Store.MAX_RINGS) 3 else store.ringCount + 1 }
        choice("Slots per ring", { "${store.slotCount}" }) { store.slotCount = if (store.slotCount >= Store.MAX_SLOTS) 5 else store.slotCount + 1 }
        choice("Quick apps by the dot", { if (store.quickCount == 0) "Off" else "${store.quickCount}" }) {
            store.quickCount = when (store.quickCount) { 5 -> 3; 3 -> 0; else -> 5 }
        }
        choice("Quick app sets (swipe to switch)", { "${store.quickSets}" }) { store.quickSets = if (store.quickSets == 2) 1 else 2 }
        choice("Ring size", { arrayOf("Small", "Medium", "Large")[store.ringSize.coerceIn(0, 2)] }) { store.ringSize = (store.ringSize + 1) % 3 }
        choice("Ring style", { arrayOf("Glass", "Solid", "Outline", "Soft glass", "Glass pane", "Discs only")[store.ringStyle.coerceIn(0, 5)] }) {
            store.ringStyle = (store.ringStyle + 1) % 6
        }
        choice("Ring colors", { if (store.ringPalette == 1) (if (actions.photoColorsReady()) "From photo" else "From photo (pick a photo)") else "Retro" }) {
            store.ringPalette = 1 - store.ringPalette.coerceIn(0, 1)
            actions.ringColorsChanged()
        }
        for (i in 0 until Store.MAX_RINGS) addSwatchRow(i)
        choice("Lock layout (no accidental swaps)", { if (store.lockLayout) "On" else "Off" }) { store.lockLayout = !store.lockLayout }
        link({ "Fill empty slots with my most-used apps" }) { actions.fillRings { status.text = it; refreshAll() } }
        link({ "Move the dot" }) { saveNames(); hide(); actions.moveDot() }
        link({ "Reset the dot's position" }) { store.resetAnchor(); actions.settingsChanged(); status.text = "Dot moved back to the right edge." }

        section("LOOK")
        choice("Icon shape", { if (store.iconFit == 0) "Inside discs" else "Fill circle" }) { store.iconFit = 1 - store.iconFit.coerceIn(0, 1) }
        choice("Icons", { Glyph.styleNames[store.iconStyle.coerceIn(0, 3)] }) { store.iconStyle = (store.iconStyle + 1) % 4 }
        choice("Icon color", { if (store.iconTint) "Ring color" else "Cream" }) { store.iconTint = !store.iconTint }
        choice("App font", { Fonts.clockNames[store.appFont.coerceIn(0, Fonts.clockNames.size - 1)] },
            styleValue = { it.typeface = Fonts.clock(store.appFont); it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f) }) {
            store.appFont = (store.appFont + 1) % Fonts.clockNames.size
            actions.appFontChanged()
        }
        choice("Clock font", { Fonts.clockNames[store.clockFont.coerceIn(0, Fonts.clockNames.size - 1)] },
            styleValue = { it.typeface = Fonts.clock(store.clockFont); it.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f) }) {
            store.clockFont = (store.clockFont + 1) % Fonts.clockNames.size
        }
        choice("Status bar on home", { if (store.hideStatusBar) "Hidden" else "Shown" }) { store.hideStatusBar = !store.hideStatusBar }
        choice("Night mode (warmer, dimmer)", { arrayOf("Off", "After sunset", "Always")[store.nightMode.coerceIn(0, 2)] }) {
            store.nightMode = (store.nightMode + 1) % 3
        }

        section("WALLPAPER")
        choice("Backdrop", { arrayOf("None", "Film grain", "Photo")[store.backdrop.coerceIn(0, 2)] }) {
            when (store.backdrop) {
                0 -> store.backdrop = 1
                1 -> actions.pickPhoto() // becomes "Photo" once you pick one
                else -> store.backdrop = 0
            }
        }
        photoRow = link({ "Change backdrop photo" }) { actions.pickPhoto() }
        lookRows.add(choice("Dim", { if (store.bdDim <= 0) "Off" else "${store.bdDim}%" }) {
            store.bdDim = DIMS.firstOrNull { it > store.bdDim } ?: 0
            actions.lookChanged(false)
        })
        lookRows.add(choice("Blur", { arrayOf("Off", "Soft", "Dreamy")[store.bdBlur.coerceIn(0, 2)] }) {
            store.bdBlur = (store.bdBlur + 1) % 3
            actions.lookChanged(true)
        })
        lookRows.add(choice("Color", { TONES[store.bdTone.coerceIn(0, TONES.size - 1)] }) {
            store.bdTone = (store.bdTone + 1) % TONES.size
            actions.lookChanged(true)
        })
        lookRows.add(choice("Vignette (darker corners)", { if (store.bdVignette) "On" else "Off" }) {
            store.bdVignette = !store.bdVignette
            actions.lookChanged(false)
        })
        lookRows.add(choice("Photo position", {
            val i = store.bdFocus.coerceIn(0, 2)
            if (actions.photoIsTall() == false) arrayOf("Middle", "Left", "Right")[i] else arrayOf("Middle", "Top", "Bottom")[i]
        }) {
            store.bdFocus = (store.bdFocus + 1) % 3
            actions.lookChanged(false)
        })
        lookRows.add(choice("Clock behind the subject", { if (store.clockBehind) "On" else "Off" }) {
            store.clockBehind = !store.clockBehind
            actions.clockBehindChanged()
        })
        lookRows.add(choice("Weather on the glass", { if (store.weatherGlass) "On" else "Off" }) {
            store.weatherGlass = !store.weatherGlass
        })
        lookRows.add(choice("Shade behind text", { arrayOf("Auto", "Soft", "Strong", "Off")[store.textShade.coerceIn(0, 3)] }) {
            store.textShade = (store.textShade + 1) % 4
        })
        lookRows.add(choice("Blur while holding the dot", { arrayOf("Off", "Soft", "Strong")[store.holdBlur.coerceIn(0, 2)] }) {
            store.holdBlur = (store.holdBlur + 1) % 3
        })
        grainRow = choice("Grain", { arrayOf("Off", "Light", "Medium", "Heavy")[store.bdGrain.coerceIn(0, 3)] }) {
            store.bdGrain = (store.bdGrain + 1) % 4
            actions.lookChanged(false)
        }
        link({ if (actions.liveWallpaperOn()) "Smooth home wallpaper: on" else "Turn on smooth home wallpaper (no zoom going home)" }) {
            actions.setupLiveWallpaper { status.text = it }
        }

        section("HOME SCREEN INFO")
        choice("Weather", { if (!store.showWeather) "Off" else if (actions.weatherReady()) "On" else "Needs location" }) {
            if (store.showWeather && actions.weatherReady()) store.showWeather = false
            else { store.showWeather = true; actions.requestWeather { status.text = it } }
        }
        link({ "Tapping weather opens: " + (actions.appLabel(store.weatherApp) ?: "ask me") }) { saveNames(); actions.pickWeatherApp() }
        choice("Battery", { if (store.showBattery) "On" else "Off" }) { store.showBattery = !store.showBattery }
        choice("Daily verse", { arrayOf("Off", "World English Bible", "King James", "NIV")[store.verseMode.coerceIn(0, 3)] }) {
            // NIV → WEB → KJV → off → NIV
            store.verseMode = when (store.verseMode) { 3 -> 1; 1 -> 2; 2 -> 0; else -> 3 }
        }
        choice("Glucose (Dexcom)", { actions.glucoseState() }) { actions.setupGlucose { status.text = it; refreshAll() } }
        lowRow = choice("Glucose low line", { "${store.glucoseLow} mg/dL" }) {
            store.glucoseLow = LOWS[(LOWS.indexOf(store.glucoseLow) + 1).mod(LOWS.size)]
        }
        highRow = choice("Glucose high line", { "${store.glucoseHigh} mg/dL" }) {
            store.glucoseHigh = HIGHS[(HIGHS.indexOf(store.glucoseHigh) + 1).mod(HIGHS.size)]
        }
        choice("Now playing", { if (!store.showMusic) "Off" else if (actions.musicReady()) "On" else "Needs access" }) {
            if (store.showMusic && actions.musicReady()) store.showMusic = false
            else { store.showMusic = true; actions.requestMusic { status.text = it } }
        }

        section("GESTURES")
        choice("Swipe down for notifications", { if (store.swipeDownShade) "On" else "Off" }) { store.swipeDownShade = !store.swipeDownShade }
        choice("Double-tap to lock", { if (!store.doubleTapLock) "Off" else if (actions.lockReady()) "On" else "Needs access" }) {
            if (store.doubleTapLock && actions.lockReady()) store.doubleTapLock = false
            else { store.doubleTapLock = true; actions.requestLock { status.text = it } }
        }
        choice("Double-tap the dot: last app", { if (store.doubleTapDot) "On" else "Off" }) { store.doubleTapDot = !store.doubleTapDot }

        section("FEEL")
        choice("Vibration", { arrayOf("Off", "Light", "Strong")[store.haptics.coerceIn(0, 2)] }) { store.haptics = (store.haptics + 1) % 3 }
        // "Instant" (4) is gone: Android always animates an app opening now, so it was the same as Fade.
        choice("Opening apps", { OPEN_NAMES[if (store.openAnim == 4) 2 else store.openAnim.coerceIn(0, OPEN_NAMES.size - 1)] }) {
            store.openAnim = when (store.openAnim) { 0 -> 1; 1 -> 2; 2, 4 -> 3; 3 -> 5; else -> 0 }
        }
        choice("Animation", { arrayOf("Calm", "Normal", "Snappy")[store.animSpeed.coerceIn(0, 2)] }) { store.animSpeed = (store.animSpeed + 1) % 3 }

        section("APPS & UPDATES")
        link({ "Hidden apps (${store.hidden.size})" }) { saveNames(); hide(); actions.openHidden() }
        link({ "Web apps (${actions.webAppCount()}) · tap one to delete" }) { saveNames(); hide(); actions.manageWebApps() }
        link({ "Check for updates" }) { actions.checkUpdates { status.text = it } }
        link({ "Match home wallpaper to the launcher" }) { actions.matchWallpaper { status.text = it } }

        section("BACKUP")
        link({ "Save my layout to a file" }) { saveNames(); actions.exportBackup { status.text = it } }
        link({ "Restore from a file" }) { actions.importBackup { status.text = it } }

        card = null
        status.typeface = Fonts.body
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        status.setTextColor(Retro.DIM)
        status.setPadding(0, dp(8), 0, 0)
        extras.addView(status)
    }

    fun refreshAll() {
        refreshers.forEach { it() }
        for (i in 0 until Store.MAX_RINGS) {
            fieldRows[i].visibility = if (i < store.ringCount) VISIBLE else GONE
            swatchRows.getOrNull(i)?.visibility = if (i < store.ringCount) VISIBLE else GONE
            nameDots[i].setColor(Retro.RING[i])
        }
        for (k in stripeViews.indices) stripeViews[k].setBackgroundColor(Retro.STRIPE[k])
        photoRow.visibility = if (store.backdrop == 2) VISIBLE else GONE
        for (v in lookRows) v.visibility = if (store.backdrop == 2) VISIBLE else GONE
        grainRow.visibility = if (store.backdrop != 0) VISIBLE else GONE
        val g = actions.glucoseOn()
        lowRow.visibility = if (g) VISIBLE else GONE
        highRow.visibility = if (g) VISIBLE else GONE
        start.background = GradientDrawable().apply { setColor(Retro.RING[0]); cornerRadius = 30f * d }
    }

    private lateinit var lowRow: View
    private lateinit var highRow: View

    /** One ring: its name in its color, and swatches to pick a color (the first one follows the theme). */
    private fun addSwatchRow(i: Int) {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(10))
        }
        val label = TextView(context).apply {
            typeface = Fonts.body
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        }
        box.addView(label)
        val sw = SwatchRow(context, Retro.SWATCHES, { store.haptics != 0 }) { color ->
            store.setRingColor(i, color)
            actions.ringColorsChanged()
            refreshAll()
        }
        box.addView(sw, lp().apply { topMargin = dp(4) })
        refreshers.add {
            label.text = "${store.name(i)} ring color"
            label.setTextColor(Retro.RING[i])
            sw.selected = store.ringColor(i)
            sw.autoColor = actions.autoRingColor(i)
            Unit
        }
        swatchRows.add(box)
        addRow(box)
    }

    /** The backdrop photo or its look changed: redo the frosted glass behind Settings. */
    fun backdropChanged() {
        applyLook()
        invalidate()
    }

    /** Settings sits on the same frosted glass as the app list when there's a backdrop photo. */
    private fun applyLook() {
        val src = glassSource?.invoke()
        if (src != null) {
            background = GlassDrawable(this, src.first, src.second, 0f, d)
            for (c in cards) c.background = GradientDrawable().apply {
                setColor(Retro.withAlpha(Retro.INK, 0.06f))
                setStroke(dp(1), Retro.withAlpha(Retro.INK, 0.1f))
                cornerRadius = 22f * d
            }
            // On glass, lines are a faint cream hairline instead of the brown used on the dark sheet.
            for (v in dividers) v.setBackgroundColor(Retro.withAlpha(Retro.INK, 0.09f))
            for (v in underlines) v.setBackgroundColor(Retro.withAlpha(Retro.INK, 0.16f))
        } else {
            setBackgroundColor(Retro.BG)
            for (c in cards) c.background = GradientDrawable().apply { setColor(Retro.SHEET); cornerRadius = 22f * d }
            for (v in dividers) v.setBackgroundColor(Retro.withAlpha(Retro.GUIDE, 0.7f))
            for (v in underlines) v.setBackgroundColor(Retro.GUIDE)
        }
    }

    val isShowing get() = visibility == VISIBLE

    fun show(first: Boolean) {
        title.text = if (first) "Name your\nthree rings." else "Settings"
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (first) 44f else 40f)
        body.text = if (first) {
            "Apps start empty. The first time you drag to a slot, you pick what lives there. " +
                "Hold on a filled slot to swap it. Hold anywhere on the home screen for settings."
        } else {
            "RING NAMES"
        }
        start.text = if (first) "Start  →" else "Done"
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (first) 15f else 12f)
        body.letterSpacing = if (first) 0f else 0.16f
        for (i in 0 until Store.MAX_RINGS) fields[i].setText(store.rawName(i))
        extras.visibility = if (first) GONE else VISIBLE
        status.text = "Version ${Updater.versionName(context)}"
        applyLook()
        refreshAll()
        scrollTo(0, 0)
        visibility = VISIBLE
        alpha = 0f
        translationY = 24f * d
        animate().alpha(1f).translationY(0f).setDuration(320L).setInterpolator(DecelerateInterpolator(2f)).start()
    }

    fun hide() {
        // Leaving Settings any way (Done, back, home) keeps the ring names you typed.
        if (store.setupDone) saveNames()
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
        animate().alpha(0f).translationY(-16f * d).setDuration(240L).withEndAction { visibility = GONE }.start()
    }

    fun setStatus(text: String) {
        status.text = text
        refreshAll()
    }

    private fun saveNames() {
        for (i in 0 until Store.MAX_RINGS) store.setName(i, fields[i].text?.toString() ?: "")
    }

    companion object {
        private val LOWS = intArrayOf(60, 65, 70, 75, 80, 85, 90)
        private val HIGHS = intArrayOf(140, 160, 180, 200, 220, 250)
        private val OPEN_NAMES = arrayOf("Color + name", "Color", "Fade", "Zoom from icon", "Instant", "Glass zoom")
        private val DIMS = intArrayOf(0, 25, 40, 55, 70)
        private val TONES = arrayOf("Natural", "Warm", "Cool", "Black & white", "Faded film", "Vivid")
    }

    private fun finish() {
        saveNames()
        store.setupDone = true
        hide()
        actions.onDone()
    }
}
