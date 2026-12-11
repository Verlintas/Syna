//! End-to-end encrypted message payloads.
//!
//! v0.1 originally carried raw UTF-8 text inside the ratchet ciphertext. This
//! module adds a canonical message body with text, image, file, voice, profile,
//! reaction, and edit variants while keeping the envelope opaque to the server.

use crate::SynaId;
use crate::blob::{BLOB_KEY_BYTES, BLOB_NONCE_PREFIX_BYTES, MAX_BLOB_BYTES, ciphertext_size};
use crate::cbor::{self, CborError};
use crate::consistency::{GroupCheckpoint, MAX_CHECKPOINT_BYTES};
use crate::crypto;
use crate::identity::IdentityDoc;
use ciborium::value::Value;
use thiserror::Error;
use zeroize::Zeroize;

/// Message body version.
pub const MESSAGE_BODY_VERSION: u64 = 1;
/// Maximum canonical message-body size.
///
/// Text bodies are bounded at 16 KiB; every control document is far smaller.
/// The cap keeps a malicious body from allocating without bound before its
/// kind-specific limits run.
pub const MAX_MESSAGE_BODY_BYTES: usize = 64 * 1024;
/// Maximum text message length in Unicode scalar values.
pub const MAX_TEXT_SCALARS: usize = 8_000;
/// Maximum text message length in UTF-8 bytes.
pub const MAX_TEXT_BYTES: usize = 16_000;
/// Maximum MIME length.
pub const MAX_MIME_BYTES: usize = 127;
/// Maximum file-name length in Unicode scalar values.
pub const MAX_FILE_NAME_SCALARS: usize = 120;
/// Maximum disappearing-message lifetime in milliseconds (7 days).
pub const MAX_DISAPPEARING_MS: u64 = 7 * 24 * 60 * 60 * 1_000;
/// Allowed burn-after-reading lifetimes in milliseconds (8 s, 30 s, 2 min).
pub const BURN_AFTER_READ_ALLOWED_MS: [u64; 3] = [8_000, 30_000, 120_000];
/// Maximum reply-preview length in Unicode scalar values.
pub const MAX_REPLY_PREVIEW_SCALARS: usize = 200;
/// Maximum reply-preview length in UTF-8 bytes.
pub const MAX_REPLY_PREVIEW_BYTES: usize = 800;
/// Maximum control-message target-reference length in UTF-8 bytes.
///
/// Reactions and edits share the same target scheme, so they share this bound.
pub const MAX_REACTION_TARGET_BYTES: usize = 96;
/// Maximum edit target-reference length in UTF-8 bytes.
pub const MAX_EDIT_TARGET_BYTES: usize = MAX_REACTION_TARGET_BYTES;
/// Maximum reaction emoji length in UTF-8 bytes.
pub const MAX_REACTION_EMOJI_BYTES: usize = 16;
/// Emoji allowed in reaction bodies.
pub const REACTION_EMOJIS: [&str; 6] = ["❤️", "👍", "😂", "😮", "😢", "🎉"];

// Exact v0.1 MessageBody key sets per kind. Key 6/7 carry expiry/burn, key 8 a
// reply, keys 9/10 reaction control fields, and keys 11/12 edit control fields.
const BODY_BASE_KEYS: &[u64] = &[1, 2, 3, 4, 5];
const BODY_CHAT_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8];
const BODY_REACTION_KEYS: &[u64] = &[1, 2, 3, 4, 5, 9, 10];
const BODY_EDIT_KEYS: &[u64] = &[1, 2, 3, 4, 5, 11, 12];
// Keys 13/14/15 carry the signed MET-01 checkpoint document, signer, and
// signature. They are new; no earlier kind may reuse them.
const BODY_CHECKPOINT_KEYS: &[u64] = &[1, 2, 3, 4, 5, 13, 14, 15];
const ATTACHMENT_KEYS: &[u64] = &[1, 2, 3, 4, 5, 6, 7, 8, 9];
const REPLY_KEYS: &[u64] = &[1, 2];

fn allowed_body_keys(kind: MessageKind) -> &'static [u64] {
    match kind {
        MessageKind::Text | MessageKind::Image | MessageKind::File | MessageKind::Voice => {
            BODY_CHAT_KEYS
        }
        MessageKind::Profile => BODY_BASE_KEYS,
        MessageKind::Reaction => BODY_REACTION_KEYS,
        MessageKind::Edit => BODY_EDIT_KEYS,
        MessageKind::Checkpoint => BODY_CHECKPOINT_KEYS,
    }
}

/// Validates a text or edit body's text bounds (non-empty scalar and byte limits).
fn text_within_limits(text: &str) -> bool {
    let scalars = text.chars().count();
    scalars > 0 && scalars <= MAX_TEXT_SCALARS && text.len() <= MAX_TEXT_BYTES
}

/// Validates a reaction/edit target reference: a bounded printable-ASCII token.
fn valid_control_target(target: &str, max_bytes: usize) -> bool {
    !target.is_empty()
        && target.len() <= max_bytes
        && target.bytes().all(|byte| (0x21..=0x7e).contains(&byte))
}

/// Message payload kind.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MessageKind {
    /// Plain text.
    Text,
    /// Inline image.
    Image,
    /// Generic file.
    File,
    /// Voice message.
    Voice,
    /// Signed profile update.
    Profile,
    /// Encrypted emoji reaction control message.
    Reaction,
    /// Encrypted text-edit control message.
    Edit,
    /// Signed group consistency checkpoint (MET-01).
    Checkpoint,
}

impl MessageKind {
    /// Wire value.
    #[must_use]
    pub fn as_u64(self) -> u64 {
        match self {
            Self::Text => 0,
            Self::Image => 1,
            Self::File => 2,
            Self::Voice => 3,
            Self::Profile => 4,
            Self::Reaction => 5,
            Self::Edit => 6,
            Self::Checkpoint => 7,
        }
    }

    /// Parses a wire value.
    pub fn from_u64(value: u64) -> Result<Self, MessageBodyError> {
        match value {
            0 => Ok(Self::Text),
            1 => Ok(Self::Image),
            2 => Ok(Self::File),
            3 => Ok(Self::Voice),
            4 => Ok(Self::Profile),
            5 => Ok(Self::Reaction),
            6 => Ok(Self::Edit),
            7 => Ok(Self::Checkpoint),
            _ => Err(MessageBodyError::UnsupportedKind),
        }
    }

    /// Stable lowercase name.
    #[must_use]
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Text => "text",
            Self::Image => "image",
            Self::File => "file",
            Self::Voice => "voice",
            Self::Profile => "profile",
            Self::Reaction => "reaction",
            Self::Edit => "edit",
            Self::Checkpoint => "checkpoint",
        }
    }

    /// Parses a lowercase name.
    pub fn parse(value: &str) -> Result<Self, MessageBodyError> {
        match value {
            "text" => Ok(Self::Text),
            "image" => Ok(Self::Image),
            "file" => Ok(Self::File),
            "voice" => Ok(Self::Voice),
            "profile" => Ok(Self::Profile),
            "reaction" => Ok(Self::Reaction),
            "edit" => Ok(Self::Edit),
            "checkpoint" => Ok(Self::Checkpoint),
            _ => Err(MessageBodyError::UnsupportedKind),
        }
    }
}

/// Attachment metadata carried inside the encrypted message.
#[derive(Clone)]
pub struct AttachmentDescriptor {
    /// Server-issued blob identifier.
    pub blob_id: [u8; 16],
    /// Random file key.
    pub key: [u8; BLOB_KEY_BYTES],
    /// Random nonce prefix.
    pub nonce_prefix: [u8; BLOB_NONCE_PREFIX_BYTES],
    /// Plaintext byte size.
    pub plaintext_size: u64,
    /// Ciphertext byte size.
    pub ciphertext_size: u64,
    /// SHA-256 of the plaintext.
    pub plaintext_sha256: [u8; 32],
    /// MIME type.
    pub mime: String,
    /// Optional display file name.
    pub file_name: Option<String>,
    /// Voice duration in milliseconds.
    pub duration_ms: Option<u64>,
}

impl Drop for AttachmentDescriptor {
    fn drop(&mut self) {
        self.key.zeroize();
    }
}

impl std::fmt::Debug for AttachmentDescriptor {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("AttachmentDescriptor")
            .field("blob_id", &self.blob_id)
            .field("key", &"<redacted>")
            .field("plaintext_size", &self.plaintext_size)
            .field("ciphertext_size", &self.ciphertext_size)
            .field("mime", &self.mime)
            .field("file_name", &self.file_name)
            .field("duration_ms", &self.duration_ms)
            .finish()
    }
}

