#!/usr/bin/env bash
# Deploys the static site with the committed Cloudflare Workers assets config.
#
# This requires a Cloudflare account and Wrangler authentication. It is a
# manual, maintainer-run deployment; CI does not hold Cloudflare credentials.
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")"

command -v npx >/dev/null 2>&1 || {
    printf 'error: npx is required to run Wrangler\n' >&2
    exit 1
}

if ! npx --yes wrangler@4 whoami >/dev/null 2>&1; then
    printf 'error: Wrangler is not authenticated; run npx wrangler@4 login first\n' >&2
    exit 1
fi

# Keep the major pinned here so the deploy config is reviewable; review the
# exact Wrangler release before changing it.
exec npx --yes wrangler@4 deploy --config wrangler.toml "$@"
