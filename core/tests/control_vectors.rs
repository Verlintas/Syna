//! Fixed known-answer and negative vectors for Syna's reply, reaction, and edit
//! control message bodies.
//!
//! Expected hex constants below were generated once from this implementation
//! from the fixed inputs shown in each test and are checked in as regression
//! vectors; they still need independent review before the protocol freezes. The
//! tests never derive expected bytes at run time.
//!
//! `wire_vectors.rs` already locks a text+reply+TTL variant, the bare image/file
//! descriptor bodies, and text burn. This file uses distinct fixed inputs and
//! covers reply on an image, every allow-listed reaction emoji, direct and MLS
//! control targets, edit bodies, control-field omissions, and the rejection
//! rules for malformed or non-canonical control bodies.

use ciborium::value::Value;
use syna_core::cbor::{self, CborError};
use syna_core::identity::Identity;
use syna_core::message_body::{
    AttachmentDescriptor, MAX_EDIT_TARGET_BYTES, MAX_REACTION_TARGET_BYTES, MAX_TEXT_BYTES,
    MAX_TEXT_SCALARS, MESSAGE_BODY_VERSION, MessageBody, MessageBodyError, MessageKind,
    REACTION_EMOJIS, ReplyRef,
};

/// Fixed MLS control target: `mls:<groupIdHex>:<seq>`.
const CONTROL_TARGET: &str = "mls:00112233445566778899aabbccddeeff:42";
/// Fixed 1:1 control target: the message `protocolId` hex.
const DIRECT_TARGET: &str = "00112233445566778899aabbccddeeff";

// Canonical MessageBody maps.
const TEXT_REPLY_TTL: &str = concat!(
    "a701010200036d636f6e74726f6c207265706c7904f605f6061a05265c0008a20150a1a1",
    "a1a1a1a1a1a1a1a1a1a1a1a1a1a1026e71756f74656420636f6e74726f6c",
);

const IMAGE_REPLY: &str = concat!(
    "a60101020103f604a9015090909090909090909090909090909090025820919191919191",
    "919191919191919191919191919191919191919191919191919103449292929204190800",
    "051908100658209393939393939393939393939393939393939393939393939393939393",
    "9393930769696d6167652f706e67086b636f6e74726f6c2e706e6709f605f608a20150b2",
    "b2b2b2b2b2b2b2b2b2b2b2b2b2b2b2026b696d6167652071756f7465",
);

const TEXT_PLAIN: &str = "a501010200036b6e6f20636f6e74726f6c7304f605f6";

const DIRECT_REACTION: &str = concat!(
    "a70101020503f604f605f609782030303131323233333434353536363737383839396161",
    "626263636464656566660a64f09f918d",
);

const EDIT: &str = concat!(
    "a70101020603f604f605f60b78276d6c733a303031313232333334343535363637373838",
    "39396161626263636464656566663a34320c7365646974656420636f6e74726f6c207465",
    "7874",
);

const REACTION_VECTORS: [(&str, &str); 6] = [
    (
        "❤️",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a66e29da4efb88f",
        ),
    ),
    (
        "👍",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a64f09f918d",
        ),
    ),
    (
        "😂",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a64f09f9882",
        ),
    ),
    (
        "😮",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a64f09f98ae",
        ),
    ),
    (
        "😢",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a64f09f98a2",
        ),
    ),
    (
        "🎉",
        concat!(
            "a70101020503f604f605f60978276d6c733a303031313232333334343535363637373838",
            "39396161626263636464656566663a34320a64f09f8e89",
        ),
    ),
];

