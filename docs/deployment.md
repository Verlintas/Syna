# Deployment and reachability (M1)

For the install-to-restore runbook, see [self-hosting.md](self-hosting.md).
This page focuses on listener, reachability, and tunnel details.

Syna v1 is self-hosted. The relay must be reachable by every Android client over
TCP; there is no third-party push or rendezvous service.

## Listener

The Rust server has one TCP listener:

| Variable | Default | Meaning |
| --- | --- | --- |
| `SYNA_BIND` | `127.0.0.1:8443` | IP literal and port. Hostnames are not resolved. |
| `SYNA_TLS` | off in the binary, on in the GUI | `1`/`true`/`yes` enables HTTPS with the persisted self-signed certificate. |
| `SYNA_DATA_ROOT` | unset | One folder for all live data. Derives the four paths below. |
| `SYNA_TLS_DIR` | `<root>/tls` or `./tls` | `cert.pem` and `key.pem`, generated together if either is missing. |
| `SYNA_DB` | `<root>/syna.db` or `syna.db` | SQLite database. |
| `SYNA_BLOBS` | `<root>/blobs` or `./blobs` | Encrypted attachments. |
| `SYNA_AVATARS` | `<root>/avatars` or `./avatars` | Server-visible avatar images. |
| `SYNA_ADVERTISE_URL` | unset | Optional phone-reachable origin used only to print a headless `syna://setup` link. |

`SYNA_DATA_ROOT` is the simple layout. The older per-component variables still
win, so an existing deployment does not need to move its files:

```sh
SYNA_DATA_ROOT=/srv/syna SYNA_TLS=1 SYNA_BIND=0.0.0.0:8443 ./syna-server
# database: /srv/syna/syna.db, TLS: /srv/syna/tls,
# blobs: /srv/syna/blobs, avatars: /srv/syna/avatars
```

`SYNA_DB`, `SYNA_TLS_DIR`, `SYNA_BLOBS`, and `SYNA_AVATARS` each override their
root-derived path. This is also how the Server GUI migrates an existing layout
without changing the relay protocol.

## Runtime sizing

The binary sizes its Tokio runtime and SQLite connections from the host it is
running on. No machine-specific values are compiled in. The defaults scale with
logical CPUs and total RAM:

- SQLite readers: about half the logical CPUs, bounded to 2–16 (1 on a
  single-CPU host).
- Tokio workers: about twice the reader count, bounded by the logical CPU count
  and capped at 32.
- SQLite page cache: RAM/128 per connection, bounded to 16–512 MiB.
- SQLite mmap: RAM/32 per connection, bounded to 64 MiB–1 GiB.
- WAL autocheckpoint: derived from the page cache, bounded to 1,000–10,000
  pages.
- The busy timeout remains 5 seconds so a concurrent writer waits instead of
  failing immediately.

The startup log prints the detected profile. SQLite still has a single writer;
the pool only parallelizes reads. Writes remain serialized by SQLite itself.

| Variable | Meaning |
| --- | --- |
| `SYNA_DB_POOL_SIZE` | Override the reader count (1–64). |
| `SYNA_WORKER_THREADS` | Override the Tokio worker count (1–256). |
| `SYNA_SQLITE_CACHE_MB` | Override the per-connection page cache. |
| `SYNA_SQLITE_MMAP_MB` | Override the per-connection mmap target. |
| `SYNA_DB_BUSY_TIMEOUT_MS` | Override the writer busy timeout (100–60000 ms). |

Examples:

```sh
# loopback only (default)
SYNA_BIND=127.0.0.1:8443 SYNA_TLS=1 cargo run -p syna-server

# all IPv4 interfaces on the LAN/VPN
SYNA_BIND=0.0.0.0:8443 SYNA_TLS=1 cargo run -p syna-server

# one address / IPv6
SYNA_BIND=192.168.1.20:8443 SYNA_TLS=1 cargo run -p syna-server
SYNA_BIND=[::]:8443 SYNA_TLS=1 cargo run -p syna-server
```

Do not expose a non-loopback listener without TLS and a firewall. The server
prints a warning when it is started outside loopback with TLS disabled. TLS is
restricted to TLS 1.3.

The desktop GUI supervises a local child process. **Advertised URL** is GUI-only
metadata used to build `syna://setup` QR codes; it does not change the listener.
Set it to the exact origin a phone can reach (`https://<host>:<port>`, no path,
query, or fragment). The headless binary prints the server ID, TLS
fingerprint, setup code, and invite code. Set `SYNA_ADVERTISE_URL` (for example
`https://relay.example.test:8443`) to print a matching `syna://setup` link; the
scheme must match `SYNA_TLS` (`https` with TLS, `http` without). It does not
implement a reachability check or NAT traversal.

## What works today

