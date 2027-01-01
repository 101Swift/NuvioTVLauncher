package io.github.swift101.home

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.Toast

/**
 * The home screen: one large main tile (Nuvio One by default), five pinned apps, "All apps",
 * and two buttons for Fire TV Settings and Amazon's own home screen.
 *
 * Remote: OK opens a tile. Menu (or holding OK) shows a tile's options. Back does nothing on the
 * home screen, so the launcher cannot be left by accident; "Fire TV home" is the way out.
 */
class HomeActivity : Activity() {

    companion object {
        /** True while the home screen is on screen. Read by [HomeService]. */
        @Volatile
        var visible = false
            private set

        private const val AUTO_OPEN_DELAY_MS = 600L
        private const val SETTINGS_GRACE_MS = 6_000L
        private const val ALL_APPS_COLUMNS = 5

        private const val KIND_MAIN = 0
        private const val KIND_PINNED = 1
        private const val KIND_OTHER = 2
    }

    private class TileTag(val kind: Int, val pkg: String?)

    private val handler = Handler(Looper.getMainLooper())
    private var density = 1f

    private lateinit var homeView: LinearLayout
    private lateinit var mainSlot: FrameLayout
    private lateinit var rowTop: LinearLayout
    private lateinit var rowBottom: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var settingsButton: View
    private lateinit var fireTvHomeButton: View
    private lateinit var allAppsView: LinearLayout
    private lateinit var allGrid: GridView
    private val adapter = AppAdapter()

    private var apps: List<AppEntry> = emptyList()
    private var byPackage: Map<String, AppEntry> = emptyMap()
    private var mainPackage: String? = null
    private var pinned: List<String> = emptyList()
    private var shownSignature = ""

    private val statusTask = Runnable { updateStatus() }

