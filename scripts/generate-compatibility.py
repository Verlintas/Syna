#!/usr/bin/env python3
"""Generate the Syna client/server compatibility page.

Source of truth: docs/compatibility.toml
Output:          docs/compatibility.html

Usage:
    python3 scripts/generate-compatibility.py            # write the page
    python3 scripts/generate-compatibility.py --check    # fail if stale

The page is intentionally self-contained: no CDN, no web fonts, no JavaScript.
It works from a local file, a GitHub blob view, and the static site, and it
respects the reader's light/dark preference.
"""

from __future__ import annotations

import html
import sys
import tomllib
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "docs" / "compatibility.toml"
OUTPUT = ROOT / "docs" / "compatibility.html"

STATUS_LABELS = {
    "supported": "Supported",
    "current": "Current",
    "superseded": "Superseded",
    "upgrade": "Upgrade required",
    "unsupported": "Not compatible",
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
        for key in ("client", "server", "protocol", "summary"):
            if key not in release:
                raise SystemExit(f"error: releases[{index}] is missing '{key}'")
    return data


def esc(value: Any) -> str:
    return html.escape(str(value), quote=True)


def pair_status(client_protocol: int, server_protocol: int, minimum: int) -> tuple[str, str]:
    """Return (status key, human explanation) for one client/server pair."""
    if client_protocol < minimum:
        return "unsupported", f"Client protocol {client_protocol} is below the supported minimum {minimum}."
    if client_protocol == server_protocol:
        return "supported", "Both sides speak the same protocol version."
    if client_protocol > server_protocol:
        return "upgrade", "The relay is older than the client; upgrade the relay."
    return "upgrade", "The client is older than the relay; upgrade the client."


def status_icon(status: str) -> str:
    return {
        "supported": "✓",
        "current": "●",
        "superseded": "·",
        "upgrade": "↑",
        "unsupported": "✕",
    }.get(status, "?")


def matrix_html(releases: list[dict[str, Any]], minimum: int) -> str:
    clients = sorted({str(release["client"]) for release in releases}, key=version_key, reverse=True)
    servers = sorted({str(release["server"]) for release in releases}, key=version_key, reverse=True)
    protocol_by_version: dict[tuple[str, str], int] = {}
    for release in releases:
        protocol_by_version[(str(release["client"]), str(release["server"]))] = int(release["protocol"])

    head = "".join(f'<th scope="col">Relay {esc(server)}</th>' for server in servers)
    rows: list[str] = []
    for client in clients:
        cells: list[str] = []
        for server in servers:
            protocol = protocol_by_version.get((client, server))
            if protocol is None:
                # Cross-version pair: use the client's protocol as the lower
                # bound and the server's release protocol as the other side.
                client_protocol = next(
                    int(release["protocol"]) for release in releases if str(release["client"]) == client
                )
                server_protocol = next(
                    int(release["protocol"]) for release in releases if str(release["server"]) == server
                )
                protocol = min(client_protocol, server_protocol)
                status, reason = pair_status(client_protocol, server_protocol, minimum)
            else:
                status, reason = pair_status(protocol, protocol, minimum)
            cells.append(
                f'<td class="cell" data-status="{esc(status)}" title="{esc(reason)}">'
                f'<span class="pill pill-{esc(status)}"><span aria-hidden="true">{status_icon(status)}</span>'
                f'<span>{esc(STATUS_LABELS.get(status, status))}</span></span>'
                f'<span class="cell-reason">{esc(reason)}</span></td>'
            )
        rows.append(
            f'<tr><th scope="row">Client {esc(client)}</th>{"".join(cells)}</tr>'
        )
    return (
        '<div class="matrix-wrap" role="region" aria-label="Client and relay compatibility matrix" tabindex="0">'
        "<table class=\"matrix\">"
        f"<thead><tr><th scope=\"col\">Client \\ Relay</th>{head}</tr></thead>"
        f"<tbody>{''.join(rows)}</tbody>"
        "</table></div>"
    )


def release_cards(releases: list[dict[str, Any]]) -> str:
    cards: list[str] = []
    for release in sorted(releases, key=lambda item: version_key(str(item["client"])), reverse=True):
        status = str(release.get("status", "supported"))
        cards.append(
            f'<article class="release" data-status="{esc(status)}">'
            f'<div class="release-head"><h3>Client {esc(release["client"])} · Relay {esc(release["server"])}</h3>'
            f'<span class="pill pill-{esc(status)}"><span aria-hidden="true">{status_icon(status)}</span>'
            f'<span>{esc(STATUS_LABELS.get(status, status))}</span></span></div>'
            f'<p class="release-summary">{esc(release["summary"])}</p>'
            f'<dl class="release-meta">'
            f'<div><dt>Protocol</dt><dd>{esc(release["protocol"])}</dd></div>'
            f'<div><dt>Channel</dt><dd>{esc(release.get("channel", "Community"))}</dd></div>'
            f'<div><dt>Released</dt><dd>{esc(release.get("date", "—"))}</dd></div>'
            f'</dl>'
            + (
                f'<p class="release-note">{esc(release["notes"])}</p>'
                if release.get("notes")
                else ""
            )
            + "</article>"
        )
    return "".join(cards)


def render(data: dict[str, Any]) -> str:
    releases: list[dict[str, Any]] = data["releases"]
    protocol = data.get("protocol", {})
    current_protocol = int(protocol.get("current", 1))
    minimum = int(protocol.get("minimum", 1))
    latest = max(releases, key=lambda item: version_key(str(item["client"])))
    supported_pairs = sum(
        1
        for client in releases
        for server in releases
        if pair_status(int(client["protocol"]), int(server["protocol"]), minimum)[0] == "supported"
    )
    total_pairs = len(releases) * len(releases)
    updated = esc(data.get("updated", "—"))

    return f"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="color-scheme" content="light dark">
<title>Syna compatibility — client and relay versions</title>
<style>
:root {{
  --bg: #f6f7f9;
  --bg-glow: #e8ecf6;
  --surface: #ffffff;
  --surface-2: #f0f2f7;
  --ink: #14161c;
  --ink-2: #4c5160;
  --ink-3: #7b8092;
  --line: #dfe2ea;
  --accent: #5b5bd6;
  --accent-ink: #ffffff;
  --ok-bg: #e4f6ec;
  --ok-ink: #0f6b3d;
  --warn-bg: #fff1d6;
  --warn-ink: #8a5a00;
  --bad-bg: #fde5e5;
  --bad-ink: #9c1c1c;
  --shadow: 0 18px 45px rgba(20, 22, 28, .10);
  --radius: 18px;
}}
@media (prefers-color-scheme: dark) {{
  :root {{
    --bg: #0d0f14;
    --bg-glow: #171b26;
    --surface: #161922;
    --surface-2: #1e2230;
    --ink: #f4f5f8;
    --ink-2: #b9bece;
    --ink-3: #868ca0;
    --line: #2b3040;
    --accent: #a5a5ff;
    --accent-ink: #12131a;
    --ok-bg: #123322;
    --ok-ink: #7ee2aa;
    --warn-bg: #3a2d12;
    --warn-ink: #ffd27a;
    --bad-bg: #3c1a1a;
    --bad-ink: #ff9e9e;
    --shadow: 0 22px 55px rgba(0, 0, 0, .45);
  }}
}}
* {{ box-sizing: border-box; }}
html {{ background: var(--bg); }}
body {{
  margin: 0;
  padding: 40px 18px 72px;
  background:
    radial-gradient(1100px 480px at 12% -12%, var(--bg-glow), transparent 70%),
    radial-gradient(900px 420px at 92% 0%, color-mix(in srgb, var(--accent) 14%, transparent), transparent 70%),
    var(--bg);
  color: var(--ink);
  font: 15px/1.55 ui-sans-serif, system-ui, -apple-system, "Segoe UI", Roboto, "Helvetica Neue", Arial, sans-serif;
}}
.wrap {{ max-width: 1080px; margin: 0 auto; }}
header.hero {{
  padding: 34px 34px 30px;
  border-radius: 26px;
  background: linear-gradient(135deg, color-mix(in srgb, var(--accent) 20%, var(--surface)), var(--surface) 62%);
  border: 1px solid var(--line);
  box-shadow: var(--shadow);
}}
.eyebrow {{
  display: inline-flex; align-items: center; gap: 8px;
  font-size: 12px; font-weight: 700; letter-spacing: .14em; text-transform: uppercase;
  color: var(--ink-3);
}}
.eyebrow .dot {{ width: 8px; height: 8px; border-radius: 50%; background: var(--accent); }}
h1 {{ margin: 12px 0 8px; font-size: clamp(30px, 5vw, 46px); line-height: 1.05; letter-spacing: -.02em; }}
.hero p {{ margin: 0; max-width: 760px; color: var(--ink-2); font-size: 16px; }}
.hero .updated {{ margin-top: 16px; color: var(--ink-3); font-size: 13px; }}

.cards {{ display: grid; gap: 14px; grid-template-columns: repeat(auto-fit, minmax(190px, 1fr)); margin: 22px 0 0; }}
.card {{
  padding: 18px 20px; border-radius: var(--radius);
  background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow);
}}
.card .label {{ font-size: 12px; font-weight: 700; letter-spacing: .1em; text-transform: uppercase; color: var(--ink-3); }}
.card .value {{ margin-top: 6px; font-size: 26px; font-weight: 750; letter-spacing: -.02em; }}
.card .hint {{ margin-top: 4px; color: var(--ink-2); font-size: 13px; }}

