//! P-256 ECDH, ECDSA-SHA256 transcript signing, HKDF-SHA256, AES-256-GCM
//! session encryption, 128-bit sliding anti-replay window, and persistent host
//! identity management (`host-identity.json`).

use std::fmt::{self, Write as _};
use std::fs;
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

use aes_gcm::Aes256Gcm;
use aes_gcm::aead::{AeadInPlace, KeyInit};
use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use hkdf::Hkdf;
use p256::ecdsa::signature::{Signer as _, Verifier as _};
use p256::ecdsa::{DerSignature, SigningKey, VerifyingKey};
use p256::pkcs8::{
    DecodePrivateKey as _, DecodePublicKey as _, EncodePrivateKey as _, EncodePublicKey as _,
    LineEnding,
};
use p256::{PublicKey, SecretKey};
use rand::RngCore as _;
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest as _, Sha256};

/// HKDF-SHA256 salt shared with Android `FlipPadCrypto.kt`.
pub const HKDF_SALT: &[u8] = b"flippad-v2-salt";

/// HKDF-SHA256 info label shared with Android `FlipPadCrypto.kt`.
pub const HKDF_INFO: &[u8] = b"flippad-v2-aes256gcm";

/// Domain-separation prefix for the ECDSA-signed ECDH handshake transcript.
pub const ECDH_TRANSCRIPT_PREFIX: &str = "flippad-ecdh-v1";

/// AES-256-GCM nonce/IV length in bytes.
pub const IV_LEN: usize = 12;

/// AES-256-GCM detached authentication tag length in bytes.
pub const TAG_LEN: usize = 16;

const CURVE_NAME: &str = "prime256v1";
const IDENTITY_FILE: &str = "host-identity.json";
const SESSION_KEY_LEN: usize = 32;
const DPAPI_PREFIX: &str = "dpapi:";

/// Errors produced by session crypto, key decoding, or identity persistence.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CryptoError {
    Replay,
    NotEstablished,
    InvalidEnvelope(String),
    InvalidKey(String),
    DecryptFailed,
    EncryptFailed,
    SignFailed,
    Io(String),
}

impl fmt::Display for CryptoError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::Replay => f.write_str("REPLAY"),
            Self::NotEstablished => f.write_str("ECDH session not established"),
            Self::InvalidEnvelope(msg) => write!(f, "invalid envelope: {msg}"),
            Self::InvalidKey(msg) => write!(f, "invalid key: {msg}"),
            Self::DecryptFailed => f.write_str("encrypted frame rejected"),
            Self::EncryptFailed => f.write_str("encryption failed"),
            Self::SignFailed => f.write_str("ECDSA signing failed"),
            Self::Io(msg) => write!(f, "identity I/O error: {msg}"),
        }
    }
}

impl std::error::Error for CryptoError {}

/// Persistent P-256 host identity stored at `<dataDir>/host-identity.json`.
#[derive(Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct HostIdentity {
    pub curve: String,
    pub public_key_pem: String,
    pub private_key_pem: String,
    pub public_key_spki_b64: String,
    pub fingerprint: String,
    pub created_at: String,
}

impl Drop for HostIdentity {
    fn drop(&mut self) {
        zeroize_string(&mut self.private_key_pem);
    }
}

impl fmt::Debug for HostIdentity {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("HostIdentity")
            .field("curve", &self.curve)
            .field("public_key_pem", &self.public_key_pem)
            .field("private_key_pem", &"[redacted]")
            .field("public_key_spki_b64", &self.public_key_spki_b64)
            .field("fingerprint", &self.fingerprint)
            .field("created_at", &self.created_at)
            .finish()
    }
}

impl HostIdentity {
    /// Derives the 16-char lowercase hex `hostId` from `fingerprint`.
    pub fn host_id(&self) -> String {
        self.fingerprint.replace(':', "").to_lowercase()
    }
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RawHostIdentity {
    #[serde(default)]
    curve: String,
    #[serde(default)]
    public_key_pem: String,
    #[serde(default)]
    private_key_pem: String,
    #[serde(default)]
    fingerprint: String,
    #[serde(default)]
    created_at: String,
}

impl Drop for RawHostIdentity {
    fn drop(&mut self) {
        zeroize_string(&mut self.private_key_pem);
    }
}

/// Wire JSON envelope `{ "t": "enc", "seq": 1, "iv": "...", "ct": "...", "tag": "..." }`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct EncryptedEnvelope {
    pub t: String,
    pub seq: u32,
    pub iv: String,
    pub ct: String,
    pub tag: String,
}

/// Per-session ephemeral P-256 ECDH + AES-256-GCM transport state with a
/// 128-bit sliding anti-replay window.
pub struct EncryptedSession {
    secret: SecretKey,
    pub_key_spki_b64: String,
    cipher: Option<Aes256Gcm>,
    established_at: Option<Instant>,
    tx_seq: u32,
    rx_high_water: u32,
    rx_window_mask: u128,
}

impl fmt::Debug for EncryptedSession {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("EncryptedSession")
            .field("pub_key_spki_b64", &self.pub_key_spki_b64)
            .field("established", &self.cipher.is_some())
            .field("tx_seq", &self.tx_seq)
            .field("rx_high_water", &self.rx_high_water)
            .field("rx_window_mask", &self.rx_window_mask)
            .finish()
    }
}

impl Default for EncryptedSession {
    fn default() -> Self {
        Self::new()
    }
}

impl EncryptedSession {
    pub fn new() -> Self {
        let secret = SecretKey::random(&mut OsRng);
        let pub_key_spki_b64 = secret
            .public_key()
            .to_public_key_der()
            .map(|der| STANDARD.encode(der.as_bytes()))
            .unwrap_or_default();
        Self {
            secret,
            pub_key_spki_b64,
            cipher: None,
            established_at: None,
            tx_seq: 0,
            rx_high_water: 0,
            rx_window_mask: 0,
        }
    }

