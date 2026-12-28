package com.serenity.lock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings

/**
 * The safety net.
 *
 * An accessibility service can be stopped by the operating system at any
 * time, and then the blocker silently stops blocking. This service is the
 * foreground counterpart:
 *
 *  - it keeps the process alive, so the accessibility service survives;
 *  - it watches the accessibility service, switches it back on when it may
 *    (see [SelfRepair]) and raises a notification when that does not work;
 *  - it says so when the device administrator was removed;
 *  - while the blocked hours run and the blocker is armed, it fails closed:
 *    the screen is locked once, so the phone cannot be used unprotected.
 *
 * It runs only while the blocker is armed and the blocked hours are open.
 */
class KeepAliveService : Service() {

    companion object {
        const val CHANNEL_ID = "serenity_guard"
        private const val ALERT_CHANNEL_ID = "serenity_alert"
        const val NOTIF_ID = 4711
        const val ALERT_ID = 4712
        const val ACTION_STOP = "com.serenity.lock.STOP"
        private const val CHECK_MS = 2000L

        /** True while the guard is alive; the accessibility service restarts it if not. */
        @Volatile
        @JvmStatic
        var running: Boolean = false
            private set

        /**
         * While the accessibility service is dead and a block runs, the screen
         * is locked again this often, so a blocked app can never be used for
         * longer than this. Switching the service back on takes a few taps, and
         * the notification opens the right settings screen directly.
         */
        private const val RELOCK_MS = 15_000L
        private const val CLOCK_ALERT_ID = 4713
        private const val HARDENING_ID = 4714
        private const val CLOCK_TOLERANCE_MS = 120_000L
        private const val ADMIN_ALERT_ID = 4715

        fun start(context: Context) {
            val intent = Intent(context, KeepAliveService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Exception) {
            }
            WatchdogJob.schedule(context)
        }

        fun stop(context: Context) {
            try {
                context.stopService(Intent(context, KeepAliveService::class.java))
            } catch (_: Exception) {
            }
            WatchdogJob.cancel(context)
        }

    }

    private val ui = Handler(Looper.getMainLooper())
    private var lastLockMono = 0L
    /** When the accessibility service was first seen missing, 0 = it runs. */
    private var downSinceMono = 0L
    private var adminAlerted = false

    /** Set until the accessibility service has been seen, for at most a minute. */
    private val startedMono = android.os.SystemClock.elapsedRealtime()
    private var seenService = false
    private fun starting() = !seenService && !BlockerService.connected &&
        android.os.SystemClock.elapsedRealtime() - startedMono < 60_000L
    private var clockAlerted = false
    private var hardeningAlerted = false

