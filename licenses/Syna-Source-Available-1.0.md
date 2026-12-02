# Syna Source-Available License 1.0

**Status:** current project license text, effective for versions distributed with
this notice. It is not legal advice; commercial users should obtain counsel for
their own circumstances. The governing law, exclusive courts, and commercial
contact are set below.

Copyright © 2026 Syna project contributors. All rights reserved.

## 1. Definitions

- **Software** means the Syna Android client, Rust core, UniFFI bridge, Server
  GUI, and associated source code, excluding third-party components and
  excluding the `server/` directory, which is licensed separately under
  AGPL-3.0-only. The Rust core is dual-licensed; see [LICENSE](../LICENSE.md).
- **Licensor** means the copyright holder(s) of the Software.
- **You** means the individual or entity exercising rights under this license.
- **Modified Version** means any source or binary that changes, adds to, or
  derives from the Software.
- **Personal Non-Commercial Use** means only the following, in each case without
  payment for access to the Software and without a commercial purpose:
  1. an individual using the Software for their own, household, or family
     communications;
  2. a private, invitation-only circle of friends or family self-hosting the
     Software for their own communications, with no fee, subscription, or
     business entity involved;
  3. a registered non-profit or charity using the Software for its own internal
     communications, provided it does not sell access, host it as a service for
     others, or use it as part of a commercial offering;
  4. evaluation, testing, interoperability work, security research, and
     contributing to the project; or
  5. an unmonetized personal blog post, video, or write-up that does not promote
     a paid product or service.
- **Commercial Use** means any use by or for a for-profit entity, any internal
  business communication, any paid or fee-based service, any hosted or managed
  offering, any consulting or integration engagement, any bundling with a paid
  product, and any monetized content (for example ads, sponsorship, paid
  membership, affiliate revenue, or lead generation for a paid product) in which
  the Software is used or promoted. Internal business communication is
  Commercial Use even if no money changes hands for the Software itself.
- **Hobby project** means a personal project with no revenue, no company or
  for-profit use, and no paid service. If a hobby project later becomes
  commercial or is used by a company, it becomes Commercial Use and must stop or
  obtain a commercial license.

### 1.1 Non-commercial examples

| Use | Treatment |
| --- | --- |
| A person runs a relay for their family and a few friends, free of charge | Personal Non-Commercial Use |
| A company runs a relay for employee chat | Commercial Use — not permitted without a commercial license |
| A personal blog or video about self-hosting Syna, with no ads/sponsorship/paid product | Personal Non-Commercial Use |
| A monetized video, sponsored post, paid course, or consulting offer that uses or promotes Syna | Commercial Use — not permitted without a commercial license |
| A registered charity uses a relay for its own staff, with no paid service to others | Personal Non-Commercial Use under Section 1(3) |
| A paid hosting provider operates Syna for customers | Commercial Use — not permitted without a commercial license |
| A security researcher shares a patch privately with the maintainers | Permitted under Section 3 |
| A hobby project later accepts ads or becomes a company tool | Becomes Commercial Use; stop or obtain a commercial license |

## 2. Grant

Subject to this license, the Licensor grants You a limited, non-exclusive,
non-transferable, non-sublicensable, royalty-free license to:

1. view, copy, and study the Software;
2. build and run the Software for Personal Non-Commercial Use;
3. modify the Software for your own Personal Non-Commercial Use;
4. fork the repository on any code-hosting platform and submit contributions or
   conduct security review, provided the fork retains this license and is not
   presented as an official Syna build;
5. share source code or a Modified Version privately with up to five named
   individuals for security research or contribution collaboration;
6. redistribute unmodified official release binaries verbatim, free of charge,
   with this license and all notices, provided You do not bundle them with a paid
   product or service or present them as Your own;
7. share a self-built binary privately with up to five named individuals for
   their Personal Non-Commercial Use, with this license and all notices; and
8. make a reasonable number of backup copies.

For the version of the Software You received under this license, the grant is
**perpetual and irrevocable**, except for termination for breach under Section 6.
The Licensor may change the license for future versions; a change does not revoke
rights already granted for a version You received under this license.

No other rights are granted. All rights not expressly granted are reserved.

## 3. Conditions and restrictions

You must:

- retain all copyright, license, and attribution notices;
- comply with all third-party licenses that apply to dependencies; and
- stop using the Software if this license terminates.

You must not, without prior written permission from the Licensor:

