package tv.latentdiffusion.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.view.ViewGroup
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher

class MainActivity : Activity(), ArcView.Host {

    private lateinit var store: Store
    private lateinit var repo: AppRepo
    private lateinit var arc: ArcView
    private lateinit var sheet: PickerSheet
    private lateinit var setup: SetupView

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
        Fonts.init(this)
        window.setDecorFitsSystemWindows(false)

        store = Store(this)
        Glyph.fullColor = store.fullColorIcons
        repo = AppRepo(this)
        repo.reload()

        val root = FrameLayout(this)
        arc = ArcView(this, this)
        sheet = PickerSheet(this, repo)
        setup = SetupView(
            this, store,
            onDone = { arc.invalidate(); matchWallpaperOnce() },
            onCheckUpdates = { report -> Updater.check(this, force = true, report = report) },
            onMatchWallpaper = { report ->
                Updater.matchWallpaper(this) { ok ->
                    if (ok) store.wallpaperMatched = true
                    report(if (ok) "Home wallpaper matched." else "Couldn't set the wallpaper.")
                }
            },
            onMoveDot = { arc.startPlacing() },
            onIconsChanged = { Glyph.fullColor = store.fullColorIcons; arc.invalidate() },
        )
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        root.addView(arc, FrameLayout.LayoutParams(match, match))
        root.addView(sheet, FrameLayout.LayoutParams(match, match))
        root.addView(setup, FrameLayout.LayoutParams(match, match))
        setContentView(root)

        if (!store.setupDone) setup.show(first = true)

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
        arc.invalidate()
    }

    override fun onStop() {
        super.onStop()
        try { unregisterReceiver(timeReceiver) } catch (e: Exception) { }
    }

    override fun onResume() {
        super.onResume()
        arc.onReturned()
        if (store.setupDone) {
            matchWallpaperOnce()
            Updater.check(this, force = false)
        }
    }

    /** Going home briefly shows the system wallpaper; make it the launcher's own background color (home screen only). */
    private fun matchWallpaperOnce() {
        if (store.wallpaperMatched) return
        store.wallpaperMatched = true
        Updater.matchWallpaper(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Home pressed while already home.
        if (sheet.isOpen) sheet.hide()
        arc.reset()
    }

    override fun onDestroy() {
        getSystemService(LauncherApps::class.java)?.unregisterCallback(appsCallback)
        super.onDestroy()
    }

    private fun refreshApps() {
        repo.reload()
        sheet.refresh()
        arc.invalidate()
    }

    // ---------------------------------------------------------------- ArcView.Host

    override fun slotApp(ring: Int, slot: Int): AppEntry? = repo.get(store.slot(ring, slot))

    override fun ringName(ring: Int): String = store.name(ring)

    override fun anySlotFilled(): Boolean = store.anySlotFilled()

    override fun openApp(app: AppEntry, bounds: Rect) {
        val opts = ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, android.R.anim.fade_out).toBundle()
        repo.launch(app, bounds, opts)
    }

    override fun pickForSlot(ring: Int, slot: Int, editing: Boolean) {
        val kicker = "${store.name(ring).uppercase()} · SLOT ${slot + 1}"
        sheet.show(
            mode = if (editing) PickerSheet.Mode.EDIT else PickerSheet.Mode.PICK,
            kickerText = kicker,
            color = Retro.RING[ring],
            titleText = if (editing) "Swap or clear" else "What goes here?",
            onChoose = { app -> store.setSlot(ring, slot, app.key); arc.invalidate() },
            onClear = { store.setSlot(ring, slot, null); arc.invalidate() },
        )
    }

    override fun openSearch() {
        sheet.show(
            mode = PickerSheet.Mode.SEARCH,
            kickerText = "SEARCH",
            color = Retro.RING[1],
            titleText = "Find an app",
            onChoose = { app -> openApp(app, Rect()) },
        )
    }

    override fun editRings() {
        if (!setup.isShowing) setup.show(first = false)
    }

    override fun anchorRight(): Boolean = store.anchorRight

    override fun anchorY(): Float = store.anchorY

    override fun saveAnchor(right: Boolean, y: Float) {
        store.anchorRight = right
        store.anchorY = y
    }
}
