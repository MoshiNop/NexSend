//! Bidirectional LocalSend v2.2 (+ v1/v2 backward-compatible) Interoperability Bridge.
//!
//! Implements:
//! - RSA-2048 X.509 self-signed certificate identity (`CN=LocalSend User`) & SHA-256 DER fingerprint
//! - Auto-detecting HTTP/1.1 + mTLS HTTPS server on `:53317` (`0x16` TLS ClientHello peek)
//! - Complete `/api/localsend/v2/{info,register,prepare-upload,upload,cancel,prepare-download,download}` + `v1` routes
//! - `?pin=...` enforcement (`MAX_PIN_ATTEMPTS = 3` -> `429`, invalid -> `401`), `409` active session guard, `422` checksum retry (up to 3x)
//! - `Content-Length` + `Transfer-Encoding: chunked`, live byte progress, mid-stream cancel & `.part` cleanup, and folder tree preservation
//! - Pinned HTTPS + plain HTTP outbound client for both files/folders and `text/plain` snippets (`Pool(2)` concurrent uploads)
//! - Multi-interface IPv4 (`224.0.0.167:53317`) + IPv6 (`ff12::fd3a:e420:53317`) multicast bursts + `/24` HTTP/HTTPS subnet fallback.

use crate::compat_io::{
    compute_file_sha256_and_blake3, decode_http_chunked, finalize_incoming_part_file_with_mtime,
    prepare_incoming_part_file,
};
use crate::crypto::compute_blake3_hex;
use crate::discovery::{is_safe_local_interface, DiscoveryMethod, PeerProtocolKind, VisibilityMode};
use crate::subnet_sweep::{sweep_targets, SweepNetwork, REPEATED_SWEEP_HOSTS};
use crate::engine::{NexSendCore, SenderIdentityProof};
use crate::error::{CoreError, CoreResult};
use crate::identity::{DeviceFormFactor, DevicePlatform, DeviceProfile};
use crate::net_transport::OutgoingFileSpec;
use crate::protocol::ReceiverDecisionChoice;
use crate::rate_limit::AsyncBandwidthLimiter;
use crate::transfer::{
    is_executable_or_risky, sanitize_relative_path, TransferContentKind, TransferItemManifest,
    TransferStatus,
};
use crate::transport::{TransportEndpoint, TransportKind};
use rand::RngCore;
use rsa::pkcs8::{EncodePrivateKey, LineEnding};
use rsa::PrivateKey as RsaPrivateKey;
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::ring::default_provider;
use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer, ServerName, UnixTime};
use rustls::server::danger::{ClientCertVerified, ClientCertVerifier};
use rustls::{ClientConfig, DigitallySignedStruct, DistinguishedName, ServerConfig, SignatureScheme};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex, OnceLock};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use tokio::fs;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{watch, Semaphore};
use tokio::task::JoinHandle;
use tokio_rustls::{TlsAcceptor, TlsConnector};
use unicode_normalization::UnicodeNormalization;
use x509_parser::asn1_rs::FromDer;
use x509_parser::certificate::X509Certificate;

/// Default UDP multicast and HTTP/HTTPS TCP port used by LocalSend v2 (`53317`).
pub const LOCALSEND_DEFAULT_PORT: u16 = 53317;

/// Advertised LocalSend protocol version (`"2.2"`, compatible with v2.0–v2.2).
pub const LOCALSEND_PROTOCOL_VERSION: &str = "2.2";

/// Multicast IPv4 group shared by LocalSend v2 (`224.0.0.167`).
pub const LOCALSEND_MULTICAST_IPV4: Ipv4Addr = Ipv4Addr::new(224, 0, 0, 167);

/// Multicast IPv6 group shared by LocalSend v2 (`ff12::fd3a:e420`).
pub const LOCALSEND_MULTICAST_IPV6: Ipv6Addr = Ipv6Addr::new(0xff12, 0, 0, 0, 0, 0, 0xfd3a, 0xe420);

const HTTP_HEADER_TIMEOUT: Duration = Duration::from_secs(30);
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(120);
const TLS_HANDSHAKE_TIMEOUT: Duration = Duration::from_secs(6);
const DISCOVERY_HTTP_TIMEOUT: Duration = Duration::from_millis(550);
/// Unanswered checks in a row after which a LocalSend device counts as switched off.
const LOCALSEND_MISSED_CHECKS_UNTIL_GONE: u32 = 2;
const MAX_JSON_BODY_BYTES: usize = 512 * 1024;
const MAX_UPLOAD_BYTES: u64 = 16 * 1024 * 1024 * 1024;
const STREAM_BUF_BYTES: usize = 256 * 1024;
const SESSION_TTL: Duration = Duration::from_secs(1800);
/// A sender that sends nothing for this long between two files is gone.
const UPLOAD_IDLE_LIMIT: Duration = Duration::from_secs(120);
const MAX_PIN_ATTEMPTS: u32 = 3;
const MAX_UPLOAD_ATTEMPTS: u32 = 3;
const PROGRESS_REPORT_STEP_BYTES: u64 = 256 * 1024;

pub(crate) trait AsyncRwStream: AsyncRead + AsyncWrite + Unpin + Send {}
impl<T: AsyncRead + AsyncWrite + Unpin + Send> AsyncRwStream for T {}
pub(crate) type BoxedStream = Box<dyn AsyncRwStream>;

fn default_localsend_port() -> u16 {
    LOCALSEND_DEFAULT_PORT
}

fn default_http_protocol() -> String {
    "https".to_string()
}

/// Persisted-in-process RSA-2048 X.509 self-signed certificate identity for LocalSend HTTPS & mTLS.
#[derive(Clone)]
pub struct LocalSendTlsIdentity {
    pub cert_der: Vec<u8>,
    pub key_der: Vec<u8>,
    /// Uppercase hex SHA-256 of `cert_der`, matching LocalSend's `fingerprint`.
    pub fingerprint: String,
}

static LOCALSEND_TLS_ID: OnceLock<LocalSendTlsIdentity> = OnceLock::new();
static LOCALSEND_TLS_INIT_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// The operating system's random number generator, in the shape `rsa` 0.10 takes
/// (`rand_core` 0.10). The rest of the workspace is on `rand` 0.8, whose `OsRng` implements
/// the older traits only; this passes each request straight through to it.
struct OsEntropy;

impl rsa::rand_core::TryRng for OsEntropy {
    type Error = rand::Error;

    fn try_next_u32(&mut self) -> Result<u32, Self::Error> {
        let mut bytes = [0u8; 4];
        self.try_fill_bytes(&mut bytes)?;
        Ok(u32::from_le_bytes(bytes))
    }

    fn try_next_u64(&mut self) -> Result<u64, Self::Error> {
        let mut bytes = [0u8; 8];
        self.try_fill_bytes(&mut bytes)?;
        Ok(u64::from_le_bytes(bytes))
    }

    fn try_fill_bytes(&mut self, dst: &mut [u8]) -> Result<(), Self::Error> {
        rand::RngCore::try_fill_bytes(&mut rand::rngs::OsRng, dst)
    }
}

impl rsa::rand_core::TryCryptoRng for OsEntropy {}

impl LocalSendTlsIdentity {
    fn generate() -> CoreResult<Self> {
        let mut rng = OsEntropy;
        let rsa_key = RsaPrivateKey::new(&mut rng, 2048).map_err(|e| CoreError::IoError {
            message: format!("RSA keygen failed: {e}"),
        })?;
        let pkcs8_der = rsa_key.to_pkcs8_pem(LineEnding::LF).map_err(|e| CoreError::IoError {
            message: format!("PKCS#8 encode failed: {e}"),
        })?;
        let key_pair =
            rcgen::KeyPair::from_pem(pkcs8_der.as_str()).map_err(|e| CoreError::IoError {
                message: format!("rcgen KeyPair failed: {e}"),
            })?;
        let mut params = rcgen::CertificateParams::default();
        params.distinguished_name = rcgen::DistinguishedName::new();
        params
            .distinguished_name
            .push(rcgen::DnType::CommonName, "LocalSend User");
        let cert = params
            .self_signed(&key_pair)
            .map_err(|e| CoreError::IoError {
                message: format!("rcgen self_signed failed: {e}"),
            })?;
        let cert_der = cert.der().to_vec();
        let fingerprint = fingerprint_from_cert_der(&cert_der);
        let key_der = key_pair.serialize_der();
        Ok(Self {
            cert_der,
            key_der,
            fingerprint,
        })
    }

    /// Returns the process-wide LocalSend RSA-2048 certificate identity.
    pub fn global() -> CoreResult<&'static LocalSendTlsIdentity> {
        if let Some(existing) = LOCALSEND_TLS_ID.get() {
            return Ok(existing);
        }
        let _init_guard = LOCALSEND_TLS_INIT_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if let Some(existing) = LOCALSEND_TLS_ID.get() {
            return Ok(existing);
        }
        let generated = Self::generate()?;
        let _ = LOCALSEND_TLS_ID.set(generated);
        Ok(LOCALSEND_TLS_ID.get().expect("OnceLock initialized"))
    }

    /// Returns the process-wide LocalSend RSA-2048 certificate identity without blocking async workers.
    pub async fn global_async() -> CoreResult<&'static LocalSendTlsIdentity> {
        if let Some(existing) = LOCALSEND_TLS_ID.get() {
            return Ok(existing);
        }
        tokio::task::spawn_blocking(Self::global)
            .await
            .map_err(|e| CoreError::IoError {
                message: format!("LocalSend TLS keygen task failed: {e}"),
            })?
    }
}

/// Computes uppercase hex SHA-256 fingerprint of a DER-encoded X.509 certificate.
pub fn fingerprint_from_cert_der(der: &[u8]) -> String {
    let digest = Sha256::digest(der);
    digest.iter().map(|b| format!("{b:02X}")).collect()
}

fn verify_self_signed_cert_der(der: &[u8]) -> Result<(), rustls::Error> {
    let (_, parsed) = X509Certificate::from_der(der).map_err(|_| {
        rustls::Error::InvalidCertificate(rustls::CertificateError::BadEncoding)
    })?;
    if !parsed.validity().is_valid() {
        return Err(rustls::Error::InvalidCertificate(
            rustls::CertificateError::Expired,
        ));
    }
    parsed.verify_signature(None).map_err(|_| {
        rustls::Error::InvalidCertificate(rustls::CertificateError::BadSignature)
    })?;
    Ok(())
}

#[derive(Debug)]
struct LocalSendServerCertVerifier {
    expected_fingerprint: Option<String>,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ServerCertVerifier for LocalSendServerCertVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, rustls::Error> {
        verify_self_signed_cert_der(end_entity.as_ref())?;
        if let Some(ref exp) = self.expected_fingerprint {
            let actual = fingerprint_from_cert_der(end_entity.as_ref());
            if !actual.eq_ignore_ascii_case(exp.trim()) {
                return Err(rustls::Error::InvalidCertificate(
                    rustls::CertificateError::ApplicationVerificationFailure,
                ));
            }
        }
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

#[derive(Debug)]
struct LocalSendClientCertVerifier {
    mandatory: bool,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ClientCertVerifier for LocalSendClientCertVerifier {
    fn offer_client_auth(&self) -> bool {
        true
    }

    fn client_auth_mandatory(&self) -> bool {
        self.mandatory
    }

    fn root_hint_subjects(&self) -> &[DistinguishedName] {
        &[]
    }

    fn verify_client_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _now: UnixTime,
    ) -> Result<ClientCertVerified, rustls::Error> {
        verify_self_signed_cert_der(end_entity.as_ref())?;
        Ok(ClientCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

fn build_tls_acceptor(id: &LocalSendTlsIdentity, mandatory_client_auth: bool) -> CoreResult<TlsAcceptor> {
    let provider = Arc::new(default_provider());
    let verifier = Arc::new(LocalSendClientCertVerifier {
        mandatory: mandatory_client_auth,
        provider: provider.clone(),
    });
    let certs = vec![CertificateDer::from(id.cert_der.clone())];
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key_der.clone()));
    let mut cfg = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| CoreError::IoError {
            message: format!("TLS server versions failed: {e}"),
        })?
        .with_client_cert_verifier(verifier)
        .with_single_cert(certs, key)
        .map_err(|e| CoreError::IoError {
            message: format!("TLS server cert config failed: {e}"),
        })?;
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(TlsAcceptor::from(Arc::new(cfg)))
}

fn build_tls_connector(
    id: &LocalSendTlsIdentity,
    expected_fingerprint: Option<String>,
) -> CoreResult<TlsConnector> {
    let provider = Arc::new(default_provider());
    let verifier = Arc::new(LocalSendServerCertVerifier {
        expected_fingerprint,
        provider: provider.clone(),
    });
    let certs = vec![CertificateDer::from(id.cert_der.clone())];
    let key = PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key_der.clone()));
    let mut cfg = ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .map_err(|e| CoreError::IoError {
            message: format!("TLS client versions failed: {e}"),
        })?
        .dangerous()
        .with_custom_certificate_verifier(verifier)
        .with_client_auth_cert(certs, key)
        .map_err(|e| CoreError::IoError {
            message: format!("TLS client auth config failed: {e}"),
        })?;
    cfg.alpn_protocols = vec![b"http/1.1".to_vec()];
    Ok(TlsConnector::from(Arc::new(cfg)))
}

/// Discovered protocol & TLS metadata for a remote LocalSend peer endpoint.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalSendEndpointMeta {
    pub addr: SocketAddr,
    pub protocol: String,
    pub fingerprint: Option<String>,
    pub version: String,
    pub download: bool,
    pub device_id: String,
    pub last_seen_unix_ms: u64,
}

/// One entry of the endpoint registry: what is known about the endpoint, and which cores
/// in this process found it themselves.
struct KnownLocalSendEndpoint {
    meta: LocalSendEndpointMeta,
    /// [`NexSendCore::instance_token`] of every core that discovered this endpoint.
    finders: HashSet<usize>,
}

/// The registry is shared by the whole process, while a process can hold more than one core
/// (the test suite runs dozens side by side). Each entry therefore records which cores found
/// it, so that a core keeps alive and clears only its own endpoints and never contacts a
/// listener that another core happened to register.
fn known_localsend_endpoints_map() -> &'static Mutex<HashMap<SocketAddr, KnownLocalSendEndpoint>> {
    static MAP: OnceLock<Mutex<HashMap<SocketAddr, KnownLocalSendEndpoint>>> = OnceLock::new();
    MAP.get_or_init(|| Mutex::new(HashMap::new()))
}

fn store_localsend_endpoint_meta(meta: LocalSendEndpointMeta, finder: Option<usize>) {
    let mut guard = known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    if guard.len() >= 1024 && !guard.contains_key(&meta.addr) {
        guard.clear();
    }
    let entry = guard.entry(meta.addr).or_insert_with(|| KnownLocalSendEndpoint {
        meta: meta.clone(),
        finders: HashSet::new(),
    });
    entry.meta = meta;
    if let Some(token) = finder {
        entry.finders.insert(token);
    }
}

/// Records `addr` as a discovered LocalSend endpoint (defaulting to HTTP unless metadata is known).
pub fn register_localsend_endpoint(addr: SocketAddr) {
    let mut guard = known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner());
    if guard.len() >= 1024 && !guard.contains_key(&addr) {
        guard.clear();
    }
    guard.entry(addr).or_insert_with(|| KnownLocalSendEndpoint {
        meta: LocalSendEndpointMeta {
            addr,
            protocol: "http".to_string(),
            fingerprint: None,
            version: "2.1".to_string(),
            download: false,
            device_id: format!("LS-{}", addr.ip()),
            last_seen_unix_ms: now_unix_ms(),
        },
        finders: HashSet::new(),
    });
}

/// Records full discovered metadata (`protocol`, `fingerprint`, `version`, `download`) for a LocalSend endpoint.
///
/// An endpoint recorded this way belongs to no core: every core can look it up, but none
/// sends it keepalive probes. Discovery inside a running core uses
/// [`register_localsend_endpoint_meta_for`].
pub fn register_localsend_endpoint_meta(meta: LocalSendEndpointMeta) {
    store_localsend_endpoint_meta(meta, None);
}

