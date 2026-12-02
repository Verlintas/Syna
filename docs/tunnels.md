# Tunnel and NAT traversal guide

Syna's client pins the **TLS certificate of the Syna server** and authenticates
against that certificate fingerprint. A tunnel is compatible only when it keeps
the TLS session end-to-end. The practical rule is:

> **Use a TCP/raw tunnel, a VPN overlay, or port forwarding. Do not use an
> HTTP/HTTPS reverse proxy that terminates TLS at the edge.**

The tunnel must forward TCP and allow long-lived connections, including the
WebSocket event channel `/v1/events`.

## Support matrix

| Option | Status | Keyword / configuration |
| --- | --- | --- |
| ChmlFrp **TCP** mode | Supported | `TCP`, `local_ip`, `local_port`, `remote_port` |
| frp / frps `type = tcp` | Supported | `type = tcp`, `local_port`, `remote_port` |
| nps TCP tunnel | Supported | `mode = tcp`, `target`, `server_port` |
| rathole / other raw TCP tunnel | Supported | `tcp`, local target, remote port |
| ngrok `ngrok tcp` | Supported when the plan allows it | `tcp`, local port |
| Tailscale / WireGuard / ZeroTier direct | Supported | use the overlay IP; TLS stays at Syna |
| SSH `-R` to a VPS | Supported with TCP forwarding | `-R`, `GatewayPorts` |
| Public IPv4 + port forward + DDNS | Supported | TCP 8443; no built-in UPnP |
| Public IPv6 + DDNS | Supported if the phone has IPv6 | `AAAA`, TCP 8443 |
| nginx / HAProxy `stream` (L4) | Supported | raw TCP, no TLS termination |
| ChmlFrp **HTTP/HTTPS** mode | Not supported | edge terminates TLS |
| frp `type = http` / `type = https` | Not supported | edge terminates TLS |
| nps web proxy mode | Not supported | edge terminates TLS |
| ngrok `ngrok http` | Not supported | edge terminates TLS |
| Cloudflare Tunnel (ordinary hostname tunnel) | Not supported | Cloudflare terminates TLS |
| Tailscale Serve / Funnel | Not supported | tailnet edge terminates TLS |
| Caddy / nginx HTTPS reverse proxy | Not supported | proxy certificate differs from Syna pin |
| UPnP / NAT-PMP / PCP / STUN / TURN / hole punching | Not implemented | use an operator-controlled path |
| Built-in Syna relay or tunnel | Not implemented | Syna's relay only stores messages |

“Not supported” here means the current M1 Android pinning and auth binding
reject the connection; it is not a claim that the tool is generally insecure.

## What to configure on the Syna side

For a tunnel that runs on the same machine as Syna, the simplest configuration
is to keep Syna on loopback and let the tunnel forward to it:

```sh
SYNA_DB=./syna.db \
SYNA_TLS=1 \
SYNA_BIND=127.0.0.1:8443 \
SYNA_BLOBS=./blobs \
SYNA_AVATARS=./avatars \
cargo run -p syna-server
```

Then:

1. Create a **TCP** tunnel targeting `127.0.0.1:8443`.
2. Set the GUI **Advertised URL** to the public endpoint, for example
   `https://public-node.example:12345`. The scheme is `https` because Syna is
   serving TLS; the tunnel itself is raw TCP.
3. Claim the server before exposing it.
4. Scan the setup QR. The QR carries the public URL and Syna's TLS certificate
   fingerprint.
5. For headless servers, set `SYNA_ADVERTISE_URL` to the same public origin and
   use the printed `syna://setup` link/code.

If the tunnel runs on a VPS and forwards to a home machine, the advertised URL is
the VPS public hostname/port, not the home LAN address. A VPN overlay is the same
idea: advertise the overlay address and bind Syna to the overlay interface or
`0.0.0.0`.

## GUI clients: find these words

Third-party tunnel GUIs differ, so look for these concepts rather than a fixed
screen layout:

