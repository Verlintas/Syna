#!/usr/bin/env python3
"""Generate the Syna client/server compatibility checker.

Source of truth: docs/compatibility.toml
Output:          docs/compatibility.html

Two selectors: Android client on the left, Rust relay on the right. The result
panel says whether the pair is compatible, and when it is not, exactly which
side needs an upgrade and to which version. A full matrix below shows every
pair at a glance and is clickable.

Usage:
    python3 scripts/generate-compatibility.py            # write the page
    python3 scripts/generate-compatibility.py --check    # fail if stale
"""

from __future__ import annotations

import html
import json
import sys
import tomllib
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs" / "compatibility.toml"
OUTPUT = ROOT / "docs" / "compatibility.html"

STATUS_LABELS = {
    "supported": "Compatible",
    "partial": "Partially compatible",
    "withdrawn": "Withdrawn",
    "incompatible": "Incompatible",
}
SHORT_LABELS = {
    "supported": "Compatible",
    "partial": "Partial",
    "withdrawn": "Withdrawn",
    "incompatible": "Incompatible",
}
STATUS_ICONS = {"supported": "✓", "partial": "!", "withdrawn": "✕", "incompatible": "✕"}
STATUS_ORDER = ("supported", "partial", "incompatible", "withdrawn")
RELEASE_LABELS = {
    "current": "Current",
    "supported": "Supported",
    "superseded": "Superseded",
    "withdrawn": "Withdrawn",
}


def version_key(value: str) -> tuple[int, int, int, str]:
    base, _, suffix = value.partition("-")
    parts = [int(part) for part in base.split(".")]
    while len(parts) < 3:
        parts.append(0)
    return parts[0], parts[1], parts[2], suffix


def load() -> dict[str, Any]:
    try:
        with SOURCE.open("rb") as handle:
            data = tomllib.load(handle)
    except FileNotFoundError:
        raise SystemExit(f"error: missing {SOURCE.relative_to(ROOT)}")
    except tomllib.TOMLDecodeError as error:
        raise SystemExit(f"error: {SOURCE.relative_to(ROOT)} is not valid TOML: {error}")

    releases = data.get("releases") or []
    if not releases:
        raise SystemExit("error: compatibility.toml must declare at least one [[releases]] entry")
    for index, release in enumerate(releases):
        for key in ("client", "server", "generation", "summary"):
            if key not in release:
                raise SystemExit(f"error: releases[{index}] is missing '{key}'")
    data["releases"] = sorted(
        releases,
        key=lambda item: (str(item.get("date", "")), version_key(str(item["client"]))),
    )
    return data


def esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def unique_versions(releases: list[dict[str, Any]], side: str) -> list[str]:
    return sorted({str(release[side]) for release in releases}, key=version_key, reverse=True)


def latest_release(releases: list[dict[str, Any]], side: str, version: str) -> dict[str, Any]:
    return next(
        release
        for release in reversed(releases)
        if str(release[side]) == version
    )