/// Records metadata for an endpoint that `core` discovered, so that `core` keeps it alive and
/// forgets it when its LocalSend compatibility is turned off.
pub fn register_localsend_endpoint_meta_for(core: &NexSendCore, meta: LocalSendEndpointMeta) {
    store_localsend_endpoint_meta(meta, Some(core.instance_token()));
}

/// Removes all tracked LocalSend endpoints of every core in the process.
pub fn clear_localsend_endpoints() {
    known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .clear();
}

/// Forgets the endpoints found by the core with this [`NexSendCore::instance_token`] (e.g.,
/// when its LocalSend compatibility is turned off). An endpoint that another core also found
/// stays known to that core.
pub fn clear_localsend_endpoints_found_by(finder: usize) {
    known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .retain(|_, known| !known.finders.remove(&finder) || !known.finders.is_empty());
}

/// The endpoints that the core with this [`NexSendCore::instance_token`] found itself.
pub(crate) fn localsend_endpoints_found_by(finder: usize) -> Vec<LocalSendEndpointMeta> {
    known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .values()
        .filter(|known| known.finders.contains(&finder))
        .map(|known| known.meta.clone())
        .collect()
}

/// Returns `true` if `addr` was discovered via the LocalSend compatibility bridge.
pub fn is_registered_localsend_peer(addr: SocketAddr) -> bool {
    known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .contains_key(&addr)
}

/// Returns cached protocol/fingerprint metadata for `addr` if known.
pub fn get_localsend_endpoint_meta(addr: SocketAddr) -> Option<LocalSendEndpointMeta> {
    known_localsend_endpoints_map()
        .lock()
        .unwrap_or_else(|e| e.into_inner())
        .get(&addr)
        .map(|known| known.meta.clone())
}

/// LocalSend v2.x Multicast Announcement & Peer Info DTO.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPeerDto {
    pub alias: String,
    pub version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_model: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_type: Option<String>,
    pub fingerprint: String,
    #[serde(default = "default_localsend_port")]
    pub port: u16,
    #[serde(default = "default_http_protocol")]
    pub protocol: String,
    #[serde(default)]
    pub download: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub announce: Option<bool>,
}

/// Response returned by `/api/localsend/v2/register` and `/api/localsend/v2/info`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendInfoResponseDto {
    pub alias: String,
    pub version: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_model: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub device_type: Option<String>,
    pub fingerprint: String,
    #[serde(default)]
    pub download: bool,
}

impl LocalSendPeerDto {
    /// Builds a LocalSend v2.2 announcement/info payload representing a local `DeviceProfile`.
    pub fn from_nexsend_profile(
        profile: &DeviceProfile,
        port: u16,
        protocol: &str,
        fingerprint: &str,
        download: bool,
        announce: Option<bool>,
    ) -> Self {
        let device_type = match profile.form_factor {
            DeviceFormFactor::Phone | DeviceFormFactor::Tablet => "mobile",
            DeviceFormFactor::Browser => "web",
            _ => "desktop",
        };
        let model = match profile.platform {
            DevicePlatform::Android => "NexSend Android",
            DevicePlatform::Windows => "NexSend Windows",
            DevicePlatform::Linux => "NexSend Linux",
            DevicePlatform::MacOs => "NexSend macOS",
            DevicePlatform::Ios => "NexSend iOS",
            DevicePlatform::Browser => "NexSend Web",
            DevicePlatform::ChromeOs => "NexSend ChromeOS",
        };
        Self {
            alias: profile.display_name.clone(),
            version: LOCALSEND_PROTOCOL_VERSION.to_string(),
            device_model: Some(model.to_string()),
            device_type: Some(device_type.to_string()),
            fingerprint: fingerprint.to_string(),
            port,
            protocol: protocol.to_string(),
            download,
            announce,
        }
    }

    pub fn to_info_response(&self) -> LocalSendInfoResponseDto {
        LocalSendInfoResponseDto {
            alias: self.alias.clone(),
            version: self.version.clone(),
            device_model: self.device_model.clone(),
            device_type: self.device_type.clone(),
            fingerprint: self.fingerprint.clone(),
            download: self.download,
        }
    }

    /// Converts a remote `LocalSendPeerDto` into a NexSend `DeviceProfile`, handling iOS, Android, macOS, Windows, Linux cleanly.
    pub fn to_device_profile(&self) -> DeviceProfile {
        let fp_upper = self.fingerprint.to_ascii_uppercase();
        let fp_digest = Sha256::digest(format!("NEXSEND-LS-ID:{fp_upper}").as_bytes());
        let device_id = hex::encode_upper(&fp_digest[..8]);
        let pk_hex = hex::encode(fp_digest);
        let model_lower = self
            .device_model
            .as_deref()
            .unwrap_or("")
            .to_ascii_lowercase();
        let form_factor = if model_lower.contains("ipad")
            || model_lower.contains("tablet")
            || self.device_type.as_deref() == Some("tablet")
        {
            DeviceFormFactor::Tablet
        } else {
            match self.device_type.as_deref().unwrap_or("desktop") {
                "mobile" => DeviceFormFactor::Phone,
                "web" => DeviceFormFactor::Browser,
                _ => DeviceFormFactor::Desktop,
            }
        };
        let platform = if model_lower.contains("ios")
            || model_lower.contains("iphone")
            || model_lower.contains("ipad")
        {
            DevicePlatform::Ios
        } else if model_lower.contains("android") {
            DevicePlatform::Android
        } else if model_lower.contains("win") {
            DevicePlatform::Windows
        } else if model_lower.contains("mac") {
            DevicePlatform::MacOs
        } else if model_lower.contains("chrome") {
            DevicePlatform::ChromeOs
        } else if form_factor == DeviceFormFactor::Phone || form_factor == DeviceFormFactor::Tablet
        {
            DevicePlatform::Android
        } else {
            DevicePlatform::Linux
        };
        DeviceProfile {
            device_id,
            display_name: if self.alias.trim().is_empty() {
                "LocalSend Peer".to_string()
            } else {
                self.alias.clone()
            },
            avatar_icon: "localsend_compat".to_string(),
            form_factor,
            platform,
            public_key_hex: pk_hex,
        }
    }
}

/// Optional timestamp metadata in `FileDto`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendFileMetadata {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub modified: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub accessed: Option<String>,
}

/// File entry inside LocalSend v2 `prepare-upload` / `prepare-download`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendFileDto {
    pub id: String,
    pub file_name: String,
    pub size: u64,
    pub file_type: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub sha256: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub preview: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub metadata: Option<LocalSendFileMetadata>,
}

/// Request body for `POST /api/localsend/v2/prepare-upload`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPrepareUploadRequest {
    pub info: LocalSendPeerDto,
    pub files: BTreeMap<String, LocalSendFileDto>,
}

/// Response body returned by `POST /api/localsend/v2/prepare-upload`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPrepareUploadResponse {
    pub session_id: String,
    pub files: BTreeMap<String, String>,
}

/// Response body returned by `POST /api/localsend/v2/prepare-download`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalSendPrepareDownloadResponse {
    pub info: LocalSendInfoResponseDto,
    pub session_id: String,
    pub files: BTreeMap<String, LocalSendFileDto>,
}

/// Summary returned after outbound LocalSend upload completes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalSendTransferSummary {
    pub session_id: String,
    pub uploaded_files_count: usize,
    pub total_bytes: u64,
}

fn normalize_localsend_file_type(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains('/') {
        return trimmed.to_string();
    }
    match trimmed.to_ascii_lowercase().as_str() {
        "image" => "image/*".to_string(),
        "video" => "video/*".to_string(),
        "pdf" => "application/pdf".to_string(),
        "text" => "text/plain".to_string(),
        "apk" => "application/vnd.android.package-archive".to_string(),
        _ => "application/octet-stream".to_string(),
    }
}

fn is_text_mime(raw: &str) -> bool {
    let lower = raw.trim().to_ascii_lowercase();
    lower == "text" || lower.starts_with("text/")
}

#[derive(Clone)]
struct PendingLocalSendFile {
    dto: LocalSendFileDto,
    clean_rel_path: String,
    token: String,
    attempts: u32,
    uploaded: bool,
}

struct ActiveLocalSendSession {
    sender_profile: DeviceProfile,
    sender_ip: IpAddr,
    files: BTreeMap<String, PendingLocalSendFile>,
    saved_paths: Vec<String>,
    last_activity: Instant,
    cancel_tx: watch::Sender<bool>,
    active_parts: Vec<PathBuf>,
}

impl ActiveLocalSendSession {
    fn is_abandoned(&self) -> bool {
        self.active_parts.is_empty() && self.last_activity.elapsed() >= UPLOAD_IDLE_LIMIT
    }
}

/// Ends an accepted transfer whose sender disappeared, so that it does not stay "in progress" and
/// keep other senders out.
fn watch_for_abandoned_upload(
    core: NexSendCore,
    state: &Arc<Mutex<ServerRuntimeState>>,
    session_id: String,
) {
    let state = Arc::downgrade(state);
    tokio::spawn(async move {
        loop {
            tokio::time::sleep(Duration::from_secs(10)).await;
            let Some(state) = state.upgrade() else {
                break;
            };
            let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
            match &st.active_upload {
                Some((id, session)) if *id == session_id => {
                    if session.is_abandoned() {
                        st.active_upload = None;
                        break;
                    }
                }
                _ => return,
            }
        }
        core.fail_transfer(&session_id, "The sender stopped sending.");
    });
}

struct PendingPrepareSlot {
    sender_ip: IpAddr,
    cancel_tx: watch::Sender<bool>,
}

struct WebDownloadSession {
    created_at: Instant,
    files: BTreeMap<String, (LocalSendFileDto, PathBuf)>,
}

#[derive(Default)]
struct ServerRuntimeState {
    pending_prepare: Option<PendingPrepareSlot>,
    active_upload: Option<(String, ActiveLocalSendSession)>,
    pin_attempts: HashMap<IpAddr, u32>,
    pin_order: VecDeque<IpAddr>,
    web_downloads: HashMap<IpAddr, (String, WebDownloadSession)>,
    dialing_back: HashSet<SocketAddr>,
}

