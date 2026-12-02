# Syna licensing

Syna is a **semi-open / source-available** project. Source is published on
GitHub and official builds are distributed through GitHub Releases. Different
components use different licenses; the table below is the authoritative map.

| Path / component | License | Notes |
| --- | --- | --- |
| `android/`, `ffi/`, `server-gui/` | [Syna Source-Available License 1.0](licenses/Syna-Source-Available-1.0.md) | Source-available proprietary EULA. Personal/non-commercial self-hosting, building, modification, and security review are allowed; commercial use, binary redistribution, and competing hosted services require a separate license. This is not an OSI open-source license. |
| `core/` | **Dual:** [AGPL-3.0-only](server/LICENSE) for AGPL server distribution, **or** [Syna Source-Available License 1.0](licenses/Syna-Source-Available-1.0.md) for the client/OEM path | The AGPL option keeps the AGPL server's combined distribution compliant; the source-available option covers the Android client. Contributors grant both options. |
| `server/` | [AGPL-3.0-only](server/LICENSE) | Self-hostable and auditable. A separate commercial license can be negotiated for proprietary/OEM use. |
| Protocol specification and test vectors | [Apache-2.0](licenses/Apache-2.0.txt) | Public, versioned, with a patent grant. |
| `docs/` (prose) | [CC BY 4.0](licenses/CC-BY-4.0.txt) | Attribution required. Code samples remain under the license of their component. |
| `icons/`, `Lucency-Melting*.png`, Syna name/logo | All rights reserved; no trademark or artwork license | Do not reuse the branding for a fork or derivative product. |
| Third-party dependencies | Their respective licenses | See `THIRD_PARTY_NOTICES.md`; do not assume a dependency's license is compatible with a commercial or closed distribution. |

## What “semi-open” means here

- The source is public on GitHub for transparency, self-building, security
  review, and contributions.
- The server is AGPL-3.0-only; protocol/docs/test vectors are open.
- The Android client, FFI bridge, and Server GUI are **source-available**, not
  OSI open source: they may be used and modified for non-commercial self-hosted
  use, but not rebranded, redistributed as binaries, or offered as a competing
  hosted service without permission.
- The Rust core is **dual-licensed**: AGPL-3.0-only when distributed as part of
  the AGPL server, or the source-available EULA for the client/OEM path. This
  avoids a proprietary-core/AGPL-server licensing conflict.
- Official Android APKs are self-signed; macOS packages are unsigned. There is
  no Play Store, App Store, or notarization requirement for v1 Community.

## Important status

Commercial licensing is handled separately: see
[COMMERCIAL_LICENSE.md](COMMERCIAL_LICENSE.md). The client/core license is the
current project license text, but it is **not legal advice**. It is governed by
the laws of the People's Republic of China, with exclusive jurisdiction in
Beijing, China; commercial licensing is handled at
[licensing@syna.software](mailto:licensing@syna.software). Commercial users
should obtain counsel for their own circumstances. If the license changes,
update this file, the component notices, README, and release metadata together.

Third-party components remain under their own licenses. The server's AGPL text
is included verbatim in `server/LICENSE`; Apache-2.0 and CC BY 4.0 texts are in
`licenses/`. This repository does not provide legal advice.
