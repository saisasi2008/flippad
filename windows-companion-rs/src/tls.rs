//! Local Root CA generation/persistence, dynamic SAN leaf certificate issuance,
//! and Windows SChannel TLS acceptor backed by an ephemeral CNG ECDSA P-256 key.
//!
//! Security notes:
//! - The Root CA key is dedicated to TLS and stored separately at `<data_dir>/tls-ca.json`
//!   (never reusing `host-identity.json`).
//! - The Root CA includes a critical RFC 5280 `NameConstraints` extension restricting
//!   issuance to private/local IP ranges (`10.0.0.0/8`, `172.16.0.0/12`,
//!   `192.168.0.0/16`, `100.64.0.0/10`, `127.0.0.0/8`, `::1/128`, `fc00::/7`,
//!   `fe80::/10`) and local DNS names (`localhost`, `.local`, and the host's DNS name).
//! - The leaf key lives strictly in memory before import into Microsoft Software
//!   Key Storage Provider as a uniquely named per-process CNG key container
//!   (required because Windows SChannel rejects anonymous ephemeral handles across
//!   LSASS). The container is deleted on drop; no certificate store entry or PFX
//!   file is ever written to the OS store.

use std::collections::BTreeSet;
use std::fmt;
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr};
use std::path::{Path, PathBuf};
use std::str::FromStr as _;
use std::sync::RwLock;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

use p256::SecretKey;
use p256::ecdsa::{DerSignature, SigningKey};
use p256::pkcs8::{DecodePrivateKey as _, EncodePrivateKey as _, LineEnding};
use rand::RngCore as _;
use rand::rngs::OsRng;
use serde::{Deserialize, Serialize};
use sha2::{Digest as _, Sha256};
use x509_cert::Certificate;
use x509_cert::builder::{Builder as _, CertificateBuilder, Profile};
use x509_cert::der::asn1::{Ia5String, ObjectIdentifier, OctetString};
use x509_cert::der::referenced::OwnedToRef as _;
use x509_cert::der::{Decode as _, Encode as _};
use x509_cert::ext::pkix::constraints::name::{GeneralSubtree, GeneralSubtrees};
use x509_cert::ext::pkix::name::GeneralName;
use x509_cert::ext::pkix::{
    AuthorityKeyIdentifier, BasicConstraints, ExtendedKeyUsage, KeyUsage, KeyUsages,
    NameConstraints, SubjectAltName, SubjectKeyIdentifier,
};
use x509_cert::name::Name;
use x509_cert::serial_number::SerialNumber;
use x509_cert::spki::SubjectPublicKeyInfoOwned;
use x509_cert::time::Validity;

use crate::crypto::{
    atomic_write_json, format_iso8601_utc_now, protect_secret_for_disk, unprotect_secret_from_disk,
};
use crate::protocol::NetworkInfo;

const TLS_CA_FILE: &str = "tls-ca.json";
const TLS_CA_VERSION: u32 = 1;
const CA_VALIDITY_SECS: u64 = 10 * 365 * 24 * 60 * 60;
const LEAF_VALIDITY_SECS: u64 = 365 * 24 * 60 * 60;
const LEAF_REFRESH_MARGIN_SECS: u64 = 30 * 24 * 60 * 60;
const ID_KP_SERVER_AUTH: &str = "1.3.6.1.5.5.7.3.1";

/// Persisted Root CA record (`<data_dir>/tls-ca.json`).
#[derive(Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct TlsCaRecord {
    version: u32,
    cert_pem: String,
    private_key_pem: String,
    fingerprint: String,
    #[serde(default)]
    host_id: String,
    #[serde(default)]
    host_name: String,
    created_at: String,
}

impl fmt::Debug for TlsCaRecord {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("TlsCaRecord")
            .field("version", &self.version)
            .field("cert_pem", &"[cert-pem]")
            .field("private_key_pem", &"[redacted]")
            .field("fingerprint", &self.fingerprint)
            .field("host_id", &self.host_id)
            .field("host_name", &self.host_name)
            .field("created_at", &self.created_at)
            .finish()
    }
}

struct RootCaMaterial {
    cert_der: Vec<u8>,
    cert_pem: String,
    fingerprint: String,
    signing_key: SigningKey,
    subject: Name,
    spki: SubjectPublicKeyInfoOwned,
}

impl fmt::Debug for RootCaMaterial {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("RootCaMaterial")
            .field("cert_der_len", &self.cert_der.len())
            .field("fingerprint", &self.fingerprint)
            .field("signing_key", &"[redacted]")
            .finish()
    }
}

struct LeafState {
    sans: BTreeSet<String>,
    not_after_epoch_secs: u64,
    #[cfg(windows)]
    acceptor: Option<TlsAcceptor>,
}

/// Platform async TLS stream produced by [`TlsAcceptor::accept`].
#[cfg(windows)]
pub type TlsStream = windows_impl::AsyncTlsStream;

/// Platform async TLS acceptor wrapping Windows SChannel with an ephemeral CNG key.
#[cfg(windows)]
pub type TlsAcceptor = windows_impl::SchannelAcceptor;

/// Stub async TLS stream on non-Windows targets.
#[cfg(not(windows))]
pub type TlsStream = tokio::net::TcpStream;

/// Stub TLS acceptor on non-Windows targets.
#[cfg(not(windows))]
#[derive(Clone, Debug)]
pub struct TlsAcceptor;

#[cfg(not(windows))]
impl TlsAcceptor {
    pub async fn accept(
        &self,
        _stream: tokio::net::TcpStream,
    ) -> Result<TlsStream, std::io::Error> {
        Err(std::io::Error::new(
            std::io::ErrorKind::Unsupported,
            "local TLS acceptor is only implemented on Windows (SChannel)",
        ))
    }
}

/// Manages the dedicated FlipPad Local Root CA, leaf certificate issuance/refresh,
/// and SChannel TLS acceptor hot-swap.
pub struct TlsManager {
    ca: RootCaMaterial,
    host_name: String,
    leaf: RwLock<LeafState>,
}

impl fmt::Debug for TlsManager {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let leaf_guard = self.leaf.read().unwrap_or_else(|e| e.into_inner());
        f.debug_struct("TlsManager")
            .field("ca", &self.ca)
            .field("host_name", &self.host_name)
            .field("leaf_sans_count", &leaf_guard.sans.len())
            .field("ready", &Self::leaf_is_ready(&leaf_guard))
            .finish()
    }
}

impl TlsManager {
    /// Loads (or generates & atomically persists) the TLS Root CA under `data_dir`,
    /// then mints an initial in-memory leaf certificate for `net_info` and builds the
    /// Windows SChannel acceptor.
    ///
    /// When `data_dir` is `None`, an ephemeral in-memory Root CA is generated.
    pub fn new(
        data_dir: Option<&Path>,
        host_id: &str,
        host_name: &str,
        net_info: &NetworkInfo,
    ) -> Result<Self, String> {
        let ca_path: Option<PathBuf> = data_dir.map(|d| d.join(TLS_CA_FILE));
        let clean_host_name = sanitize_dns_label(host_name);
        let ca = load_or_create_ca(ca_path.as_deref(), host_id, &clean_host_name)?;

        let desired_sans = collect_leaf_sans(&clean_host_name, net_info);
        let (leaf_cert_der, leaf_key, not_after_epoch_secs) =
            issue_leaf_cert(&ca, &clean_host_name, net_info)?;

        #[cfg(windows)]
        let acceptor = Some(windows_impl::build_acceptor(&leaf_cert_der, &leaf_key)?);
        #[cfg(not(windows))]
        let _ = (&leaf_cert_der, &leaf_key);

        Ok(Self {
            ca,
            host_name: clean_host_name,
            leaf: RwLock::new(LeafState {
                sans: desired_sans,
                not_after_epoch_secs,
                #[cfg(windows)]
                acceptor,
            }),
        })
    }

