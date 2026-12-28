//! Persistent paired/revoked/blocked device registry (`paired_devices.json`).

use std::collections::BTreeMap;
use std::fmt;
use std::fs;
use std::path::{Path, PathBuf};

use base64::Engine as _;
use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use rand::RngCore as _;
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest as _, Sha256};
use subtle::ConstantTimeEq as _;
use uuid::Uuid;

use crate::crypto;

const REGISTRY_FILE: &str = "paired_devices.json";
const REGISTRY_VERSION: u32 = 1;
const TOKEN_BYTES_LEN: usize = 24;
const MAX_NAME_CHARS: usize = 64;
const LAST_SEEN_THROTTLE_MS: i64 = 60_000;
const TOKEN_ROTATION_GRACE_MS: i64 = 60_000;

/// Publicly visible device record returned by the registry and `/api/devices`.
/// Never exposes `tokenHash` or `publicKeySpkiB64`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct SanitizedDevice {
    pub device_id: String,
    pub name: String,
    pub fingerprint: Option<String>,
    pub paired_at: String,
    pub last_seen_at: String,
    pub revoked: bool,
    pub blocked: bool,
}

#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DeviceRecord {
    device_id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    public_key_spki_b64: Option<String>,
    #[serde(default)]
    fingerprint: Option<String>,
    #[serde(default)]
    token_hash: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    prev_token_hash: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    prev_token_expires_at_ms: Option<i64>,
    #[serde(default)]
    paired_at: String,
    #[serde(default)]
    last_seen_at: String,
    #[serde(default)]
    revoked: bool,
    #[serde(default, skip_serializing_if = "is_false")]
    blocked: bool,
}

impl fmt::Debug for DeviceRecord {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("DeviceRecord")
            .field("device_id", &self.device_id)
            .field("name", &self.name)
            .field("public_key_spki_b64", &self.public_key_spki_b64)
            .field("fingerprint", &self.fingerprint)
            .field("token_hash", &"[redacted]")
            .field(
                "prev_token_hash",
                &self.prev_token_hash.as_ref().map(|_| "[redacted]"),
            )
            .field("prev_token_expires_at_ms", &self.prev_token_expires_at_ms)
            .field("paired_at", &self.paired_at)
            .field("last_seen_at", &self.last_seen_at)
            .field("revoked", &self.revoked)
            .field("blocked", &self.blocked)
            .finish()
    }
}

fn is_false(value: &bool) -> bool {
    !*value
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct RegistryFile<'a> {
    version: u32,
    updated_at: String,
    devices: Vec<&'a DeviceRecord>,
}

/// In-memory and optionally disk-backed registry of paired FlipPad clients.
#[derive(Debug, Default)]
pub struct DeviceRegistry {
    file_path: Option<PathBuf>,
    devices: BTreeMap<String, DeviceRecord>,
}

impl DeviceRegistry {
    pub fn load(data_dir: Option<&Path>) -> Self {
        let Some(dir) = data_dir else {
            return Self::in_memory();
        };
        let mut registry = Self {
            file_path: Some(dir.join(REGISTRY_FILE)),
            devices: BTreeMap::new(),
        };
        registry.load_from_disk();
        registry
    }

    pub fn in_memory() -> Self {
        Self {
            file_path: None,
            devices: BTreeMap::new(),
        }
    }

