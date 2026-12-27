#!/bin/sh
# Installs Serenity over ADB.
#
# Google Play Protect blocks the sideload of any app with an accessibility
# service or a device administrator - Serenity has both, so the normal install
# is stopped with "App blocked to protect your device". Installing over ADB
# skips that check (it only works with USB debugging enabled).
#
#   1. Phone: Settings -> About phone -> tap "Build number" 7 times
#              -> Developer options -> USB debugging ON
#   2. Phone: connect the cable and accept the debugging prompt
#   3. Run:   ./install-apk.sh
set -e

APK_DIR=$(dirname "$0")

# Find the debug APK. It may sit next to this script or in the Gradle output.
APK=""
for candidate in \
    "$APK_DIR/app-debug.apk" \
    "$APK_DIR/Serenity-2.4.1-debug.apk" \
    "$APK_DIR/app/build/outputs/apk/debug/app-debug.apk"
do
    if [ -f "$candidate" ]; then
        APK="$candidate"
        break
    fi
done

if [ -z "$APK" ]; then
    echo "APK not found."
    echo "Build it first (./gradlew assembleDebug) or download the"
    echo "'serenity-apk' artifact from GitHub Actions and extract"
    echo "app-debug.apk from the ZIP. The ZIP itself cannot be installed."
    exit 1
fi

# Sanity check: a real APK is a ZIP that contains AndroidManifest.xml.
if ! unzip -l "$APK" 2>/dev/null | grep -q "AndroidManifest.xml"; then
    echo "ERROR: $APK does not look like an APK (missing AndroidManifest.xml)."
    echo "If you downloaded it from GitHub Actions, the artifact is a ZIP -"
    echo "extract app-debug.apk from it first."
    exit 1
fi

if ! command -v adb >/dev/null 2>&1; then
    echo "adb not found - install the Android platform tools first:"
    echo "  https://developer.android.com/releases/platform-tools"
    exit 1
fi

echo "Installing $APK"
echo "Waiting for the phone..."
adb wait-for-device

if [ -z "$(adb shell pm list packages | grep com.serenity.lock)" ]; then
    echo "Installing Serenity..."
    adb install "$APK"
else
    echo "Updating Serenity..."
    adb install -r "$APK"
fi

if adb shell pm list packages | grep -q com.detox.lock; then
    echo ""
    echo "WARNING: the old Detox Lock is still installed. Uninstall it -"
    echo "two blockers fight over the accessibility service."
fi

echo ""
echo "Done. Now open Serenity on the phone and work through the checklist:"
echo "  accessibility service -> device administrator -> battery optimisation"
echo "  -> default home app -> schedule -> apps on/off."
echo "  The blocker arms itself and follows the schedule from now on."