    pub fn public_key_spki_b64(&self) -> &str {
        &self.pub_key_spki_b64
    }

    pub fn is_established(&self) -> bool {
        self.cipher.is_some()
    }

    /// Returns `true` when the established session exceeds `max_age` or `max_msgs`
    /// and should be re-keyed via a fresh ECDH handshake.
    pub fn needs_rekey(&self, max_age: std::time::Duration, max_msgs: u32) -> bool {
        let Some(at) = self.established_at else {
            return false;
        };
        at.elapsed() >= max_age || self.tx_seq >= max_msgs
    }

    pub fn establish_from_peer_spki_b64(&mut self, peer_spki_b64: &str) -> Result<(), CryptoError> {
        let peer_der = decode_base64_strict(peer_spki_b64)?;
        let peer_pub = PublicKey::from_public_key_der(&peer_der)
            .map_err(|e| CryptoError::InvalidKey(format!("invalid P-256 SPKI public key: {e}")))?;

        let shared_secret =
            p256::ecdh::diffie_hellman(self.secret.to_nonzero_scalar(), peer_pub.as_affine());
        let hk = Hkdf::<Sha256>::new(Some(HKDF_SALT), shared_secret.raw_secret_bytes().as_ref());
        let mut key_bytes = [0u8; SESSION_KEY_LEN];
        let expand_res = hk.expand(HKDF_INFO, &mut key_bytes);
        if expand_res.is_err() {
            zeroize_bytes(&mut key_bytes);
            return Err(CryptoError::InvalidKey("HKDF-SHA256 expand failed".into()));
        }
        let cipher_res = Aes256Gcm::new_from_slice(&key_bytes);
        zeroize_bytes(&mut key_bytes);
        let cipher = cipher_res
            .map_err(|_| CryptoError::InvalidKey("AES-256-GCM key init failed".into()))?;

        // Reset TX counter and sliding anti-replay window on session (re-)establishment.
        self.tx_seq = 0;
        self.rx_high_water = 0;
        self.rx_window_mask = 0;
        self.established_at = Some(Instant::now());
        self.cipher = Some(cipher);
        Ok(())
    }

    pub fn encrypt_json(&mut self, value: &Value) -> Result<EncryptedEnvelope, CryptoError> {
        let cipher = self.cipher.as_ref().ok_or(CryptoError::NotEstablished)?;
        let seq = self
            .tx_seq
            .checked_add(1)
            .ok_or(CryptoError::EncryptFailed)?;
        let mut buf = serde_json::to_vec(value).map_err(|_| CryptoError::EncryptFailed)?;

        let mut iv = [0u8; IV_LEN];
        OsRng.fill_bytes(&mut iv);
        let aad = seq.to_be_bytes();

        let tag = cipher
            .encrypt_in_place_detached(&iv.into(), &aad, &mut buf)
            .map_err(|_| CryptoError::EncryptFailed)?;
        self.tx_seq = seq;

        Ok(EncryptedEnvelope {
            t: String::from("enc"),
            seq,
            iv: STANDARD.encode(iv),
            ct: STANDARD.encode(&buf),
            tag: STANDARD.encode(tag),
        })
    }

    pub fn decrypt_envelope(&mut self, env: &EncryptedEnvelope) -> Result<Value, CryptoError> {
        if self.cipher.is_none() {
            return Err(CryptoError::NotEstablished);
        }
        if env.t != "enc" {
            return Err(CryptoError::InvalidEnvelope(
                "expected envelope type 'enc'".into(),
            ));
        }
        self.check_replay_window(env.seq)?;

        let iv = decode_base64_strict(&env.iv)
            .map_err(|_| CryptoError::InvalidEnvelope("invalid IV base64".into()))?;
        let tag = decode_base64_strict(&env.tag)
            .map_err(|_| CryptoError::InvalidEnvelope("invalid tag base64".into()))?;
        let iv: [u8; IV_LEN] = iv.try_into().map_err(|_| {
            CryptoError::InvalidEnvelope("malformed IV or authentication tag length".into())
        })?;
        let tag: [u8; TAG_LEN] = tag.try_into().map_err(|_| {
            CryptoError::InvalidEnvelope("malformed IV or authentication tag length".into())
        })?;
        let mut ct = decode_base64_strict(&env.ct)
            .map_err(|_| CryptoError::InvalidEnvelope("invalid ciphertext base64".into()))?;

        let aad = env.seq.to_be_bytes();
        let cipher = self.cipher.as_ref().ok_or(CryptoError::NotEstablished)?;
        cipher
            .decrypt_in_place_detached(&iv.into(), &aad, &mut ct, &tag.into())
            .map_err(|_| CryptoError::DecryptFailed)?;

        // Commit sliding anti-replay window ONLY after GCM authentication succeeds.
        self.commit_replay_window(env.seq)?;

        serde_json::from_slice(&ct)
            .map_err(|_| CryptoError::InvalidEnvelope("invalid decrypted JSON".into()))
    }

