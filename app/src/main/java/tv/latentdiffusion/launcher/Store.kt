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

    /** 0 themed, 1 retro duotone, 2 full color. */
    var iconStyle: Int
        get() = int("icon_style", if (bool("full_color_icons", false)) 2 else 0)
        set(v) = setInt("icon_style", v)

    /** Tint every icon toward its ring's color, for a more cohesive look. */
    var iconTint: Boolean
        get() = bool("icon_tint", false)
        set(v) = setBool("icon_tint", v)

    /** Per-app icon style override (-1 = follow the global setting). */
    fun iconOverride(key: String): Int = int("iconov_$key", -1)
    fun setIconOverride(key: String, v: Int) = if (v < 0) prefs.edit().remove("iconov_$key").apply() else setInt("iconov_$key", v)
    fun iconOverrides(): Map<String, Int> = prefs.all.filterKeys { it.startsWith("iconov_") }
        .mapNotNull { (k, v) -> (v as? Int)?.let { k.removePrefix("iconov_") to it } }.toMap()

    /** 0 icons sit inside frosted discs (all the same size), 1 icons fill the circle. */
    var iconFit: Int
        get() = int("icon_fit", 0)
        set(v) = setInt("icon_fit", v)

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

    /** How many sets of quick apps you can swipe between (1 or 2). */
    var quickSets: Int
        get() = int("quick_sets", 2).coerceIn(1, 2)
        set(v) = setInt("quick_sets", v)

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

    /** How apps open: 0 color + name, 1 color, 2 fade, 3 zoom from icon, 4 instant. */
    var openAnim: Int
        get() = int("open_anim", 0)
        set(v) = setInt("open_anim", v)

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

    // Home-screen info
    var showWeather: Boolean
        get() = bool("show_weather", true)
        set(v) = setBool("show_weather", v)
    var showBattery: Boolean
        get() = bool("show_battery", true)
        set(v) = setBool("show_battery", v)
    var showMusic: Boolean
        get() = bool("show_music", true)
        set(v) = setBool("show_music", v)
    var weatherCache: String?
        get() = prefs.getString("weather_cache", null)
        set(v) = put("weather_cache", v)
    var weatherTime: Long
        get() = prefs.getLong("weather_time", 0L)
        set(v) = prefs.edit().putLong("weather_time", v).apply()
    /** App opened by tapping the weather (a component key), or null = ask. */
    var weatherApp: String?
        get() = prefs.getString("weather_app", null)
        set(v) = put("weather_app", v)

    // Dexcom Share (the sharer's own account); the password is stored encrypted (see Secret).
    var dexcomUser: String?
        get() = prefs.getString("dexcom_user", null)
        set(v) = put("dexcom_user", v)
    var dexcomPass: String?
        get() = prefs.getString("dexcom_pass", null)
        set(v) = put("dexcom_pass", v)

    // Gestures and layout
    var swipeDownShade: Boolean
        get() = bool("swipe_down_shade", true)
        set(v) = setBool("swipe_down_shade", v)
    var doubleTapLock: Boolean
        get() = bool("double_tap_lock", true)
        set(v) = setBool("double_tap_lock", v)
    var lockLayout: Boolean
        get() = bool("lock_layout", false)
        set(v) = setBool("lock_layout", v)
    /** 0 glass, 1 solid, 2 outline. */
    var ringStyle: Int
        get() = int("ring_style", 0)
        set(v) = setInt("ring_style", v)
    /** Font for ring names, labels, sheets and the open animation; index into [Fonts.clockNames]. */
    var appFont: Int
        get() = int("app_font", 0)
        set(v) = setInt("app_font", v)

    var contactsDeclined: Boolean
        get() = bool("contacts_declined", false)
        set(v) = setBool("contacts_declined", v)

    // Recently opened apps (newest first)
    fun recents(): List<String> = (prefs.getString("recents", "") ?: "").split('\n').filter { it.isNotEmpty() }
    fun pushRecent(key: String) {
        val list = (listOf(key) + recents().filter { it != key }).take(12)
        prefs.edit().putString("recents", list.joinToString("\n")).apply()
    }

    // Folders live in a slot as "folder:<id>"
    fun folderId(ring: Int, index: Int): Int? = slot(ring, index)?.takeIf { it.startsWith("folder:") }?.substringAfter("folder:")?.toIntOrNull()
    fun folderName(id: Int): String = prefs.getString("folder_name_$id", null)?.ifBlank { null } ?: "Folder"
    fun setFolderName(id: Int, v: String) = prefs.edit().putString("folder_name_$id", v.trim()).apply()
    fun folderApps(id: Int): List<String> = (prefs.getString("folder_apps_$id", "") ?: "").split('\n').filter { it.isNotEmpty() }
    fun setFolderApps(id: Int, keys: List<String>) = prefs.edit().putString("folder_apps_$id", keys.joinToString("\n")).apply()
    fun newFolder(ring: Int, index: Int): Int {
        val id = int("folder_next", 1)
        setInt("folder_next", id + 1)
        setSlot(ring, index, "folder:$id")
        return id
    }

    /** Every app key already placed somewhere (quick arc, rings, folders). */
    fun placedKeys(): Set<String> {
        val out = HashSet<String>()
        for (i in 0 until MAX_QUICK) quick(i)?.let { out.add(it) }
        for (r in 0 until MAX_RINGS) for (j in 0 until MAX_SLOTS) {
            val v = slot(r, j) ?: continue
            if (v.startsWith("folder:")) v.substringAfter("folder:").toIntOrNull()?.let { out.addAll(folderApps(it)) } else out.add(v)
        }
        return out
    }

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
        const val MAX_QUICK = 10 // two sets of five
    }
}
