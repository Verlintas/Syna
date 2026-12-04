#!/usr/bin/env bash
# Rejects user data, secrets, and debug symbols in release payloads/assets.
#
# Usage: scripts/scan-forbidden-files.sh <directory> [<directory>...]
#
# The check is extension- and location-based, not a list of exact basenames, so
# renamed SQLite databases, keystores, TLS keys, token files, .env files, and R8
# mapping files are still caught.
set -euo pipefail

[ "$#" -ge 1 ] || {
    printf 'usage: %s <directory> [<directory>...]\n' "$0" >&2
    exit 2
}

found=0
for root in "$@"; do
    [ -d "$root" ] || {
        printf 'error: not a directory: %s\n' "$root" >&2
        exit 2
    }
    while IFS= read -r -d '' path; do
        base="${path##*/}"
        lower_base="$(printf '%s' "$base" | tr '[:upper:]' '[:lower:]')"
        ext="${lower_base##*.}"
        forbidden=0
        case "$lower_base" in
            syna.db|syna.db-wal|syna.db-shm|server-gui.json|admin.token|key.pem|backup.json|mapping.txt|configuration.txt|seeds.txt|usage.txt)
                forbidden=1
                ;;
            *.db-wal|*.db-shm|*.db-journal)
                forbidden=1
                ;;
        esac
        case "$ext" in
            db|sqlite|sqlite3|db-wal|db-shm|db-journal|jks|keystore|p12|pfx|pem|key|token|env)
                forbidden=1
                ;;
        esac
        case "/$path/" in
            */.git/*|*/secrets/*)
                forbidden=1
                ;;
        esac
        if [ "$forbidden" -eq 1 ]; then
            printf 'forbidden release file: %s\n' "${path#"$root"/}" >&2
            found=1
        fi
    done < <(find "$root" -type f -print0)
done

if [ "$found" -ne 0 ]; then
    printf 'error: release payload contains forbidden user-data, secret, or debug files\n' >&2
    exit 1
fi

printf 'forbidden-file scan OK: %s\n' "$*"