    /// Returns a clone of the current TLS acceptor (if available on this platform).
    #[cfg(windows)]
    pub fn acceptor(&self) -> Option<TlsAcceptor> {
        self.leaf
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .acceptor
            .clone()
    }

    /// Returns `None` on non-Windows targets where SChannel is unavailable.
    #[cfg(not(windows))]
    pub fn acceptor(&self) -> Option<TlsAcceptor> {
        None
    }

    /// Checks whether the leaf SAN set changed or validity is within 30 days of expiry;
    /// if so, mints a fresh leaf certificate signed by the same Root CA and atomically
    /// swaps the acceptor. Returns `Ok(true)` if rotated, `Ok(false)` otherwise.
    pub fn refresh_if_needed(&self, net_info: &NetworkInfo) -> Result<bool, String> {
        let desired_sans = collect_leaf_sans(&self.host_name, net_info);
        let now_secs = current_epoch_secs();

        {
            let guard = self.leaf.read().unwrap_or_else(|e| e.into_inner());
            let still_valid =
                guard.not_after_epoch_secs.saturating_sub(now_secs) > LEAF_REFRESH_MARGIN_SECS;
            if guard.sans == desired_sans && still_valid && Self::leaf_is_ready(&guard) {
                return Ok(false);
            }
        }

        let (leaf_cert_der, leaf_key, not_after_epoch_secs) =
            issue_leaf_cert(&self.ca, &self.host_name, net_info)?;
        #[cfg(windows)]
        let next_acceptor = Some(windows_impl::build_acceptor(&leaf_cert_der, &leaf_key)?);
        #[cfg(not(windows))]
        let _ = (&leaf_cert_der, &leaf_key);

        let mut guard = self.leaf.write().unwrap_or_else(|e| e.into_inner());
        guard.sans = desired_sans;
        guard.not_after_epoch_secs = not_after_epoch_secs;
        #[cfg(windows)]
        {
            guard.acceptor = next_acceptor;
        }
        Ok(true)
    }

    /// Root CA certificate in PEM format (`-----BEGIN CERTIFICATE-----`).
    pub fn ca_cert_pem(&self) -> &str {
        &self.ca.cert_pem
    }

    /// Root CA certificate in ASN.1 DER bytes (suitable for `GET /flippad-ca.crt`).
    pub fn ca_cert_der(&self) -> &[u8] {
        &self.ca.cert_der
    }

    /// SHA-256 fingerprint of the Root CA DER certificate as uppercase colon-separated hex.
    pub fn ca_fingerprint(&self) -> &str {
        &self.ca.fingerprint
    }

    /// Sorted list of SAN entries on the active leaf certificate (`DNS:...` / `IP:...`).
    pub fn leaf_sans(&self) -> Vec<String> {
        self.leaf
            .read()
            .unwrap_or_else(|e| e.into_inner())
            .sans
            .iter()
            .cloned()
            .collect()
    }

    /// Returns `true` when an active TLS acceptor is ready to accept connections.
    pub fn is_ready(&self) -> bool {
        let guard = self.leaf.read().unwrap_or_else(|e| e.into_inner());
        Self::leaf_is_ready(&guard)
    }

    fn leaf_is_ready(state: &LeafState) -> bool {
        #[cfg(windows)]
        {
            state.acceptor.is_some()
        }
        #[cfg(not(windows))]
        {
            let _ = state;
            false
        }
    }
}

fn load_or_create_ca(
    ca_path: Option<&Path>,
    host_id: &str,
    host_name: &str,
) -> Result<RootCaMaterial, String> {
    if let Some(path) = ca_path
        && path.exists()
    {
        match load_ca_from_file(path, host_name) {
            Ok(ca) => return Ok(ca),
            Err(err) => {
                eprintln!(
                    "[tls] Failed to load existing CA at {} ({err}); backing up and regenerating.",
                    path.display()
                );
                backup_corrupt_ca(path);
            }
        }
    }

    let (ca, mut record) = generate_root_ca(host_id, host_name)?;
    if let Some(path) = ca_path {
        record.private_key_pem = protect_secret_for_disk(&record.private_key_pem)
            .map_err(|e| format!("failed to protect CA private key: {e}"))?;
        let bytes = serde_json::to_vec_pretty(&record)
            .map_err(|e| format!("failed to serialize tls-ca.json: {e}"))?;
        atomic_write_json(path, &bytes)
            .map_err(|e| format!("failed to persist {}: {e}", path.display()))?;
    }
    Ok(ca)
}

fn backup_corrupt_ca(path: &Path) {
    let Some(file_name) = path.file_name() else {
        return;
    };
    let mut backup = file_name.to_os_string();
    backup.push(".corrupt");
    let backup_path = path.with_file_name(backup);
    let _ = std::fs::rename(path, backup_path);
}

fn load_ca_from_file(path: &Path, expected_host_name: &str) -> Result<RootCaMaterial, String> {
    let raw = std::fs::read_to_string(path).map_err(|e| format!("read error: {e}"))?;
    let record: TlsCaRecord =
        serde_json::from_str(&raw).map_err(|e| format!("invalid JSON: {e}"))?;

    let (plain_key_pem, needs_migration) = unprotect_secret_from_disk(&record.private_key_pem)
        .map_err(|e| format!("failed to unprotect CA private key: {e}"))?;
    let secret = SecretKey::from_pkcs8_pem(&plain_key_pem)
        .map_err(|e| format!("invalid CA private key PEM: {e}"))?;
    let signing_key = SigningKey::from(&secret);

    let cert_der = pem_to_der(&record.cert_pem)?;
    let cert =
        Certificate::from_der(&cert_der).map_err(|e| format!("invalid CA certificate DER: {e}"))?;

    // Reject expired or nearly-expired Root CA so phones get a fresh one instead of broken TLS.
    let now = SystemTime::now();
    let not_before = cert.tbs_certificate.validity.not_before.to_system_time();
    let not_after = cert.tbs_certificate.validity.not_after.to_system_time();
    if now < not_before || not_after <= now + Duration::from_secs(LEAF_REFRESH_MARGIN_SECS) {
        return Err(String::from("persisted Root CA is expired or near expiry"));
    }

    // Ensure the persisted CA permits the current host_name if NameConstraints are present.
    if !record.host_name.is_empty()
        && !expected_host_name.is_empty()
        && !record.host_name.eq_ignore_ascii_case(expected_host_name)
    {
        return Err(format!(
            "persisted Root CA hostname '{}' differs from '{}'",
            record.host_name, expected_host_name
        ));
    }

    // Verify private key matches the certificate's public key.
    let expected_spki = SubjectPublicKeyInfoOwned::from_key(*signing_key.verifying_key())
        .map_err(|e| format!("failed to derive CA SPKI: {e}"))?;
    if expected_spki != cert.tbs_certificate.subject_public_key_info {
        return Err(String::from(
            "CA private key does not match CA certificate public key",
        ));
    }

    let fingerprint = format_sha256_fingerprint(&cert_der);
    let subject = cert.tbs_certificate.subject;
    let spki = cert.tbs_certificate.subject_public_key_info;

    if needs_migration {
        let mut migrated = record.clone();
        if let Ok(protected) = protect_secret_for_disk(&plain_key_pem) {
            migrated.private_key_pem = protected;
            if let Ok(bytes) = serde_json::to_vec_pretty(&migrated)
                && let Err(err) = atomic_write_json(path, &bytes)
            {
                eprintln!("[tls] Failed to migrate {} to DPAPI: {err}", path.display());
            }
        }
    }

    Ok(RootCaMaterial {
        cert_der,
        cert_pem: record.cert_pem,
        fingerprint,
        signing_key,
        subject,
        spki,
    })
}