fn image_descriptor() -> AttachmentDescriptor {
    AttachmentDescriptor {
        blob_id: [0x90; 16],
        key: [0x91; 32],
        nonce_prefix: [0x92; 4],
        plaintext_size: 2_048,
        ciphertext_size: 2_064,
        plaintext_sha256: [0x93; 32],
        mime: "image/png".to_owned(),
        file_name: Some("control.png".to_owned()),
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

fn body_entries(kind: MessageKind) -> Vec<(u64, Value)> {
    vec![
        (1, cbor::uint(MESSAGE_BODY_VERSION)),
        (2, cbor::uint(kind.as_u64())),
        (3, Value::Null),
        (4, Value::Null),
        (5, Value::Null),
    ]
}

fn encode_entries(entries: Vec<(u64, Value)>) -> Vec<u8> {
    cbor::encode(&cbor::map(entries).expect("canonical map")).expect("encode")
}

fn set_entry(entries: &mut Vec<(u64, Value)>, key: u64, value: Value) {
    if let Some(entry) = entries.iter_mut().find(|(candidate, _)| *candidate == key) {
        entry.1 = value;
    } else {
        entries.push((key, value));
    }
}

fn reaction_entries(target: &str, emoji: &str) -> Vec<(u64, Value)> {
    let mut entries = body_entries(MessageKind::Reaction);
    entries.push((9, cbor::text(target)));
    entries.push((10, cbor::text(emoji)));
    entries
}

fn edit_entries(target: &str, text: &str) -> Vec<(u64, Value)> {
    let mut entries = body_entries(MessageKind::Edit);
    entries.push((11, cbor::text(target)));
    entries.push((12, cbor::text(text)));
    entries
}

fn reply_value() -> Value {
    cbor::map(vec![
        (1, cbor::bytes(&[0xa1; 16])),
        (2, cbor::text("quoted control")),
    ])
    .expect("reply map")
}

fn image_attachment_value() -> Value {
    let bytes = hex::decode(IMAGE_REPLY).expect("hex");
    let value = cbor::decode(&bytes).expect("canonical");
    cbor::get(&value, 4).expect("attachment").clone()
}

fn decode_error(bytes: &[u8]) -> MessageBodyError {
    MessageBody::from_bytes(bytes).expect_err("body must be rejected")
}

#[test]
fn text_body_with_reply_and_ttl_known_answer() {
    let reply = ReplyRef::new([0xa1; 16], "quoted control").expect("valid reply");
    let body = MessageBody::text("control reply")
        .expect("valid text")
        .with_reply(Some(reply.clone()))
        .expect("reply")
        .with_expiry(Some(86_400_000))
        .expect("expiry");

    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), TEXT_REPLY_TTL);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 6, 8]);
    for absent in [7, 9, 10, 11, 12] {
        assert!(
            cbor::get(&value, absent).is_none(),
            "key {absent} must be absent"
        );
    }
    assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
    assert_eq!(cbor::require_uint(&value, 2).unwrap(), 0);
    assert_eq!(cbor::require_uint(&value, 6).unwrap(), 86_400_000);
    assert_eq!(cbor::require_text(&value, 3).unwrap(), "control reply");
    assert_eq!(map_keys(cbor::get(&value, 8).expect("reply")), vec![1, 2]);

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Text);
    assert_eq!(decoded.text.as_deref(), Some("control reply"));
    assert_eq!(decoded.expires_in_ms, Some(86_400_000));
    assert_eq!(decoded.burn_after_read_ms, None);
    assert_eq!(decoded.reply.as_ref(), Some(&reply));
    assert!(decoded.attachment.is_none());
    assert!(decoded.profile.is_none());
    assert!(decoded.reaction_target.is_none());
    assert!(decoded.reaction_emoji.is_none());
    assert!(decoded.edit_target.is_none());
    assert!(decoded.edit_text.is_none());
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn image_body_with_reply_known_answer() {
    let expected = image_descriptor();
    let reply = ReplyRef::new([0xb2; 16], "image quote").expect("valid reply");
    let body = MessageBody::attachment(MessageKind::Image, expected.clone())
        .expect("valid attachment")
        .with_reply(Some(reply.clone()))
        .expect("reply");

    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), IMAGE_REPLY);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 8]);
    for absent in [6, 7, 9, 10, 11, 12] {
        assert!(
            cbor::get(&value, absent).is_none(),
            "key {absent} must be absent"
        );
    }
    assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
    assert_eq!(cbor::require_uint(&value, 2).unwrap(), 1);
    let attachment = cbor::get(&value, 4).expect("attachment");
    assert_eq!(map_keys(attachment), vec![1, 2, 3, 4, 5, 6, 7, 8, 9]);
    assert_eq!(map_keys(cbor::get(&value, 8).expect("reply")), vec![1, 2]);

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Image);
    assert_eq!(decoded.text, None);
    assert_eq!(decoded.profile, None);
    assert_eq!(decoded.expires_in_ms, None);
    assert_eq!(decoded.burn_after_read_ms, None);
    assert_eq!(decoded.reply.as_ref(), Some(&reply));
    assert_descriptor(decoded.attachment.as_ref().expect("attachment"), &expected);
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn reaction_known_answers_for_every_allowed_emoji() {
    assert_eq!(REACTION_VECTORS.len(), REACTION_EMOJIS.len());
    for (emoji, _) in REACTION_VECTORS {
        assert!(
            REACTION_EMOJIS.contains(&emoji),
            "{emoji:?} is not allow-listed"
        );
    }

    for (emoji, expected) in REACTION_VECTORS {
        let body = MessageBody::reaction(CONTROL_TARGET, emoji).expect("valid reaction");
        let bytes = body.to_bytes().expect("encode");
        assert_eq!(hex::encode(&bytes), expected, "reaction emoji {emoji:?}");

        let value = cbor::decode(&bytes).expect("canonical");
        assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 9, 10]);
        for absent in [6, 7, 8, 11, 12] {
            assert!(
                cbor::get(&value, absent).is_none(),
                "key {absent} must be absent"
            );
        }
        assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
        assert_eq!(cbor::require_uint(&value, 2).unwrap(), 5);
        assert_eq!(cbor::require_text(&value, 9).unwrap(), CONTROL_TARGET);
        assert_eq!(cbor::require_text(&value, 10).unwrap(), emoji);
        assert!(cbor::get(&value, 3).is_some_and(|text| text == &Value::Null));
        assert!(cbor::get(&value, 4).is_some_and(|attachment| attachment == &Value::Null));
        assert!(cbor::get(&value, 5).is_some_and(|profile| profile == &Value::Null));

        let decoded = MessageBody::from_bytes(&bytes).expect("decode");
        assert_eq!(decoded.kind, MessageKind::Reaction);
        assert_eq!(decoded.reaction_target.as_deref(), Some(CONTROL_TARGET));
        assert_eq!(decoded.reaction_emoji.as_deref(), Some(emoji));
        assert!(decoded.text.is_none());
        assert!(decoded.attachment.is_none());
        assert!(decoded.profile.is_none());
        assert!(decoded.reply.is_none());
        assert!(decoded.expires_in_ms.is_none());
        assert!(decoded.burn_after_read_ms.is_none());
        assert!(decoded.edit_target.is_none());
        assert!(decoded.edit_text.is_none());
        assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
    }
}

