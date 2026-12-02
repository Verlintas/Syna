# Licensing

Status: **direction chosen** — server AGPL-3.0-only; protocol/test vectors
Apache-2.0; docs CC BY 4.0; Android client/FFI/Server GUI source-available
proprietary EULA; Rust core dual-licensed AGPL-3.0-only or that EULA. License
texts are checked in at
[`LICENSE.md`](../LICENSE.md),
[`licenses/Syna-Source-Available-1.0.md`](../licenses/Syna-Source-Available-1.0.md),
[`server/LICENSE`](../server/LICENSE),
[`licenses/Apache-2.0.txt`](../licenses/Apache-2.0.txt), and
[`licenses/CC-BY-4.0.txt`](../licenses/CC-BY-4.0.txt). This is not legal advice;
counsel should review the EULA, contributor terms, trademark policy, and any
consumer/export-control language before a public release. The chosen fields are
PRC law, exclusive jurisdiction in Beijing, China, and
`licensing@syna.software` for commercial requests.

## Goals

- Publish the source on GitHub as a **semi-open / source-available** project.
- Keep the Android client and Rust core source-available while protecting their
  UI/business differentiation and preventing rebranded closed forks.
- Let self-hosters and security researchers inspect the server and client source.
- Make the protocol and test vectors public enough for review, interoperability, and
  external audits.
- Avoid GPL/AGPL contamination of the source-available client.
- Distribute official builds through **GitHub Releases**, not the Play Store or
  Apple App Store.
- Keep a path open for commercial hosting, support, and enterprise licensing without
  changing the architecture.

## Chosen split

| Component | License | Notes |
| --- | --- | --- |
| Android client | Source-available proprietary EULA | Source is published on GitHub; self-building for personal/self-hosted use is allowed; redistribution of modified builds is restricted. No GPL/AGPL dependencies. |
| Rust core | Dual: AGPL-3.0-only for AGPL server distribution, or source-available EULA for the client/OEM path | Source is published on GitHub. The AGPL option keeps the AGPL server's combined distribution compliant; the EULA option covers the Android client. The security-critical core may move to Apache-2.0 if trust requires it; contributors grant both options. |
| Protocol specification | Apache-2.0 | Public, versioned, with a patent grant; legal review required. |
| Test vectors | Apache-2.0 | Public, usable by independent implementations. |
| Server (community) | AGPL-3.0-only + commercial license | Self-hostable and auditable; commercial license for proprietary/OEM use. |
| Documentation | CC-BY-4.0 | Public, attribution required. |
| Reference server deployment | Operator terms / acceptable use | The deployment is a service, not a software license. |
| Distribution | GitHub Releases | Source tree on GitHub; signed APK and unsigned desktop packages attached to releases with checksums/signatures. No store review. |

The client/FFI/Server GUI license is a **source-available proprietary EULA**,
not an OSI open-source license. It permits personal/non-commercial self-hosting,
building, modification, and security review, while restricting commercial use,
binary redistribution, and competing hosted services. The Rust core is
dual-licensed (AGPL-3.0-only for the server distribution, EULA for the client)
so the AGPL server and source-available client can both be distributed without
a license conflict. Contributions remain subject to the final contributor terms.

## Why AGPL for the server

- The server is the main trust surface for self-hosters. Open source lets them verify
  that it does not store plaintext or upload contact data.
- AGPL prevents a competitor from taking the server, modifying it, and offering a
  closed hosted service without contributing changes.
- A commercial dual license gives companies a clean path to embed or modify the server
  without AGPL obligations.
- The source-available client talks to the server over a wire protocol; this is not
  linking, so the client does not become AGPL.

## Alternatives considered

1. **AGPL-3.0-only + commercial license (recommended).** Best trust signal for
   self-hosters; standard dual-licensing model.
2. **Business Source License 1.1 (BSL).** Protects against competing hosted services
   for a limited period, then converts to an open license. Less trust from some
   self-hosters because it is not OSI-approved.
3. **Apache-2.0 server + paid enterprise features.** Maximum adoption and trust, but
   competitors can host a closed fork. Enterprise features would carry the business.
4. **Fully proprietary server.** Simplest commercial control, weakest trust story for a
   self-hosted security product.

## Dependency policy

Allowed in the source-available client (subject to review):

- Apache-2.0
- MIT
- BSD-2-Clause / BSD-3-Clause
- ISC
- Zlib
- MPL-2.0 as an unmodified dependency (file-level copyleft; modifications need review)

Avoid in the source-available client:

- GPL, AGPL, LGPL (especially static linking on mobile)
- SSPL, Commons Clause, or licenses with field-of-use restrictions
- Unknown or custom licenses without legal review
- `libsignal` (AGPL-3.0) and other AGPL messaging libraries

For the server, AGPL-compatible dependencies are acceptable; permissive dependencies
are preferred for dual licensing.

## Relationship to Syna-NUSV

The earlier `NUSV/Syna-NUSV` repository is a separate GPL-3.0 project. This tree
is a clean-room rewrite: it does not copy that repository's source, wire format,
or tests. The two projects should not be treated as the same codebase or
trademark. If any historical file is ever reused, its GPL-3.0 obligations and
copyright provenance must be reviewed first.

## AGPL server boundary

The Android client and the AGPL server communicate over a documented network
protocol rather than by linking into one program. The Rust core is dual-licensed
so the server can be distributed under AGPL-3.0-only and the client under the
source-available EULA. This is an engineering/licensing boundary, not a legal
opinion: if the server is modified and offered as a network service, review AGPL
§13 source-offer obligations; if client/server code is ever combined into one
distributed work, obtain legal review before release.

This is a legal-position statement, not a technical one. If the old repository is ever
reused, the copyright ownership of every contribution (including AI-generated code)
must be reviewed first.

## AI-generated code

AI-assisted code is allowed, but:

- Critical cryptography and protocol code requires human review, test vectors,
  fuzzing, and external audit.
- Generated code must be checked for copied license headers and incompatible
  dependencies.
- The project should keep a provenance note for security-critical modules.
- No warranty or security claim should rely on "the model wrote it."

## Trademark and branding

"Syna" and the Syna logo should be checked for trademark conflicts before public
release. The code license does not automatically grant trademark rights; a separate
trademark policy may be needed.

## Open questions

- AGPL-3.0-only vs. BSL 1.1 for the server.
- Whether to open the Rust core under Apache-2.0 from day one.
- Final source-available EULA wording for the Android client and Rust core.
- Final EULA, privacy policy, acceptable-use policy, and export-control language.
- Contributor license agreement (CLA) vs. developer certificate of origin (DCO).
- Trademark registration and logo ownership.