    /** Reacts at once when the list of enabled accessibility services changes. */
    private val a11yObserver = object : android.database.ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            try {
                guard()
            } catch (_: Exception) {
            }
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            try {
                guard()
            } catch (_: Exception) {
            }
            ui.postDelayed(this, if (starting()) 1000L else CHECK_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        createChannel()
        startForegroundCompat()
        try {
            contentResolver.registerContentObserver(
                android.provider.Settings.Secure.getUriFor(
                    android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ),
                false,
                a11yObserver
            )
            contentResolver.registerContentObserver(
                android.provider.Settings.Secure.getUriFor(
                    android.provider.Settings.Secure.ACCESSIBILITY_ENABLED
                ),
                false,
                a11yObserver
            )
            // A change of automatic time or the debugging switches is noticed at
            // once, not at the next two-second check.
            for (name in Hardening.watched) {
                contentResolver.registerContentObserver(
                    android.provider.Settings.Global.getUriFor(name),
                    false,
                    a11yObserver
                )
            }
        } catch (_: Exception) {
        }
        ui.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        ui.removeCallbacks(tick)
        if (!Prefs.armed(this)) cancelAdminAlert()
        try {
            contentResolver.unregisterContentObserver(a11yObserver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ guard

    private fun guard() {
        runCatching { BlockedDays.tick(this) }
        val armed = Prefs.armed(this)
        val blocking = Prefs.blockingNow(this)

        if (!armed) {
            // Nothing to protect - the guard goes back to sleep.
            stopSelf()
            return
        }

        // First, so the warnings below already see the repaired state.
        val connected = BlockerService.connected
        val repairing = if (connected) false else SelfRepair.run(this)

        watchClock()
        // Carries the advance notice of the night unlock forward and saves it.
        Prefs.nightStatus(this)
        watchHardening()
        watchAdmin()

        if (connected) {
            seenService = true
            lastLockMono = 0L
            downSinceMono = 0L
            SelfRepair.healthy()
            notifyAlive(blocking)
            recordAlive(blocking)
            return
        }

        // The accessibility service is not running. A possible repair gets a
        // few seconds. After that, lock the screen and lock it again for as
        // long as the block runs, so the phone cannot be used unprotected.
        val since = android.os.SystemClock.elapsedRealtime()
        if (downSinceMono == 0L) downSinceMono = since
        if (since - downSinceMono < Repair.lockGraceMs(repairing, seenService)) return
        notifyAlert()
        if (blocking) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastLockMono == 0L || now < lastLockMono || now - lastLockMono >= (if (starting()) 3_000L else RELOCK_MS)) {
                lastLockMono = now
                lockScreen()
            }
        }
    }

    // ------------------------------------------------------- weak spots

    /**
     * The app cannot switch automatic time on or the debugging switches off, so
     * it says so - once, until the problem is gone.
     */
    private fun watchHardening() {
        val weak = Hardening.weakSpots(this)
        val nm = try {
            getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        } catch (_: Exception) {
            return
        }
        if (weak.isEmpty()) {
            if (hardeningAlerted) {
                hardeningAlerted = false
                try {
                    nm.cancel(HARDENING_ID)
                } catch (_: Exception) {
                }
            }
            return
        }
        if (hardeningAlerted) return
        hardeningAlerted = true
        try {
            val open = PendingIntent.getActivity(
                this, 2,
                Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val text = getString(
                R.string.hardening_alert_text,
                weak.joinToString(", ") { getString(it) }
            )
            val n = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle(getString(R.string.hardening_alert_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(open)
                .setAutoCancel(false)
                .build()
            nm.notify(HARDENING_ID, n)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------ admin guard

    /** Loud, once per loss: the blocker stays armed, but it cannot lock the screen. */
    private fun watchAdmin() {
        if (!AdminLoss.alertDue(Prefs.armed(this), Hardening.isDeviceAdminActive(this))) {
            if (adminAlerted) cancelAdminAlert()
            return
        }
        if (adminAlerted) return
        adminAlerted = true
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            createAlertChannel(nm)
            // The activate screen refuses to open from a notification, so this
            // opens Serenity, where the checklist row opens it.
            val open = PendingIntent.getActivity(
                this, 3,
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    .putExtra(MainActivity.EXTRA_SHOW_SETTINGS, true),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val text = getString(R.string.admin_alert_text)
            val n = Notification.Builder(this, ALERT_CHANNEL_ID)
                .setContentTitle(getString(R.string.admin_alert_title))
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            nm.notify(ADMIN_ALERT_ID, n)
        } catch (_: Exception) {
        }
    }

    private fun cancelAdminAlert() {
        adminAlerted = false
        try {
            (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(ADMIN_ALERT_ID)
        } catch (_: Exception) {
        }
    }

    private fun createAlertChannel(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                ALERT_CHANNEL_ID,
                getString(R.string.alert_channel),
                NotificationManager.IMPORTANCE_HIGH
            )
            ch.enableVibration(true)
            nm.createNotificationChannel(ch)
        }
    }

    // ------------------------------------------------------------ clock guard

    /** Counts and announces an edit of the phone's clock (once per episode). */
    private fun watchClock() {
        val skew = TrustedClock.skewMs
        val edited = skew > CLOCK_TOLERANCE_MS || skew < -CLOCK_TOLERANCE_MS
        if (edited && !clockAlerted) {
            clockAlerted = true
            Prefs.bumpTotal(this, "clockEdits")
            try {
                val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                val n = Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle(getString(R.string.clock_alert_title))
                    .setContentText(getString(R.string.clock_alert_text))
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setAutoCancel(true)
                    .build()
                nm.notify(CLOCK_ALERT_ID, n)
            } catch (_: Exception) {
            }
        } else if (!edited) {
            clockAlerted = false
        }
    }

    /** Records that the blocker survived this minute of the window. */
    private fun recordAlive(blocking: Boolean) {
        // Only the scheduled window is a "night kept"; a free blocker or a zone
        // at 13:00 must not be counted as last night.
        if (!blocking || !Prefs.inBlockedWindow(this)) return
        val now = System.currentTimeMillis()
        val last = Prefs.sp(this).getLong("lastAlive", 0L)
        if (now - last < 60_000) return
        Prefs.sp(this).edit().putLong("lastAlive", now).apply()
        val night = Prefs.nightKey()
        Prefs.bumpCounter(this, "uptime", night, 1)
        Prefs.setCounter(this, "kept", night, 1)
    }

    // ------------------------------------------------------------- foreground

    private fun startForegroundCompat() {
        val n = buildNotification(getString(R.string.guard_title), getString(R.string.guard_text))
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.guard_channel),
                    NotificationManager.IMPORTANCE_LOW
                )
                ch.setShowBadge(false)
                nm.createNotificationChannel(ch)
            }
        } catch (_: Exception) {
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun notifyAlive(blocking: Boolean) {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(ALERT_ID)
            val text = if (blocking) {
                getString(R.string.guard_text_blocking, Prefs.blockUntilLabel(this))
            } else if (Prefs.releaseActive(this)) {
                getString(R.string.guard_text_release, Schedule.formatDuration(Prefs.releaseRemaining(this)))
            } else {
                getString(R.string.guard_text)
            }
            nm.notify(NOTIF_ID, buildNotification(getString(R.string.guard_title), text))
        } catch (_: Exception) {
        }
    }

    /** The loud notification: the blocker is not running any more. */
    private fun notifyAlert() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            createAlertChannel(nm)
            val fix = PendingIntent.getActivity(
                this, 1,
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val n = Notification.Builder(this, ALERT_CHANNEL_ID)
                .setContentTitle(getString(R.string.alert_title))
                .setContentText(getString(R.string.alert_text))
                .setStyle(
                    Notification.BigTextStyle().bigText(
                        getString(R.string.alert_text_long)
                    )
                )
                .setSmallIcon(android.R.drawable.ic_dialog_alert)
                .setContentIntent(fix)
                .setAutoCancel(true)
                .build()
            nm.notify(ALERT_ID, n)
        } catch (_: Exception) {
        }
    }

    /**
     * Fails closed: the phone is locked once so it cannot be used while the
     * blocker is not running. The device administrator makes that possible
     * without any further permission.
     */
    private fun lockScreen() = AdminReceiver.lockNow(this)

}