#[test]
fn reaction_with_direct_protocol_id_target_known_answer() {
    let body = MessageBody::reaction(DIRECT_TARGET, "👍").expect("valid reaction");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), DIRECT_REACTION);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 9, 10]);
    assert_eq!(cbor::require_uint(&value, 2).unwrap(), 5);
    assert_eq!(cbor::require_text(&value, 9).unwrap(), DIRECT_TARGET);
    assert_eq!(cbor::require_text(&value, 10).unwrap(), "👍");

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Reaction);
    assert_eq!(decoded.reaction_target.as_deref(), Some(DIRECT_TARGET));
    assert_eq!(decoded.reaction_emoji.as_deref(), Some("👍"));
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn edit_known_answer() {
    let body = MessageBody::edit(CONTROL_TARGET, "edited control text").expect("valid edit");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), EDIT);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5, 11, 12]);
    for absent in [6, 7, 8, 9, 10] {
        assert!(
            cbor::get(&value, absent).is_none(),
            "key {absent} must be absent"
        );
    }
    assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
    assert_eq!(cbor::require_uint(&value, 2).unwrap(), 6);
    assert_eq!(cbor::require_text(&value, 11).unwrap(), CONTROL_TARGET);
    assert_eq!(
        cbor::require_text(&value, 12).unwrap(),
        "edited control text"
    );
    assert!(cbor::get(&value, 3).is_some_and(|text| text == &Value::Null));
    assert!(cbor::get(&value, 4).is_some_and(|attachment| attachment == &Value::Null));
    assert!(cbor::get(&value, 5).is_some_and(|profile| profile == &Value::Null));

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Edit);
    assert_eq!(decoded.edit_target.as_deref(), Some(CONTROL_TARGET));
    assert_eq!(decoded.edit_text.as_deref(), Some("edited control text"));
    assert!(decoded.text.is_none());
    assert!(decoded.attachment.is_none());
    assert!(decoded.profile.is_none());
    assert!(decoded.reply.is_none());
    assert!(decoded.expires_in_ms.is_none());
    assert!(decoded.burn_after_read_ms.is_none());
    assert!(decoded.reaction_target.is_none());
    assert!(decoded.reaction_emoji.is_none());
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn text_without_controls_omits_reply_reaction_and_edit_keys() {
    let body = MessageBody::text("no controls").expect("valid text");
    let bytes = body.to_bytes().expect("encode");
    assert_eq!(hex::encode(&bytes), TEXT_PLAIN);

    let value = cbor::decode(&bytes).expect("canonical");
    assert_eq!(map_keys(&value), vec![1, 2, 3, 4, 5]);
    for absent in 6..=12 {
        assert!(
            cbor::get(&value, absent).is_none(),
            "key {absent} must be absent"
        );
    }

    let decoded = MessageBody::from_bytes(&bytes).expect("decode");
    assert_eq!(decoded.kind, MessageKind::Text);
    assert_eq!(decoded.text.as_deref(), Some("no controls"));
    assert!(decoded.expires_in_ms.is_none());
    assert!(decoded.burn_after_read_ms.is_none());
    assert!(decoded.reply.is_none());
    assert!(decoded.reaction_target.is_none());
    assert!(decoded.reaction_emoji.is_none());
    assert!(decoded.edit_target.is_none());
    assert!(decoded.edit_text.is_none());
    assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
}