    // ---- Lifecycle -------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        buildUi()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        showHome()
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        visible = true
        ServiceGuard.ensure(this)
        HomeService.onHomeShown()
        refresh()
        // The service takes a moment to connect after it has been switched back on.
        handler.removeCallbacks(statusTask)
        handler.postDelayed(statusTask, 1500)
        // First run: offer the one time setup, once per visit.
        if (!ServiceGuard.canWrite(this) && !setupOffered) {
            setupOffered = true
            showSetup()
        }
    }

    // ---- One time setup --------------------------------------------------------------------

    private var setupOffered = false
    private var setupRunning = false

    private fun dialog(): AlertDialog.Builder = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)

    private fun showSetup() {
        if (ServiceGuard.canWrite(this) || setupRunning || isFinishing) return
        dialog()
            .setTitle(R.string.setup_title)
            .setMessage(R.string.setup_message)
            .setPositiveButton(R.string.setup_go) { _, _ -> runSetup() }
            .setNeutralButton(R.string.setup_open_settings) { _, _ -> openSettings() }
            .setNegativeButton(R.string.setup_later, null)
            .show()
    }

    private fun runSetup() {
        if (setupRunning) return
        setupRunning = true
        val working = dialog().setTitle(R.string.setup_title).setMessage(R.string.setup_working).setCancelable(false).show()
        Thread {
            val result = SelfSetup.run(applicationContext)
            runOnUiThread {
                setupRunning = false
                try {
                    working.dismiss()
                } catch (_: Throwable) {
                }
                if (isFinishing) return@runOnUiThread
                if (result == SelfSetup.Result.DONE) {
                    ServiceGuard.ensure(this)
                    handler.postDelayed(statusTask, 1500)
                }
                val message = when (result) {
                    SelfSetup.Result.DONE -> R.string.setup_done
                    SelfSetup.Result.ADB_OFF -> R.string.setup_adb_off
                    SelfSetup.Result.NOT_ALLOWED -> R.string.setup_not_allowed
                    SelfSetup.Result.FAILED -> R.string.setup_failed
                }
                val shown = dialog().setTitle(R.string.setup_title).setMessage(message).setPositiveButton(android.R.string.ok, null)
                if (result == SelfSetup.Result.ADB_OFF) shown.setNeutralButton(R.string.setup_open_settings) { _, _ -> openSettings() }
                shown.show()
            }
        }.start()
    }

    override fun onPause() {
        visible = false
        handler.removeCallbacks(statusTask)
        super.onPause()
    }

    /** Opened by [HomeService] right after the stick starts: go straight into the main app, if that is switched on. */
    private fun handleIntent(intent: Intent?) {
        if (intent == null || !intent.getBooleanExtra(HomeService.EXTRA_BOOT, false)) return
        intent.removeExtra(HomeService.EXTRA_BOOT)
        if (!Prefs.autoOpen(this)) return
        handler.postDelayed({
            if (visible) mainPackage?.let { byPackage[it] }?.let { launch(it) }
        }, AUTO_OPEN_DELAY_MS)
    }

    // ---- Remote keys -----------------------------------------------------------------------

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (allAppsView.visibility == View.VISIBLE) {
                (allGrid.selectedItem as? AppEntry)?.let { showAllAppsOptions(it) }
            } else {
                (currentFocus?.tag as? TileTag)?.let { showTileOptions(it) }
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (allAppsView.visibility == View.VISIBLE) {
            showHome()
        } else if (!Prefs.homeButton(this)) {
            // Not acting as the home screen: Back leaves, like any other app.
            moveTaskToBack(true)
        }
        // As the home screen, Back does nothing: a launcher has nowhere to go back to.
    }

    // ---- Building the screen ---------------------------------------------------------------

    private fun dp(value: Int): Int = (value * density).toInt()

    private fun label(text: CharSequence, sizeSp: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

    private fun buildUi() {
        val root = FrameLayout(this)
        root.setBackgroundColor(Theme.BACKGROUND)

        homeView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(40), dp(26), dp(40), dp(24))
            clipChildren = false
            clipToPadding = false
        }

        // Top bar: title on the left, date and time on the right.
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(label(getString(R.string.title_home), 20f, Theme.TEXT, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(
            TextClock(this).apply {
                format12Hour = "EEE d MMM"
                format24Hour = "EEE d MMM"
                textSize = 14f
                setTextColor(Theme.MUTED)
                includeFontPadding = false
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(12) },
        )
        top.addView(
            TextClock(this).apply {
                format12Hour = "HH:mm"
                format24Hour = "HH:mm"
                textSize = 24f
                setTextColor(Theme.TEXT)
                includeFontPadding = false
            },
        )
        homeView.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Middle: the main tile, then two rows of three tiles.
        val middle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        mainSlot = FrameLayout(this).apply { clipChildren = false }
        middle.addView(mainSlot, LinearLayout.LayoutParams(0, MATCH_PARENT, 9f).apply { rightMargin = dp(18) })
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
        }
        rowTop = tileRow()
        rowBottom = tileRow()
        grid.addView(rowTop, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { bottomMargin = dp(14) })
        grid.addView(rowBottom, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        middle.addView(grid, LinearLayout.LayoutParams(0, MATCH_PARENT, 10f))
        homeView.addView(
            middle,
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(20)
                bottomMargin = dp(20)
            },
        )

        // Bottom bar: two buttons on the left, status on the right.
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }
        settingsButton = button(getString(R.string.settings)) { openSettings() }.apply { id = View.generateViewId() }
        fireTvHomeButton = button(getString(R.string.fire_tv_home)) { openFireTvHome() }.apply { id = View.generateViewId() }
        bottom.addView(settingsButton, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { rightMargin = dp(12) })
        bottom.addView(fireTvHomeButton)
        bottom.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        statusText = label("", 12f, Theme.MUTED)
        bottom.addView(statusText)
        homeView.addView(bottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(homeView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        // All apps: a second page over the home screen.
        allAppsView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BACKGROUND)
            setPadding(dp(40), dp(26), dp(40), dp(16))
            visibility = View.GONE
        }
        allAppsView.addView(label(getString(R.string.title_all_apps), 20f, Theme.TEXT, bold = true))
        allAppsView.addView(
            label(getString(R.string.hint_all_apps), 12f, Theme.MUTED),
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(12)
            },
        )
        allGrid = GridView(this).apply {
            numColumns = ALL_APPS_COLUMNS
            horizontalSpacing = dp(12)
            verticalSpacing = dp(12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            selector = Theme.tileBackground(density, focused = true, dim = false).apply { setColor(0) }
            setDrawSelectorOnTop(true)
        }
        allGrid.adapter = adapter
        allGrid.setOnItemClickListener { _, _, position, _ -> apps.getOrNull(position)?.let { launch(it) } }
        allGrid.setOnItemLongClickListener { _, _, position, _ ->
            apps.getOrNull(position)?.let { showAllAppsOptions(it) }
            true
        }
        allAppsView.addView(allGrid, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(allAppsView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(root)
    }

    private fun tileRow(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }

    /** A focusable box that grows a little and gets an accent edge when the remote is on it. */
    private fun tileBase(tag: TileTag, dim: Boolean, onClick: () -> Unit): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isFocusable = true
            isClickable = true
            this.tag = tag
            background = Theme.tileBackground(density, focused = false, dim = dim)
            setOnFocusChangeListener { view, hasFocus ->
                view.background = Theme.tileBackground(density, focused = hasFocus, dim = dim)
                val scale = if (hasFocus) 1.04f else 1f
                view.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
            }
            setOnClickListener { onClick() }
            setOnLongClickListener {
                showTileOptions(tag)
                true
            }
        }

    private fun picture(drawable: Drawable?): ImageView =
        ImageView(this).apply {
            setImageDrawable(drawable)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }

    private fun appTile(app: AppEntry): View {
        val tile = tileBase(TileTag(KIND_PINNED, app.pkg), dim = false) { launch(app) }
        tile.setPadding(dp(12), dp(12), dp(12), dp(10))
        tile.addView(picture(app.picture(packageManager)), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        tile.addView(
            label(app.label, 14f, Theme.TEXT),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
        )
        return tile
    }

    private fun glyphTile(plus: Boolean, text: String, onClick: () -> Unit): View {
        val tile = tileBase(TileTag(KIND_OTHER, null), dim = true, onClick = onClick)
        tile.setPadding(dp(12), dp(12), dp(12), dp(10))
        tile.addView(picture(Glyph(plus, Theme.MUTED)), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        tile.addView(
            label(text, 14f, Theme.TEXT),
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
        )
        return tile
    }

    private fun mainTile(app: AppEntry?): View {
        val tile = tileBase(TileTag(KIND_MAIN, app?.pkg), dim = app == null) {
            if (app != null) launch(app) else showAllApps()
        }
        tile.setPadding(dp(20), dp(18), dp(20), dp(18))

        val startup = label(getString(R.string.opens_on_startup), 12f, Theme.ACCENT).apply {
            background = Theme.pill(density, Theme.PILL)
            setPadding(dp(10), dp(5), dp(10), dp(5))
            visibility = if (app != null && Prefs.autoOpen(this@HomeActivity)) View.VISIBLE else View.INVISIBLE
        }
        tile.addView(startup, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

        val image = if (app != null) app.picture(packageManager) else Glyph(plus = true, color = Theme.MUTED)
        tile.addView(
            picture(image),
            LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply {
                topMargin = dp(12)
                bottomMargin = dp(12)
            },
        )

        val foot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (app != null) {
            foot.addView(label(app.label, 30f, Theme.TEXT, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            foot.addView(
                label(getString(R.string.ok_to_open), 12f, Theme.TEXT).apply {
                    background = Theme.outline(density)
                    setPadding(dp(8), dp(5), dp(8), dp(5))
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = dp(10) },
            )
        } else {
            val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            words.addView(label(getString(R.string.choose_main), 24f, Theme.TEXT, bold = true))
            words.addView(
                label(getString(R.string.choose_main_hint), 13f, Theme.MUTED),
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6) },
            )
            foot.addView(words, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        tile.addView(foot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return tile
    }

    private fun button(text: String, onClick: () -> Unit): View =
        label(text, 14f, Theme.TEXT).apply {
            isFocusable = true
            isClickable = true
            gravity = Gravity.CENTER
            setPadding(dp(18), dp(11), dp(18), dp(11))
            background = Theme.tileBackground(density, focused = false, dim = false, radiusDp = 8f)
            setOnFocusChangeListener { view, hasFocus ->
                view.background = Theme.tileBackground(density, focused = hasFocus, dim = false, radiusDp = 8f)
            }
            setOnClickListener { onClick() }
        }

    // ---- Filling the screen ----------------------------------------------------------------

    private fun refresh() {
        apps = Apps.load(this)
        byPackage = apps.associateBy { it.pkg }
        adapter.notifyDataSetChanged()

        // Main tile: the saved choice if it is still installed, otherwise the first Nuvio build found.
        val savedMain = Prefs.mainPackage(this)
        mainPackage = when {
            savedMain != null && savedMain in byPackage -> savedMain
            else -> Prefs.MAIN_CANDIDATES.firstOrNull { it in byPackage }?.also {
                if (savedMain == null) Prefs.setMainPackage(this, it)
            }
        }

        // Pinned tiles: on first run, the first few apps by name.
        var savedPinned = Prefs.pinned(this)
        if (savedPinned == null) {
            savedPinned = apps.map { it.pkg }.filter { it != mainPackage }.take(Prefs.PINNED_SLOTS)
            Prefs.setPinned(this, savedPinned)
        }
        pinned = savedPinned.filter { it in byPackage && it != mainPackage }.take(Prefs.PINNED_SLOTS)

        val signature = listOf(mainPackage, pinned.joinToString(","), Prefs.autoOpen(this), apps.size).joinToString("|")
        if (signature != shownSignature) {
            shownSignature = signature
            rebuildTiles()
        }
        updateStatus()
    }

    private fun rebuildTiles() {
        val focusedBefore = currentFocus?.tag as? TileTag
        mainSlot.removeAllViews()
        rowTop.removeAllViews()
        rowBottom.removeAllViews()

        val main = mainTile(mainPackage?.let { byPackage[it] })
        mainSlot.addView(main, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        val tiles = ArrayList<View>()
        for (index in 0 until Prefs.PINNED_SLOTS) {
            val app = pinned.getOrNull(index)?.let { byPackage[it] }
            tiles += if (app != null) appTile(app) else glyphTile(plus = true, text = getString(R.string.add_app)) { showAllApps() }
        }
        tiles += glyphTile(plus = false, text = getString(R.string.all_apps)) { showAllApps() }
        tiles.forEachIndexed { index, tile ->
            val row = if (index < 3) rowTop else rowBottom
            row.addView(tile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { if (index % 3 != 2) rightMargin = dp(14) })
        }

        // Say where the remote goes from the main tile. Left to itself, Android picks the nearest box by
        // geometry: Down landed on "Fire TV home" and Right on the lower row.
        main.id = View.generateViewId()
        tiles.forEach { it.id = View.generateViewId() }
        main.nextFocusRightId = tiles[0].id
        main.nextFocusDownId = settingsButton.id
        tiles[0].nextFocusLeftId = main.id
        tiles[3].nextFocusLeftId = main.id
        settingsButton.nextFocusUpId = main.id
        fireTvHomeButton.nextFocusUpId = main.id

        if (allAppsView.visibility != View.VISIBLE) {
            val again = tiles.firstOrNull { view ->
                val tag = view.tag as? TileTag
                focusedBefore?.kind == KIND_PINNED && tag?.kind == KIND_PINNED && tag.pkg == focusedBefore.pkg
            }
            (again ?: main).requestFocus()
        }
    }

    private fun updateStatus() {
        val state = when {
            HomeService.isRunning && !Prefs.homeButton(this) -> R.string.status_startup_only
            HomeService.isRunning -> R.string.status_on
            ServiceGuard.canWrite(this) -> R.string.status_starting
            else -> R.string.status_setup
        }
        statusText.text = getString(state) + "   \u00B7   " + getString(R.string.hint_menu)
    }

    private fun showAllApps() {
        allAppsView.visibility = View.VISIBLE
        homeView.visibility = View.INVISIBLE
        allGrid.setSelection(0)
        allGrid.requestFocus()
    }

    private fun showHome() {
        if (allAppsView.visibility != View.VISIBLE) return
        allAppsView.visibility = View.GONE
        homeView.visibility = View.VISIBLE
        (mainSlot.getChildAt(0) ?: homeView).requestFocus()
    }

    // ---- Actions ---------------------------------------------------------------------------

    private fun toast(textId: Int) = Toast.makeText(this, textId, Toast.LENGTH_SHORT).show()

    private fun launch(app: AppEntry) {
        HomeService.noteAppLaunch()
        try {
            startActivity(app.intent)
        } catch (_: Throwable) {
            toast(R.string.toast_cannot_open)
        }
    }

    private fun openSettings() {
        // Fire TV Settings can pass through Amazon's home screen on the way in: leave that alone.
        HomeService.grace(SETTINGS_GRACE_MS)
        try {
            startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {
            toast(R.string.toast_cannot_open)
        }
    }

    /** The way out: Amazon's own home screen, with the Home button left alone until this launcher is opened again. */
    private fun openFireTvHome() {
        HomeService.pauseUntilHomeShown()
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(Intent(home).setPackage(HomeService.AMAZON_LAUNCHER))
            return
        } catch (_: Throwable) {
        }
        // Not a Fire TV: use whichever other home screen the device has.
        val other = try {
            packageManager.queryIntentActivities(home, 0).firstOrNull { it.activityInfo?.packageName != packageName }
        } catch (_: Throwable) {
            null
        }
        try {
            if (other != null) {
                startActivity(Intent(home).setClassName(other.activityInfo.packageName, other.activityInfo.name))
                return
            }
        } catch (_: Throwable) {
        }
        HomeService.onHomeShown()
        toast(R.string.toast_no_fire_home)
    }

    private fun options(title: String, entries: List<Pair<Int, () -> Unit>>) {
        if (entries.isEmpty()) return
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(entries.map { getString(it.first) }.toTypedArray()) { _, which -> entries[which].second() }
            .show()
    }

    private fun showTileOptions(tag: TileTag) {
        when (tag.kind) {
            KIND_MAIN -> {
                val app = tag.pkg?.let { byPackage[it] }
                val entries = ArrayList<Pair<Int, () -> Unit>>()
                if (!ServiceGuard.canWrite(this)) entries += R.string.opt_setup to { showSetup() }
                entries += R.string.opt_change_main to { showAllApps() }
                if (app != null) {
                    val on = Prefs.autoOpen(this)
                    entries += (if (on) R.string.opt_startup_on else R.string.opt_startup_off) to {
                        Prefs.setAutoOpen(this, !on)
                        refresh()
                    }
                }
                val homeOn = Prefs.homeButton(this)
                entries += (if (homeOn) R.string.opt_home_on else R.string.opt_home_off) to {
                    Prefs.setHomeButton(this, !homeOn)
                    refresh()
                }
                options(app?.label ?: getString(R.string.choose_main), entries)
            }
            KIND_PINNED -> {
                val app = tag.pkg?.let { byPackage[it] } ?: return
                options(
                    app.label,
                    listOf(
                        R.string.opt_make_main to { makeMain(app) },
                        R.string.opt_move_first to {
                            Prefs.setPinned(this, listOf(app.pkg) + pinned.filter { it != app.pkg })
                            refresh()
                        },
                        R.string.opt_unpin to { unpin(app) },
                    ),
                )
            }
        }
    }

    private fun showAllAppsOptions(app: AppEntry) {
        val entries = ArrayList<Pair<Int, () -> Unit>>()
        if (app.pkg != mainPackage) {
            entries += R.string.opt_make_main to {
                makeMain(app)
                showHome()
            }
            if (app.pkg in pinned) {
                entries += R.string.opt_unpin to { unpin(app) }
            } else {
                entries += R.string.opt_pin to { pin(app) }
            }
        }
        options(app.label, entries)
    }

    private fun makeMain(app: AppEntry) {
        Prefs.setMainPackage(this, app.pkg)
        Prefs.setPinned(this, pinned.filter { it != app.pkg })
        refresh()
    }

    private fun pin(app: AppEntry) {
        if (pinned.size >= Prefs.PINNED_SLOTS) {
            toast(R.string.toast_home_full)
            return
        }
        Prefs.setPinned(this, pinned + app.pkg)
        refresh()
    }

    private fun unpin(app: AppEntry) {
        Prefs.setPinned(this, pinned.filter { it != app.pkg })
        refresh()
    }

    // ---- All apps grid ---------------------------------------------------------------------

    private class Cell(val image: ImageView, val name: TextView)

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount(): Int = apps.size
        override fun getItem(position: Int): Any? = apps.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val view = convertView ?: LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(10), dp(10), dp(8))
                background = Theme.tileBackground(density, focused = false, dim = false)
                layoutParams = AbsListView.LayoutParams(MATCH_PARENT, dp(104))
                val image = picture(null)
                val name = label("", 13f, Theme.TEXT)
                addView(image, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
                addView(name, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
                tag = Cell(image, name)
            }
            val cell = view.tag as Cell
            val app = apps.getOrNull(position)
            cell.image.setImageDrawable(app?.picture(packageManager))
            cell.name.text = app?.label ?: ""
            return view
        }
    }
}