impl AttachmentDescriptor {
    /// Validates sizes, key material, MIME, and file name.
    pub fn validate(&self) -> Result<(), MessageBodyError> {
        if self.blob_id.iter().all(|byte| *byte == 0)
            || self.key.iter().all(|byte| *byte == 0)
            || self.plaintext_sha256.iter().all(|byte| *byte == 0)
        {
            return Err(MessageBodyError::Invalid);
        }
        if self.plaintext_size == 0 || self.plaintext_size > MAX_BLOB_BYTES {
            return Err(MessageBodyError::TooLarge);
        }
        if self.ciphertext_size != ciphertext_size(self.plaintext_size) {
            return Err(MessageBodyError::Invalid);
        }
        if self.mime.is_empty()
            || self.mime.len() > MAX_MIME_BYTES
            || !self.mime.is_ascii()
            || self.mime.chars().any(char::is_control)
            || !self.mime.contains('/')
        {
            return Err(MessageBodyError::InvalidMime);
        }
        if let Some(name) = &self.file_name
            && (name.is_empty()
                || name.chars().count() > MAX_FILE_NAME_SCALARS
                || name.chars().any(char::is_control))
        {
            return Err(MessageBodyError::InvalidFileName);
        }
        Ok(())
    }
}

/// A reply reference carried inside an encrypted message body.
///
/// The reference names the quoted author and carries a short preview. The
/// quoted message itself stays on each device; no lookup or plaintext leaves
/// the encrypted body.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ReplyRef {
    /// Syna ID of the quoted message's author.
    pub sender: [u8; 16],
    /// Short preview of the quoted message.
    pub preview: String,
}

impl ReplyRef {
    /// Constructs a validated reply reference.
    pub fn new(sender: [u8; 16], preview: &str) -> Result<Self, MessageBodyError> {
        let reply = Self {
            sender,
            preview: preview.to_owned(),
        };
        reply.validate()?;
        Ok(reply)
    }

    /// Validates the sender length (fixed at 16 bytes) and preview bounds.
    pub fn validate(&self) -> Result<(), MessageBodyError> {
        let scalars = self.preview.chars().count();
        if scalars == 0
            || scalars > MAX_REPLY_PREVIEW_SCALARS
            || self.preview.len() > MAX_REPLY_PREVIEW_BYTES
        {
            return Err(MessageBodyError::InvalidReply);
        }
        for character in self.preview.chars() {
            if character.is_control()
                || matches!(
                    character,
                    '\u{061c}'
                        | '\u{200e}'
                        | '\u{200f}'
                        | '\u{202a}'..='\u{202e}'
                        | '\u{2066}'..='\u{2069}'
                )
            {
                return Err(MessageBodyError::InvalidReply);
            }
        }
        Ok(())
    }
}

/// A canonical message body.
#[derive(Clone, Debug)]
pub struct MessageBody {
    /// Payload kind.
    pub kind: MessageKind,
    /// Text for text messages.
    pub text: Option<String>,
    /// Attachment for media/file messages.
    pub attachment: Option<AttachmentDescriptor>,
    /// Signed identity document for profile updates.
    pub profile: Option<Vec<u8>>,
    /// Optional disappearing-message lifetime in milliseconds.
    pub expires_in_ms: Option<u64>,
    /// Optional burn-after-reading lifetime in milliseconds.
    pub burn_after_read_ms: Option<u64>,
    /// Optional reply reference for text and attachment messages.
    pub reply: Option<ReplyRef>,
    /// Target message reference for reaction control messages.
    pub reaction_target: Option<String>,
    /// Emoji for reaction control messages; one of [`REACTION_EMOJIS`].
    pub reaction_emoji: Option<String>,
    /// Target message reference for edit control messages.
    pub edit_target: Option<String>,
    /// Replacement text for edit control messages.
    pub edit_text: Option<String>,
    /// Canonical [`GroupCheckpoint`] bytes for checkpoint control messages.
    pub checkpoint: Option<Vec<u8>>,
    /// Syna ID of the member that signed the checkpoint.
    pub checkpoint_signer: Option<[u8; 16]>,
    /// Ed25519 signature over the checkpoint document.
    pub checkpoint_signature: Option<[u8; crypto::ED25519_SIGNATURE_LEN]>,
}

/// Message-body errors.
#[derive(Debug, Error)]
pub enum MessageBodyError {
    /// CBOR failed.
    #[error("message body CBOR error: {0}")]
    Cbor(#[from] CborError),
    /// Unsupported body or kind version.
    #[error("unsupported message body version")]
    UnsupportedVersion,
    /// Unsupported kind.
    #[error("unsupported message kind")]
    UnsupportedKind,
    /// Fields did not match the kind.
    #[error("invalid message body fields")]
    Invalid,
    /// Text was empty or too long.
    #[error("invalid message text")]
    InvalidText,
    /// MIME was invalid.
    #[error("invalid MIME type")]
    InvalidMime,
    /// File name was invalid.
    #[error("invalid file name")]
    InvalidFileName,
    /// Attachment size was invalid.
    #[error("invalid attachment size")]
    TooLarge,
    /// A profile document was invalid.
    #[error("invalid profile update")]
    InvalidProfile,
    /// A profile document is authentic but belongs to a different sender.
    #[error("profile update does not belong to the authenticated sender")]
    ProfileSenderMismatch,
    /// A reply reference was invalid or attached to a profile update.
    #[error("invalid reply reference")]
    InvalidReply,
    /// A reaction target or emoji was invalid.
    #[error("invalid reaction")]
    InvalidReaction,
    /// An edit target or replacement text was invalid.
    #[error("invalid edit")]
    InvalidEdit,
    /// A consistency checkpoint document was malformed or unverifiable.
    #[error("invalid consistency checkpoint")]
    InvalidCheckpoint,
    /// A checkpoint was signed by someone other than the authenticated sender.
    #[error("checkpoint does not belong to the authenticated sender")]
    CheckpointSenderMismatch,
}

impl MessageBody {
    /// Constructs a text message.
    pub fn text(text: &str) -> Result<Self, MessageBodyError> {
        if !text_within_limits(text) {
            return Err(MessageBodyError::InvalidText);
        }
        Ok(Self {
            kind: MessageKind::Text,
            text: Some(text.to_owned()),
            attachment: None,
            profile: None,
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: None,
            reaction_emoji: None,
            edit_target: None,
            edit_text: None,
            checkpoint: None,
            checkpoint_signer: None,
            checkpoint_signature: None,
        })
    }

    /// Constructs an attachment message.
    pub fn attachment(
        kind: MessageKind,
        attachment: AttachmentDescriptor,
    ) -> Result<Self, MessageBodyError> {
        if kind == MessageKind::Text {
            return Err(MessageBodyError::Invalid);
        }
        attachment.validate()?;
        if kind == MessageKind::Voice {
            match attachment.duration_ms {
                Some(duration) if (1..=300_000).contains(&duration) => {}
                _ => return Err(MessageBodyError::Invalid),
            }
        } else if attachment.duration_ms.is_some() {
            return Err(MessageBodyError::Invalid);
        }
        Ok(Self {
            kind,
            text: None,
            attachment: Some(attachment),
            profile: None,
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: None,
            reaction_emoji: None,
            edit_target: None,
            edit_text: None,
            checkpoint: None,
            checkpoint_signer: None,
            checkpoint_signature: None,
        })
    }

    /// Constructs a signed profile update.
    pub fn profile(identity_doc: Vec<u8>) -> Result<Self, MessageBodyError> {
        let document =
            IdentityDoc::from_bytes(&identity_doc).map_err(|_| MessageBodyError::InvalidProfile)?;
        document
            .verify()
            .map_err(|_| MessageBodyError::InvalidProfile)?;
        Ok(Self {
            kind: MessageKind::Profile,
            text: None,
            attachment: None,
            profile: Some(identity_doc),
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: None,
            reaction_emoji: None,
            edit_target: None,
            edit_text: None,
            checkpoint: None,
            checkpoint_signer: None,
            checkpoint_signature: None,
        })
    }

    /// Constructs an encrypted emoji reaction control message.
    ///
    /// `target` is the stable message reference (`protocolId` for 1:1 chats and
    /// `mls:<groupIdHex>:<seq>` for MLS groups). `emoji` must be one of
    /// [`REACTION_EMOJIS`].
    pub fn reaction(target: &str, emoji: &str) -> Result<Self, MessageBodyError> {
        let body = Self {
            kind: MessageKind::Reaction,
            text: None,
            attachment: None,
            profile: None,
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: Some(target.to_owned()),
            reaction_emoji: Some(emoji.to_owned()),
            edit_target: None,
            edit_text: None,
            checkpoint: None,
            checkpoint_signer: None,
            checkpoint_signature: None,
        };
        body.validate()?;
        Ok(body)
    }

    /// Constructs an encrypted text-edit control message.
    ///
    /// `target` uses the same stable reference scheme as reactions (`protocolId`
    /// for 1:1 chats and `mls:<groupIdHex>:<seq>` for MLS groups). `text` is the
    /// replacement text and uses the normal text-body limits. Editing only
    /// applies to text messages, so no attachment, reply, expiry, or burn fields
    /// are permitted.
    pub fn edit(target: &str, text: &str) -> Result<Self, MessageBodyError> {
        let body = Self {
            kind: MessageKind::Edit,
            text: None,
            attachment: None,
            profile: None,
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: None,
            reaction_emoji: None,
            edit_target: Some(target.to_owned()),
            edit_text: Some(text.to_owned()),
            checkpoint: None,
            checkpoint_signer: None,
            checkpoint_signature: None,
        };
        body.validate()?;
        Ok(body)
    }

