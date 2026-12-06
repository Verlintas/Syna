# Third-party notices

Syna is built from third-party Rust crates, Android/JVM libraries, desktop
runtime components, and a bundled SQLite engine. Those components remain under
their own licenses and copyright notices.

> **This is a summary, not an exhaustive legal bill of materials.** It is not
> legal advice, it is not a generated license report, and it does not replace the
> license files shipped by each dependency. Dependency sets and versions change;
> verify the exact lockfiles and build inputs for the release you distribute.
> Final review by the project owner and counsel is required before any public
> release or commercial distribution.

Component licensing for Syna itself is in [LICENSE.md](LICENSE.md),
[docs/licensing.md](docs/licensing.md), and
[`server/LICENSE`](server/LICENSE). In summary: the Android client, FFI bridge,
and Server GUI are source-available under the
[Syna Source-Available License 1.0](licenses/Syna-Source-Available-1.0.md);
the Rust core is dual-licensed AGPL-3.0-only or that EULA; the relay server is
AGPL-3.0-only; the protocol is Apache-2.0; documentation is CC BY 4.0; branding
is not licensed.

## Major dependency families

The licenses below are the ones declared by the locked packages or commonly
published for these projects. A package may offer a choice of licenses; the
permissive option is normally selected, but that choice must be confirmed for
each distributed build.

### Rust workspace (`Cargo.lock`)

| Family / examples | Likely license | Notes |
| --- | --- | --- |
| RustCrypto: `aes-gcm`, `hkdf`, `hmac`, `sha2`, `zeroize`, `argon2` | Apache-2.0 OR MIT | Permissive choice available. |
| Dalek cryptography: `curve25519-dalek`, `ed25519-dalek`, `x25519-dalek` | BSD-3-Clause | Preserve copyright and license text. |
| OpenMLS: `openmls`, `openmls_traits`, `openmls_rust_crypto`, `openmls_basic_credential` | MIT | Group messaging / MLS implementation. |
| `hpke-rs`, `hpke-rs-crypto`, `hpke-rs-libcrux`, `hpke-rs-rust-crypto` | MPL-2.0 | File-level copyleft; unmodified dependency use is expected. |
| `uniffi` and related `uniffi_*` crates | MPL-2.0 | FFI bindings generator/runtime; file-level copyleft. |
| `ciborium` | Apache-2.0 | CBOR encoding/decoding. |
| Server stack: `axum`, `axum-server`, `tokio`, `tokio-util`, `tower`, `tracing`, `tracing-subscriber` | MIT | Permissive. |
| `serde`, `serde_json`, `reqwest`, `url`, `rcgen`, `thiserror`, `base64` | MIT OR Apache-2.0 | Permissive choice available. |
| TLS: `rustls`, `rustls-pemfile`, `rustls-webpki` | Apache-2.0 OR ISC OR MIT; ISC for `rustls-webpki` | `ring` is Apache-2.0 AND ISC; `aws-lc-rs` is ISC AND (Apache-2.0 OR ISC). |
| `rusqlite` | MIT | The `bundled` feature compiles SQLite, which is public domain. |
| `webpki-roots` | CDLA-Permissive-2.0 | Certificate root data. |
| Unicode/ICU data via URL handling: `icu_*`, `litemap`, `tinystr`, `writeable`, `yoke`, `zerovec`, and related crates | Unicode-3.0 | Permissive; retain notices. |
| Test-only: `hex`, `tempfile`, `http-body-util`, `tower` test utilities | MIT OR Apache-2.0 / MIT | Not part of the shipped app in the normal case. |

`cargo metadata` currently also reports a few crates with multi-license
expressions that include an LGPL option (for example `r-efi`) or a
BSD-1-Clause option (for example `fiat-crypto`). Those expressions also offer
MIT/Apache-2.0 choices; do not select an LGPL option for the source-available
client without review.

### Android client

| Family / examples | Likely license | Notes |
| --- | --- | --- |
| AndroidX: `core-ktx`, `activity-compose`, `lifecycle-*`, Compose BOM/UI/foundation/material3 | Apache-2.0 | Google AndroidX/Compose libraries. |
| Kotlin and `kotlinx-coroutines`, `kotlinx-serialization-json` | Apache-2.0 | JetBrains/Kotlin ecosystem. |
| OkHttp | Apache-2.0 | Square HTTP client. |
| ZXing core and `zxing-android-embedded` | Apache-2.0 | QR/barcode support. |
| UnifiedPush Android connector | Apache-2.0 | Wake-delivery integration; confirm the connector artifact's notice. |
| JNA | Apache-2.0 OR LGPL-2.1-or-later | This project uses the Apache-2.0 option; do not switch to LGPL for the client without review. |
| Backdrop (`io.github.kyant0:backdrop:2.0.2`, with `io.github.kyant0:shapes`) | Apache-2.0 | Compose Multiplatform optical backdrop / Liquid Glass effects, used only by the debug preview. |
| JUnit 4 | EPL-1.0 | Test-only; not shipped in the APK. |
| AndroidX Test: `runner`, `ext:junit`, `core` | Apache-2.0 | Instrumentation tests only. |