    pub fn decrypt_value(&mut self, value: &Value) -> Result<Value, CryptoError> {
        if self.cipher.is_none() {
            return Err(CryptoError::NotEstablished);
        }
        let obj = value
            .as_object()
            .ok_or_else(|| CryptoError::InvalidEnvelope("envelope must be an object".into()))?;
        let t = obj
            .get("t")
            .and_then(Value::as_str)
            .ok_or_else(|| CryptoError::InvalidEnvelope("missing string field 't'".into()))?;
        if t != "enc" {
            return Err(CryptoError::InvalidEnvelope(
                "expected envelope type 'enc'".into(),
            ));
        }

        let seq = match obj.get("seq") {
            Some(Value::Number(n)) => {
                let raw = n.as_u64().ok_or_else(|| {
                    CryptoError::InvalidEnvelope(
                        "field 'seq' must be a positive u32 integer".into(),
                    )
                })?;
                if raw == 0 || raw > u64::from(u32::MAX) {
                    return Err(CryptoError::InvalidEnvelope(
                        "field 'seq' out of range (1..=u32::MAX)".into(),
                    ));
                }
                raw as u32
            }
            _ => {
                return Err(CryptoError::InvalidEnvelope(
                    "missing integer field 'seq'".into(),
                ));
            }
        };
        self.check_replay_window(seq)?;

        let iv = obj
            .get("iv")
            .and_then(Value::as_str)
            .ok_or_else(|| CryptoError::InvalidEnvelope("missing string field 'iv'".into()))?;
        let ct = obj
            .get("ct")
            .and_then(Value::as_str)
            .ok_or_else(|| CryptoError::InvalidEnvelope("missing string field 'ct'".into()))?;
        let tag = obj
            .get("tag")
            .and_then(Value::as_str)
            .ok_or_else(|| CryptoError::InvalidEnvelope("missing string field 'tag'".into()))?;

        let env = EncryptedEnvelope {
            t: String::from("enc"),
            seq,
            iv: iv.to_string(),
            ct: ct.to_string(),
            tag: tag.to_string(),
        };
        self.decrypt_envelope(&env)
    }

    fn check_replay_window(&self, seq: u32) -> Result<(), CryptoError> {
        if seq == 0 {
            return Err(CryptoError::Replay);
        }
        if seq <= self.rx_high_water {
            let delta = self.rx_high_water - seq;
            if delta >= 128 || (self.rx_window_mask & (1u128 << delta)) != 0 {
                return Err(CryptoError::Replay);
            }
        }
        Ok(())
    }

    fn commit_replay_window(&mut self, seq: u32) -> Result<(), CryptoError> {
        if seq > self.rx_high_water {
            let shift = seq - self.rx_high_water;
            self.rx_window_mask = if shift >= 128 {
                1u128
            } else {
                (self.rx_window_mask << shift) | 1u128
            };
            self.rx_high_water = seq;
        } else {
            let delta = self.rx_high_water - seq;
            if delta >= 128 || (self.rx_window_mask & (1u128 << delta)) != 0 {
                return Err(CryptoError::Replay);
            }
            self.rx_window_mask |= 1u128 << delta;
        }
        Ok(())
    }
}

/// Returns the default companion data directory (`%APPDATA%\FlipPad`).
pub fn default_data_dir() -> PathBuf {
    if let Some(app_data) = std::env::var_os("APPDATA") {
        return PathBuf::from(app_data).join("FlipPad");
    }
    if let Some(home) = std::env::var_os("USERPROFILE").or_else(|| std::env::var_os("HOME")) {
        return PathBuf::from(home).join("FlipPad");
    }
    std::env::temp_dir().join("FlipPad")
}

/// Computes `SHA-256(spki_der)` first 8 bytes formatted as uppercase `XX:XX:...`.
pub fn format_fingerprint(spki_der: &[u8]) -> String {
    let digest = Sha256::digest(spki_der);
    let mut out = String::with_capacity(23);
    for (i, byte) in digest.iter().take(8).enumerate() {
        if i > 0 {
            out.push(':');
        }
        let _ = write!(&mut out, "{byte:02X}");
    }
    out
}

/// Computes the 8-hex-char pairing verify code `XXXX-XXXX` for two fingerprints.
/// Inputs are trimmed and uppercased for case-insensitive stability.
pub fn compute_verify_code(host_fp: &str, peer_fp: &str) -> String {
    let a = host_fp.trim().to_ascii_uppercase();
    let b = peer_fp.trim().to_ascii_uppercase();
    let mut parts = [a.as_str(), b.as_str()];
    parts.sort_unstable();
    let joined = format!("{}|{}", parts[0], parts[1]);
    let digest = Sha256::digest(joined.as_bytes());
    let mut out = String::with_capacity(9);
    let _ = write!(
        &mut out,
        "{:02X}{:02X}-{:02X}{:02X}",
        digest[0], digest[1], digest[2], digest[3]
    );
    out
}

/// Generates a fresh ephemeral in-memory P-256 host identity.
pub fn generate_host_identity() -> Result<HostIdentity, CryptoError> {
    let secret = SecretKey::random(&mut OsRng);
    let public = secret.public_key();
    let spki_der = public
        .to_public_key_der()
        .map_err(|e| CryptoError::Io(format!("SPKI DER export failed: {e}")))?;
    let public_key_pem = public
        .to_public_key_pem(LineEnding::LF)
        .map_err(|e| CryptoError::Io(format!("SPKI PEM export failed: {e}")))?;
    let private_key_pem = secret
        .to_pkcs8_pem(LineEnding::LF)
        .map_err(|e| CryptoError::Io(format!("PKCS#8 PEM export failed: {e}")))?;

    Ok(HostIdentity {
        curve: String::from(CURVE_NAME),
        public_key_pem,
        private_key_pem: private_key_pem.to_string(),
        public_key_spki_b64: STANDARD.encode(spki_der.as_bytes()),
        fingerprint: format_fingerprint(spki_der.as_bytes()),
        created_at: format_iso8601_utc_now(),
    })
}

