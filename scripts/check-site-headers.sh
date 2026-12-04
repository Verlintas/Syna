#!/usr/bin/env bash
# Checks the static site's security headers and privacy copy.
set -euo pipefail

ROOT="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
HEADERS="$ROOT/site/_headers"
INDEX="$ROOT/site/index.html"

[ -f "$HEADERS" ] || {
    printf 'error: missing %s\n' "$HEADERS" >&2
    exit 1
}
[ -f "$INDEX" ] || {
    printf 'error: missing %s\n' "$INDEX" >&2
    exit 1
}

for header in \
    'Strict-Transport-Security' \
    'Permissions-Policy' \
    'Content-Security-Policy' \
    'X-Content-Type-Options' \
    'Referrer-Policy' \
    'X-Frame-Options'; do
    grep -q "^[[:space:]]*$header:" "$HEADERS" || {
        printf 'error: site/_headers is missing %s\n' "$header" >&2
        exit 1
    }
done

grep -q 'routing metadata' "$INDEX" || {
    printf 'error: site copy must state that the relay sees routing metadata\n' >&2
    exit 1
}
grep -q 'docs/threat-model.md' "$INDEX" || {
    printf 'error: site copy must link to the threat model\n' >&2
    exit 1
}
if grep -q 'Nothing else' "$INDEX"; then
    printf 'error: site copy still claims the relay stores "Nothing else"\n' >&2
    exit 1
fi
if grep -q 'The relay sees ciphertext\.' "$INDEX"; then
    printf 'error: site copy still says only "The relay sees ciphertext"\n' >&2
    exit 1
fi

[ -f "$ROOT/site/wrangler.toml" ] || {
    printf 'error: missing site/wrangler.toml (reproducible deploy config)\n' >&2
    exit 1
}
grep -q '^\[assets\]$' "$ROOT/site/wrangler.toml" || {
    printf 'error: site/wrangler.toml has no [assets] configuration\n' >&2
    exit 1
}

printf 'site headers/copy OK\n'