def pair_detail(
    client: str,
    server: str,
    releases: list[dict[str, Any]],
    latest_client: str,
    latest_server: str,
) -> dict[str, Any]:
    client_release = latest_release(releases, "client", client)
    server_release = latest_release(releases, "server", server)
    client_generation = str(client_release.get("generation", "legacy"))
    server_generation = str(server_release.get("generation", "legacy"))
    client_status = str(client_release.get("status", "supported"))
    server_status = str(server_release.get("status", "supported"))
    recommended = {"client": latest_client, "server": latest_server}

    if "withdrawn" in (client_status, server_status):
        both_withdrawn = client_status == "withdrawn" and server_status == "withdrawn"
        if both_withdrawn:
            return {
                "status": "withdrawn",
                "current": False,
                "reason": "Both releases are withdrawn; the published binaries do not match their tags.",
                "incompatible": [],
                "where": (
                    "Replace both releases. The current pair is "
                    f"client {latest_client} ↔ relay {latest_server}."
                ),
                "runbook": [
                    "Do not install or run v0.1.1; delete any cached v0.1.1 APK/DMG/MSI/DEB.",
                    f"Download the current pair: client {latest_client}, relay {latest_server}.",
                    "Verify SHA256SUMS and the Sigstore bundle; check the APK signer certificate.",
                    "If v0.1.1 was already installed, take a backup before replacing it.",
                    "Upgrade both sides; check /healthz, server ID, and TLS fingerprint.",
                    "Smoke-test one send/receive and one attachment.",
                ],
                "recommended": recommended,
            }
        withdrawn_side = "Android client" if client_status == "withdrawn" else "Rust relay"
        return {
            "status": "withdrawn",
            "current": False,
            "reason": (
                f"The {withdrawn_side} release is withdrawn; the published binaries "
                "do not match the tag."
            ),
            "incompatible": [],
            "where": (
                f"Replace the {withdrawn_side} release. The current pair is "
                f"client {latest_client} ↔ relay {latest_server}."
            ),
            "runbook": [
                "Do not install or run v0.1.1; delete any cached v0.1.1 APK/DMG/MSI/DEB.",
                f"Download the current pair: client {latest_client}, relay {latest_server}.",
                "Verify SHA256SUMS and the Sigstore bundle; check the APK signer certificate.",
                "If v0.1.1 was already installed, take a backup before replacing it.",
                "Upgrade both sides; check /healthz, server ID, and TLS fingerprint.",
                "Smoke-test one send/receive and one attachment.",
            ],
            "recommended": recommended,
        }

    minimum_client = server_release.get("min_client")
    if minimum_client and version_key(client) < version_key(str(minimum_client)):
        return {
            "status": "incompatible",
            "current": False,
            "reason": (
                f"Relay {server} requires client {minimum_client} or later because it "
                "defaults to v2-only envelopes. This client does not negotiate "
                "header-confidentiality, so it is refused with 426 v2_required."
            ),
            "incompatible": [
                "v1 setup and invite bundles (426 v2_required)",
                "v1 prekey updates and non-negotiating bundle fetches",
                "v1 envelope sends (the relay stores only v2 envelopes)",
            ],
            "where": (
                f"Upgrade the Android client to {minimum_client} or later. The current "
                f"pair is client {latest_client} ↔ relay {latest_server}. Relay {server} "
                "also has SYNA_REQUIRE_V2_ENVELOPES=0 as a one-release compatibility opt-out."
            ),
            "runbook": [
                "Take a sealed hot backup and keep the previous server package.",
                f"Upgrade the Android client to {latest_client} (the minimum for relay {server}).",
                "Start the relay; it logs 'Envelope policy: v2-only'.",
                "Confirm an old client receives 426 v2_required and a current client can onboard, send, and fetch.",
                "If a mixed fleet cannot upgrade yet, set SYNA_REQUIRE_V2_ENVELOPES=0 for this release window only.",
                "Verify /healthz, server ID, TLS fingerprint, and one send/receive before reopening.",
            ],
            "recommended": recommended,
        }

    if client_generation == server_generation:
        legacy = client_generation == "legacy"
        current = client_status == "current" and server_status == "current"
        if legacy:
            where = (
                "Compatible as a historical pair, but v0.1.2+ relays use the newer "
                "prekey/SPK generation. Upgrade both sides to "
                f"client {latest_client} ↔ relay {latest_server}."
            )
        elif "superseded" in (client_status, server_status):
            where = (
                "Compatible, but this release pair is superseded. "
                f"Upgrade to client {latest_client} ↔ relay {latest_server}."
            )
        else:
            where = "No action needed."
        generation_label = "legacy prekey/SPK" if legacy else "v0.1.2+ prekey/SPK"
        if legacy:
            reason = f"Both sides use the {generation_label} generation (envelope 1)."
        elif server == "0.1.7":
            reason = (
                "Both sides use the v0.1.2+ prekey/SPK generation (envelope 1). "
                "Relay 0.1.7 defaults to v2-only envelopes and requires client "
                "0.1.7 or later."
            )
        else:
            reason = (
                "Both sides use the v0.1.2+ prekey/SPK generation (envelope 1). "
                "Core/FFI are identical from 0.1.2 to 0.1.7; 0.1.6 changed "
                "relay storage/config internals only and keeps the protocol "
                "and storage formats."
            )
        return {
            "status": "supported",
            "current": current and not legacy,
            "reason": reason,
            "incompatible": [],
            "where": where,
            "runbook": (
                ["No action needed. Keep both sides on a supported release for security fixes."]
                if current and not legacy
                else [
                    "Take a fresh hot backup; keep the previous binary/package and backup.",
                    "Stop the relay.",
                    f"Install the current pair: client {latest_client}, relay {latest_server}. v0.1.7 is client-only; the relay stays on 0.1.6.",
                    "If you use the Server GUI data root, stop the relay before changing storage paths; existing server-gui.json keeps explicit paths.",
                    "Start the relay; SQLite migrations run on open. Check /healthz, server ID, and TLS fingerprint.",
                    "Smoke-test one send/receive and one attachment before reopening.",
                ]
            ),
            "recommended": recommended,
        }

    legacy_side = "Android client" if client_generation == "legacy" else "Rust relay"
    return {
        "status": "partial",
        "current": False,
        "reason": (
            "The two sides use different prekey/SPK generations. OPK sessions remain "
            "compatible; the items below do not."
        ),
        "incompatible": [
            "SPK-only sessions (responder identity DH5 changed)",
            "Signed prekey/profile refresh",
            "Group WebSocket wakeups (type=group)",
            "Aggregate storage 429/507 handling",
            "Ownership-transfer consent flow",
            "Backup manifest compatibility",
            "Prekey-update signature domain",
        ],
        "where": (
            f"Upgrade the {legacy_side} (legacy generation) to v0.1.2 or later. "
            f"The current pair is client {latest_client} ↔ relay {latest_server}."
        ),
        "runbook": [
            "Take a fresh hot backup with the legacy relay before changing anything.",
            "Stop the relay.",
            f"Upgrade both sides together: client {latest_client}, relay {latest_server}. Do not keep a legacy/v0.1.2+ mix if you rely on SPK-only sessions, prekey/profile refresh, group wakeups, or v0.1.2+ backups.",
            "Start the relay; existing database and config are read in place. Check /healthz, server ID, and TLS fingerprint.",
            "Smoke-test an OPK session, prekey/profile refresh, group wakeup, and a backup/restore.",
        ],
        "recommended": recommended,
    }


def build_payload(data: dict[str, Any]) -> dict[str, Any]:
    releases = data["releases"]
    protocol = data.get("protocol", {})
    envelope = int(protocol.get("envelope", 1))
    current_generation = str(protocol.get("current_generation", "v0.1.2"))
    legacy_generation = str(protocol.get("legacy_generation", "legacy"))
    clients = unique_versions(releases, "client")
    servers = unique_versions(releases, "server")
    latest_client = clients[0]
    latest_server = servers[0]

    pairs: dict[str, dict[str, Any]] = {}
    for client in clients:
        for server in servers:
            pairs[f"{client}|{server}"] = pair_detail(
                client, server, releases, latest_client, latest_server
            )

    release_rows = [
        {
            "index": index,
            "client": str(release["client"]),
            "server": str(release["server"]),
            "generation": str(release["generation"]),
            "channel": str(release.get("channel", "Community")),
            "date": str(release.get("date", "")),
            "status": str(release.get("status", "supported")),
            "summary": str(release.get("summary", "")),
            "notes": str(release.get("notes", "")),
        }
        for index, release in enumerate(releases)
    ]

    return {
        "protocol": {
            "envelope": envelope,
            "currentGeneration": current_generation,
            "legacyGeneration": legacy_generation,
        },
        "updated": str(data.get("updated", "")),
        "releases": release_rows,
        "clientVersions": clients,
        "serverVersions": servers,
        "pairs": pairs,
        "latestClient": latest_client,
        "latestServer": latest_server,
    }


