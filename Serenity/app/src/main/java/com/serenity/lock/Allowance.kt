package com.serenity.lock

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Pure rules of the weekly window and the daily allowance. */
object WeeklyRules {
    const val DAY_MS = 30 * 60_000L
    const val CHUNK_MS = 5 * 60_000L

    /** Sunday 17:00 in minutes of a week that starts on Monday 00:00. */
    private const val OPEN = 6 * 1440 + 17 * 60
    private const val LENGTH = 15

    fun free(weekMinute: Int): Boolean = weekMinute in OPEN until OPEN + LENGTH

    fun minutesToFree(weekMinute: Int): Int = Math.floorMod(OPEN - weekMinute, 7 * 1440)

    /** Only a later day refills, so turning the date back gives nothing. */
    fun left(today: Long, usedDay: Long, used: Long): Long =
        if (today > usedDay) DAY_MS else (DAY_MS - used).coerceAtLeast(0L)

    /** Screens that stay closed even while allowance time runs. */
    fun opens(pkg: String): Boolean = listOf(
        "settings", "installer", "safecenter", "securitycenter", "phonemanager", "appmanager"
    ).none { pkg.contains(it, ignoreCase = true) }
}

/**
 * 30 minutes a day in 5 minute pieces. A piece is charged when it starts, so a
 * reboot gives nothing back; stopping returns the unused part.
 */
object Allowance {
    private fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun left(c: Context): Long = Prefs.sp(c).let {
        WeeklyRules.left(TrustedClock.localDay(c), it.getLong("alwDay", 0L), it.getLong("alwUsed", 0L))
    }

    /** Time left in the running piece, 0 when none runs. */
    fun running(c: Context): Long {
        val p = Prefs.sp(c)
        val end = p.getLong("alwEnd", 0L)
        if (end == 0L || p.getInt("alwBoot", -1) != boot(c)) return 0L
        return (end - SystemClock.elapsedRealtime()).coerceIn(0L, WeeklyRules.CHUNK_MS)
    }

    fun start(c: Context): Boolean {
        val left = left(c)
        val piece = minOf(WeeklyRules.CHUNK_MS, left)
        if (piece <= 0L || running(c) > 0L) return false
        val day = maxOf(TrustedClock.localDay(c), Prefs.sp(c).getLong("alwDay", 0L))
        Prefs.sp(c).edit()
            .putLong("alwDay", day)
            .putLong("alwUsed", WeeklyRules.DAY_MS - left + piece)
            .putLong("alwEnd", SystemClock.elapsedRealtime() + piece)
            .putInt("alwBoot", boot(c))
            .apply()
        return true
    }

    fun stop(c: Context) {
        val back = running(c)
        val p = Prefs.sp(c)
        p.edit().putLong("alwUsed", (p.getLong("alwUsed", 0L) - back).coerceAtLeast(0L))
            .remove("alwEnd").apply()
    }

    /** True once, when a piece has just run out. */
    fun takeExpired(c: Context): Boolean {
        if (!Prefs.sp(c).contains("alwEnd") || running(c) > 0L) return false
        val sameBoot = Prefs.sp(c).getInt("alwBoot", -1) == boot(c)
        Prefs.sp(c).edit().remove("alwEnd").apply()
        return sameBoot
    }

    /** Allowance lifts only the schedule: never a Zone or the free blocker. */
    fun opens(c: Context, pkg: String): Boolean =
        running(c) > 0L && WeeklyRules.opens(pkg) && Prefs.blockReason(c) == BlockLogic.Block.SCHEDULE
}