/// Protects a UTF-8 secret for on-disk storage using Windows DPAPI (`CryptProtectData`,
/// scoped to the current user account with `CRYPTPROTECT_UI_FORBIDDEN`).
/// On non-Windows platforms returns the input unchanged (relying on `0o600` file permissions).
pub(crate) fn protect_secret_for_disk(plain: &str) -> Result<String, CryptoError> {
    if plain.starts_with(DPAPI_PREFIX) {
        return Ok(plain.to_string());
    }
    #[cfg(windows)]
    {
        use std::ptr;
        use windows_sys::Win32::Foundation::LocalFree;
        use windows_sys::Win32::Security::Cryptography::{
            CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData,
        };

        let raw = plain.as_bytes();
        let len = u32::try_from(raw.len())
            .map_err(|_| CryptoError::Io("secret too large for DPAPI".into()))?;
        let mut in_buf = raw.to_vec();
        let in_blob = CRYPT_INTEGER_BLOB {
            cbData: len,
            pbData: in_buf.as_mut_ptr(),
        };
        let mut out_blob = CRYPT_INTEGER_BLOB {
            cbData: 0,
            pbData: ptr::null_mut(),
        };
        // SAFETY: `in_blob` points to valid memory for `len` bytes during the call;
        // output buffer allocated by CryptProtectData is copied and freed with LocalFree.
        let ok = unsafe {
            CryptProtectData(
                &in_blob,
                ptr::null(),
                ptr::null(),
                ptr::null(),
                ptr::null(),
                CRYPTPROTECT_UI_FORBIDDEN,
                &mut out_blob,
            )
        };
        zeroize_bytes(&mut in_buf);
        if ok == 0 || out_blob.pbData.is_null() {
            return Err(CryptoError::Io(String::from(
                "DPAPI CryptProtectData failed",
            )));
        }
        // SAFETY: `out_blob.pbData` is valid for `out_blob.cbData` bytes and owned by LocalAlloc.
        let cipher_bytes =
            unsafe { std::slice::from_raw_parts(out_blob.pbData, out_blob.cbData as usize) };
        let encoded = format!("{DPAPI_PREFIX}{}", STANDARD.encode(cipher_bytes));
        // SAFETY: freeing the buffer allocated by CryptProtectData via LocalFree.
        unsafe {
            let _ = LocalFree(out_blob.pbData.cast());
        }
        Ok(encoded)
    }
    #[cfg(not(windows))]
    {
        Ok(plain.to_string())
    }
}

/// Unprotects a secret previously saved by [`protect_secret_for_disk`].
/// Returns `(plaintext, needs_migration)` where `needs_migration` is `true` when
/// an existing plaintext secret was loaded on Windows and should be re-persisted with DPAPI.
pub(crate) fn unprotect_secret_from_disk(stored: &str) -> Result<(String, bool), CryptoError> {
    let trimmed = stored.trim();
    if let Some(b64) = trimmed.strip_prefix(DPAPI_PREFIX) {
        #[cfg(windows)]
        {
            use std::ptr;
            use windows_sys::Win32::Foundation::LocalFree;
            use windows_sys::Win32::Security::Cryptography::{
                CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptUnprotectData,
            };

            let mut cipher = decode_base64_strict(b64)?;
            let len = u32::try_from(cipher.len())
                .map_err(|_| CryptoError::Io("DPAPI blob too large".into()))?;
            let in_blob = CRYPT_INTEGER_BLOB {
                cbData: len,
                pbData: cipher.as_mut_ptr(),
            };
            let mut out_blob = CRYPT_INTEGER_BLOB {
                cbData: 0,
                pbData: ptr::null_mut(),
            };
            // SAFETY: `in_blob` points to valid memory for `len` bytes during the call;
            // output buffer allocated by CryptUnprotectData is copied, zeroed, and freed.
            let ok = unsafe {
                CryptUnprotectData(
                    &in_blob,
                    ptr::null_mut(),
                    ptr::null(),
                    ptr::null(),
                    ptr::null(),
                    CRYPTPROTECT_UI_FORBIDDEN,
                    &mut out_blob,
                )
            };
            if ok == 0 || out_blob.pbData.is_null() {
                return Err(CryptoError::Io(String::from(
                    "DPAPI CryptUnprotectData failed",
                )));
            }
            // SAFETY: `out_blob.pbData` is valid for `out_blob.cbData` bytes and owned by LocalAlloc.
            let out_slice = unsafe {
                std::slice::from_raw_parts_mut(out_blob.pbData, out_blob.cbData as usize)
            };
            let plain_res = std::str::from_utf8(out_slice)
                .map(str::to_string)
                .map_err(|_| CryptoError::Io(String::from("DPAPI payload is not UTF-8")));
            zeroize_bytes(out_slice);
            // SAFETY: freeing the buffer allocated by CryptUnprotectData via LocalFree.
            unsafe {
                let _ = LocalFree(out_blob.pbData.cast());
            }
            plain_res.map(|p| (p, false))
        }
        #[cfg(not(windows))]
        {
            let _ = b64;
            Err(CryptoError::Io(String::from(
                "DPAPI-protected secrets require Windows",
            )))
        }
    } else {
        Ok((stored.to_string(), cfg!(windows)))
    }
}

fn persist_identity_to_disk(path: &Path, identity: &HostIdentity) -> Result<(), CryptoError> {
    let mut on_disk = identity.clone();
    on_disk.private_key_pem = protect_secret_for_disk(&identity.private_key_pem)?;
    let mut bytes = serde_json::to_vec_pretty(&on_disk)
        .map_err(|e| CryptoError::Io(format!("identity serialize failed: {e}")))?;
    let res = atomic_write_json(path, &bytes)
        .map_err(|e| CryptoError::Io(format!("identity write failed: {e}")));
    zeroize_bytes(&mut bytes);
    res
}

