package com.serenity.lock

import com.serenity.lock.ScreenRules.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Tests of the rules that close the ways around the block. */
class GuardLogicTest {

    private val H = 3_600_000L

    // ----------------------------------------------------- protected screens

    private fun verdict(
        namesUs: Boolean = false, date: Boolean = false,
        clockAuto: Boolean = true, activation: Boolean = false
    ) = ScreenRules.verdict(namesUs, date, clockAuto, activation)

    @Test
    fun `a screen that names the app is closed`() {
        assertEquals(Verdict.CLOSE, verdict(namesUs = true))
        assertEquals(Verdict.CLOSE, verdict(namesUs = true, clockAuto = false))
        assertEquals(Verdict.PASS, verdict())
    }

    @Test
    fun `date and time stays open only while automatic time or zone is off`() {
        assertEquals(Verdict.CLOSE, verdict(date = true))
        assertEquals(Verdict.PASS, verdict(date = true, clockAuto = false))
    }

    @Test
    fun `only the asked for admin screen is let through while admin is missing`() {
        assertTrue(ScreenRules.isAdminActivation(adminMissing = true, asked = true, showsAdminText = true))
        assertFalse(ScreenRules.isAdminActivation(adminMissing = false, asked = true, showsAdminText = true))
        assertFalse(ScreenRules.isAdminActivation(adminMissing = true, asked = false, showsAdminText = true))
        // any other screen that names the app: the app page, the accessibility page
        assertFalse(ScreenRules.isAdminActivation(adminMissing = true, asked = true, showsAdminText = false))
        assertEquals(Verdict.LET_THROUGH, verdict(namesUs = true, activation = true))
    }

    @Test
    fun `asking for the admin screen lapses`() {
        val before = AdminActivation.askedAtMono
        try {
            AdminActivation.askedAtMono = 0
            assertFalse(AdminActivation.asked(1000))
            AdminActivation.askedAtMono = 10_000
            assertTrue(AdminActivation.asked(10_000))
            assertTrue(AdminActivation.opening(11_999))
            assertFalse(AdminActivation.opening(12_000))
            assertTrue(AdminActivation.asked(10_000 + AdminActivation.ASKED_MS - 1))
            assertFalse(AdminActivation.asked(10_000 + AdminActivation.ASKED_MS))
        } finally {
            AdminActivation.askedAtMono = before
        }
    }

    @Test
    fun `a missing admin raises an alert while armed`() {
        assertTrue(AdminLoss.alertDue(armed = true, adminActive = false))
        assertFalse(AdminLoss.alertDue(armed = true, adminActive = true))
        assertFalse(AdminLoss.alertDue(armed = false, adminActive = false))
    }

    // ---------------------------------------------------------- free blocker

    @Test
    fun `the free blocker goes off only after the disarm delay`() {
        val at = 1000L
        val wait = Disarm.waitMs(0)
        assertEquals(FreeOff.State.NOT_REQUESTED, FreeOff.state(0, 500 * H, 0))
        assertEquals(FreeOff.State.WAITING, FreeOff.state(at, at, 0))
        assertEquals(FreeOff.State.WAITING, FreeOff.state(at, at + wait - 1, 0))
        assertEquals(FreeOff.State.READY, FreeOff.state(at, at + wait, 0))
        assertEquals(FreeOff.State.READY, FreeOff.state(at, at + wait + Disarm.CONFIRM_WINDOW_MS, 0))
        assertEquals(FreeOff.State.LAPSED, FreeOff.state(at, at + wait + Disarm.CONFIRM_WINDOW_MS + 1, 0))
        // the longer delay applies when it is chosen
        assertEquals(FreeOff.State.WAITING, FreeOff.state(at, at + wait, 1))
    }

    @Test
    fun `a request from the future keeps waiting`() {
        assertEquals(FreeOff.State.WAITING, FreeOff.state(100 * H, 1 * H, 0))
    }

    // ---------------------------------------------------------- disarm delay

    @Test
    fun `the shortest disarm delay is a day`() {
        assertTrue(Disarm.WAITS_MIN.all { it >= 24 * 60 })
    }

    @Test
    fun `a delay stored by 2_4_1 keeps its value or gets longer`() {
        fun minutes(oldIdx: Int?) = Disarm.WAITS_MIN[Disarm.storedIdx(null, oldIdx)]
        assertEquals(1440, minutes(0)) // 3 hours
        assertEquals(1440, minutes(1)) // 6 hours
        assertEquals(1440, minutes(2)) // 24 hours stays 24 hours
        assertEquals(4320, minutes(3)) // 3 days stays 3 days
        assertEquals(1440, minutes(null))
        assertEquals(4320, minutes(99))
        assertEquals(1440, minutes(-1))
    }

    @Test
    fun `a delay stored in minutes wins and is never shortened`() {
        fun minutes(m: Int) = Disarm.WAITS_MIN[Disarm.storedIdx(m, 0)]
        assertEquals(1440, minutes(1440))
        assertEquals(4320, minutes(4320))
        assertEquals(4320, minutes(2000))
        assertEquals(4320, minutes(100_000))
        assertEquals(1440, minutes(0))
    }