    pub fn pair_device(
        &mut self,
        device_id: Option<&str>,
        name: Option<&str>,
        public_key_spki_b64: Option<&str>,
        fingerprint: Option<&str>,
    ) -> (SanitizedDevice, String) {
        let id = device_id
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .unwrap_or_else(|| Uuid::new_v4().to_string());

        let mut token_bytes = [0u8; TOKEN_BYTES_LEN];
        OsRng.fill_bytes(&mut token_bytes);
        let auth_token = URL_SAFE_NO_PAD.encode(token_bytes);
        let now = crypto::format_iso8601_utc_now();

        let raw_name = name.filter(|s| !s.is_empty()).unwrap_or("FlipPad Phone");
        let record = DeviceRecord {
            device_id: id.clone(),
            name: truncate_chars(raw_name.trim(), MAX_NAME_CHARS),
            public_key_spki_b64: public_key_spki_b64.map(str::to_string),
            fingerprint: fingerprint.map(str::to_string),
            token_hash: hash_token(&auth_token),
            prev_token_hash: None,
            prev_token_expires_at_ms: None,
            paired_at: now.clone(),
            last_seen_at: now,
            revoked: false,
            blocked: false,
        };
        let sanitized = sanitize(&record);
        self.devices.insert(id, record);
        self.save();
        (sanitized, auth_token)
    }

    pub fn verify_token(&mut self, device_id: &str, auth_token: &str) -> Option<SanitizedDevice> {
        self.verify_token_inner(device_id, auth_token, None, false)
            .map(|(dev, _)| dev)
    }

    /// Rotates `device_id`'s `authToken`, keeping the previous token hash valid for a short
    /// grace window (`60s`) so a dropped `welcome` packet over UDP/flaky Wi-Fi never locks
    /// the device out. Returns the newly generated plaintext token.
    pub fn rotate_token(&mut self, device_id: &str) -> Option<String> {
        self.rotate_token_preserving_grace(device_id, false)
    }

    /// Rotates `device_id`'s `authToken`. When `keep_prev_grace` is `true` (the client
    /// authenticated via `prev_token_hash` because an earlier rotated `welcome` was dropped),
    /// keeps the existing `prev_token_hash` intact and refreshes its 60s grace window so
    /// repeated UDP reconnect retries never evict the only token the client holds.
    pub fn rotate_token_preserving_grace(
        &mut self,
        device_id: &str,
        keep_prev_grace: bool,
    ) -> Option<String> {
        let record = self.devices.get_mut(device_id)?;
        if record.revoked || record.blocked {
            return None;
        }
        let mut token_bytes = [0u8; TOKEN_BYTES_LEN];
        OsRng.fill_bytes(&mut token_bytes);
        let new_token = URL_SAFE_NO_PAD.encode(token_bytes);
        let now_ms = crypto::current_epoch_ms();
        let old_hash = std::mem::replace(&mut record.token_hash, hash_token(&new_token));
        if !(keep_prev_grace && record.prev_token_hash.is_some()) {
            record.prev_token_hash = Some(old_hash);
        }
        record.prev_token_expires_at_ms = Some(now_ms.saturating_add(TOKEN_ROTATION_GRACE_MS));
        let epoch_ms = u64::try_from(now_ms.max(0)).unwrap_or(0);
        record.last_seen_at = crypto::format_iso8601_utc_from_epoch_ms(epoch_ms);
        self.save();
        Some(new_token)
    }

    /// Verifies `auth_token` and, when the paired record was originally paired with ECDH
    /// encryption, rejects plaintext downgrades (empty `presented_pubkey_b64`) while still
    /// allowing fresh per-session ephemeral P-256 SPKI keys on reconnect.
    pub fn verify_token_with_key(
        &mut self,
        device_id: &str,
        auth_token: &str,
        presented_pubkey_b64: Option<&str>,
    ) -> Option<SanitizedDevice> {
        self.verify_token_inner(device_id, auth_token, presented_pubkey_b64, true)
            .map(|(dev, _)| dev)
    }

    /// Like [`verify_token_with_key`], also returning whether authentication succeeded via
    /// the rotation grace slot (`matched_grace == true`) rather than the current token hash.
    pub fn verify_token_with_key_detailed(
        &mut self,
        device_id: &str,
        auth_token: &str,
        presented_pubkey_b64: Option<&str>,
    ) -> Option<(SanitizedDevice, bool)> {
        self.verify_token_inner(device_id, auth_token, presented_pubkey_b64, true)
    }

