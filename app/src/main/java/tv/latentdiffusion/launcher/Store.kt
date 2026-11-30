package tv.latentdiffusion.launcher

import android.content.Context

/** Ring names and slot assignments, saved on the phone. */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("kade_launcher", Context.MODE_PRIVATE)

    var setupDone: Boolean
        get() = prefs.getBoolean("setup_done", false)
        set(v) = prefs.edit().putBoolean("setup_done", v).apply()

    var wallpaperMatched: Boolean
        get() = prefs.getBoolean("wallpaper_matched", false)
        set(v) = prefs.edit().putBoolean("wallpaper_matched", v).apply()

    var fullColorIcons: Boolean
        get() = prefs.getBoolean("full_color_icons", false)
        set(v) = prefs.edit().putBoolean("full_color_icons", v).apply()

    /** Which edge the dot sits on: true = right, false = left. */
    var anchorRight: Boolean
        get() = prefs.getBoolean("anchor_right", true)
        set(v) = prefs.edit().putBoolean("anchor_right", v).apply()

    /** The dot's height as a fraction of the screen (0 = top, 1 = bottom). */
    var anchorY: Float
        get() = prefs.getFloat("anchor_y", 0.66f)
        set(v) = prefs.edit().putFloat("anchor_y", v).apply()

    fun rawName(ring: Int): String = prefs.getString("ring_$ring", "") ?: ""

    fun name(ring: Int): String = rawName(ring).trim().ifEmpty { Retro.DEFAULT_NAMES[ring] }

    fun setName(ring: Int, value: String) = prefs.edit().putString("ring_$ring", value.trim()).apply()

    fun slot(ring: Int, index: Int): String? = prefs.getString("slot_${ring}_$index", null)

    fun setSlot(ring: Int, index: Int, key: String?) {
        val e = prefs.edit()
        if (key == null) e.remove("slot_${ring}_$index") else e.putString("slot_${ring}_$index", key)
        e.apply()
    }

    fun anySlotFilled(): Boolean = (0 until RINGS).any { r -> (0 until SLOTS).any { j -> slot(r, j) != null } }

    companion object {
        const val RINGS = 3
        const val SLOTS = 5
    }
}
