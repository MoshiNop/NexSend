# NexSend

Fast, private, cross-platform local file and text sharing powered by a shared Rust engine (`nexsend-core`).

NexSend transfers files, nested folders, and text snippets directly over your local network or Wi-Fi Hotspot with zero accounts, zero cloud uploads, and zero telemetry.

> **Network note:** PairDrop compatibility is opt-in. When you turn it on, NexSend keeps a connection to a PairDrop signalling server (`https://pairdrop.net` unless you configure your own) so PairDrop browsers can find this device. LocalSend compatibility is on by default and stays on the local network.

---

## Shipped Capabilities

- **Shared Rust Engine (`nexsend-core`)**: Unified state machine, locale-independent multi-NIC discovery, `binary-chunk-v2` zero-Base64 encrypted transport, single-pass streaming `BLAKE3`, `deflate-v1` adaptive compression, bandwidth QoS token buckets, resumable `.part` chunk journals, incremental folder delta sync (`folder_sync`), LocalSend v2.1 interoperability (`:53317`, on by default) and opt-in PairDrop interoperability, and self-hostable zero-knowledge E2EE Relay & Wormhole P2P (`relay_net`).
- **End-to-End Encrypted Peer Transfers**: Ephemeral contributory X25519 key exchange + Ed25519 V2 full-profile signatures + ChaCha20-Poly1305 AEAD framing with length-header AAD, session-bound 6-digit + 4-emoji SAS verification, and per-chunk + full-file `BLAKE3` integrity checks.
- **Hybrid Local, Offline & Cross-Network Connectivity**:
  - **Same Network**: Signed UDP beacons (`:53318` multicast `224.0.0.167` + per-NIC directed subnet broadcasts), RFC 6762 `_nexsend._tcp.local` mDNS (`:5353`), smart dual-purpose QR pairing, and targeted 6-digit pairing codes (including in `Hidden` mode).
  - **Offline Routerless**: Android `LocalOnlyHotspot` (with `WIFI:` auto-join QR), 5 GHz Wi-Fi Direct (`WifiP2pManager`), and 20-byte BLE Fast Beacon proximity wake (`BluetoothLeAdvertiser` / `BluetoothLeScanner`).
  - **Cross-Network (Opt-In)**: Self-hostable zero-knowledge E2EE TCP Relay (`nexsend-cli serve-relay`), one-time Wormhole codes (racing direct LAN/NAT candidates before blind relay splice), persistent **"My & Paired Devices"** presence, and **Queue-Until-Online** automatic delivery.
- **Folder Structure, Delta Sync & Metadata Preservation**: Preserves nested relative hierarchies, empty directories, and original file modification timestamps (`mtime`), supports fast metadata-first **Incremental Folder Delta Sync**, per-file subset acceptance & custom destination overrides, and `Rename` / `Overwrite` / `SkipIdentical` conflict policies.
- **Zero-Install Browser Share Portal v2 (`:53320`)**: Embedded single-file web UI (`apps/web-share/index.html`) with `/api/v1/prepare-upload` batch upload approval, upload cancel + live speed/ETA, zero-temp streaming `STORE` ZIP64 downloads over chunked HTTP, 5-minute `"one-time"` `Range` leases, expiring `/s/<slug>` capability URLs, optional `#key=` client-side WebCrypto `AES-GCM` mode, DNS-rebinding `Host` & CSRF guards, and 9-locale + RTL rendering.
- **Multi-Surface Clients & 9 Built-In Locales** (`en`, `es`, `fr`, `de`, `bn`, `ar` RTL, `hi`, `ja`, `zh`):
  - **Android** (`apps/android`): Kotlin + Jetpack Compose with the NexSend Soft UI (light, dark and `#000000` AMOLED themes), 3-ABI JNI v3 (`arm64-v8a`, `armeabi-v7a`, `x86_64`), Direct Share targets, split-APK `.apks` `PackageInstaller`, Gallery `MediaStore` routing, Quick Settings Tile, and streaming Contacts `.vcf`/Media/Apps migration.
  - **Desktop** (`apps/desktop`): Windows & Linux native app (Tauri v2 + React 18 + TypeScript) with Windows DPAPI identity sealing, AEAD-encrypted `index.nxvault` (`NXVLT3` 16 MiB memory-hard KDF), native OS Recycle Bin/Trash, `Ctrl+V` screenshot/file/text paste, polite OS notifications, autostart, and opt-in `MyDevice` E2EE Clipboard Sync.
  - **Headless CLI** (`crates/nexsend-cli`): `discover`, `send`, `send-text`, `sync`, `receive`, `serve-web`, `serve-relay`, `wormhole-send`, `wormhole-receive`, `daemon`, `locales`, `snapshot`, and `diagnostics`.

