package tv.latentdiffusion.launcher

import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts small secrets with a key that lives in the phone's hardware keystore. */
object Secret {
    private const val ALIAS = "kade_dexcom"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return kg.generateKey()
    }

    fun encrypt(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }

    fun decrypt(blob: String?): String? = try {
        val b = Base64.decode(blob ?: return null, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    } catch (e: Exception) {
        null
    }
}

/**
 * Live glucose from Dexcom Share (the service Dexcom Follow uses), signed in with the sharer's
 * own Dexcom account. US servers, mg/dL. Polls every 5 minutes while the home screen is showing.
 * Unofficial: Dexcom can change it. For glancing only, not for treatment decisions.
 */
class Glucose(private val store: Store, private val onChange: () -> Unit) {

    var value: Int? = null
        private set
    var trend: String = ""
        private set
    /** When the reading was taken (ms since epoch). */
    var takenAt: Long = 0L
        private set
    var lastError: String? = null
        private set

    /** Readings from the last three hours, oldest first: (time ms, mg/dL). */
    @Volatile var history: List<Pair<Long, Int>> = emptyList()
        private set

    val low get() = store.glucoseLow
    val high get() = store.glucoseHigh
    val fresh get() = value != null && System.currentTimeMillis() - takenAt < 15L * 60 * 1000

    /** Urgently low: under 55, or under the low line and still dropping. */
    val urgent: Boolean
        get() {
            val v = value ?: return false
            if (!fresh) return false
            return v < 55 || (v < low && trend in FALLING)
        }

    /** What the home screen shows: "142 →", plus how old it is once it's stale ("142 →  40m ago", "142 →  8h ago"). */
    fun label(stale: Boolean, ageMin: Int): String {
        val v = value ?: return "– –"
        val base = "$v ${arrow(trend)}".trim()
        return if (stale) "$base  ${age(ageMin)} ago" else base
    }

