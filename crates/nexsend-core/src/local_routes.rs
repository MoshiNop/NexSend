//! Sending to nearby devices over the network they are on.
//!
//! Android sends everything an app does over its default network. When the Wi-Fi has no internet,
//! such as another phone's hotspot, that default is mobile data, and a device on the Wi-Fi cannot be
//! reached. The Android app reports its Wi-Fi and Ethernet networks here, and sockets that talk to
//! an address on one of them are tied to it. Other systems route local addresses correctly, so the
//! list stays empty there.

use serde::Deserialize;
use std::io;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::RwLock;
use tokio::net::{TcpSocket, TcpStream};

/// Lets the operating system choose the network.
pub(crate) const SYSTEM_CHOICE: u64 = 0;

/// One address of this device on a Wi-Fi or Ethernet network.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct LocalRoute {
    pub ip_address: Ipv4Addr,
    pub prefix_len: u8,
    /// `Network.getNetworkHandle()`, a signed number in Java.
    pub network_handle: i64,
}

impl LocalRoute {
    fn mask(&self) -> u32 {
        let shift = 32 - u32::from(self.prefix_len.min(32));
        u32::MAX.checked_shl(shift).unwrap_or(0)
    }

    fn contains(&self, ip: Ipv4Addr) -> bool {
        let mask = self.mask();
        // A prefix of 0 would claim every address, the internet included.
        mask != 0 && u32::from(self.ip_address) & mask == u32::from(ip) & mask
    }
}

static ROUTES: RwLock<Vec<LocalRoute>> = RwLock::new(Vec::new());
/// Counts how often the networks changed.
static CHANGES: AtomicU64 = AtomicU64::new(0);

/// Replaces the known local networks.
pub fn set_local_routes(routes: Vec<LocalRoute>) {
    let mut known = ROUTES.write().unwrap_or_else(|e| e.into_inner());
    if *known != routes {
        *known = routes;
        CHANGES.fetch_add(1, Ordering::Relaxed);
    }
}

/// A number that changes with the networks, also when the address stays the same.
pub(crate) fn changes() -> u64 {
    CHANGES.load(Ordering::Relaxed)
}

/// The mask of the network this device has the address `ip` on, if the app reported it.
pub(crate) fn mask_of(ip: Ipv4Addr) -> Option<Ipv4Addr> {
    let routes = ROUTES.read().unwrap_or_else(|e| e.into_inner());
    let route = routes.iter().find(|route| route.ip_address == ip)?;
    Some(Ipv4Addr::from(route.mask()))
}

/// The network `ip` is on, or [`SYSTEM_CHOICE`].
pub(crate) fn network_for(ip: IpAddr) -> u64 {
    network_among(&ROUTES.read().unwrap_or_else(|e| e.into_inner()), ip)
}

pub(crate) fn network_among(routes: &[LocalRoute], ip: IpAddr) -> u64 {
    let IpAddr::V4(ip) = ip else {
        return SYSTEM_CHOICE;
    };
    routes
        .iter()
        .filter(|route| route.contains(ip))
        .max_by_key(|route| route.prefix_len)
        .map_or(SYSTEM_CHOICE, |route| route.network_handle as u64)
}

/// Ties `socket` to `network`. Android refuses it for a network that is gone, or while a VPN that
/// allows no exceptions is on.
#[cfg(target_os = "android")]
pub(crate) fn tie_to_network(socket: &impl std::os::fd::AsRawFd, network: u64) -> io::Result<()> {
    #[link(name = "android")]
    extern "C" {
        fn android_setsocknetwork(network: u64, fd: std::os::raw::c_int) -> std::os::raw::c_int;
    }
    // SAFETY: the descriptor stays open for the call, because the socket is borrowed.
    match unsafe { android_setsocknetwork(network, socket.as_raw_fd()) } {
        0 => Ok(()),
        _ => Err(io::Error::last_os_error()),
    }
}

#[cfg(not(target_os = "android"))]
pub(crate) fn tie_to_network<S>(_socket: &S, _network: u64) -> io::Result<()> {
    Ok(())
}

/// Opens a TCP connection to `addr`, over the local network it is on if that is known.
pub(crate) async fn connect_tcp(addr: SocketAddr) -> io::Result<TcpStream> {
    let network = network_for(addr.ip());
    if network == SYSTEM_CHOICE {
        return TcpStream::connect(addr).await;
    }
    let socket = TcpSocket::new_v4()?;
    if let Err(e) = tie_to_network(&socket, network) {
        tracing::debug!("Local network not usable for {addr}: {e}");
    }
    socket.connect(addr).await
}