enum IdentityLoadResult {
    Loaded(HostIdentity, bool),
    Corrupt(String),
    TransientError(String),
}

fn backup_corrupt_identity(path: &Path) {
    let Some(file_name) = path.file_name() else {
        return;
    };
    let mut backup_name = file_name.to_os_string();
    backup_name.push(format!(".corrupt.{}", current_epoch_ms().max(0)));
    let backup_path = path.with_file_name(backup_name);
    let _ = fs::rename(path, &backup_path);
}

/// Loads and validates `host-identity.json` from `data_dir`, regenerating on
/// missing or corrupt data (after backing up corrupt files). Fails closed on
/// transient I/O or DPAPI errors so an existing TOFU identity is never wiped.
/// Existing plaintext keys on Windows are migrated transparently to DPAPI
/// (`dpapi:<base64>`) on load. When `data_dir` is `None`, returns an ephemeral
/// in-memory identity without touching disk.
pub fn load_or_create_host_identity(data_dir: Option<&Path>) -> Result<HostIdentity, CryptoError> {
    let Some(dir) = data_dir else {
        return generate_host_identity();
    };
    let path = dir.join(IDENTITY_FILE);
    if path.exists() {
        match try_load_valid_identity(&path) {
            IdentityLoadResult::Loaded(identity, needs_migration) => {
                if needs_migration && let Err(err) = persist_identity_to_disk(&path, &identity) {
                    eprintln!(
                        "[crypto] Failed to migrate {} to DPAPI: {err}",
                        path.display()
                    );
                }
                return Ok(identity);
            }
            IdentityLoadResult::TransientError(msg) => {
                return Err(CryptoError::Io(format!(
                    "refusing to overwrite existing host identity at {}: {msg}",
                    path.display()
                )));
            }
            IdentityLoadResult::Corrupt(reason) => {
                eprintln!(
                    "[crypto] Corrupt host identity at {} ({reason}); backing up before regenerating.",
                    path.display()
                );
                backup_corrupt_identity(&path);
            }
        }
    }

    let identity = generate_host_identity()?;
    persist_identity_to_disk(&path, &identity)?;
    Ok(identity)
}

fn try_load_valid_identity(path: &Path) -> IdentityLoadResult {
    let mut raw = match fs::read_to_string(path) {
        Ok(raw) => raw,
        Err(err) => {
            return IdentityLoadResult::TransientError(format!("read failed: {err}"));
        }
    };
    let parsed: RawHostIdentity = match serde_json::from_str(&raw) {
        Ok(parsed) => parsed,
        Err(err) => {
            zeroize_string(&mut raw);
            return IdentityLoadResult::Corrupt(format!("invalid JSON: {err}"));
        }
    };
    zeroize_string(&mut raw);
    if parsed.private_key_pem.trim().is_empty()
        || parsed.public_key_pem.trim().is_empty()
        || parsed.fingerprint.trim().is_empty()
    {
        return IdentityLoadResult::Corrupt(String::from("missing required key fields"));
    }

    let (mut private_key_pem, needs_migration) =
        match unprotect_secret_from_disk(&parsed.private_key_pem) {
            Ok(pair) => pair,
            Err(err) => {
                // Do not silently destroy a DPAPI-protected identity on transient DPAPI/user errors.
                return IdentityLoadResult::TransientError(err.to_string());
            }
        };
    let Ok(secret) = SecretKey::from_pkcs8_pem(&private_key_pem) else {
        zeroize_string(&mut private_key_pem);
        return IdentityLoadResult::Corrupt(String::from("invalid PKCS#8 private key PEM"));
    };
    let Ok(public) = PublicKey::from_public_key_pem(&parsed.public_key_pem) else {
        zeroize_string(&mut private_key_pem);
        return IdentityLoadResult::Corrupt(String::from("invalid SPKI public key PEM"));
    };
    if secret.public_key() != public {
        zeroize_string(&mut private_key_pem);
        return IdentityLoadResult::Corrupt(String::from("private/public key mismatch"));
    }
    let Ok(spki_der) = public.to_public_key_der() else {
        zeroize_string(&mut private_key_pem);
        return IdentityLoadResult::Corrupt(String::from("SPKI DER export failed"));
    };
    let derived_fp = format_fingerprint(spki_der.as_bytes());
    if !derived_fp.eq_ignore_ascii_case(parsed.fingerprint.trim()) {
        zeroize_string(&mut private_key_pem);
        return IdentityLoadResult::Corrupt(String::from("fingerprint mismatch"));
    }

    let curve = if parsed.curve.trim().is_empty() {
        String::from(CURVE_NAME)
    } else {
        parsed.curve.clone()
    };
    IdentityLoadResult::Loaded(
        HostIdentity {
            curve,
            public_key_pem: parsed.public_key_pem.clone(),
            private_key_pem,
            public_key_spki_b64: STANDARD.encode(spki_der.as_bytes()),
            fingerprint: derived_fp,
            created_at: parsed.created_at.clone(),
        },
        needs_migration,
    )
}

/// Builds the exact UTF-8 transcript signed during the ECDH handshake.
pub fn build_ecdh_transcript(
    host_id: &str,
    host_fp_upper: &str,
    client_pub_key: &str,
    server_pub_key: &str,
) -> String {
    format!("{ECDH_TRANSCRIPT_PREFIX}|{host_id}|{host_fp_upper}|{client_pub_key}|{server_pub_key}")
}

