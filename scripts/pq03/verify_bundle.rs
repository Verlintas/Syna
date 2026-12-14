//! PQ-03 restore check: fetch a restored relay's v2 bundle and verify it.
//!
//! Usage: pq03_verify <base-url> <owner-syna-id> <owner-token>
//! Prints `PQ03_BUNDLE_OK version=2 pqspk=...` on success.

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use serde_json::Value;
use syna_core::prekey::{PREKEY_BUNDLE_VERSION_V2, PreKeyBundle};

#[tokio::main]
async fn main() {
    let mut args = std::env::args().skip(1);
    let base = args.next().expect("base url");
    let owner = args.next().expect("owner syna id");
    let token = args.next().expect("owner token");
    let client = reqwest::Client::new();
    let response = client
        .get(format!("{}/v1/keys/{owner}", base.trim_end_matches('/')))
        .header(
            "X-Syna-Capabilities",
            "pqxdh,pq-signatures,header-confidentiality",
        )
        .bearer_auth(token)
        .send()
        .await
        .expect("GET bundle");
    assert!(response.status().is_success(), "bundle status {}", response.status());
    let body: Value = response.json().await.expect("bundle json");
    let bytes = URL_SAFE_NO_PAD
        .decode(body["bundle"].as_str().expect("bundle field"))
        .expect("bundle base64");
    let bundle = PreKeyBundle::from_bytes(&bytes).expect("v2 bundle");
    assert_eq!(bundle.version, PREKEY_BUNDLE_VERSION_V2, "not a v2 bundle");
    let pqspk = bundle
        .pq_signed_prekey
        .as_ref()
        .expect("restored bundle lost its PQSPK");
    println!(
        "PQ03_BUNDLE_OK version={} pqspk_bytes={} syna_id={}",
        bundle.version,
        pqspk.public.len(),
        bundle.syna_id.to_hex()
    );
}