impl ServerRuntimeState {
    fn check_pin(&mut self, ip: IpAddr, required_pin: Option<&str>, supplied_pin: Option<&str>) -> Result<(), (u16, &'static str, &'static [u8])> {
        let Some(req_pin) = required_pin.map(str::trim).filter(|s| !s.is_empty()) else {
            return Ok(());
        };
        let attempts = self.pin_attempts.get(&ip).copied().unwrap_or(0);
        if attempts >= MAX_PIN_ATTEMPTS {
            return Err((429, "Too Many Requests", br#"{"message":"Too many requests"}"#));
        }
        match supplied_pin {
            Some(p) if ct_eq_str(p.trim(), req_pin) => {
                self.pin_attempts.remove(&ip);
                Ok(())
            }
            Some(_) => {
                if !self.pin_attempts.contains_key(&ip) && self.pin_order.len() >= 200 {
                    if let Some(old) = self.pin_order.pop_front() {
                        self.pin_attempts.remove(&old);
                    }
                }
                if !self.pin_attempts.contains_key(&ip) {
                    self.pin_order.push_back(ip);
                }
                self.pin_attempts.insert(ip, attempts + 1);
                Err((401, "Unauthorized", br#"{"message":"Invalid PIN"}"#))
            }
            None => Err((401, "Unauthorized", br#"{"message":"PIN required"}"#)),
        }
    }
}

/// Embedded HTTP/1.1 + mTLS HTTPS server implementing LocalSend Protocol v2.2 & v1 compat.
pub struct LocalSendHttpServer {
    listener: TcpListener,
    local_addr: SocketAddr,
    save_dir: Arc<Mutex<PathBuf>>,
    state: Arc<Mutex<ServerRuntimeState>>,
    tls_acceptor: Option<TlsAcceptor>,
    tls_identity: Option<LocalSendTlsIdentity>,
}

impl LocalSendHttpServer {
    /// Binds a LocalSend server supporting both TLS (`https` mTLS) and plain HTTP on `bind_addr`.
    pub async fn bind(bind_addr: SocketAddr, save_dir: PathBuf) -> CoreResult<Self> {
        Self::bind_with_tls(bind_addr, save_dir, true).await
    }

    /// Binds with explicit TLS toggle (useful for testing plain-HTTP-only peers vs HTTPS mTLS).
    pub async fn bind_with_tls(
        bind_addr: SocketAddr,
        save_dir: PathBuf,
        enable_https: bool,
    ) -> CoreResult<Self> {
        let listener = TcpListener::bind(bind_addr).await.map_err(|e| {
            if e.kind() == std::io::ErrorKind::AddrInUse {
                CoreError::PortInUse {
                    port: bind_addr.port(),
                }
            } else {
                CoreError::ConnectionFailed {
                    detail: format!("Failed to bind LocalSend server on {bind_addr}: {e}"),
                }
            }
        })?;
        let local_addr = listener.local_addr().map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        let (tls_identity, tls_acceptor) = if enable_https {
            let id = LocalSendTlsIdentity::global_async().await?.clone();
            let acc = build_tls_acceptor(&id, false)?;
            (Some(id), Some(acc))
        } else {
            (None, None)
        };
        Ok(Self {
            listener,
            local_addr,
            save_dir: Arc::new(Mutex::new(save_dir)),
            state: Arc::new(Mutex::new(ServerRuntimeState::default())),
            tls_acceptor,
            tls_identity,
        })
    }

    pub fn local_addr(&self) -> SocketAddr {
        self.local_addr
    }

    pub fn fingerprint(&self) -> Option<&str> {
        self.tls_identity.as_ref().map(|i| i.fingerprint.as_str())
    }

    pub fn set_save_dir(&self, new_dir: PathBuf) {
        *self.save_dir.lock().unwrap_or_else(|e| e.into_inner()) = new_dir;
    }

    async fn accept_raw(
        &self,
    ) -> CoreResult<(
        TcpStream,
        SocketAddr,
        PathBuf,
        Arc<Mutex<ServerRuntimeState>>,
        Option<TlsAcceptor>,
        Option<LocalSendTlsIdentity>,
    )> {
        let (stream, peer_addr) = self.listener.accept().await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        let _ = stream.set_nodelay(true);
        let dir = self.save_dir.lock().unwrap_or_else(|e| e.into_inner()).clone();
        Ok((
            stream,
            peer_addr,
            dir,
            self.state.clone(),
            self.tls_acceptor.clone(),
            self.tls_identity.clone(),
        ))
    }

    /// Accepts and serves one HTTP or HTTPS connection against `core`.
    pub async fn accept_and_serve_once(&self, core: &NexSendCore) -> CoreResult<()> {
        let (tcp, peer_addr, save_dir, state, tls_acc, tls_id) = self.accept_raw().await?;
        serve_localsend_connection(tcp, peer_addr, core, &save_dir, state, tls_acc, tls_id, self.local_addr.port()).await
    }
}

#[allow(clippy::too_many_arguments)]
async fn serve_localsend_connection(
    tcp: TcpStream,
    peer_addr: SocketAddr,
    core: &NexSendCore,
    save_dir: &Path,
    state: Arc<Mutex<ServerRuntimeState>>,
    tls_acceptor: Option<TlsAcceptor>,
    tls_identity: Option<LocalSendTlsIdentity>,
    bound_port: u16,
) -> CoreResult<()> {
    let mut peek_byte = [0u8; 1];
    let n = tokio::time::timeout(HTTP_HEADER_TIMEOUT, tcp.peek(&mut peek_byte))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    if n == 0 {
        return Ok(());
    }

    let (mut io, client_cert_fp): (BoxedStream, Option<String>) = if peek_byte[0] == 0x16 {
        let Some(acc) = tls_acceptor else {
            return Err(CoreError::ConnectionFailed {
                detail: "TLS ClientHello received on HTTP-only listener".to_string(),
            });
        };
        let tls_stream = tokio::time::timeout(TLS_HANDSHAKE_TIMEOUT, acc.accept(tcp))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: format!("TLS accept failed: {e}"),
            })?;
        let fp = tls_stream
            .get_ref()
            .1
            .peer_certificates()
            .and_then(|certs| certs.first())
            .map(|c| fingerprint_from_cert_der(c.as_ref()));
        (Box::new(tls_stream), fp)
    } else {
        (Box::new(tcp), None)
    };

    // Reuse HTTP/1.1 keep-alive connection when client keeps socket open
    let mut leftover = Vec::new();
    let res = loop {
        let req = match read_http_req_head(&mut io, &mut leftover).await {
            Ok(Some(r)) => r,
            Ok(None) => break Ok(()),
            Err(e) => break Err(e),
        };
        let keep_alive = !req.close_requested;
        if let Err(e) = handle_localsend_http(
            &mut io,
            peer_addr,
            client_cert_fp.as_deref(),
            core,
            save_dir,
            &state,
            tls_identity.as_ref(),
            bound_port,
            req,
            &mut leftover,
        )
        .await
        {
            break Err(e);
        }
        if !keep_alive {
            break Ok(());
        }
    };
    let _ = tokio::time::timeout(Duration::from_secs(2), io.shutdown()).await;
    res
}

#[allow(clippy::too_many_arguments)]
async fn handle_localsend_http(
    stream: &mut BoxedStream,
    peer_addr: SocketAddr,
    client_cert_fp: Option<&str>,
    core: &NexSendCore,
    save_dir: &Path,
    state: &Arc<Mutex<ServerRuntimeState>>,
    tls_identity: Option<&LocalSendTlsIdentity>,
    bound_port: u16,
    req: SimpleHttpHead,
    leftover: &mut Vec<u8>,
) -> CoreResult<()> {
    let now = now_unix_ms();
    let snap = core.state_snapshot(now);
    let proto_str = if tls_identity.is_some() { "https" } else { "http" };
    let local_fp = tls_identity
        .map(|t| t.fingerprint.as_str())
        .unwrap_or(snap.local_profile.device_id.as_str());
    let has_staged = !snap.staged_send_items.is_empty();
    let local_dto = LocalSendPeerDto::from_nexsend_profile(
        &snap.local_profile,
        bound_port,
        proto_str,
        local_fp,
        has_staged,
        None,
    );

    match (req.method.as_str(), req.path.as_str()) {
        ("GET", "/api/localsend/v2/info") | ("GET", "/api/localsend/v1/info") => {
            let json = serde_json::to_vec(&local_dto.to_info_response()).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json, req.close_requested).await
        }

        ("POST", "/api/localsend/v2/register") | ("POST", "/api/localsend/v1/register") => {
            if req.content_length > MAX_JSON_BODY_BYTES as u64 {
                return write_simple_http(
                    stream,
                    413,
                    "Payload Too Large",
                    "application/json",
                    br#"{"message":"Register payload too large"}"#,
                    req.close_requested,
                )
                .await;
            }
            let body = read_json_body(stream, &req, leftover).await?;
            if let Ok(peer_dto) = serde_json::from_slice::<LocalSendPeerDto>(&body) {
                let fp_valid = match client_cert_fp {
                    Some(cert_fp) => peer_dto.fingerprint.eq_ignore_ascii_case(cert_fp),
                    None => true,
                };
                if fp_valid && !peer_dto.fingerprint.eq_ignore_ascii_case(local_fp) && peer_dto.port > 0 {
                    let ep_sock = SocketAddr::new(peer_addr.ip(), peer_dto.port);
                    let peer_prof = peer_dto.to_device_profile();
                    register_localsend_endpoint_meta_for(core, LocalSendEndpointMeta {
                        addr: ep_sock,
                        protocol: peer_dto.protocol.to_ascii_lowercase(),
                        fingerprint: Some(peer_dto.fingerprint.clone()),
                        version: peer_dto.version.clone(),
                        download: peer_dto.download,
                        device_id: peer_prof.device_id.clone(),
                        last_seen_unix_ms: now,
                    });
                    let proto_lbl = format!(
                        "LocalSend {} ({})",
                        peer_dto.version,
                        peer_dto.device_model.as_deref().unwrap_or("Peer")
                    );
                    core.notify_compat_peer_discovered(
                        peer_prof,
                        DiscoveryMethod::UdpBroadcast,
                        vec![TransportEndpoint {
                            kind: TransportKind::Lan,
                            address: ep_sock.to_string(),
                            rtt_ms: Some(3),
                        }],
                        PeerProtocolKind::LocalSend,
                        Some(proto_lbl),
                        now,
                    );
                }
            }
            let json = serde_json::to_vec(&local_dto.to_info_response()).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json, req.close_requested).await
        }

        ("POST", "/api/localsend/v2/prepare-upload") | ("POST", "/api/localsend/v1/send-request") => {
            // 1. PIN verification first (LocalSend spec order)
            let supplied_pin = req.query.get("pin").map(String::as_str);
            let pin_err = {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                st.check_pin(peer_addr.ip(), snap.settings.localsend_pin.as_deref(), supplied_pin)
                    .err()
            };
            if let Some((code, reason, body)) = pin_err {
                return write_simple_http(stream, code, reason, "application/json", body, req.close_requested).await;
            }

            if req.content_length > MAX_JSON_BODY_BYTES as u64 {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"Invalid prepare-upload Content-Length"}"#,
                    req.close_requested,
                )
                .await;
            }
            let body = read_json_body(stream, &req, leftover).await?;
            let Ok(prep) = serde_json::from_slice::<LocalSendPrepareUploadRequest>(&body) else {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"Invalid JSON body"}"#,
                    req.close_requested,
                )
                .await;
            };
            if prep.files.is_empty() || prep.files.len() > 2048 {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"No files provided"}"#,
                    req.close_requested,
                )
                .await;
            }

            // Concurrency guard: max 1 Pending/Active session at a time (409 Conflict per LocalSend spec)
            let (cancel_tx, mut cancel_rx) = watch::channel(false);
            let blocked_by_session = {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                let is_over = st.active_upload.as_ref().is_some_and(|(id, active)| {
                    active.is_abandoned() || core.is_transfer_stopped(id)
                });
                if is_over {
                    if let Some((id, ended)) = st.active_upload.take() {
                        let _ = ended.cancel_tx.send(true);
                        core.fail_transfer(&id, "The sender stopped sending.");
                    }
                }
                st.active_upload.is_some()
            };
            let blocked = blocked_by_session || {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if st.pending_prepare.is_some() {
                    true
                } else {
                    st.pending_prepare = Some(PendingPrepareSlot {
                        sender_ip: peer_addr.ip(),
                        cancel_tx: cancel_tx.clone(),
                    });
                    false
                }
            };
            if blocked {
                return write_simple_http(
                    stream,
                    409,
                    "Conflict",
                    "application/json",
                    br#"{"message":"Blocked by another session"}"#,
                    req.close_requested,
                )
                .await;
            }

            // Guard ensures pending_prepare slot is ALWAYS released even on error/disconnect
            struct PendingSlotGuard<'a>(&'a Arc<Mutex<ServerRuntimeState>>);
            impl<'a> Drop for PendingSlotGuard<'a> {
                fn drop(&mut self) {
                    if let Ok(mut st) = self.0.lock() {
                        st.pending_prepare = None;
                    }
                }
            }
            let _slot_guard = PendingSlotGuard(state);

            // A sender that completed TLS with a client certificate is whoever holds that
            // certificate's key, so the certificate fingerprint replaces the one written in the
            // request body, as the official LocalSend receiver does. Without a certificate
            // (plain HTTP, or a client that presents none) the fingerprint is only a claim.
            let (sender_profile, sender_proof) = match client_cert_fp {
                Some(cert_fp) => {
                    let mut proven = prep.info.clone();
                    proven.fingerprint = cert_fp.to_string();
                    (proven.to_device_profile(), SenderIdentityProof::Verified)
                }
                None => (prep.info.to_device_profile(), SenderIdentityProof::Unverified),
            };
            if core.is_peer_blocked(&sender_profile.device_id) {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Rejected"}"#,
                    req.close_requested,
                )
                .await;
            }

            let mut total_bytes = 0u64;
            let mut manifests = Vec::with_capacity(prep.files.len());
            let mut pending_files = BTreeMap::new();
            let mut text_preview: Option<String> = None;

            for (fid, fdto) in &prep.files {
                if fdto.size > MAX_UPLOAD_BYTES {
                    return write_simple_http(
                        stream,
                        413,
                        "Payload Too Large",
                        "application/json",
                        br#"{"message":"File exceeds maximum size limit"}"#,
                        req.close_requested,
                    )
                    .await;
                }
                let nfc_name: String = fdto.file_name.nfc().collect();
                let Ok(clean_rel) = sanitize_relative_path(&nfc_name) else {
                    return write_simple_http(
                        stream,
                        400,
                        "Bad Request",
                        "application/json",
                        br#"{"message":"Unsafe file path rejected"}"#,
                        req.close_requested,
                    )
                    .await;
                };
                let norm_mime = normalize_localsend_file_type(&fdto.file_type);
                total_bytes = total_bytes.saturating_add(fdto.size);
                if text_preview.is_none() && is_text_mime(&fdto.file_type) {
                    if let Some(ref p) = fdto.preview {
                        if !p.trim().is_empty() {
                            text_preview = Some(p.clone());
                        }
                    }
                }
                let kind = if is_text_mime(&fdto.file_type) && fdto.preview.is_some() {
                    TransferContentKind::TextOrLink
                } else if norm_mime.starts_with("image/") || norm_mime.starts_with("video/") {
                    TransferContentKind::PhotoOrVideo
                } else if clean_rel.contains('/') {
                    TransferContentKind::FolderItem
                } else {
                    TransferContentKind::File
                };
                let modified_unix_ms = fdto
                    .metadata
                    .as_ref()
                    .and_then(|m| m.modified.as_deref())
                    .and_then(parse_rfc3339_utc_ms)
                    .or(Some(now));
                manifests.push(TransferItemManifest {
                    file_id: fid.clone(),
                    relative_path: clean_rel.clone(),
                    size_bytes: fdto.size,
                    mime_type: norm_mime.clone(),
                    content_kind: kind,
                    total_chunks: 1,
                    full_file_blake3_hex: compute_blake3_hex(&[]),
                    thumbnail_base64: None,
                    is_executable_warning: is_executable_or_risky(&clean_rel),
                    modified_unix_ms,
                });

                let mut tok_bytes = [0u8; 16];
                rand::rngs::OsRng.fill_bytes(&mut tok_bytes);
                let mut dto_norm = fdto.clone();
                dto_norm.file_type = norm_mime;
                pending_files.insert(
                    fid.clone(),
                    PendingLocalSendFile {
                        dto: dto_norm,
                        clean_rel_path: clean_rel,
                        token: hex::encode(tok_bytes),
                        attempts: 0,
                        uploaded: false,
                    },
                );
            }

            if core.verify_sufficient_storage(save_dir, total_bytes).is_err() {
                return write_simple_http(
                    stream,
                    507,
                    "Insufficient Storage",
                    "application/json",
                    br#"{"message":"Insufficient storage space"}"#,
                    req.close_requested,
                )
                .await;
            }

            let session_id = core.next_transfer_id("ls-rx", now);
            // Empty nonce skips NexSend SAS prompt (LocalSend verifies identity via TLS cert / PIN).
            core.handle_incoming_transfer_offer_checked(
                &session_id,
                sender_profile.clone(),
                sender_proof,
                manifests,
                text_preview.clone(),
                TransportKind::Lan,
                64 * 1024,
                b"",
                false,
                Some(save_dir),
                now,
            )?;

            let initial_status = core
                .state_snapshot(now)
                .active_transfers
                .into_iter()
                .find(|t| t.transfer_id == session_id)
                .map(|t| t.status)
                .unwrap_or(TransferStatus::AwaitingReceiverApproval);

            let decision = if initial_status == TransferStatus::InProgress {
                ReceiverDecisionChoice::Accept
            } else {
                tokio::select! {
                    d = core.wait_for_incoming_transfer_decision(&session_id) => d,
                    _ = cancel_rx.changed() => {
                        core.fail_transfer(&session_id, "Cancelled by sender");
                        return write_simple_http(
                            stream,
                            403,
                            "Forbidden",
                            "application/json",
                            br#"{"message":"Cancelled by sender"}"#,
                            req.close_requested,
                        )
                        .await;
                    }
                }
            };

            if *cancel_rx.borrow() {
                core.fail_transfer(&session_id, "Cancelled by sender");
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Cancelled by sender"}"#,
                    req.close_requested,
                )
                .await;
            }

            if decision == ReceiverDecisionChoice::Decline {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Rejected"}"#,
                    req.close_requested,
                )
                .await;
            }

            // Text-only snippet with preview (LocalSend accepts with 204 No Content & skips /upload!)
            let is_single_text_preview = prep.files.len() == 1
                && pending_files
                    .values()
                    .next()
                    .is_some_and(|pf| is_text_mime(&pf.dto.file_type) && pf.dto.preview.is_some());

            if is_single_text_preview {
                if let Some(txt) = text_preview {
                    core.notify_incoming_text_received(
                        sender_profile.display_name.clone(),
                        txt,
                        None,
                        now_unix_ms(),
                    );
                }
                core.finalize_received_transfer(&session_id, Vec::new(), now_unix_ms());
                return write_simple_http(stream, 204, "No Content", "application/json", b"", req.close_requested)
                    .await;
            }

            let (_, accepted_subset) = core.incoming_transfer_consent_options(&session_id);
            if let Some(subset) = accepted_subset {
                let allowed: HashSet<&str> = subset.iter().map(String::as_str).collect();
                pending_files.retain(|fid, _| allowed.contains(fid.as_str()));
            }
            if pending_files.is_empty() {
                core.finalize_received_transfer(&session_id, Vec::new(), now_unix_ms());
                return write_simple_http(stream, 204, "No Content", "application/json", b"", req.close_requested)
                    .await;
            }

            let response_tokens: BTreeMap<String, String> = pending_files
                .iter()
                .map(|(fid, pf)| (fid.clone(), pf.token.clone()))
                .collect();

            {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                st.pending_prepare = None;
                st.active_upload = Some((
                    session_id.clone(),
                    ActiveLocalSendSession {
                        sender_profile,
                        sender_ip: peer_addr.ip(),
                        files: pending_files,
                        saved_paths: Vec::new(),
                        last_activity: Instant::now(),
                        cancel_tx,
                        active_parts: Vec::new(),
                    },
                ));
            }

            watch_for_abandoned_upload(core.clone(), state, session_id.clone());

            let resp = LocalSendPrepareUploadResponse {
                session_id,
                files: response_tokens,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json, req.close_requested).await
        }

        ("POST", "/api/localsend/v2/upload") | ("POST", "/api/localsend/v1/send") => {
            let session_id = req.query.get("sessionId").cloned().unwrap_or_default();
            let file_id = req.query.get("fileId").cloned().unwrap_or_default();
            let token = req.query.get("token").cloned().unwrap_or_default();
            if session_id.is_empty() || file_id.is_empty() || token.is_empty() {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"Missing parameters"}"#,
                    req.close_requested,
                )
                .await;
            }

            let lookup_res = {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                match st.active_upload.as_mut() {
                    Some((sid, sess)) if sid == &session_id && sess.sender_ip == peer_addr.ip() => {
                        let cancel_rx = sess.cancel_tx.subscribe();
                        let sender_profile = sess.sender_profile.clone();
                        match sess.files.get_mut(&file_id) {
                            None => Err((403u16, "Forbidden", br#"{"message":"Invalid token or IP address"}"# as &[u8])),
                            Some(pf) if pf.uploaded || pf.attempts >= MAX_UPLOAD_ATTEMPTS || !ct_eq_str(&pf.token, &token) => {
                                Err((403u16, "Forbidden", br#"{"message":"Invalid token or IP address"}"# as &[u8]))
                            }
                            Some(pf) => {
                                pf.attempts += 1;
                                Ok((sender_profile, pf.dto.clone(), pf.clean_rel_path.clone(), cancel_rx))
                            }
                        }
                    }
                    _ => Err((403u16, "Forbidden", br#"{"message":"Invalid token or IP address"}"# as &[u8])),
                }
            };
            let (sender_profile, file_dto, clean_rel, mut cancel_rx) = match lookup_res {
                Ok(v) => v,
                Err((code, status, body)) => {
                    return write_simple_http(stream, code, status, "application/json", body, req.close_requested).await;
                }
            };

            if req.has_content_length && !req.is_chunked && req.content_length != file_dto.size {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"Content-Length must match declared file size"}"#,
                    req.close_requested,
                )
                .await;
            }

            let (override_dir_opt, _) = core.incoming_transfer_consent_options(&session_id);
            let staged = prepare_incoming_part_file(
                core,
                save_dir,
                override_dir_opt,
                &sender_profile.display_name,
                &file_dto.file_type,
                &clean_rel,
                "ls",
            )
            .await
            .inspect_err(|e| core.fail_transfer(&session_id, e.to_string()))?;
            let part_path = staged.part_path.clone();
            {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if let Some((sid, sess)) = st.active_upload.as_mut() {
                    if sid == &session_id {
                        sess.active_parts.push(part_path.clone());
                    }
                }
            }

            let lim_core = core.clone();
            let dl_limiter = AsyncBandwidthLimiter::new(move || lim_core.max_download_bytes_per_sec());
            let stream_res = stream_localsend_upload_body(
                stream,
                &req,
                leftover,
                file_dto.size,
                &part_path,
                &dl_limiter,
                core,
                &session_id,
                &file_id,
                &mut cancel_rx,
            )
            .await;

            {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if let Some((sid, sess)) = st.active_upload.as_mut() {
                    if sid == &session_id {
                        sess.active_parts.retain(|p| p != &part_path);
                        sess.last_activity = Instant::now();
                    }
                }
            }

            let actual_sha256 = match stream_res {
                Ok(h) => h,
                Err(e) => {
                    let _ = fs::remove_file(&part_path).await;
                    core.fail_transfer(&session_id, e.to_string());
                    return Err(e);
                }
            };

            // Verify optional SHA-256 -> HTTP 422 allows sender retry up to MAX_UPLOAD_ATTEMPTS!
            if let Some(exp_sha) = file_dto.sha256.as_ref().filter(|s| !s.trim().is_empty()) {
                if !actual_sha256.eq_ignore_ascii_case(exp_sha.trim()) {
                    let _ = fs::remove_file(&part_path).await;
                    let exhausted = {
                        let st = state.lock().unwrap_or_else(|e| e.into_inner());
                        st.active_upload
                            .as_ref()
                            .and_then(|(_, s)| s.files.get(&file_id))
                            .is_some_and(|pf| pf.attempts >= MAX_UPLOAD_ATTEMPTS)
                    };
                    if exhausted {
                        core.fail_transfer(&session_id, "LocalSend SHA-256 verification failed");
                    }
                    return write_simple_http(
                        stream,
                        422,
                        "Unprocessable Entity",
                        "application/json",
                        br#"{"message":"Checksum mismatch"}"#,
                        req.close_requested,
                    )
                    .await;
                }
            }

            let incoming_mtime_ms = file_dto
                .metadata
                .as_ref()
                .and_then(|m| m.modified.as_deref())
                .and_then(parse_rfc3339_utc_ms);
            let final_path = finalize_incoming_part_file_with_mtime(
                core,
                &staged,
                file_dto.size,
                Some(&actual_sha256),
                incoming_mtime_ms,
            )
            .await
            .inspect_err(|e| core.fail_transfer(&session_id, e.to_string()))?;

            let _ = core.ingest_transfer_chunk_preverified(&session_id, &file_id, 0, now_unix_ms());

            if is_text_mime(&file_dto.file_type) && file_dto.size <= 1024 * 1024 {
                if let Ok(txt) = fs::read_to_string(&final_path).await {
                    core.notify_incoming_text_received(
                        sender_profile.display_name.clone(),
                        txt,
                        Some(final_path.display().to_string()),
                        now_unix_ms(),
                    );
                }
            }

            let maybe_completed_paths = {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if let Some((sid, sess)) = st.active_upload.as_mut() {
                    if sid == &session_id {
                        if let Some(pf) = sess.files.get_mut(&file_id) {
                            pf.uploaded = true;
                        }
                        sess.saved_paths.push(final_path.display().to_string());
                        if sess.files.values().all(|f| f.uploaded) {
                            let paths = sess.saved_paths.clone();
                            st.active_upload = None;
                            Some(paths)
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                } else {
                    None
                }
            };

            if let Some(saved_paths) = maybe_completed_paths {
                core.finalize_received_transfer(&session_id, saved_paths, now_unix_ms());
            }

            write_simple_http(stream, 200, "OK", "application/json", b"{}", req.close_requested).await
        }

        ("POST", "/api/localsend/v2/cancel") | ("POST", "/api/localsend/v1/cancel") => {
            let sid_q = req.query.get("sessionId").cloned();
            let mut cancelled_id = None;
            let mut parts_to_clean = Vec::new();
            {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if let Some(ref pend) = st.pending_prepare {
                    if pend.sender_ip == peer_addr.ip() {
                        let _ = pend.cancel_tx.send(true);
                    }
                }
                if let Some((ref active_sid, ref active_sess)) = st.active_upload {
                    let sid_matches = sid_q.as_deref().is_none_or(|q| q == active_sid);
                    if sid_matches && active_sess.sender_ip == peer_addr.ip() {
                        let _ = active_sess.cancel_tx.send(true);
                        parts_to_clean = active_sess.active_parts.clone();
                        cancelled_id = Some(active_sid.clone());
                        st.active_upload = None;
                    }
                }
            }
            for part in parts_to_clean {
                let _ = fs::remove_file(&part).await;
            }
            if let Some(sid) = cancelled_id {
                core.fail_transfer(&sid, "Transfer cancelled by LocalSend sender.");
            } else if let Some(local_transfer_id) = sid_q
                .as_deref()
                .and_then(|sid| outbound_transfer_for_remote_session(sid, peer_addr.ip()))
            {
                // Only the peer we are uploading to may cancel, and only that upload: the session
                // id it sends is resolved to our own transfer id, never used as one directly.
                core.fail_transfer(&local_transfer_id, "Transfer cancelled by remote LocalSend peer.");
            }
            write_simple_http(stream, 200, "OK", "application/json", b"{}", req.close_requested).await
        }

        ("POST", "/api/localsend/v2/prepare-download") => {
            if !localsend_web_download_allowed(&snap, core.is_browser_share_expired(None, now_unix_ms())) {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Web download not initialized."}"#,
                    true,
                )
                .await;
            }
            let supplied_pin = req.query.get("pin").map(String::as_str);
            let req_sid = req.query.get("sessionId").map(String::as_str);
            enum PrepDlAction {
                ErrResp(u16, &'static str, &'static [u8]),
                ReuseExisting(LocalSendPrepareDownloadResponse),
                NeedBuild,
            }
            let action = {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                if let Err((code, reason, body)) =
                    st.check_pin(peer_addr.ip(), snap.settings.localsend_pin.as_deref(), supplied_pin)
                {
                    PrepDlAction::ErrResp(code, reason, body)
                } else if let Some(req_s) = req_sid {
                    if let Some((saved_sid, existing)) = st.web_downloads.get(&peer_addr.ip()) {
                        if saved_sid == req_s && existing.created_at.elapsed() < SESSION_TTL {
                            let files_dto = existing
                                .files
                                .iter()
                                .map(|(id, (dto, _))| (id.clone(), dto.clone()))
                                .collect();
                            PrepDlAction::ReuseExisting(LocalSendPrepareDownloadResponse {
                                info: local_dto.to_info_response(),
                                session_id: saved_sid.clone(),
                                files: files_dto,
                            })
                        } else {
                            PrepDlAction::NeedBuild
                        }
                    } else {
                        PrepDlAction::NeedBuild
                    }
                } else {
                    PrepDlAction::NeedBuild
                }
            };
            match action {
                PrepDlAction::ErrResp(code, reason, body) => {
                    return write_simple_http(stream, code, reason, "application/json", body, req.close_requested).await;
                }
                PrepDlAction::ReuseExisting(resp) => {
                    let json = serde_json::to_vec(&resp).unwrap_or_default();
                    return write_simple_http(stream, 200, "OK", "application/json", &json, req.close_requested).await;
                }
                PrepDlAction::NeedBuild => {}
            }

            if snap.staged_send_items.is_empty() {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Web download not initialized."}"#,
                    req.close_requested,
                )
                .await;
            }

            let path_map = core.staged_disk_paths_snapshot();
            let mut files_map = BTreeMap::new();
            let mut dto_map = BTreeMap::new();
            for item in &snap.staged_send_items {
                if let Some(disk_path) = path_map.get(&item.file_id) {
                    let modified_rfc = fs::metadata(disk_path)
                        .await
                        .ok()
                        .and_then(|m| m.modified().ok())
                        .map(format_rfc3339_utc);
                    let dto = LocalSendFileDto {
                        id: item.file_id.clone(),
                        file_name: item.relative_path.clone(),
                        size: item.size_bytes,
                        file_type: item.mime_type.clone(),
                        sha256: None,
                        preview: None,
                        metadata: modified_rfc.map(|m| LocalSendFileMetadata {
                            modified: Some(m),
                            accessed: None,
                        }),
                    };
                    dto_map.insert(item.file_id.clone(), dto.clone());
                    files_map.insert(item.file_id.clone(), (dto, disk_path.clone()));
                }
            }
            if files_map.is_empty() {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"No downloadable files staged."}"#,
                    req.close_requested,
                )
                .await;
            }

            let dl_sid = format!("ls-dl-{}", rand::random::<u64>());
            {
                let mut st = state.lock().unwrap_or_else(|e| e.into_inner());
                st.web_downloads.insert(
                    peer_addr.ip(),
                    (
                        dl_sid.clone(),
                        WebDownloadSession {
                            created_at: Instant::now(),
                            files: files_map,
                        },
                    ),
                );
            }
            let resp = LocalSendPrepareDownloadResponse {
                info: local_dto.to_info_response(),
                session_id: dl_sid,
                files: dto_map,
            };
            let json = serde_json::to_vec(&resp).unwrap_or_default();
            write_simple_http(stream, 200, "OK", "application/json", &json, req.close_requested).await
        }

        ("GET", "/api/localsend/v2/download") => {
            let sid = req.query.get("sessionId").cloned().unwrap_or_default();
            let fid = req.query.get("fileId").cloned().unwrap_or_default();
            if sid.is_empty() || fid.is_empty() {
                return write_simple_http(
                    stream,
                    400,
                    "Bad Request",
                    "application/json",
                    br#"{"message":"Missing parameters"}"#,
                    req.close_requested,
                )
                .await;
            }
            let target = {
                let st = state.lock().unwrap_or_else(|e| e.into_inner());
                st.web_downloads
                    .get(&peer_addr.ip())
                    .filter(|(s, _)| s == &sid)
                    .and_then(|(_, sess)| sess.files.get(&fid))
                    .cloned()
            };
            let still_allowed =
                localsend_web_download_allowed(&snap, core.is_browser_share_expired(None, now_unix_ms()));
            let Some((dto, disk_path)) = target.filter(|_| still_allowed) else {
                return write_simple_http(
                    stream,
                    403,
                    "Forbidden",
                    "application/json",
                    br#"{"message":"Invalid session or file"}"#,
                    req.close_requested,
                )
                .await;
            };
            stream_file_download_response(stream, &dto, &disk_path, req.close_requested).await
        }

        ("GET", "/") => {
            let html = format!(
                "<!doctype html><html><head><meta charset='utf-8'><title>NexSend (LocalSend Compatible)</title></head><body style='font-family:system-ui;padding:24px'><h2>NexSend • LocalSend v2.2 Endpoint</h2><p>Device: {} ({})</p><p>Staged downloadable items: {}</p></body></html>",
                local_dto.alias,
                proto_str,
                snap.staged_send_items.len()
            );
            write_simple_http(stream, 200, "OK", "text/html; charset=utf-8", html.as_bytes(), req.close_requested).await
        }

        _ => {
            write_simple_http(
                stream,
                404,
                "Not Found",
                "application/json",
                br#"{"message":"Not Found"}"#,
                req.close_requested,
            )
            .await
        }
    }
}