/// Signs the ECDH transcript with the host identity key (ASN.1 DER, base64).
/// Trims all transcript fields identically to [`verify_ecdh_transcript`].
pub fn sign_ecdh_transcript(
    identity: &HostIdentity,
    host_id: &str,
    host_fp: Option<&str>,
    client_pub_key: &str,
    server_pub_key: &str,
) -> Result<String, CryptoError> {
    if identity.private_key_pem.trim().is_empty() {
        return Err(CryptoError::SignFailed);
    }
    let host_id = host_id.trim();
    let client_pub = client_pub_key.trim();
    let server_pub = server_pub_key.trim();
    let fp = match host_fp {
        Some(value) if !value.trim().is_empty() => value.trim(),
        _ => identity.fingerprint.trim(),
    };
    if host_id.contains('|')
        || fp.contains('|')
        || client_pub.contains('|')
        || server_pub.contains('|')
    {
        return Err(CryptoError::SignFailed);
    }
    let secret = SecretKey::from_pkcs8_pem(&identity.private_key_pem)
        .map_err(|_| CryptoError::SignFailed)?;
    let signing_key = SigningKey::from(&secret);
    let transcript =
        build_ecdh_transcript(host_id, &fp.to_ascii_uppercase(), client_pub, server_pub);
    let sig: DerSignature = signing_key.sign(transcript.as_bytes());
    Ok(STANDARD.encode(sig.as_bytes()))
}

/// Verifies an ASN.1 DER base64 ECDSA-SHA256 ECDH transcript signature.
pub fn verify_ecdh_transcript(
    identity_pub_key_spki_b64: &str,
    expected_fingerprint: &str,
    host_id: &str,
    client_pub_key: &str,
    server_pub_key: &str,
    sig_b64: &str,
) -> bool {
    let id_b64 = identity_pub_key_spki_b64.trim();
    let exp_fp = expected_fingerprint.trim();
    let host_id = host_id.trim();
    let client_pub = client_pub_key.trim();
    let server_pub = server_pub_key.trim();
    let sig_trimmed = sig_b64.trim();
    if id_b64.is_empty()
        || exp_fp.is_empty()
        || host_id.is_empty()
        || client_pub.is_empty()
        || server_pub.is_empty()
        || sig_trimmed.is_empty()
        || host_id.contains('|')
        || exp_fp.contains('|')
        || client_pub.contains('|')
        || server_pub.contains('|')
    {
        return false;
    }

    let Ok(id_pub_der) = decode_base64_strict(id_b64) else {
        return false;
    };
    let derived_fp = format_fingerprint(&id_pub_der);
    if !derived_fp.eq_ignore_ascii_case(exp_fp) {
        return false;
    }
    let derived_host_id = derived_fp.replace(':', "").to_ascii_lowercase();
    if !host_id.eq_ignore_ascii_case(&derived_host_id) {
        return false;
    }
    let Ok(id_pub_key) = PublicKey::from_public_key_der(&id_pub_der) else {
        return false;
    };
    let verifying_key = VerifyingKey::from(&id_pub_key);
    let Ok(sig_bytes) = decode_base64_strict(sig_trimmed) else {
        return false;
    };
    let Ok(sig) = DerSignature::from_bytes(&sig_bytes) else {
        return false;
    };
    let transcript = build_ecdh_transcript(
        host_id,
        &derived_fp.to_ascii_uppercase(),
        client_pub,
        server_pub,
    );
    verifying_key.verify(transcript.as_bytes(), &sig).is_ok()
}

/// Strict standard padded base64 decoder that trims surrounding whitespace.
pub fn decode_base64_strict(input: &str) -> Result<Vec<u8>, CryptoError> {
    STANDARD
        .decode(input.trim())
        .map_err(|e| CryptoError::InvalidKey(format!("invalid base64: {e}")))
}

fn zeroize_bytes(buf: &mut [u8]) {
    for byte in buf.iter_mut() {
        // SAFETY: `byte` is a valid, aligned, exclusively borrowed mutable reference.
        unsafe {
            std::ptr::write_volatile(byte, 0);
        }
    }
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
}

pub(crate) fn zeroize_string(s: &mut String) {
    // SAFETY: writing all zero bytes leaves the UTF-8 buffer valid (ASCII NULs) before clearing.
    unsafe {
        zeroize_bytes(s.as_bytes_mut());
    }
    s.clear();
}

/// Formats the current UTC timestamp as RFC 3339 / ISO-8601 (`YYYY-MM-DDTHH:MM:SS.sssZ`).
pub fn format_iso8601_utc_now() -> String {
    let dur = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    let epoch_ms = u64::try_from(dur.as_millis()).unwrap_or(u64::MAX);
    format_iso8601_utc_from_epoch_ms(epoch_ms)
}

pub(crate) fn current_epoch_ms() -> i64 {
    let dur = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default();
    i64::try_from(dur.as_millis()).unwrap_or(i64::MAX)
}

pub(crate) fn format_iso8601_utc_from_epoch_ms(epoch_ms: u64) -> String {
    let total_secs = epoch_ms / 1000;
    let millis = epoch_ms % 1000;
    let days = (total_secs / 86_400) as i64;
    let secs_of_day = total_secs % 86_400;
    let hour = secs_of_day / 3600;
    let minute = (secs_of_day % 3600) / 60;
    let second = secs_of_day % 60;

    // Howard Hinnant's civil_from_days algorithm (days since 1970-01-01).
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{minute:02}:{second:02}.{millis:03}Z")
}