def option_html(side: str, version: str, releases: list[dict[str, Any]], selected: bool) -> str:
    release = latest_release(releases, side, version)
    status = RELEASE_LABELS.get(str(release.get("status", "supported")), "Supported")
    flag = ' selected' if selected else ""
    return (
        f'<option value="{esc(version)}"{flag}>'
        f"{esc(version)} — {esc(status)}"
        f"</option>"
    )


def selectors_html(payload: dict[str, Any], releases: list[dict[str, Any]]) -> str:
    clients = "".join(
        option_html("client", version, releases, version == payload["latestClient"])
        for version in payload["clientVersions"]
    )
    servers = "".join(
        option_html("server", version, releases, version == payload["latestServer"])
        for version in payload["serverVersions"]
    )
    return f"""
      <label class="selector" for="client-select">
        <span class="selector-side client">Android client</span>
        <select id="client-select">{clients}</select>
        <span class="selector-meta" id="client-meta"></span>
      </label>
      <div class="selector-link" aria-hidden="true">↔</div>
      <label class="selector" for="server-select">
        <span class="selector-side server">Rust relay</span>
        <select id="server-select">{servers}</select>
        <span class="selector-meta" id="server-meta"></span>
      </label>
"""


def matrix_html(payload: dict[str, Any]) -> str:
    clients = payload["clientVersions"]
    servers = payload["serverVersions"]
    head = "".join(
        f'<th scope="col"><span class="matrix-server">Relay</span> {esc(server)}</th>'
        for server in servers
    )
    rows: list[str] = []
    for client in clients:
        cells: list[str] = []
        for server in servers:
            pair = payload["pairs"][f"{client}|{server}"]
            status = pair["status"]
            cells.append(
                f'<td><button type="button" class="cell" data-client="{esc(client)}" '
                f'data-server="{esc(server)}" data-status="{status}" '
                f'aria-label="Client {esc(client)} with relay {esc(server)}: '
                f'{esc(SHORT_LABELS[status])}">'
                f'<span class="cell-icon" aria-hidden="true">{STATUS_ICONS[status]}</span>'
                f'<span class="cell-label">{esc(SHORT_LABELS[status])}</span>'
                f"</button></td>"
            )
        rows.append(
            f'<tr><th scope="row">Client {esc(client)}</th>{"".join(cells)}</tr>'
        )
    return (
        '<div class="matrix-wrap" role="region" aria-label="Full compatibility matrix" tabindex="0">'
        '<table class="matrix"><thead><tr><th scope="col" class="matrix-corner">Client \\ Relay</th>'
        f"{head}</tr></thead><tbody>{''.join(rows)}</tbody></table></div>"
    )


def initial_result_html(payload: dict[str, Any]) -> str:
    client = payload["latestClient"]
    server = payload["latestServer"]
    pair = payload["pairs"][f"{client}|{server}"]
    return result_html(client, server, pair)


def result_html(client: str, server: str, pair: dict[str, Any]) -> str:
    status = pair["status"]
    extra = (
        '<span class="pill pill-warn">Upgrade recommended</span>'
        if status == "supported" and not pair["current"]
        else ""
    )
    recommended = pair["recommended"]
    runbook = ""
    if pair.get("runbook"):
        steps = "".join(f"<li>{esc(step)}</li>" for step in pair["runbook"])
        runbook = f'<div class="runbook"><strong>Operational checklist:</strong><ol>{steps}</ol></div>'
    incompatible = ""
    if pair.get("incompatible"):
        items = "".join(f"<li>{esc(item)}</li>" for item in pair["incompatible"])
        incompatible = (
            '<div class="incompatible"><strong>Not compatible:</strong>'
            f"<ul>{items}</ul></div>"
        )
    return f"""
      <div class="result-icon" aria-hidden="true">{STATUS_ICONS[status]}</div>
      <div class="result-body">
        <p class="result-kicker">Client <strong>{esc(client)}</strong> ↔ Relay <strong>{esc(server)}</strong> {extra}</p>
        <h2 class="result-title">{esc(STATUS_LABELS[status])}</h2>
        <p class="result-reason">{esc(pair["reason"])}</p>
{incompatible}
        {runbook}
        <p class="docs">Upgrade docs: <a href="self-hosting.md#7-upgrades">self-hosting upgrades</a> · <a href="backup.md">backup and restore</a> · <a href="release.md">release process</a></p>
        <div class="result-where">
          <strong>Where to act:</strong> {esc(pair["where"])}
        </div>
        <div class="result-actions">
          <button type="button" class="ghost-button" id="use-latest">
            Use latest pair ({esc(recommended["client"])} ↔ {esc(recommended["server"])})
          </button>
        </div>
      </div>
"""


