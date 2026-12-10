//! Egress DNS resolver for UnifiedPush wake delivery.
//!
//! `validate_push_endpoint_value` can only inspect the literal host in a push
//! endpoint. A stored hostname such as `push.example.com` is re-resolved by
//! reqwest at *send* time, so a hostile DNS server (or a rebinding domain the
//! operator was tricked into registering) could point the relay at `127.0.0.1`,
//! an RFC1918 address, a link-local address, or a cloud metadata endpoint.
//!
//! [`PublicOnlyResolver`] plugs into `reqwest::ClientBuilder::dns_resolver` and
//! filters every resolved address at connect time through the same public-IP
//! predicate the registration endpoint uses. If *no* resolved address is
//! globally routable the lookup fails, so a rebinding host cannot reach an
//! internal target even when its name passed the literal-host check.

use std::fmt;
use std::net::{IpAddr, SocketAddr};
use std::sync::Arc;

use reqwest::dns::{Addrs, Name, Resolve, Resolving};

/// Returns whether `ip` is a globally routable unicast address that is safe as a
/// push egress target. Mirrors the registration-time checks in `api.rs` and is
/// the single source of truth for both.
pub(super) fn is_public_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => is_public_ipv4(v4),
        IpAddr::V6(v6) => is_public_ipv6(v6),
    }
}

/// Drops every non-public address from `addrs`, returning the survivors in the
/// original order. Testable in isolation from the network.
pub(super) fn filter_public_addrs(addrs: impl IntoIterator<Item = SocketAddr>) -> Vec<SocketAddr> {
    addrs
        .into_iter()
        .filter(|addr| is_public_ip(addr.ip()))
        .collect()
}

/// A `Resolve` that drops private/loopback/link-local/metadata addresses.
#[derive(Clone, Copy, Debug, Default)]
pub(super) struct PublicOnlyResolver;

impl Resolve for PublicOnlyResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_owned();
        Box::pin(async move {
            let resolved = resolve_host(&host).await?;
            let public: Vec<SocketAddr> = filter_public_addrs(resolved);
            if public.is_empty() {
                return Err("push host has no globally routable address".into());
            }
            Ok(Box::new(public.into_iter()) as Addrs)
        })
    }
}

/// Resolves `host` to socket addresses using the platform resolver on a blocking
/// thread. Port is `0`; reqwest supplies the scheme's conventional port.
async fn resolve_host(
    host: &str,
) -> Result<Vec<SocketAddr>, Box<dyn std::error::Error + Send + Sync>> {
    let host = host.to_owned();
    tokio::task::spawn_blocking(move || {
        use std::net::ToSocketAddrs;
        let addrs: Vec<SocketAddr> = (host.as_str(), 0_u16).to_socket_addrs()?.collect();
        Ok::<_, std::io::Error>(addrs)
    })
    .await
    .map_err(|error| -> Box<dyn std::error::Error + Send + Sync> { Box::new(error) })?
    .map_err(|error| -> Box<dyn std::error::Error + Send + Sync> { Box::new(error) })
}

/// Convenience so tests can build the client resolver as the trait object
/// reqwest expects.
pub(super) fn resolver() -> Arc<PublicOnlyResolver> {
    Arc::new(PublicOnlyResolver)
}

impl fmt::Display for PublicOnlyResolver {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str("public-only push resolver")
    }
}

// The public-IP predicates are defined in `api.rs` and reused here so the two
// enforcement points (registration and connect) can never drift.
use super::{is_public_ipv4, is_public_ipv6};

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::Ipv4Addr;

    fn sock(v4: [u8; 4], port: u16) -> SocketAddr {
        SocketAddr::new(IpAddr::V4(Ipv4Addr::from(v4)), port)
    }

    #[test]
    fn public_addresses_survive_the_filter() {
        let addrs = vec![
            sock([8, 8, 8, 8], 443),
            sock([1, 1, 1, 1], 443),
            sock([9, 9, 9, 9], 443),
        ];
        let filtered = filter_public_addrs(addrs.clone());
        assert_eq!(filtered, addrs);
    }

    #[test]
    fn rebinding_to_private_or_metadata_is_dropped_at_connect_time() {
        // A host that "rebinds" to any of these must never be contacted.
        let hostile = [
            "127.0.0.1",
            "10.1.2.3",
            "172.16.9.9",
            "192.168.0.1",
            "169.254.169.254", // cloud metadata / link-local
            "100.64.0.1",      // CGNAT
            "0.0.0.0",
        ]
        .into_iter()
        .map(|ip| SocketAddr::new(ip.parse::<IpAddr>().unwrap(), 443));
        assert_eq!(
            filter_public_addrs(hostile).len(),
            0,
            "every private/metadata target must be filtered out"
        );
    }

    #[test]
    fn ipv6_private_and_loopback_are_dropped() {
        let hostile = [
            "::1",
            "fe80::1",
            "fc00::1",
            "fd00::1",
            "::ffff:127.0.0.1",
            "::ffff:10.0.0.1",
        ]
        .into_iter()
        .map(|ip| SocketAddr::new(ip.parse::<IpAddr>().unwrap(), 443));
        assert_eq!(filter_public_addrs(hostile).len(), 0);
        let public: SocketAddr = "[2001:4860:4860::8888]:443".parse().unwrap();
        assert_eq!(filter_public_addrs(vec![public]), vec![public]);
    }

    #[test]
    fn mixed_answer_keeps_only_the_public_slice() {
        // A rebinding answer that includes one public address and one private
        // address keeps only the public one, so the connection cannot fall back
        // to the internal address.
        let addrs = vec![
            sock([127, 0, 0, 1], 443),
            sock([93, 184, 216, 34], 443),
            sock([10, 0, 0, 5], 443),
        ];
        let filtered = filter_public_addrs(addrs);
        assert_eq!(filtered, vec![sock([93, 184, 216, 34], 443)]);
    }

    #[test]
    fn empty_and_fully_blocked_results_are_empty() {
        assert!(filter_public_addrs(Vec::new()).is_empty());
        assert!(!is_public_ip("127.0.0.1".parse().unwrap()));
        assert!(is_public_ip("8.8.8.8".parse().unwrap()));
    }

    #[test]
    fn resolver_is_cheaply_cloneable_and_named() {
        let r = resolver();
        assert_eq!(r.to_string(), "public-only push resolver");
    }
}
