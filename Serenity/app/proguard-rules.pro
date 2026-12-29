# Serenity keeps no reflection based code, the defaults of AGP are enough.
# Keep the accessibility service and the admin receiver (they are referenced
# from the manifest only, but R8 must not strip their entry points).
-keep class com.serenity.lock.BlockerService { *; }
-keep class com.serenity.lock.AdminReceiver { *; }
-keep class com.serenity.lock.BootReceiver { *; }
-keep class com.serenity.lock.NotificationFilter { *; }