    fn verify_token_inner(
        &mut self,
        device_id: &str,
        auth_token: &str,
        presented_pubkey_b64: Option<&str>,
        enforce_encryption: bool,
    ) -> Option<(SanitizedDevice, bool)> {
        if device_id.is_empty() || auth_token.is_empty() {
            return None;
        }
        let record = self.devices.get_mut(device_id)?;
        if record.revoked || record.blocked {
            return None;
        }
        let candidate_hash = hash_token(auth_token);
        let now_ms = crypto::current_epoch_ms();
        let matched_current = timing_safe_equal_hex(&record.token_hash, &candidate_hash);
        let matched_grace = !matched_current
            && record
                .prev_token_expires_at_ms
                .is_some_and(|exp| now_ms <= exp)
            && record
                .prev_token_hash
                .as_deref()
                .is_some_and(|prev| timing_safe_equal_hex(prev, &candidate_hash));
        if !matched_current && !matched_grace {
            return None;
        }
        if enforce_encryption && record.public_key_spki_b64.is_some() {
            let presented = presented_pubkey_b64.map(str::trim).unwrap_or("");
            if presented.is_empty() {
                return None;
            }
        }

        let mut dirty = false;
        if matched_current
            && (record.prev_token_hash.is_some() || record.prev_token_expires_at_ms.is_some())
        {
            record.prev_token_hash = None;
            record.prev_token_expires_at_ms = None;
            dirty = true;
        }
        let should_update = match crypto::parse_iso8601_utc_ms(&record.last_seen_at) {
            Some(prev_ms) => now_ms.saturating_sub(prev_ms) > LAST_SEEN_THROTTLE_MS,
            None => true,
        };
        if should_update {
            let epoch_ms = u64::try_from(now_ms.max(0)).unwrap_or(0);
            record.last_seen_at = crypto::format_iso8601_utc_from_epoch_ms(epoch_ms);
            dirty = true;
        }
        let sanitized = sanitize(record);
        if dirty {
            self.save();
        }
        Some((sanitized, matched_grace))
    }

    pub fn rename_device(&mut self, device_id: &str, new_name: &str) -> Option<SanitizedDevice> {
        let record = self.devices.get_mut(device_id)?;
        let trimmed = truncate_chars(new_name.trim(), MAX_NAME_CHARS);
        if !trimmed.is_empty() {
            record.name = trimmed;
        }
        let sanitized = sanitize(record);
        self.save();
        Some(sanitized)
    }

    pub fn revoke_device(&mut self, device_id: &str) -> bool {
        let Some(record) = self.devices.get_mut(device_id) else {
            return false;
        };
        record.revoked = true;
        record.prev_token_hash = None;
        record.prev_token_expires_at_ms = None;
        self.save();
        true
    }

    pub fn block_device(&mut self, device_id: &str, name: Option<&str>) -> bool {
        let id = device_id.trim();
        if id.is_empty() {
            return false;
        }
        let now = crypto::format_iso8601_utc_now();
        if let Some(existing) = self.devices.get_mut(id) {
            existing.token_hash.clear();
            existing.prev_token_hash = None;
            existing.prev_token_expires_at_ms = None;
            existing.revoked = true;
            existing.blocked = true;
            existing.last_seen_at = now;
        } else {
            let raw_name = name.filter(|s| !s.is_empty()).unwrap_or("Blocked Device");
            self.devices.insert(
                id.to_string(),
                DeviceRecord {
                    device_id: id.to_string(),
                    name: truncate_chars(raw_name.trim(), MAX_NAME_CHARS),
                    public_key_spki_b64: None,
                    fingerprint: None,
                    token_hash: String::new(),
                    prev_token_hash: None,
                    prev_token_expires_at_ms: None,
                    paired_at: now.clone(),
                    last_seen_at: now,
                    revoked: true,
                    blocked: true,
                },
            );
        }
        self.save();
        true
    }

