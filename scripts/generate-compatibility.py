#!/usr/bin/env python3
"""Generate the Syna client/server compatibility roadmap.

Source of truth: docs/compatibility.toml
Output:          docs/compatibility.html

The page is a self-contained, interactive dual-axis roadmap: one lane for the
Android client and one for the Rust relay. Selecting a version on either lane
shows compatible, upgrade-required, and incompatible versions on the other
axis. No CDN, no external fonts, and no build step beyond this script.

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
    "upgrade": "Upgrade required",
    "unsupported": "Not compatible",
}
STATUS_ORDER = ("supported", "upgrade", "unsupported")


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
        for key in ("client", "server", "protocol", "summary"):
            if key not in release:
                raise SystemExit(f"error: releases[{index}] is missing '{key}'")
    data["releases"] = sorted(
        releases,
        key=lambda item: (str(item.get("date", "")), version_key(str(item["client"]))),
    )
    return data


def esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def pair_status(client_protocol: int, server_protocol: int, minimum: int) -> tuple[str, str]:
    if client_protocol < minimum:
        return "unsupported", (
            f"Client protocol {client_protocol} is below the supported minimum {minimum}."
        )
    if client_protocol == server_protocol:
        return "supported", "Both sides speak the same protocol version."
    if client_protocol > server_protocol:
        return "upgrade", "The relay is older than the client; upgrade the relay."
    return "upgrade", "The client is older than the relay; upgrade the client."


def unique_versions(releases: list[dict[str, Any]], side: str) -> list[str]:
    return sorted({str(release[side]) for release in releases}, key=version_key, reverse=True)


def build_payload(data: dict[str, Any]) -> dict[str, Any]:
    releases = data["releases"]
    protocol = data.get("protocol", {})
    current = int(protocol.get("current", 1))
    minimum = int(protocol.get("minimum", 1))
    clients = unique_versions(releases, "client")
    servers = unique_versions(releases, "server")
    pairs: dict[str, dict[str, str]] = {}
    for client in clients:
        for server in servers:
            client_protocol = int(
                next(release["protocol"] for release in releases if str(release["client"]) == client)
            )
            server_protocol = int(
                next(release["protocol"] for release in releases if str(release["server"]) == server)
            )
            status, reason = pair_status(client_protocol, server_protocol, minimum)
            pairs[f"{client}|{server}"] = {"status": status, "reason": reason}

    return {
        "protocol": {"current": current, "minimum": minimum},
        "updated": str(data.get("updated", "")),
        "releases": [
            {
                "index": index,
                "client": str(release["client"]),
                "server": str(release["server"]),
                "protocol": int(release["protocol"]),
                "channel": str(release.get("channel", "Community")),
                "date": str(release.get("date", "")),
                "status": str(release.get("status", "supported")),
                "summary": str(release.get("summary", "")),
                "notes": str(release.get("notes", "")),
            }
            for index, release in enumerate(releases)
        ],
        "clientVersions": clients,
        "serverVersions": servers,
        "pairs": pairs,
        "latestClient": clients[0],
        "latestServer": servers[0],
    }


def node_html(side: str, version: str, index: int, date: str, status: str) -> str:
    label = "Android client" if side == "client" else "Rust relay"
    return (
        f'<button class="node node-{side}" type="button" data-side="{side}" '
        f'data-version="{esc(version)}" data-index="{index}" data-status="" '
        f'aria-pressed="false" aria-label="{label} {esc(version)}, {esc(date)}">'
        f'<span class="node-dot" aria-hidden="true"></span>'
        f'<span class="node-version">{esc(version)}</span>'
        f'<span class="node-date">{esc(date)}</span>'
        f"</button>"
    )


def columns_html(data: dict[str, Any]) -> str:
    releases = data["releases"]
    columns: list[str] = []
    for index, release in enumerate(releases):
        columns.append(
            f'<div class="column" data-index="{index}">'
            f'<span class="column-line" aria-hidden="true"></span>'
            f'{node_html("client", str(release["client"]), index, str(release.get("date", "")), "client")}'
            f'{node_html("server", str(release["server"]), index, str(release.get("date", "")), "server")}'
            f"</div>"
        )
    return "".join(columns)


def noscript_matrix(data: dict[str, Any]) -> str:
    releases = data["releases"]
    clients = unique_versions(releases, "client")
    servers = unique_versions(releases, "server")
    minimum = int(data.get("protocol", {}).get("minimum", 1))
    head = "".join(f"<th scope=\"col\">Relay {esc(server)}</th>" for server in servers)
    rows: list[str] = []
    for client in clients:
        cells: list[str] = []
        for server in servers:
            client_protocol = int(
                next(release["protocol"] for release in releases if str(release["client"]) == client)
            )
            server_protocol = int(
                next(release["protocol"] for release in releases if str(release["server"]) == server)
            )
            status, _ = pair_status(client_protocol, server_protocol, minimum)
            cells.append(
                f'<td data-status="{status}">{esc(STATUS_LABELS[status])}</td>'
            )
        rows.append(f"<tr><th scope=\"row\">Client {esc(client)}</th>{''.join(cells)}</tr>")
    return (
        '<div class="matrix-wrap" role="region" aria-label="Compatibility matrix" tabindex="0">'
        '<table class="matrix"><thead><tr><th scope="col">Client \\ Relay</th>'
        f"{head}</tr></thead><tbody>{''.join(rows)}</tbody></table></div>"
    )


TEMPLATE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>Syna compatibility — client and relay roadmap</title>
<style>
:root {
  --bg: #f5f6fa;
  --bg-glow: #e6e9f7;
  --surface: #ffffff;
  --surface-2: #eef0f7;
  --surface-3: #e3e7f2;
  --ink: #12141c;
  --ink-2: #4b5062;
  --ink-3: #787e93;
  --line: #dde1ec;
  --line-strong: #c7ccdc;
  --client: #5b5bd6;
  --client-soft: #ececff;
  --server: #0b8f7d;
  --server-soft: #e1f7f2;
  --ok: #0f7a45;
  --ok-bg: #e2f6ea;
  --warn: #8a5a00;
  --warn-bg: #fff0cf;
  --bad: #a11d1d;
  --bad-bg: #fde4e4;
  --shadow: 0 20px 50px rgba(18, 20, 28, .10);
  --shadow-soft: 0 8px 24px rgba(18, 20, 28, .06);
  --radius: 20px;
}
@media (prefers-color-scheme: dark) {
  :root {
    --bg: #0b0d13;
    --bg-glow: #151a28;
    --surface: #151823;
    --surface-2: #1d2230;
    --surface-3: #272d3e;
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
    --shadow: 0 24px 60px rgba(0, 0, 0, .45);
    --shadow-soft: 0 10px 26px rgba(0, 0, 0, .30);
  }
}
* { box-sizing: border-box; }
html { scroll-behavior: smooth; }
body {
  margin: 0;
  padding: 40px 18px 72px;
  background:
    radial-gradient(1100px 500px at 10% -10%, var(--bg-glow), transparent 68%),
    radial-gradient(900px 440px at 95% 0%, color-mix(in srgb, var(--client) 12%, transparent), transparent 70%),
    var(--bg);
  color: var(--ink);
  font: 15px/1.55 ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
}
.wrap { max-width: 1180px; margin: 0 auto; }
a { color: inherit; }
header.hero {
  padding: 34px 34px 30px;
  border-radius: 28px;
  background: linear-gradient(135deg, color-mix(in srgb, var(--client) 16%, var(--surface)), var(--surface) 60%);
  border: 1px solid var(--line);
  box-shadow: var(--shadow);
}
.eyebrow {
  display: inline-flex; align-items: center; gap: 9px;
  font-size: 12px; font-weight: 750; letter-spacing: .15em; text-transform: uppercase;
  color: var(--ink-3);
}
.eyebrow .spark { width: 9px; height: 9px; border-radius: 50%; background: linear-gradient(135deg, var(--client), var(--server)); }
h1 { margin: 12px 0 8px; font-size: clamp(31px, 5vw, 48px); line-height: 1.03; letter-spacing: -.025em; }
.hero p { margin: 0; max-width: 780px; color: var(--ink-2); font-size: 16px; }
.hero .updated { margin-top: 16px; color: var(--ink-3); font-size: 13px; }
code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: .92em; }

.cards { display: grid; gap: 14px; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); margin: 22px 0 0; }
.card { padding: 18px 20px; border-radius: var(--radius); background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow-soft); }
.card .label { font-size: 11px; font-weight: 750; letter-spacing: .12em; text-transform: uppercase; color: var(--ink-3); }
.card .value { margin-top: 6px; font-size: 27px; font-weight: 780; letter-spacing: -.02em; }
.card .hint { margin-top: 4px; color: var(--ink-2); font-size: 13px; }
.card.client .value { color: var(--client); }
.card.server .value { color: var(--server); }

section { margin-top: 36px; }
h2 { margin: 0 0 6px; font-size: 23px; letter-spacing: -.015em; }
.lede { margin: 0 0 16px; color: var(--ink-2); max-width: 780px; }
.panel { padding: 22px; border-radius: var(--radius); background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow); }

.legend { display: flex; flex-wrap: wrap; gap: 10px 16px; margin: 0 0 18px; padding: 0; list-style: none; }
.legend li { display: inline-flex; align-items: center; gap: 7px; color: var(--ink-2); font-size: 13px; }
.swatch { width: 11px; height: 11px; border-radius: 50%; display: inline-block; }
.swatch.client { background: var(--client); }
.swatch.server { background: var(--server); }
.swatch.ok { background: var(--ok); }
.swatch.warn { background: var(--warn); }
.swatch.bad { background: var(--bad); }

.roadmap { overflow-x: auto; padding: 6px 2px 14px; scrollbar-color: var(--line-strong) transparent; }
.roadmap-inner { min-width: 760px; }
.lane { display: grid; grid-template-columns: 148px 1fr; align-items: center; gap: 16px; }
.lane + .lane { margin-top: 26px; }
.lane-label {
  position: sticky; left: 0; z-index: 3;
  display: flex; align-items: center; gap: 9px;
  padding: 10px 12px; border-radius: 12px;
  background: var(--surface); border: 1px solid var(--line);
  font-size: 13px; font-weight: 750; color: var(--ink-2); white-space: nowrap;
  box-shadow: var(--shadow-soft);
}
.lane-label .dot { width: 10px; height: 10px; border-radius: 50%; }
.lane-label.client .dot { background: var(--client); }
.lane-label.server .dot { background: var(--server); }
.track { position: relative; padding: 10px 0; }
.track::before {
  content: ""; position: absolute; left: 0; right: 0; top: 50%; height: 2px;
  background: linear-gradient(90deg, var(--line), var(--line-strong), var(--line));
  border-radius: 999px;
}
.columns { position: relative; display: grid; grid-template-columns: repeat(var(--cols), minmax(156px, 1fr)); }
.column { position: relative; display: flex; justify-content: center; }
.column-line { position: absolute; top: -34px; bottom: -34px; width: 1px; background: repeating-linear-gradient(to bottom, var(--line-strong) 0 4px, transparent 4px 9px); opacity: .55; }
.column:first-child .column-line, .column:last-child .column-line { display: none; }

.node {
  position: relative; z-index: 2;
  display: inline-flex; flex-direction: column; align-items: center; gap: 3px;
  min-width: 118px; padding: 10px 14px 9px;
  border-radius: 14px; border: 1px solid var(--line-strong);
  background: var(--surface); color: var(--ink);
  font: inherit; cursor: pointer;
  box-shadow: var(--shadow-soft);
  transition: transform .18s ease, box-shadow .18s ease, border-color .18s ease, background .18s ease;
}
.node:hover { transform: translateY(-2px); box-shadow: var(--shadow); }
.node:focus-visible { outline: 3px solid color-mix(in srgb, var(--client) 55%, transparent); outline-offset: 3px; }
.node .node-dot { width: 9px; height: 9px; border-radius: 50%; background: var(--line-strong); }
.node .node-version { font-size: 15px; font-weight: 780; letter-spacing: -.01em; }
.node .node-date { font-size: 10px; color: var(--ink-3); letter-spacing: .02em; }
.node-client .node-dot { background: var(--client); }
.node-server .node-dot { background: var(--server); }
.node.is-selected { border-color: var(--client); background: var(--client-soft); box-shadow: 0 0 0 3px color-mix(in srgb, var(--client) 22%, transparent), var(--shadow); }
.node-server.is-selected { border-color: var(--server); background: var(--server-soft); box-shadow: 0 0 0 3px color-mix(in srgb, var(--server) 22%, transparent), var(--shadow); }
.node.is-paired { border-style: dashed; }
.node[data-status="supported"] { border-color: var(--ok); }
.node[data-status="supported"] .node-dot { background: var(--ok); }
.node[data-status="upgrade"] { border-color: var(--warn); }
.node[data-status="upgrade"] .node-dot { background: var(--warn); }
.node[data-status="unsupported"] { border-color: var(--bad); }
.node[data-status="unsupported"] .node-dot { background: var(--bad); }
.node[data-status="supported"]:not(.is-selected) { background: color-mix(in srgb, var(--ok-bg) 55%, var(--surface)); }
.node[data-status="upgrade"]:not(.is-selected) { background: color-mix(in srgb, var(--warn-bg) 55%, var(--surface)); }
.node[data-status="unsupported"]:not(.is-selected) { background: color-mix(in srgb, var(--bad-bg) 55%, var(--surface)); }

.detail-head { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 12px; }
.detail-head h2 { margin: 0; }
.detail-head .sub { margin: 4px 0 0; color: var(--ink-3); font-size: 13px; }
.ghost-button {
  border: 1px solid var(--line-strong); background: var(--surface-2); color: var(--ink-2);
  border-radius: 999px; padding: 8px 14px; font: inherit; font-size: 13px; font-weight: 700; cursor: pointer;
}
.ghost-button:hover { background: var(--surface-3); }
.ghost-button:focus-visible { outline: 3px solid color-mix(in srgb, var(--client) 55%, transparent); outline-offset: 2px; }
.group { margin-top: 20px; }
.group h3 { display: flex; align-items: center; gap: 8px; margin: 0 0 10px; font-size: 14px; letter-spacing: .02em; }
.group h3 .count { display: inline-grid; place-items: center; min-width: 22px; height: 22px; padding: 0 7px; border-radius: 999px; background: var(--surface-2); color: var(--ink-2); font-size: 11px; }
.cards2 { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); }
.pair-card { padding: 14px 16px; border-radius: 15px; background: var(--surface); border: 1px solid var(--line); }
.pair-card[data-status="supported"] { border-left: 4px solid var(--ok); }
.pair-card[data-status="upgrade"] { border-left: 4px solid var(--warn); }
.pair-card[data-status="unsupported"] { border-left: 4px solid var(--bad); }
.pair-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 10px; }
.pair-head h4 { margin: 0; font-size: 15px; }
.pair-card p { margin: 8px 0 0; color: var(--ink-2); font-size: 13px; }
.pair-card .pair-summary { color: var(--ink); }
.pair-card .pair-note { color: var(--ink-3); font-size: 12px; }
.pill { display: inline-flex; align-items: center; gap: 6px; padding: 4px 9px; border-radius: 999px; font-size: 11px; font-weight: 750; white-space: nowrap; }
.pill-supported { background: var(--ok-bg); color: var(--ok); }
.pill-upgrade { background: var(--warn-bg); color: var(--warn); }
.pill-unsupported { background: var(--bad-bg); color: var(--bad); }
.empty { color: var(--ink-3); font-size: 13px; }
.rules { display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(240px, 1fr)); }
.rules article { padding: 15px 17px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); }
.rules h3 { margin: 0 0 5px; font-size: 14px; }
.rules p { margin: 0; color: var(--ink-2); font-size: 13px; }
footer { margin-top: 36px; color: var(--ink-3); font-size: 12px; }
footer a { color: var(--ink-2); }
.noscript { margin-top: 20px; padding: 16px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); }
.matrix-wrap { overflow: auto; border-radius: 12px; border: 1px solid var(--line); }
.matrix { width: 100%; border-collapse: collapse; }
.matrix th, .matrix td { padding: 10px 12px; text-align: left; border-bottom: 1px solid var(--line); font-size: 13px; }
.matrix td[data-status="supported"] { color: var(--ok); font-weight: 700; }
.matrix td[data-status="upgrade"] { color: var(--warn); font-weight: 700; }
.matrix td[data-status="unsupported"] { color: var(--bad); font-weight: 700; }
@media (max-width: 620px) {
  body { padding: 22px 12px 48px; }
  header.hero { padding: 24px 20px; }
  .lane { grid-template-columns: 112px 1fr; gap: 10px; }
  .lane-label { padding: 8px 10px; font-size: 12px; }
  .roadmap-inner { min-width: 700px; }
}
@media print {
  body { background: #fff; color: #000; padding: 0; }
  header.hero, .card, .panel, .pair-card, .rules article, .lane-label { box-shadow: none; }
  .node { cursor: default; }
  .ghost-button { display: none; }
}
</style>
</head>
<body>
<div class="wrap">
  <header class="hero">
    <div class="eyebrow"><span class="spark"></span>Syna Community</div>
    <h1>Compatibility roadmap</h1>
    <p>Two parallel lanes: the Android client above, the Rust relay below. Select any version to see which versions on the other lane are compatible, need an upgrade, or are not compatible.</p>
    <p class="updated">Last reviewed __UPDATED__ · Source: <code>docs/compatibility.toml</code></p>
  </header>

  <div class="cards">
    <div class="card client"><div class="label">Latest client</div><div class="value">__CLIENT_VERSION__</div><div class="hint">Android</div></div>
    <div class="card server"><div class="label">Latest relay</div><div class="value">__SERVER_VERSION__</div><div class="hint">syna-server</div></div>
    <div class="card"><div class="label">Protocol</div><div class="value">__PROTOCOL_CURRENT__</div><div class="hint">Minimum supported: __PROTOCOL_MIN__</div></div>
    <div class="card"><div class="label">Release pairs</div><div class="value">__PAIR_COUNT__</div><div class="hint">Click a node to compare</div></div>
  </div>

  <section aria-labelledby="roadmap-heading">
    <h2 id="roadmap-heading">Client and relay lanes</h2>
    <p class="lede">Each column is one release pair. Dashed vertical guides show the pairing; the lane color identifies which side a version belongs to.</p>
    <ul class="legend">
      <li><span class="swatch client"></span>Android client</li>
      <li><span class="swatch server"></span>Rust relay</li>
      <li><span class="swatch ok"></span>Compatible</li>
      <li><span class="swatch warn"></span>Upgrade required</li>
      <li><span class="swatch bad"></span>Not compatible</li>
    </ul>
    <div class="panel">
      <div class="roadmap">
        <div class="roadmap-inner">
          <div class="lane">
            <div class="lane-label client"><span class="dot"></span>Android client</div>
            <div class="track">
              <div class="columns" style="--cols: __COLUMN_COUNT__">__COLUMNS__</div>
            </div>
          </div>
          <div class="lane">
            <div class="lane-label server"><span class="dot"></span>Rust relay</div>
            <div class="track">
              <div class="columns" style="--cols: __COLUMN_COUNT__">__COLUMNS__</div>
            </div>
          </div>
        </div>
      </div>
    </div>
  </section>

  <section aria-labelledby="detail-heading">
    <div class="detail-head">
      <div>
        <h2 id="detail-heading">Compatibility details</h2>
        <p class="sub" id="detail-title">Select a version</p>
        <p class="sub" id="detail-subtitle"></p>
      </div>
      <button class="ghost-button" type="button" id="reset-selection">Reset selection</button>
    </div>
    <div class="panel" aria-live="polite" aria-atomic="false">
      <div id="detail-groups" class="details"></div>
    </div>
  </section>

  <section aria-labelledby="rules-heading">
    <h2 id="rules-heading">Upgrade rules</h2>
    <div class="rules">
      <article><h3>Same protocol</h3><p>Compatible. Keep both lanes on a supported release for security fixes.</p></article>
      <article><h3>Client ahead of relay</h3><p>Upgrade the relay first. A newer client may use protocol fields an older relay cannot serve.</p></article>
      <article><h3>Relay ahead of client</h3><p>Upgrade the Android client. The relay keeps a minimum accepted protocol version.</p></article>
      <article><h3>Below minimum</h3><p>Not compatible. Upgrade both sides; the relay rejects the handshake.</p></article>
    </div>
  </section>

  <noscript>
    <div class="noscript">
      <p><strong>JavaScript is off.</strong> The static matrix below is the same data; select a version after enabling JavaScript for the interactive roadmap.</p>
      __NOSCRIPT_MATRIX__
    </div>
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
  const nodes = Array.from(document.querySelectorAll(".node"));
  const detailTitle = document.getElementById("detail-title");
  const detailSubtitle = document.getElementById("detail-subtitle");
  const detailGroups = document.getElementById("detail-groups");
  const resetButton = document.getElementById("reset-selection");

  function centerSelected() {
    const selected = document.querySelector(".node.is-selected");
    if (selected) {
      selected.scrollIntoView({ block: "nearest", inline: "center", behavior: "auto" });
    }
  }

  const STATUS_LABEL = {
    supported: "Compatible",
    upgrade: "Upgrade required",
    unsupported: "Not compatible",
  };
  const STATUS_ORDER = ["supported", "upgrade", "unsupported"];

  const escapeHtml = (value) =>
    String(value).replace(/[&<>"']/g, (character) => ({
      "&": "&amp;",
      "<": "&lt;",
      ">": "&gt;",
      '"': "&quot;",
      "'": "&#39;",
    })[character]);

  const pair = (client, server) =>
    data.pairs[`${client}|${server}`] || {
      status: "unsupported",
      reason: "No compatibility data for this pair.",
    };

  const releaseFor = (side, version) =>
    data.releases
      .filter((release) => release[side] === version)
      .sort((left, right) => right.index - left.index)[0] || null;

  function card(status, version, otherSide, reason, release) {
    const sideLabel = otherSide === "client" ? "Client" : "Relay";
    return `<article class="pair-card" data-status="${status}">
      <div class="pair-head">
        <h4>${sideLabel} ${escapeHtml(version)}</h4>
        <span class="pill pill-${status}">${STATUS_LABEL[status]}</span>
      </div>
      <p>${escapeHtml(reason)}</p>
      ${release && release.summary ? `<p class="pair-summary">${escapeHtml(release.summary)}</p>` : ""}
      ${release && release.notes ? `<p class="pair-note">${escapeHtml(release.notes)}</p>` : ""}
    </article>`;
  }

  function renderDetails(side, version) {
    const otherSide = side === "client" ? "server" : "client";
    const versions = otherSide === "client" ? data.clientVersions : data.serverVersions;
    const selected = releaseFor(side, version);
    detailTitle.textContent = `${side === "client" ? "Android client" : "Rust relay"} ${version}`;
    detailSubtitle.textContent = selected
      ? `Protocol ${selected.protocol} · ${selected.channel} · ${selected.date}`
      : "";

    const groups = { supported: [], upgrade: [], unsupported: [] };
    versions.forEach((otherVersion) => {
      const client = side === "client" ? version : otherVersion;
      const server = side === "client" ? otherVersion : version;
      const result = pair(client, server);
      groups[result.status].push({
        version: otherVersion,
        reason: result.reason,
        release: releaseFor(otherSide, otherVersion),
      });
    });

    const html = STATUS_ORDER.map((status) => {
      const items = groups[status];
      const cards = items.length
        ? `<div class="cards2">${items.map((item) =>
            card(status, item.version, otherSide, item.reason, item.release)
          ).join("")}</div>`
        : '<p class="empty">No versions in this category.</p>';
      return `<section class="group">
        <h3>${STATUS_LABEL[status]} <span class="count">${items.length}</span></h3>
        ${cards}
      </section>`;
    }).join("");

    detailGroups.innerHTML = html;
  }

  function select(side, version, options = {}) {
    const otherSide = side === "client" ? "server" : "client";
    const selectedNode = nodes.find(
      (node) => node.dataset.side === side && node.dataset.version === version
    );
    const selectedIndex = selectedNode ? Number(selectedNode.dataset.index) : -1;

    nodes.forEach((node) => {
      const nodeSide = node.dataset.side;
      const nodeVersion = node.dataset.version;
      const isSelected = nodeSide === side && nodeVersion === version;
      node.classList.toggle("is-selected", isSelected);
      node.setAttribute("aria-pressed", String(isSelected));
      node.classList.toggle(
        "is-paired",
        nodeSide === otherSide && Number(node.dataset.index) === selectedIndex
      );
      if (nodeSide === otherSide) {
        const client = side === "client" ? version : nodeVersion;
        const server = side === "client" ? nodeVersion : version;
        node.dataset.status = pair(client, server).status;
      } else {
        node.dataset.status = "";
      }
    });

    renderDetails(side, version);
    if (!options.silent) {
      history.replaceState(null, "", `#${side}-${version}`);
    }
  }

  nodes.forEach((node) => {
    node.addEventListener("click", () => select(node.dataset.side, node.dataset.version));
  });

  resetButton.addEventListener("click", () => {
    select("client", data.latestClient);
    centerSelected();
  });

  const fromHash = () => {
    const raw = window.location.hash.replace(/^#/, "");
    const separator = raw.indexOf("-");
    if (separator < 0) return false;
    const side = raw.slice(0, separator);
    const version = raw.slice(separator + 1);
    const versions = side === "client" ? data.clientVersions : side === "server" ? data.serverVersions : [];
    if (!versions.includes(version)) return false;
    select(side, version, { silent: true });
    return true;
  };

  window.addEventListener("hashchange", fromHash);
  if (!fromHash()) {
    select("client", data.latestClient, { silent: true });
  }
  centerSelected();
})();
</script>
</body>
</html>
"""


