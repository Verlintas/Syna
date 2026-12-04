//! Canonical CBOR helpers for Syna protocol objects.
//!
//! Protocol objects use integer map keys and deterministic encoding. This
//! module sorts map keys by encoded length and bytes before handing the value to
//! ciborium, verifies that decoded bytes are canonical, and provides small typed
//! accessors for decoding.

use ciborium::value::{Integer, Value};
use thiserror::Error;
use zeroize::Zeroize;

/// Errors returned while encoding or decoding CBOR.
#[derive(Debug, Error)]
pub enum CborError {
    /// Encoding failed.
    #[error("CBOR encoding failed")]
    Encode,
    /// Decoding failed or the value had an unexpected shape.
    #[error("CBOR decoding failed")]
    Decode,
    /// A required field was absent.
    #[error("CBOR field is missing")]
    MissingField,
    /// A field had the wrong type.
    #[error("CBOR field has the wrong type")]
    WrongType,
    /// An integer did not fit the requested type.
    #[error("CBOR integer is out of range")]
    IntegerRange,
    /// A map contained duplicate keys.
    #[error("CBOR map contains duplicate keys")]
    DuplicateKey,
    /// A map contained a field outside the object's v0.1 schema.
    #[error("CBOR map contains an unknown field")]
    UnknownField,
    /// The input was valid CBOR but not deterministic canonical CBOR.
    #[error("CBOR encoding is not canonical")]
    NonCanonical,
}

/// Encodes a value with ciborium.
pub fn encode(value: &Value) -> Result<Vec<u8>, CborError> {
    let mut output = Vec::new();
    ciborium::ser::into_writer(value, &mut output).map_err(|_| CborError::Encode)?;
    Ok(output)
}

/// Decodes a complete canonical CBOR value.
///
/// This rejects trailing bytes, duplicate map keys at any depth, non-shortest
/// integers, indefinite-length items, unsorted map keys, and any other
/// encoding that does not re-encode to the exact input bytes.
pub fn decode(bytes: &[u8]) -> Result<Value, CborError> {
    let mut cursor = std::io::Cursor::new(bytes);
    let value: Value = ciborium::de::from_reader(&mut cursor).map_err(|_| CborError::Decode)?;
    if cursor.position() as usize != bytes.len() {
        return Err(CborError::Decode);
    }
    // `canonicalize` clones the value, including any secret byte strings, and
    // the re-encode produces another secret-prone buffer. Wipe both before
    // returning the caller-owned value.
    let mut canonical = canonicalize(&value)?;
    let encoded = encode(&canonical);
    zeroize_value(&mut canonical);
    let mut encoded = encoded?;
    let matches = encoded == bytes;
    encoded.zeroize();
    if !matches {
        return Err(CborError::NonCanonical);
    }
    Ok(value)
}

/// Rebuilds a value with every map sorted by canonical encoded key, rejecting
/// duplicate keys. Other values are already emitted canonically by ciborium.
fn canonicalize(value: &Value) -> Result<Value, CborError> {
    match value {
        Value::Array(values) => Ok(Value::Array(
            values.iter().map(canonicalize).collect::<Result<_, _>>()?,
        )),
        Value::Map(entries) => {
            let mut keyed = Vec::with_capacity(entries.len());
            for (key, value) in entries {
                let key = canonicalize(key)?;
                let encoded_key = encode(&key)?;
                keyed.push((encoded_key, key, canonicalize(value)?));
            }
            keyed.sort_by(|left, right| {
                left.0
                    .len()
                    .cmp(&right.0.len())
                    .then_with(|| left.0.cmp(&right.0))
            });
            for pair in keyed.windows(2) {
                if pair[0].0 == pair[1].0 {
                    return Err(CborError::DuplicateKey);
                }
            }
            Ok(Value::Map(
                keyed
                    .into_iter()
                    .map(|(_, key, value)| (key, value))
                    .collect(),
            ))
        }
        _ => Ok(value.clone()),
    }
}

