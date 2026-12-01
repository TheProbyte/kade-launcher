package tv.latentdiffusion.launcher

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Events you've asked to count down to (hold one in the calendar). The home screen shows the
 * soonest as a quiet line, e.g. "Christmas in 24 days", with a small ring that fills as it nears.
 */
object Countdowns {

    class Pin(val id: Long, val begin: Long, val end: Long, val title: String, val allDay: Boolean, val pinnedAt: Long)

    /** What the home screen shows: the words, how far along (0..1), and the day it's on. */
    class Line(val text: String, val progress: Float, val day: LocalDate)

    private var parsedFrom: String? = null
    private var parsed: List<Pin> = emptyList()
    private var lineKey = ""
    private var line: Line? = null

    fun list(store: Store): List<Pin> {
        val json = store.countdownsJson
        if (json == parsedFrom) return parsed
        parsed = try {
            val a = JSONArray(json)
            (0 until a.length()).mapNotNull { i ->
                val o = a.optJSONObject(i) ?: return@mapNotNull null
                Pin(o.optLong("id"), o.optLong("begin"), o.optLong("end"), o.optString("title"), o.optBoolean("allDay"), o.optLong("at"))
            }
        } catch (e: Exception) {
            emptyList()
        }
        parsedFrom = json
        return parsed
    }

    private fun save(store: Store, pins: List<Pin>) {
        val a = JSONArray()
        for (p in pins) a.put(JSONObject().put("id", p.id).put("begin", p.begin).put("end", p.end).put("title", p.title)
            .put("allDay", p.allDay).put("at", p.pinnedAt))
        store.countdownsJson = a.toString()
    }

    fun isPinned(store: Store, id: Long, begin: Long) = list(store).any { it.id == id && it.begin == begin }

    /** Pins or unpins one event (this occurrence of it). Returns true if it's now pinned. */
    fun toggle(store: Store, ev: CalendarPage.Ev): Boolean {
        val now = System.currentTimeMillis()
        val pins = list(store).filter { it.end > now }
        val had = pins.any { it.id == ev.id && it.begin == ev.begin }
        save(store, if (had) pins.filterNot { it.id == ev.id && it.begin == ev.begin }
        else pins + Pin(ev.id, ev.begin, ev.end, ev.title, ev.allDay, now))
        return !had
    }

    /** How far along a pinned event's countdown is (0 just pinned … 1 here), or 0 if it isn't pinned. */
    fun progress(store: Store, id: Long, begin: Long): Float {
        val p = list(store).firstOrNull { it.id == id && it.begin == begin } ?: return 0f
        val total = (p.begin - p.pinnedAt).coerceAtLeast(1L)
        return (1f - (p.begin - System.currentTimeMillis()).toFloat() / total).coerceIn(0f, 1f)
    }

    /** Keeps pinned titles current with the calendar (renamed events), and drops ones that are over. */
    fun refresh(store: Store, events: Collection<CalendarPage.Ev>) {
        val pins = list(store)
        if (pins.isEmpty()) return
        val now = System.currentTimeMillis()
        var changed = false
        val out = pins.mapNotNull { p ->
            if (p.end <= now) { changed = true; return@mapNotNull null }
            val ev = events.firstOrNull { it.id == p.id && it.begin == p.begin }
            if (ev != null && ev.title != p.title) { changed = true; Pin(p.id, p.begin, p.end, ev.title, p.allDay, p.pinnedAt) } else p
        }
        if (changed) save(store, out)
    }

    /** The line for the home screen (worked out once a minute), or null if nothing's pinned. */
    fun homeLine(store: Store, is24h: Boolean): Line? {
        val now = System.currentTimeMillis()
        val key = "${store.countdownsJson.hashCode()}|${now / 60_000L}|$is24h"
        if (key == lineKey) return line
        lineKey = key
        val p = list(store).filter { it.end > now }.minByOrNull { it.begin }
        line = p?.let { make(it, now, is24h) }
        return line
    }

    private fun make(p: Pin, now: Long, is24h: Boolean): Line {
        val zone = ZoneId.systemDefault()
        val day = Instant.ofEpochMilli(p.begin).atZone(if (p.allDay) ZoneOffset.UTC else zone).toLocalDate()
        val today = LocalDate.now(zone)
        val n = ChronoUnit.DAYS.between(today, day)
        val t = p.title
        val text = when {
            n >= 100 -> "$t in ${n / 7} weeks"
            n > 1 -> "$t in $n days"
            n == 1L -> "$t is tomorrow"
            p.allDay || now >= p.begin -> "$t is today"
            else -> "$t at " + Instant.ofEpochMilli(p.begin).atZone(zone).format(DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm a"))
        }
        val total = (p.begin - p.pinnedAt).coerceAtLeast(1L)
        val progress = (1f - (p.begin - now).toFloat() / total).coerceIn(0f, 1f)
        return Line(text, progress, day)
    }
}
