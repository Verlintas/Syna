//! Fixed known-answer vectors for Syna's encrypted wire formats.
//!
//! Inputs are fixed identities, keys, nonces, IDs, and timestamps. The expected
//! hex and signature constants below were generated once from this
//! implementation from those fixed inputs and checked in as regression vectors;
//! they still need independent review before the protocol freezes. The tests
//! never derive expected values at run time. Recomputing a constant only
//! requires the same fixed inputs and public API calls shown in each test.
//!
//! These vectors intentionally cover the formats that previously had only
//! round-trip tests: canonical `MessageBody`, `Header`/`Envelope` bytes and the
//! exact `envelope-aad` input, the shipped receipt payload, and a fixed signed
//! profile document. Ratchet/session KDF vectors remain a separate pre-v1 task.

use ciborium::value::Value;
use syna_core::cbor::{self, CborError};
use syna_core::crypto::{AeadKey, domain_separator};
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeError, EnvelopeType, Header, RatchetHeader, SUITE_CLASSIC,
    V1_DEVICE_ID,
};
use syna_core::identity::Identity;
use syna_core::message_body::{
    AttachmentDescriptor, MessageBody, MessageBodyError, MessageKind, ReplyRef,
};
use syna_core::receipt::Receipt;
use syna_core::{MessageId, SynaId};

// Canonical MessageBody maps.
const TEXT_REPLY_TTL: &str = concat!(
    "a701010200036a68656c6c6f2073796e6104f605f6061a0036ee8008",
    "a2015077777777777777777777777777777777026b71756f7465642074657874",
);
const TEXT_BURN: &str = "a60101020003676275726e206d6504f605f607197530";
const IMAGE_BODY: &str = concat!(
    "a50101020103f604a9015044444444444444444444444444444444",
    "0258205555555555555555555555555555555555555555555555555555555555555555",
    "034466666666041904d2051904e2065820",
    "7777777777777777777777777777777777777777777777777777777777777777",
    "076a696d6167652f6a706567086970686f746f2e6a706709f605f6",
);
const FILE_BODY: &str = concat!(
    "a50101020203f604a9015045454545454545454545454545454545",
    "0258205656565656565656565656565656565656565656565656565656565656565656",
    "034467676767041a00040000051a00040010065820",
    "7878787878787878787878787878787878787878787878787878787878787878",
    "076f6170706c69636174696f6e2f70646608f609f605f6",
);

// Signed profile document and its MessageBody wrapper.
const PROFILE_DOC: &str = concat!(
    "aa01010258202152f8d19b791d24453242e15f2eab6cb7cffa7b6a5ed30097960e069881db12",
    "03582004bcd2e0d00f2cce5fe8f1c6c2fbec5c07fa56e3aa5c88a5689975d88b3fce05",
    "040005634d656906f607f60803091b0000018bcfe56800",
    "0a5840a6ca47b5a1b17cd7feb9bdf61770c9bcd9359821b28f260c3409c44a4f44fbd0",
    "96873ae1c90e5711171c07662f7c93f6ad1cfab42da8e22217644a9ef75f9300",
);
const PROFILE_BODY: &str = concat!(
    "a50101020403f604f60558a3aa01010258202152f8d19b791d24453242e15f2eab6cb7cffa7b6a5ed30097960e069881db12",
    "03582004bcd2e0d00f2cce5fe8f1c6c2fbec5c07fa56e3aa5c88a5689975d88b3fce05",
    "040005634d656906f607f60803091b0000018bcfe56800",
    "0a5840a6ca47b5a1b17cd7feb9bdf61770c9bcd9359821b28f260c3409c44a4f44fbd0",
    "96873ae1c90e5711171c07662f7c93f6ad1cfab42da8e22217644a9ef75f9300",
);

// Canonical Header and Envelope bytes, plus the exact envelope AAD.
const RATCHET_HEADER: &str = concat!(
    "af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe568000af60bf60cf60d50",
    "44444444444444444444444444444444",
    "0ea3015820555555555555555555555555555555555555555555555555555555555555555502020303",
    "0ff6",
);
const RATCHET_ENVELOPE: &str = concat!(
    "a301af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe568000af60bf60cf60d50",
    "44444444444444444444444444444444",
    "0ea3015820555555555555555555555555555555555555555555555555555555555555555502020303",
    "0ff60250cccccccccccccccccccccccccccccccc03f6",
);
const RATCHET_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400",
    "af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe568000af60bf60cf60d50",
    "44444444444444444444444444444444",
    "0ea3015820555555555555555555555555555555555555555555555555555555555555555502020303",
    "0ff6",
);

