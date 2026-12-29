package com.serenity.lock

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Keeps the notifications of blocked apps out of the shade, so the shade itself
 * can stay open during a block. Granted once by hand:
 * adb shell cmd notification allow_listener com.serenity.lock/com.serenity.lock.NotificationFilter
 */
class NotificationFilter : NotificationListenerService() {

    companion object {
        /** Set while the system has bound the listener. */
        @Volatile
        var instance: NotificationFilter? = null
            private set

        fun granted(c: Context): Boolean {
            val list = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
            return A11yList.contains(list, component(c).flattenToString())
        }

        /** Asks the system to bind a granted listener again. */
        fun rebind(c: Context) {
            if (instance != null || !granted(c)) return
            try {
                requestRebind(component(c))
            } catch (_: Exception) {
            }
        }

        private fun component(c: Context) = ComponentName(c, NotificationFilter::class.java)
    }

    override fun onListenerConnected() {
        instance = this
        sweep()
    }

    override fun onListenerDisconnected() {
        instance = null
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) hide(sbn)
    }

    /** For what was already in the shade when a block began or an app was switched off. */
    fun sweep() {
        try {
            if (!Prefs.blockingNow(this)) return
            activeNotifications?.forEach { hide(it) }
        } catch (_: Exception) {
        }
    }

    private fun hide(sbn: StatusBarNotification) {
        try {
            val pkg = sbn.packageName
            if (!Prefs.blockingNow(this) || AllowList.isAllowedDuringWindow(this, pkg)) return
            // Only apps that can be opened: system warnings and emergency alerts stay.
            if (packageManager.getLaunchIntentForPackage(pkg) == null) return
            // Snoozed, not deleted: it comes back when the block is over.
            snoozeNotification(sbn.key, snoozeMs())
        } catch (_: Exception) {
        }
    }

    private fun snoozeMs(): Long = when (Prefs.blockReason(this)) {
        BlockLogic.Block.ZONE -> Prefs.strictRemaining(this)
        // No end is known; it is hidden again when it comes back.
        BlockLogic.Block.FREE -> 12 * 3_600_000L
        else -> if (Prefs.weeklyLock(this)) {
            WeeklyRules.minutesToFree(TrustedClock.localWeekMinute(this)) * 60_000L
        } else Schedule.msUntil(TrustedClock.localMinute(this), Prefs.activeEndMinute(this))
    }.coerceAtLeast(60_000L)
}