    /// Constructs a signed group consistency checkpoint control message.
    ///
    /// The checkpoint is group-scoped and signed by `identity`; the embedded
    /// signer is the identity's Syna ID so a receiver can resolve the right
    /// identity document or prekey bundle. Receivers MUST decode with
    /// [`MessageBody::from_bytes_for_sender`] and then call
    /// [`MessageBody::verify_checkpoint`] against the authenticated sender.
    pub fn checkpoint(
        checkpoint: &GroupCheckpoint,
        identity: &crate::identity::Identity,
    ) -> Result<Self, MessageBodyError> {
        let (signature, signer) = checkpoint
            .sign(identity)
            .map_err(|_| MessageBodyError::InvalidCheckpoint)?;
        let body = Self {
            kind: MessageKind::Checkpoint,
            text: None,
            attachment: None,
            profile: None,
            expires_in_ms: None,
            burn_after_read_ms: None,
            reply: None,
            reaction_target: None,
            reaction_emoji: None,
            edit_target: None,
            edit_text: None,
            checkpoint: Some(
                checkpoint
                    .to_bytes()
                    .map_err(|_| MessageBodyError::InvalidCheckpoint)?,
            ),
            checkpoint_signer: Some(*signer.as_bytes()),
            checkpoint_signature: Some(signature),
        };
        body.validate()?;
        Ok(body)
    }

    /// Verifies a checkpoint control body against the authenticated sender and
    /// the signer's Ed25519 public key.
    ///
    /// The envelope or MLS layer authenticates `expected_sender`; this method
    /// additionally checks the embedded signer and the signature so the relay's
    /// labels are never trusted. Group binding is the caller's comparison: a
    /// checkpoint for another group is [`GroupCheckpoint::compare`] `Diverged`,
    /// not a signature failure.
    pub fn verify_checkpoint(
        &self,
        expected_sender: SynaId,
        signing_public: &[u8; crypto::ED25519_PUBLIC_LEN],
    ) -> Result<GroupCheckpoint, MessageBodyError> {
        if self.kind != MessageKind::Checkpoint {
            return Err(MessageBodyError::InvalidCheckpoint);
        }
        let signer = self
            .checkpoint_signer
            .ok_or(MessageBodyError::InvalidCheckpoint)?;
        if SynaId::from_bytes(signer) != expected_sender {
            return Err(MessageBodyError::CheckpointSenderMismatch);
        }
        let checkpoint = GroupCheckpoint::from_bytes(
            self.checkpoint
                .as_deref()
                .ok_or(MessageBodyError::InvalidCheckpoint)?,
        )
        .map_err(|_| MessageBodyError::InvalidCheckpoint)?;
        let signature = self
            .checkpoint_signature
            .ok_or(MessageBodyError::InvalidCheckpoint)?;
        checkpoint
            .verify(signing_public, &signature)
            .map_err(|_| MessageBodyError::InvalidCheckpoint)?;
        Ok(checkpoint)
    }

    /// Applies or clears a disappearing-message lifetime.
    pub fn with_expiry(mut self, expires_in_ms: Option<u64>) -> Result<Self, MessageBodyError> {
        if matches!(
            self.kind,
            MessageKind::Profile
                | MessageKind::Reaction
                | MessageKind::Edit
                | MessageKind::Checkpoint
        ) && expires_in_ms.is_some()
        {
            return Err(MessageBodyError::Invalid);
        }
        if expires_in_ms.is_some() && self.burn_after_read_ms.is_some() {
            return Err(MessageBodyError::Invalid);
        }
        self.expires_in_ms = expires_in_ms;
        self.validate()?;
        Ok(self)
    }

    /// Applies or clears a burn-after-reading lifetime.
    pub fn with_burn_after_read(
        mut self,
        burn_after_read_ms: Option<u64>,
    ) -> Result<Self, MessageBodyError> {
        if matches!(
            self.kind,
            MessageKind::Profile
                | MessageKind::Reaction
                | MessageKind::Edit
                | MessageKind::Checkpoint
        ) && burn_after_read_ms.is_some()
        {
            return Err(MessageBodyError::Invalid);
        }
        if burn_after_read_ms.is_some() && self.expires_in_ms.is_some() {
            return Err(MessageBodyError::Invalid);
        }
        self.burn_after_read_ms = burn_after_read_ms;
        self.validate()?;
        Ok(self)
    }

    /// Applies or clears a reply reference.
    pub fn with_reply(mut self, reply: Option<ReplyRef>) -> Result<Self, MessageBodyError> {
        if matches!(
            self.kind,
            MessageKind::Profile
                | MessageKind::Reaction
                | MessageKind::Edit
                | MessageKind::Checkpoint
        ) && reply.is_some()
        {
            return Err(MessageBodyError::InvalidReply);
        }
        if let Some(reference) = &reply {
            reference.validate()?;
        }
        self.reply = reply;
        self.validate()?;
        Ok(self)
    }