section {{ margin-top: 34px; }}
h2 {{ margin: 0 0 6px; font-size: 22px; letter-spacing: -.01em; }}
.lede {{ margin: 0 0 16px; color: var(--ink-2); }}
.panel {{
  padding: 20px; border-radius: var(--radius);
  background: var(--surface); border: 1px solid var(--line); box-shadow: var(--shadow);
}}

.matrix-wrap {{ overflow: auto; border-radius: 14px; border: 1px solid var(--line); }}
table {{ width: 100%; border-collapse: collapse; background: var(--surface); }}
.matrix th, .matrix td {{ padding: 14px 16px; text-align: left; border-bottom: 1px solid var(--line); vertical-align: top; }}
.matrix thead th {{ position: sticky; top: 0; background: var(--surface-2); font-size: 13px; color: var(--ink-2); z-index: 1; }}
.matrix tbody th {{ white-space: nowrap; font-size: 14px; }}
.matrix tbody tr:last-child th, .matrix tbody tr:last-child td {{ border-bottom: 0; }}
.cell-reason {{ display: block; margin-top: 6px; color: var(--ink-3); font-size: 12px; max-width: 260px; }}

.pill {{
  display: inline-flex; align-items: center; gap: 7px;
  padding: 5px 10px; border-radius: 999px; font-size: 12px; font-weight: 700;
  background: var(--surface-2); color: var(--ink-2); white-space: nowrap;
}}
.pill span[aria-hidden] {{ font-size: 13px; }}
.pill-supported, .pill-current {{ background: var(--ok-bg); color: var(--ok-ink); }}
.pill-upgrade {{ background: var(--warn-bg); color: var(--warn-ink); }}
.pill-unsupported {{ background: var(--bad-bg); color: var(--bad-ink); }}
.pill-superseded {{ background: var(--surface-2); color: var(--ink-3); }}