/// Parses an ISO-8601 / RFC 3339 timestamp into Unix epoch milliseconds.
pub(crate) fn parse_iso8601_utc_ms(input: &str) -> Option<i64> {
    let bytes = input.trim().as_bytes();
    if bytes.len() < 20 {
        return None;
    }
    if bytes[4] != b'-' || bytes[7] != b'-' || (bytes[10] != b'T' && bytes[10] != b't') {
        return None;
    }
    if bytes[13] != b':' || bytes[16] != b':' {
        return None;
    }

    let year = parse_ascii_digits(bytes.get(0..4)?)? as i64;
    let month = parse_ascii_digits(bytes.get(5..7)?)?;
    let day = parse_ascii_digits(bytes.get(8..10)?)?;
    let hour = parse_ascii_digits(bytes.get(11..13)?)?;
    let minute = parse_ascii_digits(bytes.get(14..16)?)?;
    let second = parse_ascii_digits(bytes.get(17..19)?)?;

    if !(1..=12).contains(&month)
        || day == 0
        || day > days_in_month(year, month)
        || hour > 23
        || minute > 59
        || second > 59
    {
        return None;
    }

    let mut idx = 19;
    let mut millis: i64 = 0;
    if bytes.get(idx) == Some(&b'.') {
        idx += 1;
        let frac_start = idx;
        let mut digits_seen = 0u32;
        while let Some(&b) = bytes.get(idx) {
            if !b.is_ascii_digit() {
                break;
            }
            if digits_seen < 3 {
                millis = millis * 10 + i64::from(b - b'0');
            }
            digits_seen += 1;
            idx += 1;
        }
        if idx == frac_start {
            return None;
        }
        if digits_seen == 1 {
            millis *= 100;
        } else if digits_seen == 2 {
            millis *= 10;
        }
    }

    let tz = bytes.get(idx..)?;
    let offset_ms: i64 = match tz {
        [b'Z'] | [b'z'] => 0,
        [sign @ (b'+' | b'-'), h1, h2, b':', m1, m2] => {
            let off_h = parse_ascii_digits(&[*h1, *h2])?;
            let off_m = parse_ascii_digits(&[*m1, *m2])?;
            if off_h > 23 || off_m > 59 {
                return None;
            }
            let mag = (i64::from(off_h) * 3600 + i64::from(off_m) * 60) * 1000;
            if *sign == b'+' { mag } else { -mag }
        }
        _ => return None,
    };

    // Howard Hinnant's days_from_civil algorithm (days since 1970-01-01).
    let y = if month <= 2 { year - 1 } else { year };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = (y - era * 400) as u64;
    let mp = if month > 2 { month - 3 } else { month + 9 } as u64;
    let doy = (153 * mp + 2) / 5 + u64::from(day) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era
        .checked_mul(146_097)?
        .checked_add(doe as i64)?
        .checked_sub(719_468)?;

    let secs_of_day = i64::from(hour) * 3600 + i64::from(minute) * 60 + i64::from(second);
    days.checked_mul(86_400_000)?
        .checked_add(secs_of_day * 1000)?
        .checked_add(millis)?
        .checked_sub(offset_ms)
}

fn parse_ascii_digits(slice: &[u8]) -> Option<u32> {
    let mut val = 0u32;
    for &b in slice {
        if !b.is_ascii_digit() {
            return None;
        }
        val = val.checked_mul(10)?.checked_add(u32::from(b - b'0'))?;
    }
    Some(val)
}

fn days_in_month(year: i64, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        2 => {
            let leap = (year % 4 == 0 && year % 100 != 0) || year % 400 == 0;
            if leap { 29 } else { 28 }
        }
        _ => 0,
    }
}

