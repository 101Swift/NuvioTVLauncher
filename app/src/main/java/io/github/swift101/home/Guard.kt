package io.github.swift101.home

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Log

/**
 * Keeps the Home button service switched on.
 *
 * Fire OS removes an accessibility service from its "enabled" list whenever the app is updated or
 * force stopped, and Fire OS has no screen where a person can switch it back on. An app may write
 * that list itself only with WRITE_SECURE_SETTINGS, which is granted once from a PC:
 *
 *     adb shell pm grant io.github.swift101.home android.permission.WRITE_SECURE_SETTINGS
 *
 * After that, [ensure] adds the service back whenever it is missing. It reads two settings and
 * writes only when something is wrong. Other apps' entries in the list are kept.
 */
object ServiceGuard {
    private const val TAG = "HomeGuard"

    fun canWrite(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun ensure(context: Context) {
        if (!canWrite(context)) return
        try {
            val resolver = context.contentResolver
            val mine = ComponentName(context, HomeService::class.java)
            val current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
            val listed = current.split(':').any { entry ->
                entry.isNotBlank() && ComponentName.unflattenFromString(entry.trim()) == mine
            }
            if (!listed) {
                val next = if (current.isBlank()) mine.flattenToString() else current.trim(':') + ":" + mine.flattenToString()
                Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next)
                Log.i(TAG, "Added the Home button service back to the enabled list")
            }
            if (Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) {
                Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.i(TAG, "Switched accessibility on")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not check the Home button service: $t")
        }
    }
}

/** After a restart or an update of this app: make sure the Home button service is still enabled. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        if (context == null) return
        when (intent?.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" -> ServiceGuard.ensure(context)
        }
    }
}
