package tv.latentdiffusion.launcher

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface

/** Retro 70s palette, matching the round-5 mockups. */
object Retro {
    val BG = Color.parseColor("#0D0B09")
    val INK = Color.parseColor("#F3E7D3")
    val DIM = Color.parseColor("#9A8B76")
    val FAINT = Color.parseColor("#7D705F")
    val BAND = Color.parseColor("#1A1511")
    val GUIDE = Color.parseColor("#33291F")
    val CHIP = Color.parseColor("#241D17")
    val DASH = Color.parseColor("#5A4D3E")
    val SHEET = Color.parseColor("#1A1511")
    val RING = intArrayOf(
        Color.parseColor("#E2702F"), // burnt orange
        Color.parseColor("#E8B53A"), // mustard
        Color.parseColor("#3E9E94"), // teal
        Color.parseColor("#C9553F"), // brick
        Color.parseColor("#9AA04A"), // avocado
    )
    /** The original retro colors, before any photo or custom colors are applied. */
    val RETRO_RING = RING.copyOf()
    val QUICK = Color.parseColor("#F3E7D3")
    val STRIPE = intArrayOf(Color.parseColor("#8A4B2A"), RING[0], RING[1], RING[2])

    /** Colors to pick from for a ring, all warm-leaning so they sit well together on dark glass. */
    val SWATCHES = intArrayOf(
        Color.parseColor("#E2702F"), Color.parseColor("#E8B53A"), Color.parseColor("#3E9E94"),
        Color.parseColor("#C9553F"), Color.parseColor("#9AA04A"), Color.parseColor("#D9826A"),
        Color.parseColor("#C98BB0"), Color.parseColor("#7F86C9"), Color.parseColor("#5FA8D3"),
        Color.parseColor("#6DBE8B"), Color.parseColor("#E0C9A6"), Color.parseColor("#B07B4F"),
    )

    /** Swaps in new ring colors (and the stripe that follows them). */
    fun applyRingColors(colors: IntArray) {
        for (i in RING.indices) RING[i] = colors.getOrElse(i) { RETRO_RING[i] }
        val hsv = FloatArray(3)
        Color.colorToHSV(RING[0], hsv)
        hsv[2] *= 0.61f
        STRIPE[0] = Color.HSVToColor(hsv)
        STRIPE[1] = RING[0]; STRIPE[2] = RING[1]; STRIPE[3] = RING[2]
    }
    val DEFAULT_NAMES = arrayOf("Make", "People", "Everyday", "Watch", "Tools")

    fun withAlpha(color: Int, alpha: Float): Int {
        val a = (Color.alpha(color) * alpha.coerceIn(0f, 1f)).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }

    fun blend(from: Int, to: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * k).toInt()
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * k).toInt()
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * k).toInt()
        val a = (Color.alpha(from) + (Color.alpha(to) - Color.alpha(from)) * k).toInt()
        return Color.argb(a, r, g, b)
    }
}

/** Fraunces (soft, wonky 70s serif) for display text, Outfit for small text. Fetched at build time. */
object Fonts {
    lateinit var display: Typeface
        private set
    lateinit var displayBig: Typeface
        private set
    lateinit var body: Typeface
        private set
    lateinit var bodyMedium: Typeface
        private set
    private var ready = false
    private var currentAppFont = -1

    val clockNames = arrayOf("Soft serif", "Retro", "Grotesk", "Mono", "Thin")
    private val clocks = arrayOfNulls<Typeface>(5)
    fun clock(i: Int): Typeface = clocks[i.coerceIn(0, clocks.size - 1)] ?: displayBig

    /** [appFont] picks the face used for ring names, labels and sheets (same list as the clock fonts). */
    fun init(ctx: Context, appFont: Int = 0) {
        if (ready && appFont == currentAppFont) return
        currentAppFont = appFont
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val sans = Typeface.create("sans-serif", Typeface.NORMAL)
        display = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 500, 'opsz' 48") ?: serif
        displayBig = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 400, 'opsz' 144") ?: serif
        body = load(ctx, "fonts/Outfit.ttf", "'wght' 400") ?: sans
        bodyMedium = load(ctx, "fonts/Outfit.ttf", "'wght' 500")
            ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        clocks[0] = displayBig
        clocks[1] = load(ctx, "fonts/Righteous.ttf", "") ?: Typeface.create("sans-serif-black", Typeface.NORMAL)
        clocks[2] = load(ctx, "fonts/SpaceGrotesk.ttf", "'wght' 500") ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        clocks[3] = load(ctx, "fonts/SpaceMono.ttf", "") ?: Typeface.MONOSPACE
        clocks[4] = load(ctx, "fonts/Outfit.ttf", "'wght' 200") ?: Typeface.create("sans-serif-thin", Typeface.NORMAL)
        display = when (appFont) {
            1 -> clocks[1]!!
            2 -> load(ctx, "fonts/SpaceGrotesk.ttf", "'wght' 500") ?: display
            3 -> clocks[3]!!
            4 -> load(ctx, "fonts/Outfit.ttf", "'wght' 300") ?: display
            else -> display
        }
        ready = true
    }

    private fun load(ctx: Context, path: String, axes: String): Typeface? = try {
        ctx.assets.open(path).close()
        val b = Typeface.Builder(ctx.assets, path)
        if (axes.isNotEmpty()) b.setFontVariationSettings(axes)
        b.build()
    } catch (e: Exception) {
        null
    }
}