    private fun age(min: Int): String = when {
        min < 60 -> "${min}m"
        min < 48 * 60 -> "${min / 60}h"
        else -> "${min / (24 * 60)}d"
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: String? = null
    private var running = false
    @Volatile private var busy = false
    private val loop = Runnable { refresh() }
    /** Dexcom rejected the login: stop asking (repeated failures can lock the account) until it's re-entered. */
    @Volatile var authFailed = false
        private set
    private var failures = 0

    /**
     * The sensor sends a reading every 5 minutes; ask just after the next one should land
     * instead of on a fixed clock, so the number is never up to 5 minutes behind.
     */
    private fun scheduleNext() {
        main.removeCallbacks(loop)
        if (!running || authFailed) return
        val now = System.currentTimeMillis()
        if (failures > 0) {
            // Offline or Dexcom down: back off (2, 4, 8… up to 15 minutes) instead of hammering it.
            main.postDelayed(loop, minOf(15L * 60 * 1000, 60_000L shl minOf(failures, 4)))
            return
        }
        val wait = if (takenAt <= 0L) 5L * 60 * 1000 else {
            var next = takenAt + 5L * 60 * 1000 + 20_000L
            while (next - now < 15_000L) next += 5L * 60 * 1000
            // A reading that's late keeps us checking each minute until it shows up, then we line up again.
            if (now - takenAt > 6L * 60 * 1000) minOf(next - now, 60_000L) else next - now
        }
        main.postDelayed(loop, wait.coerceIn(15_000L, 6L * 60 * 1000))
    }

    val enabled get() = store.dexcomUser != null && store.dexcomPass != null

    fun start() {
        if (running || authFailed) return
        running = true
        main.removeCallbacks(loop)
        // Coming back to the home screen: fetch now only if a newer reading is probably waiting.
        if (System.currentTimeMillis() - takenAt > 5L * 60 * 1000 + 20_000L || value == null) main.post(loop) else scheduleNext()
    }

    fun stop() {
        running = false
        main.removeCallbacks(loop)
    }

    /** A new login was entered: allowed to try again. */
    fun credentialsChanged() {
        authFailed = false
        failures = 0
        session = null
    }

    fun signOut() {
        store.dexcomUser = null
        store.dexcomPass = null
        session = null
        value = null
        lastError = null
        onChange()
    }

    /** Fetches now (in the background). [report] hears a short status when given. */
    fun refresh(report: ((String) -> Unit)? = null) {
        if (!enabled || busy || authFailed) return
        busy = true
        Thread {
            val msg = try {
                fetch()
                lastError = null
                failures = 0
                val v = value
                if (v == null) "Signed in to Dexcom, but there's no reading from the last 24 hours. Check that Share is on in her Dexcom app."
                else "Connected: $v mg/dL ${arrow(trend)}"
            } catch (e: Exception) {
                lastError = e.message ?: "couldn't reach Dexcom"
                failures++
                if ((lastError ?: "").startsWith("wrong")) {
                    authFailed = true
                    "Dexcom didn't accept that login. Try her Dexcom username instead of her email (or the other way round); " +
                        "a phone number needs +1 in front. Share must be on with at least one follower."
                } else {
                    "Dexcom: $lastError"
                }
            } finally {
                busy = false
            }
            main.post {
                onChange()
                report?.invoke(msg)
                scheduleNext()
            }
        }.start()
    }

    private fun fetch() {
        if (session == null) login()
        try {
            readLatest()
        } catch (e: SessionExpired) {
            login()
            readLatest()
        }
    }

    private class SessionExpired : Exception()

    private fun login() {
        val user = store.dexcomUser ?: throw IllegalStateException("not signed in")
        val pass = Secret.decrypt(store.dexcomPass) ?: throw IllegalStateException("password unreadable, sign in again")
        val accountId = unquote(post("General/AuthenticatePublisherAccount", JSONObject()
            .put("accountName", user).put("password", pass).put("applicationId", APP_ID).toString()))
        val s = unquote(post("General/LoginPublisherAccountById", JSONObject()
            .put("accountId", accountId).put("password", pass).put("applicationId", APP_ID).toString()))
        if (s.isBlank() || s == NULL_ID) throw IllegalStateException("sign-in failed")
        session = s
    }

    private fun read(minutes: Int, count: Int): JSONArray {
        val q = "?sessionId=" + URLEncoder.encode(session, "UTF-8") + "&minutes=$minutes&maxCount=$count"
        val body = try {
            post("Publisher/ReadPublisherLatestGlucoseValues$q", "{}")
        } catch (e: IllegalStateException) {
            if ((e.message ?: "").contains("Session", ignoreCase = true)) throw SessionExpired() else throw e
        }
        return JSONArray(body)
    }

    private fun timeOf(r: JSONObject) = Regex("\\d+").find(r.optString("WT"))?.value?.toLongOrNull() ?: System.currentTimeMillis()

    private fun readLatest() {
        // The last three hours in one go: the newest is the number on screen, the rest feed the graph.
        var arr = read(180, 40)
        val points = ArrayList<Pair<Long, Int>>()
        for (k in 0 until arr.length()) {
            val r = arr.getJSONObject(k)
            points.add(timeOf(r) to r.optInt("Value"))
        }
        history = points.sortedBy { it.first }
        if (arr.length() == 0) arr = read(1440, 1)
        if (arr.length() == 0) { value = null; return }
        val r = arr.getJSONObject(0)
        value = r.getInt("Value")
        trend = r.opt("Trend")?.toString() ?: ""
        takenAt = timeOf(r)
    }

    private fun post(path: String, json: String): String {
        val c = URL("$BASE/$path").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15000
            c.readTimeout = 15000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", "KadeLauncher")
            c.outputStream.use { it.write(json.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val codeName = try { JSONObject(text).optString("Code") } catch (e: Exception) { "" }
                throw IllegalStateException(when {
                    codeName.contains("Session") -> "Session expired"
                    codeName.contains("Password") || codeName.contains("AccountNotFound") -> "wrong username or password ($codeName)"
                    codeName.isNotEmpty() -> codeName + (try { ": " + JSONObject(text).optString("Message") } catch (e: Exception) { "" })
                    else -> "HTTP $code"
                })
            }
            return text
        } finally {
            c.disconnect()
        }
    }

    private fun unquote(s: String) = s.trim().trim('"')

    companion object {
        private const val BASE = "https://share2.dexcom.com/ShareWebServices/Services"
        private const val APP_ID = "d89443d2-327c-4a6f-89e5-496bbb0317db"
        private const val NULL_ID = "00000000-0000-0000-0000-000000000000"
        private val FALLING = setOf("SingleDown", "DoubleDown", "6", "7")

        fun arrow(trend: String): String = when (trend) {
            "DoubleUp", "1" -> "⇈"
            "SingleUp", "2" -> "↑"
            "FortyFiveUp", "3" -> "↗"
            "Flat", "4" -> "→"
            "FortyFiveDown", "5" -> "↘"
            "SingleDown", "6" -> "↓"
            "DoubleDown", "7" -> "⇊"
            else -> ""
        }
    }
}