BEHAVIOR_ROWS = [
    ("Typing signal cadence", "0.1.5", "No wire change: same encrypted TYPING envelope. v0.1.5 sends one state-driven signal instead of one per keystroke.", "No server action. Older clients still work; cadence differs."),
    ("Duplicate send suppression", "0.1.5", "Client-side; same message envelope.", "No server action."),
    ("App lock", "0.1.5", "Client-side; device credential check.", "Device screen lock required."),
    ("Background send", "0.1.5", "Client-side threading; same wire messages.", "No server action."),
    ("Data root / storage paths", "0.1.6", "No protocol change. Config schema 5; older server-gui.json files load without migration.", "Stop relay before changing paths; set Data root; migrate; keep old folder; safety copy in migration-safety/."),
    ("SQLite read pool / hardware sizing", "0.1.6", "Internal server change; no wire or storage-format change.", "None; startup log prints the hardware profile."),
    ("Client-only release", "0.1.7", "The v0.1.7 client tag did not change the relay; relay 0.1.7 is a separate server release.", "Do not rebuild server packages for a client-only tag."),
    ("v2-only relay default", "0.1.7", "Relay 0.1.7 refuses v1 setup/prekey bundles, non-negotiating fetches, and v1 envelopes with 426 v2_required. Clients 0.1.7 and later negotiate v2 envelopes.", "Upgrade clients to 0.1.7+; SYNA_REQUIRE_V2_ENVELOPES=0 is a one-release opt-out."),
    ("Group WebSocket events", "0.1.2", "Older clients may miss group wakeups until their next poll.", "Upgrade the client."),
    ("SPK-only sessions", "0.1.2", "Responder identity DH5 changed; old and new endpoints cannot complete SPK-only sessions. OPK sessions are unchanged.", "Upgrade both sides, or ensure an OPK is available."),
    ("Signed prekey/profile refresh", "0.1.2", "Older clients fail to refresh prekeys or profile data.", "Upgrade both sides."),
    ("Aggregate storage budgets", "0.1.2", "Relay may return 429 with Retry-After or 507; older clients may not handle it.", "Upgrade the client."),
    ("Ownership transfer", "0.1.2", "Target must accept in Group Info; older clients do not expose the consent flow.", "Use a 0.1.2+ client."),
    ("Backup manifests", "0.1.2", "Manifest gained schema, complete, server_id, and per-file hashes.", "Use the matching v0.1.2+ Server GUI."),
    ("Prekey-update signature domain", "0.1.2", 'Out-of-tree clients must use DS("Syna/v0.1/prekey-update").', "Use the current domain."),
    ("Server hello challenge", "0.1.2", "Challenge is optional; the no-challenge path remains legacy-compatible.", "No action for older clients."),
    ("Admin-signed group caches", "0.1.2", "Old admin-signed caches are not a trust anchor.", "Use a full invite link if owner trust cannot be established."),
]

EVIDENCE_ROWS = [
    "ENVELOPE_VERSION = 1 at v0.1.0 and v0.1.2 (core/src/envelope.rs).",
    "core/ and ffi/ diff is empty from v0.1.2 through v0.1.7.",
    "v0.1.4..v0.1.5 core/server/ffi diff is empty; the typing change is Android-only.",
    "v0.1.5..v0.1.6 core/ffi diff is empty; server changes are data root/DB pool/hardware sizing.",
    "v0.1.6..v0.1.7 changes the client/release tooling; server/version.properties stays 0.1.6 at the client tag. Server 0.1.7 is a separate release with the v2-only default.",
    "v0.1.0..v0.1.1 core/server/ffi diff is empty; v0.1.1 is withdrawn for provenance, not wire incompatibility.",
]


def behavior_html() -> str:
    rows = "".join(
        f"<tr><td><strong>{esc(area)}</strong></td><td>{esc(introduced)}</td><td>{esc(compat)}</td><td>{esc(action)}</td></tr>"
        for area, introduced, compat, action in BEHAVIOR_ROWS
    )
    return (
        '<div class="matrix-wrap behavior"><table class="matrix">'
        '<thead><tr><th scope="col">Area</th><th scope="col">Introduced</th>'
        '<th scope="col">Wire impact</th><th scope="col">Operational action</th></tr></thead>'
        f"<tbody>{rows}</tbody></table></div>"
    )


def evidence_html() -> str:
    return "".join(f"<li>{esc(item)}</li>" for item in EVIDENCE_ROWS)


def history_html(payload: dict[str, Any]) -> str:
    rows: list[str] = []
    for release in reversed(payload["releases"]):
        status = release["status"]
        pill = "pill-bad" if status == "withdrawn" else "pill-ok" if status == "current" else "pill-neutral"
        note = (
            f'<p class="history-note">{esc(release["notes"])}</p>'
            if release.get("notes")
            else ""
        )
        rows.append(
            f'<li class="history-item">'
            f'<div class="history-head">'
            f'<strong>Client {esc(release["client"])} ↔ Relay {esc(release["server"])}</strong>'
            f'<span class="history-date">{esc(release["date"])}</span>'
            f'<span class="pill {pill}">{esc(RELEASE_LABELS.get(status, status.title()))}</span>'
            f"</div>"
            f'<p>{esc(release["summary"])}</p>'
            f"{note}"
            f"</li>"
        )
    return "".join(rows)