/// Builds a canonical CBOR map from integer keys.
pub fn map(entries: Vec<(u64, Value)>) -> Result<Value, CborError> {
    let mut keyed = Vec::with_capacity(entries.len());
    for (key, value) in entries {
        let encoded_key = encode(&Value::Integer(Integer::from(key)))?;
        keyed.push((encoded_key, key, value));
    }
    keyed.sort_by(|left, right| {
        left.0
            .len()
            .cmp(&right.0.len())
            .then_with(|| left.0.cmp(&right.0))
    });
    for pair in keyed.windows(2) {
        if pair[0].0 == pair[1].0 {
            return Err(CborError::DuplicateKey);
        }
    }
    Ok(Value::Map(
        keyed
            .into_iter()
            .map(|(_, key, value)| (Value::Integer(Integer::from(key)), value))
            .collect(),
    ))
}

/// Builds a canonical CBOR map from text keys.
pub fn text_map(entries: Vec<(&str, Value)>) -> Result<Value, CborError> {
    let mut keyed = Vec::with_capacity(entries.len());
    for (key, value) in entries {
        let encoded_key = encode(&Value::Text(key.to_owned()))?;
        keyed.push((encoded_key, key, value));
    }
    keyed.sort_by(|left, right| {
        left.0
            .len()
            .cmp(&right.0.len())
            .then_with(|| left.0.cmp(&right.0))
    });
    for pair in keyed.windows(2) {
        if pair[0].0 == pair[1].0 {
            return Err(CborError::DuplicateKey);
        }
    }
    Ok(Value::Map(
        keyed
            .into_iter()
            .map(|(_, key, value)| (Value::Text(key.to_owned()), value))
            .collect(),
    ))
}

/// Builds a byte-string value.
#[must_use]
pub fn bytes(data: &[u8]) -> Value {
    Value::Bytes(data.to_vec())
}

/// Builds a text value.
#[must_use]
pub fn text(data: &str) -> Value {
    Value::Text(data.to_owned())
}

/// Overwrites every byte string and text field in a value with zeroes.
///
/// Secret protocol state is serialized through [`Value`], which owns copies of
/// the underlying byte strings and plaintext. Callers that build or decode
/// secret material should drop the value through this helper so those copies do
/// not outlive the operation. Integer fields carry no secret material.
pub fn zeroize_value(value: &mut Value) {
    match value {
        Value::Bytes(bytes) => bytes.zeroize(),
        Value::Text(text) => text.zeroize(),
        Value::Array(values) => {
            for value in values {
                zeroize_value(value);
            }
        }
        Value::Map(entries) => {
            for (key, value) in entries {
                zeroize_value(key);
                zeroize_value(value);
            }
        }
        _ => {}
    }
}

/// Builds an unsigned integer value.
#[must_use]
pub fn uint(value: u64) -> Value {
    Value::Integer(Integer::from(value))
}

/// Builds an array value.
#[must_use]
pub fn array(values: Vec<Value>) -> Value {
    Value::Array(values)
}

/// Returns a map entry by integer key.
pub fn get(value: &Value, key: u64) -> Option<&Value> {
    let Value::Map(entries) = value else {
        return None;
    };
    entries.iter().find_map(|(candidate, value)| {
        if integer(candidate) == Some(key) {
            Some(value)
        } else {
            None
        }
    })
}

/// Reads an unsigned integer from a CBOR integer.
pub fn integer(value: &Value) -> Option<u64> {
    match value {
        Value::Integer(integer) => u64::try_from(*integer).ok(),
        _ => None,
    }
}

/// Reads a required unsigned integer field.
pub fn require_uint(value: &Value, key: u64) -> Result<u64, CborError> {
    get(value, key)
        .ok_or(CborError::MissingField)
        .and_then(|field| integer(field).ok_or(CborError::WrongType))
}

/// Reads a required byte-string field.
pub fn require_bytes(value: &Value, key: u64) -> Result<&[u8], CborError> {
    match get(value, key).ok_or(CborError::MissingField)? {
        Value::Bytes(bytes) => Ok(bytes),
        _ => Err(CborError::WrongType),
    }
}

