//! Fixed known-answer vectors for Syna's X3DH handshake and ratchet layer.
//!
//! Inputs are fixed identities, prekeys, ephemeral/ratchet secrets, nonces,
//! server IDs, timestamps, message IDs, and serialized session states. The
//! expected hex constants below were generated once from this implementation
//! and checked in as regression vectors; they still need independent review
//! before the protocol freezes. Tests never derive expected values at run time.
//!
//! Deterministic-API limits:
//!
//! - `session::initiate` draws `EK_A`, `RK_A0`, `init_nonce`, and `mid` from the
//!   OS CSPRNG with no injection hook. The SESSION_INIT vector is therefore
//!   assembled from fixed `EK_A`/`RK_A0`/`init_nonce` inputs using the
//!   documented KDF and is checked by `session::accept`.
//! - `Session::encrypt` draws a fresh random `mid` and, when it starts a new DH
//!   ratchet, a fresh ratchet keypair. The fixed three-message wire sequence
//!   freezes envelopes captured once from production encryption. Encryption
//!   conformance is checked through the deterministic message keys, nonces,
//!   header fields, AAD construction, and post-operation state hashes.

use ciborium::value::Value;
use syna_core::cbor;
use syna_core::crypto::{
    AeadKey, X25519KeyPair, domain_separator, hash_labeled, hkdf_expand, hkdf_sha256, sha256,
};
use syna_core::envelope::{
    ENVELOPE_VERSION, Envelope, EnvelopeType, HandshakeHeader, RatchetHeader, SUITE_CLASSIC,
    V1_DEVICE_ID,
};
use syna_core::identity::Identity;
use syna_core::prekey::{
    OneTimePreKey, OneTimePreKeyRecord, PREKEY_BUNDLE_VERSION, PreKeyBundle, SignedPreKey,
    SignedPreKeyRecord,
};
use syna_core::session::{self, Session, SessionError};
use syna_core::{MessageId, SynaId};

const ALICE_ID: &str = "10ba682c8ad13513971e8b56881aab8b";
const BOB_ID: &str = "48cca97f8993ffaebcac9728d7f94f71";

// X3DH transcript and key schedule.
const TH_PRE: &str = "0c87d66ec4081fa1a9d7d0768180c4a088e386dd66d3df2f68d8aaadac71bd9a";
const SK: &str = "d8abc29f910e262c08d5c0356e51056cffd713de4c61b7b29525191414b61eda";
const SESSION_ID: &str = "32c1150e746c03314106e150ebd43f9e";
const INIT_NONCE_AEAD: &str = "0947745490bc8d005d66289e";
const ROOT: &str = "8f4fe45ae70ac1a062ecfc409c8f40711bce3704049ee4c8302846af18192362";
const SEND_CHAIN: &str = "f7f75a4d726c8513c8ee99f585cd6ef74564e4f474a26b7d881918135b44621b";

const SPK_PUB: &str = "04f5f29162c31a8defa18e6e742224ee806fc1718a278be859ba5620402b8f3a";
const OPK_PUB: &str = "7a1a4e709bf085ac494aba0469b9b1eda0ab1f78b16aabb79ffeda90623e8522";
const RK_PUB: &str = "4049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e827";

const INIT_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400af010102010301045010ba682c8ad13513971e8b56",
    "881aab8b0500065048cca97f8993ffaebcac9728d7f94f710700085081818181818181818181818181818181",
    "091b0000018bcfe568640af60bf60cf60d5032c1150e746c03314106e150ebd43f9e0ef60fa60158a9aa0101",
    "025820d04ab232742bb4ab3a1368bd4615e4e6d0224ab71a016baf8520a332c9778737035820052a50773ac8",
    "d91773f2dc9662e12f0defe915e415b8a1c8e20a5a3d6ab2b84304000569416c696365204b415406f607f608",
    "00091b0000018bcfe568000a5840e07ed627240a2286be88cc90765201ef30a3b44d633a9a282cb269ff2c23",
    "1edcc9bd1d3171d97ab2361e17dcd8b6efbc12fd5cb33619d83018573b933955c50a025820ad908a8a708aca",
    "07588cda7c4ed3e44d4966a80a9abb2f1e4bbac53c67414e3403070409055820717171717171717171717171",
    "71717171717171717171717171717171717171710658204049502db92ca2342c3f92dac5d6de7c85db5df540",
    "7a5b4996ce39f2efb7e827",
);

const INIT_PAYLOAD: &str =
    "a3017653796e612f76302e312f696e69742d7061796c6f6164021b0000018bcfe568640300";

const INIT_ENVELOPE: &str = concat!(
    "a301af010102010301045010ba682c8ad13513971e8b56881aab8b0500065048cca97f8993ffaebcac9728d7",
    "f94f710700085081818181818181818181818181818181091b0000018bcfe568640af60bf60cf60d5032c115",
    "0e746c03314106e150ebd43f9e0ef60fa60158a9aa0101025820d04ab232742bb4ab3a1368bd4615e4e6d022",
    "4ab71a016baf8520a332c9778737035820052a50773ac8d91773f2dc9662e12f0defe915e415b8a1c8e20a5a",
    "3d6ab2b84304000569416c696365204b415406f607f60800091b0000018bcfe568000a5840e07ed627240a22",
    "86be88cc90765201ef30a3b44d633a9a282cb269ff2c231edcc9bd1d3171d97ab2361e17dcd8b6efbc12fd5c",
    "b33619d83018573b933955c50a025820ad908a8a708aca07588cda7c4ed3e44d4966a80a9abb2f1e4bbac53c",
    "67414e3403070409055820717171717171717171717171717171717171717171717171717171717171717106",
    "58204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e8270258356a95f9e8dbf6bc",
    "7d722056d8a453cd99f126c1cafdb4cdcee967c468dc27793dc9e60c39f3207a9f13cd4994409f914b79721f",
    "cfd703f6",
);

// Serialized session states. A0 is the initiator after the fixed handshake; B0
// is the responder returned by `session::accept`; B_SEND and A_SEND are the
// fixed send-ready states used for the two DH-ratchet steps.
const A0_STATE: &str = concat!(
    "af0101025032c1150e746c03314106e150ebd43f9e035010ba682c8ad13513971e8b56881aab8b045048cca9",
    "7f8993ffaebcac9728d7f94f710558208f4fe45ae70ac1a062ecfc409c8f40711bce3704049ee4c8302846af",
    "18192362065820f7f75a4d726c8513c8ee99f585cd6ef74564e4f474a26b7d881918135b44621b07f6080009",
    "000a000b582061616161616161616161616161616161616161616161616161616161616161610c5820404950",
    "2db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e8270d582004f5f29162c31a8defa18e6e",
    "742224ee806fc1718a278be859ba5620402b8f3a0e800f81582004f5f29162c31a8defa18e6e742224ee806f",
    "c1718a278be859ba5620402b8f3a",
);
const A0_HASH: &str = "9d3b498e06cb8065aca0002a10fa841ae2bc82234072c6636f9899d567bf9007";