/// Atomically writes `bytes` to `path` via `<path>.tmp` + rename.
/// On Unix, creates the temp file with mode `0o600`.
pub(crate) fn atomic_write_json(path: &Path, bytes: &[u8]) -> std::io::Result<()> {
    if let Some(parent) = path.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent)?;
    }
    let file_name = path.file_name().ok_or_else(|| {
        std::io::Error::new(std::io::ErrorKind::InvalidInput, "missing file name")
    })?;
    let mut tmp_name = file_name.to_os_string();
    tmp_name.push(format!(".{}.tmp", uuid::Uuid::new_v4()));
    let tmp_path = path.with_file_name(tmp_name);

    let mut opts = fs::OpenOptions::new();
    opts.write(true).create_new(true);
    #[cfg(unix)]
    {
        use std::os::unix::fs::OpenOptionsExt as _;
        opts.mode(0o600);
    }
    let mut file = opts.open(&tmp_path)?;
    if let Err(err) = file
        .write_all(bytes)
        .and_then(|()| file.flush())
        .and_then(|()| file.sync_all())
    {
        drop(file);
        let _ = fs::remove_file(&tmp_path);
        return Err(err);
    }
    drop(file);

    let mut last_err = None;
    for attempt in 0..3u64 {
        match fs::rename(&tmp_path, path) {
            Ok(()) => return Ok(()),
            Err(err) => {
                let retryable = err.kind() == std::io::ErrorKind::PermissionDenied
                    || matches!(err.raw_os_error(), Some(5) | Some(32));
                last_err = Some(err);
                if retryable && attempt < 2 {
                    std::thread::sleep(std::time::Duration::from_millis(15 * (attempt + 1)));
                    continue;
                }
                break;
            }
        }
    }
    let _ = fs::remove_file(&tmp_path);
    Err(last_err.unwrap_or_else(|| std::io::Error::other("atomic rename failed")))
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn session_round_trip_replay_and_tamper() -> Result<(), Box<dyn std::error::Error>> {
        let mut client = EncryptedSession::new();
        let mut server = EncryptedSession::new();
        let c_pub = client.public_key_spki_b64().to_string();
        let s_pub = server.public_key_spki_b64().to_string();
        client.establish_from_peer_spki_b64(&s_pub)?;
        server.establish_from_peer_spki_b64(&c_pub)?;

        let payload = json!({ "t": "mouse", "dx": 15, "dy": -8, "btn": 1 });
        let env = client.encrypt_json(&payload)?;
        assert_eq!(env.t, "enc");
        assert_eq!(env.seq, 1);

        let dec = server.decrypt_envelope(&env)?;
        assert_eq!(dec, payload);
        assert_eq!(server.decrypt_envelope(&env), Err(CryptoError::Replay));

        let mut env2 = client.encrypt_json(&json!({ "t": "ping", "ts": 1 }))?;
        env2.ct = STANDARD.encode(b"corrupted");
        assert_eq!(
            server.decrypt_envelope(&env2),
            Err(CryptoError::DecryptFailed)
        );
        Ok(())
    }

    #[test]
    fn sliding_window_handles_reordering_and_large_jumps() -> Result<(), Box<dyn std::error::Error>>
    {
        let mut a = EncryptedSession::new();
        let mut b = EncryptedSession::new();
        let a_pub = a.public_key_spki_b64().to_string();
        let b_pub = b.public_key_spki_b64().to_string();
        a.establish_from_peer_spki_b64(&b_pub)?;
        b.establish_from_peer_spki_b64(&a_pub)?;

        let mut envs = Vec::new();
        for i in 0..5 {
            envs.push(a.encrypt_json(&json!({ "i": i }))?);
        }
        assert_eq!(b.decrypt_envelope(&envs[4])?, json!({ "i": 4 }));
        assert_eq!(b.decrypt_envelope(&envs[2])?, json!({ "i": 2 }));
        assert_eq!(b.decrypt_envelope(&envs[0])?, json!({ "i": 0 }));
        assert_eq!(b.decrypt_envelope(&envs[2]), Err(CryptoError::Replay));

        a.tx_seq = 200;
        let jump = a.encrypt_json(&json!({ "i": 201 }))?;
        assert_eq!(b.decrypt_envelope(&jump)?, json!({ "i": 201 }));
        assert_eq!(b.decrypt_envelope(&envs[1]), Err(CryptoError::Replay));
        Ok(())
    }

    #[test]
    fn transcript_sign_and_verify() -> Result<(), Box<dyn std::error::Error>> {
        let id = generate_host_identity()?;
        let host_id = id.host_id();
        let c = EncryptedSession::new();
        let s = EncryptedSession::new();
        let sig = sign_ecdh_transcript(
            &id,
            &host_id,
            None,
            c.public_key_spki_b64(),
            s.public_key_spki_b64(),
        )?;
        assert!(verify_ecdh_transcript(
            &id.public_key_spki_b64,
            &id.fingerprint,
            &host_id,
            c.public_key_spki_b64(),
            s.public_key_spki_b64(),
            &sig,
        ));
        assert!(!verify_ecdh_transcript(
            &id.public_key_spki_b64,
            "00:11:22:33:44:55:66:77",
            &host_id,
            c.public_key_spki_b64(),
            s.public_key_spki_b64(),
            &sig,
        ));
        assert!(!verify_ecdh_transcript(
            &id.public_key_spki_b64,
            &id.fingerprint,
            &host_id,
            c.public_key_spki_b64(),
            c.public_key_spki_b64(),
            &sig,
        ));
        Ok(())
    }

    #[test]
    fn iso8601_round_trip_and_strict_base64() {
        assert_eq!(
            format_iso8601_utc_from_epoch_ms(0),
            "1970-01-01T00:00:00.000Z"
        );
        assert_eq!(parse_iso8601_utc_ms("1970-01-01T00:00:00.000Z"), Some(0));
        assert_eq!(
            parse_iso8601_utc_ms("2024-02-29T12:34:56.789Z"),
            Some(1_709_210_096_789)
        );
        assert_eq!(parse_iso8601_utc_ms("2023-02-29T00:00:00.000Z"), None);
        assert!(decode_base64_strict("not-a-valid-spki-key!!!").is_err());
        assert!(decode_base64_strict("  AQID  ").is_ok());
    }

    #[test]
    fn host_identity_debug_redacts_private_key_pem() -> Result<(), Box<dyn std::error::Error>> {
        let id = generate_host_identity()?;
        let dbg = format!("{id:?}");
        assert!(dbg.contains("[redacted]"));
        assert!(!dbg.contains("PRIVATE KEY"));
        assert!(!dbg.contains(&id.private_key_pem));
        Ok(())
    }

    #[test]
    fn dpapi_wraps_and_migrates_host_identity_on_disk() -> Result<(), Box<dyn std::error::Error>> {
        let dir = std::env::temp_dir().join(format!("flippad-dpapi-test-{}", uuid::Uuid::new_v4()));
        fs::create_dir_all(&dir)?;
        let path = dir.join(IDENTITY_FILE);

        // Seed a legacy plaintext host-identity.json.
        let legacy = generate_host_identity()?;
        fs::write(&path, serde_json::to_vec_pretty(&legacy)?)?;

        let loaded = load_or_create_host_identity(Some(&dir))?;
        assert_eq!(loaded.fingerprint, legacy.fingerprint);
        assert_eq!(loaded.private_key_pem, legacy.private_key_pem);

        let disk_raw = fs::read_to_string(&path)?;
        #[cfg(windows)]
        {
            assert!(disk_raw.contains(DPAPI_PREFIX));
            assert!(!disk_raw.contains("BEGIN PRIVATE KEY"));
        }
        let reloaded = load_or_create_host_identity(Some(&dir))?;
        assert_eq!(reloaded.fingerprint, legacy.fingerprint);
        assert_eq!(reloaded.private_key_pem, legacy.private_key_pem);

        let _ = fs::remove_dir_all(&dir);
        Ok(())
    }
}