fn generate_root_ca(
    host_id: &str,
    host_name: &str,
) -> Result<(RootCaMaterial, TlsCaRecord), String> {
    let secret = SecretKey::random(&mut OsRng);
    let private_key_pem = secret
        .to_pkcs8_pem(LineEnding::LF)
        .map_err(|e| format!("failed to encode CA private key PEM: {e}"))?
        .to_string();
    let signing_key = SigningKey::from(&secret);
    let spki = SubjectPublicKeyInfoOwned::from_key(*signing_key.verifying_key())
        .map_err(|e| format!("failed to encode CA SPKI: {e}"))?;

    let short_id = short_host_id(host_id);
    let cn = sanitize_cn(&format!("FlipPad Local CA ({short_id})"));
    let subject = Name::from_str(&format!("CN={cn},O=FlipPad"))
        .map_err(|e| format!("invalid CA subject DN: {e}"))?;

    let serial = random_serial()?;
    let validity = build_validity(CA_VALIDITY_SECS, 300)?;
    let mut builder = CertificateBuilder::new(
        Profile::Manual { issuer: None },
        serial,
        validity,
        subject.clone(),
        spki.clone(),
        &signing_key,
    )
    .map_err(|e| format!("failed to init CA builder: {e}"))?;

    let ski = SubjectKeyIdentifier::try_from(spki.owned_to_ref())
        .map_err(|e| format!("failed to compute CA SKI: {e}"))?;

    builder
        .add_extension(&BasicConstraints {
            ca: true,
            path_len_constraint: Some(0),
        })
        .map_err(|e| format!("failed to add CA BasicConstraints: {e}"))?;
    builder
        .add_extension(&KeyUsage(KeyUsages::KeyCertSign | KeyUsages::CRLSign))
        .map_err(|e| format!("failed to add CA KeyUsage: {e}"))?;
    builder
        .add_extension(&ski)
        .map_err(|e| format!("failed to add CA SubjectKeyIdentifier: {e}"))?;
    builder
        .add_extension(&build_name_constraints(host_name)?)
        .map_err(|e| format!("failed to add CA NameConstraints: {e}"))?;

    let cert: Certificate = builder
        .build::<DerSignature>()
        .map_err(|e| format!("failed to sign Root CA certificate: {e}"))?;
    let cert_der = cert
        .to_der()
        .map_err(|e| format!("failed to encode Root CA DER: {e}"))?;
    let cert_pem = der_to_pem("CERTIFICATE", &cert_der);
    let fingerprint = format_sha256_fingerprint(&cert_der);

    let record = TlsCaRecord {
        version: TLS_CA_VERSION,
        cert_pem: cert_pem.clone(),
        private_key_pem,
        fingerprint: fingerprint.clone(),
        host_id: host_id.to_string(),
        host_name: host_name.to_string(),
        created_at: format_iso8601_utc_now(),
    };
    let ca = RootCaMaterial {
        cert_der,
        cert_pem,
        fingerprint,
        signing_key,
        subject,
        spki,
    };
    Ok((ca, record))
}

fn issue_leaf_cert(
    ca: &RootCaMaterial,
    host_name: &str,
    net_info: &NetworkInfo,
) -> Result<(Vec<u8>, SecretKey, u64), String> {
    let leaf_secret = SecretKey::random(&mut OsRng);
    let leaf_signing_key = SigningKey::from(&leaf_secret);
    let leaf_spki = SubjectPublicKeyInfoOwned::from_key(*leaf_signing_key.verifying_key())
        .map_err(|e| format!("failed to encode leaf SPKI: {e}"))?;

    let cn = if host_name.is_empty() {
        String::from("localhost")
    } else {
        host_name.to_string()
    };
    let subject =
        Name::from_str(&format!("CN={cn}")).map_err(|e| format!("invalid leaf subject DN: {e}"))?;

    let serial = random_serial()?;
    let validity = build_validity(LEAF_VALIDITY_SECS, 300)?;
    let not_after_epoch_secs = validity
        .not_after
        .to_system_time()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);

    let mut builder = CertificateBuilder::new(
        Profile::Manual {
            issuer: Some(ca.subject.clone()),
        },
        serial,
        validity,
        subject,
        leaf_spki,
        &ca.signing_key,
    )
    .map_err(|e| format!("failed to init leaf builder: {e}"))?;

    let aki = AuthorityKeyIdentifier::try_from(ca.spki.owned_to_ref())
        .map_err(|e| format!("failed to compute leaf AKI: {e}"))?;
    let eku_oid = ObjectIdentifier::new(ID_KP_SERVER_AUTH)
        .map_err(|e| format!("invalid serverAuth OID: {e}"))?;
    let san = build_subject_alt_name(host_name, net_info)?;

    builder
        .add_extension(&BasicConstraints {
            ca: false,
            path_len_constraint: None,
        })
        .map_err(|e| format!("failed to add leaf BasicConstraints: {e}"))?;
    builder
        .add_extension(&KeyUsage(KeyUsages::DigitalSignature.into()))
        .map_err(|e| format!("failed to add leaf KeyUsage: {e}"))?;
    builder
        .add_extension(&ExtendedKeyUsage(vec![eku_oid]))
        .map_err(|e| format!("failed to add leaf EKU: {e}"))?;
    builder
        .add_extension(&aki)
        .map_err(|e| format!("failed to add leaf AKI: {e}"))?;
    builder
        .add_extension(&san)
        .map_err(|e| format!("failed to add leaf SAN: {e}"))?;

    let cert: Certificate = builder
        .build::<DerSignature>()
        .map_err(|e| format!("failed to sign leaf certificate: {e}"))?;
    let cert_der = cert
        .to_der()
        .map_err(|e| format!("failed to encode leaf DER: {e}"))?;

    Ok((cert_der, leaf_secret, not_after_epoch_secs))
}