const B0_STATE: &str = concat!(
    "af0101025032c1150e746c03314106e150ebd43f9e035048cca97f8993ffaebcac9728d7f94f71045010ba68",
    "2c8ad13513971e8b56881aab8b0558208f4fe45ae70ac1a062ecfc409c8f40711bce3704049ee4c8302846af",
    "1819236206f6075820f7f75a4d726c8513c8ee99f585cd6ef74564e4f474a26b7d881918135b44621b080009",
    "000a000bf60cf60d58204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e8270e80",
    "0f8158204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e827",
);
const B0_HASH: &str = "e17e529057708bcc62f053121d9966f1db0c2f51f3df7e77d294e76631de0b98";

// Current accept output retains the accepted SESSION_INIT under state key 16
// and the lifetime counters under key 18. B0 above remains the legacy state
// schema used by round-trip compatibility tests; this vector locks down the
// additive metadata.
const B0_ACCEPT_STATE: &str = concat!(
    "b10101025032c1150e746c03314106e150ebd43f9e035048cca97f8993ffaebcac9728d7f94f71045010ba682c8ad1351397",
    "1e8b56881aab8b0558208f4fe45ae70ac1a062ecfc409c8f40711bce3704049ee4c8302846af1819236206f6075820f7f75a",
    "4d726c8513c8ee99f585cd6ef74564e4f474a26b7d881918135b44621b080009000a000bf60cf60d58204049502db92ca234",
    "2c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e8270e800f8158204049502db92ca2342c3f92dac5d6de7c85db5df5",
    "407a5b4996ce39f2efb7e82710a3015032c1150e746c03314106e150ebd43f9e025820717171717171717171717171717171",
    "7171717171717171717171717171717171031b0000018bcfe5686412a3011b0000018bcfe5686402000300",
);
const B0_ACCEPT_HASH: &str = "135386da96d63bb77db1785423c3eb5742583b9e1afb07e097504898f3b7b681";

const B_SEND_STATE: &str = concat!(
    "af0101025032c1150e746c03314106e150ebd43f9e035048cca97f8993ffaebcac9728d7f94f71045010ba68",
    "2c8ad13513971e8b56881aab8b0558200339fae9a45c73cc752a66d934af40d2814db7233b6aaa1772e7f403",
    "69f81983065820af5061e146439e6eca6704d747b2ea7e6a29506a4ba9ced81eb3005671937688075820afc8",
    "3182044e41b1af470919498c5ffa3c5abda7dcca1f7dfb2278b0c0298083080009010a000b58206262626262",
    "6262626262626262626262626262626262626262626262626262620c58204a4f8ccde198d66e99b4c014418a",
    "3223ce256c98900ae4a6811fd10f7eb84c2c0d58204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b",
    "4996ce39f2efb7e8270e800f8158204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2ef",
    "b7e827",
);
const B_SEND_HASH: &str = "fda3664f594ed8b8fd87749958becfc36750e3412d397884828e4faaa3eb97c1";

const A_SEND_STATE: &str = concat!(
    "af0101025032c1150e746c03314106e150ebd43f9e035010ba682c8ad13513971e8b56881aab8b045048cca9",
    "7f8993ffaebcac9728d7f94f71055820c91312e5030e9e91ac9def60124133b36d930cf1957b9325c89d384a",
    "eb852f57065820d363f9d34a6a71ee074083e93fa121d2bd98a6c216a874e8d82e80d4c78e22540758207e10",
    "1f86d2f3c19b09fe011fafdefc82339d85e58b08dc13a1a243ccbbb529a9080009010a010b58206363636363",
    "6363636363636363636363636363636363636363636363636363630c5820815fb6314405e007d04ed215c223",
    "d5cd4b799d07bb7189ad10dbf324ea5342710d58204a4f8ccde198d66e99b4c014418a3223ce256c98900ae4",
    "a6811fd10f7eb84c2c0e800f82582004f5f29162c31a8defa18e6e742224ee806fc1718a278be859ba562040",
    "2b8f3a58204a4f8ccde198d66e99b4c014418a3223ce256c98900ae4a6811fd10f7eb84c2c",
);
const A_SEND_HASH: &str = "615cfb023a1c4823492743bdfd0b0a16dab3aa54e85df5d93655bc22a94b03ed";

// First ratchet chain (`C0 -> MK0/C1`) and its fixed production envelope.
const MK0: &str = "908b00a3cc03d1e4a6098b2a7dde6a595d520aa8f24f59d516934addbf748160";
const C1: &str = "afc83182044e41b1af470919498c5ffa3c5abda7dcca1f7dfb2278b0c0298083";
const NONCE0: &str = "2a4eb5c8ca388dfaef03b9d7";
const A1_HASH: &str = "0934dbd5be7a066b9034e52935e57f040a4fc00a5d9a422e5e41ca9976d36fbd";

// Second ratchet chain (`CB0 -> MK1/CB1`) after Bob's fixed DH ratchet.
const B0_PUB: &str = "4a4f8ccde198d66e99b4c014418a3223ce256c98900ae4a6811fd10f7eb84c2c";
const ROOT2: &str = "0339fae9a45c73cc752a66d934af40d2814db7233b6aaa1772e7f40369f81983";
const CB0: &str = "af5061e146439e6eca6704d747b2ea7e6a29506a4ba9ced81eb3005671937688";
const CB1: &str = "7e101f86d2f3c19b09fe011fafdefc82339d85e58b08dc13a1a243ccbbb529a9";
const MK1: &str = "0eab204e167e5eea97297ea5fd06166c9be844cf53ccaab8d152db9f88f24027";
const NONCE1: &str = "6fb71f5ffa6845a0c24c1fb3";
const B1_HASH: &str = "0633de1bb2c651da748edfbc6800e9a11dd3a4c4ca6ece46a00e82fb3a5eedc6";
const B2_HASH: &str = "547144adfabd5cbba8bf0904c2a789349f7cc262228fc2a44dc39953c55fe33e";

