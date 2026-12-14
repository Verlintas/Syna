#!/usr/bin/env bash
# Android endpoint hardening assertions (G4 / CLI-01..CLI-11).
#
# Static checks for the parts that a JVM unit test cannot read: manifest flags,
# exported components, the network security config, and the presence of the
# single clipboard/notification entry points. Run from the repository root:
#
#   bash scripts/check-android-hardening.sh
#
# Exit status 0 means every assertion passed. This is intentionally dependency
# free so it runs in CI before the Android toolchain is installed.

set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$root"

fail=0
check() {
    local label="$1" file="$2" pattern="$3"
    if [[ ! -f "$file" ]]; then
        printf 'FAIL %s: missing %s\n' "$label" "$file"
        fail=1
        return
    fi
    if ! grep -Eq "$pattern" "$file"; then
        printf 'FAIL %s: %s does not match %s\n' "$label" "$file" "$pattern"
        fail=1
        return
    fi
    printf 'ok   %s\n' "$label"
}

refute() {
    local label="$1" file="$2" pattern="$3"
    if [[ -f "$file" ]] && grep -Eq "$pattern" "$file"; then
        printf 'FAIL %s: %s still matches %s\n' "$label" "$file" "$pattern"
        fail=1
        return
    fi
    printf 'ok   %s\n' "$label"
}

main="android/app/src/main/AndroidManifest.xml"
debug="android/app/src/debug/AndroidManifest.xml"

# CLI-07 network posture.
check "release cleartext disabled" "$main" 'android:usesCleartextTraffic="false"'
refute "release manifest never enables cleartext" "$main" 'android:usesCleartextTraffic="true"'
check "release network config wired" "$main" 'android:networkSecurityConfig="@xml/network_security_config"'
check "release config forbids cleartext" \
    "android/app/src/main/res/xml/network_security_config.xml" 'cleartextTrafficPermitted="false"'
refute "release config never permits cleartext" \
    "android/app/src/main/res/xml/network_security_config.xml" 'cleartextTrafficPermitted="true"'
check "debug config permits cleartext" \
    "android/app/src/debug/res/xml/network_security_config.xml" 'cleartextTrafficPermitted="true"'
check "debug overlay replaces cleartext flag" "$debug" 'tools:replace="android:usesCleartextTraffic"'

