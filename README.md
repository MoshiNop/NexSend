<div align="center">

<img src="assets/brand/nexsend-icon-squircle.png" alt="NexSend" width="112" height="112">

# NexSend

**Encrypted file transfer between your devices, directly over the local network.**

<a href="https://github.com/MoshiNop/NexSend/releases/latest/download/NexSend-0.1.0-windows-x64-setup.exe"><img src="assets/brand/download-windows.svg" alt="Download for Windows" height="58"></a>&nbsp;&nbsp;<a href="https://github.com/MoshiNop/NexSend/releases/latest/download/NexSend-0.1.0-android-arm64-v8a.apk"><img src="assets/brand/download-android.svg" alt="Download for Android" height="58"></a>

<sub>Windows 64-bit · Android 8.0 or later, ARM64 · <a href="https://github.com/MoshiNop/NexSend/releases">Other builds</a></sub>

<br>

<img src="assets/screenshots/nexsend-light.png" alt="NexSend on the desktop and on Android" width="860">

</div>

<br>

NexSend finds nearby devices and connects them directly, without an account, a cloud service or telemetry. It runs on Android, Windows and Linux, with a command-line tool for terminals and scripts.

[Features](#features) ·
[Getting started](#getting-started) ·
[Security](#security) ·
[Architecture](#architecture) ·
[Building from source](#building-from-source) ·
[Documentation](#documentation)

## Highlights

- **Direct by design.** Devices discover each other on Wi-Fi or Ethernet, and data travels straight between them. No server is involved unless you set up a relay or turn on PairDrop.
- **End-to-end encrypted.** Every transfer between NexSend apps is encrypted, authenticated and checked for integrity. A short code confirms the identity of the other device.
- **Open to other devices.** Any browser can take part through Web Share. LocalSend is supported by default and PairDrop on request.
- **One engine.** Discovery, cryptography and transfer are implemented once, in Rust, so every app behaves the same way.

## Features

| | |
| :-- | :-- |
| **Files, folders and text** | Folder structure, empty directories and modification times are preserved. Text and links are delivered as notes. |
| **Resume and verification** | Interrupted transfers continue where they stopped. Every chunk and every finished file is verified with BLAKE3. |
| **Pairing** | Automatic discovery on the local network, QR codes, 6-digit pairing codes and manual `IP:port`. |
| **Receiving** | Approve each request, accept automatically from trusted devices, or accept up to a size limit. Files and destination can be chosen per transfer. |
| **Web Share** | A page served from your device on port `53320` for downloads and uploads in any browser, with an optional PIN and per-visitor approval. |
| **Folder sync** | One-way and incremental. Only new and changed files are sent, to devices that trust the sender. |
| **Offline connections** | Android can open a local-only hotspot or a Wi-Fi Direct group where no router is available. |
| **Remote connections** | An optional self-hosted relay links paired devices on different networks. |
| **Interoperability** | LocalSend v2, enabled by default on port `53317`. PairDrop, disabled by default. |
| **Safe Vault** | A passcode-protected, encrypted folder in the Android and desktop apps. |
| **Desktop integration** | Drag and drop, clipboard paste, tray icon, bandwidth limits, and clipboard sync between your own devices. |
| **Android integration** | Share sheet and Direct Share targets, Quick Settings tile, APK and split-APK installation, gallery routing, and phone migration. |
| **Appearance** | Light, dark and automatic modes, four surface palettes and six accents. See the [design system](docs/DESIGN_SYSTEM.md). |

<div align="center">
<br>

<img src="assets/screenshots/nexsend-dark.png" alt="NexSend in dark mode on the desktop and on Android" width="860">

</div>

<br>

## Getting started

1. Open NexSend on two devices connected to the same network. Each appears on the other's **Home** screen.
2. On the sending device, choose the files and select the recipient.
3. On first contact, both devices display the same 6-digit code and four emoji. Compare them and confirm.
4. On the receiving device, review the request and choose **Accept**.

The [User guide](docs/USER_GUIDE.md) covers installation, pairing, Web Share, automatic acceptance, folder sync and all settings.

## Security

| Area | Protection |
| :-- | :-- |
| Device identity | An Ed25519 key pair per device. The key is pinned on first contact, and a changed key is refused. |
| Key exchange | Ephemeral X25519, signed by both sides, with a commit-then-reveal step that prevents an attacker in the middle from forcing the verification code. |
| Encryption | ChaCha20-Poly1305 on every frame, with a counter nonce per direction. |
| Integrity | BLAKE3 per chunk and per file before a file is moved into place. |
| Verification | A 6-digit code plus four emoji, derived from both keys and the session. |
| Received paths | Path traversal, absolute paths, reserved names and symlinks inside the save folder are rejected. Executable file types raise a warning. |

> [!IMPORTANT]
> These guarantees cover transfers between NexSend apps. **Web Share uses plain HTTP on the local network**: a PIN and approvals control access, but traffic is not encrypted. LocalSend and PairDrop follow their own protocols, and PairDrop contacts an internet signalling server (`https://pairdrop.net` by default).

NexSend has not been independently audited. The threat model and known limits are documented in [Privacy and security](docs/PRIVACY_AND_SECURITY.md).

## Architecture

```mermaid
flowchart LR
    subgraph Apps
        A["Android<br/>Kotlin · Compose"]
        D["Desktop<br/>Tauri · React"]
        C["CLI"]
        W["Any browser"]
    end
    subgraph Core["nexsend-core (Rust)"]
        E["State, commands, events"]
        N["Discovery"]
        T["Encrypted transfer"]
        X["LocalSend · PairDrop adapters"]
        S["Web Share server"]
    end
    A -- "JNI, JSON" --> E
    D -- "Tauri IPC" --> E
    C --> E
    W -- "HTTP" --> S
    E --> N & T & X & S
```

The apps send commands to the core and render the state it reports. Discovery, cryptography, transfer and storage are implemented once, in `nexsend-core`. See [Architecture](docs/ARCHITECTURE.md) for modules, data flows and the wire protocol.

### Network ports

| Port | Protocol | Used for | Default |
| :-- | :-- | :-- | :-- |
| `53318` | UDP | Discovery beacons (multicast `224.0.0.167` and subnet broadcast) | On |
| `5353` | UDP | mDNS service `_nexsend._tcp.local` | On |
| `53319` | TCP | Encrypted transfers between NexSend devices | On |
| `53320` | TCP | Web Share page (HTTP) | Starts with the app |
| `53317` | TCP + UDP | LocalSend compatibility | On |
| `53325` | TCP | Relay server, only on the machine that hosts one | Off |

If devices do not discover each other, allow these ports through the firewall, as described in [Configuration](docs/CONFIGURATION.md#firewall).

## Command line

The command-line tool uses the same engine and can exchange files with the apps.

```bash
# See who is nearby
cargo run -p nexsend-cli -- discover

# Receive one transfer into ./Downloads
cargo run -p nexsend-cli -- receive -d ./Downloads

# Send files or folders to an address, a pairing code, a nexsend:// link or a device name
cargo run -p nexsend-cli -- send 192.168.1.25:53319 ./Photos ./Report.pdf

# Share a folder with any browser on the network, protected by a PIN
cargo run -p nexsend-cli -- serve-web ./SharedFolder --pin 482910
```

See the [CLI reference](docs/CLI.md) for all commands and flags.

## Building from source

```bash
# Desktop: Windows and Linux
npm --prefix apps/desktop ci
npm --prefix apps/desktop run tauri build

# Android: requires the Android SDK, NDK and cargo-ndk
cd apps/android && ./gradlew assembleDebug
```

Prerequisites, signing and packaging are described in [Building from source](docs/BUILDING.md).

## Documentation

| Guide | Contents |
| :-- | :-- |
| [User guide](docs/USER_GUIDE.md) | Using the Android and desktop apps, screen by screen |
| [CLI reference](docs/CLI.md) | Every `nexsend-cli` command, flag, prompt and output |
| [Configuration](docs/CONFIGURATION.md) | Settings and their defaults, ports, firewall, where data is stored |
| [Building from source](docs/BUILDING.md) | Prerequisites, build, test, signing and release for each platform |
| [Architecture](docs/ARCHITECTURE.md) | Modules, data flows and the wire protocol |
| [Privacy and security](docs/PRIVACY_AND_SECURITY.md) | Threat model, cryptography and known limits |
| [Protocol adapters](docs/PROTOCOL_ADAPTERS.md) | LocalSend and PairDrop interoperability, and how to add another protocol |
| [Design system](docs/DESIGN_SYSTEM.md) | Colors, type, shapes and motion shared by the apps |
| [Feature reference](docs/FEATURE_SPEC.md) | What each platform supports |

## Repository layout

```text
NexSend/
├── crates/
│   ├── nexsend-core/     Shared engine: discovery, transfer, Web Share, adapters, state
│   ├── nexsend-ffi/      JNI and C bridge that embeds the engine in other apps
│   └── nexsend-cli/      Command-line tool
├── apps/
│   ├── android/          Android app (Kotlin, Jetpack Compose)
│   ├── desktop/          Windows and Linux app (Tauri v2, React, TypeScript)
│   └── web-share/        The single-file page served to browsers
├── packaging/            "Send with NexSend" file-manager entries for Windows and Linux
├── assets/               Icons and screenshots
└── docs/                 Documentation
```

## Project status

The current version is `0.1.0`. Android 8.0 and later, 64-bit Windows, Linux and the command-line tool are supported. The interface is available in English. There are no macOS or iOS apps.

## Contributing

Issues and pull requests are welcome. Changes to discovery, pairing or transfer belong in `nexsend-core`, accompanied by a test, so that every app benefits from the same fix. Before opening a pull request, run:

```bash
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
npm --prefix apps/desktop test
cd apps/android && ./gradlew testDebugUnitTest
```

## License

[MIT](LICENSE)