// Third ratchet chain (`CA1 -> MK2/CA2`) after Alice's fixed DH ratchet.
const A1_PUB: &str = "815fb6314405e007d04ed215c223d5cd4b799d07bb7189ad10dbf324ea534271";
const ROOT3: &str = "c91312e5030e9e91ac9def60124133b36d930cf1957b9325c89d384aeb852f57";
const CA1: &str = "d363f9d34a6a71ee074083e93fa121d2bd98a6c216a874e8d82e80d4c78e2254";
const CA2: &str = "4f4bcdec6adb4a2d20431f3ef28f613578bf294981be86c7a7b10a0a524dcd65";
const MK2: &str = "4edfe6a9f9a5aad8131b0389fd91bbcdb2826a9e795814e9d57cf2b3c65716c1";
const NONCE2: &str = "6f0c81f77f6246727ab9938c";
const A2_HASH: &str = "3c4dde3e40ee7d8c4af439eaf22eea4a7e11492e6d35d5c2f9c1632eea31f9fd";
const A3_HASH: &str = "23b797230aced54002a409b7616eda119d37e7cd3e01c8093f1d77c6750fb3b0";
const B3_HASH: &str = "b9bf35df27a920093cc8ce7ef74d81dc7155b5162e937fcc1a445ac710ef21fe";

// Fixed production envelopes for the three-message sequence.
const LIVE0: &str = concat!(
    "a301af010102020301045010ba682c8ad13513971e8b56881aab8b0500065048cca97f8993ffaebcac9728d7",
    "f94f7107000850998f025569842d8611ed3181b17bb698091b0000018bcfe5686e0af60bf60cf60d5032c115",
    "0e746c03314106e150ebd43f9e0ea30158204049502db92ca2342c3f92dac5d6de7c85db5df5407a5b4996ce",
    "39f2efb7e827020003000ff60259020065b6aac3686114614b3722be93b2f61dc2f7070ae83f4aa9e60012d4",
    "d75558a285e42c9772a8b5fc5fef8e40e8f4342c56caafec865995394effa8068fbfae9540a42fff9acc9120",
    "f68ed53ca558813dc77e6c2e642a53cdda02fcb5b90f4baf7f5b57a35b924718d829137ba4cfddcba57403af",
    "fc1b15ac9fe1680286768a4ab3690de033db16720bece46f45b4ae5cce0b044214b4a998165c846087d3d056",
    "9851377de9ce007e914626eaf30c7a3ad235d732199ebc4b978abc653241b2263a61aa4a2afabe8c70be6b3c",
    "f15ed0bcf8d1ac85ba1ca76704dc29d58012c5e267b5b0ef9f5b43dcdbbaae9914e5281c354caa83d0b90f60",
    "fbdb27953353b00fc71cea752d4788b3c3d348dc0dfb088d00440ef9d3081beb853fa5fd77c78ff55ba546a4",
    "80f409f2d2046491577a995de83b262b9b4a190d3629b83cfc9234cf172ee19b986342519d2da1463ecfa55e",
    "8850c299e142bda9a6ec8d2330f1b0e10908314acd6876625be14955502b9b8b079f00a134c82ca6c0675918",
    "5d877b8b92c94a57a01fe6ce8380ad137684fae9f11703053be99a192f36c6001f38c53f55a2c0df77011909",
    "dc55f3a5f889b2fb6440151995b2bb88f26f3181c3c4707e0bdbc114c3fc40265ccb2d44164e51b83408d3ab",
    "c33993db94778bf0c1b5477d76f01b2a65fd3c404b237e3b029ec9475aa34fcd4d413777a5e01f933f4067c8",
    "03f6",
);
const LIVE0_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400af010102020301045010ba682c8ad13513971e8b56",
    "881aab8b0500065048cca97f8993ffaebcac9728d7f94f7107000850998f025569842d8611ed3181b17bb698",
    "091b0000018bcfe5686e0af60bf60cf60d5032c1150e746c03314106e150ebd43f9e0ea30158204049502db9",
    "2ca2342c3f92dac5d6de7c85db5df5407a5b4996ce39f2efb7e827020003000ff6",
);
const LIVE0_MID: &str = "998f025569842d8611ed3181b17bb698";

const LIVE1: &str = concat!(
    "a301af010102020301045048cca97f8993ffaebcac9728d7f94f710500065010ba682c8ad13513971e8b5688",
    "1aab8b070008501a01ddee122378b87507834a97d637ea091b0000018bcfe568780af60bf60cf60d5032c115",
    "0e746c03314106e150ebd43f9e0ea30158204a4f8ccde198d66e99b4c014418a3223ce256c98900ae4a6811f",
    "d10f7eb84c2c020003000ff6025902008ad645ded696d4d3d3bbea5c6282f284fe09169d6e72f83a1b1e8fc2",
    "e6a5d3f09a44e6dd53378ee180b7f7255b877d89429db1da5963ad644a050697b0c9699c0ff76a12488d98e9",
    "7e3e6ea6b389d6b869f8a1b5ea0955613a89c2f092b7be6421e7f2e3a768d1f4ef110e14be091893617ff348",
    "5df4aefacf872988f6767b06a424c5480836aec429cfff8cc9eabc12454c4415e9783ea5bce26c5682c96324",
    "3fb1b3c5f9a27a206963b38379b7879cc9e4ec4f9e51fafb43588cc1c719cf2a50a3d0fda307a13d5541cb4d",
    "98d978ff1b77556828ab27269da512e3220a8540b24ab2c836394f7cafb572452c65f813acd924c34ba9e318",
    "393efede11f0893f21c7a459061bd3715485c6f5fa93151cdc56c6a86b5aa009e881655cd7f740c55f922eb1",
    "bc27bc77bfc3f80824fc18b221628fb0dd0480023ecd439f5c3a34f232d8902d1fd03c7385b00a019b679c2c",
    "955fadd831b66b40c89accc72136eb0011455f96821cff3a4e66cab553d74131e97a0582ae695f718e2958db",
    "da9fa1ec25687ec9cf1ca7a615214f19c9daa0b195cf97428a57bc3d6499ec0aebe01ea19dafc603f97f2bae",
    "527458a68daa44752fc657214c371d2fed68d3b60e56099847bf370d8fbad77d800cc70af65cd14144a59af6",
    "0e299f825a62e60c45ed22ce60f08371b55433945e915a31b5cc0f0dd4ccf55fc07ef61fc0736fbf60fc5d7a",
    "03f6",
);
const LIVE1_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400af010102020301045048cca97f8993ffaebcac9728",
    "d7f94f710500065010ba682c8ad13513971e8b56881aab8b070008501a01ddee122378b87507834a97d637ea",
    "091b0000018bcfe568780af60bf60cf60d5032c1150e746c03314106e150ebd43f9e0ea30158204a4f8ccde1",
    "98d66e99b4c014418a3223ce256c98900ae4a6811fd10f7eb84c2c020003000ff6",
);
const LIVE1_MID: &str = "1a01ddee122378b87507834a97d637ea";