TEMPLATE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>Syna compatibility — client and relay checker</title>
<style>
:root {
  --bg: #f5f6fa;
  --bg-glow: #e6e9f7;
  --surface: #ffffff;
  --surface-2: #f0f2f8;
  --surface-3: #e6eaf3;
  --ink: #12141c;
  --ink-2: #4b5062;
  --ink-3: #787e93;
  --line: #dde1ec;
  --line-strong: #c7ccdc;
  --client: #5555d6;
  --client-soft: #ececff;
  --server: #0b8f7d;
  --server-soft: #e0f7f1;
  --ok: #0f7a45;
  --ok-bg: #e2f6ea;
  --warn: #8a5a00;
  --warn-bg: #fff0cf;
  --bad: #a11d1d;
  --bad-bg: #fde4e4;
  --shadow: 0 18px 44px rgba(18, 20, 28, .09);
  --shadow-soft: 0 6px 18px rgba(18, 20, 28, .05);
  --radius: 18px;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0b0d13;
    --bg-glow: #151a28;
    --surface: #151823;
    --surface-2: #1c2130;
    --surface-3: #262c3d;
    --ink: #f3f4f8;
    --ink-2: #b9bfd0;
    --ink-3: #858ca2;
    --line: #2a3042;
    --line-strong: #3a4156;
    --client: #a7a7ff;
    --client-soft: #22224a;
    --server: #5fe0c8;
    --server-soft: #123732;
    --ok: #78e3a6;
    --ok-bg: #123524;
    --warn: #ffd27a;
    --warn-bg: #3a2c10;
    --bad: #ff9c9c;
    --bad-bg: #3d1919;
    --shadow: 0 22px 56px rgba(0, 0, 0, .42);
    --shadow-soft: 0 8px 22px rgba(0, 0, 0, .28);
  }
}
* { box-sizing: border-box; }
html { scroll-behavior: smooth; }
body {
  margin: 0;
  padding: 40px 18px 72px;
  background:
    radial-gradient(1100px 500px at 10% -10%, var(--bg-glow), transparent 68%),
    radial-gradient(900px 440px at 95% 0%, color-mix(in srgb, var(--client) 11%, transparent), transparent 70%),
    var(--bg);
  color: var(--ink);
  font: 15px/1.55 ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
}
.wrap { max-width: 1040px; margin: 0 auto; }
a { color: inherit; }
header.hero {
  padding: 34px 34px 30px;
  border-radius: 26px;
  background: linear-gradient(135deg, color-mix(in srgb, var(--client) 15%, var(--surface)), var(--surface) 62%);
  border: 1px solid var(--line);
  box-shadow: var(--shadow);
}
.eyebrow {
  display: inline-flex; align-items: center; gap: 9px;
  font-size: 12px; font-weight: 750; letter-spacing: .15em; text-transform: uppercase;
  color: var(--ink-3);
}
.eyebrow .spark { width: 9px; height: 9px; border-radius: 50%; background: linear-gradient(135deg, var(--client), var(--server)); }
h1 { margin: 12px 0 8px; font-size: clamp(31px, 5vw, 46px); line-height: 1.04; letter-spacing: -.025em; }
.hero p { margin: 0; max-width: 760px; color: var(--ink-2); font-size: 16px; }
.hero .updated { margin-top: 16px; color: var(--ink-3); font-size: 13px; }
code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: .92em; }

.cards { display: grid; gap: 14px; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); margin: 22px 0 0; }
.card { padding: 18px 20px; border-radius: var(--radius); background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow-soft); }
.card .label { font-size: 11px; font-weight: 750; letter-spacing: .12em; text-transform: uppercase; color: var(--ink-3); }
.card .value { margin-top: 6px; font-size: 26px; font-weight: 780; letter-spacing: -.02em; }
.card .hint { margin-top: 4px; color: var(--ink-2); font-size: 13px; }
.card.client .value { color: var(--client); }
.card.server .value { color: var(--server); }

section { margin-top: 34px; }
h2 { margin: 0 0 6px; font-size: 23px; letter-spacing: -.015em; }
.lede { margin: 0 0 16px; color: var(--ink-2); max-width: 780px; }

.checker { display: grid; gap: 14px; grid-template-columns: minmax(0, 1fr) 44px minmax(0, 1fr); align-items: end; }
.selector { display: flex; flex-direction: column; gap: 7px; }
.selector-side { font-size: 11px; font-weight: 750; letter-spacing: .13em; text-transform: uppercase; }
.selector-side.client { color: var(--client); }
.selector-side.server { color: var(--server); }
.selector select {
  width: 100%; appearance: none;
  padding: 15px 44px 15px 16px;
  border-radius: 14px; border: 1px solid var(--line-strong);
  background:
    linear-gradient(45deg, transparent 50%, var(--ink-3) 50%) calc(100% - 21px) 50% / 6px 6px no-repeat,
    linear-gradient(135deg, var(--ink-3) 50%, transparent 50%) calc(100% - 15px) 50% / 6px 6px no-repeat,
    var(--surface);
  color: var(--ink); font: inherit; font-size: 17px; font-weight: 700;
  box-shadow: var(--shadow-soft); cursor: pointer;
}
.selector select:focus-visible { outline: 3px solid color-mix(in srgb, var(--client) 45%, transparent); outline-offset: 2px; }
.selector-meta { min-height: 18px; color: var(--ink-3); font-size: 12px; }
.selector-link { display: grid; place-items: center; height: 54px; color: var(--ink-3); font-size: 20px; }

.result {
  display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 18px; align-items: start;
  margin-top: 18px; padding: 22px 24px; border-radius: var(--radius);
  background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow);
  border-left: 6px solid var(--line-strong);
}
.result[data-status="supported"] { border-left-color: var(--ok); }
.result[data-status="partial"] { border-left-color: var(--warn); }
.result[data-status="withdrawn"] { border-left-color: var(--bad); }
.result[data-status="incompatible"] { border-left-color: var(--bad); }
.result-icon {
  display: grid; place-items: center; width: 46px; height: 46px; border-radius: 50%;
  font-size: 22px; font-weight: 800; background: var(--surface-2); color: var(--ink-2);
}
.result[data-status="supported"] .result-icon { background: var(--ok-bg); color: var(--ok); }
.result[data-status="partial"] .result-icon { background: var(--warn-bg); color: var(--warn); }
.result[data-status="withdrawn"] .result-icon { background: var(--bad-bg); color: var(--bad); }
.result[data-status="incompatible"] .result-icon { background: var(--bad-bg); color: var(--bad); }
.result-kicker { margin: 0; color: var(--ink-3); font-size: 12px; font-weight: 600; letter-spacing: .03em; }
.result-title { margin: 3px 0 5px; font-size: 25px; letter-spacing: -.02em; }
.result[data-status="supported"] .result-title { color: var(--ok); }
.result[data-status="partial"] .result-title { color: var(--warn); }
.result[data-status="withdrawn"] .result-title { color: var(--bad); }
.result[data-status="incompatible"] .result-title { color: var(--bad); }
.result-reason { margin: 0; color: var(--ink-2); }
.result-where { margin-top: 12px; padding: 11px 13px; border-radius: 12px; background: var(--surface-2); color: var(--ink); font-size: 13px; }
.result-actions { margin-top: 12px; }
.incompatible { margin-top: 10px; padding: 11px 13px; border-radius: 12px; background: var(--bad-bg); color: var(--bad); font-size: 13px; }
.incompatible strong { display: block; margin-bottom: 4px; }
.incompatible ul { margin: 0; padding-left: 18px; }
.incompatible li { margin-top: 2px; }
.runbook { margin-top: 10px; padding: 11px 13px; border-radius: 12px; background: var(--surface-2); color: var(--ink); font-size: 13px; }
.runbook strong { display: block; margin-bottom: 4px; }
.runbook ol { margin: 0; padding-left: 18px; }
.runbook li { margin-top: 3px; }
.docs { margin: 10px 0 0; color: var(--ink-3); font-size: 12px; }
.docs a { color: var(--ink-2); }
.behavior { margin-top: 4px; }
.behavior td { vertical-align: top; font-size: 12px; }
.behavior td:first-child { white-space: nowrap; }
.evidence-title { margin-top: 20px; font-size: 15px; }
.evidence { margin: 8px 0 0; padding-left: 18px; color: var(--ink-2); font-size: 13px; }
.evidence li { margin-top: 4px; }
.ghost-button {
  border: 1px solid var(--line-strong); background: var(--surface); color: var(--ink-2);
  border-radius: 999px; padding: 8px 14px; font: inherit; font-size: 12px; font-weight: 700; cursor: pointer;
}
.ghost-button:hover { background: var(--surface-2); }
.ghost-button:focus-visible { outline: 3px solid color-mix(in srgb, var(--client) 45%, transparent); outline-offset: 2px; }
.pill { display: inline-flex; align-items: center; padding: 3px 8px; border-radius: 999px; font-size: 10px; font-weight: 750; vertical-align: 1px; }
.pill-warn { background: var(--warn-bg); color: var(--warn); }