#[test]
fn key_order_version_and_kind_are_locked() {
    assert_eq!(MESSAGE_BODY_VERSION, 1);
    assert_eq!(MessageKind::Text.as_u64(), 0);
    assert_eq!(MessageKind::Image.as_u64(), 1);
    assert_eq!(MessageKind::Reaction.as_u64(), 5);
    assert_eq!(MessageKind::Edit.as_u64(), 6);

    let cases = [
        (TEXT_REPLY_TTL, 0, vec![1, 2, 3, 4, 5, 6, 8]),
        (IMAGE_REPLY, 1, vec![1, 2, 3, 4, 5, 8]),
        (REACTION_VECTORS[0].1, 5, vec![1, 2, 3, 4, 5, 9, 10]),
        (EDIT, 6, vec![1, 2, 3, 4, 5, 11, 12]),
    ];
    for (hex_body, kind, keys) in cases {
        let bytes = hex::decode(hex_body).expect("hex");
        let value = cbor::decode(&bytes).expect("canonical");
        assert_eq!(map_keys(&value), keys);
        assert_eq!(cbor::require_uint(&value, 1).unwrap(), 1);
        assert_eq!(cbor::require_uint(&value, 2).unwrap(), kind);
        let decoded = MessageBody::from_bytes(&bytes).expect("decode");
        assert_eq!(decoded.kind.as_u64(), kind);
        assert_eq!(decoded.to_bytes().expect("re-encode"), bytes);
    }

    let text_value = cbor::decode(&hex::decode(TEXT_REPLY_TTL).expect("hex")).expect("canonical");
    let reply = cbor::get(&text_value, 8).expect("reply");
    assert_eq!(map_keys(reply), vec![1, 2]);
    let image_value = cbor::decode(&hex::decode(IMAGE_REPLY).expect("hex")).expect("canonical");
    let attachment = cbor::get(&image_value, 4).expect("attachment");
    assert_eq!(map_keys(attachment), vec![1, 2, 3, 4, 5, 6, 7, 8, 9]);
}