    pub fn is_blocked(&self, device_id: &str) -> bool {
        if device_id.is_empty() {
            return false;
        }
        self.devices.get(device_id).is_some_and(|r| r.blocked)
    }

    pub fn is_revoked(&self, device_id: &str) -> bool {
        if device_id.is_empty() {
            return false;
        }
        self.devices.get(device_id).is_some_and(|r| r.revoked)
    }

    pub fn remove_device(&mut self, device_id: &str) -> bool {
        let existed = self.devices.remove(device_id).is_some();
        if existed {
            self.save();
        }
        existed
    }

    pub fn list_devices(&self) -> Vec<SanitizedDevice> {
        self.devices.values().map(sanitize).collect()
    }

    pub fn active_device_count(&self) -> usize {
        self.devices
            .values()
            .filter(|r| !r.revoked && !r.blocked)
            .count()
    }

    fn backup_corrupt_file(path: &Path) {
        let Some(file_name) = path.file_name() else {
            return;
        };
        let mut backup_name = file_name.to_os_string();
        backup_name.push(".corrupt");
        let backup_path = path.with_file_name(backup_name);
        if let Err(err) = fs::rename(path, &backup_path) {
            eprintln!(
                "[registry] Failed to back up corrupt {} to {}: {err}",
                path.display(),
                backup_path.display()
            );
        } else {
            eprintln!(
                "[registry] Backed up corrupt {} to {}",
                path.display(),
                backup_path.display()
            );
        }
    }

    fn load_from_disk(&mut self) {
        let Some(ref path) = self.file_path else {
            return;
        };
        if !path.exists() {
            return;
        }
        let raw = match fs::read_to_string(path) {
            Ok(raw) => raw,
            Err(err) => {
                eprintln!("[registry] Failed to read {}: {err}", path.display());
                return;
            }
        };
        let parsed = match serde_json::from_str::<Value>(&raw) {
            Ok(val) => val,
            Err(err) => {
                eprintln!(
                    "[registry] Corrupt JSON in {} ({err}); backing up.",
                    path.display()
                );
                Self::backup_corrupt_file(path);
                return;
            }
        };
        let Some(list) = parsed.get("devices").and_then(Value::as_array) else {
            eprintln!(
                "[registry] Missing 'devices' array in {}; backing up.",
                path.display()
            );
            Self::backup_corrupt_file(path);
            return;
        };
        let mut had_bad_record = false;
        for item in list {
            if item.get("deviceId").and_then(Value::as_str).is_none() {
                had_bad_record = true;
                eprintln!(
                    "[registry] Skipping device record without deviceId in {}",
                    path.display()
                );
                continue;
            }
            match serde_json::from_value::<DeviceRecord>(item.clone()) {
                Ok(record) => {
                    self.devices.insert(record.device_id.clone(), record);
                }
                Err(err) => {
                    had_bad_record = true;
                    eprintln!(
                        "[registry] Skipping malformed device record in {}: {err}",
                        path.display()
                    );
                }
            }
        }
        if had_bad_record {
            eprintln!(
                "[registry] One or more device records were skipped while loading {}",
                path.display()
            );
        }
    }

    fn save(&self) {
        let Some(ref path) = self.file_path else {
            return;
        };
        let payload = RegistryFile {
            version: REGISTRY_VERSION,
            updated_at: crypto::format_iso8601_utc_now(),
            devices: self.devices.values().collect(),
        };
        let bytes = match serde_json::to_vec_pretty(&payload) {
            Ok(bytes) => bytes,
            Err(err) => {
                eprintln!("[registry] Failed to serialize {}: {err}", path.display());
                return;
            }
        };
        if let Err(err) = crypto::atomic_write_json(path, &bytes) {
            eprintln!("[registry] Failed to write {}: {err}", path.display());
        }
    }
}