.matrix-wrap { overflow: auto; border-radius: 14px; border: 1px solid var(--line); background: var(--surface); box-shadow: var(--shadow-soft); }
.matrix { width: 100%; border-collapse: collapse; min-width: 760px; }
.matrix th, .matrix td { padding: 8px; border-bottom: 1px solid var(--line); border-right: 1px solid var(--line); text-align: left; }
.matrix thead th { position: sticky; top: 0; z-index: 1; background: var(--surface-2); color: var(--ink-2); font-size: 11px; letter-spacing: .04em; text-transform: uppercase; }
.matrix tbody th { position: sticky; left: 0; z-index: 1; background: var(--surface); font-size: 12px; white-space: nowrap; }
.matrix .matrix-corner { left: 0; z-index: 2; }
.matrix-server { display: block; font-size: 9px; color: var(--ink-3); }
.matrix tbody tr:last-child th, .matrix tbody tr:last-child td { border-bottom: 0; }
.cell {
  width: 100%; display: flex; flex-direction: column; align-items: flex-start; gap: 1px;
  padding: 7px 9px; border-radius: 9px; border: 1px solid transparent;
  background: var(--surface-2); color: var(--ink-2); font: inherit; text-align: left; cursor: pointer;
}
.cell:hover { border-color: var(--line-strong); }
.cell:focus-visible { outline: 3px solid color-mix(in srgb, var(--client) 45%, transparent); outline-offset: 1px; }
.cell[data-status="supported"] { background: var(--ok-bg); color: var(--ok); }
.cell[data-status="partial"] { background: var(--warn-bg); color: var(--warn); }
.cell[data-status="withdrawn"] { background: var(--bad-bg); color: var(--bad); }
.cell[data-status="incompatible"] { background: var(--bad-bg); color: var(--bad); }
.cell-icon { font-size: 12px; font-weight: 800; }
.cell-label { font-size: 9px; font-weight: 700; letter-spacing: .01em; }

.history { list-style: none; margin: 0; padding: 0; display: grid; gap: 10px; }
.history-item { padding: 14px 16px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow-soft); }
.history-head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.history-head strong { font-size: 14px; }
.history-date { color: var(--ink-3); font-size: 12px; }
.history-item p { margin: 7px 0 0; color: var(--ink-2); font-size: 13px; }
.history-item .history-note { color: var(--ink-3); font-size: 12px; }
.pill-ok { background: var(--ok-bg); color: var(--ok); }
.pill-partial { background: var(--warn-bg); color: var(--warn); }
.pill-bad { background: var(--bad-bg); color: var(--bad); }
.pill-neutral { background: var(--surface-2); color: var(--ink-2); }

.legend { display: flex; flex-wrap: wrap; gap: 10px 16px; margin: 0 0 14px; padding: 0; list-style: none; }
.legend li { display: inline-flex; align-items: center; gap: 7px; color: var(--ink-2); font-size: 12px; }
.swatch { width: 10px; height: 10px; border-radius: 50%; }
.swatch.ok { background: var(--ok); }
.swatch.warn { background: var(--warn); }
.swatch.bad { background: var(--bad); }