.releases {{ display: grid; gap: 14px; grid-template-columns: repeat(auto-fit, minmax(280px, 1fr)); }}
.release {{ padding: 18px 20px; border-radius: var(--radius); background: var(--surface); border: 1px solid var(--line); }}
.release-head {{ display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }}
.release h3 {{ margin: 0; font-size: 16px; }}
.release-summary {{ margin: 10px 0 12px; color: var(--ink-2); }}
.release-meta {{ display: grid; grid-template-columns: repeat(3, 1fr); gap: 8px; margin: 0; }}
.release-meta div {{ padding: 8px 10px; border-radius: 10px; background: var(--surface-2); }}
.release-meta dt {{ font-size: 10px; text-transform: uppercase; letter-spacing: .08em; color: var(--ink-3); }}
.release-meta dd {{ margin: 2px 0 0; font-weight: 700; font-size: 13px; }}
.release-note {{ margin: 12px 0 0; color: var(--ink-3); font-size: 12px; }}

.guidance {{ display: grid; gap: 12px; grid-template-columns: repeat(auto-fit, minmax(250px, 1fr)); }}
.guidance article {{ padding: 16px 18px; border-radius: 14px; background: var(--surface); border: 1px solid var(--line); }}
.guidance h3 {{ margin: 0 0 6px; font-size: 15px; }}
.guidance p {{ margin: 0; color: var(--ink-2); font-size: 13px; }}