const GROUP_HEADER: &str = concat!(
    "af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe56800",
    "0a50888888888888888888888888888888880b050c5820aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "0d5044444444444444444444444444444444",
    "0ea3015820565656565656565656565656565656565656565656565656565656565656565602000309",
    "0ff6",
);
const GROUP_ENVELOPE: &str = concat!(
    "a301af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe56800",
    "0a50888888888888888888888888888888880b050c5820aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "0d5044444444444444444444444444444444",
    "0ea3015820565656565656565656565656565656565656565656565656565656565656565602000309",
    "0ff60250cccccccccccccccccccccccccccccccc03f6",
);
const GROUP_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400",
    "af01010202030104503097e2dee2cb4a34b53840cdb705aed70500065099999999999999999999999999999999",
    "0700085033333333333333333333333333333333091b0000018bcfe56800",
    "0a50888888888888888888888888888888880b050c5820aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "0d5044444444444444444444444444444444",
    "0ea3015820565656565656565656565656565656565656565656565656565656565656565602000309",
    "0ff6",
);

// Shipped receipt payload: version plus sorted, deduplicated message IDs.
const RECEIPT: &str = concat!(
    "a2010102825001010101010101010101010101010101",
    "5002020202020202020202020202020202",
);

fn identity() -> Identity {
    Identity::from_secrets([0x42; 32], [0x24; 32])
}

fn image_descriptor() -> AttachmentDescriptor {
    AttachmentDescriptor {
        blob_id: [0x44; 16],
        key: [0x55; 32],
        nonce_prefix: [0x66; 4],
        plaintext_size: 1_234,
        ciphertext_size: 1_250,
        plaintext_sha256: [0x77; 32],
        mime: "image/jpeg".to_owned(),
        file_name: Some("photo.jpg".to_owned()),
        duration_ms: None,
    }
}

fn file_descriptor() -> AttachmentDescriptor {
    AttachmentDescriptor {
        blob_id: [0x45; 16],
        key: [0x56; 32],
        nonce_prefix: [0x67; 4],
        plaintext_size: 262_144,
        ciphertext_size: 262_160,
        plaintext_sha256: [0x78; 32],
        mime: "application/pdf".to_owned(),
        file_name: None,
        duration_ms: None,
    }
}

fn assert_descriptor(actual: &AttachmentDescriptor, expected: &AttachmentDescriptor) {
    assert_eq!(actual.blob_id, expected.blob_id);
    assert_eq!(actual.key, expected.key);
    assert_eq!(actual.nonce_prefix, expected.nonce_prefix);
    assert_eq!(actual.plaintext_size, expected.plaintext_size);
    assert_eq!(actual.ciphertext_size, expected.ciphertext_size);
    assert_eq!(actual.plaintext_sha256, expected.plaintext_sha256);
    assert_eq!(actual.mime, expected.mime);
    assert_eq!(actual.file_name, expected.file_name);
    assert_eq!(actual.duration_ms, expected.duration_ms);
}

fn map_keys(value: &Value) -> Vec<u64> {
    let Value::Map(entries) = value else {
        panic!("expected a CBOR map");
    };
    entries
        .iter()
        .map(|(key, _)| cbor::integer(key).expect("integer map key"))
        .collect()
}

fn map_entry_mut(value: &mut Value, key: u64) -> Option<&mut Value> {
    let Value::Map(entries) = value else {
        return None;
    };
    entries
        .iter_mut()
        .find_map(|(candidate, value)| (cbor::integer(candidate) == Some(key)).then_some(value))
}

