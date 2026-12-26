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
        if device_id.is_empty() || auth_token.is_empty() {
            return None;
        }
        let record = self.devices.get_mut(device_id)?;
        if record.revoked || record.blocked {
            return None;
        }
        if !timing_safe_equal_hex(&record.token_hash, &hash_token(auth_token)) {
            return None;
        }

        let now_ms = crypto::current_epoch_ms();
        let should_update = match crypto::parse_iso8601_utc_ms(&record.last_seen_at) {
            Some(prev_ms) => now_ms.saturating_sub(prev_ms) > LAST_SEEN_THROTTLE_MS,
            None => true,
        };
        if should_update {
            let epoch_ms = u64::try_from(now_ms.max(0)).unwrap_or(0);
            record.last_seen_at = crypto::format_iso8601_utc_from_epoch_ms(epoch_ms);
            let sanitized = sanitize(record);
            self.save();
            return Some(sanitized);
        }
        Some(sanitize(record))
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
        self.devices.values().filter(|r| !r.revoked).count()
    }

    fn load_from_disk(&mut self) {
        let Some(ref path) = self.file_path else {
            return;
        };
        if !path.exists() {
            return;
        }
        let Ok(raw) = fs::read_to_string(path) else {
            return;
        };
        let Ok(parsed) = serde_json::from_str::<Value>(&raw) else {
            return;
        };
        let Some(list) = parsed.get("devices").and_then(Value::as_array) else {
            return;
        };
        for item in list {
            if item.get("deviceId").and_then(Value::as_str).is_none() {
                continue;
            }
            if let Ok(record) = serde_json::from_value::<DeviceRecord>(item.clone()) {
                self.devices.insert(record.device_id.clone(), record);
            }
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
        let Ok(bytes) = serde_json::to_vec_pretty(&payload) else {
            return;
        };
        let _ = crypto::atomic_write_json(path, &bytes);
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
    }
}
