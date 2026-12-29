# Serenity 2.5.2 (versionCode 15)

1. **Notification panel** stays open during a block. Notifications of apps that are off are
   snoozed until the block ends. Needs one command, once:
   `adb shell cmd notification allow_listener com.serenity.lock/com.serenity.lock.NotificationFilter`
   Without it the panel behaves as before.
2. **Opening documents** (MJ PDF and others): the system file picker stays open during a block.
3. **Off means off** in every block, More blocks included.

Install: `adb install -r app-release.apk`, then the command above.
Not tested on a phone.
