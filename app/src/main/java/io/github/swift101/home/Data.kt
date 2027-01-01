package io.github.swift101.home

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable

/** One launchable app. Pictures are loaded only when a tile is drawn. */
class AppEntry(
    val pkg: String,
    val label: String,
    val intent: Intent,
    private val info: ResolveInfo,
) {
    private var picture: Drawable? = null
    private var pictureLoaded = false

    /** True when [picture] is a wide TV banner rather than a square icon. */
    var hasBanner = false
        private set

    fun picture(pm: PackageManager): Drawable? {
        if (pictureLoaded) return picture
        pictureLoaded = true
        picture = try {
            val banner = info.activityInfo.loadBanner(pm) ?: info.activityInfo.applicationInfo.loadBanner(pm)
            if (banner != null) {
                hasBanner = true
                banner
            } else {
                info.loadIcon(pm)
            }
        } catch (_: Throwable) {
            null
        }
        return picture
    }
}

object Apps {
    /** Every app with a TV or phone launch entry, one entry per package, sorted by name. */
    fun load(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val byPackage = LinkedHashMap<String, AppEntry>()
        // TV entries first, so an app with both kinds keeps its TV one (and its banner).
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val found = try {
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            } catch (_: Throwable) {
                emptyList()
            }
            for (info in found) {
                val activity = info.activityInfo ?: continue
                val pkg = activity.packageName ?: continue
                if (pkg == context.packageName || byPackage.containsKey(pkg)) continue
                val label = try {
                    info.loadLabel(pm)?.toString()
                } catch (_: Throwable) {
                    null
                }
                val intent = Intent(Intent.ACTION_MAIN)
                    .addCategory(category)
                    .setClassName(pkg, activity.name)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                byPackage[pkg] = AppEntry(pkg, label?.takeIf { it.isNotBlank() } ?: pkg, intent, info)
            }
        }
        return byPackage.values.sortedBy { it.label.lowercase() }
    }

    /**
     * How to open the main app without showing the launcher first: the saved main app, or on a
     * fresh install the first Nuvio build found. Null when none of them is installed.
     */
    fun mainLaunchIntent(context: Context): Intent? {
        val pm = context.packageManager
        val candidates = listOfNotNull(Prefs.mainPackage(context)) + Prefs.MAIN_CANDIDATES
        for (pkg in candidates) {
            val intent = try {
                pm.getLeanbackLaunchIntentForPackage(pkg) ?: pm.getLaunchIntentForPackage(pkg)
            } catch (_: Throwable) {
                null
            }
            if (intent != null) {
                return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            }
        }
        return null
    }
}

/** What the user chose: the main tile, the pinned tiles and whether the main app opens on startup. */
object Prefs {
    private const val FILE = "home"
    private const val KEY_MAIN = "main"
    private const val KEY_PINNED = "pinned"
    private const val KEY_AUTO_OPEN = "auto_open"
    private const val KEY_HOME_BUTTON = "home_button"

    /** Number of app tiles beside the main tile (the sixth place is "All apps"). */
    const val PINNED_SLOTS = 5

    /** Apps offered as the main tile on first run, best first: Nuvio One, then the other Nuvio builds. */
    val MAIN_CANDIDATES = listOf("app.onetube.tv", "com.nuvio.tv.launcher", "com.nuvio.livetv", "com.nuvio.tv")

    private fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun mainPackage(context: Context): String? = prefs(context).getString(KEY_MAIN, null)

    fun setMainPackage(context: Context, pkg: String?) {
        prefs(context).edit().putString(KEY_MAIN, pkg).apply()
    }

    /** Null until the first run has picked its starting tiles. */
    fun pinned(context: Context): List<String>? {
        val raw = prefs(context).getString(KEY_PINNED, null) ?: return null
        return raw.split('\n').filter { it.isNotBlank() }
    }

    fun setPinned(context: Context, packages: List<String>) {
        prefs(context).edit().putString(KEY_PINNED, packages.take(PINNED_SLOTS).joinToString("\n")).apply()
    }

    fun autoOpen(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_OPEN, true)

    fun setAutoOpen(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_OPEN, on).apply()
    }

    /**
     * Whether the Home button opens this launcher. Off by default: the app then only acts when the
     * stick starts, and Home goes to Amazon's home screen as usual.
     */
    fun homeButton(context: Context): Boolean = prefs(context).getBoolean(KEY_HOME_BUTTON, false)

    fun setHomeButton(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_HOME_BUTTON, on).apply()
    }
}