/// Sends one or more files from disk to a LocalSend v2 peer (`https` pinned mTLS or `http`).
pub async fn send_to_localsend_v2_peer(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    files: &[OutgoingFileSpec],
) -> CoreResult<LocalSendTransferSummary> {
    if files.is_empty() {
        return Err(CoreError::ActionUnavailable {
            message: "No files provided for LocalSend upload.".to_string(),
        });
    }
    let tid = transfer_id.into();
    let peer_meta = resolve_or_probe_peer_meta(sender_core, target_addr).await;
    let use_https = peer_meta
        .as_ref()
        .is_some_and(|m| m.protocol.eq_ignore_ascii_case("https"));
    let expected_fp = peer_meta.as_ref().and_then(|m| m.fingerprint.clone());

    let local_profile = sender_core.local_identity().profile;
    let tls_id = if use_https {
        Some(LocalSendTlsIdentity::global_async().await?)
    } else {
        None
    };
    let local_fp = tls_id
        .map(|t| t.fingerprint.as_str())
        .unwrap_or(local_profile.device_id.as_str());
    let info_dto = LocalSendPeerDto::from_nexsend_profile(
        &local_profile,
        LOCALSEND_DEFAULT_PORT,
        if use_https { "https" } else { "http" },
        local_fp,
        false,
        None,
    );

    let mut dto_map = BTreeMap::new();
    let mut manifests = Vec::new();
    let mut total_bytes = 0u64;
    let mut file_specs_to_send = Vec::new();

    for spec in files {
        if spec.content_kind == TransferContentKind::Directory {
            continue;
        }
        if sender_core.is_transfer_stopped(&tid) {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
        let clean_rel = sanitize_relative_path(&spec.relative_path)?;
        let (size, sha256_hex, blake3_hex) = compute_file_sha256_and_blake3(&spec.local_disk_path).await?;
        let modified_rfc = fs::metadata(&spec.local_disk_path)
            .await
            .ok()
            .and_then(|m| m.modified().ok())
            .map(format_rfc3339_utc);
        total_bytes = total_bytes.saturating_add(size);
        dto_map.insert(
            spec.file_id.clone(),
            LocalSendFileDto {
                id: spec.file_id.clone(),
                file_name: clean_rel.clone(),
                size,
                file_type: spec.mime_type.clone(),
                sha256: Some(sha256_hex),
                preview: None,
                metadata: modified_rfc.map(|m| LocalSendFileMetadata {
                    modified: Some(m),
                    accessed: None,
                }),
            },
        );
        manifests.push(TransferItemManifest {
            file_id: spec.file_id.clone(),
            relative_path: clean_rel.clone(),
            size_bytes: size,
            mime_type: spec.mime_type.clone(),
            content_kind: spec.content_kind,
            total_chunks: 1,
            full_file_blake3_hex: blake3_hex,
            thumbnail_base64: None,
            is_executable_warning: is_executable_or_risky(&clean_rel),
            modified_unix_ms: Some(now_unix_ms()),
        });
        file_specs_to_send.push(spec.clone());
    }

    let remote_placeholder = DeviceProfile {
        device_id: peer_meta
            .as_ref()
            .map(|m| m.device_id.clone())
            .unwrap_or_else(|| format!("LS-{}", target_addr.ip())),
        display_name: format!("LocalSend ({target_addr})"),
        avatar_icon: "localsend_compat".to_string(),
        form_factor: DeviceFormFactor::Desktop,
        platform: DevicePlatform::Linux,
        public_key_hex: String::new(),
    };
    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &remote_placeholder,
        TransportKind::Lan,
        manifests,
        PROGRESS_REPORT_STEP_BYTES as u32,
        now_unix_ms(),
    );

    let prep_req = LocalSendPrepareUploadRequest {
        info: info_dto,
        files: dto_map,
    };
    let prep_json = serde_json::to_vec(&prep_req).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let (prep_status, prep_body) = prepare_localsend_upload_with_dynamic_pin(
        sender_core,
        target_addr,
        &tid,
        &prep_json,
        use_https,
        expected_fp.clone(),
        "LocalSend peer rejected prepare-upload",
    )
    .await?;

    if prep_status == 204 {
        sender_core.complete_outgoing_transfer(&tid, now_unix_ms());
        return Ok(LocalSendTransferSummary {
            session_id: tid,
            uploaded_files_count: 0,
            total_bytes: 0,
        });
    }

    let prep_resp: LocalSendPrepareUploadResponse =
        serde_json::from_slice(&prep_body).map_err(|e| CoreError::IoError {
            message: format!("Invalid LocalSend prepare-upload response: {e}"),
        })?;

    let _outbound_session =
        OutboundSessionGuard::register(&prep_resp.session_id, target_addr.ip(), &tid);

    // Pool(2) concurrent uploads matching official LocalSend app throughput
    let pool = Arc::new(Semaphore::new(2));
    let mut handles = Vec::new();

    for spec in file_specs_to_send {
        let Some(token) = prep_resp.files.get(&spec.file_id).cloned() else {
            continue;
        };
        let permit = pool.clone().acquire_owned().await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        let core_cl = sender_core.clone();
        let tid_cl = tid.clone();
        let sid_cl = prep_resp.session_id.clone();
        let fp_cl = expected_fp.clone();
        handles.push(tokio::spawn(async move {
            let _permit = permit;
            let lim_core = core_cl.clone();
            let up_limiter = AsyncBandwidthLimiter::new(move || lim_core.max_upload_bytes_per_sec());
            let path_with_q = format!(
                "/api/localsend/v2/upload?sessionId={}&fileId={}&token={}",
                percent_encode_query(&sid_cl),
                percent_encode_query(&spec.file_id),
                percent_encode_query(&token),
            );
            let mut last_status = 0u16;
            for attempt in 0..MAX_UPLOAD_ATTEMPTS {
                if core_cl.is_transfer_stopped(&tid_cl) {
                    let cancel_q = format!(
                        "/api/localsend/v2/cancel?sessionId={}",
                        percent_encode_query(&sid_cl)
                    );
                    let _ = send_localsend_post_bytes(
                        target_addr,
                        &cancel_q,
                        "application/json",
                        b"",
                        use_https,
                        fp_cl.clone(),
                    )
                    .await;
                    return Err(CoreError::IoError {
                        message: "Transfer cancelled by sender.".to_string(),
                    });
                }
                let st = stream_file_localsend_post(
                    target_addr,
                    &path_with_q,
                    &spec.local_disk_path,
                    &up_limiter,
                    &core_cl,
                    &tid_cl,
                    &spec.file_id,
                    use_https,
                    fp_cl.clone(),
                )
                .await?;
                last_status = st;
                if (200..300).contains(&st) {
                    let _ = core_cl.mark_outgoing_chunk_acked(&tid_cl, &spec.file_id, 0, 0, now_unix_ms());
                    return Ok(spec.local_disk_path.to_string_lossy().to_string());
                }
                if st != 422 || attempt + 1 == MAX_UPLOAD_ATTEMPTS {
                    break;
                }
            }
            Err(CoreError::IoError {
                message: format!("LocalSend file upload failed with HTTP {last_status}"),
            })
        }));
    }

    let mut sent_paths = Vec::new();
    for h in handles {
        match h.await {
            Ok(Ok(p)) => sent_paths.push(p),
            Ok(Err(e)) => {
                let cancel_q = format!(
                    "/api/localsend/v2/cancel?sessionId={}",
                    percent_encode_query(&prep_resp.session_id)
                );
                let _ = send_localsend_post_bytes(
                    target_addr,
                    &cancel_q,
                    "application/json",
                    b"",
                    use_https,
                    expected_fp,
                )
                .await;
                sender_core.fail_transfer(&tid, e.to_string());
                return Err(e);
            }
            Err(e) => {
                sender_core.fail_transfer(&tid, e.to_string());
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }
        }
    }

    sender_core.complete_outgoing_transfer_with_paths(&tid, Some(sent_paths.clone()), now_unix_ms());

    Ok(LocalSendTransferSummary {
        session_id: prep_resp.session_id,
        uploaded_files_count: sent_paths.len(),
        total_bytes,
    })
}