.rules { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); }
.rules article { padding: 15px 17px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow-soft); }
.rules h3 { margin: 0 0 5px; font-size: 14px; }
.rules p { margin: 0; color: var(--ink-2); font-size: 13px; }
footer { margin-top: 34px; color: var(--ink-3); font-size: 12px; }
footer a { color: var(--ink-2); }
.noscript { margin-top: 18px; padding: 14px 16px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); color: var(--ink-2); font-size: 13px; }
@media (max-width: 640px) {
  body { padding: 22px 12px 48px; }
  header.hero { padding: 24px 20px; }
  .checker { grid-template-columns: 1fr; }
  .selector-link { height: 22px; transform: rotate(90deg); }
  .result { grid-template-columns: 1fr; }
  .result-icon { width: 38px; height: 38px; font-size: 18px; }
}
@media print {
  body { background: #fff; color: #000; padding: 0; }
  header.hero, .card, .result, .rules article, .matrix-wrap { box-shadow: none; }
  .ghost-button { display: none; }
}
</style>
</head>
<body>
<div class="wrap">
  <header class="hero">
    <div class="eyebrow"><span class="spark"></span>Syna Community</div>
    <h1>Compatibility checker</h1>
    <p>Pick the Android client on the left and the Rust relay on the right. The result says whether the pair is fully or partially compatible; when it is partial, incompatible, or withdrawn, it lists the exact incompatibilities, the side to upgrade, and an operational checklist covering backup, stop, replace, migration, verification, and rollback.</p>
    <p class="updated">Last reviewed __UPDATED__ · Source: <code>docs/compatibility.toml</code></p>
  </header>

  <div class="cards">
    <div class="card client"><div class="label">Latest client</div><div class="value">__CLIENT_VERSION__</div><div class="hint">Android</div></div>
    <div class="card server"><div class="label">Latest relay</div><div class="value">__SERVER_VERSION__</div><div class="hint">syna-server</div></div>
    <div class="card"><div class="label">Envelope</div><div class="value">__ENVELOPE__</div><div class="hint">All releases</div></div>
    <div class="card"><div class="label">Compatibility break</div><div class="value">__CURRENT_GENERATION__</div><div class="hint">Prekey/SPK generation</div></div>
  </div>

  <section aria-labelledby="checker-heading">
    <h2 id="checker-heading">Check a pair</h2>
    <p class="lede">All releases use envelope version 1. v0.1.2 changed the prekey/SPK generation; 0.1.0/0.1.1 are legacy and only OPK sessions remain compatible. v0.1.1 is withdrawn and must not be used. Relay 0.1.7 defaults to v2-only envelopes and requires client 0.1.7 or later. Every release from 0.1.0 is listed.</p>
    <div class="checker">
__SELECTORS__
    </div>
    <div class="result" id="result" data-status="supported" aria-live="polite">
__INITIAL_RESULT__
    </div>
  </section>

  <section aria-labelledby="matrix-heading">
    <h2 id="matrix-heading">Full matrix</h2>
    <p class="lede">Click any cell to load that pair in the checker above.</p>
    <ul class="legend">
      <li><span class="swatch ok"></span>Compatible</li>
      <li><span class="swatch warn"></span>Partially compatible</li>
      <li><span class="swatch bad"></span>Withdrawn</li>
    </ul>
    __MATRIX__
  </section>

  <section aria-labelledby="history-heading">
    <h2 id="history-heading">Release history</h2>
    <p class="lede">Checked against the release notes and the core/server diffs for each tag. Envelope version stayed at 1; v0.1.2 changed prekey/SPK semantics. UI-only and packaging releases keep the previous compatibility generation. v0.1.0 has no local notes file, so its row uses the GitHub release body and the v0.1.0..v0.1.1 tree diff.</p>
    <ol class="history">__HISTORY__</ol>
  </section>

  <section aria-labelledby="behavior-heading">
    <h2 id="behavior-heading">Behavioral compatibility</h2>
    <p class="lede">Wire compatibility is not the whole story. These changes affect operations or UX without changing the envelope version; each row says whether a server upgrade is required.</p>
    __BEHAVIOR__
    <h3 class="evidence-title">Verification evidence</h3>
    <ul class="evidence">__EVIDENCE__</ul>
  </section>

  <section aria-labelledby="rules-heading">
    <h2 id="rules-heading">How to read the result</h2>
    <div class="rules">
      <article><h3>Compatible</h3><p>Both sides use the same prekey/SPK generation. No action needed.</p></article>
      <article><h3>Upgrade recommended</h3><p>Compatible, but one or both releases are superseded. Use the latest pair for fixes.</p></article>
      <article><h3>Partially compatible</h3><p>Legacy (0.1.0/0.1.1) with v0.1.2+. OPK sessions work. Not compatible: SPK-only sessions (DH5 change), signed prekey/profile refresh, group WebSocket wakeups, and backup manifest compatibility.</p></article>
      <article><h3>Withdrawn</h3><p>The release provenance is broken (v0.1.1). The result names the release to replace.</p></article>
    </div>
  </section>

  <noscript>
    <div class="noscript">JavaScript is off. The latest pair is shown above, and the full matrix below is static but still readable.</div>
  </noscript>

  <footer>
    <p>Generated from <a href="compatibility.toml"><code>docs/compatibility.toml</code></a>. Run <code>python3 scripts/generate-compatibility.py</code> after editing it; CI fails when the HTML is stale.</p>
  </footer>
</div>

<script type="application/json" id="compat-data">__DATA_JSON__</script>
<script>
(() => {
  "use strict";

  const data = JSON.parse(document.getElementById("compat-data").textContent);
  const clientSelect = document.getElementById("client-select");
  const serverSelect = document.getElementById("server-select");
  const clientMeta = document.getElementById("client-meta");
  const serverMeta = document.getElementById("server-meta");
  const result = document.getElementById("result");

  const STATUS_LABEL = {
    supported: "Compatible",
    partial: "Partially compatible",
    withdrawn: "Withdrawn",
    incompatible: "Incompatible",
  };
  const STATUS_ICON = { supported: "✓", partial: "!", withdrawn: "✕", incompatible: "✕" };
  const RELEASE_LABEL = {
    current: "Current",
    supported: "Supported",
    superseded: "Superseded",
    withdrawn: "Withdrawn",
  };

  const escapeHtml = (value) =>
    String(value).replace(/[&<>"']/g, (character) => ({
      "&": "&amp;",
      "<": "&lt;",
      ">": "&gt;",
      '"': "&quot;",
      "'": "&#39;",
    })[character]);

  const releaseFor = (side, version) =>
    data.releases
      .filter((release) => release[side] === version)
      .sort((left, right) => right.index - left.index)[0] || null;

  const pairFor = (client, server) =>
    data.pairs[`${client}|${server}`] || {
      status: "partial",
      current: false,
      reason: "No compatibility data for this pair.",
      incompatible: [],
      where: "Use the latest pair.",
      runbook: [],
      recommended: { client: data.latestClient, server: data.latestServer },
    };

  function updateMeta(side, version, target) {
    const release = releaseFor(side, version);
    if (!release) {
      target.textContent = "";
      return;
    }
    const generation = release.generation === "legacy" ? "Legacy prekey/SPK" : "v0.1.2+ prekey/SPK";
    target.textContent = `Envelope ${data.protocol.envelope} · ${generation} · ${release.date} · ${RELEASE_LABEL[release.status] || release.status}`;
  }

  function renderResult(client, server) {
    const pair = pairFor(client, server);
    const extra =
      pair.status === "supported" && !pair.current
        ? '<span class="pill pill-warn">Upgrade recommended</span>'
        : "";
    const incompatible = (pair.incompatible || []).length
      ? `<div class="incompatible"><strong>Not compatible:</strong><ul>${pair.incompatible
          .map((item) => `<li>${escapeHtml(item)}</li>`)
          .join("")}</ul></div>`
      : "";
    const runbook = (pair.runbook || []).length
      ? `<div class="runbook"><strong>Operational checklist:</strong><ol>${pair.runbook
          .map((step) => `<li>${escapeHtml(step)}</li>`)
          .join("")}</ol></div>`
      : "";
    result.dataset.status = pair.status;
    result.innerHTML = `
      <div class="result-icon" aria-hidden="true">${STATUS_ICON[pair.status]}</div>
      <div class="result-body">
        <p class="result-kicker">Client <strong>${escapeHtml(client)}</strong> ↔ Relay <strong>${escapeHtml(server)}</strong> ${extra}</p>
        <h2 class="result-title">${STATUS_LABEL[pair.status]}</h2>
        <p class="result-reason">${escapeHtml(pair.reason)}</p>
        ${incompatible}
        ${runbook}
        <p class="docs">Upgrade docs: <a href="self-hosting.md#7-upgrades">self-hosting upgrades</a> · <a href="backup.md">backup and restore</a> · <a href="release.md">release process</a></p>
        <div class="result-where"><strong>Where to act:</strong> ${escapeHtml(pair.where)}</div>
        <div class="result-actions">
          <button type="button" class="ghost-button" id="use-latest">
            Use latest pair (${escapeHtml(pair.recommended.client)} ↔ ${escapeHtml(pair.recommended.server)})
          </button>
        </div>
      </div>`;
    document.getElementById("use-latest").addEventListener("click", () => {
      clientSelect.value = pair.recommended.client;
      serverSelect.value = pair.recommended.server;
      update();
    });
  }

  function update(options = {}) {
    const client = clientSelect.value;
    const server = serverSelect.value;
    updateMeta("client", client, clientMeta);
    updateMeta("server", server, serverMeta);
    renderResult(client, server);
    if (!options.silent) {
      history.replaceState(null, "", `#client=${client}&server=${server}`);
    }
  }

  document.querySelectorAll(".cell").forEach((cell) => {
    cell.addEventListener("click", () => {
      clientSelect.value = cell.dataset.client;
      serverSelect.value = cell.dataset.server;
      update();
      document.getElementById("checker-heading").scrollIntoView({ block: "start", behavior: "smooth" });
    });
  });

  clientSelect.addEventListener("change", () => update());
  serverSelect.addEventListener("change", () => update());

  const fromHash = () => {
    const params = new URLSearchParams(window.location.hash.replace(/^#/, ""));
    const client = params.get("client");
    const server = params.get("server");
    if (client && server && data.clientVersions.includes(client) && data.serverVersions.includes(server)) {
      clientSelect.value = client;
      serverSelect.value = server;
      update({ silent: true });
      return true;
    }
    return false;
  };

  window.addEventListener("hashchange", fromHash);
  if (!fromHash()) {
    clientSelect.value = data.latestClient;
    serverSelect.value = data.latestServer;
    update({ silent: true });
  }
})();
</script>
</body>
</html>
"""


def render(data: dict[str, Any]) -> str:
    payload = build_payload(data)
    releases = data["releases"]
    html_text = (
        TEMPLATE.replace("__UPDATED__", esc(payload["updated"]))
        .replace("__CLIENT_VERSION__", esc(payload["latestClient"]))
        .replace("__SERVER_VERSION__", esc(payload["latestServer"]))
        .replace("__ENVELOPE__", esc(payload["protocol"]["envelope"]))
        .replace("__CURRENT_GENERATION__", esc(payload["protocol"]["currentGeneration"]))
        .replace("__SELECTORS__", selectors_html(payload, releases))
        .replace("__INITIAL_RESULT__", initial_result_html(payload))
        .replace("__MATRIX__", matrix_html(payload))
        .replace("__HISTORY__", history_html(payload))
        .replace("__BEHAVIOR__", behavior_html())
        .replace("__EVIDENCE__", evidence_html())
        .replace(
            "__DATA_JSON__",
            json.dumps(payload, ensure_ascii=False, separators=(",", ":")).replace("</", "<\\/"),
        )
    )
    return html_text


def main() -> int:
    check = "--check" in sys.argv[1:]
    data = load()
    page = render(data)
    if check:
        if not OUTPUT.exists():
            print(
                f"error: {OUTPUT.relative_to(ROOT)} is missing; run scripts/generate-compatibility.py",
                file=sys.stderr,
            )
            return 1
        if OUTPUT.read_text(encoding="utf-8") != page:
            print(
                f"error: {OUTPUT.relative_to(ROOT)} is stale; run scripts/generate-compatibility.py",
                file=sys.stderr,
            )
            return 1
        print(f"compatibility check OK: {len(data['releases'])} release pairs, HTML is current")
        return 0
    OUTPUT.write_text(page, encoding="utf-8")
    print(f"wrote {OUTPUT.relative_to(ROOT)} ({len(data['releases'])} release pairs)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
