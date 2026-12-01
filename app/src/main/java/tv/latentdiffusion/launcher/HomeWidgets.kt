package tv.latentdiffusion.launcher

import org.json.JSONArray
import org.json.JSONObject

/**
 * Where you've put the home screen's pieces (Settings → Home widgets): the clock, the date and
 * weather, the status row, the music/countdown line and the verse. Each has a spot (as a share
 * of the screen, so it fits any size), which way it lines up, a style and a size, and can be hidden.
 * With nothing saved, the home screen uses its own tidy (or classic) layout.
 */
object HomeWidgets {
    const val CLOCK = 0
    const val DATE = 1
    const val STATUS = 2
    const val NOW = 3
    const val VERSE = 4
    const val COUNT = 5

    val NAMES = arrayOf("Clock", "Date & weather", "Battery & glucose", "Music & countdown", "Verse")
    val STYLES = arrayOf("Plain", "Pill", "Glass")
    val SIZES = arrayOf("Small", "Medium", "Large")
    val ALIGNS = arrayOf("Left", "Center", "Right")

    /** How much each size scales its widget. */
    val SCALE = floatArrayOf(0.78f, 1f, 1.24f)

    /**
     * [x]: the anchor across the screen (0–1) — its left edge, middle or right edge, per [align];
     * [y]: its top (0–1 down the screen).
     */
    class Place(var x: Float, var y: Float, var align: Int, var style: Int, var size: Int, var hidden: Boolean)

    private var parsedFrom: String? = null
    private var parsed: Array<Place>? = null

    /** The saved layout, or null for the built-in one. */
    fun load(store: Store): Array<Place>? {
        val json = store.homeWidgetsJson
        if (json == parsedFrom) return parsed
        parsedFrom = json
        parsed = if (json.isBlank()) null else try {
            val a = JSONArray(json)
            if (a.length() < COUNT) null else Array(COUNT) { i ->
                val o = a.getJSONObject(i)
                Place(o.optDouble("x", 0.08).toFloat(), o.optDouble("y", 0.1).toFloat(), o.optInt("align", 0),
                    o.optInt("style", 0), o.optInt("size", 1), o.optBoolean("hidden", false))
            }
        } catch (e: Exception) {
            null
        }
        return parsed
    }

    fun save(store: Store, places: Array<Place>) {
        val a = JSONArray()
        for (p in places) a.put(JSONObject().put("x", p.x.toDouble()).put("y", p.y.toDouble()).put("align", p.align)
            .put("style", p.style).put("size", p.size).put("hidden", p.hidden))
        val json = a.toString()
        store.homeWidgetsJson = json
        parsedFrom = json
        parsed = places
    }

    /** Back to the built-in layout. */
    fun clear(store: Store) {
        store.homeWidgetsJson = ""
        parsedFrom = ""
        parsed = null
    }
}
