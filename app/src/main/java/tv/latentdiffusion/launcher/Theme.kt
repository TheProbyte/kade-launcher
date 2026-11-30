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
    )
    val STRIPE = intArrayOf(Color.parseColor("#8A4B2A"), RING[0], RING[1], RING[2])
    val DEFAULT_NAMES = arrayOf("Make", "People", "Everyday")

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

    fun init(ctx: Context) {
        if (ready) return
        val serif = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
        val sans = Typeface.create("sans-serif", Typeface.NORMAL)
        display = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 500, 'opsz' 48") ?: serif
        displayBig = load(ctx, "fonts/Fraunces.ttf", "'SOFT' 100, 'WONK' 1, 'wght' 400, 'opsz' 144") ?: serif
        body = load(ctx, "fonts/Outfit.ttf", "'wght' 400") ?: sans
        bodyMedium = load(ctx, "fonts/Outfit.ttf", "'wght' 500")
            ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
        ready = true
    }

    private fun load(ctx: Context, path: String, axes: String): Typeface? = try {
        ctx.assets.open(path).close()
        Typeface.Builder(ctx.assets, path).setFontVariationSettings(axes).build()
    } catch (e: Exception) {
        null
    }
}
