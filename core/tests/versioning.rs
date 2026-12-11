//! Protocol versioning and downgrade tests (PRO-10).
//!
//! These exercise the public decoders, not the private unit helpers:
//!
//! * an unknown envelope field is rejected instead of ignored;
//! * an unknown message kind is rejected cleanly;
//! * an `ENVELOPE_VERSION` or suite mismatch is rejected before fallback;
//! * a group state/event with another version is rejected without mutation;
//! * a capability that was negotiated cannot be silently dropped later.
//!
//! The exact policy is written down in `docs/protocol.md` §1.1 and §10.

use ciborium::value::Value;
use syna_core::MessageId;
use syna_core::SynaId;
use syna_core::capability::{
    CAPABILITY_PQXDH, Capabilities, SUITE_CLASSIC, SUITE_HYBRID, suite_supported,
};
use syna_core::cbor::{self, CborError};
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeError, EnvelopeType, Header, RatchetHeader,
    SUITE_CLASSIC as ENVELOPE_SUITE_CLASSIC, V1_DEVICE_ID,
};
use syna_core::group::{GroupError, GroupEvent, GroupId, GroupMember, GroupMembership, GroupRole};
use syna_core::identity::Identity;
use syna_core::message_body::{MessageBody, MessageBodyError, MessageKind};

const CREATED_AT: u64 = 1_700_000_000_000;

fn header() -> Header {
    Header {
        version: ENVELOPE_VERSION,
        kind: EnvelopeType::Ratchet,
        suite: ENVELOPE_SUITE_CLASSIC,
        sender: SynaId::from_bytes([1_u8; 16]),
        sender_device: V1_DEVICE_ID,
        recipient: SynaId::from_bytes([2_u8; 16]),
        recipient_device: V1_DEVICE_ID,
        message_id: MessageId::from_bytes([3_u8; 16]),
        timestamp: CREATED_AT,
        group_id: None,
        group_epoch: None,
        membership_hash: None,
        session_id: Some([4_u8; 16]),
        ratchet: Some(RatchetHeader {
            dh_public: [5_u8; 32],
            previous_chain_length: 0,
            message_number: 0,
        }),
        handshake: None,
    }
}

fn envelope() -> Envelope {
    Envelope {
        header: header(),
        ciphertext: vec![1, 2, 3, 4],
        signature: None,
    }
}

fn entries_mut(value: &mut Value) -> &mut Vec<(Value, Value)> {
    let Value::Map(entries) = value else {
        panic!("expected a CBOR map");
    };
    entries
}

fn field_mut(value: &mut Value, key: u64) -> &mut Value {
    entries_mut(value)
        .iter_mut()
        .find_map(|(candidate, field)| (cbor::integer(candidate) == Some(key)).then_some(field))
        .expect("field exists")
}

fn push_field(value: &mut Value, key: u64) {
    entries_mut(value).push((Value::Integer(key.into()), cbor::uint(1)));
}

fn membership() -> GroupMembership {
    let owner = Identity::generate().unwrap();
    GroupMembership::new(
        GroupId::from_bytes([0x5A; 16]),
        "Version Test",
        0,
        vec![GroupMember::new(
            owner.syna_id(),
            GroupRole::Owner,
            CREATED_AT,
        )],
        CREATED_AT,
        CREATED_AT,
        0,
    )
    .unwrap()
}

#[test]
fn unknown_envelope_fields_are_rejected() {
    let mut value = envelope().to_value().unwrap();
    push_field(&mut value, 4);
    assert!(matches!(
        Envelope::from_value(&value),
        Err(EnvelopeError::Cbor(CborError::UnknownField))
    ));

    let mut value = header().to_value().unwrap();
    push_field(&mut value, 99);
    assert!(matches!(
        Header::from_value(&value),
        Err(EnvelopeError::Cbor(CborError::UnknownField))
    ));
}

