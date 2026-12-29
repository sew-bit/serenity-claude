package com.serenity.lock

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import java.util.Collections

/**
 * The enforcement engine.
 *
 * It watches which application is in the foreground and
 *  1. sends the user home when a protected screen (a Settings screen that
 *     mentions Serenity) becomes visible, at any time while armed, and
 *  2. sends the user home when the blocked hours are active and the app in
 *     front is not on the allow list.
 *
 * Two independent mechanisms catch an attempt to open a blocked app:
 * the window change event and a watchdog that looks at the top window every
 * 700 ms. The watchdog exists because a task can be resumed from the recents
 * screen without producing a usable event - that was a real bypass.
 */
class BlockerService : AccessibilityService() {

    companion object {
        /** True while the system has actually bound this service. */
        @Volatile
        @JvmStatic
        var connected: Boolean = false
            private set

        /** The package that is currently in the foreground. */
        @Volatile
        @JvmStatic
        var foreground: String? = null
            private set

        private const val WATCHDOG_MS = 700L
        private const val TOAST_MS = 3000L
        private const val ACTION_MS = 350L

        private var protectedPackages: Set<String> = emptySet()
        private var protectedAt = 0L

        /** Activity classes and on-screen labels that identify the Date & time settings. */
        @Volatile
        private var dateScreenClasses: Set<String> = emptySet()

        @Volatile
        private var dateNeedles: List<String> = emptyList()

        /**
         * Substring hints for OEM "settings-like" packages. The exact set is
         * resolved by intent as well, these are only a fallback.
         */
        private val protectedHints = listOf(
            "settings", "installer", "permissioncontroller", "safecenter",
            "appmanager", "phonemanager", "securitypermission"
        )

        /**
         * Refreshes the resolved list of protected packages. Called when the
         * service connects and by the keep-alive service.
         */
        fun refreshProtectedPackages(context: android.content.Context) {
            val now = SystemClock.elapsedRealtime()
            if (protectedAt != 0L && now - protectedAt < 5 * 60_000) return
            val out = HashSet<String>()
            val pm = context.packageManager
            val intents = listOf(
                Intent(Settings.ACTION_SETTINGS),
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${context.packageName}")
                ),
                Intent(Settings.ACTION_SECURITY_SETTINGS),
                Intent(Settings.ACTION_DEVICE_INFO_SETTINGS),
                Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS),
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                ),
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
                // The uninstall confirmation: some phones have their own app for it.
                Intent(Intent.ACTION_DELETE, Uri.parse("package:${context.packageName}"))
            )
            for (i in intents) {
                try {
                    pm.resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY)
                        ?.activityInfo?.packageName
                        // "android" is the system's app chooser, not a settings app.
                        ?.takeIf { it != "android" }
                        ?.let { out.add(it) }
                } catch (_: Exception) {
                }
            }
            out.addAll(
                listOf(
                    "com.android.settings",
                    "com.android.packageinstaller",
                    "com.google.android.packageinstaller",
                    "com.android.permissioncontroller",
                    "com.coloros.safecenter",
                    "com.oplus.securitycenter"
                )
            )
            protectedPackages = out
            protectedAt = now

            // The Date & time screen: by activity class (the same in every
            // language) and by the labels the Settings app itself uses.
            val classes = HashSet<String>()
            classes.add("com.android.settings.Settings\$DateTimeSettingsActivity")
            try {
                pm.resolveActivity(Intent(Settings.ACTION_DATE_SETTINGS), PackageManager.MATCH_DEFAULT_ONLY)
                    ?.activityInfo?.name
                    ?.takeIf { it.contains("date", ignoreCase = true) }
                    ?.let { classes.add(it) }
            } catch (_: Exception) {
            }
            dateScreenClasses = classes
            val needles = ArrayList<String>()
            try {
                val res = pm.getResourcesForApplication("com.android.settings")
                for (name in listOf("date_time_auto", "zone_auto_title")) {
                    val id = res.getIdentifier(name, "string", "com.android.settings")
                    if (id != 0) res.getString(id).takeIf { it.length >= 6 }?.let { needles.add(it) }
                }
            } catch (_: Exception) {
            }
            dateNeedles = needles
        }
    }

    private val ui = Handler(Looper.getMainLooper())
    private var lastToast = 0L
    private var lastAction = 0L
    private var pipStrikes = 0
    private var lastGuardCheck = 0L

    /** The last app that was written into the usage list. */
    private var lastUsedPkg: String? = null
    private var lastUsedAt = 0L

    /** Packages that are not apps the user opened, so they are not listed. */
    private val usageSkip = setOf(
        "android",
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.android.settings",
        "com.android.phone",
        "com.android.incallui",
        "com.android.emergency",
        "com.android.server.telecom"
    )

    /** Packages that posted a notification while the window was blocked. */
    private val notifiedWhileBlocked: MutableSet<String> = Collections.synchronizedSet(HashSet())

    private val watchdog = object : Runnable {
        override fun run() {
            try {
                // Notifications seen during a block must not outlive it.
                if (!Prefs.blockingNow(this@BlockerService)) notifiedWhileBlocked.clear()
                ensureGuard()
                checkTopWindow()
            } catch (_: Exception) {
            }
            ui.postDelayed(this, WATCHDOG_MS)
        }
    }

    /** Installing or removing an app changes the launchers, keyboards and dialers. */
    private val packageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context?, intent: Intent?) {
            AllowList.invalidate()
        }
    }
    private var packageReceiverOn = false

    private fun listenForPackages() {
        if (packageReceiverOn) return
        try {
            val f = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addAction(Intent.ACTION_PACKAGE_REPLACED)
                addDataScheme("package")
            }
            registerReceiver(packageReceiver, f)
            packageReceiverOn = true
        } catch (_: Exception) {
        }
    }

    private fun stopListeningForPackages() {
        if (!packageReceiverOn) return
        try {
            unregisterReceiver(packageReceiver)
        } catch (_: Exception) {
        }
        packageReceiverOn = false
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        refreshProtectedPackages(this)
        listenForPackages()
        // The system starts this service by itself after a restart. The guard
        // and the watchdog job are brought back with it, so nothing depends on
        // the boot broadcast having reached the app.
        if (Prefs.armed(this)) KeepAliveService.start(this)
        ui.post(watchdog)
    }

    override fun onDestroy() {
        closePrompt()
        connected = false
        ui.removeCallbacks(watchdog)
        stopListeningForPackages()
        super.onDestroy()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        connected = false
        ui.removeCallbacks(watchdog)
        stopListeningForPackages()
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(e: AccessibilityEvent?) {
        val pkg = e?.packageName?.toString() ?: return
        if (pkg == packageName) return

        when (e.eventType) {
            AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> {
                // Remember who wrote into the shade.
                if (Prefs.blockingNow(this)) notifiedWhileBlocked.add(pkg)
                return
            }
        }

        foreground = pkg
        recordUsage(pkg)
        if (!Prefs.armed(this)) return

        // With the notification filter, blocked apps are not in the shade and it
        // stays open. Without it, the shade is closed while it holds one.
        if (pkg == "com.android.systemui" && NotificationFilter.instance == null &&
            Prefs.blockingNow(this) && shadeHasBlockedNotification()
        ) {
            dismissShade()
            return
        }

        // 1. Protection: never show a screen that names this app.
        var activation: String? = null
        if (isProtected(pkg)) {
            val scan = scanProtected(pkg, e.className?.toString())
            if (scan.closed) return
            activation = scan.activationPkg
        }

        // 2. Blocked hours: only allow-listed apps may run.
        if (pkg != activation && Prefs.blockingNow(this) && !AllowList.isAllowedDuringWindow(this, pkg)) {
            // The activate-admin screen was just asked for and cannot be read
            // yet. The watchdog judges it again in a moment.
            if (isProtected(pkg) && AdminActivation.opening(SystemClock.elapsedRealtime()) &&
                !Hardening.isDeviceAdminActive(this)
            ) return
            blockApp()
        }
    }

    override fun onInterrupt() {}

    // ------------------------------------------------------------------ usage

    /**
     * Remembers which apps were used and when, so the history can show what
     * the day was about. The same app is only written once in a while, so a
     * long session does not fill the list with the same name.
     */
    private fun recordUsage(pkg: String) {
        val now = SystemClock.elapsedRealtime()
        if (pkg == lastUsedPkg && now - lastUsedAt < 30_000L) return
        lastUsedPkg = pkg
        lastUsedAt = now
        if (pkg in usageSkip) return
        try {
            Prefs.recordUsage(this, Prefs.today(), pkg)
        } catch (_: Exception) {
        }
    }

    // ------------------------------------------------------------- watchdog

    /**
     * Looks at the top window even when no event arrived. This is what closes
     * an app that was resumed from the recents screen.
     */
    private fun checkTopWindow() {
        if (!Prefs.armed(this)) return
        // Protected screens are closed whenever armed, block or no block.
        val scan = scanProtected()
        if (scan.closed) return
        if (Allowance.takeExpired(this)) askExtend()
        // The question covers the screen, so the app behind waits for the answer.
        if (prompt != null) return
        if (!Prefs.blockingNow(this)) {
            pipStrikes = 0
            return
        }

        // Every app window on the screen is checked, not only the focused one:
        // a blocked app in the second half of a split screen, in a floating
        // window or in picture-in-picture is not the "active" window.
        var offender: String? = null
        var inPip = false
        try {
            val all = windows
            if (all != null) {
                for (w in all) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = w.root ?: continue
                    val p = try {
                        r.packageName?.toString()
                    } finally {
                        recycleNode(r)
                    }
                    if (p == null || p == packageName || p == scan.activationPkg ||
                        AllowList.isAllowedDuringWindow(this, p)
                    ) continue
                    offender = p
                    inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
                        w.isInPictureInPictureMode
                    break
                }
            }
        } catch (_: Exception) {
        }

        if (offender == null) {
            val pkg = try {
                rootInActiveWindow?.packageName?.toString()
            } catch (_: Exception) {
                null
            }
            if (pkg == null || pkg == packageName || pkg == scan.activationPkg ||
                AllowList.isAllowedDuringWindow(this, pkg)
            ) {
                pipStrikes = 0
                return
            }
            offender = pkg
        }

        // A picture-in-picture window stays on the screen when the user is sent
        // home. If it is still there after a few checks, the screen is locked.
        if (inPip) {
            pipStrikes++
            if (pipStrikes >= 3) {
                pipStrikes = 0
                AdminReceiver.lockNow(this)
            }
        } else {
            pipStrikes = 0
        }
        blockApp()
    }

    @Suppress("DEPRECATION")
    private fun recycleNode(n: AccessibilityNodeInfo) {
        if (android.os.Build.VERSION.SDK_INT < 33) {
            try {
                n.recycle()
            } catch (_: Exception) {
            }
        }
    }

    /** Brings the guard service back if it was stopped (for example from the Active apps list). */
    private fun ensureGuard() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastGuardCheck < 10_000L) return
        lastGuardCheck = now
        if (Prefs.armed(this) && !KeepAliveService.running) KeepAliveService.start(this)
        NotificationFilter.rebind(this)
        NotificationFilter.instance?.sweep()
    }

    // -------------------------------------------------------------- allowance

    private var prompt: android.view.View? = null
    private val promptTimeout = Runnable { closePrompt() }

    /** No answer within 20 seconds counts as no: the rest stays for later. */
    private fun askExtend() {
        val left = Allowance.left(this)
        if (left <= 0L || Prefs.blockReason(this) != BlockLogic.Block.SCHEDULE) return
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(android.graphics.Color.BLACK)
            setPadding(60, 60, 60, 60)
        }
        box.addView(android.widget.TextView(this).apply {
            text = "5 minutes are up.\n${(left + 59_999) / 60_000} min left today."
            textSize = 22f
            gravity = android.view.Gravity.CENTER
            setTextColor(android.graphics.Color.WHITE)
        })
        box.addView(android.widget.Button(this).apply {
            text = "Extend 5 min"
            setOnClickListener { Allowance.start(this@BlockerService); closePrompt() }
        })
        box.addView(android.widget.Button(this).apply {
            text = "Stop and keep the rest"
            setOnClickListener { closePrompt() }
        })
        try {
            getSystemService(android.view.WindowManager::class.java).addView(
                box,
                android.view.WindowManager.LayoutParams(
                    -1, -1,
                    android.view.WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    0, android.graphics.PixelFormat.OPAQUE
                )
            )
            prompt = box
            ui.postDelayed(promptTimeout, 20_000)
        } catch (_: Exception) {
        }
    }

    private fun closePrompt() {
        ui.removeCallbacks(promptTimeout)
        prompt?.let {
            try {
                getSystemService(android.view.WindowManager::class.java).removeView(it)
            } catch (_: Exception) {
            }
        }
        prompt = null
    }

    // --------------------------------------------------------------- blocking

    private fun blockApp() {
        Prefs.bumpCounter(this, "attempts", Prefs.nightKey(), 1)
        goHome(getString(R.string.blocked_msg, Prefs.blockUntilLabel(this)))
        vibrate()
    }

    /**
     * Sends the user home.
     *
     * The action itself is only lightly throttled - the enforcement must not
     * be skipped because another action happened a moment ago. Only the toast
     * is throttled, so the screen does not fill with messages.
     */
    private fun goHome(msg: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAction < ACTION_MS) return
        lastAction = now

        var sent: Boolean
        try {
            sent = performGlobalAction(GLOBAL_ACTION_HOME)
        } catch (_: Exception) {
            sent = false
        }
        if (!sent) {
            try {
                startActivity(
                    Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }

        if (now - lastToast > TOAST_MS) {
            lastToast = now
            try {
                Toast.makeText(this, getString(R.string.toast_blocked, msg), Toast.LENGTH_SHORT).show()
            } catch (_: Exception) {
            }
        }
    }

    /** A short vibration, so the closing of an app is unmistakable. */
    private fun vibrate() {
        try {
            val v = getSystemService(Vibrator::class.java)
            if (v.hasVibrator()) {
                v.vibrate(VibrationEffect.createOneShot(35, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {
        }
    }

    private fun dismissShade() {
        try {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } catch (_: Exception) {
        }
    }

    private fun shadeHasBlockedNotification(): Boolean {
        val tracked = synchronized(notifiedWhileBlocked) { HashSet(notifiedWhileBlocked) }
        if (tracked.isEmpty()) return false
        return tracked.any { !AllowList.isAllowedDuringWindow(this, it) }
    }

    // ------------------------------------------------------------- protection

    /** True for packages that may display a screen naming this app. */
    private fun isProtected(pkg: String): Boolean {
        if (protectedPackages.contains(pkg)) return true
        return protectedHints.any { pkg.contains(it, ignoreCase = true) }
    }

    /** [closed]: the user was sent home. [activationPkg]: shows the activate-admin screen. */
    private class Scan(val closed: Boolean, val activationPkg: String? = null)

    /**
     * Judges every window of a protected app that is on the screen. Nothing is
     * cached: a page reached a moment after a harmless one is read like any
     * other.
     *
     * [eventPkg] and [eventClass] come from the accessibility event, when there
     * is one.
     */
    private fun scanProtected(eventPkg: String? = null, eventClass: String? = null): Scan {
        val clockAutomatic = Hardening.autoTime(this) && Hardening.autoZone(this)
        val protectedEvent = eventPkg != null && isProtected(eventPkg)

        // The Date & time activity is known by its class before its text is there.
        if (protectedEvent && clockAutomatic && eventClass != null && eventClass in dateScreenClasses) {
            goHome(getString(R.string.protected_msg))
            return Scan(true)
        }

        var activationPkg: String? = null
        val roots = ArrayList<Pair<AccessibilityNodeInfo, Boolean>>() // root, is the active window
        try {
            rootInActiveWindow?.let { roots.add(it to true) }
        } catch (_: Exception) {
        }
        try {
            windows?.forEach { w ->
                if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) {
                    w.root?.let { roots.add(it to false) }
                }
            }
        } catch (_: Exception) {
        }

        var closed = false
        try {
            for ((root, active) in roots) {
                val p = root.packageName?.toString() ?: continue
                if (p == packageName) continue
                // The active window is also read when the event came from a
                // protected app, whatever package draws it.
                if (!isProtected(p) && !(active && protectedEvent)) continue
                when (judge(root, clockAutomatic)) {
                    ScreenRules.Verdict.CLOSE -> {
                        closed = true
                        break
                    }
                    ScreenRules.Verdict.LET_THROUGH -> activationPkg = p
                    ScreenRules.Verdict.PASS -> {}
                }
            }
        } catch (_: Exception) {
        } finally {
            roots.forEach { recycleNode(it.first) }
        }

        if (closed) {
            goHome(getString(R.string.protected_msg))
            return Scan(true)
        }
        return Scan(false, activationPkg)
    }

    private fun judge(root: AccessibilityNodeInfo, clockAutomatic: Boolean): ScreenRules.Verdict {
        val ourNames = listOf(getString(R.string.app_name), packageName)
        // Only looked for while the activate-admin screen may be let through.
        val adminMissing = !Hardening.isDeviceAdminActive(this)
        val asked = adminMissing && AdminActivation.asked(SystemClock.elapsedRealtime())
        val adminTexts = if (asked) {
            listOf(getString(R.string.admin_explanation), getString(R.string.admin_description))
        } else {
            emptyList()
        }
        val dates = if (clockAutomatic) dateNeedles else emptyList()

        val found = textsOn(root, ourNames + dates + adminTexts)
        return ScreenRules.verdict(
            namesUs = ourNames.any { it in found },
            dateScreen = dates.any { it in found },
            clockAutomatic = clockAutomatic,
            adminActivation = ScreenRules.isAdminActivation(adminMissing, asked, adminTexts.any { it in found })
        )
    }

    /** Which of [needles] appear in the text of this window. One walk for all of them. */
    private fun textsOn(root: AccessibilityNodeInfo, needles: List<String>): Set<String> {
        val found = HashSet<String>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        val recycled = ArrayList<AccessibilityNodeInfo>()
        stack.add(root)
        var visited = 0
        try {
            while (stack.isNotEmpty() && visited < 800 && found.size < needles.size) {
                val node = stack.removeLast()
                visited++
                try {
                    val text = node.text
                    val desc = node.contentDescription
                    for (needle in needles) {
                        if ((text != null && text.contains(needle, ignoreCase = true)) ||
                            (desc != null && desc.contains(needle, ignoreCase = true))
                        ) found.add(needle)
                    }
                    for (i in 0 until node.childCount) {
                        val child = node.getChild(i) ?: continue
                        stack.add(child)
                        recycled.add(child)
                    }
                } catch (_: Exception) {
                }
            }
        } finally {
            recycled.forEach { recycleNode(it) }
        }
        return found
    }

}
