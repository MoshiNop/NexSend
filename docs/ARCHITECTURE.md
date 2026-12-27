# Architecture

How NexSend is put together: the engine, the apps around it, how devices find each other, and what travels on the wire.

**Contents**

- [The shape of the system](#the-shape-of-the-system)
- [The engine boundary](#the-engine-boundary)
- [Modules](#modules)
- [Discovery](#discovery)
- [Connecting and verifying](#connecting-and-verifying)
- [Transferring](#transferring)
- [Web Share](#web-share)
- [Relay](#relay)
- [Protocol adapters](#protocol-adapters)
- [Storage](#storage)
- [Platform shells](#platform-shells)
- [Not implemented](#not-implemented)

---

## The shape of the system

One Rust crate, `nexsend-core`, owns all state, networking and cryptography. The apps are shells: they send it commands, draw what it reports, and supply the few things only an operating system can do.

```mermaid
flowchart TB
    subgraph Shells["Shells"]
        Android["Android app<br/>Kotlin, Jetpack Compose"]
        Desktop["Desktop app<br/>Tauri v2, React, TypeScript"]
        CLI["nexsend-cli"]
        Browser["A visitor's browser"]
    end

    subgraph Bridge["Bridges"]
        FFI["nexsend-ffi<br/>JNI and C ABI, JSON in and out"]
        IPC["Tauri commands<br/>direct Rust calls"]
        HTTP["HTTP and server-sent events<br/>port 53320"]
    end

    subgraph Core["nexsend-core"]
        Engine["NexSendCore<br/>commands, events, state snapshot"]
        Runtime["NexSendRuntime<br/>sockets and background tasks"]
        Disc["Discovery"]
        Xfer["Encrypted transport and transfer"]
        Web["Web Share server"]
        Adapt["Protocol adapters<br/>LocalSend, PairDrop, Quick Share"]
        Store["Persistence, trust store, history"]
    end

    Android <--> FFI <--> Engine
    Desktop <--> IPC <--> Engine
    CLI <--> Engine
    Browser <--> HTTP <--> Web
    Engine <--> Runtime
    Runtime --> Disc & Xfer & Web & Adapt
    Engine --> Store
```

Three rules follow from this:

1. **Behaviour lives in the core.** If two apps would need the same logic, it is in `nexsend-core` and tested there.
2. **Shells are replaceable.** A shell needs only a way to send a command and receive events. The CLI is the smallest example.
3. **The operating system is reached through an adapter.** Hotspots, multicast locks, Bluetooth advertising and free-space queries are behind `PlatformHardwareAdapter`, which each shell implements as far as its platform allows.

## The engine boundary

Everything a shell does crosses three types, all in [`boundary.rs`](../crates/nexsend-core/src/boundary.rs).

| Type | Direction | What it is |
| :-- | :-- | :-- |
| `CoreCommand` | shell → core | A request: stage files, accept a transfer, change a setting, pair with a code. Serialised as JSON with a `command` field, for example `{"command":"set_appearance","skin":"mist"}` |
| `CoreEvent` | core → shell | Something happened: a device appeared, a transfer request arrived, progress changed, a setting was updated |
| `CoreStateSnapshot` | core → shell | The whole visible state at one moment, with a `revision` number that increases each time a snapshot is taken |

A shell can be written two ways: react to events, or re-read the snapshot. The apps do both; events for prompts and notifications, the snapshot for drawing. The revision orders snapshots, so a shell can discard one that arrives late.

The snapshot holds the local profile, effective visibility, nearby devices, active transfers, the Web Share state, trusted devices, history, settings, staged items, the active hotspot and room, and the pairing link.

`PlatformHardwareAdapter` is the reverse direction, core → operating system:

```rust
fn set_multicast_lock(&self, enabled: bool) -> CoreResult<()>;
fn set_ble_discovery(&self, enabled: bool, payload_bytes: &[u8]) -> CoreResult<()>;
fn start_local_hotspot(&self) -> CoreResult<HotspotCredentials>;
fn stop_local_hotspot(&self) -> CoreResult<()>;
fn query_available_storage_bytes(&self, path: &str) -> CoreResult<u64>;
```

## Modules

All under `crates/nexsend-core/src/`.

| Area | Module | Responsibility |
| :-- | :-- | :-- |
| **Boundary** | `boundary.rs` | Commands, events, the snapshot, the hardware adapter trait |
| | `engine.rs` | `NexSendCore`: the state behind one lock, command dispatch, consent and trust decisions |
| | `runtime.rs` | `NexSendRuntime`: the Tokio tasks that own sockets and timers |
| | `error.rs` | Error types and the plain-language message for each |
| **Identity and trust** | `identity.rs` | Device key pair, device ID, verification code |
| | `crypto.rs` | Trust store with key pinning, rate limiter, hashing helpers |
| **Discovery** | `discovery.rs` | Visibility modes, the device registry, pairing codes and links, adapter filter |
| | `net_discovery.rs` | Interface enumeration, signed UDP beacons, mDNS, contact rendezvous |
| | `subnet_sweep.rs` | Which addresses to ask on networks that drop broadcasts, and how fast |
| | `network_watch.rs` | Noticing on a computer that the network changed |
| | `radio_coordinator.rs` | Hotspot session and the Bluetooth beacon format |
| | `qr.rs` | QR code encoder and SVG renderer |
| **Transport** | `protocol.rs` | Frame types, version and capability negotiation |
| | `net_transport.rs` | The encrypted channel, handshake, chunk streaming, receiving |
| | `transport.rs` | Transport kinds, chunk sizes, endpoint ranking |
| | `compression.rs` | Per-chunk compression with a decompression limit |
| | `rate_limit.rs` | Upload and download speed limits |
| **Transfer** | `transfer.rs` | Transfer sessions, speed estimate, path and file-type checks |
| | `folder_scanner.rs` | Walking folders, reading times, hashing files |
| | `folder_sync.rs` | Incremental sync: query and plan |
| | `resume_journal.rs` | Which chunks have arrived; cleanup of stale partial files |
| | `queue.rs` | Send queue, including sends held for offline devices |
| **Web Share** | `web_share.rs` | Share state, PIN, visitors, approvals, links |
| | `net_web_share.rs` | The HTTP server |
| | `zip_stream.rs` | ZIP archives generated while they are downloaded |
| **Reach** | `relay_net.rs` | Relay server and client |
| | `rooms_and_relay.rs` | Group rooms, clipboard sync, relay envelopes |
| **Interoperability** | `protocol_adapter.rs` | The adapter trait and registry |
| | `localsend_compat.rs`, `pairdrop_compat.rs`, `quickshare_compat.rs` | The code of the three protocols |
| | `compat_io.rs` | Safe file staging shared by the adapters |
| **State** | `settings.rs` | `AppSettings` and its rules |
| | `persistence.rs` | Reading and atomically writing `nexsend-state.json` |
| | `history.rs` | Transfer history |
| | `vault.rs` | Streaming file encryption used by the Safe Vault |
| | `diagnostics.rs` | Connectivity checks and their report, based on what arrived from other devices |
| | `i18n.rs` | The English string catalog |

`lib.rs` and `compat_tests.rs` hold the integration tests, which run real sockets on the loopback interface.

## Discovery

### Finding interfaces

NexSend asks the operating system for its network interfaces directly (`GetAdaptersAddresses` on Windows, `getifaddrs` elsewhere), without running command-line tools whose output depends on the system language. Loopback addresses are skipped, and so is any adapter that looks like a VPN, a container bridge or a virtual machine network. The main name patterns are:

`tun` `tap` `wg` `tailscale` `zerotier` `proton` `nordlynx` `ppp` `docker` `veth` `wsl` `hyper-v` `virtualbox` `vbox` `virbr` `br-` `vmnet` `vmware`

On Windows the adapter's description and type are checked as well, which catches WireGuard, OpenVPN and similar tunnels whatever they are named. When Hyper-V shares a network card with its virtual machines, the computer's own address moves to an adapter named `vEthernet (...)`. Such an adapter is used if it has a default gateway and is not the "Default Switch" or WSL.

A self-assigned `169.254.x.x` address, as on a cable between two computers, is used only if its adapter has no other address, and is listed after all others. Beacons, multicast and mDNS always apply this filter. The setting `ignore_virtual_vpn_interfaces` decides only whether an active scan also probes those adapters.

Mobile data interfaces (`rmnet*`, `ccmni*`, `pdp*`, `wwan*` and mobile broadband adapters on Windows) are never used, whatever that setting says. While one is up, NexSend also stops sending multicast and broadcast packets for which the operating system would choose the interface.

### Beacons

Every 2 seconds a visible device sends a signed beacon on UDP `53318`, to the multicast group `224.0.0.167` and to each subnet's broadcast address, on every eligible interface. While the app is in the background it does so every 10 seconds, except during a transfer, for a minute after a search, and for ten minutes after hearing a version that expects a beacon every 2 seconds. Coming back to the front, it asks everyone to answer at once. The CLI always uses 2 seconds. It also announces `_nexsend._tcp.local` over mDNS on port `5353`, sharing that port with any other mDNS software on the machine.

A beacon carries the device profile, the transfer port, the device's current pairing code, an optional room code and a timestamp, and is signed with the device's Ed25519 key under the label `NEXSEND-BEACON-V2`. A receiver drops beacons whose device ID does not match the key, whose timestamp is more than 120 seconds off, or whose timestamp is older than the last one from that device. A correctly signed beacon with a wrong time still adds nothing, but the user is told, at most once in ten minutes, to check the clocks.

Two unsigned fields go with a beacon: `next_beacon_secs`, the time until the next one, and `announcement`, whether it was sent to everyone or to one address. Older versions ignore them. A receiver limits the first to 2 to 30 seconds and uses it only for the times below; the second is used only by the network check.

A device that is silent for 6 seconds is asked directly whether it is still there, and forgotten after 18 seconds without an answer (15 and 35 seconds if it sends a beacon every 10), or immediately when it says goodbye. While contacts-only visibility is on, only paired devices are asked, and a hidden device asks nobody.

Some networks drop broadcasts. So the addresses of the local networks are asked one by one (`subnet_sweep.rs`), once on each new network and again while nobody is in view: after 15 seconds, then at growing intervals up to 2 minutes. The real size of the network counts. The first round asks up to 1,024 addresses and later ones 254, 150 a second, starting with the last known addresses of paired devices, the gateway and the nearest addresses. Only private ranges are asked, and only one round runs at a time; a search by the user or for a pairing code replaces an automatic one. With contacts-only visibility this uses the anonymous datagram, and a hidden device does not do it.

Android sends an app's traffic over its default network, which is mobile data when the Wi-Fi has no internet. The Android app therefore reports its Wi-Fi and Ethernet networks to the engine (`local_routes.rs`), which ties its sockets to the network the other device is on.

Computers learn from the operating system that their addresses changed (`network_watch.rs`, with the `netwatcher` library) and check every 60 seconds as a fallback. Android uses `ConnectivityManager`.

A device can be heard on several addresses. They are listed by transport, then by how recently they were heard, and an address that has been silent for 10 seconds (25 for a device that sends a beacon every 10) is dropped while another one is alive. A connection tries them in that order, 4 seconds each; once one of them answers, the transfer stays on it.

### Visibility modes

| Mode | What is sent |
| :-- | :-- |
| **Everyone** | Signed beacons by multicast, broadcast and mDNS |
| **ContactsOnly** | Signed beacons only to trusted devices already in view, plus an anonymous *rendezvous* datagram |
| **Hidden** | No periodic beacons. A goodbye is sent when switching to this mode |

The rendezvous datagram lets trusted devices find each other without announcing a name. It contains a version, a timestamp, a random nonce and up to 64 tags. Each tag is the first 16 bytes of SHA-256 over the label `NEXSEND-CONTACT-RENDEZVOUS-V1:`, the nonce, the time, the sender's ID and one contact's ID. Only that contact can recognise its tag; it replies directly with a signed beacon.

"Everyone for 10 minutes" reverts to ContactsOnly when the timer ends.

> [!NOTE]
> ContactsOnly and Hidden stop a device *announcing* itself. They do not make it anonymous in every case: when such a device actively scans or probes, its probe carries its signed profile, and the Bluetooth beacon and LocalSend announcements are separate switches. See [Privacy and security](PRIVACY_AND_SECURITY.md#visibility-is-not-anonymity).

### Pairing without discovery

| Method | How it works |
| :-- | :-- |
| **QR code or link** | `nexsend://pair?...` with `ip`, `port`, `id`, `pk` (public key), `name`, `code`, `pf` (platform) and `ff` (form factor) |
| **Pairing code** | The asking device broadcasts a probe containing SHA-256 of `NEXSEND-PAIRCODE-PROBE-V1:` plus the normalised code. A device whose current code matches answers by unicast, even if it is Hidden; this is the one thing a Hidden device responds to. Devices that are visible to the asker answer too, as they do to any scan |
| **Address** | The address is listed at once as a placeholder, and a handshake with it then replaces the placeholder with the device's real, pinned identity. If the handshake fails, the placeholder stays, unverified |

Pairing with oneself is rejected in all three.

## Connecting and verifying

Transfers run over TCP, port `53319` by default. A connection starts with a key exchange, then everything is encrypted.

```mermaid
sequenceDiagram
    participant I as Initiator
    participant R as Responder

    Note over I: Build KX message:<br/>profile, ephemeral X25519 key, Ed25519 signature
    I->>R: Commitment (32 bytes): hash of the initiator's KX message
    R->>I: Responder's KX message
    I->>R: Initiator's KX message (the reveal)
    Note over R: Reject unless it matches the commitment
    Note over I,R: Both: verify signatures and device IDs,<br/>X25519, derive two directional keys and the SAS context
    I-->>R: Hello (encrypted, signed over the SAS context)
    R-->>I: HelloAck (encrypted, signed)
    opt Either side does not yet trust the other
        Note over I,R: Both users compare 6 digits and 4 emoji
        I-->>R: PairVerify
        R-->>I: PairVerify
    end
```

**Key exchange message.** Each side signs, under the label `NEXSEND-KX-V2`, its device ID, name, avatar, form factor, platform, public key and ephemeral X25519 key. The receiver recomputes the device ID from the public key.

**Commit, then reveal.** The initiator first sends only a commitment: `blake3::derive_key("NEXSEND-V1-KX-COMMITMENT", message)`. It reveals the message after seeing the responder's. An attacker in the middle therefore has to choose its own keys before it knows both sides' keys, and cannot search for keys that make the two verification codes agree.

**Session keys.** The X25519 shared secret (an all-zero result is rejected), both ephemeral keys and both length-prefixed key exchange messages are fed to `blake3::derive_key` under three labels: `NEXSEND-V1-C2S-CHACHA20POLY1305`, `NEXSEND-V1-S2C-CHACHA20POLY1305` and `NEXSEND-V1-SAS-CONTEXT`.

**Frames.** After the exchange every frame is `length (4 bytes, big-endian) ‖ ciphertext ‖ tag (16 bytes)`, encrypted with ChaCha20-Poly1305. The length is authenticated as associated data. The nonce is four zero bytes followed by a 64-bit counter, one counter per direction. Frames are limited to 64 KiB before authentication and 32 MiB after.

**Verification code.** SHA-256 over `NEXSEND-SAS-V1:`, the two public keys in sorted order and the session context. The first four bytes modulo 1,000,000 give the six digits; the next four bytes each pick one emoji from a table of 32. Confirmation is required whenever a side does not already hold the other as Trusted or My Device (and the setting is on, which is the default). If either side requires it, both must confirm.

**Device ID.** The first 8 bytes of SHA-256 of the public key, as 16 uppercase hex characters.

**Key pinning.** The first key seen for a device ID is remembered. A different key under the same ID is refused.

## Transferring

```mermaid
sequenceDiagram
    participant S as Sender
    participant R as Receiver
    participant U as Receiver's user

    S->>R: TransferOffer (items, sizes, chunk size)
    Note over R: Check paths, flag risky file types,<br/>check free space
    R->>U: Show the request (unless auto-accepted)
    U->>R: Accept, with any files unticked
    R->>S: TransferDecision (accepted items, chunks already held)
    loop Up to 16 chunks in flight
        S->>R: ChunkData (hash, optional compression)
        R->>S: ChunkAck
    end
    S->>R: TransferComplete
    Note over R: Verify each whole file, set its time,<br/>create empty folders, rename into place
    R->>S: TransferVerified
```

| Aspect | Detail |
| :-- | :-- |
| **Frames** | `Hello`, `HelloAck`, `PairVerify`, `TransferOffer`, `TransferDecision`, `ChunkData`, `ChunkAck`, `TransferControl`, `TransferComplete`, `TransferVerified`, `RoomManifestSync`, `ClipboardSyncPush`, `FolderSyncQuery`, `FolderSyncPlan`, `FeatureUnsupported`, `Error` |
| **Capabilities** | `chunk-blake3`, `folder-tree`, `binary-chunk-v2`, `deflate-v1`, `clipboard-instant`; `pair-verify-required` is added when confirmation is needed |
| **Chunk size** | 1 MiB on a LAN or Wi-Fi Direct, 512 KiB on a hotspot, 256 KiB through a relay; 64 KiB when Speed Boost is off. Offers with chunks above 16 MiB are refused |
| **Chunk format** | `binary-chunk-v2`: a compact binary frame (first byte `0xB2`) instead of JSON and Base64 |
| **Compression** | `deflate-v1`, applied per chunk to data that compresses; output is limited to 16 MiB per chunk on the receiver |
| **Integrity** | BLAKE3 of every chunk, and of every whole file before it is moved into place |
| **Flow** | 16 chunks in flight; a rejected chunk is retried up to 3 times |
| **Resume** | Chunks are written to `<path>.nexsend.<id>.part`; `<id>.nexsend.resume.json` records which have arrived. A repeated offer from the same device for the same files continues from there |
| **Free space** | The receiver needs the transfer size plus 32 MiB |
| **Existing files** | `Rename` (default), `Overwrite` or `SkipIdentical` |
| **Pause** | A paused transfer keeps its connection open for up to 5 minutes |

### Checks on received paths

Every path in an offer is validated before anything is written. Rejected: empty paths, control characters, absolute paths and drive prefixes, `.` and `..` segments, the characters `< > : " | ? *`, Windows device names (`CON`, `PRN`, `AUX`, `NUL`, `COM1`-`9`, `LPT1`-`9`), paths over 1024 bytes, segments over 200 bytes, and more than 32 levels. A symbolic link at or inside the save folder is refused.

File types that can run or install something (`.exe`, `.msi`, `.bat`, `.ps1`, `.js`, `.jar`, `.apk`, `.sh`, `.deb`, `.dmg` and others) are flagged, and the apps show a warning. They are not blocked.

### Folder sync

The sender lists each file's path, size and modification time (`FolderSyncQuery`). The receiver replies with the paths it needs (`FolderSyncPlan`), and a normal transfer of those files follows.

- If the receiver **trusts** the sender, a file is unchanged when its size matches and its time is within 2 ms, and changed files are overwritten in place.
- If it does **not**, the receiver asks for everything without looking at its own files, and its normal rule for existing files applies. An untrusted device cannot learn what is already in the folder.
- Deletions are never synchronised.

### Queued sends

A send to a trusted device that is offline can be held (up to 512 entries, kept across restarts) and starts when the device is seen again. The files wait on the sender.

## Web Share

A small HTTP/1.1 server, written for the purpose, serves one embedded page ([`apps/web-share/index.html`](../apps/web-share/index.html)) and a JSON API on port `53320`.

| Route | Method | Purpose |
| :-- | :-- | :-- |
| `/`, `/index.html`, `/s/<slug>` | GET | The page |
| `/api/v1/info` | GET | Share state for this visitor |
| `/api/v1/events` | GET | Live updates (server-sent events) |
| `/api/v1/qr.svg` | GET | QR code of the link |
| `/api/v1/download/<id>`, `/api/v1/download-all.zip` | GET | Downloads, with `Range` support; folders and "all" as a ZIP64 archive generated on the fly |
| `/api/v1/download-check/<id>`, `/api/v1/download-check-all` | GET | Whether a download is allowed, before starting it |
| `/api/v1/prepare-upload` | POST | Ask to upload a batch (up to 4096 files) |
| `/api/v1/upload` | POST | Upload one file (up to 8 GiB) |
| `/api/v1/text` | POST | Send a note (up to 1 MiB) |

A visitor passes, in order: the optional **PIN** (header `X-NexSend-Pin`; five failures per address in 60 seconds returns `429`), then **visitor approval** by the host (once, or trusted for 30 minutes), then **upload approval** per batch. A session cookie (`HttpOnly`, `SameSite=Lax`), bound to the visitor's address and the PIN, lasts up to two hours.

Other protections: the `Host` header must be `localhost`, an IP address or a `.local` name, which blocks DNS-rebinding; `POST` requests must look same-origin (`Sec-Fetch-Site`, `Origin`, `Referer`, or the header `X-NexSend-Requested-With: nexsend-web`); live-update streams are limited to 32 in total and 4 per address; a "one-time" download holds a 5-minute lease for the session that started it.

While the share is paused or stopped, `/api/v1/info` still reports its state, a `/s/<slug>` link that is no longer valid returns `410`, and the other API routes return `503`. The link slug changes each time the share is stopped.

Web Share is **HTTP only**. See [what that means](PRIVACY_AND_SECURITY.md#web-share).

## Relay

`nexsend-cli serve-relay` runs a rendezvous server (TCP `53325`). A device with the relay enabled registers under an identifier derived from its device ID; a trusted device that wants to reach it asks the relay to join the two connections. The relay then copies bytes between them, and the normal handshake and encrypted transfer run **through** it, end to end.

Clients use a relay only for devices they hold as Trusted or My Device. The server enforces limits (256 connections, 24 per address, 120 requests per minute per address) but does not authenticate users. [What a relay can observe](PRIVACY_AND_SECURITY.md#relay).

## Protocol adapters

Other protocols plug in behind one trait, `ProtocolAdapter`. Their devices appear in the same nearby list and a send is routed to the right adapter by the device's protocol. NexSend's own identity and protocol are never replaced. Details and a guide to adding one are in [Protocol adapters](PROTOCOL_ADAPTERS.md).

## Storage

`persistence.rs` writes one file, `nexsend-state.json`, atomically (write to a temporary file, then rename). It contains the identity key, settings, the trust store, history and queued sends. On Unix the file is `0600` and its folder `0700`. The Windows desktop app additionally seals the identity key with DPAPI and stores it separately. Locations are listed in [Configuration](CONFIGURATION.md#where-data-is-stored).

With *private mode* (`privacy_no_history_mode`) the history is emptied on every load and save.

## Platform shells

### Android (`apps/android`)

Kotlin and Jetpack Compose, minimum Android 8.0 (API 26). The engine is the shared library `libnexsend_ffi.so`, built for `arm64-v8a`, `armeabi-v7a` and `x86_64`.

- `bridge/NexSendCoreBridge.kt` turns interface actions into command JSON, parses snapshots into `AndroidUiState`, and handles Android storage (MediaStore, the Storage Access Framework).
- `service/NexSendTransferService` is a foreground service that keeps transfers and Web Share alive, with wake and Wi-Fi locks held only while they are needed.
- `service/AndroidHardwareAdapters.kt` implements the hardware adapter: multicast lock, `LocalOnlyHotspot`, Wi-Fi Direct, Bluetooth LE advertising and scanning.
- `ShareReceiverActivity` and sharing shortcuts receive content from other apps; `NexSendQuickTileService` is the Quick Settings tile.

### `nexsend-ffi`

| Surface | Functions |
| :-- | :-- |
| JNI | `Java_app_nexsend_bridge_NexSendNative_native*` |
| C | `nexsend_ffi_abi_version`, `_create`, `_destroy`, `_get_snapshot_json`, `_dispatch_command_json`, `_free_string` |

Commands go in as JSON; events come back as a JSON array, and asynchronously through a Kotlin `onCoreEvent(String)` callback, with progress events thinned to about 15 per second. Entry points that do work catch Rust panics so that none crosses into the JVM.

### Desktop (`apps/desktop`)

A Tauri v2 application: a Rust shell (`src-tauri`) that links `nexsend-core` directly, and a React interface that calls it through Tauri commands (`cmd_dispatch`, `cmd_get_snapshot`, `cmd_send_files`, and about forty others for dialogs, the vault, trash, diagnostics and the tray).

`src-tauri/src/tools.rs` adds what only a desktop has: DPAPI sealing of the identity, the Safe Vault key slot (Argon2id), the Recycle Bin or Trash, autostart, clipboard paste and native notifications.

A second launch does not open a second window. It hands its file arguments to the running instance over a loopback port protected by a token (`src-tauri/src/lib.rs`).

### CLI (`crates/nexsend-cli`)

A single file that parses arguments, creates a `NexSendCore`, and prints events. See the [CLI reference](CLI.md).

## Not implemented

These are sometimes assumed and do not exist in this version:

- macOS, iOS and iPadOS apps.
- TLS for Web Share.
- QUIC, or any transport other than TCP for NexSend's own protocol.
- A device ID longer than 64 bits.
- Languages other than English.