#[test]
fn reaction_rejects_unknown_emoji_and_missing_fields() {
    assert!(matches!(
        MessageBody::reaction(CONTROL_TARGET, "😀"),
        Err(MessageBodyError::InvalidReaction)
    ));
    assert!(matches!(
        MessageBody::reaction(CONTROL_TARGET, ""),
        Err(MessageBodyError::InvalidReaction)
    ));

    let unknown = encode_entries(reaction_entries(CONTROL_TARGET, "😀"));
    assert!(matches!(
        decode_error(&unknown),
        MessageBodyError::InvalidReaction
    ));

    let mut missing_target = body_entries(MessageKind::Reaction);
    missing_target.push((10, cbor::text("👍")));
    assert!(matches!(
        decode_error(&encode_entries(missing_target)),
        MessageBodyError::InvalidReaction
    ));

    let mut missing_emoji = body_entries(MessageKind::Reaction);
    missing_emoji.push((9, cbor::text(CONTROL_TARGET)));
    assert!(matches!(
        decode_error(&encode_entries(missing_emoji)),
        MessageBodyError::InvalidReaction
    ));

    assert!(matches!(
        decode_error(&encode_entries(body_entries(MessageKind::Reaction))),
        MessageBodyError::InvalidReaction
    ));

    let empty_target = encode_entries(reaction_entries("", "👍"));
    assert!(matches!(
        decode_error(&empty_target),
        MessageBodyError::InvalidReaction
    ));

    let empty_emoji = encode_entries(reaction_entries(CONTROL_TARGET, ""));
    assert!(matches!(
        decode_error(&empty_emoji),
        MessageBodyError::InvalidReaction
    ));

    let mut wrong_type = body_entries(MessageKind::Reaction);
    wrong_type.push((9, cbor::uint(1)));
    wrong_type.push((10, cbor::text("👍")));
    assert!(matches!(
        decode_error(&encode_entries(wrong_type)),
        MessageBodyError::Cbor(CborError::WrongType)
    ));
}

#[test]
fn reaction_rejects_targets_over_96_bytes() {
    assert_eq!(MAX_REACTION_TARGET_BYTES, 96);
    let longest = "a".repeat(MAX_REACTION_TARGET_BYTES);
    assert!(MessageBody::reaction(&longest, "👍").is_ok());

    let too_long = "a".repeat(MAX_REACTION_TARGET_BYTES + 1);
    assert!(matches!(
        MessageBody::reaction(&too_long, "👍"),
        Err(MessageBodyError::InvalidReaction)
    ));
    let bytes = encode_entries(reaction_entries(&too_long, "👍"));
    assert!(matches!(
        decode_error(&bytes),
        MessageBodyError::InvalidReaction
    ));

    for target in ["has space", "line\nbreak", "é"] {
        assert!(matches!(
            MessageBody::reaction(target, "👍"),
            Err(MessageBodyError::InvalidReaction)
        ));
    }
}

#[test]
fn reaction_rejects_fields_from_other_kinds() {
    let cases = [
        ("text", 3, cbor::text("smuggled")),
        ("attachment", 4, image_attachment_value()),
        ("profile", 5, cbor::bytes(&[1, 2, 3])),
        ("ttl", 6, cbor::uint(60_000)),
        ("burn", 7, cbor::uint(8_000)),
        ("reply", 8, reply_value()),
        ("edit target", 11, cbor::text(CONTROL_TARGET)),
        ("edit text", 12, cbor::text("smuggled")),
    ];
    for (label, key, value) in cases {
        let mut entries = reaction_entries(CONTROL_TARGET, "👍");
        set_entry(&mut entries, key, value);
        assert!(
            MessageBody::from_bytes(&encode_entries(entries)).is_err(),
            "reaction accepted {label}"
        );
    }

    let reaction = MessageBody::reaction(CONTROL_TARGET, "👍").expect("valid reaction");
    assert!(reaction.clone().with_expiry(Some(60_000)).is_err());
    assert!(reaction.clone().with_burn_after_read(Some(8_000)).is_err());
    assert!(
        reaction
            .with_reply(Some(ReplyRef::new([0xa1; 16], "quote").expect("reply")))
            .is_err()
    );
}

