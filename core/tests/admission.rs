//! Admission transcript binding tests.
//!
//! The relay must reject any signature that does not cover the exact server,
//! nonce, mode, invite, and bundle hash presented at registration.

use syna_core::admission::{AdmissionMode, AdmissionTranscript};
use syna_core::identity::Identity;

fn transcript<'a>(
    server_id: &'a [u8; 16],
    nonce: &'a [u8; 32],
    mode: AdmissionMode,
    invite_id: Option<&'a [u8; 16]>,
    bundle_sha256: &'a [u8; 32],
) -> AdmissionTranscript<'a> {
    AdmissionTranscript {
        server_id,
        nonce,
        mode,
        invite_id,
        bundle_sha256,
    }
}

#[test]
fn sign_and_verify_setup_and_invite_transcripts() {
    let identity = Identity::generate().unwrap();
    let server_id = [1_u8; 16];
    let nonce = [2_u8; 32];
    let invite_id = [4_u8; 16];
    let bundle_sha256 = [3_u8; 32];

    for (mode, invite_id) in [
        (AdmissionMode::Setup, None),
        (AdmissionMode::Invite, Some(&invite_id)),
        (AdmissionMode::Invite, None),
    ] {
        let transcript = transcript(&server_id, &nonce, mode, invite_id, &bundle_sha256);
        let signature = transcript.sign(&identity).unwrap();
        assert_eq!(signature.len(), 64);
        transcript
            .verify(&identity.signing_public(), &signature)
            .unwrap();
    }
}

#[test]
fn tampering_with_any_field_breaks_verification() {
    let identity = Identity::generate().unwrap();
    let server_id = [10_u8; 16];
    let nonce = [11_u8; 32];
    let invite_id = [12_u8; 16];
    let bundle_sha256 = [13_u8; 32];
    let base = transcript(
        &server_id,
        &nonce,
        AdmissionMode::Invite,
        Some(&invite_id),
        &bundle_sha256,
    );
    let signature = base.sign(&identity).unwrap();
    let public = identity.signing_public();

    let other_server = [20_u8; 16];
    assert!(
        transcript(
            &other_server,
            &nonce,
            AdmissionMode::Invite,
            Some(&invite_id),
            &bundle_sha256,
        )
        .verify(&public, &signature)
        .is_err()
    );

    let other_nonce = [21_u8; 32];
    assert!(
        transcript(
            &server_id,
            &other_nonce,
            AdmissionMode::Invite,
            Some(&invite_id),
            &bundle_sha256,
        )
        .verify(&public, &signature)
        .is_err()
    );

    assert!(
        transcript(
            &server_id,
            &nonce,
            AdmissionMode::Setup,
            Some(&invite_id),
            &bundle_sha256,
        )
        .verify(&public, &signature)
        .is_err()
    );

    let other_invite = [22_u8; 16];
    assert!(
        transcript(
            &server_id,
            &nonce,
            AdmissionMode::Invite,
            Some(&other_invite),
            &bundle_sha256,
        )
        .verify(&public, &signature)
        .is_err()
    );

    assert!(
        transcript(
            &server_id,
            &nonce,
            AdmissionMode::Invite,
            None,
            &bundle_sha256,
        )
        .verify(&public, &signature)
        .is_err()
    );

    let other_hash = [23_u8; 32];
    assert!(
        transcript(
            &server_id,
            &nonce,
            AdmissionMode::Invite,
            Some(&invite_id),
            &other_hash,
        )
        .verify(&public, &signature)
        .is_err()
    );
}

#[test]
fn wrong_key_and_tampered_signature_are_rejected() {
    let identity = Identity::generate().unwrap();
    let other = Identity::generate().unwrap();
    let server_id = [30_u8; 16];
    let nonce = [31_u8; 32];
    let bundle_sha256 = [32_u8; 32];
    let transcript = transcript(
        &server_id,
        &nonce,
        AdmissionMode::Setup,
        None,
        &bundle_sha256,
    );
    let signature = transcript.sign(&identity).unwrap();

    assert!(
        transcript
            .verify(&other.signing_public(), &signature)
            .is_err()
    );

    let mut tampered = signature;
    tampered[0] ^= 1;
    assert!(
        transcript
            .verify(&identity.signing_public(), &tampered)
            .is_err()
    );
}

#[test]
fn setup_and_invite_transcripts_are_distinct() {
    let identity = Identity::generate().unwrap();
    let server_id = [40_u8; 16];
    let nonce = [41_u8; 32];
    let bundle_sha256 = [42_u8; 32];

    let setup = transcript(
        &server_id,
        &nonce,
        AdmissionMode::Setup,
        None,
        &bundle_sha256,
    );
    let invite = transcript(
        &server_id,
        &nonce,
        AdmissionMode::Invite,
        None,
        &bundle_sha256,
    );
    assert_ne!(
        setup.payload_bytes().unwrap(),
        invite.payload_bytes().unwrap()
    );

    let signature = setup.sign(&identity).unwrap();
    assert!(
        invite
            .verify(&identity.signing_public(), &signature)
            .is_err()
    );
}