- use the Software for Commercial Use;
- publicly distribute, publish, sublicense, sell, rent, lease, or otherwise make
  available the Software or a Modified Version, except for the source fork and
  private sharing permitted in Section 2;
- publicly distribute any compiled binary of the Software or a Modified Version,
  except verbatim official release binaries under Section 2(6);
- operate a hosted or managed service using the Software;
- remove or obscure proprietary notices, trademarks, or attribution;
- use the Syna name or logo to endorse or promote a Modified Version; or
- claim that a Modified Version is official, audited, or supported by the
  Licensor.

For clarity, the following are **not** public distribution under this section:
a private fork on a code-hosting platform used only for contributions or security
review, private source sharing with up to five named individuals, and private
sharing of a self-built binary with up to five named individuals for Personal
Non-Commercial Use. A public security advisory or proof-of-concept patch may
include the minimum excerpts of the Software necessary to describe the issue,
provided it is non-commercial, attributes the project, retains this license, and
is not presented as an official or supported build.

## 4. Contributions

By submitting a contribution, You certify the Developer Certificate of Origin
1.1 (see [DCO](../DCO)) and grant the Licensor a perpetual, irrevocable,
worldwide, royalty-free, non-exclusive license to use, reproduce, modify,
distribute, and sublicense the contribution as part of the Software. For the Rust
core, this includes the right to distribute the contribution under both this
license and AGPL-3.0-only. You represent that You have the right to grant that
license. Do not submit third-party code unless its license is compatible and
identified.

## 5. Third-party components

Third-party libraries, the `server/` directory, protocol specifications, test
vectors, and documentation are governed by their own licenses as described in
the repository's [LICENSE](../LICENSE.md) and
[THIRD_PARTY_NOTICES](../THIRD_PARTY_NOTICES.md). This license does not grant
rights to third-party components.

## 6. Termination

If You materially breach this license, the Licensor may terminate it by written
notice. The termination becomes effective 30 days after notice unless You cure
the breach within that period. The Licensor may terminate immediately for
unauthorized Commercial Use or public distribution of a Modified Version or a
self-built binary after a prior written warning.

On termination You must stop using the Software and delete copies and Modified
Versions in Your possession or control, except that You may retain one archival
copy for legal compliance and copies required by law. Sections 4, 6, 7, 8, 9,
and 11 survive termination. The Licensor may reinstate the license in writing.

## 7. No warranty

THE SOFTWARE IS PROVIDED “AS IS”, WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR
PURPOSE, TITLE, AND NON-INFRINGEMENT. THE LICENSOR DOES NOT WARRANT THAT THE
SOFTWARE IS SECURE, ERROR-FREE, OR SUITABLE FOR ANY PARTICULAR USE.

## 8. Limitation of liability

TO THE MAXIMUM EXTENT PERMITTED BY LAW, THE LICENSOR IS NOT LIABLE FOR ANY
INDIRECT, INCIDENTAL, SPECIAL, CONSEQUENTIAL, OR PUNITIVE DAMAGES, OR FOR LOSS
OF DATA, PROFITS, OR BUSINESS, ARISING FROM THE SOFTWARE OR THIS LICENSE, EVEN
IF ADVISED OF THE POSSIBILITY. THE LICENSOR'S TOTAL LIABILITY WILL NOT EXCEED
THE AMOUNT YOU PAID FOR THE SOFTWARE, WHICH IS ZERO FOR THE COMMUNITY LICENSE.

## 9. Trademarks

“Syna”, the Syna logo, and related marks are trademarks of the Licensor. This
license does not grant trademark rights. Descriptive references to an unmodified
Syna release are allowed.

## 10. Commercial licensing

Commercial Use requires a separate written license. To request one, see the
repository's [commercial licensing page](../COMMERCIAL_LICENSE.md) or email
**licensing@syna.software**. Do not begin Commercial Use until a signed
commercial license is in place. Do not begin Commercial Use until
a signed commercial license is in place.

## 11. Governing law and jurisdiction

This license is governed by the laws of the **People's Republic of China**,
excluding its conflict-of-laws rules. The parties submit to the exclusive
jurisdiction of the people's court with jurisdiction over the Licensor's
domicile in **Beijing, China**.

## 12. Acceptance and entire agreement

By cloning, building, installing, or using the Software, You accept this license.
If You do not accept it, do not use the Software. This license is the entire
agreement between You and the Licensor regarding the Software. If a provision is
unenforceable, the remaining provisions remain in effect. A waiver is not
effective unless in writing.