/// Sends a plain-text or URL snippet directly to a LocalSend v2 peer (`text/plain` + `preview`).
pub async fn send_text_to_localsend_peer(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    transfer_id: impl Into<String>,
    text_content: &str,
) -> CoreResult<LocalSendTransferSummary> {
    let tid = transfer_id.into();
    let peer_meta = resolve_or_probe_peer_meta(sender_core, target_addr).await;
    let use_https = peer_meta
        .as_ref()
        .is_some_and(|m| m.protocol.eq_ignore_ascii_case("https"));
    let expected_fp = peer_meta.as_ref().and_then(|m| m.fingerprint.clone());
    let local_profile = sender_core.local_identity().profile;
    let tls_id = if use_https {
        Some(LocalSendTlsIdentity::global_async().await?)
    } else {
        None
    };
    let local_fp = tls_id
        .map(|t| t.fingerprint.as_str())
        .unwrap_or(local_profile.device_id.as_str());
    let info_dto = LocalSendPeerDto::from_nexsend_profile(
        &local_profile,
        LOCALSEND_DEFAULT_PORT,
        if use_https { "https" } else { "http" },
        local_fp,
        false,
        None,
    );

    let raw = text_content.as_bytes();
    let file_id = format!("txt-{}", now_unix_ms());
    let sha_hex = hex::encode(Sha256::digest(raw));
    let blake3_hex = compute_blake3_hex(raw);

    let manifest = TransferItemManifest {
        file_id: file_id.clone(),
        relative_path: format!("{file_id}.txt"),
        size_bytes: raw.len() as u64,
        mime_type: "text/plain".to_string(),
        content_kind: TransferContentKind::TextOrLink,
        total_chunks: 1,
        full_file_blake3_hex: blake3_hex,
        thumbnail_base64: None,
        is_executable_warning: false,
        modified_unix_ms: Some(now_unix_ms()),
    };
    let remote_placeholder = DeviceProfile {
        device_id: peer_meta
            .as_ref()
            .map(|m| m.device_id.clone())
            .unwrap_or_else(|| format!("LS-{}", target_addr.ip())),
        display_name: format!("LocalSend ({target_addr})"),
        avatar_icon: "localsend_compat".to_string(),
        form_factor: DeviceFormFactor::Desktop,
        platform: DevicePlatform::Linux,
        public_key_hex: String::new(),
    };
    sender_core.register_outgoing_transfer_with_chunk_size(
        &tid,
        &remote_placeholder,
        TransportKind::Lan,
        vec![manifest],
        raw.len().max(1) as u32,
        now_unix_ms(),
    );

    let mut files = BTreeMap::new();
    files.insert(
        file_id.clone(),
        LocalSendFileDto {
            id: file_id.clone(),
            file_name: format!("{file_id}.txt"),
            size: raw.len() as u64,
            file_type: "text/plain".to_string(),
            sha256: Some(sha_hex),
            preview: if raw.len() <= 64_000 {
                Some(text_content.to_string())
            } else {
                None
            },
            metadata: None,
        },
    );
    let prep_json = serde_json::to_vec(&LocalSendPrepareUploadRequest {
        info: info_dto,
        files,
    })
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let (status, body) = prepare_localsend_upload_with_dynamic_pin(
        sender_core,
        target_addr,
        &tid,
        &prep_json,
        use_https,
        expected_fp.clone(),
        "LocalSend text send rejected",
    )
    .await?;

    if status == 204 {
        sender_core.complete_outgoing_transfer(&tid, now_unix_ms());
        return Ok(LocalSendTransferSummary {
            session_id: tid,
            uploaded_files_count: 0,
            total_bytes: raw.len() as u64,
        });
    }
    let resp: LocalSendPrepareUploadResponse =
        serde_json::from_slice(&body).map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    if let Some(token) = resp.files.get(&file_id) {
        let path_q = format!(
            "/api/localsend/v2/upload?sessionId={}&fileId={}&token={}",
            percent_encode_query(&resp.session_id),
            percent_encode_query(&file_id),
            percent_encode_query(token),
        );
        let (up_status, _) = send_localsend_post_bytes(
            target_addr,
            &path_q,
            "application/octet-stream",
            raw,
            use_https,
            expected_fp,
        )
        .await?;
        if !(200..300).contains(&up_status) {
            let msg = format!("LocalSend text upload failed (HTTP {up_status})");
            sender_core.fail_transfer(&tid, &msg);
            return Err(CoreError::IoError { message: msg });
        }
    }
    sender_core.complete_outgoing_transfer(&tid, now_unix_ms());
    Ok(LocalSendTransferSummary {
        session_id: resp.session_id,
        uploaded_files_count: 1,
        total_bytes: raw.len() as u64,
    })
}

async fn prepare_localsend_upload_with_dynamic_pin(
    sender_core: &NexSendCore,
    target_addr: SocketAddr,
    tid: &str,
    prep_json: &[u8],
    use_https: bool,
    expected_fp: Option<String>,
    rejection_prefix: &str,
) -> CoreResult<(u16, Vec<u8>)> {
    let mut query_suffix = String::new();
    let mut invalid_attempt = false;

    for _attempt in 0..5 {
        let prep_path = format!("/api/localsend/v2/prepare-upload{query_suffix}");
        let (status, body) = send_localsend_post_bytes(
            target_addr,
            &prep_path,
            "application/json",
            prep_json,
            use_https,
            expected_fp.clone(),
        )
        .await?;

        if status == 200 || status == 204 {
            return Ok((status, body));
        }
        if status == 401 {
            let (peer_id, peer_name) = sender_core
                .peer_profile_for_addr(target_addr)
                .map(|p| (p.device_id, p.display_name))
                .unwrap_or_else(|| {
                    (
                        format!("LS-{}", target_addr.ip()),
                        format!("LocalSend ({target_addr})"),
                    )
                });
            let Some(entered_pin) = sender_core
                .request_and_wait_for_localsend_pin(tid, &peer_id, &peer_name, invalid_attempt)
                .await
            else {
                let msg = "LocalSend PIN entry cancelled or timed out.".to_string();
                sender_core.fail_transfer(tid, &msg);
                return Err(CoreError::AuthenticationFailed);
            };
            query_suffix = format!("?pin={}", percent_encode_query(&entered_pin));
            invalid_attempt = true;
            continue;
        }
        if status == 429 {
            let msg = "LocalSend receiver rejected too many invalid PIN attempts (HTTP 429)."
                .to_string();
            sender_core.fail_transfer(tid, &msg);
            return Err(CoreError::AuthenticationFailed);
        }
        let msg = format!("{rejection_prefix} (HTTP {status})");
        sender_core.fail_transfer(tid, &msg);
        return Err(CoreError::IoError { message: msg });
    }

    let msg = "LocalSend receiver rejected too many invalid PIN attempts.".to_string();
    sender_core.fail_transfer(tid, &msg);
    Err(CoreError::AuthenticationFailed)
}

async fn resolve_or_probe_peer_meta(
    core: &NexSendCore,
    target_addr: SocketAddr,
) -> Option<LocalSendEndpointMeta> {
    if let Some(meta) = get_localsend_endpoint_meta(target_addr) {
        if meta.fingerprint.is_some() {
            return Some(meta);
        }
    }
    // Probe HTTPS first (LocalSend default), then plain HTTP
    for proto in ["https", "http"] {
        if let Ok((200, body, cert_fp)) = send_localsend_request_once(
            target_addr,
            "GET",
            "/api/localsend/v2/info",
            "application/json",
            b"",
            proto == "https",
            None,
            DISCOVERY_HTTP_TIMEOUT,
        )
        .await
        {
            if let Ok(info) = serde_json::from_slice::<LocalSendInfoResponseDto>(&body) {
                let fp = cert_fp.unwrap_or_else(|| info.fingerprint.clone());
                let meta = LocalSendEndpointMeta {
                    addr: target_addr,
                    protocol: proto.to_string(),
                    fingerprint: Some(fp),
                    version: info.version,
                    download: info.download,
                    device_id: format!("LS-{}", target_addr.ip()),
                    last_seen_unix_ms: now_unix_ms(),
                };
                register_localsend_endpoint_meta_for(core, meta.clone());
                return Some(meta);
            }
        }
    }
    get_localsend_endpoint_meta(target_addr)
}

/// Asks up to 254 of the nearest addresses of each local network over HTTP and HTTPS for
/// LocalSend, for networks that block UDP multicast.
pub async fn scan_localsend_subnets(
    core: &NexSendCore,
    local_ips: &[String],
    local_port: u16,
    local_fp: &str,
) {
    let mut probed = HashSet::new();
    let sem = Arc::new(Semaphore::new(48));
    let mut handles = Vec::new();
    let now = now_unix_ms();

    let own: Vec<Ipv4Addr> = local_ips
        .iter()
        .filter_map(|ip| ip.parse().ok())
        .filter(|ip: &Ipv4Addr| !ip.is_loopback() && !ip.is_unspecified())
        .collect();
    let masks = crate::net_discovery::enumerate_os_ipv4_interfaces_with_mask();
    for around in own.iter().take(3).copied() {
        let mask = masks
            .iter()
            .find(|(iface, _)| iface.ip_address == around.to_string())
            .map(|(_, mask)| *mask)
            .or_else(|| crate::local_routes::mask_of(around))
            .unwrap_or_else(|| Ipv4Addr::new(255, 255, 255, 0));
        let network = SweepNetwork { around, mask, gateway: None };
        for cand_ip in sweep_targets(&[network], &[], &own, REPEATED_SWEEP_HOSTS) {
            let target = SocketAddr::new(IpAddr::V4(cand_ip), LOCALSEND_DEFAULT_PORT);
            if !probed.insert(target) {
                continue;
            }
            let core_c = core.clone();
            let sem_c = sem.clone();
            let lfp = local_fp.to_string();
            handles.push(tokio::spawn(async move {
                let Ok(_permit) = sem_c.acquire().await else {
                    return;
                };
                for proto in ["https", "http"] {
                    if let Ok((200, body, cert_fp)) = send_localsend_request_once(
                        target,
                        "GET",
                        "/api/localsend/v2/info",
                        "application/json",
                        b"",
                        proto == "https",
                        None,
                        Duration::from_millis(400),
                    )
                    .await
                    {
                        if let Ok(info) = serde_json::from_slice::<LocalSendInfoResponseDto>(&body) {
                            if info.fingerprint.eq_ignore_ascii_case(&lfp) {
                                return;
                            }
                            let dto = LocalSendPeerDto {
                                alias: info.alias,
                                version: info.version,
                                device_model: info.device_model,
                                device_type: info.device_type,
                                fingerprint: cert_fp.unwrap_or(info.fingerprint),
                                port: LOCALSEND_DEFAULT_PORT,
                                protocol: proto.to_string(),
                                download: info.download,
                                announce: None,
                            };
                            let prof = dto.to_device_profile();
                            let proto_lbl = format!(
                                "LocalSend {} ({})",
                                dto.version,
                                dto.device_model.as_deref().unwrap_or("Peer")
                            );
                            register_localsend_endpoint_meta_for(&core_c, LocalSendEndpointMeta {
                                addr: target,
                                protocol: proto.to_string(),
                                fingerprint: Some(dto.fingerprint.clone()),
                                version: dto.version.clone(),
                                download: dto.download,
                                device_id: prof.device_id.clone(),
                                last_seen_unix_ms: now,
                            });
                            let _ = core_c.notify_compat_peer_discovered(
                                prof,
                                DiscoveryMethod::SubnetScan,
                                vec![TransportEndpoint {
                                    kind: TransportKind::Lan,
                                    address: target.to_string(),
                                    rtt_ms: Some(5),
                                }],
                                PeerProtocolKind::LocalSend,
                                Some(proto_lbl),
                                now,
                            );
                            let _ = local_port;
                            return;
                        }
                    }
                }
            }));
        }
    }
    for h in handles {
        let _ = h.await;
    }
}