fn build_name_constraints(host_name: &str) -> Result<NameConstraints, String> {
    let mut subtrees = GeneralSubtrees::new();

    // RFC 5280 IP address constraints encode address bytes concatenated with subnet mask bytes.
    let v4_cidrs: [([u8; 4], [u8; 4]); 5] = [
        ([10, 0, 0, 0], [255, 0, 0, 0]),      // 10.0.0.0/8
        ([172, 16, 0, 0], [255, 240, 0, 0]),  // 172.16.0.0/12
        ([192, 168, 0, 0], [255, 255, 0, 0]), // 192.168.0.0/16
        ([100, 64, 0, 0], [255, 192, 0, 0]),  // 100.64.0.0/10 (Tailscale CGNAT)
        ([127, 0, 0, 0], [255, 0, 0, 0]),     // 127.0.0.0/8
    ];
    for (addr, mask) in v4_cidrs {
        let mut bytes = [0u8; 8];
        bytes[..4].copy_from_slice(&addr);
        bytes[4..].copy_from_slice(&mask);
        let octets = OctetString::new(bytes.as_slice())
            .map_err(|e| format!("invalid IPv4 constraint bytes: {e}"))?;
        subtrees.push(GeneralSubtree {
            base: GeneralName::IpAddress(octets),
            minimum: 0,
            maximum: None,
        });
    }

    let v6_cidrs: [([u8; 16], [u8; 16]); 3] = [
        // ::1/128
        ([0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1], [0xFF; 16]),
        // fc00::/7 (ULA + Tailscale IPv6 fd7a:115c:a1e0::/48)
        (
            [0xFC, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
            [0xFE, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
        ),
        // fe80::/10 (link-local)
        (
            [0xFE, 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
            [0xFF, 0xC0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0],
        ),
    ];
    for (addr, mask) in v6_cidrs {
        let mut bytes = [0u8; 32];
        bytes[..16].copy_from_slice(&addr);
        bytes[16..].copy_from_slice(&mask);
        let octets = OctetString::new(bytes.as_slice())
            .map_err(|e| format!("invalid IPv6 constraint bytes: {e}"))?;
        subtrees.push(GeneralSubtree {
            base: GeneralName::IpAddress(octets),
            minimum: 0,
            maximum: None,
        });
    }

    let mut dns_names = vec![String::from("localhost"), String::from(".local")];
    if !host_name.is_empty() && !host_name.eq_ignore_ascii_case("localhost") {
        dns_names.push(host_name.to_ascii_lowercase());
    }
    for dns in dns_names {
        let ia5 = Ia5String::new(dns.as_str())
            .map_err(|e| format!("invalid DNS constraint '{dns}': {e}"))?;
        subtrees.push(GeneralSubtree {
            base: GeneralName::DnsName(ia5),
            minimum: 0,
            maximum: None,
        });
    }

    Ok(NameConstraints {
        permitted_subtrees: Some(subtrees),
        excluded_subtrees: None,
    })
}

fn collect_leaf_dns_and_ips(
    host_name: &str,
    net_info: &NetworkInfo,
) -> (BTreeSet<String>, BTreeSet<IpAddr>) {
    let mut dns_set = BTreeSet::new();
    dns_set.insert(String::from("localhost"));
    if !host_name.is_empty() {
        let lower = host_name.to_ascii_lowercase();
        if lower != "localhost" {
            dns_set.insert(lower.clone());
        }
        let local_name = if lower.ends_with(".local") {
            lower
        } else {
            format!("{lower}.local")
        };
        if is_valid_dns_name(&local_name) {
            dns_set.insert(local_name);
        }
    }

    let mut ip_set = BTreeSet::new();
    ip_set.insert(IpAddr::V4(Ipv4Addr::LOCALHOST));
    ip_set.insert(IpAddr::V6(Ipv6Addr::LOCALHOST));

    for raw in net_info
        .lan_ips
        .iter()
        .chain(net_info.tailscale_ips.iter())
        .chain(net_info.tailscale_ip.iter())
        .chain(std::iter::once(&net_info.primary_ip))
    {
        let trimmed = raw.trim();
        if trimmed.is_empty() {
            continue;
        }
        if let Ok(ip) = trimmed.parse::<IpAddr>()
            && is_permitted_ip(&ip)
        {
            ip_set.insert(ip);
        }
    }

    (dns_set, ip_set)
}

fn collect_leaf_sans(host_name: &str, net_info: &NetworkInfo) -> BTreeSet<String> {
    let (dns_set, ip_set) = collect_leaf_dns_and_ips(host_name, net_info);
    let mut out = BTreeSet::new();
    for d in dns_set {
        out.insert(format!("DNS:{d}"));
    }
    for ip in ip_set {
        out.insert(format!("IP:{ip}"));
    }
    out
}

fn build_subject_alt_name(
    host_name: &str,
    net_info: &NetworkInfo,
) -> Result<SubjectAltName, String> {
    let (dns_set, ip_set) = collect_leaf_dns_and_ips(host_name, net_info);
    let mut names = Vec::with_capacity(dns_set.len() + ip_set.len());
    for dns in dns_set {
        let ia5 =
            Ia5String::new(dns.as_str()).map_err(|e| format!("invalid SAN DNS '{dns}': {e}"))?;
        names.push(GeneralName::DnsName(ia5));
    }
    for ip in ip_set {
        names.push(GeneralName::from(ip));
    }
    Ok(SubjectAltName(names))
}

fn is_permitted_ip(ip: &IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            let [a, b, ..] = v4.octets();
            a == 10
                || a == 127
                || (a == 172 && (16..=31).contains(&b))
                || (a == 192 && b == 168)
                || (a == 100 && (64..=127).contains(&b))
        }
        IpAddr::V6(v6) => {
            if v6.is_loopback() {
                return true;
            }
            let seg0 = v6.segments()[0];
            (seg0 & 0xFE00) == 0xFC00 || (seg0 & 0xFFC0) == 0xFE80
        }
    }
}

fn build_validity(lifetime_secs: u64, backdate_secs: u64) -> Result<Validity, String> {
    let now = SystemTime::now();
    let not_before = now
        .checked_sub(Duration::from_secs(backdate_secs))
        .unwrap_or(now);
    let not_after = now
        .checked_add(Duration::from_secs(lifetime_secs))
        .ok_or_else(|| String::from("certificate validity overflow"))?;
    Ok(Validity {
        not_before: x509_cert::time::Time::try_from(not_before)
            .map_err(|e| format!("invalid notBefore time: {e}"))?,
        not_after: x509_cert::time::Time::try_from(not_after)
            .map_err(|e| format!("invalid notAfter time: {e}"))?,
    })
}

fn random_serial() -> Result<SerialNumber, String> {
    let mut bytes = [0u8; 16];
    OsRng.fill_bytes(&mut bytes);
    // Keep positive and non-zero per RFC 5280 Section 4.1.2.2.
    bytes[0] &= 0x7F;
    if bytes.iter().all(|&b| b == 0) {
        bytes[15] = 1;
    }
    SerialNumber::new(&bytes).map_err(|e| format!("failed to build serial number: {e}"))
}

fn short_host_id(host_id: &str) -> String {
    let clean: String = host_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .take(8)
        .collect();
    if clean.is_empty() {
        String::from("local")
    } else {
        clean.to_ascii_lowercase()
    }
}

fn sanitize_cn(raw: &str) -> String {
    raw.chars()
        .filter(|c| c.is_ascii_alphanumeric() || matches!(c, ' ' | '-' | '_' | '(' | ')' | '.'))
        .take(64)
        .collect::<String>()
        .trim()
        .to_string()
}

fn sanitize_dns_label(raw: &str) -> String {
    let cleaned: String = raw
        .trim()
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '.')
        .collect();
    let trimmed = cleaned.trim_matches(['-', '.']).to_ascii_lowercase();
    if trimmed.is_empty() || !is_valid_dns_name(&trimmed) {
        String::new()
    } else {
        trimmed
    }
}

fn is_valid_dns_name(name: &str) -> bool {
    if name.is_empty() || name.len() > 253 {
        return false;
    }
    name.split('.').all(|label| {
        !label.is_empty()
            && label.len() <= 63
            && !label.starts_with('-')
            && !label.ends_with('-')
            && label
                .bytes()
                .all(|b| b.is_ascii_alphanumeric() || b == b'-')
    })
}

fn format_sha256_fingerprint(der: &[u8]) -> String {
    let digest = Sha256::digest(der);
    let mut out = String::with_capacity(digest.len() * 3 - 1);
    for (idx, byte) in digest.iter().enumerate() {
        if idx > 0 {
            out.push(':');
        }
        use std::fmt::Write as _;
        let _ = write!(out, "{byte:02X}");
    }
    out
}

fn der_to_pem(label: &str, der: &[u8]) -> String {
    use base64::Engine as _;
    use base64::engine::general_purpose::STANDARD;
    let b64 = STANDARD.encode(der);
    let mut pem = format!("-----BEGIN {label}-----\n");
    for chunk in b64.as_bytes().chunks(64) {
        if let Ok(line) = std::str::from_utf8(chunk) {
            pem.push_str(line);
            pem.push('\n');
        }
    }
    pem.push_str(&format!("-----END {label}-----\n"));
    pem
}

