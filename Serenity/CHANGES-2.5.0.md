# Serenity 2.5.0 (versionCode 13): Phase 3, close the ways around the block

## Changes per item

1. **Settings gap.** The 1.5 s caches are removed, not just cleared: every screen change is
   read again. The 700 ms watchdog checks protected screens whenever armed, not only during a
   block. Date & time still stays open while automatic time or zone is off.
2. **Device admin removed.** Serenity stays armed and posts a loud alert. Disarming works
   without the admin. While the admin is missing, the activate-admin screen is let through for
   5 minutes after you tap the checklist row in Serenity, and only that screen. That screen
   has an "Uninstall app" button, so the uninstall confirmation is now a protected screen.
3. **Free blocker.** Switching it off is: ask, wait the disarm delay, confirm within
   30 minutes. Works during a block. The switch-on dialog states the delay.
4. **Disarm delay.** Only 24 h and 3 days. Stored in minutes (`disarmMin`); old 3 h and 6 h
   become 24 h, 24 h and 72 h stay. Dialog text fixed (30 minutes, a block does not cancel).
5. **Clock plus reboot.** With automatic time off, time after a reboot is last trusted time
   plus time since boot.
6. **Releases per day.** While armed it can only go down, saved together with the other
   release settings.
7. **Self-repair.** With the grant below, an armed Serenity switches its accessibility service
   back on, or toggles it when it is listed but not connected. Other apps' services are kept.
   The 15 s screen lock remains the fallback (first lock delayed 5 s while a repair is tried).
   USB and wireless debugging are never touched.
8. Left to Phase 5.
9. **Tests.** New pure rules are in `GuardRules.kt`, tests in `GuardLogicTest.kt`. Three old
   tests in `ClockLogicTest.kt` changed because their rule changed, two added.

## Install (short Sunday window)

Build with the **Build APK** workflow *before* Sunday, then:

```
adb install -r app-release.apk
adb shell pm grant com.serenity.lock android.permission.WRITE_SECURE_SETTINGS
```

On Realme the second command may need "Disable permission monitoring" in Developer options.

## Check on the phone, outside a block

1. Serenity > Settings > "Self-repair" shows On.
2. Open Serenity's app info, also quickly after another Settings page. It must close.
3. `adb shell am force-stop com.serenity.lock`, press Home, wait a few seconds, repeat step 2.
   It must still close.
4. Optional, admin: remove the admin in safe mode, reboot. Serenity must still be armed and
   show the alert. Turn the admin on again from the checklist. If you tap "Uninstall app"
   there, never confirm; the confirmation should close by itself.

Do **not** switch the free blocker on just to try it: with a 72 h delay it takes 3 days to
switch off.

## Not verified

- No Gradle or R8 build (no Google Maven access here). Compiled with Kotlin 1.9.24 against
  android-34, resources linked with aapt2, 91 unit tests pass, and the real service code
  passed 49 scenarios against a simulated Android.
- Nothing ran on a phone. No independent review.
- ColorOS: whether the activate-admin screen shows Serenity's texts (it is recognised by
  them). Fallback: `adb shell dpm set-active-admin com.serenity.lock/.AdminReceiver`.
- ColorOS: whether it adds its own warning screen there, and how it treats the grant.

## Things to know

- With self-repair granted, switching the service off over adb needs
  `adb shell pm revoke com.serenity.lock android.permission.WRITE_SECURE_SETTINGS` first.
  Safe mode and factory reset are unchanged.
- With automatic time off, the app's clock falls behind by the time the phone was off, so
  blocks and waits end later until automatic time is on again.
- Free blocker plus disarm are two separate delays (6 days at 72 h).
- Not fixed (outside Phase 3): a clock set over adb is still accepted if automatic time is
  switched back on while offline.
- The protected-screen check now also runs outside blocks, so battery use rises a little.

# 2.5.1 - manual arming (versionCode 14)

Serenity no longer arms itself when the setup checklist is completed. It arms only when you tap
the arm row in Settings > Protection. An already armed blocker stays armed after the update.