/// Counts a check that a known LocalSend device did not answer, and takes the device off the
/// nearby list at the second one in a row. A device that is switched off says no goodbye, and
/// would otherwise stay in view until `LOCALSEND_STALE_TIMEOUT_MS`. A device that is only slow
/// to answer comes back with its next announcement or answered check.
pub(crate) fn note_missed_localsend_check(
    core: &NexSendCore,
    missed: &Mutex<HashMap<SocketAddr, u32>>,
    meta: &LocalSendEndpointMeta,
) {
    let misses = {
        let mut missed = missed.lock().unwrap_or_else(|e| e.into_inner());
        let count = missed.entry(meta.addr).or_insert(0);
        *count += 1;
        let misses = *count;
        if misses >= LOCALSEND_MISSED_CHECKS_UNTIL_GONE {
            // Counted afresh if the device comes back.
            missed.remove(&meta.addr);
        }
        misses
    };
    if misses < LOCALSEND_MISSED_CHECKS_UNTIL_GONE
        || core.peer_protocol_kind_for_id(&meta.device_id) != Some(PeerProtocolKind::LocalSend)
    {
        return;
    }
    // A device that is busy with a transfer may be too slow to answer, but it is there.
    let busy = core
        .state_snapshot(now_unix_ms())
        .active_transfers
        .iter()
        .any(|t| {
            t.peer_device_id == meta.device_id
                && matches!(
                    t.status,
                    TransferStatus::InProgress | TransferStatus::AwaitingReceiverApproval
                )
        });
    if !busy {
        core.notify_peer_lost(&meta.device_id);
    }
}

async fn send_localsend_multicast_burst(
    sockets: &[Arc<UdpSocket>],
    payload_bytes: Vec<u8>,
) {
    let target = SocketAddr::new(IpAddr::V4(LOCALSEND_MULTICAST_IPV4), LOCALSEND_DEFAULT_PORT);
    for delay_ms in [0u64, 100, 500] {
        if delay_ms > 0 {
            tokio::time::sleep(Duration::from_millis(delay_ms)).await;
        }
        for sock in sockets {
            let _ = sock.send_to(&payload_bytes, target).await;
        }
    }
}

/// Spawns the lifecycle-managed LocalSend v2.2 Multicast + HTTPS/HTTP bridge inside `NexSendRuntime`.
pub(crate) fn spawn_runtime_localsend_loop(
    core: NexSendCore,
    base_bind_ip: IpAddr,
    default_save_dir: PathBuf,
    heartbeat_interval: Duration,
    mut shutdown_rx: watch::Receiver<bool>,
    mut reconfig_rx: watch::Receiver<u64>,
    mut manual_scan_rx: watch::Receiver<u64>,
) -> JoinHandle<()> {
    tokio::spawn(async move {
        let conn_sem = Arc::new(Semaphore::new(64));
        loop {
            if *shutdown_rx.borrow() {
                break;
            }
            let snap = core.state_snapshot(now_unix_ms());
            let should_run = core.is_server_running() && snap.settings.enable_localsend_compat;
            if !should_run {
                core.remove_peers_by_protocol(PeerProtocolKind::LocalSend);
                clear_localsend_endpoints_found_by(core.instance_token());
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        if *shutdown_rx.borrow() {
                            break;
                        }
                    }
                    _ = reconfig_rx.changed() => continue,
                }
                continue;
            }

            let resolve_save_dir = |s: &crate::settings::AppSettings| -> PathBuf {
                let cfg_dl = s.save_rules.default_download_dir.trim();
                if cfg_dl.is_empty() || cfg_dl == "Downloads/NexSend" {
                    default_save_dir.clone()
                } else {
                    PathBuf::from(cfg_dl)
                }
            };
            let save_dir = resolve_save_dir(&snap.settings);
            let bound_local_ips = snap.local_ips.clone();
            let initial_port = if base_bind_ip.is_loopback() {
                0
            } else {
                LOCALSEND_DEFAULT_PORT
            };

            let server = match LocalSendHttpServer::bind(
                SocketAddr::new(base_bind_ip, initial_port),
                save_dir.clone(),
            )
            .await
            {
                Ok(s) => s,
                Err(CoreError::PortInUse { .. }) if initial_port != 0 => {
                    // Brief pause handles rapid off->on cycling before falling back to an ephemeral port.
                    tokio::time::sleep(Duration::from_millis(80)).await;
                    match LocalSendHttpServer::bind(
                        SocketAddr::new(base_bind_ip, initial_port),
                        save_dir.clone(),
                    )
                    .await
                    {
                        Ok(s) => s,
                        Err(_) => match LocalSendHttpServer::bind(
                            SocketAddr::new(base_bind_ip, 0),
                            save_dir,
                        )
                        .await
                        {
                            Ok(s) => s,
                            Err(err) => {
                                tracing::warn!(%err, "LocalSend compat HTTP/HTTPS bind skipped");
                                tokio::select! {
                                    _ = shutdown_rx.changed() => break,
                                    _ = reconfig_rx.changed() => continue,
                                }
                            }
                        },
                    }
                }
                Err(_) => match LocalSendHttpServer::bind(SocketAddr::new(base_bind_ip, 0), save_dir).await {
                    Ok(s) => s,
                    Err(err) => {
                        tracing::warn!(%err, "LocalSend compat HTTP/HTTPS bind skipped");
                        tokio::select! {
                            _ = shutdown_rx.changed() => break,
                            _ = reconfig_rx.changed() => continue,
                        }
                    }
                },
            };

            let http_port = server.local_addr().port();
            let local_fp = server
                .fingerprint()
                .map(ToString::to_string)
                .unwrap_or_else(|| snap.local_profile.device_id.clone());

            let mcast_sockets = if base_bind_ip.is_loopback() {
                Vec::new()
            } else {
                bind_localsend_multicast_sockets(&snap.local_ips).await
            };
            let mcast_senders: Vec<Arc<UdpSocket>> = mcast_sockets
                .into_iter()
                .map(|(_, s)| Arc::new(s))
                .collect();

            let (udp_pkt_tx, mut udp_pkt_rx) =
                tokio::sync::mpsc::channel::<(Vec<u8>, SocketAddr)>(64);
            let mut udp_reader_handles = Vec::with_capacity(mcast_senders.len());
            for sock in &mcast_senders {
                let s_cl = sock.clone();
                let tx_cl = udp_pkt_tx.clone();
                udp_reader_handles.push(tokio::spawn(async move {
                    let mut buf = [0u8; 4096];
                    loop {
                        match s_cl.recv_from(&mut buf).await {
                            Ok((len, src)) => {
                                if tx_cl.send((buf[..len].to_vec(), src)).await.is_err() {
                                    break;
                                }
                            }
                            Err(_) => tokio::time::sleep(Duration::from_millis(50)).await,
                        }
                    }
                }));
            }
            drop(udp_pkt_tx);

            // Emit initial LocalSend [100ms, 500ms] startup burst
            if !mcast_senders.is_empty() && snap.effective_visibility != VisibilityMode::Hidden {
                let ann = LocalSendPeerDto::from_nexsend_profile(
                    &snap.local_profile,
                    http_port,
                    "https",
                    &local_fp,
                    !snap.staged_send_items.is_empty(),
                    Some(true),
                );
                if let Ok(bytes) = serde_json::to_vec(&ann) {
                    send_localsend_multicast_burst(&mcast_senders, bytes).await;
                }
            }

            // Checks in a row that a known LocalSend device has left unanswered.
            let missed_checks: Arc<Mutex<HashMap<SocketAddr, u32>>> = Arc::default();
            let mut ticker = tokio::time::interval(heartbeat_interval.max(Duration::from_secs(12)));
            ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Delay);

            loop {
                tokio::select! {
                    _ = shutdown_rx.changed() => {
                        for h in udp_reader_handles {
                            h.abort();
                        }
                        return;
                    }
                    _ = reconfig_rx.changed() => {
                        let s = core.state_snapshot(now_unix_ms());
                        if !core.is_server_running()
                            || !s.settings.enable_localsend_compat
                            || s.local_ips != bound_local_ips
                        {
                            for h in udp_reader_handles {
                                h.abort();
                            }
                            break;
                        }
                        server.set_save_dir(resolve_save_dir(&s.settings));
                    }
                    _ = manual_scan_rx.changed() => {
                        let s = core.state_snapshot(now_unix_ms());
                        if !mcast_senders.is_empty() && s.effective_visibility != VisibilityMode::Hidden {
                            let ann = LocalSendPeerDto::from_nexsend_profile(
                                &s.local_profile,
                                http_port,
                                "https",
                                &local_fp,
                                !s.staged_send_items.is_empty(),
                                Some(true),
                            );
                            if let Ok(bytes) = serde_json::to_vec(&ann) {
                                send_localsend_multicast_burst(&mcast_senders, bytes).await;
                            }
                        }
                        let core_s = core.clone();
                        let ips = s.local_ips.clone();
                        let fp_s = local_fp.clone();
                        tokio::spawn(async move {
                            scan_localsend_subnets(&core_s, &ips, http_port, &fp_s).await;
                        });
                    }
                    _ = ticker.tick() => {
                        let s = core.state_snapshot(now_unix_ms());
                        if !mcast_senders.is_empty() && s.effective_visibility != VisibilityMode::Hidden {
                            let ann = LocalSendPeerDto::from_nexsend_profile(
                                &s.local_profile,
                                http_port,
                                "https",
                                &local_fp,
                                !s.staged_send_items.is_empty(),
                                Some(true),
                            );
                            if let Ok(bytes) = serde_json::to_vec(&ann) {
                                let mcast_target = SocketAddr::new(IpAddr::V4(LOCALSEND_MULTICAST_IPV4), LOCALSEND_DEFAULT_PORT);
                                for sock in &mcast_senders {
                                    let _ = sock.send_to(&bytes, mcast_target).await;
                                }
                            }
                        }
                        // Lightweight HTTP/HTTPS /info keepalive probe on discovered LocalSend peers so
                        // quiet peers stay visible beyond NexSend's 18s native UDP timer.
                        let metas = localsend_endpoints_found_by(core.instance_token());
                        for meta in metas {
                            let core_p = core.clone();
                            let missed = missed_checks.clone();
                            tokio::spawn(async move {
                                let use_tls = meta.protocol.eq_ignore_ascii_case("https");
                                if let Ok((200, body, cert_fp)) = send_localsend_request_once(
                                    meta.addr,
                                    "GET",
                                    "/api/localsend/v2/info",
                                    "application/json",
                                    b"",
                                    use_tls,
                                    meta.fingerprint.clone(),
                                    DISCOVERY_HTTP_TIMEOUT,
                                )
                                .await
                                {
                                    if let Ok(info) = serde_json::from_slice::<LocalSendInfoResponseDto>(&body) {
                                        let dto = LocalSendPeerDto {
                                            alias: info.alias,
                                            version: info.version,
                                            device_model: info.device_model,
                                            device_type: info.device_type,
                                            fingerprint: cert_fp.unwrap_or(info.fingerprint),
                                            port: meta.addr.port(),
                                            protocol: meta.protocol.clone(),
                                            download: info.download,
                                            announce: None,
                                        };
                                        let prof = dto.to_device_profile();
                                        let lbl = format!(
                                            "LocalSend {} ({})",
                                            dto.version,
                                            dto.device_model.as_deref().unwrap_or("Peer")
                                        );
                                        let _ = core_p.notify_compat_peer_discovered(
                                            prof,
                                            DiscoveryMethod::UdpBroadcast,
                                            vec![TransportEndpoint {
                                                kind: TransportKind::Lan,
                                                address: meta.addr.to_string(),
                                                rtt_ms: Some(3),
                                            }],
                                            PeerProtocolKind::LocalSend,
                                            Some(lbl),
                                            now_unix_ms(),
                                        );
                                    }
                                    missed.lock().unwrap_or_else(|e| e.into_inner()).remove(&meta.addr);
                                } else {
                                    note_missed_localsend_check(&core_p, &missed, &meta);
                                }
                            });
                        }
                    }
                    Some((pkt_bytes, src_addr)) = udp_pkt_rx.recv() => {
                        if let Ok(dto) = serde_json::from_slice::<LocalSendPeerDto>(&pkt_bytes) {
                                let s = core.state_snapshot(now_unix_ms());
                                if !dto.fingerprint.eq_ignore_ascii_case(&local_fp) && dto.port > 0 {
                                    let ep_sock = SocketAddr::new(src_addr.ip(), dto.port);
                                    let peer_prof = dto.to_device_profile();
                                    let use_https = dto.protocol.eq_ignore_ascii_case("https");
                                    register_localsend_endpoint_meta_for(&core, LocalSendEndpointMeta {
                                        addr: ep_sock,
                                        protocol: dto.protocol.to_ascii_lowercase(),
                                        fingerprint: Some(dto.fingerprint.clone()),
                                        version: dto.version.clone(),
                                        download: dto.download,
                                        device_id: peer_prof.device_id.clone(),
                                        last_seen_unix_ms: now_unix_ms(),
                                    });
                                    let lbl = format!(
                                        "LocalSend {} ({})",
                                        dto.version,
                                        dto.device_model.as_deref().unwrap_or("Peer")
                                    );
                                    core.notify_compat_peer_discovered(
                                        peer_prof,
                                        DiscoveryMethod::UdpBroadcast,
                                        vec![TransportEndpoint {
                                            kind: TransportKind::Lan,
                                            address: ep_sock.to_string(),
                                            rtt_ms: Some(3),
                                        }],
                                        PeerProtocolKind::LocalSend,
                                        Some(lbl),
                                        now_unix_ms(),
                                    );
                                    if dto.announce == Some(true)
                                        && s.effective_visibility != VisibilityMode::Hidden
                                    {
                                        let should_dial = {
                                            let mut st = server.state.lock().unwrap_or_else(|e| e.into_inner());
                                            st.dialing_back.insert(ep_sock)
                                        };
                                        if should_dial {
                                            let reg = LocalSendPeerDto::from_nexsend_profile(
                                                &s.local_profile,
                                                http_port,
                                                "https",
                                                &local_fp,
                                                !s.staged_send_items.is_empty(),
                                                Some(false),
                                            );
                                            let expected_fp = Some(dto.fingerprint.clone());
                                            let srv_state = server.state.clone();
                                            if let Ok(reg_bytes) = serde_json::to_vec(&reg) {
                                                tokio::spawn(async move {
                                                    let _ = send_localsend_request_once(
                                                        ep_sock,
                                                        "POST",
                                                        "/api/localsend/v2/register",
                                                        "application/json",
                                                        &reg_bytes,
                                                        use_https,
                                                        expected_fp,
                                                        DISCOVERY_HTTP_TIMEOUT,
                                                    )
                                                    .await;
                                                    if let Ok(mut st) = srv_state.lock() {
                                                        st.dialing_back.remove(&ep_sock);
                                                    }
                                                });
                                            }
                                        }
                                    }
                                }
                            }
                    }
                    acc = server.accept_raw() => {
                        if let Ok((tcp, peer_addr, dir, st, tls_acc, tls_id)) = acc {
                            let Ok(permit) = conn_sem.clone().try_acquire_owned() else {
                                continue;
                            };
                            let c = core.clone();
                            tokio::spawn(async move {
                                let _permit = permit;
                                let _ = serve_localsend_connection(
                                    tcp,
                                    peer_addr,
                                    &c,
                                    &dir,
                                    st,
                                    tls_acc,
                                    tls_id,
                                    http_port,
                                )
                                .await;
                            });
                        }
                    }
                }
            }
        }
    })
}