const LIVE2: &str = concat!(
    "a301af010102020301045010ba682c8ad13513971e8b56881aab8b0500065048cca97f8993ffaebcac9728d7",
    "f94f7107000850c8ca935966465d8a7560ecb5d56737e6091b0000018bcfe568820af60bf60cf60d5032c115",
    "0e746c03314106e150ebd43f9e0ea3015820815fb6314405e007d04ed215c223d5cd4b799d07bb7189ad10db",
    "f324ea534271020103000ff602590200c9f3e0e248485751c64988e484b99daebd25ed945ea84e7e0ff38957",
    "f23b2dd8529f09f51193832dc50016a0f0bf2ad330c487d1e9b8eb0f592b9cc30d10c9023a57d6166adfb9e4",
    "a0040cb08b8b411e7316cba24669babfda73e1b0e33f22dc10d5d738e7d8c63746400e662cd98a7ee69ecf89",
    "2ed1acc3a01ca00cce940d0224e848b4f9071c63be9b7eb790a38b3174239127bd9075e18bba50c4bddfeab6",
    "c0dd74cb35c9ad86d4ced63097aa1c9ea1ad1b507ea857aa4b0c7a4bcf0fab58cca43febaa8aa024c6feee10",
    "03c8161ad58eab6a743cf776f5c1020a4195df59be342bdff55e65a52dba6a74ff3f43783b4f3e9aba30e945",
    "a4e3b2c598ce3db1e3fe33bd0de2a4da0b1e10bab044a31910a41af0f5a0fa129dd8958c30791d1a599b9142",
    "7b61770f565ecdad875a54dbccaa635f6d47fe740fd918950b77aaed3d10908cf2102f8ca8b5561e96f77f9b",
    "e99b5d10040bad6715784aa68a551669c91207f337dc074d2a161b67599c78d3934c38382293dc635ca110f3",
    "527f509bf3e454be128c1a14231d9f6507777b680f0353ea91343ad30c6876ff7ebcfc1f83676ca4eb67c678",
    "56ab41d226b8437787ac269a50d01ea9305d93d4ca7bf8bab353cd87617cf63a9a00afc7fafb7388507689bd",
    "91e4e247e2ce2586fd4dde750098f0cfd6de05213dd0574d8988ed220b7da8de659e32ff803cd184aadc92a6",
    "03f6",
);
const LIVE2_AAD: &str = concat!(
    "53796e612f76302e312f656e76656c6f70652d61616400af010102020301045010ba682c8ad13513971e8b56",
    "881aab8b0500065048cca97f8993ffaebcac9728d7f94f7107000850c8ca935966465d8a7560ecb5d56737e6",
    "091b0000018bcfe568820af60bf60cf60d5032c1150e746c03314106e150ebd43f9e0ea3015820815fb63144",
    "05e007d04ed215c223d5cd4b799d07bb7189ad10dbf324ea534271020103000ff6",
);
const LIVE2_MID: &str = "c8ca935966465d8a7560ecb5d56737e6";

const ALICE_SEED: [u8; 32] = [0x11; 32];
const ALICE_DH_SECRET: [u8; 32] = [0x12; 32];
const BOB_SEED: [u8; 32] = [0x21; 32];
const BOB_DH_SECRET: [u8; 32] = [0x22; 32];
const SPK_SECRET: [u8; 32] = [0x31; 32];
const OPK_SECRET: [u8; 32] = [0x41; 32];
const EK_SECRET: [u8; 32] = [0x51; 32];
const RK_SECRET: [u8; 32] = [0x61; 32];
const B0_SECRET: [u8; 32] = [0x62; 32];
const A1_SECRET: [u8; 32] = [0x63; 32];
const INIT_NONCE: [u8; 32] = [0x71; 32];
const SERVER_ID: [u8; 16] = [0x5a; 16];
const SPK_ID: u32 = 7;
const OPK_ID: u32 = 9;
const SPK_CREATED_AT: u64 = 1_700_000_000_000;
const SPK_EXPIRES_AT: u64 = 1_900_000_000_000;
const ALICE_DOC_TIME: u64 = 1_700_000_000_000;
const BOB_DOC_TIME: u64 = 1_700_000_000_001;
const INIT_TIME: u64 = 1_700_000_000_100;

fn alice_identity() -> Identity {
    Identity::from_secrets(ALICE_SEED, ALICE_DH_SECRET)
}

fn bob_identity() -> Identity {
    Identity::from_secrets(BOB_SEED, BOB_DH_SECRET)
}

fn hex_bytes(encoded: &str) -> Vec<u8> {
    hex::decode(encoded).expect("valid hex")
}

fn hex12(encoded: &str) -> [u8; 12] {
    hex_bytes(encoded).try_into().expect("12 bytes")
}

fn hex16(encoded: &str) -> [u8; 16] {
    hex_bytes(encoded).try_into().expect("16 bytes")
}

fn hex32(encoded: &str) -> [u8; 32] {
    hex_bytes(encoded).try_into().expect("32 bytes")
}

fn session_from_state(encoded: &str) -> Session {
    Session::from_state_bytes(&hex_bytes(encoded)).expect("valid session state")
}

fn envelope_from(encoded: &str) -> Envelope {
    Envelope::from_bytes(&hex_bytes(encoded)).expect("valid envelope")
}

fn state_hash(session: &Session) -> String {
    hex::encode(sha256(&session.to_state_bytes().expect("serialize state")))
}

fn assert_state_hash(session: &Session, expected: &str) {
    assert_eq!(state_hash(session), expected);
}

