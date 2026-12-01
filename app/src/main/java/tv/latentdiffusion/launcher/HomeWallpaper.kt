package tv.latentdiffusion.launcher

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.io.File
import kotlin.math.max

/**
 * The launcher's own home wallpaper: exactly the home background (photo, veil, grain).
 *
 * As a regular picture wallpaper, Android zooms it during gestures (a depth effect meant for
 * Pixel's own launcher), so it shrinks partway through a swipe home and eases back. A live
 * wallpaper is only *told* about zoom, and this one ignores it: the photo never moves.
 */
class HomeWallpaperService : WallpaperService() {

    override fun onCreateEngine(): Engine = HomeEngine()

    inner class HomeEngine : Engine() {
        private var drawnKey = ""

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setOffsetNotificationsEnabled(false)
            engines.add(this)
        }

        override fun onDestroy() {
            engines.remove(this)
            super.onDestroy()
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            draw(force = true)
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            draw(force = true)
        }

        override fun onVisibilityChanged(visible: Boolean) {
            if (visible) draw(force = false)
        }

        fun draw(force: Boolean) {
            val holder = surfaceHolder ?: return
            val frame = holder.surfaceFrame
            val w = frame.width()
            val h = frame.height()
            if (w <= 0 || h <= 0) return
            val store = Store(applicationContext)
            val mode = store.backdrop
            val file = File(filesDir, "backdrop.jpg")
            HomeBackdrop.look = HomeBackdrop.lookFrom(store)
            val key = "$mode|${if (file.exists()) file.lastModified() else 0}|${w}x$h|${HomeBackdrop.lookKey(store)}"
            if (!force && key == drawnKey) return
            val photo = if (mode == 2) photoFor(store, file, w, h) else null
            val c = try { holder.lockHardwareCanvas() } catch (e: Exception) { null } ?: holder.lockCanvas() ?: return
            try {
                HomeBackdrop.drawOn(c, photo, mode, w, h)
            } finally {
                holder.unlockCanvasAndPost(c)
            }
            drawnKey = key
        }
    }

    /** The launcher's decoded photo if it's running; otherwise the saved one (with its color and blur). */
    private fun photoFor(store: Store, file: File, w: Int, h: Int): Bitmap? {
        HomeBackdrop.photo?.let { return it }
        if (!file.exists()) return null
        if (store.bdTone != 0 || store.bdBlur != 0) {
            val graded = File(filesDir, HomeBackdrop.LOOK_FILE)
            if (graded.exists() && store.lookSig == HomeBackdrop.processSig(store, file)) {
                try { BitmapFactory.decodeFile(graded.absolutePath)?.let { return it } } catch (e: Exception) { }
            }
            val raw = try { BitmapFactory.decodeFile(file.absolutePath) } catch (e: Exception) { null } ?: return null
            return HomeBackdrop.process(raw, store.bdTone, store.bdBlur)
        }
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            var sample = 1
            while (opts.outWidth / (sample * 2) >= w && opts.outHeight / (sample * 2) >= h) sample *= 2
            BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = max(1, sample) })
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        private val engines = HashSet<HomeEngine>()
        private val main = Handler(Looper.getMainLooper())

        /** The backdrop changed: draw it again. */
        fun redrawAll() = main.post { for (e in engines.toList()) e.draw(force = true) }
    }
}