async fn bind_localsend_multicast_sockets(local_ips: &[String]) -> Vec<(Ipv4Addr, UdpSocket)> {
    let os_ifaces = crate::net_discovery::enumerate_os_network_interfaces();
    let mut candidate_ips: Vec<Ipv4Addr> = os_ifaces
        .into_iter()
        .filter(is_safe_local_interface)
        .filter_map(|i| i.ip_address.parse::<Ipv4Addr>().ok())
        .collect();
    for raw in local_ips {
        if let Ok(ip) = raw.parse::<Ipv4Addr>() {
            if !ip.is_loopback() && !ip.is_unspecified() && !candidate_ips.contains(&ip) {
                candidate_ips.push(ip);
            }
        }
    }
    // Binding on `0.0.0.0` lets the OS pick the interface, which must not be mobile data.
    if candidate_ips.is_empty() && crate::net_discovery::default_route_is_local_only() {
        candidate_ips.push(Ipv4Addr::UNSPECIFIED);
    }

    let mut out = Vec::new();
    for (idx, &iface_ip) in candidate_ips.iter().enumerate() {
        let port = if idx == 0 { LOCALSEND_DEFAULT_PORT } else { 0 };
        let Ok(raw_sock) = socket2::Socket::new(
            socket2::Domain::IPV4,
            socket2::Type::DGRAM,
            Some(socket2::Protocol::UDP),
        ) else {
            continue;
        };
        let _ = raw_sock.set_reuse_address(true);
        #[cfg(any(
            target_os = "linux",
            target_os = "android",
            target_os = "macos",
            target_os = "ios",
            target_os = "freebsd",
            target_os = "netbsd",
            target_os = "openbsd"
        ))]
        {
            let _ = raw_sock.set_reuse_port(true);
        }
        if raw_sock.set_nonblocking(true).is_err() {
            continue;
        }
        let bind_ok = raw_sock
            .bind(&socket2::SockAddr::from(SocketAddr::from((
                [0, 0, 0, 0],
                port,
            ))))
            .is_ok()
            || (port != 0
                && raw_sock
                    .bind(&socket2::SockAddr::from(SocketAddr::from(([0, 0, 0, 0], 0))))
                    .is_ok());
        if !bind_ok {
            continue;
        }
        if !iface_ip.is_unspecified() {
            let _ = raw_sock.set_multicast_if_v4(&iface_ip);
        }
        let std_sock: std::net::UdpSocket = raw_sock.into();
        let Ok(sock) = UdpSocket::from_std(std_sock) else {
            continue;
        };
        let _ = sock.set_multicast_loop_v4(false);
        let _ = sock.set_multicast_ttl_v4(1);
        let _ = sock.join_multicast_v4(LOCALSEND_MULTICAST_IPV4, iface_ip);
        out.push((iface_ip, sock));
    }
    out
}

struct SimpleHttpHead {
    method: String,
    path: String,
    query: HashMap<String, String>,
    content_length: u64,
    has_content_length: bool,
    is_chunked: bool,
    close_requested: bool,
}

async fn read_http_req_head(
    stream: &mut BoxedStream,
    leftover: &mut Vec<u8>,
) -> CoreResult<Option<SimpleHttpHead>> {
    let mut buf = std::mem::take(leftover);
    let mut tmp = [0u8; 4096];
    let deadline = tokio::time::Instant::now() + HTTP_HEADER_TIMEOUT;
    let hdr_end = loop {
        if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
            break pos;
        }
        if buf.len() > 64 * 1024 {
            return Err(CoreError::InvalidConfiguration {
                reason: "HTTP headers exceed 64 KiB".to_string(),
            });
        }
        let n = tokio::time::timeout_at(deadline, stream.read(&mut tmp))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            if buf.is_empty() {
                return Ok(None);
            }
            return Err(CoreError::IoError {
                message: "Client closed HTTP connection".to_string(),
            });
        }
        buf.extend_from_slice(&tmp[..n]);
    };

    let hdr_str = String::from_utf8_lossy(&buf[..hdr_end]).to_string();
    let mut lines = hdr_str.lines();
    let first = lines.next().unwrap_or("");
    let mut parts = first.split_whitespace();
    let method = parts.next().unwrap_or("GET").to_ascii_uppercase();
    let raw_target = parts.next().unwrap_or("/");
    let (path, query_str) = match raw_target.split_once('?') {
        Some((p, q)) => (p.to_string(), Some(q)),
        None => (raw_target.to_string(), None),
    };
    let mut query = HashMap::new();
    if let Some(qs) = query_str {
        for pair in qs.split('&') {
            if let Some((k, v)) = pair.split_once('=') {
                query.insert(percent_decode(k), percent_decode(v));
            }
        }
    }

    let mut content_length = 0u64;
    let mut has_content_length = false;
    let mut is_chunked = false;
    let mut close_requested = first.ends_with("HTTP/1.0");
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            let kl = k.trim();
            let vl = v.trim();
            if kl.eq_ignore_ascii_case("content-length") {
                content_length = vl.parse::<u64>().map_err(|_| CoreError::InvalidConfiguration {
                    reason: "Invalid Content-Length".to_string(),
                })?;
                has_content_length = true;
            } else if kl.eq_ignore_ascii_case("transfer-encoding")
                && vl.to_ascii_lowercase().contains("chunked")
            {
                is_chunked = true;
            } else if kl.eq_ignore_ascii_case("connection") {
                if vl.eq_ignore_ascii_case("close") {
                    close_requested = true;
                } else if vl.eq_ignore_ascii_case("keep-alive") {
                    close_requested = false;
                }
            }
        }
    }

    let body_start = hdr_end + 4;
    if buf.len() > body_start {
        *leftover = buf[body_start..].to_vec();
    }

    Ok(Some(SimpleHttpHead {
        method,
        path,
        query,
        content_length,
        has_content_length,
        is_chunked,
        close_requested,
    }))
}

async fn read_json_body(
    stream: &mut BoxedStream,
    req: &SimpleHttpHead,
    leftover: &mut Vec<u8>,
) -> CoreResult<Vec<u8>> {
    if req.is_chunked {
        return read_chunked_bytes_capped(stream, leftover, MAX_JSON_BODY_BYTES).await;
    }
    let expected = req.content_length as usize;
    let mut out = Vec::with_capacity(expected);
    let take = leftover.len().min(expected);
    if take > 0 {
        out.extend_from_slice(&leftover[..take]);
        leftover.drain(..take);
    }
    let mut tmp = [0u8; 8192];
    while out.len() < expected {
        let rem = (expected - out.len()).min(tmp.len());
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp[..rem]))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Unexpected EOF reading LocalSend JSON body".to_string(),
            });
        }
        out.extend_from_slice(&tmp[..n]);
    }
    Ok(out)
}

/// Outbound uploads in flight, keyed by the receiver-issued session id, so that a `/cancel`
/// from that receiver can be mapped to the local transfer it refers to.
fn outbound_sessions() -> &'static Mutex<HashMap<String, (IpAddr, String)>> {
    static SESSIONS: OnceLock<Mutex<HashMap<String, (IpAddr, String)>>> = OnceLock::new();
    SESSIONS.get_or_init(|| Mutex::new(HashMap::new()))
}

/// Returns the local transfer id for `remote_session_id` when `peer_ip` is the receiver of it.
fn outbound_transfer_for_remote_session(remote_session_id: &str, peer_ip: IpAddr) -> Option<String> {
    let sessions = outbound_sessions().lock().unwrap_or_else(|e| e.into_inner());
    sessions
        .get(remote_session_id)
        .filter(|(receiver_ip, _)| *receiver_ip == peer_ip)
        .map(|(_, local_transfer_id)| local_transfer_id.clone())
}

/// Keeps an outbound session registered for as long as its upload runs.
struct OutboundSessionGuard {
    remote_session_id: String,
}

impl OutboundSessionGuard {
    fn register(remote_session_id: &str, receiver_ip: IpAddr, local_transfer_id: &str) -> Self {
        outbound_sessions()
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .insert(
                remote_session_id.to_string(),
                (receiver_ip, local_transfer_id.to_string()),
            );
        Self {
            remote_session_id: remote_session_id.to_string(),
        }
    }
}

impl Drop for OutboundSessionGuard {
    fn drop(&mut self) {
        outbound_sessions()
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .remove(&self.remote_session_id);
    }
}

/// Decides whether the LocalSend "download from sender" API may expose the Browser Share items.
///
/// Those items are the same files the Browser Share portal serves, so this route must not be a
/// way around the portal's controls: the share has to be running and unexpired, and when the host
/// protects the portal with a PIN or per-visitor approval, a LocalSend PIN must protect this route.
fn localsend_web_download_allowed(snap: &crate::boundary::CoreStateSnapshot, share_expired: bool) -> bool {
    let share = &snap.browser_share;
    if share.status != crate::web_share::BrowserShareStatus::Running || share_expired {
        return false;
    }
    let portal_is_gated = share.pin_code.is_some() || share.require_visitor_approval;
    let has_localsend_pin = snap
        .settings
        .localsend_pin
        .as_deref()
        .is_some_and(|pin| !pin.trim().is_empty());
    !portal_is_gated || has_localsend_pin
}

/// Longest chunk-size line (hex size plus extensions) accepted from a peer.
const MAX_CHUNK_SIZE_LINE_BYTES: usize = 1024;

async fn read_line_crlf(stream: &mut BoxedStream, buf: &mut Vec<u8>) -> CoreResult<String> {
    let mut tmp = [0u8; 256];
    loop {
        // A chunk-size line always starts at the front of `buf`, so only that window is searched.
        let window = &buf[..buf.len().min(MAX_CHUNK_SIZE_LINE_BYTES + 2)];
        if let Some(pos) = window.windows(2).position(|w| w == b"\r\n") {
            let line = String::from_utf8_lossy(&buf[..pos]).to_string();
            buf.drain(..pos + 2);
            return Ok(line);
        }
        if buf.len() > MAX_CHUNK_SIZE_LINE_BYTES {
            return Err(CoreError::IoError {
                message: "HTTP chunk size line is too long".to_string(),
            });
        }
        let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp))
            .await
            .map_err(|_| CoreError::ConnectionTimedOut)?
            .map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
        if n == 0 {
            return Err(CoreError::IoError {
                message: "Unexpected EOF in chunked stream".to_string(),
            });
        }
        buf.extend_from_slice(&tmp[..n]);
    }
}

async fn read_chunked_bytes_capped(
    stream: &mut BoxedStream,
    leftover: &mut Vec<u8>,
    max_bytes: usize,
) -> CoreResult<Vec<u8>> {
    let mut out = Vec::new();
    loop {
        let sz_line = read_line_crlf(stream, leftover).await?;
        let hex_part = sz_line.split(';').next().unwrap_or("").trim();
        let chunk_len = usize::from_str_radix(hex_part, 16).map_err(|_| CoreError::IoError {
            message: "Invalid HTTP chunk size".to_string(),
        })?;
        if chunk_len == 0 {
            let _ = read_line_crlf(stream, leftover).await;
            return Ok(out);
        }
        // `chunk_len` is peer-controlled; compare against the remaining budget so the
        // arithmetic below cannot overflow.
        if chunk_len > max_bytes.saturating_sub(out.len()) {
            return Err(CoreError::InvalidConfiguration {
                reason: "Chunked JSON exceeds maximum limit".to_string(),
            });
        }
        let need_total = chunk_len + 2;
        let mut tmp = [0u8; 8192];
        while leftover.len() < need_total {
            let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp))
                .await
                .map_err(|_| CoreError::ConnectionTimedOut)?
                .map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
            if n == 0 {
                return Err(CoreError::IoError {
                    message: "Unexpected EOF in chunk payload".to_string(),
                });
            }
            leftover.extend_from_slice(&tmp[..n]);
        }
        out.extend_from_slice(&leftover[..chunk_len]);
        leftover.drain(..need_total);
    }
}

#[allow(clippy::too_many_arguments)]
async fn stream_localsend_upload_body(
    stream: &mut BoxedStream,
    req: &SimpleHttpHead,
    leftover: &mut Vec<u8>,
    expected_size: u64,
    part_path: &Path,
    limiter: &AsyncBandwidthLimiter,
    core: &NexSendCore,
    session_id: &str,
    file_id: &str,
    cancel_rx: &mut watch::Receiver<bool>,
) -> CoreResult<String> {
    let mut file = fs::File::create(part_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let mut sha = Sha256::new();
    let mut total_written = 0u64;
    let mut since_progress = 0u64;

    if req.is_chunked {
        loop {
            if *cancel_rx.borrow() || core.is_transfer_stopped(session_id) {
                return Err(CoreError::IoError {
                    message: "Transfer cancelled".to_string(),
                });
            }
            let sz_line = read_line_crlf(stream, leftover).await?;
            let hex_part = sz_line.split(';').next().unwrap_or("").trim();
            let mut rem_chunk = usize::from_str_radix(hex_part, 16).map_err(|_| CoreError::IoError {
                message: "Invalid HTTP chunk header".to_string(),
            })?;
            if rem_chunk == 0 {
                let _ = read_line_crlf(stream, leftover).await;
                break;
            }
            while rem_chunk > 0 {
                if !leftover.is_empty() {
                    let take = leftover.len().min(rem_chunk);
                    total_written += take as u64;
                    if total_written > expected_size {
                        return Err(CoreError::IoError {
                            message: "Uploaded size exceeded declared file size".to_string(),
                        });
                    }
                    limiter.consume(take as u64).await;
                    file.write_all(&leftover[..take]).await.map_err(|e| CoreError::IoError {
                        message: e.to_string(),
                    })?;
                    sha.update(&leftover[..take]);
                    leftover.drain(..take);
                    rem_chunk -= take;
                    since_progress += take as u64;
                    if since_progress >= PROGRESS_REPORT_STEP_BYTES {
                        since_progress = 0;
                        core.set_transfer_live_bytes(session_id, file_id, total_written, now_unix_ms());
                    }
                    continue;
                }
                let mut buf = vec![0u8; rem_chunk.min(STREAM_BUF_BYTES)];
                let n = tokio::select! {
                    r = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut buf)) => {
                        r.map_err(|_| CoreError::ConnectionTimedOut)?
                            .map_err(|e| CoreError::IoError { message: e.to_string() })?
                    }
                    _ = cancel_rx.changed() => {
                        return Err(CoreError::IoError { message: "Transfer cancelled".to_string() });
                    }
                };
                if n == 0 {
                    return Err(CoreError::IoError {
                        message: "Unexpected EOF in chunked LocalSend upload".to_string(),
                    });
                }
                total_written += n as u64;
                if total_written > expected_size {
                    return Err(CoreError::IoError {
                        message: "Uploaded size exceeded declared file size".to_string(),
                    });
                }
                limiter.consume(n as u64).await;
                file.write_all(&buf[..n]).await.map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
                sha.update(&buf[..n]);
                rem_chunk -= n;
                since_progress += n as u64;
                if since_progress >= PROGRESS_REPORT_STEP_BYTES {
                    since_progress = 0;
                    core.set_transfer_live_bytes(session_id, file_id, total_written, now_unix_ms());
                }
            }
            // Consume trailing CRLF after chunk
            let mut crlf = [0u8; 2];
            while leftover.len() < 2 {
                let n = stream.read(&mut crlf).await.map_err(|e| CoreError::IoError {
                    message: e.to_string(),
                })?;
                if n == 0 {
                    break;
                }
                leftover.extend_from_slice(&crlf[..n]);
            }
            if leftover.starts_with(b"\r\n") {
                leftover.drain(..2);
            }
        }
    } else {
        let mut rem = req.content_length;
        if !leftover.is_empty() && rem > 0 {
            let take = (leftover.len() as u64).min(rem) as usize;
            limiter.consume(take as u64).await;
            file.write_all(&leftover[..take]).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            sha.update(&leftover[..take]);
            leftover.drain(..take);
            rem -= take as u64;
            total_written += take as u64;
            since_progress += take as u64;
        }
        let mut buf = vec![0u8; STREAM_BUF_BYTES];
        while rem > 0 {
            if *cancel_rx.borrow() || core.is_transfer_stopped(session_id) {
                return Err(CoreError::IoError {
                    message: "Transfer cancelled".to_string(),
                });
            }
            if core
                .wait_while_paused_or_cancelled(session_id, file_id)
                .await
                .is_err()
            {
                return Err(CoreError::IoError {
                    message: "Transfer cancelled".to_string(),
                });
            }
            let want = (buf.len() as u64).min(rem) as usize;
            let n = tokio::select! {
                r = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut buf[..want])) => {
                    r.map_err(|_| CoreError::ConnectionTimedOut)?
                        .map_err(|e| CoreError::IoError { message: e.to_string() })?
                }
                _ = cancel_rx.changed() => {
                    return Err(CoreError::IoError { message: "Transfer cancelled".to_string() });
                }
            };
            if n == 0 {
                return Err(CoreError::IoError {
                    message: "Unexpected EOF streaming LocalSend file upload".to_string(),
                });
            }
            limiter.consume(n as u64).await;
            file.write_all(&buf[..n]).await.map_err(|e| CoreError::IoError {
                message: e.to_string(),
            })?;
            sha.update(&buf[..n]);
            rem -= n as u64;
            total_written += n as u64;
            since_progress += n as u64;
            if since_progress >= PROGRESS_REPORT_STEP_BYTES {
                since_progress = 0;
                core.set_transfer_live_bytes(session_id, file_id, total_written, now_unix_ms());
            }
        }
    }

    if total_written != expected_size {
        return Err(CoreError::IoError {
            message: format!("Uploaded size {total_written} != expected {expected_size}"),
        });
    }
    file.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    core.set_transfer_live_bytes(session_id, file_id, total_written, now_unix_ms());
    Ok(hex::encode(sha.finalize()))
}