    /// Encodes the body to canonical CBOR.
    pub fn to_bytes(&self) -> Result<Vec<u8>, MessageBodyError> {
        self.validate()?;
        let attachment = match &self.attachment {
            None => Value::Null,
            Some(attachment) => cbor::map(vec![
                (1, cbor::bytes(&attachment.blob_id)),
                (2, cbor::bytes(&attachment.key)),
                (3, cbor::bytes(&attachment.nonce_prefix)),
                (4, cbor::uint(attachment.plaintext_size)),
                (5, cbor::uint(attachment.ciphertext_size)),
                (6, cbor::bytes(&attachment.plaintext_sha256)),
                (7, cbor::text(&attachment.mime)),
                (
                    8,
                    attachment
                        .file_name
                        .as_ref()
                        .map_or(Value::Null, |name| cbor::text(name)),
                ),
                (9, attachment.duration_ms.map_or(Value::Null, cbor::uint)),
            ])?,
        };
        let mut entries = vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(self.kind.as_u64())),
            (
                3,
                self.text
                    .as_ref()
                    .map_or(Value::Null, |text| cbor::text(text)),
            ),
            (4, attachment),
            (
                5,
                self.profile
                    .as_ref()
                    .map_or(Value::Null, |doc| cbor::bytes(doc)),
            ),
        ];
        if let Some(expires_in_ms) = self.expires_in_ms {
            entries.push((6, cbor::uint(expires_in_ms)));
        }
        if let Some(burn_after_read_ms) = self.burn_after_read_ms {
            entries.push((7, cbor::uint(burn_after_read_ms)));
        }
        if let Some(reply) = &self.reply {
            entries.push((
                8,
                cbor::map(vec![
                    (1, cbor::bytes(&reply.sender)),
                    (2, cbor::text(&reply.preview)),
                ])?,
            ));
        }
        if let Some(target) = &self.reaction_target {
            entries.push((9, cbor::text(target)));
        }
        if let Some(emoji) = &self.reaction_emoji {
            entries.push((10, cbor::text(emoji)));
        }
        if let Some(target) = &self.edit_target {
            entries.push((11, cbor::text(target)));
        }
        if let Some(text) = &self.edit_text {
            entries.push((12, cbor::text(text)));
        }
        if let Some(checkpoint) = &self.checkpoint {
            entries.push((13, cbor::bytes(checkpoint)));
        }
        if let Some(signer) = &self.checkpoint_signer {
            entries.push((14, cbor::bytes(signer)));
        }
        if let Some(signature) = &self.checkpoint_signature {
            entries.push((15, cbor::bytes(signature)));
        }
        let mut value = cbor::map(entries)?;
        let encoded = cbor::encode(&value);
        // The attachment key is secret; wipe the CBOR value's copy even when
        // encoding fails.
        cbor::zeroize_value(&mut value);
        Ok(encoded?)
    }

    /// Decodes a canonical message body.
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, MessageBodyError> {
        if bytes.len() > MAX_MESSAGE_BODY_BYTES {
            return Err(MessageBodyError::TooLarge);
        }
        let mut value = cbor::decode(bytes)?;
        let decoded = Self::from_value(&value);
        // The decoded value owns a copy of any attachment key. The returned
        // descriptor owns a separate copy that is zeroized on drop.
        cbor::zeroize_value(&mut value);
        decoded
    }

    /// Decodes a message body and binds profile updates to the authenticated
    /// envelope sender.
    ///
    /// A `profile` body carries a self-signed identity document. Without this
    /// binding, any sender could forward another user's valid document as its
    /// own profile update. When the body is a profile update, the embedded
    /// document's Syna ID must equal `expected_sender`; other body kinds are
    /// returned unchanged.
    pub fn from_bytes_for_sender(
        bytes: &[u8],
        expected_sender: SynaId,
    ) -> Result<Self, MessageBodyError> {
        let body = Self::from_bytes(bytes)?;
        if body.kind == MessageKind::Profile {
            let document = body
                .profile
                .as_ref()
                .ok_or(MessageBodyError::InvalidProfile)?;
            let document =
                IdentityDoc::from_bytes(document).map_err(|_| MessageBodyError::InvalidProfile)?;
            if document.syna_id() != expected_sender {
                return Err(MessageBodyError::ProfileSenderMismatch);
            }
        }
        if body.kind == MessageKind::Checkpoint {
            let signer = body
                .checkpoint_signer
                .ok_or(MessageBodyError::InvalidCheckpoint)?;
            if SynaId::from_bytes(signer) != expected_sender {
                return Err(MessageBodyError::CheckpointSenderMismatch);
            }
        }
        Ok(body)
    }

    /// Decodes a message body from a CBOR value.
    pub fn from_value(value: &Value) -> Result<Self, MessageBodyError> {
        if cbor::require_uint(value, 1)? != MESSAGE_BODY_VERSION {
            return Err(MessageBodyError::UnsupportedVersion);
        }
        let kind = MessageKind::from_u64(cbor::require_uint(value, 2)?)?;
        cbor::require_allowed_keys(value, allowed_body_keys(kind))?;
        let text = cbor::optional_text(value, 3)?.map(str::to_owned);
        let attachment = match cbor::get(value, 4) {
            None | Some(Value::Null) => None,
            Some(entry) => {
                cbor::require_allowed_keys(entry, ATTACHMENT_KEYS)?;
                Some(AttachmentDescriptor {
                    blob_id: cbor::require_bytes(entry, 1)?
                        .try_into()
                        .map_err(|_| MessageBodyError::Invalid)?,
                    key: cbor::require_bytes(entry, 2)?
                        .try_into()
                        .map_err(|_| MessageBodyError::Invalid)?,
                    nonce_prefix: cbor::require_bytes(entry, 3)?
                        .try_into()
                        .map_err(|_| MessageBodyError::Invalid)?,
                    plaintext_size: cbor::require_uint(entry, 4)?,
                    ciphertext_size: cbor::require_uint(entry, 5)?,
                    plaintext_sha256: cbor::require_bytes(entry, 6)?
                        .try_into()
                        .map_err(|_| MessageBodyError::Invalid)?,
                    mime: cbor::require_text(entry, 7)?.to_owned(),
                    file_name: cbor::optional_text(entry, 8)?.map(str::to_owned),
                    duration_ms: match cbor::get(entry, 9) {
                        None | Some(Value::Null) => None,
                        Some(field) => Some(cbor::integer(field).ok_or(MessageBodyError::Invalid)?),
                    },
                })
            }
        };
        let profile = match cbor::get(value, 5) {
            None | Some(Value::Null) => None,
            Some(Value::Bytes(bytes)) => Some(bytes.clone()),
            Some(_) => return Err(MessageBodyError::Invalid),
        };
        let expires_in_ms = match cbor::get(value, 6) {
            None | Some(Value::Null) => None,
            Some(field) => Some(cbor::integer(field).ok_or(MessageBodyError::Invalid)?),
        };
        let burn_after_read_ms = match cbor::get(value, 7) {
            None | Some(Value::Null) => None,
            Some(field) => Some(cbor::integer(field).ok_or(MessageBodyError::Invalid)?),
        };
        let reply = match cbor::get(value, 8) {
            None | Some(Value::Null) => None,
            Some(entry) => {
                cbor::require_allowed_keys(entry, REPLY_KEYS)?;
                Some(ReplyRef {
                    sender: cbor::require_bytes(entry, 1)?
                        .try_into()
                        .map_err(|_| MessageBodyError::Invalid)?,
                    preview: cbor::require_text(entry, 2)?.to_owned(),
                })
            }
        };
        let reaction_target = cbor::optional_text(value, 9)?.map(str::to_owned);
        let reaction_emoji = cbor::optional_text(value, 10)?.map(str::to_owned);
        let edit_target = cbor::optional_text(value, 11)?.map(str::to_owned);
        let edit_text = cbor::optional_text(value, 12)?.map(str::to_owned);
        let checkpoint = match cbor::get(value, 13) {
            None | Some(Value::Null) => None,
            Some(Value::Bytes(bytes)) => Some(bytes.clone()),
            Some(_) => return Err(MessageBodyError::InvalidCheckpoint),
        };
        let checkpoint_signer = match cbor::get(value, 14) {
            None | Some(Value::Null) => None,
            Some(Value::Bytes(bytes)) => Some(
                bytes
                    .as_slice()
                    .try_into()
                    .map_err(|_| MessageBodyError::InvalidCheckpoint)?,
            ),
            Some(_) => return Err(MessageBodyError::InvalidCheckpoint),
        };
        let checkpoint_signature = match cbor::get(value, 15) {
            None | Some(Value::Null) => None,
            Some(Value::Bytes(bytes)) => Some(
                bytes
                    .as_slice()
                    .try_into()
                    .map_err(|_| MessageBodyError::InvalidCheckpoint)?,
            ),
            Some(_) => return Err(MessageBodyError::InvalidCheckpoint),
        };
        let body = Self {
            kind,
            text,
            attachment,
            profile,
            expires_in_ms,
            burn_after_read_ms,
            reply,
            reaction_target,
            reaction_emoji,
            edit_target,
            edit_text,
            checkpoint,
            checkpoint_signer,
            checkpoint_signature,
        };
        body.validate()?;
        Ok(body)
    }

    /// Validates kind/text/attachment combinations.
    pub fn validate(&self) -> Result<(), MessageBodyError> {
        if let Some(expires_in_ms) = self.expires_in_ms {
            if !(1..=MAX_DISAPPEARING_MS).contains(&expires_in_ms) {
                return Err(MessageBodyError::Invalid);
            }
            if self.kind == MessageKind::Profile {
                return Err(MessageBodyError::Invalid);
            }
        }
        if let Some(burn_after_read_ms) = self.burn_after_read_ms {
            if !BURN_AFTER_READ_ALLOWED_MS.contains(&burn_after_read_ms) {
                return Err(MessageBodyError::Invalid);
            }
            if self.kind == MessageKind::Profile || self.expires_in_ms.is_some() {
                return Err(MessageBodyError::Invalid);
            }
        }
        if let Some(reply) = &self.reply {
            if matches!(
                self.kind,
                MessageKind::Profile | MessageKind::Reaction | MessageKind::Edit
            ) {
                return Err(MessageBodyError::InvalidReply);
            }
            reply.validate()?;
        }
        if self.kind != MessageKind::Reaction
            && (self.reaction_target.is_some() || self.reaction_emoji.is_some())
        {
            return Err(MessageBodyError::InvalidReaction);
        }
        if self.kind != MessageKind::Edit
            && (self.edit_target.is_some() || self.edit_text.is_some())
        {
            return Err(MessageBodyError::InvalidEdit);
        }
        if self.kind != MessageKind::Checkpoint
            && (self.checkpoint.is_some()
                || self.checkpoint_signer.is_some()
                || self.checkpoint_signature.is_some())
        {
            return Err(MessageBodyError::InvalidCheckpoint);
        }
        match self.kind {
            MessageKind::Text => {
                if self.attachment.is_some() || self.profile.is_some() {
                    return Err(MessageBodyError::Invalid);
                }
                let text = self.text.as_deref().ok_or(MessageBodyError::InvalidText)?;
                if !text_within_limits(text) {
                    return Err(MessageBodyError::InvalidText);
                }
            }
            MessageKind::Image | MessageKind::File | MessageKind::Voice => {
                if self.text.is_some() || self.profile.is_some() {
                    return Err(MessageBodyError::Invalid);
                }
                let attachment = self.attachment.as_ref().ok_or(MessageBodyError::Invalid)?;
                attachment.validate()?;
                if self.kind == MessageKind::Voice
                    && !matches!(attachment.duration_ms, Some(1..=300_000))
                {
                    return Err(MessageBodyError::Invalid);
                }
            }
            MessageKind::Profile => {
                if self.text.is_some() || self.attachment.is_some() {
                    return Err(MessageBodyError::Invalid);
                }
                let doc = self
                    .profile
                    .as_ref()
                    .ok_or(MessageBodyError::InvalidProfile)?;
                let document =
                    IdentityDoc::from_bytes(doc).map_err(|_| MessageBodyError::InvalidProfile)?;
                document
                    .verify()
                    .map_err(|_| MessageBodyError::InvalidProfile)?;
            }
            MessageKind::Reaction => {
                if self.text.is_some()
                    || self.attachment.is_some()
                    || self.profile.is_some()
                    || self.expires_in_ms.is_some()
                    || self.burn_after_read_ms.is_some()
                    || self.reply.is_some()
                {
                    return Err(MessageBodyError::InvalidReaction);
                }
                let target = self
                    .reaction_target
                    .as_deref()
                    .ok_or(MessageBodyError::InvalidReaction)?;
                if !valid_control_target(target, MAX_REACTION_TARGET_BYTES) {
                    return Err(MessageBodyError::InvalidReaction);
                }
                let emoji = self
                    .reaction_emoji
                    .as_deref()
                    .ok_or(MessageBodyError::InvalidReaction)?;
                if emoji.len() > MAX_REACTION_EMOJI_BYTES || !REACTION_EMOJIS.contains(&emoji) {
                    return Err(MessageBodyError::InvalidReaction);
                }
            }
            MessageKind::Edit => {
                if self.text.is_some()
                    || self.attachment.is_some()
                    || self.profile.is_some()
                    || self.expires_in_ms.is_some()
                    || self.burn_after_read_ms.is_some()
                    || self.reply.is_some()
                    || self.reaction_target.is_some()
                    || self.reaction_emoji.is_some()
                {
                    return Err(MessageBodyError::InvalidEdit);
                }
                let target = self
                    .edit_target
                    .as_deref()
                    .ok_or(MessageBodyError::InvalidEdit)?;
                if !valid_control_target(target, MAX_EDIT_TARGET_BYTES) {
                    return Err(MessageBodyError::InvalidEdit);
                }
                let text = self
                    .edit_text
                    .as_deref()
                    .ok_or(MessageBodyError::InvalidEdit)?;
                if !text_within_limits(text) {
                    return Err(MessageBodyError::InvalidEdit);
                }
            }
            MessageKind::Checkpoint => {
                if self.text.is_some()
                    || self.attachment.is_some()
                    || self.profile.is_some()
                    || self.expires_in_ms.is_some()
                    || self.burn_after_read_ms.is_some()
                    || self.reply.is_some()
                    || self.reaction_target.is_some()
                    || self.reaction_emoji.is_some()
                    || self.edit_target.is_some()
                    || self.edit_text.is_some()
                {
                    return Err(MessageBodyError::InvalidCheckpoint);
                }
                let bytes = self
                    .checkpoint
                    .as_deref()
                    .ok_or(MessageBodyError::InvalidCheckpoint)?;
                if bytes.is_empty() || bytes.len() > MAX_CHECKPOINT_BYTES {
                    return Err(MessageBodyError::InvalidCheckpoint);
                }
                GroupCheckpoint::from_bytes(bytes)
                    .map_err(|_| MessageBodyError::InvalidCheckpoint)?;
                if self.checkpoint_signer.is_none() || self.checkpoint_signature.is_none() {
                    return Err(MessageBodyError::InvalidCheckpoint);
                }
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::blob::encrypt;

    fn descriptor() -> AttachmentDescriptor {
        let encrypted = encrypt(b"attachment").unwrap();
        AttachmentDescriptor {
            blob_id: [4_u8; 16],
            key: encrypted.key,
            nonce_prefix: encrypted.nonce_prefix,
            plaintext_size: encrypted.plaintext_size,
            ciphertext_size: encrypted.ciphertext.len() as u64,
            plaintext_sha256: encrypted.plaintext_sha256,
            mime: "image/jpeg".to_owned(),
            file_name: Some("photo.jpg".to_owned()),
            duration_ms: None,
        }
    }

    #[test]
    fn text_round_trip() {
        let body = MessageBody::text("hello").unwrap();
        let bytes = body.to_bytes().unwrap();
        let decoded = MessageBody::from_bytes(&bytes).unwrap();
        assert_eq!(decoded.kind, MessageKind::Text);
        assert_eq!(decoded.text.as_deref(), Some("hello"));
        assert!(decoded.attachment.is_none());
    }

    #[test]
    fn attachment_round_trip() {
        let body = MessageBody::attachment(MessageKind::Image, descriptor()).unwrap();
        let bytes = body.to_bytes().unwrap();
        let decoded = MessageBody::from_bytes(&bytes).unwrap();
        assert_eq!(decoded.kind, MessageKind::Image);
        assert_eq!(decoded.attachment.as_ref().unwrap().blob_id, [4_u8; 16]);
        assert_eq!(
            decoded.attachment.as_ref().unwrap().file_name.as_deref(),
            Some("photo.jpg")
        );
    }

    #[test]
    fn text_and_attachment_reply_round_trip() {
        let reply = ReplyRef::new([7_u8; 16], "quoted text").unwrap();
        let body = MessageBody::text("hello")
            .unwrap()
            .with_reply(Some(reply.clone()))
            .unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.reply.as_ref(), Some(&reply));

        let body = MessageBody::attachment(MessageKind::Image, descriptor())
            .unwrap()
            .with_reply(Some(ReplyRef::new([9_u8; 16], "Photo").unwrap()))
            .unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.reply.as_ref().unwrap().sender, [9_u8; 16]);
        assert_eq!(decoded.reply.as_ref().unwrap().preview.as_str(), "Photo");
    }

    #[test]
    fn reply_rejects_missing_oversized_and_control_previews() {
        assert!(ReplyRef::new([7_u8; 16], "").is_err());
        assert!(ReplyRef::new([7_u8; 16], &"a".repeat(MAX_REPLY_PREVIEW_SCALARS + 1)).is_err());
        assert!(ReplyRef::new([7_u8; 16], &"é".repeat(MAX_REPLY_PREVIEW_BYTES / 2 + 1)).is_err());
        assert!(ReplyRef::new([7_u8; 16], "bad\npreview").is_err());
        assert!(ReplyRef::new([7_u8; 16], "bad\u{202e}preview").is_err());
        assert!(ReplyRef::new([7_u8; 16], "ok").is_ok());
        assert!(ReplyRef::new([7_u8; 16], &"é".repeat(MAX_REPLY_PREVIEW_SCALARS)).is_ok());
    }

    #[test]
    fn reply_rejects_wrong_sender_length_and_profile() {
        use crate::identity::Identity;

        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("hello")),
            (4, Value::Null),
            (5, Value::Null),
            (
                8,
                cbor::map(vec![
                    (1, cbor::bytes(&[7_u8; 15])),
                    (2, cbor::text("quote")),
                ])
                .unwrap(),
            ),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&value).is_err());

        let missing_preview = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("hello")),
            (4, Value::Null),
            (5, Value::Null),
            (8, cbor::map(vec![(1, cbor::bytes(&[7_u8; 16]))]).unwrap()),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&missing_preview).is_err());

        let identity = Identity::generate().unwrap();
        let document = identity
            .document("Mei", None, 3, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let profile = MessageBody::profile(document.clone()).unwrap();
        assert!(
            profile
                .clone()
                .with_reply(Some(ReplyRef::new([7_u8; 16], "quote").unwrap()))
                .is_err()
        );
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Profile.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, cbor::bytes(&document)),
            (
                8,
                cbor::map(vec![
                    (1, cbor::bytes(&[7_u8; 16])),
                    (2, cbor::text("quote")),
                ])
                .unwrap(),
            ),
        ])
        .unwrap();
        assert!(matches!(
            MessageBody::from_value(&value),
            Err(MessageBodyError::Cbor(CborError::UnknownField))
        ));
    }

    #[test]
    fn legacy_body_without_reply_decodes_none() {
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("legacy")),
            (4, Value::Null),
            (5, Value::Null),
        ])
        .unwrap();
        let decoded = MessageBody::from_bytes(&cbor::encode(&value).unwrap()).unwrap();
        assert!(decoded.reply.is_none());
        let reencoded = cbor::decode(&decoded.to_bytes().unwrap()).unwrap();
        assert!(cbor::get(&reencoded, 8).is_none());
    }

    #[test]
    fn profile_round_trip() {
        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let document = identity
            .document("Mei", None, 3, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let body = MessageBody::profile(document.clone()).unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.kind, MessageKind::Profile);
        assert_eq!(decoded.profile.as_deref(), Some(document.as_slice()));
    }

    #[test]
    fn profile_update_is_bound_to_the_authenticated_sender() {
        use crate::identity::Identity;

        let alice = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let document = alice
            .document("Alice", None, 1, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let body = MessageBody::profile(document).unwrap().to_bytes().unwrap();

        MessageBody::from_bytes_for_sender(&body, alice.syna_id())
            .expect("the author's own profile update verifies");
        assert!(matches!(
            MessageBody::from_bytes_for_sender(&body, bob.syna_id()),
            Err(MessageBodyError::ProfileSenderMismatch)
        ));

        let text = MessageBody::text("hello").unwrap().to_bytes().unwrap();
        MessageBody::from_bytes_for_sender(&text, bob.syna_id())
            .expect("non-profile bodies do not carry a sender-bound document");
    }

    #[test]
    fn disappearing_expiry_round_trip_and_bounds() {
        let body = MessageBody::text("secret")
            .unwrap()
            .with_expiry(Some(60 * 60 * 1_000))
            .unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.expires_in_ms, Some(3_600_000));
        assert!(
            MessageBody::text("x")
                .unwrap()
                .with_expiry(Some(0))
                .is_err()
        );
        assert!(
            MessageBody::text("x")
                .unwrap()
                .with_expiry(Some(MAX_DISAPPEARING_MS + 1))
                .is_err()
        );
        assert!(
            MessageBody::attachment(MessageKind::Image, descriptor())
                .unwrap()
                .with_expiry(Some(1_000))
                .is_ok()
        );
    }

    #[test]
    fn burn_after_read_round_trips_text_and_attachment() {
        for burn_ms in BURN_AFTER_READ_ALLOWED_MS {
            let body = MessageBody::text("secret")
                .unwrap()
                .with_burn_after_read(Some(burn_ms))
                .unwrap();
            let encoded = body.to_bytes().unwrap();
            let decoded = MessageBody::from_bytes(&encoded).unwrap();
            assert_eq!(decoded.burn_after_read_ms, Some(burn_ms));
            assert_eq!(decoded.expires_in_ms, None);
            let value = cbor::decode(&encoded).unwrap();
            assert_eq!(cbor::require_uint(&value, 7).unwrap(), burn_ms);

            let body = MessageBody::attachment(MessageKind::Image, descriptor())
                .unwrap()
                .with_burn_after_read(Some(burn_ms))
                .unwrap();
            let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
            assert_eq!(decoded.kind, MessageKind::Image);
            assert_eq!(decoded.burn_after_read_ms, Some(burn_ms));
            assert_eq!(decoded.expires_in_ms, None);
        }
    }

    #[test]
    fn burn_after_read_rejects_invalid_values() {
        for burn_ms in [0, 1_000, 7_999, 8_001, 120_001, u64::MAX] {
            assert!(
                MessageBody::text("x")
                    .unwrap()
                    .with_burn_after_read(Some(burn_ms))
                    .is_err()
            );
        }
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("x")),
            (4, Value::Null),
            (5, Value::Null),
            (7, cbor::uint(9_000)),
        ])
        .unwrap();
        assert!(matches!(
            MessageBody::from_value(&value),
            Err(MessageBodyError::Invalid)
        ));
    }

    #[test]
    fn burn_after_read_rejects_ttl_and_profile() {
        let ttl = MessageBody::text("x")
            .unwrap()
            .with_expiry(Some(60_000))
            .unwrap();
        assert!(ttl.clone().with_burn_after_read(Some(8_000)).is_err());
        let burn = MessageBody::text("x")
            .unwrap()
            .with_burn_after_read(Some(8_000))
            .unwrap();
        assert!(burn.clone().with_expiry(Some(60_000)).is_err());
        assert!(burn.with_expiry(None).is_ok());

        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("x")),
            (4, Value::Null),
            (5, Value::Null),
            (6, cbor::uint(60_000)),
            (7, cbor::uint(8_000)),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&value).is_err());

        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let document = identity
            .document("Mei", None, 3, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let profile = MessageBody::profile(document.clone()).unwrap();
        assert!(profile.clone().with_burn_after_read(Some(8_000)).is_err());
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Profile.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, cbor::bytes(&document)),
            (7, cbor::uint(8_000)),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&value).is_err());
    }

    #[test]
    fn legacy_body_without_burn_key_decodes_none() {
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("legacy")),
            (4, Value::Null),
            (5, Value::Null),
        ])
        .unwrap();
        let bytes = cbor::encode(&value).unwrap();
        let decoded = MessageBody::from_bytes(&bytes).unwrap();
        assert_eq!(decoded.burn_after_read_ms, None);
        assert_eq!(decoded.expires_in_ms, None);
        let reencoded = cbor::decode(&decoded.to_bytes().unwrap()).unwrap();
        assert!(cbor::get(&reencoded, 7).is_none());
    }

    #[test]
    fn invalid_combinations_rejected() {
        assert!(MessageBody::text("").is_err());
        assert!(MessageBody::attachment(MessageKind::Text, descriptor()).is_err());
        let mut bad = descriptor();
        bad.ciphertext_size += 1;
        assert!(MessageBody::attachment(MessageKind::File, bad).is_err());
        let mut voice = descriptor();
        voice.duration_ms = Some(10);
        assert!(MessageBody::attachment(MessageKind::Voice, voice).is_ok());
        let mut voice = descriptor();
        voice.duration_ms = None;
        assert!(MessageBody::attachment(MessageKind::Voice, voice).is_err());
    }

    #[test]
    fn reaction_round_trip_and_wire_fields() {
        let target = format!("mls:{}:42", "ab".repeat(16));
        let body = MessageBody::reaction(&target, "❤️").unwrap();
        assert_eq!(body.kind, MessageKind::Reaction);
        let encoded = body.to_bytes().unwrap();
        let decoded = MessageBody::from_bytes(&encoded).unwrap();
        assert_eq!(decoded.kind, MessageKind::Reaction);
        assert_eq!(decoded.reaction_target.as_deref(), Some(target.as_str()));
        assert_eq!(decoded.reaction_emoji.as_deref(), Some("❤️"));
        assert!(decoded.text.is_none());
        assert!(decoded.attachment.is_none());
        assert!(decoded.reply.is_none());

        let value = cbor::decode(&encoded).unwrap();
        assert_eq!(cbor::require_text(&value, 9).unwrap(), target);
        assert_eq!(cbor::require_text(&value, 10).unwrap(), "❤️");
        assert_eq!(cbor::require_uint(&value, 2).unwrap(), 5);

        let protocol_id = "12".repeat(16);
        let body = MessageBody::reaction(&protocol_id, "👍").unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(
            decoded.reaction_target.as_deref(),
            Some(protocol_id.as_str())
        );
        assert_eq!(decoded.reaction_emoji.as_deref(), Some("👍"));
    }

    #[test]
    fn reaction_target_bounds_and_shape() {
        let longest = "a".repeat(MAX_REACTION_TARGET_BYTES);
        assert!(MessageBody::reaction(&longest, "🎉").is_ok());
        assert!(MessageBody::reaction("", "🎉").is_err());
        assert!(MessageBody::reaction(&"a".repeat(MAX_REACTION_TARGET_BYTES + 1), "🎉").is_err());
        assert!(MessageBody::reaction("has space", "🎉").is_err());
        assert!(MessageBody::reaction("line\nbreak", "🎉").is_err());
        assert!(MessageBody::reaction("émoji", "🎉").is_err());
        assert!(MessageBody::reaction("target\u{202e}", "🎉").is_err());
    }

    #[test]
    fn reaction_allow_list_is_enforced() {
        for emoji in REACTION_EMOJIS {
            assert!(emoji.len() <= MAX_REACTION_EMOJI_BYTES);
            assert!(MessageBody::reaction("12".repeat(16).as_str(), emoji).is_ok());
        }
        for emoji in ["", "😀", "❤", "heart", "👍🏽", "❤️❤️"] {
            assert!(MessageBody::reaction("12".repeat(16).as_str(), emoji).is_err());
        }
    }

    #[test]
    fn reaction_rejects_chat_fields() {
        let reaction = MessageBody::reaction("12".repeat(16).as_str(), "😂").unwrap();
        assert!(reaction.clone().with_expiry(Some(60_000)).is_err());
        assert!(reaction.clone().with_burn_after_read(Some(8_000)).is_err());
        assert!(
            reaction
                .clone()
                .with_reply(Some(ReplyRef::new([7_u8; 16], "quote").unwrap()))
                .is_err()
        );

        let mut with_text = reaction.clone();
        with_text.text = Some("hello".to_owned());
        assert!(with_text.validate().is_err());

        let mut with_attachment = reaction.clone();
        with_attachment.attachment = Some(descriptor());
        assert!(with_attachment.validate().is_err());

        let text = MessageBody::text("hello").unwrap();
        let mut smuggled = text;
        smuggled.reaction_target = Some("12".repeat(16));
        smuggled.reaction_emoji = Some("👍".to_owned());
        assert!(smuggled.validate().is_err());
    }

    #[test]
    fn reaction_decode_rejects_unknown_emoji_and_legacy_decodes() {
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Reaction.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, Value::Null),
            (9, cbor::text("mls:00112233445566778899aabbccddeeff:7")),
            (10, cbor::text("😀")),
        ])
        .unwrap();
        assert!(matches!(
            MessageBody::from_value(&value),
            Err(MessageBodyError::InvalidReaction)
        ));

        let legacy = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("legacy")),
            (4, Value::Null),
            (5, Value::Null),
        ])
        .unwrap();
        let decoded = MessageBody::from_bytes(&cbor::encode(&legacy).unwrap()).unwrap();
        assert!(decoded.reaction_target.is_none());
        assert!(decoded.reaction_emoji.is_none());
        let reencoded = cbor::decode(&decoded.to_bytes().unwrap()).unwrap();
        assert!(cbor::get(&reencoded, 9).is_none());
        assert!(cbor::get(&reencoded, 10).is_none());
    }

    #[test]
    fn edit_round_trip_and_wire_fields() {
        let target = format!("mls:{}:42", "ab".repeat(16));
        let body = MessageBody::edit(&target, "fixed typo").unwrap();
        assert_eq!(body.kind, MessageKind::Edit);
        let encoded = body.to_bytes().unwrap();
        let decoded = MessageBody::from_bytes(&encoded).unwrap();
        assert_eq!(decoded.kind, MessageKind::Edit);
        assert_eq!(decoded.edit_target.as_deref(), Some(target.as_str()));
        assert_eq!(decoded.edit_text.as_deref(), Some("fixed typo"));
        assert!(decoded.text.is_none());
        assert!(decoded.attachment.is_none());
        assert!(decoded.profile.is_none());
        assert!(decoded.reply.is_none());
        assert!(decoded.expires_in_ms.is_none());
        assert!(decoded.burn_after_read_ms.is_none());

        let value = cbor::decode(&encoded).unwrap();
        assert_eq!(cbor::require_uint(&value, 2).unwrap(), 6);
        assert_eq!(cbor::require_text(&value, 11).unwrap(), target);
        assert_eq!(cbor::require_text(&value, 12).unwrap(), "fixed typo");

        let protocol_id = "12".repeat(16);
        let body = MessageBody::edit(&protocol_id, "direct edit").unwrap();
        let decoded = MessageBody::from_bytes(&body.to_bytes().unwrap()).unwrap();
        assert_eq!(decoded.edit_target.as_deref(), Some(protocol_id.as_str()));
        assert_eq!(decoded.edit_text.as_deref(), Some("direct edit"));
    }

    #[test]
    fn edit_target_and_text_bounds() {
        let longest = "a".repeat(MAX_EDIT_TARGET_BYTES);
        assert!(MessageBody::edit(&longest, "x").is_ok());
        assert!(MessageBody::edit("", "x").is_err());
        assert!(MessageBody::edit(&"a".repeat(MAX_EDIT_TARGET_BYTES + 1), "x").is_err());
        assert!(MessageBody::edit("has space", "x").is_err());
        assert!(MessageBody::edit("line\nbreak", "x").is_err());
        assert!(MessageBody::edit("émoji", "x").is_err());
        assert!(MessageBody::edit("target\u{202e}", "x").is_err());

        assert!(MessageBody::edit("12".repeat(16).as_str(), "").is_err());
        let scalars = "a".repeat(MAX_TEXT_SCALARS);
        assert!(MessageBody::edit("12".repeat(16).as_str(), &scalars).is_ok());
        assert!(
            MessageBody::edit("12".repeat(16).as_str(), &"a".repeat(MAX_TEXT_SCALARS + 1)).is_err()
        );
        // 8,000 two-byte scalars is exactly the 16,000-byte limit.
        assert!(
            MessageBody::edit("12".repeat(16).as_str(), &"é".repeat(MAX_TEXT_BYTES / 2)).is_ok()
        );
        // 4,000 four-byte scalars is exactly the byte limit, and more fails.
        assert!(
            MessageBody::edit("12".repeat(16).as_str(), &"😀".repeat(MAX_TEXT_BYTES / 4)).is_ok()
        );
        assert!(
            MessageBody::edit(
                "12".repeat(16).as_str(),
                &"😀".repeat(MAX_TEXT_BYTES / 4 + 1)
            )
            .is_err()
        );
    }

    fn edit_value(target: &str, text: &str) -> Value {
        cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Edit.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, Value::Null),
            (11, cbor::text(target)),
            (12, cbor::text(text)),
        ])
        .unwrap()
    }

    #[test]
    fn edit_rejects_attachments_reply_ttl_and_burn() {
        let target = "12".repeat(16);
        let edit = MessageBody::edit(&target, "new text").unwrap();
        assert!(edit.clone().with_expiry(Some(60_000)).is_err());
        assert!(edit.clone().with_burn_after_read(Some(8_000)).is_err());
        assert!(
            edit.clone()
                .with_reply(Some(ReplyRef::new([7_u8; 16], "quote").unwrap()))
                .is_err()
        );

        let mut with_text = edit.clone();
        with_text.text = Some("smuggled".to_owned());
        assert!(with_text.validate().is_err());
        let mut with_attachment = edit.clone();
        with_attachment.attachment = Some(descriptor());
        assert!(with_attachment.validate().is_err());
        let mut with_profile = edit.clone();
        with_profile.profile = Some(vec![1, 2, 3]);
        assert!(with_profile.validate().is_err());
        let mut with_expiry = edit.clone();
        with_expiry.expires_in_ms = Some(60_000);
        assert!(matches!(
            with_expiry.validate(),
            Err(MessageBodyError::InvalidEdit)
        ));
        let mut with_burn = edit.clone();
        with_burn.burn_after_read_ms = Some(8_000);
        assert!(with_burn.validate().is_err());
        let mut with_reply = edit.clone();
        with_reply.reply = Some(ReplyRef::new([7_u8; 16], "quote").unwrap());
        assert!(matches!(
            with_reply.validate(),
            Err(MessageBodyError::InvalidReply)
        ));
        let mut with_reaction = edit;
        with_reaction.reaction_target = Some(target);
        with_reaction.reaction_emoji = Some("👍".to_owned());
        assert!(with_reaction.validate().is_err());

        let base = edit_value(&"12".repeat(16), "new text");
        let with_expiry = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Edit.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, Value::Null),
            (6, cbor::uint(60_000)),
            (11, cbor::text(&"12".repeat(16))),
            (12, cbor::text("new text")),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&with_expiry).is_err());
        let with_burn = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Edit.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, Value::Null),
            (7, cbor::uint(8_000)),
            (11, cbor::text(&"12".repeat(16))),
            (12, cbor::text("new text")),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&with_burn).is_err());
        let with_reply = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Edit.as_u64())),
            (3, Value::Null),
            (4, Value::Null),
            (5, Value::Null),
            (
                8,
                cbor::map(vec![
                    (1, cbor::bytes(&[7_u8; 16])),
                    (2, cbor::text("quote")),
                ])
                .unwrap(),
            ),
            (11, cbor::text(&"12".repeat(16))),
            (12, cbor::text("new text")),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&with_reply).is_err());
        let with_attachment = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Edit.as_u64())),
            (3, Value::Null),
            (4, cbor::map(vec![(1, cbor::bytes(&[4_u8; 16]))]).unwrap()),
            (5, Value::Null),
            (11, cbor::text(&"12".repeat(16))),
            (12, cbor::text("new text")),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&with_attachment).is_err());

        let mut missing_target = base.clone();
        if let Value::Map(entries) = &mut missing_target {
            entries.retain(|(key, _)| key != &Value::Integer(11.into()));
        }
        assert!(MessageBody::from_value(&missing_target).is_err());
        let mut missing_text = base;
        if let Value::Map(entries) = &mut missing_text {
            entries.retain(|(key, _)| key != &Value::Integer(12.into()));
        }
        assert!(MessageBody::from_value(&missing_text).is_err());
    }

    #[test]
    fn edit_fields_rejected_on_other_kinds_and_legacy_decodes_none() {
        let mut text = MessageBody::text("hello").unwrap();
        text.edit_target = Some("12".repeat(16));
        text.edit_text = Some("new".to_owned());
        assert!(matches!(
            text.validate(),
            Err(MessageBodyError::InvalidEdit)
        ));

        let legacy = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("legacy")),
            (4, Value::Null),
            (5, Value::Null),
        ])
        .unwrap();
        let decoded = MessageBody::from_bytes(&cbor::encode(&legacy).unwrap()).unwrap();
        assert!(decoded.edit_target.is_none());
        assert!(decoded.edit_text.is_none());
        let reencoded = cbor::decode(&decoded.to_bytes().unwrap()).unwrap();
        assert!(cbor::get(&reencoded, 11).is_none());
        assert!(cbor::get(&reencoded, 12).is_none());
    }

    #[test]
    fn unknown_kind_rejected() {
        let value = cbor::map(vec![
            (1, cbor::uint(1)),
            (2, cbor::uint(9)),
            (3, Value::Null),
            (4, Value::Null),
        ])
        .unwrap();
        assert!(MessageBody::from_value(&value).is_err());
    }

    fn value_with_extra_key(body: &MessageBody, key: u64) -> Vec<u8> {
        let value = cbor::decode(&body.to_bytes().unwrap()).unwrap();
        let Value::Map(entries) = value else {
            panic!("expected a CBOR map");
        };
        let mut fields = entries
            .into_iter()
            .map(|(candidate, value)| (cbor::integer(&candidate).expect("integer map key"), value))
            .collect::<Vec<_>>();
        fields.push((key, cbor::uint(1)));
        cbor::encode(&cbor::map(fields).unwrap()).unwrap()
    }

    fn value_with_nested_extra_key(body: &MessageBody, parent: u64, key: u64) -> Vec<u8> {
        let value = cbor::decode(&body.to_bytes().unwrap()).unwrap();
        let Value::Map(entries) = value else {
            panic!("expected a CBOR map");
        };
        let mut fields = Vec::with_capacity(entries.len());
        for (candidate, value) in entries {
            let field_key = cbor::integer(&candidate).expect("integer map key");
            if field_key == parent {
                let Value::Map(nested_entries) = value else {
                    panic!("expected a nested CBOR map");
                };
                let mut nested = nested_entries
                    .into_iter()
                    .map(|(candidate, value)| {
                        (cbor::integer(&candidate).expect("integer map key"), value)
                    })
                    .collect::<Vec<_>>();
                nested.push((key, cbor::uint(1)));
                fields.push((field_key, cbor::map(nested).unwrap()));
            } else {
                fields.push((field_key, value));
            }
        }
        cbor::encode(&cbor::map(fields).unwrap()).unwrap()
    }

    #[test]
    fn unknown_top_level_fields_rejected_per_kind() {
        let text = MessageBody::text("hello").unwrap();
        for key in [9, 10, 11, 12, 13, 24] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_extra_key(&text, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "text body accepted key {key}"
            );
        }

        let image = MessageBody::attachment(MessageKind::Image, descriptor()).unwrap();
        assert!(matches!(
            MessageBody::from_bytes(&value_with_extra_key(&image, 13)),
            Err(MessageBodyError::Cbor(CborError::UnknownField))
        ));

        let reaction = MessageBody::reaction("12".repeat(16).as_str(), "👍").unwrap();
        for key in [6, 7, 8, 11, 12, 13] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_extra_key(&reaction, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "reaction body accepted key {key}"
            );
        }

        let edit = MessageBody::edit("12".repeat(16).as_str(), "fixed").unwrap();
        for key in [6, 7, 8, 9, 10, 13] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_extra_key(&edit, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "edit body accepted key {key}"
            );
        }

        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let document = identity
            .document("Mei", None, 3, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let profile = MessageBody::profile(document).unwrap();
        for key in [6, 7, 8, 9, 10, 11, 12, 13] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_extra_key(&profile, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "profile body accepted key {key}"
            );
        }
    }

    #[test]
    fn unknown_nested_fields_rejected() {
        let image = MessageBody::attachment(MessageKind::Image, descriptor()).unwrap();
        for key in [10, 11, 16] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_nested_extra_key(&image, 4, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "attachment accepted key {key}"
            );
        }

        let text = MessageBody::text("hello")
            .unwrap()
            .with_reply(Some(ReplyRef::new([7_u8; 16], "quote").unwrap()))
            .unwrap();
        for key in [3, 4] {
            assert!(
                matches!(
                    MessageBody::from_bytes(&value_with_nested_extra_key(&text, 8, key)),
                    Err(MessageBodyError::Cbor(CborError::UnknownField))
                ),
                "reply accepted key {key}"
            );
        }
    }

    #[test]
    fn current_bodies_still_decode_and_reencode_exactly() {
        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let document = identity
            .document("Mei", None, 3, 1_700_000_000_000)
            .unwrap()
            .to_bytes()
            .unwrap();
        let bodies = [
            MessageBody::text("hello")
                .unwrap()
                .with_reply(Some(ReplyRef::new([7_u8; 16], "quote").unwrap()))
                .unwrap()
                .with_expiry(Some(60_000))
                .unwrap(),
            MessageBody::attachment(MessageKind::Image, descriptor())
                .unwrap()
                .with_burn_after_read(Some(8_000))
                .unwrap(),
            MessageBody::profile(document).unwrap(),
            MessageBody::reaction("12".repeat(16).as_str(), "❤️").unwrap(),
            MessageBody::edit("12".repeat(16).as_str(), "fixed typo").unwrap(),
        ];
        for body in bodies {
            let encoded = body.to_bytes().unwrap();
            let decoded = MessageBody::from_bytes(&encoded).unwrap();
            assert_eq!(decoded.to_bytes().unwrap(), encoded);
        }
    }

    #[test]
    fn unsupported_body_version_wins_over_unknown_fields() {
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION + 1)),
            (2, cbor::uint(MessageKind::Text.as_u64())),
            (3, cbor::text("future")),
            (13, cbor::uint(1)),
        ])
        .unwrap();
        assert!(matches!(
            MessageBody::from_value(&value),
            Err(MessageBodyError::UnsupportedVersion)
        ));
    }

    #[test]
    fn checkpoint_round_trip_and_wire_fields() {
        use crate::group::GroupId;
        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let group_id = GroupId::from_bytes([3_u8; 16]);
        let checkpoint = GroupCheckpoint::new(group_id, 4, 2, [0xAB_u8; 32]);
        let body = MessageBody::checkpoint(&checkpoint, &identity).unwrap();
        assert_eq!(body.kind, MessageKind::Checkpoint);
        assert_eq!(MessageKind::Checkpoint.as_u64(), 7);
        assert_eq!(MessageKind::Checkpoint.as_str(), "checkpoint");
        assert_eq!(
            MessageKind::parse("checkpoint").unwrap(),
            MessageKind::Checkpoint
        );

        let encoded = body.to_bytes().unwrap();
        assert!(encoded.len() < 512, "checkpoint control body stays small");
        let decoded = MessageBody::from_bytes(&encoded).unwrap();
        assert_eq!(decoded.kind, MessageKind::Checkpoint);
        assert_eq!(
            decoded
                .verify_checkpoint(identity.syna_id(), &identity.signing_public())
                .unwrap(),
            checkpoint
        );

        let value = cbor::decode(&encoded).unwrap();
        assert_eq!(cbor::require_uint(&value, 2).unwrap(), 7);
        assert_eq!(
            cbor::require_bytes(&value, 13).unwrap().len(),
            checkpoint.to_bytes().unwrap().len()
        );
        assert_eq!(cbor::require_bytes(&value, 14).unwrap().len(), 16);
        assert_eq!(cbor::require_bytes(&value, 15).unwrap().len(), 64);
        // Re-encoding is canonical.
        assert_eq!(decoded.to_bytes().unwrap(), encoded);
    }

    #[test]
    fn checkpoint_binds_sender_and_compares_groups() {
        use crate::group::GroupId;
        use crate::identity::Identity;

        let alice = Identity::generate().unwrap();
        let bob = Identity::generate().unwrap();
        let group = GroupId::from_bytes([3_u8; 16]);
        let other_group = GroupId::from_bytes([4_u8; 16]);
        let checkpoint = GroupCheckpoint::new(group, 1, 1, [1_u8; 32]);
        let encoded = MessageBody::checkpoint(&checkpoint, &alice)
            .unwrap()
            .to_bytes()
            .unwrap();

        let body = MessageBody::from_bytes_for_sender(&encoded, alice.syna_id()).unwrap();
        let verified = body
            .verify_checkpoint(alice.syna_id(), &alice.signing_public())
            .unwrap();
        assert_eq!(
            verified.compare(&GroupCheckpoint::new(other_group, 1, 1, [1_u8; 32])),
            crate::consistency::CheckpointVerdict::Diverged
        );
        assert!(matches!(
            MessageBody::from_bytes_for_sender(&encoded, bob.syna_id()),
            Err(MessageBodyError::CheckpointSenderMismatch)
        ));
        assert!(matches!(
            body.verify_checkpoint(alice.syna_id(), &bob.signing_public()),
            Err(MessageBodyError::InvalidCheckpoint)
        ));
    }

    #[test]
    fn checkpoint_rejects_tampered_document_and_signature() {
        use crate::group::GroupId;
        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let group = GroupId::from_bytes([5_u8; 16]);
        let checkpoint = GroupCheckpoint::new(group, 2, 1, [0x22_u8; 32]);
        let encoded = MessageBody::checkpoint(&checkpoint, &identity)
            .unwrap()
            .to_bytes()
            .unwrap();

        let mut tampered_document = MessageBody::from_bytes(&encoded).unwrap();
        let mut document = tampered_document.checkpoint.clone().unwrap();
        let last = document.len() - 1;
        document[last] ^= 0x01;
        tampered_document.checkpoint = Some(document);
        assert!(matches!(
            tampered_document.verify_checkpoint(identity.syna_id(), &identity.signing_public()),
            Err(MessageBodyError::InvalidCheckpoint)
        ));

        let mut tampered_signature = MessageBody::from_bytes(&encoded).unwrap();
        let mut signature = tampered_signature.checkpoint_signature.unwrap();
        signature[0] ^= 0x01;
        tampered_signature.checkpoint_signature = Some(signature);
        assert!(matches!(
            tampered_signature.verify_checkpoint(identity.syna_id(), &identity.signing_public()),
            Err(MessageBodyError::InvalidCheckpoint)
        ));

        // A body whose checkpoint document outgrows the fixed bound is rejected
        // before any signature work.
        let mut oversized = MessageBody::from_bytes(&encoded).unwrap();
        oversized.checkpoint = Some(vec![0_u8; MAX_CHECKPOINT_BYTES + 1]);
        assert!(matches!(
            oversized.validate(),
            Err(MessageBodyError::InvalidCheckpoint)
        ));
    }

    #[test]
    fn a_forged_checkpoint_from_another_signer_never_verifies() {
        use crate::group::GroupId;
        use crate::identity::Identity;

        let group = GroupId::from_bytes([9_u8; 16]);
        for seed in 0..8_u8 {
            let signer = Identity::generate().unwrap();
            let attacker = Identity::generate().unwrap();
            let checkpoint = GroupCheckpoint::new(group, u64::from(seed), 1, [seed; 32]);
            let encoded = MessageBody::checkpoint(&checkpoint, &signer)
                .unwrap()
                .to_bytes()
                .unwrap();
            let body = MessageBody::from_bytes(&encoded).unwrap();
            assert!(
                body.verify_checkpoint(signer.syna_id(), &attacker.signing_public())
                    .is_err()
            );
            assert!(
                body.verify_checkpoint(attacker.syna_id(), &attacker.signing_public())
                    .is_err()
            );
            assert!(
                body.verify_checkpoint(signer.syna_id(), &signer.signing_public())
                    .is_ok()
            );
        }
    }

    #[test]
    fn checkpoint_fields_are_rejected_on_other_kinds_and_new_kinds_fail_closed() {
        use crate::group::GroupId;
        use crate::identity::Identity;

        let identity = Identity::generate().unwrap();
        let checkpoint = GroupCheckpoint::new(GroupId::from_bytes([1_u8; 16]), 1, 1, [1_u8; 32]);
        let body = MessageBody::checkpoint(&checkpoint, &identity).unwrap();

        let mut text = MessageBody::text("hello").unwrap();
        text.checkpoint = body.checkpoint.clone();
        text.checkpoint_signer = body.checkpoint_signer;
        text.checkpoint_signature = body.checkpoint_signature;
        assert!(matches!(
            text.validate(),
            Err(MessageBodyError::InvalidCheckpoint)
        ));

        // Kind 8 and later remain unknown so an old or newer peer drops them.
        assert!(matches!(
            MessageKind::from_u64(8),
            Err(MessageBodyError::UnsupportedKind)
        ));
        let value = cbor::map(vec![
            (1, cbor::uint(MESSAGE_BODY_VERSION)),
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
}
