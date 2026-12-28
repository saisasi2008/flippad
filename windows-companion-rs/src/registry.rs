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
const MAX_DEVICE_ID_CHARS: usize = 128;
const MAX_SPKI_B64_LEN: usize = 256;
const MAX_FINGERPRINT_LEN: usize = 64;
const MAX_ACTIVE_DEVICES: usize = 128;
const MAX_INACTIVE_DEVICES: usize = 256;
const LAST_SEEN_THROTTLE_MS: i64 = 60_000;
const TOKEN_ROTATION_GRACE_MS: i64 = 60_000;
const MAX_GRACE_RETRIES: u8 = 3;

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
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pending_token_hash: Option<String>,
    #[serde(default, skip_serializing_if = "is_zero_u8")]
    grace_retries: u8,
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
            .field(
                "pending_token_hash",
                &self.pending_token_hash.as_ref().map(|_| "[redacted]"),
            )
            .field("grace_retries", &self.grace_retries)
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

fn is_zero_u8(value: &u8) -> bool {
    *value == 0
}

/// Snapshot of registry bytes ready to be written atomically off-mutex.
#[derive(Debug, Clone)]
pub struct RegistrySnapshot {
    pub path: PathBuf,
    pub bytes: Vec<u8>,
}

impl RegistrySnapshot {
    /// Atomically persists this snapshot to disk.
    pub fn write(&self) -> std::io::Result<()> {
        crypto::atomic_write_json(&self.path, &self.bytes)
    }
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
    read_only_on_load_error: bool,
    devices: BTreeMap<String, DeviceRecord>,
}

impl DeviceRegistry {
    pub fn load(data_dir: Option<&Path>) -> Self {
        let Some(dir) = data_dir else {
            return Self::in_memory();
        };
        let mut registry = Self {
            file_path: Some(dir.join(REGISTRY_FILE)),
            read_only_on_load_error: false,
            devices: BTreeMap::new(),
        };
        registry.load_from_disk();
        registry
    }

    pub fn in_memory() -> Self {
        Self {
            file_path: None,
            read_only_on_load_error: false,
            devices: BTreeMap::new(),
        }
    }

    /// Validates a `device_id` length and rejects control/delimiter chars.
    pub fn is_valid_device_id(id: &str) -> bool {
        let trimmed = id.trim();
        !trimmed.is_empty()
            && trimmed.chars().count() <= MAX_DEVICE_ID_CHARS
            && trimmed.chars().all(|c| {
                !c.is_control() && !matches!(c, '\0' | '\r' | '\n' | '\t' | '|' | '\\' | '/')
            })
    }

    fn normalize_optional_field(raw: Option<&str>, max_len: usize) -> Option<String> {
        raw.map(str::trim)
            .filter(|s| !s.is_empty() && s.len() <= max_len)
            .map(str::to_string)
    }

    fn active_count_excluding(&self, exclude_id: &str) -> usize {
        self.devices
            .iter()
            .filter(|(k, r)| k.as_str() != exclude_id && !r.revoked && !r.blocked)
            .count()
    }

    fn inactive_count_excluding(&self, exclude_id: &str) -> usize {
        self.devices
            .iter()
            .filter(|(k, r)| k.as_str() != exclude_id && (r.revoked || r.blocked))
            .count()
    }

    fn is_key_or_fp_blocked(&self, pubkey: Option<&str>, fp: Option<&str>) -> bool {
        let norm_key = pubkey.map(str::trim).filter(|s| !s.is_empty());
        let norm_fp = fp.map(str::trim).filter(|s| !s.is_empty());
        if norm_key.is_none() && norm_fp.is_none() {
            return false;
        }
        self.devices.values().any(|r| {
            r.blocked
                && ((norm_key.is_some()
                    && r.public_key_spki_b64.as_deref().map(str::trim) == norm_key)
                    || (norm_fp.is_some()
                        && r.fingerprint.as_deref().is_some_and(|rf| {
                            rf.trim().eq_ignore_ascii_case(norm_fp.unwrap_or(""))
                        })))
        })
    }

