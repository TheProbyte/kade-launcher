package tv.latentdiffusion.launcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Finds the main subject of the backdrop photo (a person, an animal, a thing) so the clock can sit
 * behind it. Done once per photo, on the phone (Google Play services' subject finder), and saved.
 */
object SubjectMask {
    private const val FILE = "subject_mask.png"

    /** The subject's outline at the photo's shape (white, with soft alpha), or null. */
    @Volatile private var mask: Bitmap? = null
    /** Which saved photo it belongs to. */
    @Volatile private var maskFor = ""
    /** The backdrop picture currently shown that it lines up with (it's the same shape). */
    @Volatile private var photoId = 0

    private var running = false
    private var failedAt = 0L
    private val main = Handler(Looper.getMainLooper())
    /** Its own thread, so the app list never waits behind the subject finder. */
    private val worker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }

    const val FOUND = 0
    const val NONE = 1
    const val FAILED = 2

    /** The outline for [photo] if it's the one we worked out (null: none yet, or no subject). */
    fun forPhoto(photo: Bitmap): Bitmap? = if (photoId == System.identityHashCode(photo)) mask else null

    /**
     * Makes sure the outline for the saved photo [raw] (shown as [shown]) is ready, then calls
     * [done] on the main thread with FOUND, NONE (no clear subject) or FAILED (try again later).
     */
    fun ensure(ctx: Context, store: Store, raw: File, shown: Bitmap, force: Boolean, done: (Int) -> Unit) {
        val sig = if (raw.exists()) "${raw.lastModified()}" else ""
        if (sig.isEmpty()) return
        if (maskFor == sig) {
            photoId = System.identityHashCode(shown)
            done(if (mask != null) FOUND else NONE)
            return
        }
        if (running) return
        // A failed try (the finder still downloading, say) waits a minute before the next one.
        if (!force && failedAt != 0L && SystemClock.uptimeMillis() - failedAt < 60_000L) return
        running = true
        val app = ctx.applicationContext
        worker.execute {
            val file = File(app.filesDir, FILE)
            val (result, found) = work(store, sig, raw, file)
            main.post {
                running = false
                if (result == FAILED) {
                    failedAt = SystemClock.uptimeMillis()
                } else {
                    failedAt = 0L
                    mask = found
                    maskFor = sig
                    photoId = System.identityHashCode(shown)
                }
                done(result)
            }
        }
    }

    private fun work(store: Store, sig: String, raw: File, file: File): Pair<Int, Bitmap?> {
        if (store.subjectSig == sig) {
            // Already worked out for this photo: a saved outline, or "no subject".
            val saved = if (file.exists()) try { BitmapFactory.decodeFile(file.absolutePath) } catch (e: Exception) { null } else null
            return (if (saved != null) FOUND else NONE) to saved
        }
        return try {
            val found = segment(raw)
            if (found != null) file.outputStream().use { found.compress(Bitmap.CompressFormat.PNG, 100, it) } else file.delete()
            store.subjectSig = sig
            (if (found != null) FOUND else NONE) to found
        } catch (e: Exception) {
            FAILED to null
        }
    }

    /** The subject finder itself, on a copy of the photo no bigger than 1024 px (plenty for a soft edge). */
    private fun segment(raw: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(raw.absolutePath, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1024) sample *= 2
        val src = BitmapFactory.decodeFile(raw.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val s = min(1f, 1024f / max(src.width, src.height))
        val input = if (s < 1f) Bitmap.createScaledBitmap(src, (src.width * s).toInt().coerceAtLeast(1), (src.height * s).toInt().coerceAtLeast(1), true) else src
        val options = SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build()
        val segmenter = SubjectSegmentation.getClient(options)
        try {
            val res = Tasks.await(segmenter.process(InputImage.fromBitmap(input, 0)), 40, TimeUnit.SECONDS)
            val fm = res.foregroundConfidenceMask ?: return null
            val w = input.width
            val h = input.height
            val px = IntArray(w * h)
            var solid = 0
            for (i in 0 until w * h) {
                // A clean edge that's still soft (no jaggies against the clock).
                val a = ((fm.get(i) - 0.35f) / 0.3f).coerceIn(0f, 1f)
                val ai = (a * 255f).toInt()
                if (ai > 128) solid++
                px[i] = (ai shl 24) or 0xFFFFFF
            }
            // Nothing clear, or the "subject" is the whole picture (a landscape, a texture): leave the clock in front.
            val frac = solid / (w * h).toFloat()
            if (frac < 0.01f || frac > 0.75f) return null
            return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        } finally {
            segmenter.close()
        }
    }
}
