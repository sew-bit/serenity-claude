# Signed release builds (Phase 1)

Every build must be signed with the same key, or Android refuses to install it
over the previous one.

## 1. Create the key (once, on your computer)

Run this outside the project folder. `keytool` comes with any JDK.

```bash
keytool -genkeypair -v -keystore serenity.jks -alias serenity -keyalg RSA -keysize 2048 -validity 10000
```

Back up `serenity.jks` and its password in two places. If either is lost, the
next build cannot install over the old one.

## 2. Add two GitHub secrets

Repository -> Settings -> Secrets and variables -> Actions -> New repository secret.

| Name | Value |
|---|---|
| `SERENITY_KEYSTORE_PASSWORD` | the password you chose |
| `SERENITY_KEYSTORE_BASE64` | the key file as text, from the command below |

```bash
base64 -w0 serenity.jks                                                  # Linux
base64 -i serenity.jks                                                   # macOS
[Convert]::ToBase64String([IO.File]::ReadAllBytes("$PWD\serenity.jks"))   # Windows PowerShell
```

## 3. Build

Push to `main`, or run **Build APK** from the Actions tab. Download the
`serenity-apk` artifact, which holds `app-release.apk`.

## 4. Move from the old debug build (once)

The old build has a different key, so it must be uninstalled. This erases all
settings and history.

1. Write down or screenshot: More blocks, weekly schedule, disarm delay,
   emergency release and strict night mode. **Export does not include these.**
   It only saves the nightly hours, the apps that are on and the Emergency apps.
   This build has no button to add a More block or to turn the weekly schedule
   on, so **those two cannot be restored** after a fresh install.
2. Export your settings and keep the file outside the app.
3. Turn off the free blocker. If strict night mode is on, request its unlock
   (6 h with the phone on, then confirm within 1 h).
4. Outside any block or ZONE, request disarm. Wait out the delay, then confirm
   within 30 minutes, again outside a block.
5. Remove Serenity as device admin, then uninstall it.
6. Install over USB: `adb install app-release.apk`. This also avoids Android 13
   blocking accessibility access for APKs installed by tapping the file.
7. Redo the checklist, import the file, and re-enter the disarm delay,
   emergency release and strict night mode.

## 5. Check that Phase 1 is done

Run the workflow a second time and install that APK with
`adb install -r app-release.apk`. It must install without uninstalling, and your
settings must still be there. Do this **before** you arm the blocker again.
