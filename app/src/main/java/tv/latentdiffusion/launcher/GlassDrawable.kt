package tv.latentdiffusion.launcher

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.max
import kotlin.random.Random

/**
 * A frosted-glass background for a view: the blurred backdrop photo lined up with the screen,
 * a dark veil for readability, fine frost grain, and a light glint along the top edge.
 * [topRadius] rounds only the top corners (for bottom sheets).
 */
class GlassDrawable(
    private val view: View,
    private val photo: Bitmap,
    private val blur: Bitmap,
    private val topRadius: Float,
    private val density: Float,
) : Drawable() {

    private val glass = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { colorFilter = SHEET_FILTER }
    private val veil = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = noise(); alpha = 34 }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val m = Matrix()
    private val rect = RectF()
    private val loc = IntArray(2)
    private val fitTmp = FloatArray(3)
    private val shader = BitmapShader(blur, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    private var rimTop = Int.MIN_VALUE
    /** Round the bottom corners instead of the top (a panel along the top of the screen). */
    var flipped = false
        set(v) { field = v; invalidateSelf() }
    /** Round all four corners (a floating card rather than a sheet along an edge). */
    var allCorners = false
        set(v) { field = v; invalidateSelf() }

    override fun draw(c: Canvas) {
        val b = bounds
        // Same crop as the wallpaper (the whole display), shifted by where this view sits on it
        // (ignoring its slide animation), so the frosted photo lines up with what's behind.
        val (sw, shh) = HomeBackdrop.screenSize(view.context)
        val vw = max(1, sw).toFloat()
        val vh = max(1, shh).toFloat()
        HomeBackdrop.fit(photo.width, photo.height, vw, vh, fitTmp)
        val s = fitTmp[0]
        val sx = fitTmp[1]
        val sy = fitTmp[2]
        val f = blur.width.toFloat() / photo.width
        HomeBackdrop.screenOffset(view, loc)
        m.setTranslate(-sx * f, -sy * f)
        m.postScale(s / f, s / f)
        val ws = HomeBackdrop.wallpaperScale()
        m.postScale(ws, ws, vw / 2f, vh / 2f)
        m.postTranslate(-loc[0].toFloat(), -loc[1].toFloat())
        val sh = shader
        sh.setLocalMatrix(m)
        glass.shader = sh

        val r = topRadius
        path.reset()
        rect.set(b)
        path.addRoundRect(rect, if (allCorners) floatArrayOf(r, r, r, r, r, r, r, r) else if (flipped) floatArrayOf(0f, 0f, 0f, 0f, r, r, r, r) else floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f), Path.Direction.CW)
        c.drawPath(path, glass)
        veil.color = Retro.withAlpha(Retro.BG, VEIL)
        c.drawPath(path, veil)
        c.drawPath(path, grain)
        veil.color = Retro.withAlpha(Retro.INK, 0.05f)
        c.drawPath(path, veil)
        rim.strokeWidth = 1.3f * density
        if (rimTop != b.top) {
            rimTop = b.top
            rim.shader = LinearGradient(
                0f, b.top.toFloat(), 0f, b.top + 90f * density,
                intArrayOf(Retro.withAlpha(Color.WHITE, 0.45f), Color.TRANSPARENT), null, Shader.TileMode.CLAMP,
            )
        }
        c.drawPath(path, rim)
    }

    override fun setAlpha(alpha: Int) { glass.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        /** How much dark veil sits over the blurred photo; the same everywhere glass is used. */
        const val VEIL = 0.38f

        /** The frosted-glass color treatment shared by the app list, Settings, the hold menu and cards. */
        val SHEET_FILTER = ColorMatrixColorFilter(ColorMatrix().apply {
            setSaturation(0.55f)
            postConcat(ColorMatrix(floatArrayOf(
                0.62f, 0f, 0f, 0f, 18f,
                0f, 0.62f, 0f, 0f, 16f,
                0f, 0f, 0.62f, 0f, 13f,
                0f, 0f, 0f, 1f, 0f,
            )))
        })

        private var noiseShader: BitmapShader? = null
        fun noise(): BitmapShader {
            noiseShader?.let { return it }
            val n = 160
            val g = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
            g.setPixels(IntArray(n * n) { val v = Random.nextInt(256); Color.argb(255, v, v, v) }, 0, n, 0, 0, n, n)
            return BitmapShader(g, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).also { noiseShader = it }
        }
    }
}