def render(data: dict[str, Any]) -> str:
    payload = build_payload(data)
    releases = payload["releases"]
    latest = releases[-1] if releases else {}
    html_text = (
        TEMPLATE.replace("__UPDATED__", esc(payload["updated"]))
        .replace("__CLIENT_VERSION__", esc(payload["latestClient"]))
        .replace("__SERVER_VERSION__", esc(payload["latestServer"]))
        .replace("__PROTOCOL_CURRENT__", esc(payload["protocol"]["current"]))
        .replace("__PROTOCOL_MIN__", esc(payload["protocol"]["minimum"]))
        .replace("__PAIR_COUNT__", str(len(releases)))
        .replace("__COLUMN_COUNT__", str(len(releases)))
        .replace("__COLUMNS__", columns_html(payload))
        .replace("__NOSCRIPT_MATRIX__", noscript_matrix(payload))
        .replace(
            "__DATA_JSON__",
            json.dumps(payload, ensure_ascii=False, separators=(",", ":")).replace("</", "<\\/"),
        )
    )
    # Keep the latest release visible in the static HTML for simple scrapers.
    html_text = html_text.replace(
        "<body>",
        f'<body data-latest-client="{esc(latest.get("client", ""))}" '
        f'data-latest-server="{esc(latest.get("server", ""))}">',
        1,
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
