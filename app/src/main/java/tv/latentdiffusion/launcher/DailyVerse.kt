package tv.latentdiffusion.launcher

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar

/**
 * One short Bible verse a day for the home screen. The verses are a hand-picked list of short
 * ones; the text comes from bible-api.com in a public-domain translation (World English Bible or
 * King James), fetched once a day and kept, so it shows offline too.
 */
object DailyVerse {
    /** Display reference, query for bible-api.com, and the passage id used by bible.com links. */
    class Ref(val label: String, val query: String, val usfm: String)

    private fun r(label: String, usfm: String) = Ref(label, label.lowercase().replace("psalm ", "psalms "), usfm)

    private val verses = listOf(
        r("Psalm 46:10", "PSA.46.10"), r("Psalm 118:24", "PSA.118.24"), r("Psalm 23:1", "PSA.23.1"),
        r("Psalm 34:8", "PSA.34.8"), r("Psalm 37:4", "PSA.37.4"), r("Psalm 55:22", "PSA.55.22"),
        r("Psalm 56:3", "PSA.56.3"), r("Psalm 90:12", "PSA.90.12"), r("Psalm 119:105", "PSA.119.105"),
        r("Psalm 121:2", "PSA.121.2"), r("Psalm 139:14", "PSA.139.14"), r("Psalm 16:8", "PSA.16.8"),
        r("Psalm 30:5", "PSA.30.5"), r("Psalm 62:1", "PSA.62.1"), r("Psalm 73:26", "PSA.73.26"),
        r("Psalm 94:19", "PSA.94.19"), r("Psalm 100:5", "PSA.100.5"), r("Psalm 103:1", "PSA.103.1"),
        r("Psalm 107:1", "PSA.107.1"), r("Psalm 145:18", "PSA.145.18"), r("Psalm 147:3", "PSA.147.3"),
        r("Psalm 9:1", "PSA.9.1"), r("Psalm 19:14", "PSA.19.14"), r("Psalm 31:24", "PSA.31.24"),
        r("Psalm 51:10", "PSA.51.10"), r("Psalm 136:1", "PSA.136.1"), r("Psalm 150:6", "PSA.150.6"),
        r("Psalm 27:14", "PSA.27.14"), r("Psalm 91:2", "PSA.91.2"), r("Psalm 115:1", "PSA.115.1"),
        r("Proverbs 3:5", "PRO.3.5"), r("Proverbs 3:6", "PRO.3.6"), r("Proverbs 16:3", "PRO.16.3"),
        r("Proverbs 16:9", "PRO.16.9"), r("Proverbs 17:17", "PRO.17.17"), r("Proverbs 18:10", "PRO.18.10"),
        r("Proverbs 4:23", "PRO.4.23"), r("Proverbs 15:1", "PRO.15.1"), r("Proverbs 27:17", "PRO.27.17"),
        r("Ecclesiastes 3:1", "ECC.3.1"), r("Isaiah 26:3", "ISA.26.3"), r("Isaiah 40:8", "ISA.40.8"),
        r("Isaiah 40:31", "ISA.40.31"), r("Isaiah 12:2", "ISA.12.2"), r("Lamentations 3:22", "LAM.3.22"),
        r("Lamentations 3:23", "LAM.3.23"), r("Nahum 1:7", "NAM.1.7"), r("Micah 6:8", "MIC.6.8"),
        r("Exodus 14:14", "EXO.14.14"), r("Numbers 6:24", "NUM.6.24"), r("1 Chronicles 16:11", "1CH.16.11"),
        r("Genesis 1:1", "GEN.1.1"), r("Matthew 5:9", "MAT.5.9"), r("Matthew 5:14", "MAT.5.14"),
        r("Matthew 6:33", "MAT.6.33"), r("Matthew 6:34", "MAT.6.34"), r("Matthew 11:28", "MAT.11.28"),
        r("Matthew 19:26", "MAT.19.26"), r("Matthew 7:7", "MAT.7.7"), r("Mark 9:23", "MRK.9.23"),
        r("Mark 10:27", "MRK.10.27"), r("Luke 1:37", "LUK.1.37"), r("Luke 6:31", "LUK.6.31"),
        r("John 1:5", "JHN.1.5"), r("John 3:16", "JHN.3.16"), r("John 8:12", "JHN.8.12"),
        r("John 10:10", "JHN.10.10"), r("John 11:25", "JHN.11.25"), r("John 13:34", "JHN.13.34"),
        r("John 14:6", "JHN.14.6"), r("John 14:27", "JHN.14.27"), r("John 15:5", "JHN.15.5"),
        r("John 15:12", "JHN.15.12"), r("John 16:33", "JHN.16.33"), r("John 3:30", "JHN.3.30"),
        r("Romans 5:8", "ROM.5.8"), r("Romans 8:28", "ROM.8.28"), r("Romans 8:31", "ROM.8.31"),
        r("Romans 12:12", "ROM.12.12"), r("Romans 15:13", "ROM.15.13"), r("Romans 12:21", "ROM.12.21"),
        r("1 Corinthians 10:31", "1CO.10.31"), r("1 Corinthians 13:4", "1CO.13.4"),
        r("1 Corinthians 13:13", "1CO.13.13"), r("1 Corinthians 16:14", "1CO.16.14"),
        r("2 Corinthians 4:18", "2CO.4.18"), r("2 Corinthians 5:7", "2CO.5.7"),
        r("2 Corinthians 5:17", "2CO.5.17"), r("Galatians 5:22", "GAL.5.22"), r("Galatians 6:9", "GAL.6.9"),
        r("Ephesians 2:8", "EPH.2.8"), r("Ephesians 2:10", "EPH.2.10"), r("Ephesians 4:32", "EPH.4.32"),
        r("Ephesians 6:10", "EPH.6.10"), r("Philippians 1:6", "PHP.1.6"), r("Philippians 4:4", "PHP.4.4"),
        r("Philippians 4:6", "PHP.4.6"), r("Philippians 4:7", "PHP.4.7"), r("Philippians 4:13", "PHP.4.13"),
        r("Philippians 4:19", "PHP.4.19"), r("Colossians 3:2", "COL.3.2"), r("Colossians 3:14", "COL.3.14"),
        r("Colossians 3:23", "COL.3.23"), r("1 Thessalonians 5:11", "1TH.5.11"),
        r("2 Thessalonians 3:16", "2TH.3.16"), r("2 Timothy 1:7", "2TI.1.7"), r("Hebrews 11:1", "HEB.11.1"),
        r("Hebrews 13:8", "HEB.13.8"), r("Hebrews 4:16", "HEB.4.16"), r("James 1:5", "JAS.1.5"),
        r("James 1:22", "JAS.1.22"), r("James 4:8", "JAS.4.8"), r("1 Peter 5:7", "1PE.5.7"),
        r("1 Peter 4:8", "1PE.4.8"), r("1 John 1:9", "1JN.1.9"), r("1 John 4:8", "1JN.4.8"),
        r("1 John 4:19", "1JN.4.19"), r("1 John 4:18", "1JN.4.18"), r("1 John 3:18", "1JN.3.18"),
    )