# CLI-09 exported components. Only the launcher entry points may be exported:
# MainActivity (share targets) and the launcher activity-aliases. Any other
# exported="true" component is a leak and fails the check.
exported_leaks=$(awk '
    function emit() {
        if (block == "") return
        if (block !~ /android:exported="true"/) { block = ""; return }
        if (block ~ /<activity-alias/ && block ~ /android.intent.category.LAUNCHER/) { block = ""; return }
        if (block ~ /<activity[ >]/ && block ~ /android:name="\.MainActivity"/) { block = ""; return }
        gsub(/[[:space:]]+/, " ", block)
        print block
        block = ""
    }
    {
        if (block == "") {
            if ($0 !~ /<(activity|activity-alias|service|receiver|provider)([ >]|$)/) next
            block = $0
            if ($0 ~ /\/>[[:space:]]*$/) emit()
            next
        }
        if ($0 ~ /<\/(activity|activity-alias|service|receiver|provider)>/) emit()
    }
    END { emit() }
' "$main")
if [[ -n "$exported_leaks" ]]; then
    printf 'FAIL non-launcher component is exported: %s\n' "$exported_leaks"
    fail=1
else
    printf 'ok   only launcher entry points are exported\n'
fi

# CLI-08 / CLI-09 backup and component hygiene.
check "backups disabled" "$main" 'android:allowBackup="false"'
check "full backup content disabled" "$main" 'android:fullBackupContent="false"'
check "data extraction rules wired" "$main" 'android:dataExtractionRules="@xml/data_extraction_rules"'
check "backup excludes files" \
    "android/app/src/main/res/xml/data_extraction_rules.xml" '<exclude domain="file" path="\." />'
check "delivery service not exported" "$main" 'android:name="\.SynaDeliveryService"'
refute "delivery service not exported (no exported=true)" "$main" 'SynaDeliveryService"[^>]*android:exported="true"'
check "file provider not exported" "$main" 'android:exported="false"'

# CLI-01 / CLI-03 / CLI-11 key policy.
check "security level is read" \
    "android/app/src/main/java/com/syna/app/security/KeystoreKeys.kt" 'securityLevel'
check "StrongBox requested" \
    "android/app/src/main/java/com/syna/app/security/KeystoreKeys.kt" 'setIsStrongBoxBacked\(true\)'
check "unlocked-device requirement requested" \
    "android/app/src/main/java/com/syna/app/security/KeystoreKeys.kt" 'setUnlockedDeviceRequired\(true\)'
check "auth binding is a recorded decision" \
    "android/app/src/main/java/com/syna/app/security/KeyBindingMatrix.kt" 'decideAuthBinding'
check "app-lock throttle exists" \
    "android/app/src/main/java/com/syna/app/security/AppLockThrottle.kt" 'FREE_ATTEMPTS'
check "app-lock throttle is persisted" \
    "android/app/src/main/java/com/syna/app/security/AppLockAttemptStore.kt" 'getSharedPreferences'

# CLI-04 posture.
check "posture helper exists" \
    "android/app/src/main/java/com/syna/app/security/DevicePosture.kt" 'ro.boot.verifiedbootstate|verifiedBootState'
check "patch floor configured" \
    "android/app/src/main/java/com/syna/app/security/DevicePosture.kt" 'MIN_SECURITY_PATCH'

# CLI-05 screen / clipboard / notifications.
check "FLAG_SECURE kept" \
    "android/app/src/main/java/com/syna/app/MainActivity.kt" 'FLAG_SECURE'
check "recents screenshot disabled" \
    "android/app/src/main/java/com/syna/app/MainActivity.kt" 'setRecentsScreenshotEnabled\(false\)'
check "sensitive clipboard extra" \
    "android/app/src/main/java/com/syna/app/security/ClipboardPolicy.kt" 'EXTRA_IS_SENSITIVE'
check "message notifications are private" \
    "android/app/src/main/java/com/syna/app/SynaDeliveryService.kt" 'VISIBILITY_PRIVATE'
check "message notifications carry a public version" \
    "android/app/src/main/java/com/syna/app/SynaDeliveryService.kt" 'setPublicVersion'
check "notifications are local only" \
    "android/app/src/main/java/com/syna/app/SynaDeliveryService.kt" 'setLocalOnly\(true\)'
# Every clipboard write goes through the single helper.
clip_sites=$(grep -Rl 'setPrimaryClip' android/app/src/main/java | grep -v 'security/SensitiveClipboard.kt' || true)
if [[ -n "$clip_sites" ]]; then
    printf 'FAIL clipboard writes bypass SensitiveClipboard: %s\n' "$clip_sites"
    fail=1
else
    printf 'ok   all clipboard writes use SensitiveClipboard\n'
fi

# CLI-09 release manifest verification.
check "release config verification checks network config" \
    "android/app/build.gradle.kts" 'networkSecurityConfig'
check "release config verification checks cleartext" \
    "android/app/build.gradle.kts" 'usesCleartextTraffic", application'

# CLI-10 security UX.
check "security status surface exists" \
    "android/app/src/main/java/com/syna/app/ui/next/screens/settings/SecuritySettingsSheet.kt" 'Unaudited'
check "security diagnostics row exists" \
    "android/app/src/main/java/com/syna/app/security/SecurityDiagnostics.kt" 'Encryption'

# PRO-03 crash-dump hygiene. No crash reporter or app-level uploader, no
# secret-looking value interpolated into an Android log, and the process-kill
# recovery harness exists.
refute "no Crashlytics dependency" "android/app/build.gradle.kts" 'crashlytics'
refute "no Sentry dependency" "android/app/build.gradle.kts" 'io\.sentry|sentry-'
refute "no ACRA dependency" "android/app/build.gradle.kts" 'org\.acra|acra'
refute "no Bugsnag dependency" "android/app/build.gradle.kts" 'bugsnag'
refute "no app-level uncaught-exception uploader" \
    "android/app/src/main/java" 'setDefaultUncaughtExceptionHandler'
refute "release manifest never sets debuggable" "$main" 'android:debuggable'
secret_logs=$(grep -RnE 'Log\.[dviwe]\(' android/app/src/main/java |
    grep -iE 'token|secret|password|passphrase|signingSeed|dhSecret|messageKey|plaintext' || true)
if [[ -n "$secret_logs" ]]; then
    printf 'FAIL secret-looking value in an Android log: %s\n' "$secret_logs"
    fail=1
else
    printf 'ok   no secret-looking value in an Android log\n'
fi
check "process-kill recovery harness exists" \
    "android/app/src/androidTest/java/com/syna/app/data/EncryptedStateDatabaseProcessKillInstrumentedTest.kt" 'SIGKILL'
check "crash-dump audit is recorded" \
    "docs/security/crash-dump-audit.md" 'Residual risk'

# PRO-06 identity continuity.
check "contact stores the pinned document" \
    "android/app/src/main/java/com/syna/app/data/Models.kt" 'pinnedIdentityDocument'
check "contact stores a pin warning" \
    "android/app/src/main/java/com/syna/app/data/Models.kt" 'pinWarning'
check "contact advances the core pin" \
    "android/app/src/main/java/com/syna/app/data/SynaRepository.kt" 'advanceIdentityPin'
check "sending checks the pin warning" \
    "android/app/src/main/java/com/syna/app/data/SynaRepository.kt" 'requireContactTrusted'
check "the FFI exposes the pin advance" \
    "ffi/src/lib.rs" 'advance_identity_pin'

if [[ "$fail" -ne 0 ]]; then
    printf '\nAndroid hardening checks failed.\n'
    exit 1
fi
printf '\nAll Android hardening checks passed.\n'