/// Reads a required text field.
pub fn require_text(value: &Value, key: u64) -> Result<&str, CborError> {
    match get(value, key).ok_or(CborError::MissingField)? {
        Value::Text(text) => Ok(text),
        _ => Err(CborError::WrongType),
    }
}

/// Reads a required array field.
pub fn require_array(value: &Value, key: u64) -> Result<&[Value], CborError> {
    match get(value, key).ok_or(CborError::MissingField)? {
        Value::Array(values) => Ok(values),
        _ => Err(CborError::WrongType),
    }
}

/// Reads an optional byte-string field, accepting null as absence.
pub fn optional_bytes(value: &Value, key: u64) -> Result<Option<&[u8]>, CborError> {
    match get(value, key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Bytes(bytes)) => Ok(Some(bytes)),
        Some(_) => Err(CborError::WrongType),
    }
}

/// Reads an optional text field, accepting null as absence.
pub fn optional_text(value: &Value, key: u64) -> Result<Option<&str>, CborError> {
    match get(value, key) {
        None | Some(Value::Null) => Ok(None),
        Some(Value::Text(text)) => Ok(Some(text)),
        Some(_) => Err(CborError::WrongType),
    }
}

/// Rejects any map field outside the object's allowed-key set.
///
/// v0.1 rejects unknown fields, so decoders call this with the exact key set of
/// their current schema (including optional keys) before reading fields. The
/// CBOR decoder already rejects duplicate keys. Non-integer keys and non-map
/// values are rejected as unknown fields.
pub fn require_allowed_keys(value: &Value, allowed: &[u64]) -> Result<(), CborError> {
    let Value::Map(entries) = value else {
        return Err(CborError::WrongType);
    };
    for (key, _) in entries {
        let key = integer(key).ok_or(CborError::UnknownField)?;
        if !allowed.contains(&key) {
            return Err(CborError::UnknownField);
        }
    }
    Ok(())
}

