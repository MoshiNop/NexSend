<div align="center">

<img src="assets/brand/nexsend-icon-squircle.png" alt="NexSend" width="112" height="112">

# NexSend

**Encrypted file transfer between your devices, directly over the local network.**<br>
No account, no cloud upload, no telemetry. One Rust engine behind every app.<br>
Compatible with Quick Share, LocalSend and PairDrop.

![Rust](https://img.shields.io/badge/engine-Rust-A3423F?logo=rust&logoColor=white)
[![Version](https://img.shields.io/github/v/release/MoshiNop/NexSend?label=version&color=A3423F)](https://github.com/MoshiNop/NexSend/releases/latest)
![Platforms](https://img.shields.io/badge/platforms-Android%20%C2%B7%20Windows%20%C2%B7%20Linux%20%C2%B7%20CLI-A3423F)
[![License](https://img.shields.io/badge/license-MIT-A3423F)](LICENSE)

<a href="https://github.com/MoshiNop/NexSend/releases/latest/download/NexSend-0.1.1-windows-x64-setup.exe"><img src="assets/brand/download-windows.svg" alt="Download for Windows" height="40"></a>&nbsp;&nbsp;<a href="https://github.com/MoshiNop/NexSend/releases/latest/download/NexSend-0.1.1-android-arm64-v8a.apk"><img src="assets/brand/download-android.svg" alt="Download for Android" height="40"></a>

<sub>Windows 64-bit · Android 8.0 or later, ARM64 · <a href="https://github.com/MoshiNop/NexSend/releases">Other builds</a></sub>

<br>

<img src="assets/screenshots/nexsend-light.png" alt="NexSend on the desktop and on Android" width="860">

</div>

<br>

NexSend sends files, folders and text between phones and computers on the same network. Devices find each other automatically and connect directly, and every transfer between NexSend apps is encrypted end to end.

At its center is a single engine written in Rust. It handles discovery, cryptography, transfer and storage for the Android app, the Windows and Linux desktop app and the command-line tool, so all of them behave the same way and speak the same protocol. The other side does not need NexSend: the engine also speaks the protocols of Quick Share, LocalSend and PairDrop, and serves a page to any browser.

[Features](#features) ·
[Compatibility](#compatibility) ·
[Getting started](#getting-started) ·
[Security](#security) ·
[Architecture](#architecture) ·
[Building from source](#building-from-source) ·
[Documentation](#documentation)

## Features

| | |
| :-- | :-- |
| **Verified resume** | Interrupted transfers continue where they stopped. Every chunk and every finished file is verified with BLAKE3. |
| **Web Share** | A page served from your device lets any browser download and upload, with an optional PIN and per-visitor approval. |
| **Folder sync** | One-way and incremental. Only new and changed files are sent, to devices that trust the sender. |
| **Transfers without a router** | Android can open a local-only hotspot or a Wi-Fi Direct group for nearby devices. |
| **Self-hosted relay** | Connects paired devices on different networks through a server you run yourself. |
| **Safe Vault** | A passcode-protected, encrypted folder in the Android and desktop apps. |
| **Phone migration** | Copies contacts, media, documents and installed apps to a new Android phone in one step. |

The [feature reference](docs/FEATURE_SPEC.md) lists everything each platform supports.

<div align="center">
<br>

<img src="assets/screenshots/nexsend-dark.png" alt="NexSend in dark mode on the desktop and on Android" width="860">

</div>

<br>

## Compatibility

NexSend exchanges files with devices that run other sharing apps. They appear in the same device list, and sending to them works the same way.

| | Quick Share | LocalSend | PairDrop |
| :-- | :-- | :-- | :-- |
| **Works with** | Windows, Android | LocalSend, protocol v1 and v2 | PairDrop 1.11.2 or later |
| **Default** | On | On | Off |
| **Files, text and links** | Send and receive | Send and receive | Send and receive |
| **Discovery** | mDNS, QR code | UDP multicast, HTTP, subnet probe | Signalling server |
| **Transport** | TCP, UKEY2 handshake, AES-256 | HTTPS; plain HTTP is accepted | WebRTC; WebSocket fallback |
| **Network** | Local only | Local only | Needs an internet server |
| **Verification** | 4-digit code on both devices | Certificate fingerprint, optional PIN | Pairing key or room |

Verified resume and BLAKE3 checks need NexSend on both devices. A device without any of these apps can use [Web Share](docs/USER_GUIDE.md) in its browser.

**Notes on Quick Share**

- To receive, set the visibility to *Everyone*. In the other modes NexSend neither announces itself nor accepts connections.
- To send to an Android phone, open Quick Share on it for receiving, or show it the **Quick Share code** to scan. NexSend cannot wake a phone over Bluetooth.
- Both devices must be on the same network. Quick Share's switch to Wi-Fi Direct is not supported.
- Google does not publish a specification, so an update of Quick Share can break compatibility. Sending is tested with Quick Share for Windows and not yet confirmed with Android phones.

Each protocol is a separate adapter in `nexsend-core` that can be turned off. Between NexSend devices the native encrypted protocol is always used. See [Protocol adapters](docs/PROTOCOL_ADAPTERS.md) for the capability matrix, the limits of each protocol and how to add another one.

> Quick Share is a trademark of Google LLC. NexSend is an independent project, not affiliated with or endorsed by Google, LocalSend or PairDrop.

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
> These guarantees cover transfers between NexSend apps. **Web Share uses plain HTTP on the local network**: a PIN and approvals control access, but traffic is not encrypted. LocalSend, PairDrop and Quick Share follow their own protocols, and PairDrop contacts an internet signalling server (`https://pairdrop.net` by default).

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
        X["LocalSend · PairDrop · Quick Share adapters"]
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
| `53321` | TCP | Quick Share compatibility | On |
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
| [Protocol adapters](docs/PROTOCOL_ADAPTERS.md) | LocalSend, PairDrop and Quick Share interoperability, and how to add another protocol |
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

The current version is `0.1.1`. Android 8.0 and later, 64-bit Windows, Linux and the command-line tool are supported. The interface is available in English. There are no macOS or iOS apps.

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