#[test]
fn edit_rejects_missing_target_text_and_oversized_text() {
    assert_eq!((MAX_TEXT_SCALARS, MAX_TEXT_BYTES), (8_000, 16_000));
    assert_eq!(MAX_EDIT_TARGET_BYTES, 96);

    assert!(matches!(
        MessageBody::edit(CONTROL_TARGET, ""),
        Err(MessageBodyError::InvalidEdit)
    ));
    assert!(matches!(
        MessageBody::edit("", "replacement"),
        Err(MessageBodyError::InvalidEdit)
    ));
    assert!(matches!(
        MessageBody::edit(&"a".repeat(MAX_EDIT_TARGET_BYTES + 1), "replacement"),
        Err(MessageBodyError::InvalidEdit)
    ));

    let mut missing_target = body_entries(MessageKind::Edit);
    missing_target.push((12, cbor::text("replacement")));
    assert!(matches!(
        decode_error(&encode_entries(missing_target)),
        MessageBodyError::InvalidEdit
    ));

    let mut missing_text = body_entries(MessageKind::Edit);
    missing_text.push((11, cbor::text(CONTROL_TARGET)));
    assert!(matches!(
        decode_error(&encode_entries(missing_text)),
        MessageBodyError::InvalidEdit
    ));

    assert!(matches!(
        decode_error(&encode_entries(body_entries(MessageKind::Edit))),
        MessageBodyError::InvalidEdit
    ));

    let empty_target = encode_entries(edit_entries("", "replacement"));
    assert!(matches!(
        decode_error(&empty_target),
        MessageBodyError::InvalidEdit
    ));

    let empty_text = encode_entries(edit_entries(CONTROL_TARGET, ""));
    assert!(matches!(
        decode_error(&empty_text),
        MessageBodyError::InvalidEdit
    ));

    let too_long_target = "a".repeat(MAX_EDIT_TARGET_BYTES + 1);
    let bytes = encode_entries(edit_entries(&too_long_target, "replacement"));
    assert!(matches!(
        decode_error(&bytes),
        MessageBodyError::InvalidEdit
    ));

    let too_many_scalars = "a".repeat(MAX_TEXT_SCALARS + 1);
    assert!(matches!(
        MessageBody::edit(CONTROL_TARGET, &too_many_scalars),
        Err(MessageBodyError::InvalidEdit)
    ));
    let bytes = encode_entries(edit_entries(CONTROL_TARGET, &too_many_scalars));
    assert!(matches!(
        decode_error(&bytes),
        MessageBodyError::InvalidEdit
    ));

    // 8,000 three-byte scalars exceed the 16,000-byte limit.
    let too_many_bytes = "€".repeat(MAX_TEXT_SCALARS);
    assert!(too_many_bytes.len() > MAX_TEXT_BYTES);
    assert!(matches!(
        MessageBody::edit(CONTROL_TARGET, &too_many_bytes),
        Err(MessageBodyError::InvalidEdit)
    ));
    let bytes = encode_entries(edit_entries(CONTROL_TARGET, &too_many_bytes));
    assert!(matches!(
        decode_error(&bytes),
        MessageBodyError::InvalidEdit
    ));
}