    // ------------------------------------------------------- releases per day

    private val cfg = Release.Config(true, 2, 15, Release.Strictness.STANDARD)

    @Test
    fun `while armed the releases per day can only get fewer`() {
        assertTrue(Release.changeAllowed(true, cfg, 2, cfg, 1))
        assertTrue(Release.changeAllowed(true, cfg, 1, cfg, 1))
        assertFalse(Release.changeAllowed(true, cfg, 1, cfg, 2))
        // not even together with switching the release off
        assertFalse(Release.changeAllowed(true, cfg, 1, cfg.copy(enabled = false), 2))
        // the other rules still hold
        assertFalse(Release.changeAllowed(true, cfg, 2, cfg.copy(minutes = 60), 1))
        assertTrue(Release.changeAllowed(false, cfg, 1, cfg, 2))
    }

    // ------------------------------------------------------------ self-repair

    private val ours = "com.serenity.lock/com.serenity.lock.BlockerService"
    private val other = "com.example.reader/com.example.reader.ReadService"

    @Test
    fun `adding our service keeps the services of other apps`() {
        assertEquals(ours, A11yList.with(null, ours))
        assertEquals(ours, A11yList.with("", ours))
        assertEquals("$other:$ours", A11yList.with(other, ours))
        assertEquals("$ours:$other", A11yList.with("$ours:$other", ours))
        // the short form is the same service and is not added twice
        val short = "com.serenity.lock/.BlockerService"
        assertTrue(A11yList.contains("$other:$short", ours))
        assertEquals("$other:$short", A11yList.with("$other:$short", ours))
    }

    @Test
    fun `removing our service keeps the services of other apps`() {
        assertEquals(other, A11yList.without("$ours:$other", ours))
        assertEquals("", A11yList.without(ours, ours))
        assertEquals(other, A11yList.without(other, ours))
        assertEquals("", A11yList.without(null, ours))
        assertFalse(A11yList.contains(other, ours))
    }

    private fun action(
        armed: Boolean = true, connected: Boolean = false, on: Boolean = true,
        unbound: Long = 0, sinceToggle: Long = Long.MAX_VALUE
    ) = Repair.action(armed, connected, on, unbound, sinceToggle)

    @Test
    fun `nothing is repaired while disarmed or while it runs`() {
        assertEquals(Repair.Action.NONE, action(armed = false, on = false))
        assertEquals(Repair.Action.NONE, action(connected = true, on = false))
    }

    @Test
    fun `a service that is switched off is switched on at once`() {
        assertEquals(Repair.Action.SWITCH_ON, action(on = false))
    }

    @Test
    fun `listed but not connected is toggled after a while and not too often`() {
        assertEquals(Repair.Action.NONE, action(unbound = Repair.STUCK_MS - 1))
        assertEquals(Repair.Action.TOGGLE, action(unbound = Repair.STUCK_MS))
        assertEquals(Repair.Action.NONE, action(unbound = H, sinceToggle = Repair.RETOGGLE_MS - 1))
        assertEquals(Repair.Action.TOGGLE, action(unbound = H, sinceToggle = Repair.RETOGGLE_MS))
    }

    @Test
    fun `the screen lock stays the fallback`() {
        // no grant or a refused write: at once, as before
        assertEquals(0L, Repair.lockGraceMs(repairPossible = false, wasRunning = true))
        // not seen yet, for example after a restart: at once, as before
        assertEquals(0L, Repair.lockGraceMs(repairPossible = true, wasRunning = false))
        // a repair of a running service gets a few seconds, then the lock comes anyway
        assertEquals(Repair.GRACE_MS, Repair.lockGraceMs(repairPossible = true, wasRunning = true))
        assertTrue(Repair.GRACE_MS <= 5_000L)
    }

    @Test
    fun snoozeRunsToTheEndOfTheBlock() {
        assertEquals(60 * 60_000L, Schedule.msUntil(16 * 60, 17 * 60))
        assertEquals(8 * 60 * 60_000L, Schedule.msUntil(22 * 60, 6 * 60))
        assertEquals(24 * 60 * 60_000L, Schedule.msUntil(600, 600))
    }

    @Test
    fun weeklyWindowAndAllowance() {
        assertEquals(true, WeeklyRules.free(6 * 1440 + 17 * 60))
        assertEquals(false, WeeklyRules.free(6 * 1440 + 17 * 60 + 15))
        assertEquals(1, WeeklyRules.minutesToFree(6 * 1440 + 17 * 60 - 1))
        assertEquals(0L, WeeklyRules.left(10, 10, WeeklyRules.DAY_MS))
        assertEquals(0L, WeeklyRules.left(9, 10, WeeklyRules.DAY_MS))
        assertEquals(WeeklyRules.DAY_MS, WeeklyRules.left(11, 10, WeeklyRules.DAY_MS))
        assertEquals(false, WeeklyRules.opens("com.android.settings"))
    }
}
