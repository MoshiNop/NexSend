# Protocol adapters

NexSend can exchange files with apps that speak other protocols. Each one is an **adapter**: an isolated module behind a common interface. NexSend's own identity and its encrypted protocol are always used between NexSend devices; an adapter never replaces them and is never an "operating mode".

**Contents**

- [What users see](#what-users-see)
- [The adapters](#the-adapters)
- [Capability matrix](#capability-matrix)
- [How it fits together](#how-it-fits-together)
- [Adding a protocol adapter](#adding-a-protocol-adapter)

---

## What users see

Devices found through any enabled protocol appear in the same nearby list. Sending is the same three steps whatever the device runs: find it, pick it, send. The engine looks at the device's protocol and routes the transfer to the matching adapter.

## The adapters

| | **LocalSend** | **PairDrop** | **Quick Share** |
| :-- | :-- | :-- | :-- |
| Default | **On** | **Off** | **On** |
| Setting | `enable_localsend_compat` | `enable_pairdrop_compat` | `enable_quickshare_compat` |
| Version | Advertises protocol `2.2`; accepts v1 and v2 routes | PairDrop 1.11.2 and later | Written from public descriptions of the protocol; Google does not publish a specification |
| Network | Local network only. Port `53317`, UDP multicast `224.0.0.167` and TCP | Signalling server on the internet (`https://pairdrop.net` by default, `pairdrop_server_url`) | Local network only. mDNS on UDP `5353` and TCP `53321`, or a free port if that one is taken |
| Transport | HTTPS with a self-signed certificate; plain HTTP is also accepted on the same port | WebRTC data channel; WebSocket fallback through the server when the peer lacks WebRTC | TCP, encrypted with keys from a UKEY2 handshake |
| Sender identity | The client certificate's SHA-256 fingerprint. A plain-HTTP sender is unverified and treated as Unknown | The signalling session | None. The sender is always unverified and treated as Unknown |
| PIN | Optional PIN for incoming transfers (`localsend_pin`); three wrong tries from an address are refused | Six-digit pairing key, saved room secrets and 5-character public rooms | None. Both devices show the same four-digit code to compare |
| Folders | Kept | Files only | Folder names are sent along; the other device may put all files in one place |
| Resume | No | No | No |

> [!IMPORTANT]
> Turning PairDrop on makes NexSend keep a connection to the signalling server and send STUN requests to the servers it lists. With the WebSocket fallback, file data passes through that server. Leave PairDrop off unless you need it, or point it at a server you run.

### How PairDrop finds devices

- The server puts devices in one room when they connect from the same public address. A network can give IPv4 and IPv6 connections different public addresses, and mobile data often does. NexSend therefore joins the room of each address family. If both turn out to be the same room, it leaves the second one.
- Devices behind different public addresses need a pairing key or a public room.
- A PairDrop page forgets a device when the connection breaks, and takes a new call only after the server has announced the device again. NexSend joins the room again for that, but never during a transfer, because the other devices in the room are cut off for a moment.

### Limits of Quick Share

- NexSend announces itself, and accepts connections, only while its visibility is *Everyone*.
- An Android phone shows itself only while its Quick Share is open for receiving. NexSend cannot wake it over Bluetooth, as another phone would. The QR code (**Quick Share code**) does the same job: the phone scans it, opens Quick Share and appears in the list. A code is valid for 10 minutes and is replaced each time it is shown.
- Files travel over the network both devices are on. NexSend does not switch to Wi-Fi Direct for Quick Share.
- A Wi-Fi password shared through Quick Share is refused.
- A device that also runs NexSend is listed once, as a NexSend device.
- Files queued for an offline device are never sent through Quick Share, because its device names are not proof of anything.

All adapters apply NexSend's rules to what they receive: path checks, the executable-file warning, the free-space check, the receiver's consent, and the rule for existing files.

## Capability matrix

| Capability | NexSend | LocalSend | PairDrop | Quick Share |
| :-- | :-- | :-- | :-- | :-- |
| Discovery | Signed UDP beacons, mDNS | UDP multicast on `53317`, HTTP register, subnet probe | The server's IP room, paired rooms, public rooms | mDNS, QR code |
| Security | X25519, Ed25519, ChaCha20-Poly1305, verification code | TLS with certificate fingerprint; optional PIN | TLS to the server; DTLS on the data channel | P-256 key agreement, AES-256, HMAC-SHA256, four-digit code |
| Files | Yes | Yes | Yes | Yes |
| Folder structure | Yes | Yes | No | Depends on the receiver |
| Text and links | Yes | Yes | Yes | Yes |
| Resume | Yes | No | No | No |
| End-to-end between the two devices | Always | When both sides use HTTPS | On the WebRTC path; not on the WebSocket fallback | Always |

## How it fits together

| Piece | Where | Role |
| :-- | :-- | :-- |
| `ProtocolAdapter` | `protocol_adapter.rs` | The interface: `protocol_kind`, `name`, `capabilities`, `is_enabled`, `matches_endpoint`, `spawn_service`, `send_files`, `send_text` |
| `ProtocolCapabilities` | `protocol_adapter.rs` | What a protocol can do: files, folders, text, encryption, PIN, pairing, public rooms, resume |
| `PeerTransferTarget` | `protocol_adapter.rs` | A resolved recipient: protocol, device ID, name, endpoint, capabilities |
| `ProtocolRegistry` | `protocol_adapter.rs` | Holds the adapters, starts their background services, resolves a target and dispatches a send |
| `compat_io` | `compat_io.rs` | Safe staging of incoming files for adapters: path and symlink checks, Unicode normalisation, partial files, hashing, the existing-file rule |
| `NativeNexSendAdapter` | `protocol_adapter.rs` | NexSend's own protocol behind the same interface |
| `LocalSendAdapter` | `protocol_adapter.rs` | LocalSend; the protocol code it calls is in `localsend_compat.rs` |
| `PairDropAdapter` | `protocol_adapter.rs` | PairDrop; the protocol code it calls is in `pairdrop_compat.rs`, with WebRTC provided by `str0m` |
| `QuickShareAdapter` | `protocol_adapter.rs` | Quick Share; the protocol code it calls is in `quickshare_compat.rs` |

All paths are under `crates/nexsend-core/src/`.

---

## Adding a protocol adapter

You do **not** need to modify `net_transport.rs` native transfer code, Desktop Tauri send commands (`apps/desktop/src-tauri/src/lib.rs`), or Android FFI send commands (`crates/nexsend-ffi/src/lib.rs`) to add a new protocol.

### 1. Add the protocol variant
Add a new variant to `PeerProtocolKind` in `crates/nexsend-core/src/discovery.rs` and its default capabilities in `ProtocolCapabilities::for_protocol(...)` in `crates/nexsend-core/src/protocol_adapter.rs`:

The compiler then points at the `match` expressions on `PeerProtocolKind` in `discovery.rs` that need a new arm, such as the one in `prune_stale_peers` that decides when a silent peer is dropped.

```rust
// crates/nexsend-core/src/discovery.rs
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize, Default)]
pub enum PeerProtocolKind {
    #[default]
    NexSend,
    LocalSend,
    PairDrop,
    QuickShare,
    MyNewProto,
}
```

### 2. Write the protocol module on top of `compat_io`
Create an isolated module (e.g., `crates/nexsend-core/src/my_new_proto.rs`):
- Reuse `compat_io::{prepare_incoming_part_file, finalize_incoming_part_file, compute_file_sha256_and_blake3}` so incoming files automatically respect NexSend's path-traversal guards, Unicode NFC normalization, and conflict resolution policies (`Rename`, `Overwrite`, `SkipIdentical`).
- Check free space yourself with `core.verify_sufficient_storage(...)` before accepting an offer, as the LocalSend and PairDrop modules do. `compat_io` does not do it.
- Register discovered peers through `core.notify_compat_peer_discovered(...)` so they appear automatically in `CoreStateSnapshot.nearby_devices` on Desktop and Android.
- Expose any protocol-specific settings on `AppSettings` (with `#[serde(default)]`) and commands on `CoreCommand` (`boundary.rs`).

### 3. Implement `ProtocolAdapter`
Implement the trait in `crates/nexsend-core/src/protocol_adapter.rs`:

```rust
#[derive(Debug, Default)]
pub struct MyNewProtoAdapter;

impl ProtocolAdapter for MyNewProtoAdapter {
    fn protocol_kind(&self) -> PeerProtocolKind {
        PeerProtocolKind::MyNewProto
    }

    fn name(&self) -> &'static str {
        "MyNewProto v1"
    }

    fn capabilities(&self) -> ProtocolCapabilities {
        ProtocolCapabilities::for_protocol(PeerProtocolKind::MyNewProto)
    }

    fn is_enabled(&self, settings: &AppSettings) -> bool {
        settings.enable_my_new_proto
    }

    fn matches_endpoint(&self, endpoint: &str) -> bool {
        endpoint.starts_with("mynewproto://")
    }

    fn spawn_service(&self, ctx: ProtocolAdapterContext) -> Option<JoinHandle<()>> {
        Some(crate::my_new_proto::spawn_loop(ctx))
    }

    fn send_files<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        files: &'a [OutgoingFileSpec],
        _chunk_size_bytes: u32,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            crate::my_new_proto::send_files(core, target, transfer_id, files).await
        })
    }

    fn send_text<'a>(
        &'a self,
        core: &'a NexSendCore,
        target: &'a PeerTransferTarget,
        transfer_id: &'a str,
        text_content: &'a str,
    ) -> AdapterFuture<'a, CoreResult<CompletedLanTransfer>> {
        Box::pin(async move {
            crate::my_new_proto::send_text(core, target, transfer_id, text_content).await
        })
    }
}
```

### 4. Register it
Add one line in `crates/nexsend-core/src/protocol_adapter.rs`:

```rust
pub fn with_default_adapters() -> Self {
    let mut reg = Self::new();
    reg.register(Arc::new(NativeNexSendAdapter));
    reg.register(Arc::new(LocalSendAdapter));
    reg.register(Arc::new(PairDropAdapter));
    reg.register(Arc::new(QuickShareAdapter));
    reg.register(Arc::new(MyNewProtoAdapter));
    reg
}
```

`NexSendRuntime::start`, Desktop `cmd_send_files` / `cmd_send_text` and Android FFI `start_send_files_async` / `start_send_text_async` discover, spawn, resolve and route transfers to `MyNewProtoAdapter` through the registry.

### 5. Add a switch and tests
- Add a toggle (and optional protocol config) in `apps/desktop/src/components/Screens.tsx` and `apps/android/.../ui/screens/NetworkScreen.kt` — **never** as an application mode selector.
- Add wire-level roundtrip tests in `crates/nexsend-core/src/compat_tests.rs` verifying send, receive, progress, decline, cancel, settings persistence, and non-regression of `NexSend <-> NexSend`.
