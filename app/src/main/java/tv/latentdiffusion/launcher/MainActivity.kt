package tv.latentdiffusion.launcher

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import java.io.File
import kotlin.math.max

class MainActivity : Activity(), ArcView.Host, SetupView.Actions {

    private lateinit var store: Store
    private lateinit var repo: AppRepo
    private lateinit var arc: ArcView
    private lateinit var sheet: PickerSheet
    private lateinit var setup: SetupView
    private lateinit var glanceImpl: Glance
    private lateinit var glucoseImpl: Glucose
    private var backdrop: Bitmap? = null
    @Volatile private var backdropBlur: Bitmap? = null
    private val backdropFile by lazy { File(filesDir, "backdrop.jpg") }

    override val prefs: Store get() = store
    override val glance: Glance get() = glanceImpl
    override val glucose: Glucose get() = glucoseImpl

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = arc.invalidate()
    }

    private val appsCallback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String?, user: UserHandle?) = refreshApps()
        override fun onPackageAdded(packageName: String?, user: UserHandle?) = refreshApps()
        override fun onPackageChanged(packageName: String?, user: UserHandle?) = refreshApps()
        override fun onPackagesAvailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = refreshApps()
        override fun onPackagesUnavailable(packageNames: Array<out String>?, user: UserHandle?, replacing: Boolean) = refreshApps()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        Fonts.init(this, store.appFont)
        window.setDecorFitsSystemWindows(false)

        Glyph.style = store.iconStyle; Glyph.tintRing = store.iconTint; Glyph.overrides = store.iconOverrides()
        repo = AppRepo(this)
        repo.reload()
        loadBackdrop()
        glanceImpl = Glance(this, store) { if (::arc.isInitialized) arc.invalidate() }
        glucoseImpl = Glucose(store) { if (::arc.isInitialized) arc.invalidate() }

        val root = FrameLayout(this)
        arc = ArcView(this, this)
        sheet = PickerSheet(this, repo, store)
        sheet.glassSource = {
            val p = backdrop
            val b = backdropBlur
            if (store.backdrop == 2 && p != null && b != null) p to b else null
        }
        setup = SetupView(this, store, this)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(arc, FrameLayout.LayoutParams(match, match))
        root.addView(setup, FrameLayout.LayoutParams(match, match))
        root.addView(sheet, FrameLayout.LayoutParams(match, match))
        setContentView(root)

        if (!store.setupDone) setup.show(first = true)
        else if (reopenSettings) { reopenSettings = false; setup.show(first = false) }

        getSystemService(LauncherApps::class.java)?.registerCallback(appsCallback, Handler(Looper.getMainLooper()))

        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            when {
                sheet.isOpen -> sheet.hide()
                setup.isShowing && store.setupDone -> setup.hide()
                else -> arc.reset()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }, Context.RECEIVER_NOT_EXPORTED)
        glanceImpl.start()
        if (glucoseImpl.enabled) glucoseImpl.start()
        arc.invalidate()
    }

    override fun onStop() {
        super.onStop()
        arc.clearReveal()
        glanceImpl.stop()
        glucoseImpl.stop()
        try { unregisterReceiver(timeReceiver) } catch (e: Exception) { }
    }

    override fun onResume() {
        super.onResume()
        arc.onReturned()
        applyStatusBar()
        glanceImpl.startMedia()
        glanceImpl.refreshWeather(false)
        if (setup.isShowing) setup.refreshAll()
        if (store.setupDone) {
            matchWallpaperOnce()
            Updater.check(this, force = false)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyStatusBar()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed (or swiped) while already home: close whatever is open.
        if (sheet.isOpen) sheet.hide()
        if (setup.isShowing && store.setupDone) setup.hide()
        arc.reset()
    }

    override fun onDestroy() {
        getSystemService(LauncherApps::class.java)?.unregisterCallback(appsCallback)
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val granted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            REQ_LOCATION -> {
                if (granted) glanceImpl.refreshWeather(true)
                setup.setStatus(if (granted) "Weather is on." else "Weather needs location to know where you are.")
            }
            PickerSheet.REQ_CONTACTS -> {
                if (!granted) store.contactsDeclined = true
                sheet.refresh()
            }
        }
    }

    private fun applyStatusBar() {
        val c = window.insetsController ?: return
        if (store.hideStatusBar) {
            c.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsets.Type.statusBars())
        } else {
            c.show(WindowInsets.Type.statusBars())
        }
    }

    private fun refreshApps() {
        repo.reload()
        sheet.refresh()
        arc.invalidate()
    }

    private fun startSafely(i: Intent): Boolean = try {
        startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        false
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    /** Going home briefly shows the system wallpaper; make it the launcher's own color (home screen only). */
    private fun matchWallpaperOnce() {
        if (store.wallpaperMatched) return
        store.wallpaperMatched = true
        Updater.matchWallpaper(this)
    }

    // ---------------------------------------------------------------- backdrop photo

    private fun loadBackdrop() {
        backdrop = if (backdropFile.exists()) {
            try { BitmapFactory.decodeFile(backdropFile.absolutePath) } catch (e: Exception) { null }
        } else {
            null
        }
        backdropBlur = null
        val src = backdrop ?: return
        Thread {
            val b = Blur.make(src)
            runOnUiThread {
                if (backdrop === src) {
                    backdropBlur = b
                    if (::arc.isInitialized) arc.invalidate()
                }
            }
        }.start()
    }

    override fun backdropBitmap(): Bitmap? = backdrop

    override fun backdropBlurred(): Bitmap? = backdropBlur

    override fun pickPhoto() {
        try {
            startActivityForResult(Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), REQ_PHOTO)
        } catch (e: Exception) {
            setup.setStatus("Couldn't open the photo picker.")
        }
    }

    @Deprecated("Activity result API is fine for a single photo pick")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PHOTO) return
        val uri: Uri = data?.data ?: return
        Thread {
            val ok = try {
                val dm = resources.displayMetrics
                val target = max(dm.widthPixels, dm.heightPixels)
                val src = ImageDecoder.createSource(contentResolver, uri)
                val bmp = ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                    val big = max(info.size.width, info.size.height)
                    if (big > target) {
                        val s = target.toFloat() / big
                        decoder.setTargetSize((info.size.width * s).toInt(), (info.size.height * s).toInt())
                    }
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
                backdropFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                true
            } catch (e: Exception) {
                false
            }
            runOnUiThread {
                if (ok) {
                    loadBackdrop()
                    store.backdrop = 2
                    setup.setStatus("Backdrop photo set.")
                } else {
                    setup.setStatus("Couldn't use that photo.")
                }
                arc.invalidate()
            }
        }.start()
    }

    // ---------------------------------------------------------------- ArcView.Host

    override fun slotApp(ring: Int, slot: Int): AppEntry? = repo.get(store.slot(ring, slot))

    override fun quickApp(index: Int): AppEntry? = repo.get(store.quick(index))

    override fun slotFolder(ring: Int, slot: Int): ArcView.FolderInfo? {
        val id = store.folderId(ring, slot) ?: return null
        return ArcView.FolderInfo(id, store.folderName(id), store.folderApps(id).mapNotNull { repo.get(it) })
    }

    override fun editFolder(ring: Int, slot: Int) {
        val id = store.folderId(ring, slot) ?: return
        sheet.showFolder(
            name = store.folderName(id),
            keys = store.folderApps(id),
            color = Retro.RING[ring],
            onSave = { name, keys ->
                store.setFolderName(id, name)
                store.setFolderApps(id, keys)
                arc.invalidate()
            },
            onRemove = { store.setSlot(ring, slot, null); arc.invalidate() },
        )
    }

    override fun openApp(app: AppEntry, bounds: Rect) {
        store.pushRecent(app.key)
        val opts = when (store.openAnim) {
            3 -> if (bounds.isEmpty) ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, 0)
                 else ActivityOptions.makeScaleUpAnimation(arc, bounds.left, bounds.top, bounds.width(), bounds.height())
            4 -> ActivityOptions.makeCustomAnimation(this, 0, 0)
            2 -> ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, 0)
            else -> ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, android.R.anim.fade_out)
        }.toBundle()
        repo.launch(app, bounds, opts)
    }

    override fun pickForSlot(ring: Int, slot: Int, editing: Boolean) {
        sheet.show(
            mode = if (editing) PickerSheet.Mode.EDIT else PickerSheet.Mode.PICK,
            kickerText = "${store.name(ring).uppercase()} · SLOT ${slot + 1}",
            color = Retro.RING[ring],
            titleText = if (editing) "Swap or clear" else "What goes here?",
            onChoose = { app -> store.setSlot(ring, slot, app.key); arc.invalidate() },
            onClear = { store.setSlot(ring, slot, null); arc.invalidate() },
            currentKey = if (editing) store.slot(ring, slot) else null,
            onIconChanged = { Glyph.overrides = store.iconOverrides(); arc.invalidate() },
            onMakeFolder = {
                store.newFolder(ring, slot)
                arc.invalidate()
                editFolder(ring, slot)
            },
        )
    }

    override fun pickForQuick(index: Int, editing: Boolean) {
        sheet.show(
            mode = if (editing) PickerSheet.Mode.EDIT else PickerSheet.Mode.PICK,
            kickerText = "QUICK SET ${index / 5 + 1} · APP ${index % 5 + 1}",
            color = Retro.INK,
            titleText = if (editing) "Swap or clear" else "One tap opens…",
            onChoose = { app -> store.setQuick(index, app.key); arc.invalidate() },
            onClear = { store.setQuick(index, null); arc.invalidate() },
            currentKey = if (editing) store.quick(index) else null,
            onIconChanged = { Glyph.overrides = store.iconOverrides(); arc.invalidate() },
        )
    }

    override fun openSearch() {
        sheet.show(
            mode = PickerSheet.Mode.SEARCH,
            kickerText = "SEARCH",
            color = Retro.RING[1],
            titleText = "Find anything",
            onChoose = { app -> openApp(app, Rect()) },
        )
    }

    override fun openSettings() {
        if (!setup.isShowing) setup.show(first = false)
    }

    override fun expandShade() {
        if (!SystemUi.expandNotifications(this)) {
            toast("To pull down notifications, turn on Kade Launcher in Settings → Accessibility.")
        }
    }

    override fun lockScreen() {
        if (!LockService.lock()) {
            toast("Double-tap to lock needs Kade Launcher turned on in Settings → Accessibility.")
        }
    }

    override fun openClock() {
        if (!startSafely(Intent(AlarmClock.ACTION_SHOW_ALARMS))) toast("No clock app found.")
    }

    override fun openCalendar() {
        val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time")
        ContentUris.appendId(uri, System.currentTimeMillis())
        if (!startSafely(Intent(Intent.ACTION_VIEW).setData(uri.build()))) toast("No calendar app found.")
    }

    override fun openWeather() {
        val app = repo.get(store.weatherApp)
        if (app != null) openApp(app, Rect()) else pickWeatherApp()
    }

    override fun openGlucoseApp() {
        val dex = repo.apps.filter { it.component.packageName.startsWith("com.dexcom") }
        val app = dex.firstOrNull { it.component.packageName.contains("follow") } ?: dex.firstOrNull()
        if (app != null) openApp(app, Rect()) else toast("Install Dexcom Follow to open it from here.")
    }

    override fun glucoseOn(): Boolean = glucoseImpl.enabled

    override fun glucoseState(): String = when {
        !glucoseImpl.enabled -> "Off"
        glucoseImpl.lastError != null -> "Needs attention"
        glucoseImpl.value == null -> "Connecting"
        else -> "On"
    }

    override fun setupGlucose(report: (String) -> Unit) {
        val theme = android.R.style.Theme_DeviceDefault_Dialog_Alert
        if (glucoseImpl.enabled) {
            android.app.AlertDialog.Builder(this, theme)
                .setTitle("Dexcom glucose")
                .setMessage("Signed in as ${store.dexcomUser}." + (glucoseImpl.lastError?.let { "\n\nLast problem: $it" } ?: ""))
                .setPositiveButton("Refresh now") { _, _ -> glucoseImpl.refresh { m -> report(m); toast(m) } }
                .setNegativeButton("Sign out") { _, _ ->
                    glucoseImpl.stop()
                    glucoseImpl.signOut()
                    report("Glucose is off and the login was removed.")
                }
                .setNeutralButton("Close", null)
                .show()
            return
        }
        val dd = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dd).toInt(), (8 * dd).toInt(), (24 * dd).toInt(), 0)
        }
        val user = android.widget.EditText(this).apply {
            hint = "Her Dexcom username, email or phone"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        val pass = android.widget.EditText(this).apply {
            hint = "Her Dexcom password"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(user)
        box.addView(pass)
        android.app.AlertDialog.Builder(this, theme)
            .setTitle("Show glucose on home")
            .setMessage("Uses Dexcom Share with the account of the person wearing the sensor (Share must be on in her Dexcom app). " +
                "The password is encrypted on this phone. Unofficial and for glancing only; use her Dexcom app or meter for decisions.")
            .setView(box)
            .setPositiveButton("Connect") { _, _ ->
                val u = user.text.toString().trim()
                val pw = pass.text.toString()
                if (u.isEmpty() || pw.isEmpty()) { report("Enter both the username and password."); return@setPositiveButton }
                store.dexcomUser = u
                store.dexcomPass = Secret.encrypt(pw)
                report("Connecting to Dexcom…")
                glucoseImpl.refresh { msg ->
                    report(msg)
                    toast(msg)
                    glucoseImpl.start()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    override fun openPlayer() {
        glanceImpl.openPlayer()
    }

    override fun openAppInfo(app: AppEntry) {
        startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.component.packageName)))
    }

    override fun clearQuick(index: Int) {
        store.setQuick(index, null)
        arc.invalidate()
    }

    override fun clearSlot(ring: Int, slot: Int) {
        store.setSlot(ring, slot, null)
        arc.invalidate()
    }

    override fun iconStyleLabel(app: AppEntry): String {
        val ov = store.iconOverride(app.key)
        return if (ov < 0) "Auto" else Glyph.styleNames[ov.coerceIn(0, 3)]
    }

    override fun cycleIconStyle(app: AppEntry): String {
        val next = store.iconOverride(app.key) + 1
        store.setIconOverride(app.key, if (next > 3) -1 else next)
        Glyph.overrides = store.iconOverrides()
        arc.invalidate()
        return iconStyleLabel(app)
    }

    // ---------------------------------------------------------------- SetupView.Actions

    override fun onDone() {
        arc.applySettings()
        matchWallpaperOnce()
    }

    override fun settingsChanged() {
        Glyph.style = store.iconStyle; Glyph.tintRing = store.iconTint; Glyph.overrides = store.iconOverrides()
        applyStatusBar()
        if (!store.showMusic) glanceImpl.stopMedia() else glanceImpl.startMedia()
        glanceImpl.refreshWeather(false)
        arc.applySettings()
    }

    override fun checkUpdates(report: (String) -> Unit) = Updater.check(this, force = true, report = report)

    override fun matchWallpaper(report: (String) -> Unit) {
        Updater.matchWallpaper(this) { ok ->
            if (ok) store.wallpaperMatched = true
            report(if (ok) "Home wallpaper matched." else "Couldn't set the wallpaper.")
        }
    }

    override fun moveDot() = arc.startPlacing()

    override fun openHidden() {
        sheet.show(
            mode = PickerSheet.Mode.HIDDEN,
            kickerText = "HIDDEN",
            color = Retro.RING[1],
            titleText = "Hidden apps",
            onChoose = { },
        )
    }

    override fun pickWeatherApp() {
        sheet.show(
            mode = PickerSheet.Mode.PICK,
            kickerText = "WEATHER",
            color = Retro.RING[2],
            titleText = "Which app shows weather?",
            onChoose = { app ->
                store.weatherApp = app.key
                if (setup.isShowing) setup.refreshAll()
            },
        )
    }

    override fun requestWeather(report: (String) -> Unit) {
        if (!glanceImpl.hasLocation()) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            report("Allow approximate location so the weather knows where you are.")
        } else {
            glanceImpl.refreshWeather(true)
            report("Weather is on.")
        }
    }

    override fun requestMusic(report: (String) -> Unit) {
        if (glanceImpl.hasMediaAccess()) {
            glanceImpl.startMedia()
            report("Now playing is on.")
            return
        }
        startSafely(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        report("Turn on Kade Launcher under Notification access. If it's greyed out: Settings → Apps → Kade Launcher → ⋮ → Allow restricted settings, then try again.")
    }

    override fun requestLock(report: (String) -> Unit) {
        if (LockService.isEnabled(this)) {
            report("Double-tap to lock is on.")
            return
        }
        startSafely(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        report("Open Downloaded apps → Kade Launcher and turn it on. If it's greyed out: Settings → Apps → Kade Launcher → ⋮ → Allow restricted settings, then try again.")
    }

    override fun appFontChanged() {
        Fonts.init(this, store.appFont)
        reopenSettings = true
        recreate()
    }

    override fun appLabel(key: String?): String? = repo.get(key)?.label

    override fun lockReady(): Boolean = LockService.isEnabled(this)

    override fun musicReady(): Boolean = glanceImpl.hasMediaAccess()

    override fun weatherReady(): Boolean = glanceImpl.hasLocation()

    override fun fillRings(report: (String) -> Unit) {
        val ops = getSystemService(AppOpsManager::class.java)
        val mode = ops?.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
        if (mode != AppOpsManager.MODE_ALLOWED) {
            startSafely(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            report("Allow usage access for Kade Launcher, then come back and tap Fill again.")
            return
        }
        val usm = getSystemService(UsageStatsManager::class.java)
        val end = System.currentTimeMillis()
        val stats = usm?.queryAndAggregateUsageStats(end - 30L * 24 * 3600 * 1000, end) ?: emptyMap()
        val placed = store.placedKeys()
        val hidden = store.hidden
        val ranked = repo.apps
            .filter { it.key !in placed && it.key !in hidden }
            .map { it to (stats[it.component.packageName]?.totalTimeInForeground ?: 0L) }
            .filter { it.second > 60_000L }
            .sortedByDescending { it.second }
            .map { it.first }
            .distinctBy { it.component.packageName }
        var next = 0
        var filled = 0
        for (q in 0 until store.quickCount) {
            if (store.quick(q) == null && next < ranked.size) { store.setQuick(q, ranked[next++].key); filled++ }
        }
        for (r in 0 until store.ringCount) for (j in 0 until store.slotCount) {
            if (store.slot(r, j) == null && next < ranked.size) { store.setSlot(r, j, ranked[next++].key); filled++ }
        }
        arc.invalidate()
        report(if (filled == 0) "Nothing to fill: every slot is taken, or there's no usage history yet." else "Filled $filled empty slots with your most-used apps. Hold any to swap.")
    }

    companion object {
        /** Set before recreating for a font change, so Settings comes back open. */
        private var reopenSettings = false
        private const val REQ_PHOTO = 41
        private const val REQ_LOCATION = 43
    }
}