### Server GUI and packaged runtime

| Family / examples | Likely license | Notes |
| --- | --- | --- |
| JetBrains Compose Multiplatform / Compose Desktop | Apache-2.0 | Desktop UI and packaging. |
| Skiko / Skia | Apache-2.0 / BSD-3-Clause | Skiko is the Kotlin binding; Skia carries its own BSD-style notice. |
| Kotlin, `kotlinx-coroutines-core`, `kotlinx-serialization-json` | Apache-2.0 | Desktop runtime libraries. |
| ZXing core | Apache-2.0 | Shared with the Android client. |
| Bundled Java runtime (jpackage) | GPL-2.0 WITH Classpath Exception | The installers bundle a runtime image built from the JDK. Retain the JDK notices and satisfy the applicable source/notice obligations for the runtime you distribute. |
| Bundled `syna-server` relay | AGPL-3.0-only (Syna component) | The desktop installer launches/bundles the relay. AGPL obligations apply to distribution of that binary; provide the corresponding source and license. |

### Website assets

| Family / examples | Likely license | Notes |
| --- | --- | --- |
| Space Grotesk, Instrument Sans (Android TTF instances), Instrument Serif (site webfont) | SIL OFL 1.1 | Space Grotesk and Instrument Sans are bundled under `android/app/src/main/res/font/`; Instrument Serif remains a website font under `site/assets/fonts/`. Keep `android/app/src/main/assets/fonts/OFL.txt` and `site/assets/fonts/OFL.txt` with the font files. |
| Syna logo/mark (`site/assets/syna-logo.png`, `site/assets/syna-mark.png`) | Project branding | Not licensed for reuse as a mark; see [docs/licensing.md](docs/licensing.md). |

## Licensing cautions

- **Source-available client vs. copyleft.** The client/FFI/Server GUI license is
  a proprietary source-available EULA, not an OSI open-source license. GPL,
  AGPL, and LGPL dependencies — especially statically linked mobile libraries —
  may be incompatible with that distribution model. The Rust core is
  dual-licensed so the AGPL server can use it; do not assume the EULA option
  applies to an AGPL server distribution. Avoid adding them without legal
  review; this includes AGPL messaging libraries such as `libsignal`.
- **AGPL server.** `server/` is AGPL-3.0-only. Redistributing the relay, including
  bundling it in a desktop installer, requires compliance with the AGPL
  (corresponding source, license text, notices, and no extra restrictions on the
  AGPL-covered work). The boundary between the source-available GUI and the
  AGPL relay should be reviewed before distribution.
- **MPL-2.0 dependencies.** UniFFI and `hpke-rs` are MPL-2.0. Keep their source
  and notices available, and do not modify MPL-covered files without satisfying
  the MPL's source-disclosure terms.
- **Dual-license choices.** Where a dependency offers "A OR B", this project
  generally relies on the permissive option. Record which option applies to the
  distributed build rather than assuming compatibility.
- **Test-only components.** JUnit and AndroidX Test are not part of the release
  APK, but their notices still belong in a complete source distribution.
- **Branding.** The Syna name and logo are not covered by the code licenses; see
  [docs/licensing.md](docs/licensing.md).

## Regenerating dependency evidence

No automated license report or SBOM is committed to this repository, and the
Gradle build does not configure a license-report plugin (`:app:license...` is not
available in the current tree). Generate evidence from the locked inputs when
preparing a release or audit:

```sh
# Rust workspace (Cargo.lock is authoritative)
mkdir -p build
cargo metadata --locked --format-version 1 > build/syna-cargo-metadata.json
cargo tree --workspace --locked > build/syna-cargo-tree.txt

# Android release runtime graph
(cd android && ./gradlew :app:dependencies --configuration releaseRuntimeClasspath) \
  > build/syna-android-dependencies.txt

# Server GUI runtime graph
(cd server-gui && ./gradlew dependencies --configuration runtimeClasspath) \
  > build/syna-server-gui-dependencies.txt
```

For a machine-readable inventory, use an already-installed CycloneDX/SPDX
generator (for example `cargo cyclonedx` with flags confirmed by `--help`);
do not add a build dependency solely to produce a one-off report. Review the
output against the exact tag and lockfiles used to build the artifacts.

See the [audit packet §12](docs/audit-packet.md#12-dependency-sbom-and-supply-chain-evidence)
and [docs/release.md](docs/release.md) for the release evidence checklist. This
summary must be revisited before publishing a release or changing the dependency
set.