#[test]
fn edit_rejects_attachment_reply_ttl_burn_and_kind_fields() {
    let cases = [
        ("text", 3, cbor::text("smuggled")),
        ("attachment", 4, image_attachment_value()),
        ("profile", 5, cbor::bytes(&[1, 2, 3])),
        ("ttl", 6, cbor::uint(60_000)),
        ("burn", 7, cbor::uint(8_000)),
        ("reply", 8, reply_value()),
        ("reaction target", 9, cbor::text(CONTROL_TARGET)),
        ("reaction emoji", 10, cbor::text("👍")),
    ];
    for (label, key, value) in cases {
        let mut entries = edit_entries(CONTROL_TARGET, "edited control text");
        set_entry(&mut entries, key, value);
        assert!(
            MessageBody::from_bytes(&encode_entries(entries)).is_err(),
            "edit accepted {label}"
        );
    }

    let edit = MessageBody::edit(CONTROL_TARGET, "edited control text").expect("valid edit");
    assert!(edit.clone().with_expiry(Some(60_000)).is_err());
    assert!(edit.clone().with_burn_after_read(Some(8_000)).is_err());
    assert!(
        edit.with_reply(Some(ReplyRef::new([0xa1; 16], "quote").expect("reply")))
            .is_err()
    );
}

#[test]
fn profile_rejects_reply_references() {
    let identity = Identity::from_secrets([0x42; 32], [0x24; 32]);
    let document = identity
        .document("Control KAT", None, 1, 1_700_000_000_000)
        .expect("document")
        .to_bytes()
        .expect("document bytes");
    let profile = MessageBody::profile(document).expect("profile body");
    assert!(matches!(
        profile.clone().with_reply(Some(
            ReplyRef::new([0xa1; 16], "quoted control").expect("reply")
        )),
        Err(MessageBodyError::InvalidReply)
    ));

    let mut value = cbor::decode(&profile.to_bytes().expect("encode")).expect("canonical");
    let Value::Map(entries) = &mut value else {
        panic!("expected a CBOR map");
    };
    entries.push((Value::Integer(8.into()), reply_value()));
    let bytes = cbor::encode(&value).expect("encode");
    assert!(matches!(
        MessageBody::from_bytes(&bytes),
        Err(MessageBodyError::Cbor(CborError::UnknownField))
    ));
}

#[test]
fn non_canonical_control_bodies_are_rejected() {
    let canonical = hex::decode(REACTION_VECTORS[1].1).expect("hex");
    let Value::Map(mut entries) = cbor::decode(&canonical).expect("canonical") else {
        panic!("expected a CBOR map");
    };
    let last = entries.len() - 1;
    entries.swap(0, last);
    let reordered = cbor::encode(&Value::Map(entries)).expect("encode");
    assert_ne!(reordered, canonical);
    assert!(matches!(
        MessageBody::from_bytes(&reordered),
        Err(MessageBodyError::Cbor(CborError::NonCanonical))
    ));

    let canonical = hex::decode(TEXT_REPLY_TTL).expect("hex");
    let mut value = cbor::decode(&canonical).expect("canonical");
    let Value::Map(entries) = map_entry_mut(&mut value, 8).expect("reply") else {
        panic!("expected a CBOR map");
    };
    entries.swap(0, 1);
    let reordered = cbor::encode(&value).expect("encode");
    assert_ne!(reordered, canonical);
    assert!(matches!(
        MessageBody::from_bytes(&reordered),
        Err(MessageBodyError::Cbor(CborError::NonCanonical))
    ));

    let mut non_shortest = hex::decode(TEXT_PLAIN).expect("hex");
    assert_eq!(non_shortest[2], 0x01);
    non_shortest.splice(2..3, [0x18, 0x01]);
    assert!(matches!(
        MessageBody::from_bytes(&non_shortest),
        Err(MessageBodyError::Cbor(CborError::NonCanonical))
    ));

    let mut trailing = hex::decode(TEXT_PLAIN).expect("hex");
    trailing.push(0x00);
    assert!(matches!(
        MessageBody::from_bytes(&trailing),
        Err(MessageBodyError::Cbor(CborError::Decode))
    ));
}
