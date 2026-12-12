//! Rust TLS/HTTP transport with RFC 9266 exporter access (ADR 0005, SRV-01).
//!
//! OkHttp owns the shipped client's TLS session, and JSSE exposes no
//! `exportKeyingMaterial`, so the auth transcript's `tls_exporter` field can
//! only carry a certificate fingerprint today. This module terminates TLS in
//! Rust with the relay's key-exchange order and a fingerprint-pinning
//! certificate verifier, then reads the per-connection exporter from the
//! finished handshake. A minimal HTTP/1.1 client keeps one TLS connection open
//! across `GET /v1/server` and `POST /v1/auth`, which is what makes the
//! exporter cover the same channel as the authenticated request.
//!
//! The client is compiled only with `--features rust-transport`; the wire
//! format is unchanged. The relay half is in place: its own `tokio-rustls`
//! listener recomputes the exporter from the accepted connection for every
//! authenticated request and advertises `tls-exporter` only then. Since ADR
//! 0005 stage 4, the shipped Android client selects this transport by default
//! whenever the relay advertises that capability; relays that do not keep the
//! OkHttp fingerprint fallback. See [`crate::transport_binding`] and
//! `docs/transport.md` §11.

/// Key-exchange offer order, most preferred first.
///
/// Kept outside the feature gate so the relay and the Rust client cannot drift:
/// `X25519MLKEM768` is preferred, then `X25519`, then `P-256`. The relay's
/// `tls::KX_GROUP_ORDER` re-exports this value.
pub const KX_GROUP_ORDER: [&str; 3] = ["x25519mlkem768", "x25519", "secp256r1"];

/// Exporter label for the auth channel binding.
///
/// The label is ASCII `syna-tls-exporter`. An earlier draft wrote the label
/// with a Cyrillic `а` (U+0430) homoglyph; this constant is the canonical bytes
/// and both sides must use it verbatim.
pub const EXPORTER_LABEL: &[u8] = b"syna-tls-exporter";

/// Length in bytes of the exporter value placed in the auth transcript.
pub const EXPORTER_LEN: usize = 32;

#[cfg(feature = "rust-transport")]
mod tls {
    use std::io;
    use std::sync::Arc;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::Duration;

    use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
    use rustls::crypto::{CryptoProvider, aws_lc_rs};
    use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
    use rustls::{DigitallySignedStruct, SignatureScheme};
    use thiserror::Error;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpStream;
    use tokio_rustls::TlsConnector;
    use tokio_rustls::client::TlsStream;

    use super::{EXPORTER_LABEL, EXPORTER_LEN};
    use crate::crypto::sha256;

    /// Largest response body the client will buffer.
    pub const MAX_RESPONSE_BODY: usize = 1024 * 1024;

    /// Largest response head (status line plus headers) the client will buffer.
    const MAX_RESPONSE_HEAD: usize = 64 * 1024;

    /// Largest chunk-size or trailer line accepted while decoding a chunked body.
    const MAX_CHUNK_LINE: usize = 1024;

    /// Default connect and handshake budget.
    const DEFAULT_TIMEOUT: Duration = Duration::from_secs(10);

    /// Failure to establish or use the Rust TLS transport.
    #[derive(Debug, Error)]
    pub enum TransportError {
        /// The served certificate's SHA-256 did not equal the pin.
        ///
        /// Returned before any HTTP bytes are written.
        #[error("server certificate does not match the pinned SHA-256 fingerprint")]
        PinMismatch,
        /// The TLS handshake failed for another reason.
        #[error("TLS handshake failed: {0}")]
        Tls(String),
        /// Socket I/O failed or timed out.
        #[error("transport I/O failed: {0}")]
        Io(#[from] io::Error),
        /// The peer did not speak parseable HTTP/1.1.
        #[error("HTTP protocol error: {0}")]
        Http(String),
        /// The peer's response exceeded [`MAX_RESPONSE_BODY`].
        #[error("response body exceeds the {MAX_RESPONSE_BODY}-byte limit")]
        ResponseTooLarge,
    }

    /// One buffered HTTP/1.1 response.
    #[derive(Clone, Debug, PartialEq, Eq)]
    pub struct HttpResponse {
        /// Status code from the response line.
        pub status: u16,
        /// Response body bytes (bounded by [`MAX_RESPONSE_BODY`]).
        pub body: Vec<u8>,
    }

    /// Builds the aws-lc-rs provider with [`super::KX_GROUP_ORDER`].
    #[must_use]
    pub fn crypto_provider() -> CryptoProvider {
        let mut provider = aws_lc_rs::default_provider();
        provider.kx_groups = vec![
            aws_lc_rs::kx_group::X25519MLKEM768,
            aws_lc_rs::kx_group::X25519,
            aws_lc_rs::kx_group::SECP256R1,
        ];
        provider
    }