    pub fn pair_device(
        &mut self,
        device_id: Option<&str>,
        name: Option<&str>,
        public_key_spki_b64: Option<&str>,
        fingerprint: Option<&str>,
    ) -> (SanitizedDevice, String) {
        let id = device_id
            .map(str::trim)
            .filter(|s| Self::is_valid_device_id(s))
            .map(str::to_string)
            .unwrap_or_else(|| Uuid::new_v4().to_string());

        let pubkey_clean = Self::normalize_optional_field(public_key_spki_b64, MAX_SPKI_B64_LEN);
        let fp_clean = Self::normalize_optional_field(fingerprint, MAX_FINGERPRINT_LEN);

        // Preserve paired_at and ECDH public-key pin if re-pairing an existing active device.
        let (paired_at, preserved_pub, preserved_fp) = match self.devices.get(&id) {
            Some(existing) if !existing.revoked && !existing.blocked => (
                Some(existing.paired_at.clone()),
                existing.public_key_spki_b64.clone(),
                existing.fingerprint.clone(),
            ),
            _ => (None, None, None),
        };

        // Enforce active device cap by rejecting only new overflow? For API compatibility
        // on pair_device, evict the oldest active entry only if strictly over MAX_ACTIVE_DEVICES.
        if self.active_count_excluding(&id) >= MAX_ACTIVE_DEVICES
            && let Some(oldest_id) = self
                .devices
                .iter()
                .filter(|(k, r)| k.as_str() != id.as_str() && !r.revoked && !r.blocked)
                .min_by(|(_, a), (_, b)| a.last_seen_at.cmp(&b.last_seen_at))
                .map(|(k, _)| k.clone())
        {
            self.devices.remove(&oldest_id);
        }

        let mut token_bytes = [0u8; TOKEN_BYTES_LEN];
        OsRng.fill_bytes(&mut token_bytes);
        let auth_token = URL_SAFE_NO_PAD.encode(token_bytes);
        token_bytes.fill(0);
        let now = crypto::format_iso8601_utc_now();

        let raw_name = name
            .filter(|s| !s.trim().is_empty())
            .unwrap_or("FlipPad Phone");
        let record = DeviceRecord {
            device_id: id.clone(),
            name: sanitize_name(raw_name, MAX_NAME_CHARS),
            public_key_spki_b64: pubkey_clean.or(preserved_pub),
            fingerprint: fp_clean.or(preserved_fp),
            token_hash: hash_token(&auth_token),
            prev_token_hash: None,
            prev_token_expires_at_ms: None,
            pending_token_hash: None,
            grace_retries: 0,
            paired_at: paired_at.unwrap_or_else(|| now.clone()),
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
    /// fixed grace window (`60s`) so a dropped `welcome` packet over UDP/flaky Wi-Fi never
    /// locks the device out. Returns the newly generated plaintext token.
    pub fn rotate_token(&mut self, device_id: &str) -> Option<String> {
        self.rotate_token_preserving_grace(device_id, false)
    }

    /// Rotates `device_id`'s `authToken`. When `keep_prev_grace` is `true` (the client
    /// authenticated via `prev_token_hash` because an earlier rotated `welcome` was dropped),
    /// keeps the existing `prev_token_hash`, NEVER extends `prev_token_expires_at_ms`, and
    /// preserves the already-issued `token_hash` (capped at `MAX_GRACE_RETRIES`) so a captured
    /// old token can neither live indefinitely nor lock out a legitimate client holding the
    /// rotated token.
    pub fn rotate_token_preserving_grace(
        &mut self,
        device_id: &str,
        keep_prev_grace: bool,
    ) -> Option<String> {
        let id = device_id.trim();
        let record = self.devices.get_mut(id)?;
        if record.revoked || record.blocked {
            return None;
        }
        let now_ms = crypto::current_epoch_ms();
        if keep_prev_grace {
            let valid_grace = record.prev_token_hash.is_some()
                && record
                    .prev_token_expires_at_ms
                    .is_some_and(|exp| now_ms <= exp)
                && record.grace_retries < MAX_GRACE_RETRIES;
            if !valid_grace {
                return None;
            }
            record.grace_retries = record.grace_retries.saturating_add(1);
            // Store newly generated retry token in `pending_token_hash` without overwriting
            // the legitimate `token_hash` or extending `prev_token_expires_at_ms`!
            let mut token_bytes = [0u8; TOKEN_BYTES_LEN];
            OsRng.fill_bytes(&mut token_bytes);
            let retry_token = URL_SAFE_NO_PAD.encode(token_bytes);
            token_bytes.fill(0);
            record.pending_token_hash = Some(hash_token(&retry_token));
            let epoch_ms = u64::try_from(now_ms.max(0)).unwrap_or(0);
            record.last_seen_at = crypto::format_iso8601_utc_from_epoch_ms(epoch_ms);
            self.save();
            return Some(retry_token);
        }

        let mut token_bytes = [0u8; TOKEN_BYTES_LEN];
        OsRng.fill_bytes(&mut token_bytes);
        let new_token = URL_SAFE_NO_PAD.encode(token_bytes);
        token_bytes.fill(0);
        let old_hash = std::mem::replace(&mut record.token_hash, hash_token(&new_token));
        record.prev_token_hash = Some(old_hash);
        record.prev_token_expires_at_ms = Some(now_ms.saturating_add(TOKEN_ROTATION_GRACE_MS));
        record.pending_token_hash = None;
        record.grace_retries = 0;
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
        let id = device_id.trim();
        let tok = auth_token.trim();
        if id.is_empty() || tok.is_empty() {
            return None;
        }
        let record = self.devices.get_mut(id)?;
        if record.revoked || record.blocked {
            return None;
        }
        let candidate_hash = hash_token(tok);
        let now_ms = crypto::current_epoch_ms();
        let matched_current = !record.token_hash.is_empty()
            && timing_safe_equal_hex(&record.token_hash, &candidate_hash);
        let matched_pending = !matched_current
            && record
                .prev_token_expires_at_ms
                .is_some_and(|exp| now_ms <= exp)
            && record
                .pending_token_hash
                .as_deref()
                .is_some_and(|p| timing_safe_equal_hex(p, &candidate_hash));
        let matched_grace = !matched_current
            && !matched_pending
            && record
                .prev_token_expires_at_ms
                .is_some_and(|exp| now_ms <= exp)
            && record
                .prev_token_hash
                .as_deref()
                .is_some_and(|prev| timing_safe_equal_hex(prev, &candidate_hash));
        if !matched_current && !matched_pending && !matched_grace {
            return None;
        }
        if enforce_encryption && record.public_key_spki_b64.is_some() {
            let presented = presented_pubkey_b64.map(str::trim).unwrap_or("");
            if presented.is_empty() {
                return None;
            }
        }

        let mut dirty = false;
        if matched_pending {
            // Promote the retry token the client confirmed receiving.
            if let Some(promoted) = record.pending_token_hash.take() {
                record.token_hash = promoted;
            }
            record.prev_token_hash = None;
            record.prev_token_expires_at_ms = None;
            record.grace_retries = 0;
            dirty = true;
        } else if matched_current
            && (record.prev_token_hash.is_some()
                || record.prev_token_expires_at_ms.is_some()
                || record.pending_token_hash.is_some()
                || record.grace_retries != 0)
        {
            record.prev_token_hash = None;
            record.prev_token_expires_at_ms = None;
            record.pending_token_hash = None;
            record.grace_retries = 0;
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
        let id = device_id.trim();
        let cleaned = sanitize_name_allow_empty(new_name, MAX_NAME_CHARS);
        if cleaned.is_empty() {
            return None;
        }
        let record = self.devices.get_mut(id)?;
        record.name = cleaned;
        let sanitized = sanitize(record);
        self.save();
        Some(sanitized)
    }

    pub fn revoke_device(&mut self, device_id: &str) -> bool {
        let id = device_id.trim();
        let Some(record) = self.devices.get_mut(id) else {
            return false;
        };
        record.token_hash.clear();
        record.prev_token_hash = None;
        record.prev_token_expires_at_ms = None;
        record.pending_token_hash = None;
        record.grace_retries = 0;
        record.revoked = true;
        self.save();
        true
    }

    pub fn block_device(&mut self, device_id: &str, name: Option<&str>) -> bool {
        self.block_device_with_key(device_id, name, None, None)
    }

    /// Blocks a device by `device_id` and optionally records its public key/fingerprint
    /// so rotating `device_id` does not bypass the blocklist.
    pub fn block_device_with_key(
        &mut self,
        device_id: &str,
        name: Option<&str>,
        public_key_spki_b64: Option<&str>,
        fingerprint: Option<&str>,
    ) -> bool {
        let id = device_id.trim();
        if !Self::is_valid_device_id(id) {
            return false;
        }
        let pubkey_clean = Self::normalize_optional_field(public_key_spki_b64, MAX_SPKI_B64_LEN);
        let fp_clean = Self::normalize_optional_field(fingerprint, MAX_FINGERPRINT_LEN);
        let now = crypto::format_iso8601_utc_now();
        if let Some(existing) = self.devices.get_mut(id) {
            existing.token_hash.clear();
            existing.prev_token_hash = None;
            existing.prev_token_expires_at_ms = None;
            existing.pending_token_hash = None;
            existing.grace_retries = 0;
            if existing.public_key_spki_b64.is_none() {
                existing.public_key_spki_b64 = pubkey_clean;
            }
            if existing.fingerprint.is_none() {
                existing.fingerprint = fp_clean;
            }
            existing.revoked = true;
            existing.blocked = true;
            existing.last_seen_at = now;
        } else {
            if self.inactive_count_excluding(id) >= MAX_INACTIVE_DEVICES
                && let Some(oldest_id) = self
                    .devices
                    .iter()
                    .filter(|(k, r)| k.as_str() != id && (r.revoked || r.blocked))
                    .min_by(|(_, a), (_, b)| a.last_seen_at.cmp(&b.last_seen_at))
                    .map(|(k, _)| k.clone())
            {
                self.devices.remove(&oldest_id);
            }
            let raw_name = name
                .filter(|s| !s.trim().is_empty())
                .unwrap_or("Blocked Device");
            self.devices.insert(
                id.to_string(),
                DeviceRecord {
                    device_id: id.to_string(),
                    name: sanitize_name(raw_name, MAX_NAME_CHARS),
                    public_key_spki_b64: pubkey_clean,
                    fingerprint: fp_clean,
                    token_hash: String::new(),
                    prev_token_hash: None,
                    prev_token_expires_at_ms: None,
                    pending_token_hash: None,
                    grace_retries: 0,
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
        let id = device_id.trim();
        if id.is_empty() {
            return false;
        }
        self.devices.get(id).is_some_and(|r| r.blocked)
    }

    /// Returns `true` if `device_id`, `public_key_spki_b64`, or `fingerprint` is blocked.
    pub fn is_blocked_any(
        &self,
        device_id: &str,
        public_key_spki_b64: Option<&str>,
        fingerprint: Option<&str>,
    ) -> bool {
        self.is_blocked(device_id) || self.is_key_or_fp_blocked(public_key_spki_b64, fingerprint)
    }

    pub fn is_revoked(&self, device_id: &str) -> bool {
        let id = device_id.trim();
        if id.is_empty() {
            return false;
        }
        self.devices.get(id).is_some_and(|r| r.revoked)
    }

    pub fn remove_device(&mut self, device_id: &str) -> bool {
        let existed = self.devices.remove(device_id.trim()).is_some();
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

    /// Builds a serialized snapshot so callers (e.g. `server.rs`) can write off-mutex.
    pub fn snapshot_for_save(&self) -> Option<RegistrySnapshot> {
        if self.read_only_on_load_error {
            return None;
        }
        let path = self.file_path.clone()?;
        let payload = RegistryFile {
            version: REGISTRY_VERSION,
            updated_at: crypto::format_iso8601_utc_now(),
            devices: self.devices.values().collect(),
        };
        let bytes = serde_json::to_vec_pretty(&payload).ok()?;
        Some(RegistrySnapshot { path, bytes })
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
                // Keep registry read-only so a transient AV/sharing error never wipes disk state.
                self.read_only_on_load_error = true;
                eprintln!(
                    "[registry] Failed to read {} ({err}); entering read-only mode to avoid overwriting.",
                    path.display()
                );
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
        if let Some(version) = parsed.get("version").and_then(Value::as_u64)
            && version > u64::from(REGISTRY_VERSION)
        {
            self.read_only_on_load_error = true;
            eprintln!(
                "[registry] Unsupported future registry version {version} in {}; entering read-only mode.",
                path.display()
            );
            return;
        }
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
            let mut backup_name = path
                .file_name()
                .map(|n| n.to_os_string())
                .unwrap_or_default();
            backup_name.push(format!(".partial.{}", crypto::current_epoch_ms().max(0)));
            let _ = fs::copy(path, path.with_file_name(backup_name));
            eprintln!(
                "[registry] One or more device records were skipped while loading {}",
                path.display()
            );
        }
    }

    fn save(&self) {
        if let Some(snap) = self.snapshot_for_save()
            && let Err(err) = snap.write()
        {
            eprintln!("[registry] Failed to write {}: {err}", snap.path.display());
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

fn is_bidi_or_control(ch: char) -> bool {
    ch.is_control()
        || matches!(
            ch,
            '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}' | '\u{200E}' | '\u{200F}'
        )
}

fn sanitize_name_allow_empty(s: &str, max_chars: usize) -> String {
    let cleaned: String = s
        .chars()
        .map(|c| if is_bidi_or_control(c) { ' ' } else { c })
        .collect();
    cleaned
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .chars()
        .take(max_chars)
        .collect()
}

fn sanitize_name(s: &str, max_chars: usize) -> String {
    let cleaned = sanitize_name_allow_empty(s, max_chars);
    if cleaned.is_empty() {
        String::from("FlipPad Phone")
    } else {
        cleaned
    }
}

#[cfg(test)]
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
    fn repeated_grace_retries_do_not_evict_client_token_or_extend_deadline() {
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
        let fixed_exp = reg
            .devices
            .get("udp-retry-phone")
            .and_then(|r| r.prev_token_expires_at_ms);

        // 2nd reconnect (Welcome with tok2 dropped) presents tok1 -> matches grace slot.
        let (_, grace2) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok1, Some("spki-2"))
            .expect("tok1 should still match grace slot");
        assert!(grace2);
        let tok3 = reg
            .rotate_token_preserving_grace("udp-retry-phone", grace2)
            .expect("rotation 2 should succeed");
        assert_ne!(tok2, tok3);
        // Deadline MUST NOT extend on grace hits, and tok2 MUST remain valid!
        assert_eq!(
            reg.devices
                .get("udp-retry-phone")
                .and_then(|r| r.prev_token_expires_at_ms),
            fixed_exp
        );
        assert!(
            reg.verify_token_with_key_detailed("udp-retry-phone", &tok2, Some("spki-2"))
                .is_some(),
            "legitimate client holding tok2 must never be locked out by grace retry"
        );

        // Re-seed grace rotation and test retry cap + promotion of tok3.
        let tok4 = reg
            .rotate_token_preserving_grace("udp-retry-phone", false)
            .expect("rotation 3 should succeed");
        let (_, g_a) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok2, Some("spki-3"))
            .expect("tok2 should match grace");
        assert!(g_a);
        let tok5 = reg
            .rotate_token_preserving_grace("udp-retry-phone", true)
            .expect("retry token 1");
        assert!(
            reg.rotate_token_preserving_grace("udp-retry-phone", true)
                .is_some()
        );
        assert!(
            reg.rotate_token_preserving_grace("udp-retry-phone", true)
                .is_some()
        );
        assert!(
            reg.rotate_token_preserving_grace("udp-retry-phone", true)
                .is_none(),
            "4th grace retry must be capped"
        );
        // Client presenting tok4 still clears grace immediately.
        let _ = tok5;
        let (_, g_final) = reg
            .verify_token_with_key_detailed("udp-retry-phone", &tok4, Some("spki-4"))
            .expect("tok4 remains valid as current");
        assert!(!g_final);
        assert!(
            reg.verify_token_with_key_detailed("udp-retry-phone", &tok2, Some("spki-4"))
                .is_none()
        );
    }
}