footer {{ margin-top: 36px; color: var(--ink-3); font-size: 12px; }}
footer a {{ color: var(--ink-2); }}
code {{ font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: .92em; }}
@media (max-width: 620px) {{
  body {{ padding: 22px 12px 48px; }}
  header.hero {{ padding: 24px 20px; }}
  .release-meta {{ grid-template-columns: 1fr; }}
}}
@media print {{
  body {{ background: #fff; color: #000; padding: 0; }}
  header.hero, .card, .panel, .release, .guidance article {{ box-shadow: none; }}
}}
</style>
</head>
<body>
<div class="wrap">
  <header class="hero">
    <div class="eyebrow"><span class="dot"></span>Syna Community</div>
    <h1>Compatibility</h1>
    <p>Which Android client works with which Rust relay. Compatibility is decided by the wire protocol version, not by matching release numbers.</p>
    <p class="updated">Last reviewed {updated} · Source: <code>docs/compatibility.toml</code></p>
  </header>

  <div class="cards">
    <div class="card"><div class="label">Current client</div><div class="value">{esc(latest["client"])}</div><div class="hint">Android</div></div>
    <div class="card"><div class="label">Current relay</div><div class="value">{esc(latest["server"])}</div><div class="hint">syna-server</div></div>
    <div class="card"><div class="label">Protocol</div><div class="value">{current_protocol}</div><div class="hint">Minimum supported: {minimum}</div></div>
    <div class="card"><div class="label">Compatible pairs</div><div class="value">{supported_pairs}/{total_pairs}</div><div class="hint">Listed release combinations</div></div>
  </div>

  <section aria-labelledby="matrix-heading">
    <h2 id="matrix-heading">Compatibility matrix</h2>
    <p class="lede">Rows are Android clients, columns are relays. A green cell means both sides speak the same protocol version.</p>
    <div class="panel">{matrix_html(releases, minimum)}</div>
  </section>

  <section aria-labelledby="releases-heading">
    <h2 id="releases-heading">Release pairs</h2>
    <p class="lede">The version each side ships in a release. The relay can move independently of the client.</p>
    <div class="releases">{release_cards(releases)}</div>
  </section>

  <section aria-labelledby="guidance-heading">
    <h2 id="guidance-heading">Upgrade guidance</h2>
    <div class="guidance">
      <article><h3>Same protocol</h3><p>No action needed. Keep both sides on a supported release for security fixes.</p></article>
      <article><h3>Client ahead of relay</h3><p>Update the relay first. A newer client may use protocol fields an older relay cannot serve.</p></article>
      <article><h3>Relay ahead of client</h3><p>Update the Android client. The relay keeps the minimum protocol version it accepts.</p></article>
      <article><h3>Protocol below minimum</h3><p>Unsupported. Upgrade both sides; the relay will reject the handshake.</p></article>
    </div>
  </section>

  <footer>
    <p>This page is generated from <a href="compatibility.toml"><code>docs/compatibility.toml</code></a>. Run <code>python3 scripts/generate-compatibility.py</code> after editing it; CI fails when the HTML is stale.</p>
  </footer>
</div>
</body>
</html>
"""


def main() -> int:
    check = "--check" in sys.argv[1:]
    data = load()
    page = render(data)
    if check:
        if not OUTPUT.exists():
            print(f"error: {OUTPUT.relative_to(ROOT)} is missing; run scripts/generate-compatibility.py", file=sys.stderr)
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