fn base_header(kind: EnvelopeType) -> Header {
    Header {
        version: ENVELOPE_VERSION,
        kind,
        suite: SUITE_CLASSIC,
        sender: identity().syna_id(),
        sender_device: V1_DEVICE_ID,
        recipient: SynaId::from_bytes([0x99; 16]),
        recipient_device: V1_DEVICE_ID,
        message_id: MessageId::from_bytes([0x33; 16]),
        timestamp: 1_700_000_000_000,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some([0x44; 16]),
        ratchet: Some(RatchetHeader {
            dh_public: [0x55; 32],
            previous_chain_length: 2,
            message_number: 3,
        }),
        handshake: None,
    }
}

fn ratchet_envelope() -> Envelope {
    Envelope {
        header: base_header(EnvelopeType::Ratchet),
        ciphertext: vec![0xcc; 16],
        signature: None,
    }
}

fn group_envelope() -> Envelope {
    Envelope {
        header: Header {
            group_id: Some([0x88; 16]),
            group_epoch: Some(5),
            membership_hash: Some([0xaa; 32]),
            ratchet: Some(RatchetHeader {
                dh_public: [0x56; 32],
                previous_chain_length: 0,
                message_number: 9,
            }),
            ..base_header(EnvelopeType::Ratchet)
        },
        ciphertext: vec![0xcc; 16],
        signature: None,
    }
}

#[test]
fn text_body_with_reply_and_expiry_known_answer() {
    let reply = ReplyRef::new([0x77; 16], "quoted text").expect("valid reply");
    let body = MessageBody::text("hello syna")
        .expect("valid text")
        .with_reply(Some(reply.clone()))
        .expect("reply")
        .with_expiry(Some(3_600_000))
        .expect("expiry");

    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), TEXT_REPLY_TTL);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 6, 8]);
    assert!(cbor::get(&value, 7).is_none());
    assert_eq!(cbor::require_uint(&value, 6).unwrap(), 3_600_000);

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Text);
    assert_eq!(decoded.text.as_deref(), Some("hello syna"));
    assert_eq!(decoded.expires_in_ms, Some(3_600_000));
    assert_eq!(decoded.burn_after_read_ms, None);
    assert_eq!(decoded.reply.as_ref(), Some(&reply));
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn text_body_with_burn_omits_unused_optional_keys() {
    let body = MessageBody::text("burn me")
        .expect("valid text")
        .with_burn_after_read(Some(30_000))
        .expect("burn");

    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), TEXT_BURN);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 7]);
    assert!(cbor::get(&value, 6).is_none());
    assert!(cbor::get(&value, 8).is_none());

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Text);
    assert_eq!(decoded.burn_after_read_ms, Some(30_000));
    assert_eq!(decoded.expires_in_ms, None);
    assert_eq!(decoded.reply, None);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn image_attachment_body_known_answer() {
    let expected = image_descriptor();
    let body =
        MessageBody::attachment(MessageKind::Image, expected.clone()).expect("valid attachment");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), IMAGE_BODY);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5]);
    assert!(cbor::get(&value, 6).is_none());
    assert!(cbor::get(&value, 7).is_none());
    assert!(cbor::get(&value, 8).is_none());

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Image);
    assert_eq!(decoded.text, None);
    assert_eq!(decoded.profile, None);
    assert_descriptor(decoded.attachment.as_ref().expect("attachment"), &expected);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn file_attachment_body_known_answer() {
    let expected = file_descriptor();
    let body =
        MessageBody::attachment(MessageKind::File, expected.clone()).expect("valid attachment");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), FILE_BODY);

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::File);
    assert_descriptor(decoded.attachment.as_ref().expect("attachment"), &expected);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn profile_body_known_answer() {
    let document = identity()
        .document("Mei", None, 3, 1_700_000_000_000)
        .expect("document")
        .to_bytes()
        .expect("encode document");
    assert_eq!(hex::encode(&document), PROFILE_DOC);

    let body = MessageBody::profile(document.clone()).expect("profile body");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), PROFILE_BODY);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5]);
    assert!(cbor::get(&value, 6).is_none());
    assert!(cbor::get(&value, 7).is_none());
    assert!(cbor::get(&value, 8).is_none());

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Profile);
    assert_eq!(decoded.text, None);
    assert!(decoded.attachment.is_none());
    assert_eq!(decoded.profile.as_deref(), Some(document.as_slice()));
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn ratchet_envelope_and_aad_known_answer() {
    let envelope = ratchet_envelope();
    let header = envelope.header.to_bytes().expect("header");
    assert_eq!(hex::encode(&header), RATCHET_HEADER);
    let bytes = envelope.to_bytes().expect("envelope");
    assert_eq!(hex::encode(&bytes), RATCHET_ENVELOPE);
    let decoded = Envelope::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded, envelope);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);

    let aad = envelope.associated_data().expect("aad");
    assert_eq!(hex::encode(&aad), RATCHET_AAD);
    assert_eq!(domain_separator("envelope-aad", &header), aad);
    assert!(aad.starts_with(b"Syna/v0.1/envelope-aad\0"));
}