fn state_value(session: &Session) -> Value {
    cbor::decode(&session.to_state_bytes().expect("serialize state")).expect("canonical state")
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

fn padded_payload(payload: &[u8]) -> Vec<u8> {
    // The fixed payloads all use the smallest padding bucket.
    let bucket = 512_usize;
    let tag_len = 16_usize;
    let len_bytes = 4_usize;
    let padded_len = bucket - tag_len;
    let pad_len = padded_len - len_bytes - payload.len();
    let mut output = Vec::with_capacity(padded_len);
    output.extend_from_slice(payload);
    output.resize(output.len() + pad_len, 0);
    output.extend_from_slice(&u32::try_from(pad_len).expect("pad length").to_be_bytes());
    output
}

fn assert_message_key(envelope: &Envelope, message_key: &str, nonce: &str, payload: &[u8]) {
    let key = AeadKey::from_slice(&hex32(message_key)).expect("message key");
    let aad = envelope.associated_data().expect("associated data");
    let opened = key
        .open(&hex12(nonce), &aad, &envelope.ciphertext)
        .expect("expected message key opens the ciphertext");
    assert_eq!(opened, padded_payload(payload));
}

fn assert_ratchet_header(
    envelope: &Envelope,
    sender: &str,
    recipient: &str,
    dh_public: &str,
    previous_chain_length: u32,
    message_number: u32,
    timestamp: u64,
) {
    assert_eq!(envelope.header.version, ENVELOPE_VERSION);
    assert_eq!(envelope.header.kind, EnvelopeType::Ratchet);
    assert_eq!(envelope.header.suite, SUITE_CLASSIC);
    assert_eq!(
        envelope.header.sender,
        SynaId::from_hex(sender).expect("sender id")
    );
    assert_eq!(envelope.header.sender_device, V1_DEVICE_ID);
    assert_eq!(
        envelope.header.recipient,
        SynaId::from_hex(recipient).expect("recipient id")
    );
    assert_eq!(envelope.header.recipient_device, V1_DEVICE_ID);
    assert_eq!(envelope.header.timestamp, timestamp);
    assert_eq!(envelope.header.group_id, None);
    assert_eq!(envelope.header.group_epoch, None);
    assert_eq!(envelope.header.membership_hash, None);
    assert_eq!(envelope.header.session_id, Some(hex16(SESSION_ID)));
    assert_eq!(envelope.header.handshake, None);
    assert_eq!(
        envelope.header.ratchet,
        Some(RatchetHeader {
            dh_public: hex32(dh_public),
            previous_chain_length,
            message_number,
        })
    );
    assert_eq!(envelope.ciphertext.len(), 512);
    assert_eq!(
        envelope.associated_data().expect("associated data"),
        domain_separator(
            "envelope-aad",
            &envelope.header.to_bytes().expect("header bytes")
        )
    );
}

fn prekey_records(identity: &Identity) -> (SignedPreKeyRecord, OneTimePreKeyRecord) {
    let spk_public = X25519KeyPair::from_secret_bytes(&SPK_SECRET).public_bytes();
    let spk_payload = cbor::map(vec![
        (1, cbor::bytes(identity.syna_id().as_bytes())),
        (2, cbor::uint(u64::from(V1_DEVICE_ID))),
        (3, cbor::uint(u64::from(SPK_ID))),
        (4, cbor::bytes(&spk_public)),
        (5, cbor::uint(SPK_CREATED_AT)),
        (6, cbor::uint(SPK_EXPIRES_AT)),
    ])
    .expect("SPK payload");
    let spk = SignedPreKey {
        id: SPK_ID,
        public: spk_public,
        created_at: SPK_CREATED_AT,
        expires_at: SPK_EXPIRES_AT,
        signature: identity.sign_domain("spk", &cbor::encode(&spk_payload).expect("SPK encoding")),
        pq_signature: None,
    };
    let spk_record = SignedPreKeyRecord::restore(spk, &SPK_SECRET).expect("SPK record");

    let opk_public = X25519KeyPair::from_secret_bytes(&OPK_SECRET).public_bytes();
    let opk_payload = cbor::map(vec![
        (1, cbor::bytes(identity.syna_id().as_bytes())),
        (2, cbor::uint(u64::from(V1_DEVICE_ID))),
        (3, cbor::uint(u64::from(OPK_ID))),
        (4, cbor::bytes(&opk_public)),
    ])
    .expect("OPK payload");
    let opk = OneTimePreKey {
        id: OPK_ID,
        public: opk_public,
        signature: identity.sign_domain("opk", &cbor::encode(&opk_payload).expect("OPK encoding")),
        pq_signature: None,
    };
    let opk_record = OneTimePreKeyRecord::restore(opk, &OPK_SECRET).expect("OPK record");

    (spk_record, opk_record)
}

fn x3dh_transcript(
    alice: &Identity,
    alice_doc_bytes: &[u8],
    bob: &Identity,
    bob_doc_bytes: &[u8],
    handshake: &HandshakeHeader,
) -> Vec<u8> {
    let value = cbor::map(vec![
        (1, cbor::text("Syna/v0.1/init")),
        (2, cbor::uint(u64::from(SUITE_CLASSIC))),
        (3, cbor::bytes(alice.syna_id().as_bytes())),
        (4, cbor::uint(u64::from(V1_DEVICE_ID))),
        (5, cbor::bytes(&sha256(alice_doc_bytes))),
        (6, cbor::bytes(bob.syna_id().as_bytes())),
        (7, cbor::uint(u64::from(V1_DEVICE_ID))),
        (8, cbor::bytes(&sha256(bob_doc_bytes))),
        (9, cbor::bytes(&handshake.ephemeral_public)),
        (10, cbor::uint(u64::from(handshake.signed_prekey_id))),
        (11, cbor::bytes(&hex32(SPK_PUB))),
        (
            12,
            handshake
                .one_time_prekey_id
                .map_or(Value::Null, |id| cbor::uint(u64::from(id))),
        ),
        (
            13,
            handshake
                .one_time_prekey_id
                .map_or(Value::Null, |_| cbor::bytes(&hex32(OPK_PUB))),
        ),
        (14, cbor::bytes(&SERVER_ID)),
        (15, cbor::bytes(&handshake.init_nonce)),
        (16, cbor::bytes(&handshake.ratchet_public)),
    ])
    .expect("transcript map");
    cbor::encode(&value).expect("transcript encoding")
}

fn x3dh_ikm(alice: &Identity) -> Vec<u8> {
    let ek = X25519KeyPair::from_secret_bytes(&EK_SECRET);
    let mut ikm = vec![0xff_u8; 32];
    ikm.extend_from_slice(&ek.diffie_hellman(&hex32(SPK_PUB)).expect("DH1"));
    ikm.extend_from_slice(&alice.identity_dh(&hex32(SPK_PUB)).expect("DH2"));
    ikm.extend_from_slice(&ek.diffie_hellman(&hex32(OPK_PUB)).expect("DH3"));
    ikm.extend_from_slice(&alice.identity_dh(&hex32(OPK_PUB)).expect("DH4"));
    ikm
}

fn kdf_root(root: [u8; 32], shared: [u8; 32]) -> ([u8; 32], [u8; 32]) {
    let output = hkdf_sha256(
        Some(&root),
        &shared,
        &domain_separator("ratchet/root", &[]),
        64,
    )
    .expect("KDF_RK");
    let mut new_root = [0_u8; 32];
    let mut chain = [0_u8; 32];
    new_root.copy_from_slice(&output[..32]);
    chain.copy_from_slice(&output[32..]);
    (new_root, chain)
}

fn derive_session_id(sk: &[u8], th_pre: &[u8; 32]) -> [u8; 16] {
    let mut input = sk.to_vec();
    input.extend_from_slice(th_pre);
    let digest = hash_labeled("session-id", &input);
    let mut session_id = [0_u8; 16];
    session_id.copy_from_slice(&digest[..16]);
    session_id
}

#[test]
fn x3dh_handshake_known_answer() {
    let alice = alice_identity();
    let bob = bob_identity();
    let alice_doc = alice
        .document("Alice KAT", None, 0, ALICE_DOC_TIME)
        .expect("Alice document");
    let bob_doc = bob
        .document("Bob KAT", None, 0, BOB_DOC_TIME)
        .expect("Bob document");
    let (spk, opk) = prekey_records(&bob);
    let alice_doc_bytes = alice_doc.to_bytes().expect("Alice document bytes");
    let bob_doc_bytes = bob_doc.to_bytes().expect("Bob document bytes");

    assert_eq!(alice.syna_id().to_hex(), ALICE_ID);
    assert_eq!(bob.syna_id().to_hex(), BOB_ID);
    assert_eq!(
        X25519KeyPair::from_secret_bytes(&SPK_SECRET).public_bytes(),
        hex32(SPK_PUB)
    );
    assert_eq!(
        X25519KeyPair::from_secret_bytes(&OPK_SECRET).public_bytes(),
        hex32(OPK_PUB)
    );
    assert_eq!(
        X25519KeyPair::from_secret_bytes(&RK_SECRET).public_bytes(),
        hex32(RK_PUB)
    );

    let initiation = envelope_from(INIT_ENVELOPE);
    assert_eq!(
        hex::encode(initiation.to_bytes().expect("init envelope")),
        INIT_ENVELOPE
    );
    let handshake = initiation
        .header
        .handshake
        .clone()
        .expect("SESSION_INIT handshake");
    assert_eq!(initiation.header.kind, EnvelopeType::Init);
    assert_eq!(initiation.header.sender, alice.syna_id());
    assert_eq!(initiation.header.recipient, bob.syna_id());
    assert_eq!(initiation.header.timestamp, INIT_TIME);
    assert_eq!(initiation.header.session_id, Some(hex16(SESSION_ID)));
    assert_eq!(handshake.identity_doc, alice_doc_bytes);
    assert_eq!(
        handshake.ephemeral_public,
        X25519KeyPair::from_secret_bytes(&EK_SECRET).public_bytes()
    );
    assert_eq!(handshake.signed_prekey_id, SPK_ID);
    assert_eq!(handshake.one_time_prekey_id, Some(OPK_ID));
    assert_eq!(handshake.init_nonce, INIT_NONCE);
    assert_eq!(handshake.ratchet_public, hex32(RK_PUB));
    assert_eq!(hex::encode(initiation.associated_data().unwrap()), INIT_AAD);

    let transcript = x3dh_transcript(&alice, &alice_doc_bytes, &bob, &bob_doc_bytes, &handshake);
    let th_pre = hash_labeled("transcript", &transcript);
    assert_eq!(hex::encode(th_pre), TH_PRE);
    let salt = hash_labeled("x3dh/salt", &th_pre);
    let sk = hkdf_sha256(
        Some(&salt),
        &x3dh_ikm(&alice),
        &domain_separator("x3dh/sk", &th_pre),
        32,
    )
    .expect("X3DH SK");
    assert_eq!(hex::encode(&sk), SK);
    assert_eq!(hex::encode(derive_session_id(&sk, &th_pre)), SESSION_ID);
    let init_nonce = hkdf_expand(
        &sk,
        &domain_separator("init-nonce", &handshake.init_nonce),
        12,
    )
    .expect("init nonce");
    assert_eq!(hex::encode(&init_nonce), INIT_NONCE_AEAD);
    let init_payload = AeadKey::from_slice(&sk)
        .expect("SK key")
        .open(
            &hex12(INIT_NONCE_AEAD),
            &hex_bytes(INIT_AAD),
            &initiation.ciphertext,
        )
        .expect("init payload decrypts");
    assert_eq!(hex::encode(init_payload), INIT_PAYLOAD);

    let rk = X25519KeyPair::from_secret_bytes(&RK_SECRET);
    let (root, send_chain) = kdf_root(
        hex32(SK),
        rk.diffie_hellman(&hex32(SPK_PUB)).expect("handshake DH"),
    );
    assert_eq!(hex::encode(root), ROOT);
    assert_eq!(hex::encode(send_chain), SEND_CHAIN);

    let bundle = PreKeyBundle {
        version: PREKEY_BUNDLE_VERSION,
        syna_id: bob.syna_id(),
        device_id: V1_DEVICE_ID,
        identity_doc: bob_doc_bytes.clone(),
        signed_prekey: spk.public.clone(),
        one_time_prekey: Some(opk.public.clone()),
        server_id: SERVER_ID,
        pq_signed_prekey: None,
        pq_one_time_prekey: None,
    };
    bundle
        .verify(&SERVER_ID, 2)
        .expect("fixed prekey bundle verifies");

    let bob_session = session::accept(&bob, &bob_doc, &spk, Some(&opk), &initiation, &SERVER_ID, 2)
        .expect("fixed SESSION_INIT accepted");
    assert_eq!(bob_session.session_id(), hex16(SESSION_ID));
    assert_eq!(bob_session.peer_id(), alice.syna_id());
    let responder_state = bob_session.to_state_bytes().expect("responder state");
    assert_eq!(hex::encode(&responder_state), B0_ACCEPT_STATE);
    assert_state_hash(&bob_session, B0_ACCEPT_HASH);

    let state = cbor::decode(&responder_state).expect("canonical responder state");
    assert_eq!(
        map_keys(&state),
        (1..=16).chain(18..=18).collect::<Vec<u64>>()
    );
    assert_eq!(cbor::require_uint(&state, 1).unwrap(), 1);
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 2).unwrap()),
        SESSION_ID
    );
    assert_eq!(hex::encode(cbor::require_bytes(&state, 3).unwrap()), BOB_ID);
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 4).unwrap()),
        ALICE_ID
    );
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT);
    assert_eq!(cbor::optional_bytes(&state, 6).unwrap(), None);
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 7).unwrap().unwrap()),
        SEND_CHAIN
    );
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 0);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 0);
    assert_eq!(cbor::require_uint(&state, 10).unwrap(), 0);
    assert_eq!(cbor::optional_bytes(&state, 11).unwrap(), None);
    assert_eq!(cbor::optional_bytes(&state, 12).unwrap(), None);
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 13).unwrap().unwrap()),
        RK_PUB
    );
    assert!(cbor::require_array(&state, 14).unwrap().is_empty());
    let used = cbor::require_array(&state, 15).unwrap();
    assert_eq!(used, &[Value::Bytes(hex_bytes(RK_PUB))]);

    let mut wrong_session = initiation.clone();
    wrong_session.header.session_id = Some([0_u8; 16]);
    assert!(matches!(
        session::accept(
            &bob,
            &bob_doc,
            &spk,
            Some(&opk),
            &wrong_session,
            &SERVER_ID,
            2,
        ),
        Err(SessionError::InvalidHandshake)
    ));
}