fn pem_to_der(pem: &str) -> Result<Vec<u8>, String> {
    use base64::Engine as _;
    use base64::engine::general_purpose::STANDARD;
    let mut body = String::new();
    let mut in_block = false;
    let mut saw_end = false;
    for line in pem.lines() {
        let trimmed = line.trim();
        if trimmed.starts_with("-----BEGIN CERTIFICATE-----") {
            in_block = true;
            continue;
        }
        if trimmed.starts_with("-----END CERTIFICATE-----") {
            saw_end = in_block;
            break;
        }
        if in_block {
            body.push_str(trimmed);
        }
    }
    if !saw_end || body.is_empty() {
        return Err(String::from("PEM certificate block missing or truncated"));
    }
    STANDARD
        .decode(body.as_bytes())
        .map_err(|e| format!("invalid PEM base64: {e}"))
}

fn current_epoch_secs() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0)
}

#[cfg(windows)]
mod windows_impl {
    use std::ffi::c_void;
    use std::io::{self, Read, Write};
    use std::pin::Pin;
    use std::ptr::{null, null_mut};
    use std::sync::Arc;
    use std::task::{Context, Poll};

    use p256::SecretKey;
    use p256::elliptic_curve::sec1::ToEncodedPoint as _;
    use schannel::RawPointer as _;
    use schannel::cert_context::CertContext;
    use schannel::schannel_cred::{Direction, Protocol, SchannelCred};
    use schannel::tls_stream::{self, HandshakeError, MidHandshakeTlsStream};
    use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
    use tokio::net::TcpStream;
    use windows_sys::Win32::Security::Cryptography::{
        BCRYPT_ECCKEY_BLOB, BCRYPT_ECCPRIVATE_BLOB, BCRYPT_ECDSA_PRIVATE_P256_MAGIC, BCryptBuffer,
        BCryptBufferDesc, CERT_KEY_CONTEXT_PROP_ID, CERT_KEY_PROV_INFO_PROP_ID,
        CERT_NCRYPT_KEY_HANDLE_PROP_ID, CRYPT_KEY_PROV_INFO, CertSetCertificateContextProperty,
        MS_KEY_STORAGE_PROVIDER, NCRYPT_ALLOW_SIGNING_FLAG, NCRYPT_KEY_HANDLE,
        NCRYPT_KEY_USAGE_PROPERTY, NCRYPT_OVERWRITE_KEY_FLAG, NCRYPT_PROV_HANDLE,
        NCRYPT_SILENT_FLAG, NCRYPTBUFFER_PKCS_KEY_NAME, NCryptDeleteKey, NCryptFinalizeKey,
        NCryptFreeObject, NCryptImportKey, NCryptOpenStorageProvider, NCryptSetProperty,
    };

    const BCRYPTBUFFER_VERSION: u32 = 0;

    /// Owns a uniquely named per-process CNG key container inside the Microsoft Software KSP
    /// (required by Windows SChannel, which rejects anonymous ephemeral handles with
    /// `SEC_E_NO_CREDENTIALS` across LSASS). Deletes the temporary key container on drop
    /// so no leftover key material remains on disk after rotation or shutdown.
    struct NamedCngKey {
        cert: CertContext,
        key_handle: NCRYPT_KEY_HANDLE,
        prov_handle: NCRYPT_PROV_HANDLE,
        _store: schannel::cert_store::CertStore,
    }

    // SAFETY: CNG software KSP key handles and duplicated PCCERT_CONTEXTs are
    // safe to move across threads for concurrent TLS credential acquisition.
    unsafe impl Send for NamedCngKey {}
    // SAFETY: `NamedCngKey` exposes only immutable access to the duplicated PCCERT_CONTEXT
    // and key handles after construction; Win32 CNG/SChannel reads are thread-safe.
    unsafe impl Sync for NamedCngKey {}

    impl Drop for NamedCngKey {
        fn drop(&mut self) {
            // SAFETY: `self.cert.as_ptr()` is valid and owned by `self`. Clearing properties
            // before deleting the key container ensures no dangling handle remains.
            unsafe {
                let raw_cert = self.cert.as_ptr() as *const _;
                let _ = CertSetCertificateContextProperty(
                    raw_cert,
                    CERT_KEY_PROV_INFO_PROP_ID,
                    0,
                    null(),
                );
                let _ = CertSetCertificateContextProperty(
                    raw_cert,
                    CERT_NCRYPT_KEY_HANDLE_PROP_ID,
                    0,
                    null(),
                );
                let _ = CertSetCertificateContextProperty(
                    raw_cert,
                    CERT_KEY_CONTEXT_PROP_ID,
                    0,
                    null(),
                );
                if self.key_handle != 0 {
                    // NCryptDeleteKey removes the persisted container AND frees `key_handle`.
                    let _ = NCryptDeleteKey(self.key_handle, NCRYPT_SILENT_FLAG);
                    self.key_handle = 0;
                }
                if self.prov_handle != 0 {
                    let _ = NCryptFreeObject(self.prov_handle);
                    self.prov_handle = 0;
                }
            }
        }
    }

    /// Cheaply cloneable Windows SChannel acceptor backed by a temporary named CNG P-256 key.
    #[derive(Clone)]
    pub struct SchannelAcceptor {
        inner: Arc<NamedCngKey>,
    }