#[test]
fn group_routed_envelope_and_aad_known_answer() {
    let envelope = group_envelope();
    let header = envelope.header.to_bytes().expect("header");
    assert_eq!(hex::encode(&header), GROUP_HEADER);
    let bytes = envelope.to_bytes().expect("envelope");
    assert_eq!(hex::encode(&bytes), GROUP_ENVELOPE);
    let decoded = Envelope::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded, envelope);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);

    let aad = envelope.associated_data().expect("aad");
    assert_eq!(hex::encode(&aad), GROUP_AAD);
    assert_eq!(domain_separator("envelope-aad", &header), aad);
    assert_ne!(aad, ratchet_envelope().associated_data().expect("aad"));
}

#[test]
fn receipt_payload_known_answer() {
    let receipt = Receipt::new(vec![
        MessageId::from_bytes([2; 16]),
        MessageId::from_bytes([1; 16]),
        MessageId::from_bytes([1; 16]),
    ])
    .expect("receipt");
    assert_eq!(receipt.message_ids.len(), 2);

    let bytes = receipt.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), RECEIPT);
    assert_eq!(Receipt::from_bytes(&bytes).expect("decode"), receipt);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2]);
    assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
    let ids = cbor::require_array(&value, 2).expect("array");
    assert_eq!(ids.len(), 2);
    assert_eq!(ids[0], Value::Bytes(vec![1; 16]));
    assert_eq!(ids[1], Value::Bytes(vec![2; 16]));
}

#[test]
fn non_canonical_message_body_rejected() {
    let canonical = hex::decode(TEXT_BURN).expect("hex");
    let Value::Map(mut entries) = cbor::decode(&canonical).expect("canonical") else {
        panic!("expected a map");
    };
    let last = entries.len() - 1;
    entries.swap(0, last);
    let non_canonical = cbor::encode(&Value::Map(entries)).expect("encode");
    assert_ne!(non_canonical, canonical);
    assert!(matches!(
        MessageBody::from_bytes(&non_canonical),
        Err(MessageBodyError::Cbor(CborError::NonCanonical))
    ));
}

#[test]
fn tampered_envelope_header_rejected() {
    let canonical = hex::decode(RATCHET_ENVELOPE).expect("hex");
    let mut value = cbor::decode(&canonical).expect("canonical");
    let header = map_entry_mut(&mut value, 1).expect("header");
    *map_entry_mut(header, 2).expect("kind") =
        cbor::uint(u64::from(EnvelopeType::GroupInvite as u8));
    let tampered = cbor::encode(&value).expect("encode");
    assert_ne!(tampered, canonical);
    assert!(matches!(
        Envelope::from_bytes(&tampered),
        Err(EnvelopeError::ReservedType)
    ));
}

#[test]
fn exact_aad_binds_the_ciphertext() {
    let envelope = ratchet_envelope();
    let aad = envelope.associated_data().expect("aad");
    let key = AeadKey::from_slice(&[0xab; 32]).expect("key");
    let nonce = [0xcd; 12];
    let ciphertext = key
        .seal(&nonce, &aad, b"fixed receipt plaintext")
        .expect("seal");

    let mut tampered = ciphertext.clone();
    tampered[0] ^= 1;
    assert!(key.open(&nonce, &aad, &tampered).is_err());

    let wrong_aad = group_envelope().associated_data().expect("aad");
    assert!(key.open(&nonce, &wrong_aad, &ciphertext).is_err());
    assert_eq!(
        key.open(&nonce, &aad, &ciphertext).expect("open"),
        b"fixed receipt plaintext"
    );
}