#[test]
fn session_state_serialization_round_trip() {
    for (encoded, expected_hash) in [
        (A0_STATE, A0_HASH),
        (B0_STATE, B0_HASH),
        (B0_ACCEPT_STATE, B0_ACCEPT_HASH),
        (B_SEND_STATE, B_SEND_HASH),
        (A_SEND_STATE, A_SEND_HASH),
    ] {
        let session = Session::from_state_bytes(&hex_bytes(encoded)).expect("fixed state loads");
        let bytes = session.to_state_bytes().expect("state serializes");
        assert_eq!(hex::encode(&bytes), encoded);
        assert_eq!(hex::encode(sha256(&bytes)), expected_hash);
    }

    let alice = session_from_state(A0_STATE);
    assert_eq!(alice.session_id(), hex16(SESSION_ID));
    assert_eq!(alice.peer_id(), SynaId::from_hex(BOB_ID).unwrap());
    let state = state_value(&alice);
    assert_eq!(map_keys(&state), (1..=15).collect::<Vec<u64>>());
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 2).unwrap()),
        SESSION_ID
    );
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 3).unwrap()),
        ALICE_ID
    );
    assert_eq!(hex::encode(cbor::require_bytes(&state, 4).unwrap()), BOB_ID);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT);
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 6).unwrap().unwrap()),
        SEND_CHAIN
    );
    assert_eq!(cbor::optional_bytes(&state, 7).unwrap(), None);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 0);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 0);
    assert_eq!(cbor::require_uint(&state, 10).unwrap(), 0);
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 11).unwrap().unwrap()),
        "6161616161616161616161616161616161616161616161616161616161616161"
    );
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 12).unwrap().unwrap()),
        RK_PUB
    );
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 13).unwrap().unwrap()),
        SPK_PUB
    );
    assert!(cbor::require_array(&state, 14).unwrap().is_empty());
    let used = cbor::require_array(&state, 15).unwrap();
    assert_eq!(used, &[Value::Bytes(hex_bytes(SPK_PUB))]);

    let bob_send = session_from_state(B_SEND_STATE);
    let state = state_value(&bob_send);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT2);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 6).unwrap()), CB0);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 7).unwrap()), C1);
    assert_eq!(
        cbor::optional_bytes(&state, 11).unwrap(),
        Some(&B0_SECRET[..])
    );
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 12).unwrap().unwrap()),
        B0_PUB
    );

    let alice_send = session_from_state(A_SEND_STATE);
    let state = state_value(&alice_send);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT3);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 6).unwrap()), CA1);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 7).unwrap()), CB1);
    assert_eq!(
        cbor::optional_bytes(&state, 11).unwrap(),
        Some(&A1_SECRET[..])
    );
    assert_eq!(
        hex::encode(cbor::optional_bytes(&state, 12).unwrap().unwrap()),
        A1_PUB
    );

    let mut evolved = session_from_state(A0_STATE);
    let _ = evolved
        .encrypt(b"first ratchet message", 1_700_000_000_110)
        .expect("encrypt");
    assert_state_hash(&evolved, A1_HASH);
    let evolved_bytes = evolved.to_state_bytes().expect("evolved state");
    let restored = Session::from_state_bytes(&evolved_bytes).expect("evolved state loads");
    assert_eq!(restored.to_state_bytes().unwrap(), evolved_bytes);
    assert_eq!(restored.session_id(), hex16(SESSION_ID));
    assert_eq!(restored.peer_id(), SynaId::from_hex(BOB_ID).unwrap());
}

