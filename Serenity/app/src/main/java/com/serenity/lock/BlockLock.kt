package com.serenity.lock

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/**
 * Per-block lock. Locked (the default) keeps the old rule: while armed a block
 * can only get stricter. Unlocking takes notice, counted as served time, so
 * changing the clock or keeping the phone off does not shorten it.
 */
object BlockLock {
    private const val NOTICE_MS = 6 * 60 * 60_000L

    fun waitMs(c: Context): Long =
        maxOf(NOTICE_MS, Disarm.WAITS_MIN[Prefs.disarmDelayIdx(c)].toLong() * 60_000L)

    /** Null = locked, 0 = unlocked, otherwise time until unlocked. */
    fun left(c: Context, id: Long): Long? {
        val p = Prefs.sp(c)
        if (!p.contains("unlockLeft_$id")) return null
        val mono = SystemClock.elapsedRealtime()
        val boot = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val anchor = p.getLong("unlockMono_$id", mono)
        val rebooted = mono < anchor || boot != p.getInt("unlockBoot_$id", boot)
        val passed = if (rebooted) mono else mono - anchor
        val left = (p.getLong("unlockLeft_$id", 0L) - passed).coerceAtLeast(0L)
        save(c, id, left)
        return left
    }

    fun locked(c: Context, id: Long) = left(c, id) != 0L

    fun startUnlock(c: Context, id: Long) = save(c, id, waitMs(c))

    fun lock(c: Context, id: Long) {
        Prefs.sp(c).edit().remove("unlockLeft_$id").remove("unlockMono_$id")
            .remove("unlockBoot_$id").apply()
    }

    private fun save(c: Context, id: Long, left: Long) {
        Prefs.sp(c).edit()
            .putLong("unlockLeft_$id", left)
            .putLong("unlockMono_$id", SystemClock.elapsedRealtime())
            .putInt("unlockBoot_$id", Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1))
            .apply()
    }
}