- **Protocol / 协议 / Type / 隧道类型:** choose `TCP`, `Raw`, `Port`, or
  `端口映射`.
- **Local IP / 本地地址 / 内网地址:** `127.0.0.1` if the tunnel client runs on
  the same machine as Syna.
- **Local port / 内网端口 / 目标端口:** `8443` (or the port Syna actually binds).
- **Remote port / 外网端口 / 公网端口:** the port assigned by the tunnel node.
- **Node / 节点 / Server:** choose an online node.
- **Public address / 外网地址 / 连接地址:** copy the exact host and port into
  Syna's Advertised URL, with `https://` and no path.

Avoid or leave unused:

- `HTTP`, `HTTPS`, `Web`, `Website`, `Host`, `Domain`, `Path`, `Subdomain`
- `自动 HTTPS`, `TLS 证书`, `证书托管`
- Any option that says the provider gives you a certificate or “free HTTPS
  domain”; that means TLS termination at the edge.

## CLI clients: look for these keywords

### frp / frpc

```ini
[test]
type = tcp
local_ip = 127.0.0.1
local_port = 8443
remote_port = 12345
```

Do not add `custom_domains` or `subdomain`; those select HTTP/HTTPS proxy mode.
Keep TLS enabled in Syna.

### nps

Look for a TCP tunnel with a target such as `127.0.0.1:8443` and a public
`server_port` or remote port. Do not use the web proxy mode.

### ngrok

```sh
ngrok tcp 8443
```

Use the `tcp://...` endpoint reported by ngrok, but convert it to an `https://`
URL for Syna's advertised URL because the TLS session is still Syna's. Do not
use `ngrok http`.

### SSH reverse tunnel

On the server/VPS, allow TCP forwarding (`GatewayPorts clientspecified` if the
remote port must be public), then:

```sh
ssh -N -R 0.0.0.0:12345:127.0.0.1:8443 user@public-vps
```

Advertise `https://public-vps:12345`. This is a raw TCP path.

### ChmlFrp

Create a TCP tunnel (not HTTP/HTTPS) targeting the Syna local port. See the
[ChmlFrp mapping documentation](https://docs.chmlfrp.net/docs/use/mapping.html)
and the official
[client download page](https://panel.chmlfrp.net/tunnel/download). ChmlFrp is a
third-party service; its client is not bundled with Syna.

## Verify before onboarding

From a network outside the tunnel:

```sh
openssl s_client -connect public-host:12345 -servername public-host
```

The certificate should be Syna's certificate, and its SHA-256 must match the
fingerprint printed by the server or shown in the GUI. Also check:

- `GET /v1/server` returns the Syna JSON, not a tunnel/provider page.
- `/v1/events` WebSocket upgrades succeed.
- The phone can refresh prekeys and send a 1:1 message both ways.

If the server is still unclaimed, claim it from the phone before exposing it.
The setup code is single-use and should not be left on a public endpoint.

The Server GUI's **Overview → Public reachability → Test URL** button performs
the same check from the GUI host: it fetches `/v1/server` through the advertised
URL, compares the TLS certificate with the signed fingerprint, and compares the
server ID with the running process. It never sends a token, setup code, or
message. It is a diagnostic, not a substitute for the phone's pinned handshake.

## Security and operations

- A tunnel provider sees connection metadata, IPs, timing, sizes, and can block
  or disrupt traffic. TLS 1.3 and E2EE protect message content, not metadata.
- A provider that terminates TLS can present a different certificate; Syna's pin
  rejects it, which is why HTTP/HTTPS proxy modes fail closed.
- Free tunnel nodes may have bandwidth, idle-timeout, or connection limits.
  Large attachments and voice messages will be slower.
- Use the official client download and verify checksums when published. Syna does
  not bundle third-party tunnel binaries because of updates, platform variants,
  licensing, and supply-chain risk.
- There is no built-in NAT traversal, UPnP, STUN/TURN, hole punching, or relay.
  This is a deliberate v1 limit; use an operator-controlled TCP/VPN path.