#[test]
fn first_ratchet_message_known_answer() {
    let mut alice = session_from_state(A0_STATE);
    let live = alice
        .encrypt(b"first ratchet message", 1_700_000_000_110)
        .expect("encrypt");
    assert_ratchet_header(&live, ALICE_ID, BOB_ID, RK_PUB, 0, 0, 1_700_000_000_110);
    assert_message_key(&live, MK0, NONCE0, b"first ratchet message");
    assert_state_hash(&alice, A1_HASH);

    let state = state_value(&alice);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 6).unwrap()), C1);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 1);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 0);

    let fixed = envelope_from(LIVE0);
    assert_eq!(hex::encode(fixed.to_bytes().unwrap()), LIVE0);
    assert_eq!(hex::encode(fixed.associated_data().unwrap()), LIVE0_AAD);
    assert_eq!(
        fixed.header.message_id,
        MessageId::from_bytes(hex16(LIVE0_MID))
    );
    assert_ratchet_header(&fixed, ALICE_ID, BOB_ID, RK_PUB, 0, 0, 1_700_000_000_110);
    assert_message_key(&fixed, MK0, NONCE0, b"first ratchet message");

    let mut bob = session_from_state(B0_STATE);
    assert_eq!(
        bob.decrypt(&fixed).expect("decrypt"),
        b"first ratchet message"
    );
    assert_state_hash(&bob, B1_HASH);
    let state = state_value(&bob);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 7).unwrap()), C1);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 0);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 1);
}

