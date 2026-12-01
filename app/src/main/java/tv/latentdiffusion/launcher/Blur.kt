package tv.latentdiffusion.launcher

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min

/** A smooth frosted-glass blur of the backdrop photo (quarter size, three box-blur passes ≈ Gaussian). */
object Blur {
    /** [shrink] how much smaller to work at; [radiusFrac] blur radius as a share of that width. */
    fun make(src: Bitmap, shrink: Int = 4, radiusFrac: Float = 1f / 42f): Bitmap {
        val w = max(1, src.width / shrink)
        val h = max(1, src.height / shrink)
        val small = Bitmap.createScaledBitmap(src, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        val radius = max(if (radiusFrac >= 1f / 42f) 3 else 1, (w * radiusFrac).toInt())
        repeat(3) {
            boxH(px, tmp, w, h, radius)
            boxV(tmp, px, w, h, radius)
        }
        small.setPixels(px, 0, w, 0, 0, w, h)
        return small
    }

    private fun boxH(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (y in 0 until h) {
            val row = y * w
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[row + min(w - 1, max(0, k))]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (x in 0 until w) {
                dst[row + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val out = src[row + max(0, x - r)]
                val inn = src[row + min(w - 1, x + r + 1)]
                sr += ((inn shr 16) and 255) - ((out shr 16) and 255)
                sg += ((inn shr 8) and 255) - ((out shr 8) and 255)
                sb += (inn and 255) - (out and 255)
            }
        }
    }

    private fun boxV(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int) {
        val div = 2 * r + 1
        for (x in 0 until w) {
            var sr = 0; var sg = 0; var sb = 0
            for (k in -r..r) {
                val c = src[min(h - 1, max(0, k)) * w + x]
                sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255
            }
            for (y in 0 until h) {
                dst[y * w + x] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                val out = src[max(0, y - r) * w + x]
                val inn = src[min(h - 1, y + r + 1) * w + x]
                sr += ((inn shr 16) and 255) - ((out shr 16) and 255)
                sg += ((inn shr 8) and 255) - ((out shr 8) and 255)
                sb += (inn and 255) - (out and 255)
            }
        }
    }
}