fn sanitize(record: &DeviceRecord) -> SanitizedDevice {
    SanitizedDevice {
        device_id: record.device_id.clone(),
        name: record.name.clone(),
        fingerprint: record.fingerprint.clone(),
        paired_at: record.paired_at.clone(),
        last_seen_at: record.last_seen_at.clone(),
        revoked: record.revoked,
        blocked: record.blocked,
    }
}

fn hash_token(token: &str) -> String {
    hex::encode(Sha256::digest(token.as_bytes()))
}

fn timing_safe_equal_hex(a: &str, b: &str) -> bool {
    if a.len() != b.len() {
        return false;
    }
    bool::from(a.as_bytes().ct_eq(b.as_bytes()))
}

fn truncate_chars(s: &str, max_chars: usize) -> String {
    s.chars().take(max_chars).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pair_verify_rename_revoke_block_remove() {
        let mut reg = DeviceRegistry::in_memory();
        let (dev, token) = reg.pair_device(Some("test-phone"), Some("  My Phone  "), None, None);
        assert_eq!(dev.device_id, "test-phone");
        assert_eq!(dev.name, "My Phone");
        assert_eq!(token.len(), 32);
        assert_eq!(reg.active_device_count(), 1);

        assert!(reg.verify_token("test-phone", &token).is_some());
        assert!(reg.verify_token("test-phone", "wrong-token").is_none());

        let renamed = reg.rename_device("test-phone", "Test Phone Pro");
        assert_eq!(
            renamed.as_ref().map(|d| d.name.as_str()),
            Some("Test Phone Pro")
        );

        assert!(reg.revoke_device("test-phone"));
        assert!(reg.is_revoked("test-phone"));
        assert_eq!(reg.active_device_count(), 0);
        assert!(reg.verify_token("test-phone", &token).is_none());

        assert!(reg.block_device("dev-block-1", None));
        assert!(reg.is_blocked("dev-block-1"));
        assert!(reg.is_revoked("dev-block-1"));
        assert!(reg.remove_device("dev-block-1"));
        assert!(!reg.is_blocked("dev-block-1"));
    }

    #[test]
    fn utf8_name_truncation_is_safe() {
        let long_name = "😀".repeat(80);
        let truncated = truncate_chars(&long_name, MAX_NAME_CHARS);
        assert_eq!(truncated.chars().count(), MAX_NAME_CHARS);
    }

    #[test]
    fn device_record_debug_redacts_token_hash() {
        let mut reg = DeviceRegistry::in_memory();
        let (_dev, token) = reg.pair_device(Some("dbg-dev"), Some("Phone"), None, None);
        let expected_hash = hash_token(&token);
        let rec = reg.devices.get("dbg-dev");
        let dbg = format!("{rec:?}");
        assert!(dbg.contains("[redacted]"));
        assert!(!dbg.contains(&expected_hash));
    }

    #[test]
    fn verify_token_rejects_manually_blocked_unrevoked_record() {
        let mut reg = DeviceRegistry::in_memory();
        let (_dev, token) = reg.pair_device(Some("manual-block"), Some("Phone"), None, None);
        assert!(reg.verify_token("manual-block", &token).is_some());
        if let Some(rec) = reg.devices.get_mut("manual-block") {
            rec.blocked = true;
            rec.revoked = false;
        }
        assert!(reg.verify_token("manual-block", &token).is_none());
        assert_eq!(reg.active_device_count(), 0);
    }

    #[test]
    fn corrupt_registry_is_backed_up_instead_of_overwritten() {
        let temp_dir = std::env::temp_dir().join(format!("flippad-reg-test-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&temp_dir);
        let reg_path = temp_dir.join(REGISTRY_FILE);
        let corrupt_path = temp_dir.join(format!("{REGISTRY_FILE}.corrupt"));
        let bad_json = "{ not valid json";
        assert!(fs::write(&reg_path, bad_json).is_ok());

        let mut reg = DeviceRegistry::load(Some(&temp_dir));
        assert_eq!(reg.active_device_count(), 0);
        assert!(!reg_path.exists());
        assert_eq!(
            fs::read_to_string(&corrupt_path).ok().as_deref(),
            Some(bad_json)
        );

        let (_dev, _tok) = reg.pair_device(Some("after-corrupt"), Some("Phone"), None, None);
        assert!(reg_path.exists());
        assert_eq!(
            fs::read_to_string(&corrupt_path).ok().as_deref(),
            Some(bad_json)
        );

        let _ = fs::remove_dir_all(&temp_dir);
    }

    #[test]
    fn rotate_token_supports_grace_window_and_blocks_downgrade() {
        let mut reg = DeviceRegistry::in_memory();
        let (_dev, tok1) = reg.pair_device(
            Some("rot-phone"),
            Some("Phone"),
            Some("initial-ephemeral-spki"),
            None,
        );
        // Plaintext downgrade rejected when paired with ECDH key.
        assert!(
            reg.verify_token_with_key("rot-phone", &tok1, None)
                .is_none()
        );
        // Fresh ephemeral ECDH key allowed on reconnect.
        assert!(
            reg.verify_token_with_key("rot-phone", &tok1, Some("new-ephemeral-spki"))
                .is_some()
        );

        let Some(tok2) = reg.rotate_token("rot-phone") else {
            panic!("token should rotate");
        };
        assert_ne!(tok1, tok2);
        // Old token works during 60s grace window in case welcome dropped over UDP.
        assert!(
            reg.verify_token_with_key("rot-phone", &tok1, Some("retry-spki"))
                .is_some()
        );
        // Presenting new token clears grace slot so old token is immediately retired.
        assert!(
            reg.verify_token_with_key("rot-phone", &tok2, Some("next-spki"))
                .is_some()
        );
        assert!(
            reg.verify_token_with_key("rot-phone", &tok1, Some("replay-spki"))
                .is_none()
        );
        // Debug never exposes rotated prev_token_hash either.
        let dbg = format!("{:?}", reg.devices.get("rot-phone"));
        assert!(!dbg.contains(&hash_token(&tok1)));
        assert!(!dbg.contains(&hash_token(&tok2)));
    }

    #[test]
    fn repeated_grace_retries_do_not_evict_client_token() {
        let mut reg = DeviceRegistry::in_memory();
        let (_dev, tok1) =
            reg.pair_device(Some("udp-retry-phone"), Some("Phone"), Some("spki-1"), None);

        // 1st reconnect matches current token -> rotates to tok2, keeps tok1 in grace.
        let (_, grace1) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok1, Some("spki-2"))
            .expect("initial token should match");
        assert!(!grace1);
        let tok2 = reg
            .rotate_token_preserving_grace("udp-retry-phone", grace1)
            .expect("rotation 1 should succeed");

        // 2nd reconnect (Welcome with tok2 dropped) presents tok1 -> matches grace slot.
        let (_, grace2) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok1, Some("spki-2"))
            .expect("tok1 should still match grace slot");
        assert!(grace2);
        let tok3 = reg
            .rotate_token_preserving_grace("udp-retry-phone", grace2)
            .expect("rotation 2 should succeed");
        assert_ne!(tok2, tok3);

        // 3rd reconnect (Welcome with tok3 also dropped) MUST still accept tok1!
        let (_, grace3) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok1, Some("spki-2"))
            .expect("tok1 must survive repeated grace-preserving rotations");
        assert!(grace3);

        // Once client receives tok3 and presents it, grace slot clears and tok1 is retired.
        let (_, grace_final) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok3, Some("spki-3"))
            .expect("tok3 should authenticate as current");
        assert!(!grace_final);
        assert!(
            reg.verify_token_with_key_detailed("udp-retry-phone", &tok1, Some("spki-4"))
                .is_none()
        );
    }
}