#[test]
fn fixed_three_message_dh_ratchet_sequence() {
    let live0 = envelope_from(LIVE0);
    let live1 = envelope_from(LIVE1);
    let live2 = envelope_from(LIVE2);

    assert_eq!(hex::encode(live0.to_bytes().unwrap()), LIVE0);
    assert_eq!(hex::encode(live1.to_bytes().unwrap()), LIVE1);
    assert_eq!(hex::encode(live2.to_bytes().unwrap()), LIVE2);
    assert_eq!(
        X25519KeyPair::from_secret_bytes(&B0_SECRET).public_bytes(),
        hex32(B0_PUB)
    );
    assert_eq!(
        X25519KeyPair::from_secret_bytes(&A1_SECRET).public_bytes(),
        hex32(A1_PUB)
    );
    assert_eq!(hex::encode(live1.associated_data().unwrap()), LIVE1_AAD);
    assert_eq!(hex::encode(live2.associated_data().unwrap()), LIVE2_AAD);
    assert_eq!(
        live1.header.message_id,
        MessageId::from_bytes(hex16(LIVE1_MID))
    );
    assert_eq!(
        live2.header.message_id,
        MessageId::from_bytes(hex16(LIVE2_MID))
    );
    assert_ratchet_header(&live1, BOB_ID, ALICE_ID, B0_PUB, 0, 0, 1_700_000_000_120);
    assert_ratchet_header(&live2, ALICE_ID, BOB_ID, A1_PUB, 1, 0, 1_700_000_000_130);
    assert_message_key(&live1, MK1, NONCE1, b"second ratchet message");
    assert_message_key(&live2, MK2, NONCE2, b"third ratchet message");

    let mut bob = session_from_state(B0_STATE);
    assert_eq!(bob.decrypt(&live0).expect("m0"), b"first ratchet message");
    assert_state_hash(&bob, B1_HASH);

    let mut alice = session_from_state(A0_STATE);
    let _ = alice
        .encrypt(b"first ratchet message", 1_700_000_000_110)
        .expect("m0 send");
    assert_state_hash(&alice, A1_HASH);
    assert_eq!(
        alice.decrypt(&live1).expect("m1"),
        b"second ratchet message"
    );
    assert_state_hash(&alice, A2_HASH);
    let state = state_value(&alice);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT2);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 7).unwrap()), CB1);
    assert_eq!(cbor::optional_bytes(&state, 6).unwrap(), None);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 1);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 1);
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 13).unwrap()),
        B0_PUB
    );

    let mut bob_send = session_from_state(B_SEND_STATE);
    let _ = bob_send
        .encrypt(b"second ratchet message", 1_700_000_000_120)
        .expect("m1 send");
    assert_state_hash(&bob_send, B2_HASH);
    assert_eq!(
        bob_send.decrypt(&live2).expect("m2"),
        b"third ratchet message"
    );
    assert_state_hash(&bob_send, B3_HASH);
    let state = state_value(&bob_send);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 5).unwrap()), ROOT3);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 7).unwrap()), CA2);
    assert_eq!(cbor::optional_bytes(&state, 6).unwrap(), None);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 1);
    assert_eq!(cbor::require_uint(&state, 9).unwrap(), 1);
    assert_eq!(
        hex::encode(cbor::require_bytes(&state, 13).unwrap()),
        A1_PUB
    );
}

#[test]
fn encryption_message_keys_headers_and_state_are_stable() {
    let mut alice = session_from_state(A0_STATE);
    let first = alice
        .encrypt(b"first ratchet message", 1_700_000_000_110)
        .expect("m0");
    assert_ratchet_header(&first, ALICE_ID, BOB_ID, RK_PUB, 0, 0, 1_700_000_000_110);
    assert_message_key(&first, MK0, NONCE0, b"first ratchet message");
    assert_state_hash(&alice, A1_HASH);

    let mut bob = session_from_state(B_SEND_STATE);
    let second = bob
        .encrypt(b"second ratchet message", 1_700_000_000_120)
        .expect("m1");
    assert_ratchet_header(&second, BOB_ID, ALICE_ID, B0_PUB, 0, 0, 1_700_000_000_120);
    assert_message_key(&second, MK1, NONCE1, b"second ratchet message");
    assert_state_hash(&bob, B2_HASH);

    let mut alice = session_from_state(A_SEND_STATE);
    let third = alice
        .encrypt(b"third ratchet message", 1_700_000_000_130)
        .expect("m2");
    assert_ratchet_header(&third, ALICE_ID, BOB_ID, A1_PUB, 1, 0, 1_700_000_000_130);
    assert_message_key(&third, MK2, NONCE2, b"third ratchet message");
    assert_state_hash(&alice, A3_HASH);
    let state = state_value(&alice);
    assert_eq!(hex::encode(cbor::require_bytes(&state, 6).unwrap()), CA2);
    assert_eq!(cbor::require_uint(&state, 8).unwrap(), 1);
    assert_eq!(cbor::require_uint(&state, 10).unwrap(), 1);

    let mut receiver = session_from_state(B_SEND_STATE);
    let _ = receiver
        .encrypt(b"second ratchet message", 1_700_000_000_120)
        .expect("m1 send");
    assert_state_hash(&receiver, B2_HASH);
    assert_eq!(
        receiver.decrypt(&third).expect("m2"),
        b"third ratchet message"
    );
    assert_state_hash(&receiver, B3_HASH);
}

#[test]
fn negative_session_binding_and_replay() {
    let fixed = envelope_from(LIVE0);
    let mut bob = session_from_state(B0_STATE);

    let mut wrong_session = fixed.clone();
    wrong_session.header.session_id = Some([0_u8; 16]);
    assert!(matches!(
        bob.decrypt(&wrong_session),
        Err(SessionError::PartyMismatch)
    ));
    assert_state_hash(&bob, B0_HASH);

    let mut wrong_header = fixed.clone();
    wrong_header.header.timestamp += 1;
    let wrong_aad = wrong_header.associated_data().expect("wrong AAD");
    assert_ne!(hex::encode(&wrong_aad), LIVE0_AAD);
    assert!(
        AeadKey::from_slice(&hex32(MK0))
            .unwrap()
            .open(&hex12(NONCE0), &wrong_aad, &fixed.ciphertext)
            .is_err()
    );
    assert!(matches!(
        bob.decrypt(&wrong_header),
        Err(SessionError::Authentication)
    ));
    assert_state_hash(&bob, B0_HASH);

    let mut wrong_number = fixed.clone();
    wrong_number
        .header
        .ratchet
        .as_mut()
        .expect("ratchet header")
        .message_number = 1;
    assert!(matches!(
        bob.decrypt(&wrong_number),
        Err(SessionError::Authentication)
    ));
    assert_state_hash(&bob, B0_HASH);

    let mut tampered = fixed.clone();
    tampered.ciphertext[0] ^= 1;
    assert!(matches!(
        bob.decrypt(&tampered),
        Err(SessionError::Authentication)
    ));
    assert_state_hash(&bob, B0_HASH);

    assert_eq!(
        bob.decrypt(&fixed).expect("first delivery"),
        b"first ratchet message"
    );
    assert_state_hash(&bob, B1_HASH);
    let before_replay = bob.to_state_bytes().expect("state before replay");
    assert!(matches!(
        bob.decrypt(&fixed),
        Err(SessionError::ReplayWindow)
    ));
    assert_eq!(bob.to_state_bytes().unwrap(), before_replay);

    let mut restored = Session::from_state_bytes(&before_replay).expect("restored state");
    assert!(matches!(
        restored.decrypt(&fixed),
        Err(SessionError::ReplayWindow)
    ));
    assert_eq!(restored.to_state_bytes().unwrap(), before_replay);
}
