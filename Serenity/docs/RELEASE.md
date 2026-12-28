# Signed release builds

The signing key is in the project (`app/serenity.keystore`). There is no key to
create and no GitHub secret to add.

Keep the repository **private**: anyone with this file can sign an update that
installs over your Serenity and keeps its permissions.

## Build

Push to `main`, or run **Build APK** from the Actions tab. Download the
`serenity-apk` artifact, which holds `app-release.apk`.

## Move from a build signed with another key (once)

Android will not install over it, so it must be uninstalled. This erases all
settings and history.

1. Write down or screenshot: More blocks, weekly schedule, disarm delay,
   emergency release and strict night mode. **Export does not include these.**
   It only saves the nightly hours, the apps that are on and the Emergency apps.
   This build has no button to add a More block or to turn the weekly schedule
   on, so **those two cannot be restored** after a fresh install.
2. Export your settings and keep the file outside the app.
3. Turn off the free blocker (request, wait the disarm delay, confirm). If
   strict night mode is on, request its unlock (6 h with the phone on, then
   confirm within 1 h).
4. Outside any block or ZONE, request disarm. Wait out the delay, then confirm
   within 30 minutes, again outside a block.
5. Remove Serenity as device admin, then uninstall it.
6. Install over USB: `adb install app-release.apk`. This also avoids Android 13
   blocking accessibility access for APKs installed by tapping the file.
7. Redo the checklist, import the file, and re-enter the disarm delay,
   emergency release and strict night mode.

## Check that updates work

Run the workflow a second time and install that APK with
`adb install -r app-release.apk`. It must install without uninstalling, and your
settings must still be there. Do this **before** you arm the blocker again.
