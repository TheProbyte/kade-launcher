package tv.latentdiffusion.launcher

import android.app.Activity
import android.app.ActivityOptions
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.MediaStore
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.widget.FrameLayout
import android.window.OnBackInvokedDispatcher
import java.io.File
import kotlin.math.max

class MainActivity : Activity(), ArcView.Host, SetupView.Actions {

    private lateinit var store: Store
    private lateinit var repo: AppRepo
    private lateinit var arc: ArcView
    private lateinit var sheet: PickerSheet
    private lateinit var setup: SetupView
    private var backdrop: Bitmap? = null
    private val backdropFile by lazy { File(filesDir, "backdrop.jpg") }

    override val prefs: Store get() = store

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
        loadBackdrop()

        val root = FrameLayout(this)
        arc = ArcView(this, this)
        sheet = PickerSheet(this, repo, store)
        setup = SetupView(this, store, this)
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
        arc.clearReveal()
        try { unregisterReceiver(timeReceiver) } catch (e: Exception) { }
    }

    override fun onResume() {
        super.onResume()
        arc.onReturned()
        applyStatusBar()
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
        // Home pressed while already home.
        if (sheet.isOpen) sheet.hide()
        arc.reset()
    }

    override fun onDestroy() {
        getSystemService(LauncherApps::class.java)?.unregisterCallback(appsCallback)
        super.onDestroy()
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
    }

    override fun backdropBitmap(): Bitmap? = backdrop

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

    override fun openApp(app: AppEntry, bounds: Rect) {
        val opts = ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, android.R.anim.fade_out).toBundle()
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
        )
    }

    override fun pickForQuick(index: Int, editing: Boolean) {
        sheet.show(
            mode = if (editing) PickerSheet.Mode.EDIT else PickerSheet.Mode.PICK,
            kickerText = "QUICK APP ${index + 1}",
            color = Retro.INK,
            titleText = if (editing) "Swap or clear" else "One tap opens…",
            onChoose = { app -> store.setQuick(index, app.key); arc.invalidate() },
            onClear = { store.setQuick(index, null); arc.invalidate() },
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

    override fun openSettings() {
        if (!setup.isShowing) setup.show(first = false)
    }

    // ---------------------------------------------------------------- SetupView.Actions

    override fun onDone() {
        arc.applySettings()
        matchWallpaperOnce()
    }

    override fun settingsChanged() {
        Glyph.fullColor = store.fullColorIcons
        applyStatusBar()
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

    companion object {
        private const val REQ_PHOTO = 41
    }
}
