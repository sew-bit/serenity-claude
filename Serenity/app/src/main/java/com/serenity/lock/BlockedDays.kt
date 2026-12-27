package com.serenity.lock

import android.content.Context
import android.os.SystemClock
import java.util.TimeZone

/** Counts the days on which blocking was in force for 23 hours or more. */
object BlockedDays {
    private const val FULL = 23 * 60

    fun count(c: Context): Int = Prefs.sp(c).getStringSet("bdFull", emptySet())!!.size

    /** Forget the last reading, so time while disarmed is never counted. */
    fun reset(c: Context) {
        Prefs.sp(c).edit().remove("bdAt").apply()
    }

    fun tick(c: Context) {
        if (!Prefs.armed(c)) return reset(c)
        val p = Prefs.sp(c)
        val utc = TrustedClock.now(c)
        val now = (utc + TimeZone.getDefault().getOffset(utc)) / 60_000L
        val mono = SystemClock.elapsedRealtime()
        val held = Prefs.strictActive(c) || Prefs.freeBlocker(c)
        val released = Prefs.scheduledNow(c) && !Prefs.blockingNow(c)

        val last = p.getLong("bdAt", -1L)
        if (last == now) return

        var day = p.getLong("bdDay", -1L)
        var mins = p.getInt("bdMins", 0)
        val full = HashSet(p.getStringSet("bdFull", emptySet())!!)
        val lastMono = p.getLong("bdMono", 0L)
        // No credit across a reboot, a release or a clock jump.
        if (last in 0 until now && mono >= lastMono && now - last <= (mono - lastMono) / 60_000L + 2 &&
            !released && !p.getBoolean("bdReleased", false)
        ) {
            val main = if (Prefs.weeklyOn(c)) Prefs.weeklyPlan(c)
            else Weekly.uniform(Prefs.start(c), Prefs.end(c))
            val plans = listOf(main) + Prefs.extraBlocks(c).map { it.plan() }
            val heldThrough = held && p.getBoolean("bdHeld", false)
            for (t in last until now) {
                val d = t / 1440
                val dow = ((d + 3) % 7).toInt() // day 0 was a Thursday
                val m = (t % 1440).toInt()
                if (d != day) { day = d; mins = 0 }
                if (heldThrough || plans.any { Weekly.blocked(it, dow, m) }) mins++
                if (mins >= FULL) full.add(d.toString())
            }
        }

        p.edit()
            .putLong("bdAt", now).putLong("bdMono", mono).putLong("bdDay", day)
            .putInt("bdMins", mins).putStringSet("bdFull", full)
            .putBoolean("bdHeld", held).putBoolean("bdReleased", released)
            .apply()
    }
}