    /// Verifies the leaf certificate by SHA-256 pin instead of a CA chain.
    ///
    /// Syna pins a self-signed certificate out of band, so hostname and chain
    /// validation are intentionally replaced. Handshake signatures are still
    /// verified with the provider's real algorithm table.
    #[derive(Debug)]
    struct PinnedServerCertVerifier {
        pin: [u8; 32],
        mismatch: Arc<AtomicBool>,
        provider: Arc<CryptoProvider>,
    }

    impl ServerCertVerifier for PinnedServerCertVerifier {
        fn verify_server_cert(
            &self,
            end_entity: &CertificateDer<'_>,
            _intermediates: &[CertificateDer<'_>],
            _server_name: &ServerName<'_>,
            _ocsp_response: &[u8],
            _now: UnixTime,
        ) -> Result<ServerCertVerified, rustls::Error> {
            if sha256(end_entity.as_ref()) != self.pin {
                // The flag lets `connect` report a stable `PinMismatch` instead
                // of parsing a rustls alert string.
                self.mismatch.store(true, Ordering::SeqCst);
                return Err(rustls::Error::General(
                    "server certificate does not match the pinned fingerprint".to_owned(),
                ));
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

    /// A TLS 1.3 connection pinned by certificate fingerprint.
    ///
    /// The connection keeps the exporter available and speaks just enough
    /// HTTP/1.1 for the auth flow. It is not a general-purpose HTTP client and
    /// deliberately does not follow redirects, use proxies, or negotiate
    /// HTTP/2.
    #[derive(Debug)]
    pub struct TlsTransport {
        host: String,
        stream: TlsStream<TcpStream>,
        pending: Vec<u8>,
    }

    impl TlsTransport {
        /// Connects to `host:port`, requiring `pin` and TLS 1.3.
        ///
        /// A certificate mismatch is reported as [`TransportError::PinMismatch`]
        /// before any HTTP request is sent.
        pub async fn connect(host: &str, port: u16, pin: [u8; 32]) -> Result<Self, TransportError> {
            Self::connect_with_timeout(host, port, pin, DEFAULT_TIMEOUT).await
        }

        /// [`connect`](Self::connect) with an explicit connect/handshake budget.
        pub async fn connect_with_timeout(
            host: &str,
            port: u16,
            pin: [u8; 32],
            timeout: Duration,
        ) -> Result<Self, TransportError> {
            let provider = Arc::new(crypto_provider());
            let mismatch = Arc::new(AtomicBool::new(false));
            let verifier = Arc::new(PinnedServerCertVerifier {
                pin,
                mismatch: Arc::clone(&mismatch),
                provider: Arc::clone(&provider),
            });
            let config = rustls::ClientConfig::builder_with_provider(provider)
                .with_protocol_versions(&[&rustls::version::TLS13])
                .map_err(|error| TransportError::Tls(error.to_string()))?
                .dangerous()
                .with_custom_certificate_verifier(verifier)
                .with_no_client_auth();
            let connector = TlsConnector::from(Arc::new(config));
            let server_name = ServerName::try_from(host.to_owned())
                .map_err(|error| TransportError::Tls(error.to_string()))?;

            let tcp = tokio::time::timeout(timeout, TcpStream::connect((host, port)))
                .await
                .map_err(|_| timeout_error("TCP connect"))??;
            let _ = tcp.set_nodelay(true);

            let stream =
                match tokio::time::timeout(timeout, connector.connect(server_name, tcp)).await {
                    Ok(Ok(stream)) => stream,
                    Ok(Err(error)) => {
                        if mismatch.load(Ordering::SeqCst) {
                            return Err(TransportError::PinMismatch);
                        }
                        return Err(TransportError::Tls(error.to_string()));
                    }
                    Err(_) => return Err(timeout_error("TLS handshake")),
                };

            Ok(Self {
                host: host.to_owned(),
                stream,
                pending: Vec::new(),
            })
        }

        /// Negotiated key-exchange group, for example `X25519MLKEM768`.
        #[must_use]
        pub fn negotiated_group(&self) -> Option<String> {
            self.stream
                .get_ref()
                .1
                .negotiated_key_exchange_group()
                .map(|group| format!("{:?}", group.name()))
        }

        /// Negotiated protocol version, for example `TLSv1_3`.
        #[must_use]
        pub fn protocol_version(&self) -> Option<String> {
            self.stream
                .get_ref()
                .1
                .protocol_version()
                .map(|version| format!("{version:?}"))
        }

        /// Derives the RFC 9266 exporter for `context` from the live channel.
        ///
        /// `context` is the server nonce from `GET /v1/server` in the auth flow.
        pub fn exporter(&self, context: &[u8]) -> Result<[u8; EXPORTER_LEN], TransportError> {
            self.stream
                .get_ref()
                .1
                .export_keying_material([0_u8; EXPORTER_LEN], EXPORTER_LABEL, Some(context))
                .map_err(|error| TransportError::Tls(error.to_string()))
        }

        /// Issues `GET path` and reads one bounded response.
        pub async fn get(&mut self, path: &str) -> Result<HttpResponse, TransportError> {
            self.request("GET", path, None).await
        }

        /// Issues `GET path` with extra request headers.
        ///
        /// Header names and values are validated so a caller cannot smuggle a
        /// second request or header through CR/LF injection. Used by the
        /// capability negotiation on `GET /v1/server` (PQ-04).
        pub async fn get_with_headers(
            &mut self,
            path: &str,
            headers: &[(&str, &str)],
        ) -> Result<HttpResponse, TransportError> {
            self.request_with_headers("GET", path, None, headers).await
        }

        /// Issues `POST path` with a JSON body and reads one bounded response.
        pub async fn post_json(
            &mut self,
            path: &str,
            body: &[u8],
        ) -> Result<HttpResponse, TransportError> {
            self.request("POST", path, Some(body)).await
        }

        async fn request(
            &mut self,
            method: &str,
            path: &str,
            body: Option<&[u8]>,
        ) -> Result<HttpResponse, TransportError> {
            self.request_with_headers(method, path, body, &[]).await
        }

        async fn request_with_headers(
            &mut self,
            method: &str,
            path: &str,
            body: Option<&[u8]>,
            headers: &[(&str, &str)],
        ) -> Result<HttpResponse, TransportError> {
            if !path.starts_with('/') {
                return Err(TransportError::Http(
                    "request path must start with '/'".to_owned(),
                ));
            }
            let mut head = format!(
                "{method} {path} HTTP/1.1\r\nHost: {}\r\nAccept: application/json\r\nConnection: keep-alive\r\n",
                self.host
            );
            for (name, value) in headers {
                if name.is_empty()
                    || value.contains(['\r', '\n'])
                    || name.contains(['\r', '\n', ':'])
                {
                    return Err(TransportError::Http("invalid request header".to_owned()));
                }
                head.push_str(&format!("{name}: {value}\r\n"));
            }
            if let Some(body) = body {
                head.push_str("Content-Type: application/json\r\n");
                head.push_str(&format!("Content-Length: {}\r\n", body.len()));
            }
            head.push_str("\r\n");

            self.stream.write_all(head.as_bytes()).await?;
            if let Some(body) = body {
                self.stream.write_all(body).await?;
            }
            self.stream.flush().await?;
            self.read_response().await
        }

        async fn read_response(&mut self) -> Result<HttpResponse, TransportError> {
            let head_end = self.read_until(b"\r\n\r\n", MAX_RESPONSE_HEAD).await?;
            let head: Vec<u8> = self.pending.drain(..head_end + 4).collect();
            let head = std::str::from_utf8(&head[..head_end])
                .map_err(|_| TransportError::Http("response head is not UTF-8".to_owned()))?;

            let mut lines = head.split("\r\n");
            let status_line = lines
                .next()
                .ok_or_else(|| TransportError::Http("empty response".to_owned()))?;
            let status = parse_status(status_line)?;

            let mut content_length = None;
            let mut chunked = false;
            for line in lines {
                let (name, value) = line.split_once(':').ok_or_else(|| {
                    TransportError::Http(format!("malformed header line {line:?}"))
                })?;
                let name = name.trim().to_ascii_lowercase();
                let value = value.trim();
                match name.as_str() {
                    "content-length" => {
                        content_length = Some(value.parse::<usize>().map_err(|_| {
                            TransportError::Http(format!("invalid Content-Length {value:?}"))
                        })?);
                    }
                    "transfer-encoding" if value.eq_ignore_ascii_case("chunked") => chunked = true,
                    _ => {}
                }
            }

            let body = if chunked {
                self.read_chunked().await?
            } else if let Some(length) = content_length {
                if length > MAX_RESPONSE_BODY {
                    return Err(TransportError::ResponseTooLarge);
                }
                self.read_exact_bytes(length).await?
            } else {
                self.read_to_end_bounded().await?
            };

            Ok(HttpResponse { status, body })
        }

        async fn fill(&mut self) -> Result<usize, TransportError> {
            let mut chunk = [0_u8; 8192];
            let read = self.stream.read(&mut chunk).await?;
            self.pending.extend_from_slice(&chunk[..read]);
            Ok(read)
        }

        async fn read_until(
            &mut self,
            needle: &[u8],
            limit: usize,
        ) -> Result<usize, TransportError> {
            loop {
                if let Some(position) = find(&self.pending, needle) {
                    return Ok(position);
                }
                if self.pending.len() >= limit {
                    return Err(TransportError::Http(format!(
                        "response line or head exceeds {limit} bytes"
                    )));
                }
                if self.fill().await? == 0 {
                    return Err(TransportError::Http(
                        "connection closed before the response line completed".to_owned(),
                    ));
                }
            }
        }

        async fn read_line(&mut self, limit: usize) -> Result<String, TransportError> {
            let end = self.read_until(b"\r\n", limit).await?;
            let line: Vec<u8> = self.pending.drain(..end + 2).collect();
            String::from_utf8(line[..end].to_vec())
                .map_err(|_| TransportError::Http("chunk line is not UTF-8".to_owned()))
        }

        async fn read_exact_bytes(&mut self, length: usize) -> Result<Vec<u8>, TransportError> {
            let mut output = Vec::with_capacity(length.min(8192));
            let buffered = length.min(self.pending.len());
            output.extend(self.pending.drain(..buffered));
            while output.len() < length {
                let mut chunk = vec![0_u8; (length - output.len()).min(8192)];
                let read = self.stream.read(&mut chunk).await?;
                if read == 0 {
                    return Err(TransportError::Http(
                        "connection closed in the middle of a response body".to_owned(),
                    ));
                }
                output.extend_from_slice(&chunk[..read]);
            }
            Ok(output)
        }

        async fn read_to_end_bounded(&mut self) -> Result<Vec<u8>, TransportError> {
            let mut output = std::mem::take(&mut self.pending);
            if output.len() > MAX_RESPONSE_BODY {
                return Err(TransportError::ResponseTooLarge);
            }
            loop {
                let mut chunk = [0_u8; 8192];
                let read = self.stream.read(&mut chunk).await?;
                if read == 0 {
                    return Ok(output);
                }
                if output.len() + read > MAX_RESPONSE_BODY {
                    return Err(TransportError::ResponseTooLarge);
                }
                output.extend_from_slice(&chunk[..read]);
            }
        }

        async fn read_chunked(&mut self) -> Result<Vec<u8>, TransportError> {
            let mut output = Vec::new();
            loop {
                let line = self.read_line(MAX_CHUNK_LINE).await?;
                let size_text = line.split(';').next().unwrap_or("").trim();
                let size = usize::from_str_radix(size_text, 16).map_err(|_| {
                    TransportError::Http(format!("invalid chunk size {size_text:?}"))
                })?;
                if size == 0 {
                    // Discard trailers up to the terminating blank line.
                    loop {
                        if self.read_line(MAX_CHUNK_LINE).await?.is_empty() {
                            return Ok(output);
                        }
                    }
                }
                if output.len() + size > MAX_RESPONSE_BODY {
                    return Err(TransportError::ResponseTooLarge);
                }
                let mut data = self.read_exact_bytes(size + 2).await?;
                if data[size..] != *b"\r\n" {
                    return Err(TransportError::Http(
                        "malformed chunk terminator".to_owned(),
                    ));
                }
                data.truncate(size);
                output.extend_from_slice(&data);
            }
        }
    }

    fn parse_status(line: &str) -> Result<u16, TransportError> {
        let mut parts = line.split(' ');
        let version = parts
            .next()
            .ok_or_else(|| TransportError::Http("missing HTTP version".to_owned()))?;
        if !version.starts_with("HTTP/1.") {
            return Err(TransportError::Http(format!(
                "unsupported protocol {version:?}"
            )));
        }
        parts
            .next()
            .ok_or_else(|| TransportError::Http("missing status code".to_owned()))?
            .parse::<u16>()
            .map_err(|_| TransportError::Http(format!("invalid status line {line:?}")))
    }

    fn find(haystack: &[u8], needle: &[u8]) -> Option<usize> {
        haystack
            .windows(needle.len())
            .position(|window| window == needle)
    }

    fn timeout_error(operation: &str) -> TransportError {
        TransportError::Io(io::Error::new(
            io::ErrorKind::TimedOut,
            format!("{operation} timed out"),
        ))
    }
}

#[cfg(feature = "rust-transport")]
pub use tls::{HttpResponse, MAX_RESPONSE_BODY, TlsTransport, TransportError, crypto_provider};

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_canonical_label_is_pure_ascii() {
        assert_eq!(EXPORTER_LABEL, b"syna-tls-exporter");
        assert!(EXPORTER_LABEL.is_ascii());
        assert_eq!(EXPORTER_LEN, 32);
    }

    #[test]
    fn the_key_exchange_order_matches_the_relay() {
        assert_eq!(KX_GROUP_ORDER, ["x25519mlkem768", "x25519", "secp256r1"]);
    }
}
