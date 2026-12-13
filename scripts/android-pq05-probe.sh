#!/bin/sh
# Runs the opt-in PQ-05 Android server-hello probe against a relay that is
# already running (directly, or through scripts/pq05-hello-tap.py for the v1
# downgrade case).
#
# Usage:
#   scripts/android-pq05-probe.sh <https-url-reachable-from-the-device> <pin> [v2|v1] [serial]
#
# The pin is the SHA-256 of the served certificate DER in lower-case hex; the
# relay prints it at startup as "TLS fingerprint: ...". The tap terminates TLS
# with the relay's own certificate, so the same pin works through it. `v2`
# expects both signatures to verify and asserts every negative case the probe
# can build locally; `v1` expects a stripped v1 response to be refused.
#
# The app under test must be the debug build (application id com.syna.app.glass)
# and its androidTest APK must be installed:
#
#   cd android
#   ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
#   adb -s emulator-5556 install -r app/build/outputs/apk/debug/app-debug.apk
#   adb -s emulator-5556 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
#
# Read the results with: adb -s <serial> logcat -d -s PQ05:I
set -eu

if [ "$#" -lt 2 ]; then
    echo "usage: $0 <https-url-reachable-from-the-device> <pin> [v2|v1] [serial]" >&2
    exit 2
fi

URL="$1"
PIN="$2"
EXPECT="${3:-v2}"
SERIAL="${4:-}"
ADB="${ADB:-adb}"

if [ -n "$SERIAL" ]; then
    ADB="$ADB -s $SERIAL"
fi

# shellcheck disable=SC2086
exec $ADB shell am instrument -w \
    -e class com.syna.app.data.Pq05ServerHelloProbeInstrumentedTest \
    -e pq05ServerUrl "$URL" \
    -e pq05Pin "$PIN" \
    -e pq05Expect "$EXPECT" \
    com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
