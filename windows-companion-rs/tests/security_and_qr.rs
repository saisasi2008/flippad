//! Crypto, host identity, device registry, and QR generator tests ported 1:1
//! from `windows-companion/test/security-and-qr.test.js`.

use std::fs;
use std::path::{Path, PathBuf};

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use flippad_companion::crypto::{CryptoError, EncryptedSession, load_or_create_host_identity};
use flippad_companion::qr::{build_connect_uri, encode_qr, render_ascii_qr, render_svg_qr};
use flippad_companion::registry::DeviceRegistry;
use serde_json::json;
use uuid::Uuid;

type TestResult = Result<(), Box<dyn std::error::Error>>;

struct TempDir(PathBuf);

impl TempDir {
    fn new(prefix: &str) -> Result<Self, std::io::Error> {
        let path = std::env::temp_dir().join(format!("{prefix}-{}", Uuid::new_v4()));
        fs::create_dir_all(&path)?;
        Ok(Self(path))
    }

    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn is_fingerprint_format(fp: &str) -> bool {
    let parts: Vec<&str> = fp.split(':').collect();
    parts.len() == 8
        && parts.iter().all(|p| {
            p.len() == 2
                && p.bytes()
                    .all(|b| b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
        })
}

#[test]
fn encrypted_session_ecdh_aes_gcm_round_trip_and_replay_reject() -> TestResult {
    let mut pc = EncryptedSession::new();
    let mut phone = EncryptedSession::new();

    let phone_pub = phone.public_key_spki_b64().to_string();
    let pc_pub = pc.public_key_spki_b64().to_string();
    pc.establish_from_peer_spki_b64(&phone_pub)?;
    phone.establish_from_peer_spki_b64(&pc_pub)?;

    assert!(pc.is_established());
    assert!(phone.is_established());

    let payload = json!({ "t": "mouse", "dx": 15, "dy": -8, "btn": 1 });
    let env1 = phone.encrypt_json(&payload)?;
    assert_eq!(env1.t, "enc");
    assert_eq!(env1.seq, 1);

    let dec1 = pc.decrypt_envelope(&env1)?;
    assert_eq!(dec1, payload);

    // Replay of seq=1 must fail
    assert_eq!(pc.decrypt_envelope(&env1), Err(CryptoError::Replay));

    // Tampered ciphertext must fail authentication tag check
    let mut tampered = phone.encrypt_json(&json!({ "t": "text", "s": "secret" }))?;
    tampered.ct = STANDARD.encode(b"corrupted");
    assert_eq!(
        pc.decrypt_envelope(&tampered),
        Err(CryptoError::DecryptFailed)
    );
    Ok(())
}

#[test]
fn load_or_create_host_identity_persists_stable_tofu_fingerprint() -> TestResult {
    let dir = TempDir::new("flippad-id")?;
    let id1 = load_or_create_host_identity(Some(dir.path()))?;
    let id2 = load_or_create_host_identity(Some(dir.path()))?;
    assert_eq!(id1.fingerprint, id2.fingerprint);
    assert!(
        is_fingerprint_format(&id1.fingerprint),
        "unexpected fingerprint format: {}",
        id1.fingerprint
    );
    Ok(())
}

#[test]
fn device_registry_pairs_verifies_renames_and_revokes_persistently() -> TestResult {
    let dir = TempDir::new("flippad-reg")?;
    let mut reg = DeviceRegistry::load(Some(dir.path()));
    let (device, auth_token) = reg.pair_device(
        Some("test-phone"),
        Some("My Phone"),
        None,
        Some("AA:BB:CC:DD:EE:FF:00:11"),
    );
    assert_eq!(device.name, "My Phone");

    // Reload from disk
    let mut reg2 = DeviceRegistry::load(Some(dir.path()));
    assert!(reg2.verify_token("test-phone", &auth_token).is_some());
    assert!(reg2.verify_token("test-phone", "wrong-token").is_none());

    reg2.rename_device("test-phone", "Test Phone Pro");
    assert_eq!(reg2.list_devices()[0].name, "Test Phone Pro");

    assert!(reg2.revoke_device("test-phone"));
    assert!(reg2.verify_token("test-phone", &auth_token).is_none());
    Ok(())
}

#[test]
fn qr_generator_builds_valid_matrix_ascii_and_svg() -> TestResult {
    let uri = build_connect_uri(
        Some("192.168.1.42"),
        Some("100.64.0.12"),
        37_284,
        37_285,
        Some("4821"),
        Some("AA:BB:CC:DD:EE:FF:00:11"),
        Some("TEST-PC"),
    );
    assert!(uri.starts_with("flippad://connect?"));
    let matrix = encode_qr(&uri)?;
    assert!((4..=10).contains(&matrix.version));
    assert_eq!(matrix.size, usize::from(matrix.version) * 4 + 17);

    let ascii = render_ascii_qr(&uri, 2)?;
    assert!(ascii.contains('█'));

    let svg = render_svg_qr(&uri, 3, "#FF8C00", "#0B0B0D")?;
    assert!(svg.starts_with("<svg ") && svg.ends_with("</svg>"));
    Ok(())
}
