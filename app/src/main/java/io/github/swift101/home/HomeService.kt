package io.github.swift101.home

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * Brings this home screen back whenever Amazon's home screen comes to the front.
 *
 * Fire OS ignores a "default home app" choice, and it does not pass the remote's Home key to
 * accessibility services. What a service can do is notice that Amazon's launcher is in front and
 * start [HomeActivity] over it. A plain black cover hides the moment in between.
 *
 * The service is told only which window is in front (see res/xml/home_service.xml). It cannot read
 * the screen or the remote. The app's only network connection is the one time setup in SelfSetup.
 *
 * Things it is careful about:
 *  - Fire TV Settings are never covered.
 *  - "Fire TV home" in the launcher pauses it until the launcher is opened again.
 *  - If it ever redirects many times in a few seconds, something is wrong: it stops for two minutes
 *    so the stick stays usable.
 *  - The black cover always goes away by itself after two seconds, and never takes key presses.
 *
 * To watch it decide: adb logcat -s HomeSvc
 */
class HomeService : AccessibilityService() {

    companion object {
        private const val TAG = "HomeSvc"

        /** Amazon's home screen on Fire TV. */
        const val AMAZON_LAUNCHER = "com.amazon.tv.launcher"

        /** Set on the intent that opens [HomeActivity] right after the stick starts. */
        const val EXTRA_BOOT = "io.github.swift101.home.BOOT"

        private val LAUNCHER_PACKAGES = setOf(AMAZON_LAUNCHER, "com.amazon.firelauncher")
        private val IGNORED_PACKAGES = setOf("android", "com.android.systemui", "com.amazon.tv.ime")

        private const val BOOT_WINDOW_MS = 180_000L
        private const val BOOT_FALLBACK_MS = 4_000L
        private const val BOOT_REPEAT_MS = 20_000L
        private const val MIN_GAP_MS = 400L
        private const val HOME_KEY_DELAY_MS = 150L
        private const val VERIFY_MS = 900L
        private const val COVER_MAX_MS = 2_000L
        private const val SETTINGS_QUIET_MS = 10 * 60_000L
        private const val LOOP_WINDOW_MS = 15_000L
        private const val LOOP_LIMIT = 6
        private const val LOOP_PAUSE_MS = 120_000L

        @Volatile
        private var instance: HomeService? = null

        /** Redirects are off until this time (SystemClock.elapsedRealtime). Long.MAX_VALUE: until the launcher is next shown. */
        @Volatile
        private var pausedUntil = 0L

        /** Short pause while the launcher itself opens something that passes through Amazon's home screen. */
        @Volatile
        private var graceUntil = 0L

        val isRunning: Boolean get() = instance != null

        val isPaused: Boolean get() = SystemClock.elapsedRealtime() < pausedUntil

        /** "Fire TV home": leave Amazon's home screen alone until the launcher is opened again. */
        fun pauseUntilHomeShown() {
            pausedUntil = Long.MAX_VALUE
            instance?.hideCover()
        }

        /** The launcher is about to open Fire TV Settings, which can flash Amazon's home screen first. */
        fun grace(ms: Long) {
            graceUntil = SystemClock.elapsedRealtime() + ms
        }

        /** The launcher is about to open an app, so whatever was in front no longer is. */
        fun noteAppLaunch() {
            instance?.lastFront = ""
        }

        /** [HomeActivity] is on screen. */
        fun onHomeShown() {
            pausedUntil = 0L
            instance?.homeShown()
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var windowManager: WindowManager? = null
    private var cover: View? = null
    private var coverAdded = false

    private var lastFront = ""
    private var lastRedirectAt = 0L
    private var settingsSeenAt = -SETTINGS_QUIET_MS
    private val recentRedirects = ArrayDeque<Long>()
    private var loopPausedUntil = 0L
    private var retries = 0
    private var lastRedirectWasBoot = false

    private var bootPending = false
    private var bootRepeatUntil = 0L

    private val hideCoverTask = Runnable { hideCover() }

    private val verifyTask = Runnable {
        val stillOnAmazon = !HomeActivity.visible && lastFront in LAUNCHER_PACKAGES
        if (stillOnAmazon && retries < 2) {
            retries++
            Log.i(TAG, "Amazon's home screen is still in front, trying again ($retries)")
            lastRedirectAt = 0L
            redirect("retry", boot = lastRedirectWasBoot)
        } else {
            retries = 0
        }
    }

    private val bootFallbackTask = Runnable {
        if (bootPending) redirect("boot", boot = takeBoot(SystemClock.elapsedRealtime()))
    }

    private val homeKeyTask = Runnable { redirect("home key", boot = false) }

    private val homePressed = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            // Let Fire OS finish its own Home handling first, then go on top of it.
            handler.removeCallbacks(homeKeyTask)
            handler.postDelayed(homeKeyTask, HOME_KEY_DELAY_MS)
        }
    }
    private var receiverRegistered = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Connected")
        setUpCover()
        try {
            val filter = IntentFilter().apply {
                addAction("amazon.intent.action.HOME_PRESSED")
                addAction("com.amazon.tv.launcher.HOME_PRESSED")
            }
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(homePressed, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(homePressed, filter)
            }
            receiverRegistered = true
        } catch (t: Throwable) {
            Log.w(TAG, "Could not listen for the Home key broadcast: $t")
        }
        // Right after the stick starts, Amazon's home screen may already be in front, in which case
        // no window event will arrive for it. Open the launcher once if nothing else has by then.
        if (SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            bootPending = true
            handler.postDelayed(bootFallbackTask, BOOT_FALLBACK_MS)
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(homePressed)
            } catch (_: Throwable) {
            }
            receiverRegistered = false
        }
        val view = cover
        if (coverAdded && view != null) {
            try {
                windowManager?.removeViewImmediate(view)
            } catch (_: Throwable) {
            }
        }
        coverAdded = false
        cover = null
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onInterrupt() {}

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString() ?: ""
        if (pkg in IGNORED_PACKAGES || pkg.contains("inputmethod")) return

        if (pkg == packageName) {
            lastFront = pkg
            return
        }

        val now = SystemClock.elapsedRealtime()

        // Fire TV Settings: some of its screens live in the launcher's own package. Never cover them.
        if (pkg.startsWith("com.amazon.tv.settings") || pkg == "com.android.settings" || cls.contains("Settings")) {
            settingsSeenAt = now
            lastFront = "settings"
            hideCover()
            return
        }

        if (pkg in LAUNCHER_PACKAGES) {
            if (!looksLikeHomeScreen(cls, now)) return // a dialog or panel inside the launcher
            lastFront = pkg
            Log.d(TAG, "Amazon's home screen is in front ($cls)")
            redirect("window", boot = takeBoot(now))
            return
        }

        // Any other app.
        lastFront = pkg
        hideCover()
    }

    /**
     * Fire OS 8 names the home screen "…ui.HomeActivity_vNext". An event with no class name is
     * treated as the home screen too, unless Settings were open recently. Anything else in the
     * launcher's package (the quick menu, dialogs, panels) is left alone.
     */
    private fun looksLikeHomeScreen(cls: String, now: Long): Boolean {
        if (cls.isEmpty()) return now - settingsSeenAt > SETTINGS_QUIET_MS
        return cls.contains("HomeActivity")
    }

    /** True for the first redirect after the stick starts, and for any others in the seconds after it. */
    private fun takeBoot(now: Long): Boolean {
        if (bootPending) {
            bootPending = false
            handler.removeCallbacks(bootFallbackTask)
            bootRepeatUntil = now + BOOT_REPEAT_MS
            return true
        }
        return now < bootRepeatUntil
    }

    private fun redirect(reason: String, boot: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (now < pausedUntil || now < loopPausedUntil || now < graceUntil) return
        if (now - lastRedirectAt < MIN_GAP_MS) return
        // Startup only: unless the Home button is switched on in the launcher, act when the stick
        // starts and otherwise leave Amazon's home screen alone.
        if (!boot && !Prefs.homeButton(this)) return

        recentRedirects.addLast(now)
        while (recentRedirects.isNotEmpty() && recentRedirects.first() < now - LOOP_WINDOW_MS) recentRedirects.removeFirst()
        if (recentRedirects.size > LOOP_LIMIT) {
            Log.w(TAG, "Too many redirects in a few seconds. Stopping for two minutes.")
            loopPausedUntil = now + LOOP_PAUSE_MS
            recentRedirects.clear()
            hideCover()
            return
        }

        lastRedirectAt = now
        lastRedirectWasBoot = boot
        // At startup, with "Open on startup" on, go straight into the main app without showing the launcher.
        val mainApp = if (boot && Prefs.autoOpen(this)) Apps.mainLaunchIntent(this) else null
        Log.i(TAG, "Opening ${if (mainApp != null) "the main app" else "the launcher"} ($reason${if (boot) ", startup" else ""})")
        showCover()
        try {
            if (mainApp != null) {
                lastFront = ""
                startActivity(mainApp)
            } else {
                startActivity(
                    Intent(this, HomeActivity::class.java)
                        .addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_NO_ANIMATION or
                                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP,
                        )
                        .putExtra(EXTRA_BOOT, boot),
                )
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not open the launcher: $t")
            hideCover()
        }
        handler.removeCallbacks(verifyTask)
        handler.postDelayed(verifyTask, VERIFY_MS)
    }

    private fun homeShown() {
        lastFront = packageName
        retries = 0
        handler.removeCallbacks(hideCoverTask)
        handler.postDelayed(hideCoverTask, 120)
    }

    // ---- The black cover -------------------------------------------------------------------

    private fun setUpCover() {
        try {
            val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = View(this)
            view.setBackgroundColor(0xFF000000.toInt())
            view.visibility = View.GONE
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                // Never focusable, never touchable: it can hide the screen for a moment but cannot trap the remote.
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.OPAQUE,
            )
            manager.addView(view, params)
            windowManager = manager
            cover = view
            coverAdded = true
        } catch (t: Throwable) {
            Log.w(TAG, "No cover available, redirects will show a short flash: $t")
            coverAdded = false
        }
    }

    private fun showCover() {
        val view = cover ?: return
        if (!coverAdded) return
        view.visibility = View.VISIBLE
        handler.removeCallbacks(hideCoverTask)
        handler.postDelayed(hideCoverTask, COVER_MAX_MS)
    }

    private fun hideCover() {
        handler.removeCallbacks(hideCoverTask)
        val view = cover ?: return
        if (coverAdded) view.visibility = View.GONE
    }
}