    /** 1 World English Bible (modern), 2 King James. */
    private fun translation(mode: Int) = if (mode == 2) "kjv" else "web"

    /** A bible.com link to the passage (opens in the Bible app if it's installed). */
    fun link(usfm: String, mode: Int) = when (mode) {
        2 -> "https://www.bible.com/bible/1/$usfm.KJV"
        3 -> "https://www.bible.com/bible/111/$usfm.NIV"
        else -> "https://www.bible.com/bible/206/$usfm.WEBUS"
    }

    /** "1 John 4:19" → "1JN.4.19", for bible.com links. */
    private val books = mapOf(
        "genesis" to "GEN", "exodus" to "EXO", "leviticus" to "LEV", "numbers" to "NUM", "deuteronomy" to "DEU",
        "joshua" to "JOS", "judges" to "JDG", "ruth" to "RUT", "1 samuel" to "1SA", "2 samuel" to "2SA",
        "1 kings" to "1KI", "2 kings" to "2KI", "1 chronicles" to "1CH", "2 chronicles" to "2CH", "ezra" to "EZR",
        "nehemiah" to "NEH", "esther" to "EST", "job" to "JOB", "psalm" to "PSA", "psalms" to "PSA",
        "proverbs" to "PRO", "ecclesiastes" to "ECC", "song of songs" to "SNG", "song of solomon" to "SNG",
        "isaiah" to "ISA", "jeremiah" to "JER", "lamentations" to "LAM", "ezekiel" to "EZK", "daniel" to "DAN",
        "hosea" to "HOS", "joel" to "JOL", "amos" to "AMO", "obadiah" to "OBA", "jonah" to "JON", "micah" to "MIC",
        "nahum" to "NAM", "habakkuk" to "HAB", "zephaniah" to "ZEP", "haggai" to "HAG", "zechariah" to "ZEC",
        "malachi" to "MAL", "matthew" to "MAT", "mark" to "MRK", "luke" to "LUK", "john" to "JHN", "acts" to "ACT",
        "romans" to "ROM", "1 corinthians" to "1CO", "2 corinthians" to "2CO", "galatians" to "GAL",
        "ephesians" to "EPH", "philippians" to "PHP", "colossians" to "COL", "1 thessalonians" to "1TH",
        "2 thessalonians" to "2TH", "1 timothy" to "1TI", "2 timothy" to "2TI", "titus" to "TIT", "philemon" to "PHM",
        "hebrews" to "HEB", "james" to "JAS", "1 peter" to "1PE", "2 peter" to "2PE", "1 john" to "1JN",
        "2 john" to "2JN", "3 john" to "3JN", "jude" to "JUD", "revelation" to "REV",
    )

