package tv.latentdiffusion.launcher

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.accessibility.AccessibilityEvent

/**
 * Lets the launcher lock the screen (double-tap) and pull down notifications.
 * Turned on by you in Settings → Accessibility → Kade Launcher.
 */
class LockService : AccessibilityService() {
    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        @Volatile var instance: LockService? = null

        fun lock(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) ?: false
        fun notifications(): Boolean = instance?.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS) ?: false

        fun isEnabled(ctx: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(ctx, LockService::class.java).flattenToString()
            return enabled.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }
}

/** Exists only so the launcher may read what's playing (Settings → Notification access). */
class MediaListener : NotificationListenerService()

object SystemUi {
    /** Pulls down the notification shade. Tries the status bar directly, then the accessibility service. */
    fun expandNotifications(ctx: Context): Boolean {
        // The accessibility action is the reliable one; the status-bar call is often silently ignored.
        if (LockService.notifications()) return true
        try {
            val sb = ctx.getSystemService("statusbar")
            val m = Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel")
            m.invoke(sb)
            return true
        } catch (e: Throwable) {
            // fall through
        }
        return LockService.notifications()
    }
}

/** Tiny calculator for search: + - * / % ^ and parentheses. Returns null if it isn't math. */
object Calc {
    fun eval(input: String): Double? {
        val s = input.replace('×', '*').replace('x', '*').replace('÷', '/').replace(" ", "")
        if (s.isEmpty() || s.none { it in "+-*/%^" } || s.any { it !in "0123456789.+-*/%^()" }) return null
        return try {
            val p = Parser(s)
            val v = p.expr()
            if (p.i != s.length || v.isNaN() || v.isInfinite()) null else v
        } catch (e: Exception) {
            null
        }
    }

    fun format(v: Double): String =
        if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString()
        else String.format(java.util.Locale.US, "%.6f", v).trimEnd('0').trimEnd('.')

    private class Parser(val s: String) {
        var i = 0
        fun expr(): Double {
            var v = term()
            while (i < s.length && (s[i] == '+' || s[i] == '-')) {
                val op = s[i++]
                val r = term()
                v = if (op == '+') v + r else v - r
            }
            return v
        }
        fun term(): Double {
            var v = power()
            while (i < s.length && (s[i] == '*' || s[i] == '/' || s[i] == '%')) {
                val op = s[i++]
                val r = power()
                v = when (op) { '*' -> v * r; '/' -> v / r; else -> v % r }
            }
            return v
        }
        fun power(): Double {
            val b = unary()
            if (i < s.length && s[i] == '^') { i++; return Math.pow(b, power()) }
            return b
        }
        fun unary(): Double {
            if (i < s.length && s[i] == '-') { i++; return -unary() }
            if (i < s.length && s[i] == '+') { i++; return unary() }
            return atom()
        }
        fun atom(): Double {
            if (i < s.length && s[i] == '(') {
                i++
                val v = expr()
                if (i < s.length && s[i] == ')') i++ else throw IllegalStateException()
                return v
            }
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
            if (start == i) throw IllegalStateException()
            return s.substring(start, i).toDouble()
        }
    }
}
