//! Fixed group-event and membership-hash known-answer tests.
//!
//! These lock the canonical event encoding, domain-separated signature, event
//! chaining input, and membership hash for a fixed owner/group.

use syna_core::SynaId;
use syna_core::group::{GroupEvent, GroupId, GroupMembership, GroupRole};
use syna_core::identity::Identity;

const CREATE_UNSIGNED: &str = "ab010102508888888888888888888888888888888803000400050106503097e2dee2cb4a34b53840cdb705aed707503097e2dee2cb4a34b53840cdb705aed7080109694b41542047726f75700a582000000000000000000000000000000000000000000000000000000000000000000b1b0000018bcfe56800";
const CREATE_SIG: &str = concat!(
    "102a1f467bbf5d0f35b54649a85b170da43314e85b9ae7a96eb38604d65bc853",
    "d19238489aa03600f8552d2465cd902f4267bf100bab95e9706785c0ae8a930a",
);
const MEMBERSHIP_HASH: &str = "be6265c6f69796d67a065acfcdcd29257bb24c3baf5c190a2d3c1839f763e329";
const ADD_UNSIGNED: &str = concat!(
    "ab01010250888888888888888888888888888888880301040105020650",
    "3097e2dee2cb4a34b53840cdb705aed7075099999999999999999999999999999999080309f6",
    "0a5820be6265c6f69796d67a065acfcdcd29257bb24c3baf5c190a2d3c1839f763e3290b1b0000018bcfe56801",
);
const ADD_SIG: &str = concat!(
    "47a3a6900257af15fdf9a7dacb5712e7e502ac4714871e493221eac181b18530",
    "7db52b47fef178445e1a60fe4da97309362fd5bd7cde4a69c11f27aac8df2b06",
);
const NEXT_HASH: &str = "47c4a8ae3457744d2ca7fe170fe372313fa99f18b1b0025261190da05b9fca8f";

fn identity() -> Identity {
    Identity::from_secrets([0x42; 32], [0x24; 32])
}

#[test]
fn group_create_and_add_known_answer() {
    let identity = identity();
    let public = identity.signing_public();
    let group_id = GroupId::from_bytes([0x88; 16]);
    let mut create =
        GroupEvent::create(group_id, "KAT Group", identity.syna_id(), 1_700_000_000_000).unwrap();
    create.sign(&identity).unwrap();
    assert_eq!(
        hex::encode(create.unsigned_bytes().unwrap()),
        CREATE_UNSIGNED
    );
    assert_eq!(hex::encode(create.signature), CREATE_SIG);
    create.verify(&public).unwrap();

    let membership = GroupMembership::from_create(&create).unwrap();
    assert_eq!(
        hex::encode(membership.membership_hash().unwrap()),
        MEMBERSHIP_HASH,
    );

    let mut add = GroupEvent::add(
        group_id,
        1,
        1,
        identity.syna_id(),
        SynaId::from_bytes([0x99; 16]),
        GroupRole::Member,
        membership.membership_hash().unwrap(),
        1_700_000_000_001,
    )
    .unwrap();
    add.sign(&identity).unwrap();
    assert_eq!(hex::encode(add.unsigned_bytes().unwrap()), ADD_UNSIGNED);
    assert_eq!(hex::encode(add.signature), ADD_SIG);
    add.verify(&public).unwrap();

    let next = membership.apply_event(&add).unwrap();
    assert_eq!(hex::encode(next.membership_hash().unwrap()), NEXT_HASH);
}