/// Converts an i128 into u64 or reports a range error.
pub fn to_u64(value: i128) -> Result<u64, CborError> {
    u64::try_from(value).map_err(|_| CborError::IntegerRange)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn canonical_map_orders_by_encoded_key() {
        let value = map(vec![
            (10, text("ten")),
            (1, text("one")),
            (24, text("twenty-four")),
        ])
        .unwrap();
        let encoded = encode(&value).unwrap();
        // 1 and 10 are one-byte keys; 1 sorts first. 24 is two bytes, last.
        let one = encoded
            .windows(4)
            .position(|w| w == [0x01, 0x63, b'o', b'n'])
            .unwrap();
        let ten = encoded
            .windows(4)
            .position(|w| w == [0x0a, 0x63, b't', b'e'])
            .unwrap();
        assert!(one < ten);
    }

    #[test]
    fn encode_decode_round_trip() {
        let value = map(vec![
            (1, uint(7)),
            (2, bytes(&[1, 2, 3])),
            (3, text("hello")),
        ])
        .unwrap();
        let encoded = encode(&value).unwrap();
        let decoded = decode(&encoded).unwrap();
        assert_eq!(require_uint(&decoded, 1).unwrap(), 7);
        assert_eq!(require_bytes(&decoded, 2).unwrap(), &[1, 2, 3]);
        assert_eq!(require_text(&decoded, 3).unwrap(), "hello");
    }

    #[test]
    fn duplicate_keys_rejected() {
        assert!(map(vec![(1, uint(1)), (1, uint(2))]).is_err());
    }

    #[test]
    fn allowed_keys_reject_unknown_and_non_integer_fields() {
        let value = map(vec![(1, uint(1)), (2, text("a"))]).unwrap();
        require_allowed_keys(&value, &[1, 2]).unwrap();
        require_allowed_keys(&value, &[1, 2, 3]).unwrap();
        assert!(matches!(
            require_allowed_keys(&value, &[1]),
            Err(CborError::UnknownField)
        ));

        let text_key = text_map(vec![("1", uint(1))]).unwrap();
        assert!(matches!(
            require_allowed_keys(&text_key, &[1]),
            Err(CborError::UnknownField)
        ));

        let not_a_map = array(vec![uint(1)]);
        assert!(matches!(
            require_allowed_keys(&not_a_map, &[1]),
            Err(CborError::WrongType)
        ));
    }

    #[test]
    fn text_map_round_trip() {
        let value = text_map(vec![("beta", uint(2)), ("alpha", text("a"))]).unwrap();
        let encoded = encode(&value).unwrap();
        let decoded = decode(&encoded).unwrap();
        assert!(require_uint(&decoded, 0).is_err());
        let Value::Map(entries) = decoded else {
            panic!("expected map");
        };
        assert_eq!(entries.len(), 2);
    }

    #[test]
    fn rejects_duplicate_keys_at_any_depth() {
        // {1: 1, 1: 2}
        assert!(matches!(
            decode(&[0xa2, 0x01, 0x01, 0x01, 0x02]),
            Err(CborError::DuplicateKey)
        ));
        // {1: {2: 1, 2: 2}}
        assert!(matches!(
            decode(&[0xa1, 0x01, 0xa2, 0x02, 0x01, 0x02, 0x02]),
            Err(CborError::DuplicateKey)
        ));
    }

    #[test]
    fn rejects_non_shortest_integers() {
        // 1 encoded as uint8 rather than inline.
        assert!(matches!(
            decode(&[0x18, 0x01]),
            Err(CborError::NonCanonical)
        ));
        // Map key 1 encoded as uint8.
        assert!(matches!(
            decode(&[0xa1, 0x18, 0x01, 0x01]),
            Err(CborError::NonCanonical)
        ));
    }

    #[test]
    fn rejects_indefinite_length_items() {
        // [_ 1]
        assert!(matches!(
            decode(&[0x9f, 0x01, 0xff]),
            Err(CborError::NonCanonical)
        ));
        // {_ 1: 1}
        assert!(matches!(
            decode(&[0xbf, 0x01, 0x01, 0xff]),
            Err(CborError::NonCanonical)
        ));
    }

    #[test]
    fn rejects_out_of_order_map_keys() {
        // {2: 1, 1: 2}: both keys have one-byte encodings, so 1 must precede 2.
        assert!(matches!(
            decode(&[0xa2, 0x02, 0x01, 0x01, 0x02]),
            Err(CborError::NonCanonical)
        ));
        // {24: 0, 1: 1}: the shorter key encoding (1) must sort first.
        assert!(matches!(
            decode(&[0xa2, 0x18, 0x18, 0x00, 0x01, 0x01]),
            Err(CborError::NonCanonical)
        ));
    }

    #[test]
    fn rejects_trailing_bytes() {
        assert!(matches!(decode(&[0x01, 0x00]), Err(CborError::Decode)));
    }

    #[test]
    fn zeroize_value_wipes_nested_secrets() {
        let mut value = map(vec![
            (1, bytes(&[7_u8; 32])),
            (2, array(vec![bytes(&[9_u8; 16])])),
            (3, text("secret text")),
        ])
        .unwrap();
        zeroize_value(&mut value);
        let Value::Map(entries) = value else {
            panic!("expected map");
        };
        for (_, value) in entries {
            match value {
                Value::Bytes(bytes) => assert!(bytes.iter().all(|byte| *byte == 0)),
                Value::Array(values) => {
                    for value in values {
                        let Value::Bytes(bytes) = value else {
                            panic!("expected bytes");
                        };
                        assert!(bytes.iter().all(|byte| *byte == 0));
                    }
                }
                Value::Text(text) => assert!(text.is_empty()),
                _ => panic!("unexpected value"),
            }
        }
    }

    #[test]
    fn accepts_canonical_nested_encoding() {
        let value = map(vec![
            (
                1,
                array(vec![
                    uint(1),
                    text("x"),
                    map(vec![(24, uint(1)), (2, uint(2))]).unwrap(),
                ]),
            ),
            (24, bytes(&[0xaa; 24])),
        ])
        .unwrap();
        let encoded = encode(&value).unwrap();
        assert_eq!(decode(&encoded).unwrap(), value);
    }
}
