package com.serenity.lock

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings

/**
 * Switches the accessibility service back on while the blocker is armed.
 *
 * It needs one grant from a computer:
 * `adb shell pm grant com.serenity.lock android.permission.WRITE_SECURE_SETTINGS`
 *
 * Without it nothing happens here and the screen lock of [KeepAliveService]
 * stays the fallback. Only the accessibility settings are written; the
 * debugging switches are never touched.
 *
 * Called on the main thread only.
 */
object SelfRepair {

    private const val REJOIN_MS = 1_500L

    private var unboundSince = 0L
    private var lastToggle = 0L
    private var rejoinPending = false
    private val ui = Handler(Looper.getMainLooper())

    fun granted(c: Context): Boolean = try {
        c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED
    } catch (_: Exception) {
        false
    }

    /** The service is running: forget the outage. */
    fun healthy() {
        unboundSince = 0L
    }

    /**
     * Repairs what can be repaired. Returns false when no repair is possible
     * (disarmed, no grant, or the write was refused).
     */
    fun run(c: Context): Boolean {
        if (!Prefs.armed(c) || !granted(c)) return false
        if (BlockerService.connected) {
            healthy()
            return true
        }
        // The second half of a toggle is still to come.
        if (rejoinPending) return true

        val now = SystemClock.elapsedRealtime()
        if (unboundSince == 0L) unboundSince = now
        val app = c.applicationContext
        return try {
            val cr = app.contentResolver
            val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            val switchedOn = A11yList.contains(list, ours(app)) &&
                Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            when (
                Repair.action(
                    armed = true,
                    connected = false,
                    switchedOn = switchedOn,
                    unboundForMs = now - unboundSince,
                    sinceToggleMs = if (lastToggle == 0L) Long.MAX_VALUE else now - lastToggle
                )
            ) {
                Repair.Action.SWITCH_ON -> switchOn(app)
                Repair.Action.TOGGLE -> toggle(app, list, now)
                Repair.Action.NONE -> {}
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun ours(c: Context): String =
        ComponentName(c, BlockerService::class.java).flattenToString()

    private fun switchOn(c: Context) {
        val cr = c.contentResolver
        val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        Settings.Secure.putString(
            cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, A11yList.with(list, ours(c))
        )
        Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
    }

    /** The system only binds again after it saw the service leave the list. */
    private fun toggle(c: Context, list: String?, now: Long) {
        lastToggle = now
        rejoinPending = true
        // Queued before the removal, so the service is put back even if the
        // write below throws half way.
        ui.postDelayed({
            rejoinPending = false
            try {
                switchOn(c)
            } catch (_: Exception) {
                // The next check sees that it is not listed and adds it.
            }
        }, REJOIN_MS)
        Settings.Secure.putString(
            c.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            A11yList.without(list, ours(c))
        )
    }
}
