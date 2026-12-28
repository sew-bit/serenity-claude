package com.serenity.lock

/**
 * Pure rules of the guard: which protected screens are closed, and when the
 * accessibility service is switched back on. No Android code, so it is covered
 * by JVM unit tests.
 */

/** What happens to one window of a protected app while the blocker is armed. */
object ScreenRules {

    enum class Verdict {
        /** Send the user home. */
        CLOSE,

        /** The activate-admin screen: not closed, not even as a blocked app. */
        LET_THROUGH,

        /** Nothing to protect here; the blocking rules still apply. */
        PASS
    }

    /**
     * [dateScreen] is closed only while [clockAutomatic] (automatic time and
     * zone both on). Otherwise it stays open, so the clock can be fixed.
     */
    fun verdict(
        namesUs: Boolean,
        dateScreen: Boolean,
        clockAutomatic: Boolean,
        adminActivation: Boolean
    ): Verdict = when {
        adminActivation -> Verdict.LET_THROUGH
        dateScreen && clockAutomatic -> Verdict.CLOSE
        namesUs -> Verdict.CLOSE
        else -> Verdict.PASS
    }

    /**
     * The one exception to the protection: the admin is missing, the user just
     * asked Serenity to activate it, and the window shows Serenity's own admin
     * text.
     */
    fun isAdminActivation(adminMissing: Boolean, asked: Boolean, showsAdminText: Boolean): Boolean =
        adminMissing && asked && showsAdminText
}

/** Remembers that the user tapped "Device administrator" inside Serenity. */
object AdminActivation {

    /** How long the screen may be let through after the tap. */
    const val ASKED_MS = 5 * 60_000L

    /** The screen may not be readable yet right after the tap. */
    const val OPENING_MS = 2_000L

    /** Monotonic time of the tap, 0 = never. */
    @Volatile
    var askedAtMono = 0L

    fun asked(now: Long): Boolean = within(now, ASKED_MS)

    fun opening(now: Long): Boolean = within(now, OPENING_MS)

    private fun within(now: Long, ms: Long): Boolean {
        val at = askedAtMono
        return at != 0L && now >= at && now - at < ms
    }
}

/**
 * Losing the device administrator never switches the blocker off. An armed
 * blocker stays armed and says that something is missing.
 */
object AdminLoss {
    fun alertDue(armed: Boolean, adminActive: Boolean): Boolean = armed && !adminActive
}

/** The colon separated list of ENABLED_ACCESSIBILITY_SERVICES. */
object A11yList {

    private fun entries(list: String?): List<String> =
        list?.split(':')?.filter { it.isNotBlank() } ?: emptyList()

    /** "pkg/.Name" and "pkg/pkg.Name" are the same component. */
    private fun canonical(entry: String): String {
        val slash = entry.indexOf('/')
        if (slash < 0) return entry
        val pkg = entry.substring(0, slash)
        val cls = entry.substring(slash + 1)
        return pkg + "/" + (if (cls.startsWith(".")) pkg + cls else cls)
    }

    fun contains(list: String?, ours: String): Boolean =
        entries(list).any { canonical(it) == canonical(ours) }

    /** [list] with [ours] in it. The services of other apps are kept as they are. */
    fun with(list: String?, ours: String): String {
        val all = entries(list)
        return (if (contains(list, ours)) all else all + ours).joinToString(":")
    }

    /** [list] without [ours]. The services of other apps are kept as they are. */
    fun without(list: String?, ours: String): String =
        entries(list).filter { canonical(it) != canonical(ours) }.joinToString(":")
}

/** When and how the accessibility service is brought back. */
object Repair {

    enum class Action {
        NONE,

        /** Not switched on: add it to the list. */
        SWITCH_ON,

        /** Listed but not bound: take it out, then add it again. */
        TOGGLE
    }

    /** "Listed but not connected" is left to the system for this long first. */
    const val STUCK_MS = 15_000L

    /** A toggle restarts the binding, so it must not be repeated quickly. */
    const val RETOGGLE_MS = 60_000L

    /** The screen lock waits this long for the repair of a service that was running. */
    const val GRACE_MS = 5_000L

    fun action(
        armed: Boolean,
        connected: Boolean,
        switchedOn: Boolean,
        unboundForMs: Long,
        sinceToggleMs: Long
    ): Action = when {
        !armed || connected -> Action.NONE
        !switchedOn -> Action.SWITCH_ON
        unboundForMs >= STUCK_MS && sinceToggleMs >= RETOGGLE_MS -> Action.TOGGLE
        else -> Action.NONE
    }

    /**
     * How long after the service was lost the screen is first locked. Without
     * a possible repair, or before the service was ever seen: at once.
     */
    fun lockGraceMs(repairPossible: Boolean, wasRunning: Boolean): Long =
        if (repairPossible && wasRunning) GRACE_MS else 0L
}