---

## Repository Layout

```text
NexSend/
├── crates/
│   ├── nexsend-core/       # Shared Rust core (discovery, E2EE TCP transport, Web Share, Vault, state)
│   ├── nexsend-ffi/        # Manual JNI + C-ABI JSON bridge embedding Tokio + NexSendRuntime
│   └── nexsend-cli/        # Headless CLI & automation runner
├── apps/
│   ├── android/            # Android app (Kotlin + Jetpack Compose Material 3)
│   ├── desktop/            # Windows & Linux app (Tauri v2 + React + TypeScript)
│   └── web-share/          # Embedded zero-install Browser Share portal (HTML/CSS/JS)
├── packaging/              # Windows Explorer context menu & Linux desktop integration scripts
└── docs/                   # Architecture, security/privacy, design system & feature specs
```

---

## Quick Start & Build

### 1. Rust Workspace & CLI
```bash
# Lint & run all Rust tests
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets

# Discover nearby peers
cargo run -p nexsend-cli -- discover

# Receive files/folders into ./Downloads (interactive SAS + consent, or pass -y to auto-accept)
cargo run -p nexsend-cli -- receive -d ./Downloads

# Send files or nested folders by IP:Port, 6-digit code, nexsend:// URI, or peer name/ID
cargo run -p nexsend-cli -- send 192.168.1.25:53319 ./Photos ./Report.pdf

# Host files/folders in the Browser Share portal
cargo run -p nexsend-cli -- serve-web ./SharedFolder ./Archive.zip --pin 482910

# Incremental delta-sync a folder to a peer (transfers only new/modified files).
# The receiver compares against its existing files only for a device it trusts; an unattended
# CLI receiver opts in with `receive --yes --trust-senders`. Otherwise everything is sent and saved
# under the receiver's normal conflict policy.
cargo run -p nexsend-cli -- sync 192.168.1.25:53319 ./ProjectDir

# Self-host a zero-knowledge E2EE Relay & send across networks via Wormhole code
cargo run -p nexsend-cli -- serve-relay --port 53325
cargo run -p nexsend-cli -- wormhole-send --relay 203.0.113.10:53325 --code NX-482-910 ./Presentation.pdf
cargo run -p nexsend-cli -- wormhole-receive --relay 203.0.113.10:53325 --code NX-482-910 ./Downloads
```

### 2. Desktop App (Windows & Linux)
```bash
npm --prefix apps/desktop ci
npm --prefix apps/desktop test
npm --prefix apps/desktop run build
cargo test -p nexsend-desktop
```

### 3. Android App
```bash
cd apps/android && ./gradlew testDebugUnitTest assembleDebug
```

---

## Documentation

- [Architecture & Protocol Specification](docs/ARCHITECTURE.md)
- [Privacy Policy & Security Overview](docs/PRIVACY_AND_SECURITY.md)
- [Design System & Screen Blueprints](docs/DESIGN_SYSTEM.md)
- [Feature Specification & User Stories](docs/FEATURE_SPEC.md)

## License

Released under the [MIT License](LICENSE).
