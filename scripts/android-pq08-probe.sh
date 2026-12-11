#!/bin/sh
# Runs the opt-in PQ-08 Android TLS probe against a relay that is already
# running (and, for the group evidence, through scripts/pq08-tls-tap.py).
#
# Usage:
#   scripts/android-pq08-probe.sh <https-url-reachable-from-the-device> <pin> [serial]
#
# The pin is the SHA-256 of the served certificate DER in lower-case hex; the
# relay prints it at startup as "TLS fingerprint: ...". The app under test must
# be the debug build (application id com.syna.app.glass) and its androidTest APK
# must be installed:
#
#   cd android
#   ./gradlew --no-daemon :app:assembleDebug :app:assembleDebugAndroidTest
#   adb -s emulator-5556 install -r app/build/outputs/apk/debug/app-debug.apk
#   adb -s emulator-5556 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
#
# The probe asserts TLS 1.3, the pin match, rejection of a wrong pin, and reports
# whatever per-session group API the platform exposes (none on API 30). Read the
# results with: adb -s <serial> logcat -d -s PQ08:I
set -eu

if [ "$#" -lt 2 ]; then
    echo "usage: $0 <https-url-reachable-from-the-device> <pin> [serial]" >&2
    exit 2
fi

URL="$1"
PIN="$2"
SERIAL="${3:-}"
ADB="${ADB:-adb}"

if [ -n "$SERIAL" ]; then
    ADB="$ADB -s $SERIAL"
fi

# shellcheck disable=SC2086
exec $ADB shell am instrument -w \
    -e class com.syna.app.data.Pq08TlsProbeInstrumentedTest \
    -e pq08ServerUrl "$URL" \
    -e pq08Pin "$PIN" \
    com.syna.app.glass.test/androidx.test.runner.AndroidJUnitRunner