| Deployment | Works | Notes |
| --- | --- | --- |
| Loopback + Android emulator | Yes | Development only. |
| Same LAN | Yes | Bind a LAN IP or `0.0.0.0`, advertise `https://<LAN-IP>:8443`, allow TCP 8443. |
| VPS with public IPv4/IPv6 | Yes | Simplest production-style path. Run headless under a process manager. |
| Public IPv6 + DDNS | Yes | Bind `[::]:8443`; clients must have IPv6. No IPv4 fallback. |
| Port forward + DDNS | Yes, with public IPv4 | No UPnP/NAT-PMP/PCP; configure the router manually. CGNAT makes this impossible. |
| Tailscale/WireGuard direct | Yes | Join the phone to the overlay; advertise the overlay IP. TLS terminates at Syna. |
| L4 TCP/TLS passthrough tunnel | Yes | SSH `-R`, frp, rathole, nginx `stream`, HAProxy TCP. TLS must terminate at Syna. |
| TLS-terminating HTTP proxy | No | nginx/Caddy/Cloudflare Tunnel/Tailscale Serve/Funnel use another certificate. Android pins the Syna leaf certificate and auth binds to it. |
| Proxy with a path prefix | No | Routes are root-level and the Android URL normalizer rejects paths. |
| `PROXY` protocol / trusted `X-Forwarded-For` | No | Not implemented in M1. |

## No built-in NAT traversal

There is no STUN/TURN/ICE, hole punching, UPnP, NAT-PMP/PCP, DDNS client,
built-in relay, VPN, or tunnel. “Relay” in Syna means the store-and-forward
message server, not a TURN/NAT relay for clients.

When there is no public IP, choose an operator-controlled path:

1. **VPN overlay** — Tailscale, WireGuard, or another private network. This is
   the least invasive option and keeps TLS end-to-end.
2. **L4 tunnel** — forward raw TCP to a public VPS; do not terminate TLS or
   rewrite paths.
3. **Port forwarding + DDNS** — only with a real public address, not CGNAT.

The tunnel/proxy must pass the WebSocket event path `/v1/events` and permit
long-lived connections.

### ChmlFrp (frp) example

ChmlFrp exposes TCP tunnels, which are the correct kind for Syna: TLS terminates
at the Syna server and the tunnel only forwards bytes. Do **not** create an
HTTP or HTTPS tunnel; those modes terminate TLS at the tunnel edge and break
certificate pinning and auth.

1. Start Syna with TLS on a loopback or LAN port:

   ```sh
   SYNA_DB=./syna.db SYNA_TLS=1 SYNA_BIND=127.0.0.1:8443 \
   SYNA_BLOBS=./blobs SYNA_AVATARS=./avatars cargo run -p syna-server
   ```

2. In ChmlFrp create a tunnel with:
   - **本地 IP / local IP:** `127.0.0.1`
   - **端口类型 / protocol:** `TCP` (not HTTP/HTTPS/UDP)
   - **内网端口 / local port:** `8443`
   - **外网端口 / remote port:** any port assigned by the node

3. Set the GUI **Advertised URL** to the public TCP endpoint reported by
   ChmlFrp, for example `https://node.example.net:12345`, then scan the setup
   QR. Keep the scheme `https`; the QR carries Syna's TLS certificate
   fingerprint. If using headless mode, pass the same origin as
   `SYNA_ADVERTISE_URL`.

4. Keep `SYNA_TLS=1`. The tunnel forwards the TLS handshake and the WebSocket
   `/v1/events` upgrade without rewriting paths. ChmlFrp's HTTP/HTTPS tunnel
   types are not compatible; use TCP for both REST and WebSocket traffic.

Free ChmlFrp nodes are bandwidth-limited, which is fine for text and profiles
but may make large attachments slow. See [tunnels.md](tunnels.md) for the
support matrix and keyword guide for other clients.

## Certificates and pins

Android pins the SHA-256 of the TLS leaf certificate. The GUI setup QR carries
that value as `fp`; without a scanned `fp`, first use records the certificate
(TOFU). The Android client requires an explicit trust-on-first-use confirmation
checkbox before it will make that first HTTPS connection. The signed server
hello binds the certificate fingerprint to the Syna server key, and reconnects
also reject a changed server ID or identity fingerprint.

- Back up the SQLite database and `cert.pem`/`key.pem` together.
- Replacing the certificate invalidates every client pin; there is no in-app pin
  rotation in v1. Re-onboarding wipes the local identity.
- A certificate/key stolen later cannot silently impersonate the server to an
  already-paired client because the server ID/identity fingerprint is pinned,
  but a stolen TLS key is still a serious compromise.
- Ordinary ACME renewal changes the leaf and breaks pins unless the same key and
  certificate management are used and the client is re-onboarded.

See [transport.md](transport.md) and [server.md](server.md) for the trust model.