async fn stream_file_download_response(
    stream: &mut BoxedStream,
    dto: &LocalSendFileDto,
    disk_path: &Path,
    close: bool,
) -> CoreResult<()> {
    let mut f = fs::File::open(disk_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let meta = f.metadata().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let disp = crate::net_web_share::build_content_disposition_attachment(&dto.file_name.replace('/', "-"));
    let conn_hdr = if close { "close" } else { "keep-alive" };
    let hdr = format!(
        "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Disposition: {disp}\r\nContent-Length: {}\r\nConnection: {conn_hdr}\r\n\r\n",
        meta.len()
    );
    stream.write_all(hdr.as_bytes()).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let mut buf = vec![0u8; STREAM_BUF_BYTES];
    loop {
        let n = f.read(&mut buf).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        stream.write_all(&buf[..n]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
    }
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

async fn write_simple_http(
    stream: &mut BoxedStream,
    code: u16,
    reason: &str,
    content_type: &str,
    body: &[u8],
    close: bool,
) -> CoreResult<()> {
    let conn = if close { "close" } else { "keep-alive" };
    let hdr = if code == 204 {
        format!("HTTP/1.1 204 No Content\r\nConnection: {conn}\r\n\r\n")
    } else {
        format!(
            "HTTP/1.1 {code} {reason}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: {conn}\r\n\r\n",
            body.len()
        )
    };
    tokio::time::timeout(HTTP_IO_TIMEOUT, async {
        stream.write_all(hdr.as_bytes()).await?;
        if code != 204 && !body.is_empty() {
            stream.write_all(body).await?;
        }
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::ConnectionTimedOut)?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })
}

pub(crate) async fn connect_localsend_client_stream(
    addr: SocketAddr,
    use_https: bool,
    expected_fp: Option<String>,
    timeout: Duration,
) -> CoreResult<(BoxedStream, Option<String>)> {
    let tcp = tokio::time::timeout(timeout, crate::local_routes::connect_tcp(addr))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: e.to_string(),
        })?;
    let _ = tcp.set_nodelay(true);
    if !use_https {
        return Ok((Box::new(tcp), None));
    }
    let tls_id = LocalSendTlsIdentity::global_async().await?;
    let connector = build_tls_connector(tls_id, expected_fp)?;
    let sni = ServerName::try_from("localsend.internal".to_string()).map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let tls = tokio::time::timeout(TLS_HANDSHAKE_TIMEOUT, connector.connect(sni, tcp))
        .await
        .map_err(|_| CoreError::ConnectionTimedOut)?
        .map_err(|e| CoreError::ConnectionFailed {
            detail: format!("LocalSend TLS handshake failed: {e}"),
        })?;
    let server_fp = tls
        .get_ref()
        .1
        .peer_certificates()
        .and_then(|c| c.first())
        .map(|d| fingerprint_from_cert_der(d.as_ref()));
    Ok((Box::new(tls), server_fp))
}

#[allow(clippy::too_many_arguments)]
pub(crate) async fn send_localsend_request_once(
    addr: SocketAddr,
    method: &str,
    path: &str,
    content_type: &str,
    body: &[u8],
    use_https: bool,
    expected_fp: Option<String>,
    timeout: Duration,
) -> CoreResult<(u16, Vec<u8>, Option<String>)> {
    let (mut stream, server_fp) =
        connect_localsend_client_stream(addr, use_https, expected_fp, timeout).await?;
    let hdr = if body.is_empty() && method == "GET" {
        format!("{method} {path} HTTP/1.1\r\nHost: {addr}\r\nConnection: close\r\n\r\n")
    } else {
        format!(
            "{method} {path} HTTP/1.1\r\nHost: {addr}\r\nContent-Type: {content_type}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            body.len()
        )
    };
    tokio::time::timeout(timeout, async {
        stream.write_all(hdr.as_bytes()).await?;
        if !body.is_empty() {
            stream.write_all(body).await?;
        }
        stream.flush().await
    })
    .await
    .map_err(|_| CoreError::ConnectionTimedOut)?
    .map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let (status, resp_body) = read_http_client_response(&mut stream, timeout).await?;
    Ok((status, resp_body, server_fp))
}

async fn send_localsend_post_bytes(
    addr: SocketAddr,
    path: &str,
    content_type: &str,
    body: &[u8],
    use_https: bool,
    expected_fp: Option<String>,
) -> CoreResult<(u16, Vec<u8>)> {
    let (status, resp_body, _) = send_localsend_request_once(
        addr,
        "POST",
        path,
        content_type,
        body,
        use_https,
        expected_fp,
        HTTP_IO_TIMEOUT,
    )
    .await?;
    Ok((status, resp_body))
}

#[allow(clippy::too_many_arguments)]
async fn stream_file_localsend_post(
    addr: SocketAddr,
    path_and_query: &str,
    file_path: &Path,
    limiter: &AsyncBandwidthLimiter,
    core: &NexSendCore,
    transfer_id: &str,
    file_id: &str,
    use_https: bool,
    expected_fp: Option<String>,
) -> CoreResult<u16> {
    let meta = fs::metadata(file_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    let total_len = meta.len();
    let mut file = fs::File::open(file_path).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let (mut stream, _) =
        connect_localsend_client_stream(addr, use_https, expected_fp, Duration::from_secs(10)).await?;
    let hdr = format!(
        "POST {path_and_query} HTTP/1.1\r\nHost: {addr}\r\nContent-Type: application/octet-stream\r\nContent-Length: {total_len}\r\nConnection: close\r\n\r\n"
    );
    stream.write_all(hdr.as_bytes()).await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;

    let mut buf = vec![0u8; STREAM_BUF_BYTES];
    let mut remaining = total_len;
    let mut sent = 0u64;
    let mut since_progress = 0u64;
    while remaining > 0 {
        if core.is_transfer_stopped(transfer_id) {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
        if core
            .wait_while_paused_or_cancelled(transfer_id, file_id)
            .await
            .is_err()
        {
            return Err(CoreError::IoError {
                message: "Cancelled by sender".to_string(),
            });
        }
        let want = (buf.len() as u64).min(remaining) as usize;
        let n = file.read(&mut buf[..want]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        if n == 0 {
            break;
        }
        limiter.consume(n as u64).await;
        stream.write_all(&buf[..n]).await.map_err(|e| CoreError::IoError {
            message: e.to_string(),
        })?;
        remaining -= n as u64;
        sent += n as u64;
        since_progress += n as u64;
        if since_progress >= PROGRESS_REPORT_STEP_BYTES {
            since_progress = 0;
            core.set_transfer_live_bytes(transfer_id, file_id, sent, now_unix_ms());
        }
    }
    stream.flush().await.map_err(|e| CoreError::IoError {
        message: e.to_string(),
    })?;
    core.set_transfer_live_bytes(transfer_id, file_id, total_len, now_unix_ms());

    let (status, _) = read_http_client_response(&mut stream, HTTP_IO_TIMEOUT).await?;
    Ok(status)
}

async fn read_http_client_response(
    stream: &mut BoxedStream,
    timeout: Duration,
) -> CoreResult<(u16, Vec<u8>)> {
    let mut raw = Vec::new();
    let mut buf = [0u8; 8192];
    let deadline = tokio::time::Instant::now() + timeout;
    let mut header_end: Option<usize> = None;
    let mut parsed_status: Option<u16> = None;
    let mut expected_len: Option<usize> = None;
    let mut is_chunked = false;

    loop {
        if let Some(split_pos) = header_end {
            let body_so_far = &raw[split_pos + 4..];
            if parsed_status == Some(204) {
                return Ok((204, Vec::new()));
            }
            if let Some(len) = expected_len {
                if body_so_far.len() >= len {
                    return Ok((parsed_status.unwrap_or(200), body_so_far[..len].to_vec()));
                }
            } else if is_chunked && body_so_far.windows(5).any(|w| w == b"0\r\n\r\n") {
                return Ok((parsed_status.unwrap_or(200), decode_http_chunked(body_so_far)));
            }
        }

        let rem = deadline.saturating_duration_since(tokio::time::Instant::now());
        if rem.is_zero() {
            return Err(CoreError::ConnectionTimedOut);
        }
        let n = match tokio::time::timeout(rem, stream.read(&mut buf)).await {
            Err(_) => return Err(CoreError::ConnectionTimedOut),
            Ok(Ok(0)) => break,
            Ok(Ok(n)) => n,
            Ok(Err(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                // Some TLS servers close TCP without TLS close_notify after full HTTP response.
                if header_end.is_some() {
                    break;
                }
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }
            Ok(Err(e)) => {
                return Err(CoreError::IoError {
                    message: e.to_string(),
                });
            }
        };
        raw.extend_from_slice(&buf[..n]);
        if raw.len() > 8 * 1024 * 1024 {
            return Err(CoreError::IoError {
                message: "LocalSend HTTP response exceeded 8 MiB".to_string(),
            });
        }
        if header_end.is_none() {
            if let Some(split_pos) = raw.windows(4).position(|w| w == b"\r\n\r\n") {
                header_end = Some(split_pos);
                let head_str = String::from_utf8_lossy(&raw[..split_pos]);
                let status = head_str
                    .lines()
                    .next()
                    .and_then(|l| l.split_whitespace().nth(1))
                    .and_then(|s| s.parse::<u16>().ok())
                    .ok_or_else(|| CoreError::IoError {
                        message: "Invalid HTTP status line from LocalSend peer".to_string(),
                    })?;
                parsed_status = Some(status);
                for line in head_str.lines().skip(1) {
                    if let Some((k, v)) = line.split_once(':') {
                        if k.trim().eq_ignore_ascii_case("content-length") {
                            expected_len = v.trim().parse::<usize>().ok();
                        } else if k.trim().eq_ignore_ascii_case("transfer-encoding")
                            && v.to_ascii_lowercase().contains("chunked")
                        {
                            is_chunked = true;
                        }
                    }
                }
            }
        }
    }

    let Some(split_pos) = header_end else {
        return Err(CoreError::IoError {
            message: "Malformed HTTP response from LocalSend peer".to_string(),
        });
    };
    let status = parsed_status.ok_or_else(|| CoreError::IoError {
        message: "Invalid HTTP status line from LocalSend peer".to_string(),
    })?;
    let raw_body = &raw[split_pos + 4..];
    let body = if is_chunked {
        decode_http_chunked(raw_body)
    } else {
        raw_body.to_vec()
    };
    Ok((status, body))
}

fn parse_rfc3339_utc_ms(raw: &str) -> Option<u64> {
    let trimmed = raw.trim();
    let (date_part, rest) = trimmed.split_once(['T', 't', ' '])?;
    let mut date_iter = date_part.split('-');
    let yr: i64 = date_iter.next()?.parse().ok()?;
    let mo: i64 = date_iter.next()?.parse().ok()?;
    let d: i64 = date_iter.next()?.parse().ok()?;
    if date_iter.next().is_some() || !(1..=12).contains(&mo) || !(1..=31).contains(&d) {
        return None;
    }

    let (time_and_frac, tz_offset_secs) = if let Some(stripped) = rest.strip_suffix(['Z', 'z']) {
        (stripped, 0i64)
    } else if let Some(idx) = rest.rfind(['+', '-']).filter(|&pos| pos >= 8) {
        let sign = if rest.as_bytes()[idx] == b'+' { 1i64 } else { -1i64 };
        let offset_str = &rest[idx + 1..];
        let (oh_str, om_str) = offset_str.split_once(':')?;
        let oh: i64 = oh_str.parse().ok()?;
        let om: i64 = om_str.parse().ok()?;
        if !(0..=23).contains(&oh) || !(0..=59).contains(&om) {
            return None;
        }
        (&rest[..idx], sign * (oh * 3600 + om * 60))
    } else {
        (rest, 0i64)
    };

    let (hms, frac_str) = match time_and_frac.split_once('.') {
        Some((t, f)) => (t, Some(f)),
        None => (time_and_frac, None),
    };
    let mut hms_iter = hms.split(':');
    let h: i64 = hms_iter.next()?.parse().ok()?;
    let m: i64 = hms_iter.next()?.parse().ok()?;
    let s: i64 = hms_iter.next()?.parse().ok()?;
    if hms_iter.next().is_some() || !(0..=23).contains(&h) || !(0..=59).contains(&m) || !(0..=60).contains(&s) {
        return None;
    }

    let frac_ms: u64 = match frac_str {
        Some(f) if !f.is_empty() && f.bytes().all(|b| b.is_ascii_digit()) => {
            let mut ms = 0u64;
            let bytes = f.as_bytes();
            for i in 0..3 {
                let digit = bytes.get(i).map(|b| (b - b'0') as u64).unwrap_or(0);
                ms = ms * 10 + digit;
            }
            ms
        }
        Some(_) => return None,
        None => 0,
    };

    // Inverse Howard Hinnant civil-from-days algorithm
    let y_adj = if mo <= 2 { yr - 1 } else { yr };
    let era = if y_adj >= 0 { y_adj } else { y_adj - 399 } / 400;
    let yoe = (y_adj - era * 400) as u64;
    let mp = if mo > 2 { mo - 3 } else { mo + 9 } as u64;
    let doy = (153 * mp + 2) / 5 + (d as u64) - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    let days = era * 146_097 + (doe as i64) - 719_468;

    let total_secs = days * 86_400 + h * 3600 + m * 60 + s.min(59) - tz_offset_secs;
    if total_secs < 0 {
        return None;
    }
    Some((total_secs as u64).saturating_mul(1000).saturating_add(frac_ms))
}

fn format_rfc3339_utc(t: SystemTime) -> String {
    let secs = t.duration_since(UNIX_EPOCH).unwrap_or_default().as_secs() as i64;
    // Civil date conversion from Unix days (Howard Hinnant's algorithm)
    let days = secs.div_euclid(86400);
    let rem = secs.rem_euclid(86400);
    let h = rem / 3600;
    let m = (rem % 3600) / 60;
    let s = rem % 60;
    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mo = if mp < 10 { mp + 3 } else { mp - 9 };
    let yr = if mo <= 2 { y + 1 } else { y };
    format!("{yr:04}-{mo:02}-{d:02}T{h:02}:{m:02}:{s:02}Z")
}

fn ct_eq_str(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    let max_len = ab.len().max(bb.len());
    let mut diff = (ab.len() ^ bb.len()) as u8;
    for i in 0..max_len {
        diff |= ab.get(i).copied().unwrap_or(0) ^ bb.get(i).copied().unwrap_or(0);
    }
    diff == 0
}

fn percent_encode_query(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for &b in raw.as_bytes() {
        if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{b:02X}"));
        }
    }
    out
}

fn percent_decode(raw: &str) -> String {
    let bytes = raw.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let Ok(val) = u8::from_str_radix(&String::from_utf8_lossy(&bytes[i + 1..i + 3]), 16)
            {
                out.push(val);
                i += 3;
                continue;
            }
        } else if bytes[i] == b'+' {
            out.push(b' ');
            i += 1;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).to_string()
}

fn now_unix_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rfc3339_roundtrip_and_offset_parsing_preserves_timestamps() {
        let sample_ms = 1_763_482_245_000u64; // 2025-11-18T16:10:45Z
        let t = UNIX_EPOCH + Duration::from_millis(sample_ms);
        let formatted = format_rfc3339_utc(t);
        assert_eq!(parse_rfc3339_utc_ms(&formatted), Some(sample_ms));

        assert_eq!(
            parse_rfc3339_utc_ms("2026-03-01T14:30:15.250Z"),
            parse_rfc3339_utc_ms("2026-03-01T20:30:15.25+06:00")
        );
        assert_eq!(parse_rfc3339_utc_ms("not-a-timestamp"), None);
    }
}
