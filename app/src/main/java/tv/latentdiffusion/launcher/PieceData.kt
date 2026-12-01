package tv.latentdiffusion.launcher

import android.Manifest
import android.annotation.TargetApi
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * The bits of the outside world some home pieces show: what's on your calendar this week, your
 * next alarm, whether the flashlight or Do Not Disturb is on, and today's steps. Each is read in
 * the background, kept for a while, and refreshed when it's likely to have changed.
 */
object PieceData {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    // ---------------------------------------------------------------- calendar

    class Ev(val title: String, val begin: Long, val end: Long, val allDay: Boolean, val color: Int) {
        /** The day it starts (all-day events are stored in UTC). */
        fun day(): LocalDate = Instant.ofEpochMilli(begin).atZone(if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()).toLocalDate()
    }

    @Volatile var events: List<Ev> = emptyList()
        private set
    /** How busy each of the next days is (number of events). */
    @Volatile var busy: Map<LocalDate, Int> = emptyMap()
        private set
    private var calAt = 0L
    private var calLoading = false

    fun hasCalendar(ctx: Context) = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    /** Reads the next eight days if it's been a few minutes (or [force]); [done] runs on the main thread. */
    fun ensureCalendar(ctx: Context, store: Store, force: Boolean = false, done: () -> Unit) {
        val now = System.currentTimeMillis()
        if (calLoading || (!force && now - calAt < 4L * 60 * 1000)) return
        if (!hasCalendar(ctx)) return
        calLoading = true
        calAt = now
        val cr = ctx.applicationContext.contentResolver
        val hidden = store.calHidden
        val shown = store.calShown
        worker.execute {
            val out = ArrayList<Ev>()
            val load = HashMap<LocalDate, Int>()
            try {
                val zone = ZoneId.systemDefault()
                val begin = LocalDate.now().atStartOfDay(zone).toInstant().toEpochMilli()
                val end = LocalDate.now().plusDays(9).atStartOfDay(zone).toInstant().toEpochMilli()
                val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath(begin.toString()).appendPath(end.toString()).build()
                val proj = arrayOf(
                    CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.DISPLAY_COLOR,
                    CalendarContract.Instances.CALENDAR_ID, CalendarContract.Instances.VISIBLE,
                )
                cr.query(uri, proj, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(5).toString()
                        val on = when (id) { in hidden -> false; in shown -> true; else -> c.getInt(6) != 0 }
                        if (!on) continue
                        val col = c.getInt(4).let { if (it == 0) Retro.RING[1] else it or 0xFF000000.toInt() }
                        val ev = Ev(c.getString(0)?.takeIf { it.isNotBlank() } ?: "(No title)", c.getLong(1), c.getLong(2), c.getInt(3) != 0, col)
                        out.add(ev)
                        val z = if (ev.allDay) ZoneOffset.UTC else zone
                        var day = Instant.ofEpochMilli(ev.begin).atZone(z).toLocalDate()
                        val last = Instant.ofEpochMilli(max(ev.begin, ev.end - 1)).atZone(z).toLocalDate()
                        var n = 0
                        while (!day.isAfter(last) && n++ < 10) {
                            load[day] = (load[day] ?: 0) + 1
                            day = day.plusDays(1)
                        }
                    }
                }
            } catch (e: Exception) { }
            main.post {
                events = out
                busy = load
                calLoading = false
                done()
            }
        }
    }

    /** The next [n] things coming up: anything on now, then what's next (all-day ones on their day). */
    fun upcoming(n: Int): List<Ev> {
        val now = System.currentTimeMillis()
        val today = LocalDate.now()
        val out = ArrayList<Ev>()
        for (e in events) {
            if (e.allDay) {
                if (e.day().isBefore(today)) continue
            } else if (e.end <= now) {
                continue
            }
            out.add(e)
            if (out.size >= n) break
        }
        return out
    }

    // ---------------------------------------------------------------- next alarm

    private var alarmAt = 0L
    private var alarm: Long? = null

    fun nextAlarm(ctx: Context): Long? {
        val now = System.currentTimeMillis()
        if (now - alarmAt > 30_000L) {
            alarmAt = now
            alarm = try { ctx.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime } catch (e: Exception) { null }
        }
        return alarm
    }

    fun alarmChanged() { alarmAt = 0L }

    // ---------------------------------------------------------------- flashlight and Do Not Disturb

    @Volatile var torchOn = false
    private var dndAt = 0L
    private var dnd = false

    fun dndOn(ctx: Context): Boolean {
        val now = System.currentTimeMillis()
        if (now - dndAt > 3000L) {
            dndAt = now
            dnd = try {
                ctx.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter.let {
                    it != null && it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
                }
            } catch (e: Exception) { false }
        }
        return dnd
    }

    fun dndChanged() { dndAt = 0L }

    // ---------------------------------------------------------------- steps (Health Connect)

    const val STEPS_PERMISSION = "android.permission.health.READ_STEPS"
    @Volatile var steps: Long? = null
        private set
    private var stepsAt = 0L
    private var stepsLoading = false

    fun stepsSupported() = Build.VERSION.SDK_INT >= 34

    fun hasSteps(ctx: Context) = stepsSupported() && ctx.checkSelfPermission(STEPS_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Today's steps, refreshed every few minutes while a Steps piece is showing. */
    fun ensureSteps(ctx: Context, force: Boolean = false, done: () -> Unit) {
        val now = System.currentTimeMillis()
        if (stepsLoading || (!force && now - stepsAt < 3L * 60 * 1000)) return
        if (!hasSteps(ctx)) return
        stepsAt = now
        stepsLoading = true
        if (Build.VERSION.SDK_INT >= 34) {
            readSteps(ctx) { v ->
                stepsLoading = false
                if (v != null) steps = v
                done()
            }
        } else {
            stepsLoading = false
        }
    }

    @TargetApi(34)
    private fun readSteps(ctx: Context, done: (Long?) -> Unit) {
        try {
            val hcm = ctx.getSystemService(android.health.connect.HealthConnectManager::class.java)
            if (hcm == null) { done(null); return }
            val zone = ZoneId.systemDefault()
            val start = LocalDate.now().atStartOfDay(zone).toInstant()
            val filter = android.health.connect.TimeInstantRangeFilter.Builder()
                .setStartTime(start).setEndTime(Instant.now()).build()
            val req = android.health.connect.AggregateRecordsRequest.Builder<Long>(filter)
                .addAggregationType(android.health.connect.datatypes.StepsRecord.STEPS_COUNT_TOTAL).build()
            hcm.aggregate(req, ctx.mainExecutor, object :
                android.os.OutcomeReceiver<android.health.connect.AggregateRecordsResponse<Long>, android.health.connect.HealthConnectException> {
                override fun onResult(result: android.health.connect.AggregateRecordsResponse<Long>) {
                    done(result.get(android.health.connect.datatypes.StepsRecord.STEPS_COUNT_TOTAL) ?: 0L)
                }
                override fun onError(error: android.health.connect.HealthConnectException) = done(null)
            })
        } catch (e: Exception) {
            done(null)
        }
    }

    // ---------------------------------------------------------------- the moon

    /** Days into the moon's cycle (0 new … 14.8 full … 29.5), worked out from a known new moon. */
    fun moonAge(ms: Long = System.currentTimeMillis()): Double {
        val synodic = 29.530588853
        val knownNew = 947182440000.0 // 2000-01-06 18:14 UTC
        val days = (ms - knownNew) / 86_400_000.0
        return ((days % synodic) + synodic) % synodic
    }

    fun moonName(age: Double): String = when {
        age < 1.0 || age > 28.5 -> "New moon"
        age < 6.4 -> "Waxing crescent"
        age < 8.4 -> "First quarter"
        age < 13.8 -> "Waxing gibbous"
        age < 15.8 -> "Full moon"
        age < 21.1 -> "Waning gibbous"
        age < 23.1 -> "Last quarter"
        else -> "Waning crescent"
    }

    /** How much of it is lit (0–1). */
    fun moonLit(age: Double): Double = (1.0 - kotlin.math.cos(2.0 * Math.PI * age / 29.530588853)) / 2.0
}