    private fun usfmOf(reference: String): String? {
        val m = Regex("^(.+?)\\s+(\\d+):(\\d+(?:-\\d+)?)").find(reference.trim()) ?: return null
        val book = books[m.groupValues[1].lowercase()] ?: return null
        return "$book.${m.groupValues[2]}.${m.groupValues[3]}"
    }

    /**
     * NIV can't be looked up verse by verse for free, so it comes from OurManna's verse of the day
     * (which shares it in NIV). If today's is long, a few of their other short ones are tried.
     */
    private fun fetchNiv(): Triple<String, String, String?>? {
        var fallback: Triple<String, String, String?>? = null
        for (k in 0 until 6) {
            val order = if (k == 0) "daily" else "random"
            val v = try { ourManna(order) } catch (e: Exception) { null } ?: continue
            if (fallback == null) fallback = v
            if (v.first.length <= 170) return v
        }
        return fallback
    }

    private fun ourManna(order: String): Triple<String, String, String?>? {
        val c = URL("https://beta.ourmanna.com/api/v1/get?format=json&order=$order").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 10000
            if (c.responseCode !in 200..299) return null
            val d = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONObject("verse").getJSONObject("details")
            val text = d.optString("text").replace(Regex("\\s+"), " ").trim()
            val ref = d.optString("reference").trim()
            if (text.isEmpty() || ref.isEmpty()) return null
            return Triple(text, ref, usfmOf(ref))
        } finally {
            c.disconnect()
        }
    }

    private fun dayNumber(): Int {
        val c = Calendar.getInstance()
        return c.get(Calendar.YEAR) * 400 + c.get(Calendar.DAY_OF_YEAR)
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    /** After a failed attempt (offline), wait before trying again instead of retrying every visit. */
    @Volatile private var lastFail = 0L

    /** Gets today's verse if it isn't saved yet (in the background), then calls [done]. */
    fun refresh(store: Store, done: () -> Unit) {
        val mode = store.verseMode
        if (mode == 0 || busy) return
        val day = dayNumber()
        if (store.verseDay == day && store.verseFor == mode && store.verseText != null) return
        if (System.currentTimeMillis() - lastFail < 20L * 60 * 1000) return
        busy = true
        if (mode == 3) {
            Thread {
                val v = fetchNiv()
                busy = false
                if (v == null) { lastFail = System.currentTimeMillis(); return@Thread }
                main.post {
                    store.verseDay = day
                    store.verseFor = mode
                    store.verseText = v.first
                    store.verseRef = "${v.second} · NIV"
                    store.verseUsfm = v.third
                    done()
                }
            }.start()
            return
        }
        Thread {
            // Walk the list in a scattered order (so neighbouring days aren't the same book) and
            // skip any verse that turns out too long for a quiet line on the home screen.
            var found: Pair<Ref, String>? = null
            for (k in 0 until 6) {
                val ref = verses[Math.floorMod(day * 37 + k * 11, verses.size)]
                val text = try { fetch(ref, translation(mode)) } catch (e: Exception) { null } ?: continue
                if (text.length <= 170) { found = ref to text; break }
            }
            busy = false
            val f = found ?: run { lastFail = System.currentTimeMillis(); return@Thread }
            main.post {
                store.verseDay = day
                store.verseFor = mode
                store.verseText = f.second
                store.verseRef = f.first.label
                store.verseUsfm = f.first.usfm
                done()
            }
        }.start()
    }

    private fun fetch(ref: Ref, translation: String): String? {
        val q = URLEncoder.encode(ref.query, "UTF-8").replace("+", "%20")
        val c = URL("https://bible-api.com/$q?translation=$translation").openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10000
            c.readTimeout = 10000
            if (c.responseCode !in 200..299) return null
            val json = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            return json.optString("text").replace(Regex("\\s+"), " ").trim().ifEmpty { null }
        } finally {
            c.disconnect()
        }
    }
}