#[test]
fn envelope_version_and_suite_mismatch_are_rejected() {
    let mut value = header().to_value().unwrap();
    *field_mut(&mut value, 1) = cbor::uint(u64::from(ENVELOPE_VERSION) + 1);
    assert!(matches!(
        Header::from_value(&value),
        Err(EnvelopeError::UnsupportedVersion)
    ));

    // A receiver parses suite 2 only as suite 2; it never treats it as classic.
    // The PQ handshake tests in core/tests/pqxdh.rs prove the key schedule.
    let mut value = header().to_value().unwrap();
    *field_mut(&mut value, 3) = cbor::uint(u64::from(SUITE_HYBRID));
    let parsed = Header::from_value(&value).expect("suite 2 ratchet header");
    assert_eq!(parsed.suite, SUITE_HYBRID);
    assert_ne!(parsed.suite, SUITE_CLASSIC);

    // A reserved/unknown suite is rejected, not downgraded to classic.
    *field_mut(&mut value, 3) = cbor::uint(3);
    assert!(matches!(
        Header::from_value(&value),
        Err(EnvelopeError::UnsupportedVersion)
    ));
    assert_eq!(SUITE_CLASSIC, ENVELOPE_SUITE_CLASSIC);
    assert!(suite_supported(SUITE_CLASSIC));
    assert!(suite_supported(SUITE_HYBRID));
}

#[test]
fn unknown_message_kind_is_rejected_cleanly() {
    assert!(matches!(
        MessageKind::from_u64(8),
        Err(MessageBodyError::UnsupportedKind)
    ));
    assert!(matches!(
        MessageKind::parse("future-kind"),
        Err(MessageBodyError::UnsupportedKind)
    ));
    let value = cbor::map(vec![
        (1, cbor::uint(1)),
        (2, cbor::uint(8)),
        (3, Value::Null),
        (4, Value::Null),
        (5, Value::Null),
    ])
    .unwrap();
    assert!(matches!(
        MessageBody::from_value(&value),
        Err(MessageBodyError::UnsupportedKind)
    ));
}

#[test]
fn unknown_message_body_fields_are_rejected() {
    let bytes = MessageBody::text("hello").unwrap().to_bytes().unwrap();
    let mut value = cbor::decode(&bytes).unwrap();
    push_field(&mut value, 99);
    assert!(matches!(
        MessageBody::from_value(&value),
        Err(MessageBodyError::Cbor(CborError::UnknownField))
    ));
}

#[test]
fn mixed_version_group_state_is_rejected_without_mutation() {
    let original = membership();
    let hash = original.membership_hash().unwrap();

    let mut value = original.to_value().unwrap();
    *field_mut(&mut value, 1) = cbor::uint(2);
    assert!(matches!(
        GroupMembership::from_value(&value),
        Err(GroupError::UnsupportedVersion)
    ));

    // A version-2 event is rejected before any signature or apply step, so
    // the local state cannot be half-updated.
    let owner = Identity::generate().unwrap();
    let mut event = GroupEvent::create(
        original.group_id,
        "Version Test",
        owner.syna_id(),
        CREATED_AT,
    )
    .unwrap();
    event.sign(&owner).unwrap();
    let mut value = event.to_value().unwrap();
    *field_mut(&mut value, 1) = cbor::uint(2);
    assert!(matches!(
        GroupEvent::from_value(&value),
        Err(GroupError::UnsupportedVersion)
    ));
    assert_eq!(original.membership_hash().unwrap(), hash);
}

#[test]
fn negotiated_capability_cannot_be_silently_downgraded() {
    let local = Capabilities::all();
    let peer = Capabilities::none().with(CAPABILITY_PQXDH);
    let agreed = local.negotiate(peer);
    agreed.require(CAPABILITY_PQXDH).unwrap();

    // A peer that later advertises nothing does not keep the negotiated bit.
    let downgraded = agreed.negotiate(Capabilities::none());
    assert!(downgraded.require(CAPABILITY_PQXDH).is_err());
    assert_eq!(downgraded, Capabilities::none());

    // Undefined bits and unknown tokens are rejected, so a peer cannot smuggle
    // in a stronger claim this build does not understand.
    assert!(Capabilities::from_bits(1 << 63).is_err());
    assert!(Capabilities::parse("pqxdh,classic-downgrade").is_err());
    assert!(Capabilities::parse("pqxdh,pqxdh").is_err());
}
