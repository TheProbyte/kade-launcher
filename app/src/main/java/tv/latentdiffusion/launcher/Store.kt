package tv.latentdiffusion.launcher

import android.content.Context

/** Everything the launcher remembers, saved on the phone. */
class Store(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("kade_launcher", Context.MODE_PRIVATE)

    private fun bool(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()
    private fun int(key: String, def: Int) = prefs.getInt(key, def)
    private fun setInt(key: String, v: Int) = prefs.edit().putInt(key, v).apply()

    var setupDone: Boolean
        get() = bool("setup_done", false)
        set(v) = setBool("setup_done", v)

    var wallpaperMatched: Boolean
        get() = bool("wallpaper_matched", false)
        set(v) = setBool("wallpaper_matched", v)

    var fullColorIcons: Boolean
        get() = bool("full_color_icons", false)
        set(v) = setBool("full_color_icons", v)

    var hideStatusBar: Boolean
        get() = bool("hide_status_bar", true)
        set(v) = setBool("hide_status_bar", v)

    /** How many rings (3–5) and slots per ring (5–7). */
    var ringCount: Int
        get() = int("ring_count", 3).coerceIn(3, MAX_RINGS)
        set(v) = setInt("ring_count", v)
    var slotCount: Int
        get() = int("slot_count", 5).coerceIn(5, MAX_SLOTS)
        set(v) = setInt("slot_count", v)

    /** Quick apps around the dot: 0 (off), 3 or 5. */
    var quickCount: Int
        get() = int("quick_count", 5)
        set(v) = setInt("quick_count", v)

    /** 0 small, 1 medium, 2 large. */
    var ringSize: Int
        get() = int("ring_size", 1)
        set(v) = setInt("ring_size", v)

    /** 0 off, 1 light, 2 strong. */
    var haptics: Int
        get() = int("haptics", 1)
        set(v) = setInt("haptics", v)

    /** 0 calm, 1 normal, 2 snappy. */
    var animSpeed: Int
        get() = int("anim_speed", 1)
        set(v) = setInt("anim_speed", v)

    /** 0 none, 1 film grain, 2 photo (+ grain). */
    var backdrop: Int
        get() = int("backdrop", 0)
        set(v) = setInt("backdrop", v)

    /** Index into [Fonts.clockNames]. */
    var clockFont: Int
        get() = int("clock_font", 0)
        set(v) = setInt("clock_font", v)

    /** Where the dot sits, as fractions of the screen. Negative x means "not set yet" (-1 right edge, -2 left). */
    var anchorX: Float
        get() = prefs.getFloat("anchor_x", if (bool("anchor_right", true)) -1f else -2f)
        set(v) = prefs.edit().putFloat("anchor_x", v).apply()
    var anchorY: Float
        get() = prefs.getFloat("anchor_y", 0.66f)
        set(v) = prefs.edit().putFloat("anchor_y", v).apply()

    fun resetAnchor() = prefs.edit().remove("anchor_x").remove("anchor_y").putBoolean("anchor_right", true).apply()

    fun rawName(ring: Int): String = prefs.getString("ring_$ring", "") ?: ""
    fun name(ring: Int): String = rawName(ring).trim().ifEmpty { Retro.DEFAULT_NAMES[ring] }
    fun setName(ring: Int, value: String) = prefs.edit().putString("ring_$ring", value.trim()).apply()

    fun slot(ring: Int, index: Int): String? = prefs.getString("slot_${ring}_$index", null)
    fun setSlot(ring: Int, index: Int, key: String?) = put("slot_${ring}_$index", key)

    fun quick(index: Int): String? = prefs.getString("quick_$index", null)
    fun setQuick(index: Int, key: String?) = put("quick_$index", key)

    private fun put(k: String, v: String?) {
        val e = prefs.edit()
        if (v == null) e.remove(k) else e.putString(k, v)
        e.apply()
    }

    fun anySlotFilled(): Boolean =
        (0 until ringCount).any { r -> (0 until slotCount).any { j -> slot(r, j) != null } } ||
            (0 until MAX_QUICK).any { quick(it) != null }

    var hidden: Set<String>
        get() = prefs.getStringSet("hidden_apps", emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet("hidden_apps", HashSet(v)).apply()

    companion object {
        const val MAX_RINGS = 5
        const val MAX_SLOTS = 7
        const val MAX_QUICK = 5
    }
}