    impl std::fmt::Debug for SchannelAcceptor {
        fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            f.debug_struct("SchannelAcceptor").finish_non_exhaustive()
        }
    }

    pub(super) fn build_acceptor(
        leaf_cert_der: &[u8],
        leaf_secret: &SecretKey,
    ) -> Result<SchannelAcceptor, String> {
        let cert = CertContext::new(leaf_cert_der)
            .map_err(|e| format!("CertCreateCertificateContext failed: {e}"))?;

        let mut blob = build_p256_ecc_private_blob(leaf_secret)?;

        let mut prov_handle: NCRYPT_PROV_HANDLE = 0;
        // SAFETY: Output pointer is valid; MS_KEY_STORAGE_PROVIDER is a static wide string.
        let status =
            unsafe { NCryptOpenStorageProvider(&mut prov_handle, MS_KEY_STORAGE_PROVIDER, 0) };
        if status != 0 {
            zeroize_vec(&mut blob);
            return Err(format!(
                "NCryptOpenStorageProvider failed: 0x{:08X}",
                status as u32
            ));
        }

        // Unique per-leaf container name so concurrent processes/tests never collide
        // and rotation replaces the key cleanly before deleting the previous container.
        let container_name = format!("FlipPad-TLS-{}", uuid::Uuid::new_v4());
        let mut container_wide: Vec<u16> = container_name.encode_utf16().chain(Some(0)).collect();
        let mut name_buf = BCryptBuffer {
            cbBuffer: u32::try_from(container_wide.len() * std::mem::size_of::<u16>()).map_err(
                |_| {
                    zeroize_vec(&mut blob);
                    String::from("container name too long")
                },
            )?,
            BufferType: NCRYPTBUFFER_PKCS_KEY_NAME,
            pvBuffer: container_wide.as_mut_ptr().cast::<c_void>(),
        };
        let params = BCryptBufferDesc {
            ulVersion: BCRYPTBUFFER_VERSION,
            cBuffers: 1,
            pBuffers: &mut name_buf,
        };

        let mut key_handle: NCRYPT_KEY_HANDLE = 0;
        // SAFETY: `prov_handle` is valid, `params` points to a live `BCryptBuffer` referencing
        // `container_wide`, `blob` is initialized for `blob.len()` bytes, and `key_handle` is valid.
        let status = unsafe {
            NCryptImportKey(
                prov_handle,
                0,
                BCRYPT_ECCPRIVATE_BLOB,
                &params,
                &mut key_handle,
                blob.as_ptr(),
                u32::try_from(blob.len()).map_err(|_| {
                    zeroize_vec(&mut blob);
                    String::from("key blob too large")
                })?,
                NCRYPT_SILENT_FLAG | NCRYPT_OVERWRITE_KEY_FLAG,
            )
        };
        zeroize_vec(&mut blob);
        if status != 0 {
            // SAFETY: `prov_handle` was opened successfully above.
            unsafe {
                let _ = NCryptFreeObject(prov_handle);
            }
            return Err(format!("NCryptImportKey failed: 0x{:08X}", status as u32));
        }

        struct CngKeyGuard {
            key_handle: NCRYPT_KEY_HANDLE,
            prov_handle: NCRYPT_PROV_HANDLE,
        }
        impl Drop for CngKeyGuard {
            fn drop(&mut self) {
                // SAFETY: Any non-zero handle still owned by this guard was created above and
                // has not been transferred to `NamedCngKey`.
                unsafe {
                    if self.key_handle != 0 {
                        let _ = NCryptDeleteKey(self.key_handle, NCRYPT_SILENT_FLAG);
                    }
                    if self.prov_handle != 0 {
                        let _ = NCryptFreeObject(self.prov_handle);
                    }
                }
            }
        }
        let mut cng_guard = CngKeyGuard {
            key_handle,
            prov_handle,
        };

        // `NCryptImportKey` without `NCRYPT_DO_NOT_FINALIZE_FLAG` returns an already-finalized
        // key handle, so `NCryptSetProperty(NCRYPT_KEY_USAGE_PROPERTY)` and `NCryptFinalizeKey`
        // are invalid (`NTE_BAD_KEY_STATE` / `NTE_INVALID_PARAMETER`). Check only unexpected errors
        // if we ever set usage before finalization.
        let _ = (
            NCRYPT_ALLOW_SIGNING_FLAG,
            NCRYPT_KEY_USAGE_PROPERTY,
            NCryptSetProperty,
            NCryptFinalizeKey,
        );

        let prov_info = CRYPT_KEY_PROV_INFO {
            pwszContainerName: container_wide.as_mut_ptr(),
            pwszProvName: MS_KEY_STORAGE_PROVIDER.cast_mut(),
            dwProvType: 0, // Must be 0 for CNG KSPs.
            dwFlags: 0,
            cProvParam: 0,
            rgProvParam: null_mut(),
            dwKeySpec: 0, // Must be 0 for CNG KSPs (not CERT_NCRYPT_KEY_SPEC).
        };

        // SAFETY: `cert.as_ptr()` is a valid PCCERT_CONTEXT; `prov_info` and its wide string
        // pointers stay live for the duration of the call (Crypt32 copies the strings).
        let ok = unsafe {
            CertSetCertificateContextProperty(
                cert.as_ptr() as *const _,
                CERT_KEY_PROV_INFO_PROP_ID,
                0,
                (&raw const prov_info).cast::<c_void>(),
            )
        };
        if ok == 0 {
            let err = io::Error::last_os_error();
            return Err(format!(
                "CertSetCertificateContextProperty(CERT_KEY_PROV_INFO_PROP_ID) failed: {err}"
            ));
        }

        // Place cert inside an in-memory CertStore so Schannel resolves properties cleanly.
        let mut store = schannel::cert_store::Memory::new()
            .map_err(|e| format!("CertOpenStore(MEMORY) failed: {e}"))?
            .into_store();
        let store_cert = store
            .add_cert(&cert, schannel::cert_store::CertAdd::Always)
            .map_err(|e| format!("Memory store add_cert failed: {e}"))?;

        let owned_key = std::mem::take(&mut cng_guard.key_handle);
        let owned_prov = std::mem::take(&mut cng_guard.prov_handle);
        let holder = NamedCngKey {
            cert: store_cert.clone(),
            key_handle: owned_key,
            prov_handle: owned_prov,
            _store: store,
        };

        // Verify private key lookup succeeds before attempting SchannelCred::acquire.
        if let Err(err) = store_cert
            .private_key()
            .silent(true)
            .compare_key(true)
            .acquire()
        {
            return Err(format!(
                "CryptAcquireCertificatePrivateKey failed on CNG key container: {err}"
            ));
        }

        // Verify SChannel accepts the cert right now (fail fast before serving).
        let mut cred_check = SchannelCred::builder();
        cred_check.enabled_protocols(&[Protocol::Tls12, Protocol::Tls13]);
        cred_check.cert(store_cert);
        if let Err(err) = cred_check.acquire(Direction::Inbound) {
            return Err(format!(
                "SchannelCred acquire failed with CNG key container: {err}"
            ));
        }

        Ok(SchannelAcceptor {
            inner: Arc::new(holder),
        })
    }

    fn zeroize_vec(buf: &mut [u8]) {
        for byte in buf.iter_mut() {
            // SAFETY: `byte` is a valid, aligned, exclusively borrowed mutable reference.
            unsafe {
                std::ptr::write_volatile(byte, 0);
            }
        }
        std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
    }

    fn build_p256_ecc_private_blob(secret: &SecretKey) -> Result<Vec<u8>, String> {
        let encoded_pub = secret.public_key().to_encoded_point(false);
        let x = encoded_pub
            .x()
            .ok_or_else(|| String::from("missing P-256 public X coordinate"))?;
        let y = encoded_pub
            .y()
            .ok_or_else(|| String::from("missing P-256 public Y coordinate"))?;
        let d = secret.to_bytes();
        if x.len() != 32 || y.len() != 32 || d.len() != 32 {
            return Err(String::from("unexpected P-256 scalar/coordinate length"));
        }

        let header = BCRYPT_ECCKEY_BLOB {
            dwMagic: BCRYPT_ECDSA_PRIVATE_P256_MAGIC,
            cbKey: 32,
        };
        let mut blob = Vec::with_capacity(8 + 96);
        blob.extend_from_slice(&header.dwMagic.to_le_bytes());
        blob.extend_from_slice(&header.cbKey.to_le_bytes());
        blob.extend_from_slice(&x[..]);
        blob.extend_from_slice(&y[..]);
        blob.extend_from_slice(&d[..]);
        Ok(blob)
    }

    impl SchannelAcceptor {
        /// Performs a non-blocking TLS server handshake over `stream` using SChannel.
        pub async fn accept(&self, stream: TcpStream) -> io::Result<AsyncTlsStream> {
            let mut cred_builder = SchannelCred::builder();
            cred_builder.enabled_protocols(&[Protocol::Tls12, Protocol::Tls13]);
            cred_builder.cert(self.inner.cert.clone());
            let cred = cred_builder.acquire(Direction::Inbound)?;

            let allow_std = AllowStd {
                inner: stream,
                context: null_mut(),
            };
            let mut hs = HandshakeState::Start(Some((cred, allow_std)));
            std::future::poll_fn(|cx| hs.poll(cx)).await
        }
    }

    /// Adapter bridging Tokio's `AsyncRead`/`AsyncWrite` to `schannel`'s sync `Read`/`Write`.
    pub struct AllowStd {
        inner: TcpStream,
        context: *mut (),
    }

    // SAFETY: `context` is only populated during the synchronous body of `poll_*` calls
    // on the same thread and cleared by `ContextGuard::drop` before returning.
    unsafe impl Send for AllowStd {}

    impl AllowStd {
        fn with_context<F, R>(&mut self, f: F) -> io::Result<R>
        where
            F: FnOnce(&mut Context<'_>, Pin<&mut TcpStream>) -> Poll<io::Result<R>>,
        {
            if self.context.is_null() {
                return Err(io::Error::other("AllowStd polled outside task context"));
            }
            // SAFETY: `self.context` points to the live `&mut Context<'_>` set by `ContextGuard`.
            let cx = unsafe { &mut *(self.context.cast::<Context<'_>>()) };
            match f(cx, Pin::new(&mut self.inner)) {
                Poll::Ready(r) => r,
                Poll::Pending => Err(io::Error::from(io::ErrorKind::WouldBlock)),
            }
        }
    }

    impl Read for AllowStd {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            let mut rbuf = ReadBuf::new(buf);
            self.with_context(|cx, stream| stream.poll_read(cx, &mut rbuf))?;
            Ok(rbuf.filled().len())
        }
    }

    impl Write for AllowStd {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.with_context(|cx, stream| stream.poll_write(cx, buf))
        }

        fn flush(&mut self) -> io::Result<()> {
            self.with_context(|cx, stream| stream.poll_flush(cx))
        }
    }

    struct ContextGuard<'a>(&'a mut tls_stream::TlsStream<AllowStd>);

    impl Drop for ContextGuard<'_> {
        fn drop(&mut self) {
            self.0.get_mut().context = null_mut();
        }
    }

    enum HandshakeState {
        Start(Option<(SchannelCred, AllowStd)>),
        Mid(Option<Box<MidHandshakeTlsStream<AllowStd>>>),
    }

    impl HandshakeState {
        fn poll(&mut self, cx: &mut Context<'_>) -> Poll<io::Result<AsyncTlsStream>> {
            let cx_ptr = (cx as *mut Context<'_>).cast::<()>();
            struct ClearCtxOnDrop(*mut AllowStd);
            impl Drop for ClearCtxOnDrop {
                fn drop(&mut self) {
                    if !self.0.is_null() {
                        // SAFETY: cleared synchronously before `poll` returns or unwinds.
                        unsafe {
                            (*self.0).context = null_mut();
                        }
                    }
                }
            }
            let res = match self {
                Self::Start(opt) => {
                    let Some((cred, mut allow_std)) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("TLS handshake already polled")));
                    };
                    allow_std.context = cx_ptr;
                    let mut builder = tls_stream::Builder::new();
                    builder.accept(cred, allow_std)
                }
                Self::Mid(opt) => {
                    let Some(mut mid) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("TLS handshake already polled")));
                    };
                    mid.get_mut().context = cx_ptr;
                    let _guard = ClearCtxOnDrop(mid.get_mut());
                    let r = mid.handshake();
                    std::mem::forget(_guard);
                    r
                }
            };

            match res {
                Ok(mut stream) => {
                    stream.get_mut().context = null_mut();
                    Poll::Ready(Ok(AsyncTlsStream(stream)))
                }
                Err(HandshakeError::Interrupted(mut mid)) => {
                    mid.get_mut().context = null_mut();
                    *self = Self::Mid(Some(Box::new(mid)));
                    Poll::Pending
                }
                Err(HandshakeError::Failure(err)) => Poll::Ready(Err(err)),
            }
        }
    }

    /// Async TLS stream implementing Tokio [`AsyncRead`] and [`AsyncWrite`].
    pub struct AsyncTlsStream(tls_stream::TlsStream<AllowStd>);

    impl std::fmt::Debug for AsyncTlsStream {
        fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            f.debug_struct("AsyncTlsStream").finish_non_exhaustive()
        }
    }

    impl AsyncTlsStream {
        fn with_context<F, R>(&mut self, cx: &mut Context<'_>, f: F) -> Poll<io::Result<R>>
        where
            F: FnOnce(&mut tls_stream::TlsStream<AllowStd>) -> io::Result<R>,
        {
            self.0.get_mut().context = (cx as *mut Context<'_>).cast::<()>();
            let guard = ContextGuard(&mut self.0);
            let res = f(guard.0);
            drop(guard);
            match res {
                Ok(v) => Poll::Ready(Ok(v)),
                Err(ref e) if e.kind() == io::ErrorKind::WouldBlock => Poll::Pending,
                Err(e) => Poll::Ready(Err(e)),
            }
        }
    }

    impl AsyncRead for AsyncTlsStream {
        fn poll_read(
            mut self: Pin<&mut Self>,
            cx: &mut Context<'_>,
            buf: &mut ReadBuf<'_>,
        ) -> Poll<io::Result<()>> {
            self.with_context(cx, |s| {
                let slice = buf.initialize_unfilled();
                let n = s.read(slice)?;
                buf.advance(n);
                Ok(())
            })
        }
    }

    impl AsyncWrite for AsyncTlsStream {
        fn poll_write(
            mut self: Pin<&mut Self>,
            cx: &mut Context<'_>,
            buf: &[u8],
        ) -> Poll<io::Result<usize>> {
            self.with_context(cx, |s| s.write(buf))
        }

        fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
            self.with_context(cx, Write::flush)
        }

        fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
            let res = self.with_context(cx, |s| {
                if let Err(err) = s.shutdown() {
                    // Ignore peer-closed/aborted errors during TLS close_notify shutdown.
                    if err.kind() != io::ErrorKind::WouldBlock {
                        return Ok(());
                    }
                    return Err(err);
                }
                Ok(())
            });
            match res {
                Poll::Pending => Poll::Pending,
                Poll::Ready(Ok(())) => Pin::new(&mut self.0.get_mut().inner).poll_shutdown(cx),
                Poll::Ready(Err(err)) => Poll::Ready(Err(err)),
            }
        }
    }

    #[cfg(test)]
    pub(super) async fn connect_loopback_trusting_ca(
        stream: TcpStream,
        domain: &str,
        ca_der: &[u8],
    ) -> io::Result<AsyncTlsStream> {
        use schannel::cert_store::{CertAdd, Memory};

        let ca_cert = CertContext::new(ca_der)?;
        let mut store = Memory::new()?.into_store();
        store.add_cert(&ca_cert, CertAdd::ReplaceExisting)?;

        let mut cred_builder = SchannelCred::builder();
        cred_builder.enabled_protocols(&[Protocol::Tls12, Protocol::Tls13]);
        let cred = cred_builder.acquire(Direction::Outbound)?;

        let domain_owned = domain.to_string();
        let allow_std = AllowStd {
            inner: stream,
            context: null_mut(),
        };

        enum ClientHs {
            Start(
                Option<(
                    SchannelCred,
                    AllowStd,
                    String,
                    schannel::cert_store::CertStore,
                )>,
            ),
            Mid(Option<Box<MidHandshakeTlsStream<AllowStd>>>),
        }

        let mut hs = ClientHs::Start(Some((cred, allow_std, domain_owned, store)));
        std::future::poll_fn(|cx| {
            let cx_ptr = (cx as *mut Context<'_>).cast::<()>();
            let res = match &mut hs {
                ClientHs::Start(opt) => {
                    let Some((cred, mut allow_std, domain, store)) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("already polled")));
                    };
                    allow_std.context = cx_ptr;
                    let ca_cert_cb = ca_cert.clone();
                    let mut builder = tls_stream::Builder::new();
                    builder.cert_store(store).domain(&domain).use_sni(true);
                    builder.verify_callback(move |res| {
                        let status = res.result();
                        // Windows rejects an unknown root unless it is in the trusted root store;
                        // check the chain explicitly against our test CA store.
                        if let Some(chain) = res.chain()
                            && chain.certificates().any(|c| c == ca_cert_cb)
                        {
                            return status.or_else(|e| {
                                // Only ignore CERT_E_UNTRUSTEDROOT (0x800B0109).
                                if e.raw_os_error() == Some(0x800B_0109u32 as i32) {
                                    Ok(())
                                } else {
                                    Err(e)
                                }
                            });
                        }
                        status
                    });
                    builder.connect(cred, allow_std)
                }
                ClientHs::Mid(opt) => {
                    let Some(mut mid) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("already polled")));
                    };
                    mid.get_mut().context = cx_ptr;
                    mid.handshake()
                }
            };
            match res {
                Ok(mut stream) => {
                    stream.get_mut().context = null_mut();
                    Poll::Ready(Ok(AsyncTlsStream(stream)))
                }
                Err(HandshakeError::Interrupted(mut mid)) => {
                    mid.get_mut().context = null_mut();
                    hs = ClientHs::Mid(Some(Box::new(mid)));
                    Poll::Pending
                }
                Err(HandshakeError::Failure(err)) => Poll::Ready(Err(err)),
            }
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tokio::io::{AsyncReadExt as _, AsyncWriteExt as _};
    use tokio::net::{TcpListener, TcpStream};

    fn sample_net_info(lan: &str, ts: Option<&str>) -> NetworkInfo {
        NetworkInfo {
            primary_ip: lan.to_string(),
            lan_ips: vec![lan.to_string()],
            tailscale_ip: ts.map(str::to_string),
            tailscale_ips: ts.map(|s| vec![s.to_string()]).unwrap_or_default(),
            broadcast_ips: Vec::new(),
        }
    }

    #[test]
    fn ca_and_leaf_extensions_and_persistence() -> Result<(), Box<dyn std::error::Error>> {
        let temp_dir =
            std::env::temp_dir().join(format!("flippad-tls-test-{}", uuid::Uuid::new_v4()));
        let _ = std::fs::create_dir_all(&temp_dir);
        let net = sample_net_info("192.168.1.42", Some("100.64.0.12"));

        let mgr1 = TlsManager::new(Some(&temp_dir), "a1b2c3d4e5f60718", "My-PC", &net)?;
        assert!(temp_dir.join(TLS_CA_FILE).exists());
        let fp1 = mgr1.ca_fingerprint().to_string();
        assert_eq!(fp1.split(':').count(), 32);
        assert!(
            mgr1.ca_cert_pem()
                .starts_with("-----BEGIN CERTIFICATE-----")
        );

        // Verify persisted JSON Debug redacts private key.
        let raw = std::fs::read_to_string(temp_dir.join(TLS_CA_FILE))?;
        let record: TlsCaRecord = serde_json::from_str(&raw)?;
        let dbg = format!("{record:?}");
        assert!(dbg.contains("[redacted]"));
        assert!(!dbg.contains("PRIVATE KEY"));

        // Reload reuses exact same CA fingerprint.
        let mgr2 = TlsManager::new(Some(&temp_dir), "a1b2c3d4e5f60718", "My-PC", &net)?;
        assert_eq!(mgr2.ca_fingerprint(), fp1);

        // Verify parsed CA DER extensions: BasicConstraints(ca=true, pathLen=0) & NameConstraints.
        let ca_cert = Certificate::from_der(mgr1.ca_cert_der())?;
        let oid_bc = ObjectIdentifier::new("2.5.29.19")?;
        let oid_nc = ObjectIdentifier::new("2.5.29.30")?;
        let oid_ku = ObjectIdentifier::new("2.5.29.15")?;
        let mut has_bc = false;
        let mut has_nc = false;
        let mut has_ku = false;
        if let Some(exts) = ca_cert.tbs_certificate.extensions.as_ref() {
            for ext in exts {
                if ext.extn_id == oid_bc {
                    let bc = BasicConstraints::from_der(ext.extn_value.as_bytes())?;
                    assert!(ext.critical);
                    assert!(bc.ca);
                    assert_eq!(bc.path_len_constraint, Some(0));
                    has_bc = true;
                } else if ext.extn_id == oid_nc {
                    let nc = NameConstraints::from_der(ext.extn_value.as_bytes())?;
                    assert!(ext.critical);
                    let permitted = nc.permitted_subtrees.ok_or("missing permittedSubtrees")?;
                    assert!(permitted.len() >= 10);
                    has_nc = true;
                } else if ext.extn_id == oid_ku {
                    let ku = KeyUsage::from_der(ext.extn_value.as_bytes())?;
                    assert!(ku.key_cert_sign());
                    assert!(ku.crl_sign());
                    has_ku = true;
                }
            }
        }
        assert!(has_bc && has_nc && has_ku);

        let sans = mgr1.leaf_sans();
        assert!(sans.contains(&String::from("DNS:localhost")));
        assert!(sans.contains(&String::from("DNS:my-pc")));
        assert!(sans.contains(&String::from("DNS:my-pc.local")));
        assert!(sans.contains(&String::from("IP:127.0.0.1")));
        assert!(sans.contains(&String::from("IP:::1")));
        assert!(sans.contains(&String::from("IP:192.168.1.42")));
        assert!(sans.contains(&String::from("IP:100.64.0.12")));

        // SAN refresh detects DHCP IP change and keeps same CA.
        let net2 = sample_net_info("192.168.1.99", Some("100.64.0.12"));
        assert!(!mgr1.refresh_if_needed(&net)?);
        assert!(mgr1.refresh_if_needed(&net2)?);
        assert!(mgr1.leaf_sans().contains(&String::from("IP:192.168.1.99")));
        assert!(!mgr1.leaf_sans().contains(&String::from("IP:192.168.1.42")));
        assert_eq!(mgr1.ca_fingerprint(), fp1);

        let _ = std::fs::remove_dir_all(&temp_dir);
        Ok(())
    }

    #[cfg(windows)]
    #[tokio::test]
    async fn schannel_loopback_tls_handshake_and_echo() -> Result<(), Box<dyn std::error::Error>> {
        let net = sample_net_info("192.168.1.42", None);
        let mgr = std::sync::Arc::new(TlsManager::new(None, "deadbeef00112233", "TestHost", &net)?);
        assert!(mgr.is_ready());
        let acceptor = mgr.acceptor().ok_or("missing TLS acceptor")?;

        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let addr = listener.local_addr()?;

        let server_task = tokio::spawn(async move {
            let (tcp, _) = listener.accept().await?;
            let mut tls = acceptor.accept(tcp).await?;
            let mut buf = [0u8; 64];
            let n = tls.read(&mut buf).await?;
            tls.write_all(&buf[..n]).await?;
            tls.flush().await?;
            tls.shutdown().await?;
            Ok::<_, std::io::Error>(())
        });

        let client_tcp = TcpStream::connect(addr).await?;
        let mut client_tls =
            windows_impl::connect_loopback_trusting_ca(client_tcp, "localhost", mgr.ca_cert_der())
                .await
                .map_err(|e| format!("client handshake failed: {e}"))?;
        client_tls
            .write_all(b"flippad-tls-ok")
            .await
            .map_err(|e| format!("client write failed: {e}"))?;
        client_tls
            .flush()
            .await
            .map_err(|e| format!("client flush failed: {e}"))?;
        let mut reply = [0u8; 14];
        client_tls
            .read_exact(&mut reply)
            .await
            .map_err(|e| format!("client read failed: {e}"))?;
        assert_eq!(&reply, b"flippad-tls-ok");
        client_tls
            .shutdown()
            .await
            .map_err(|e| format!("client shutdown failed: {e}"))?;

        server_task
            .await?
            .map_err(|e| format!("server task failed: {e}"))?;
        Ok(())
    }
}
