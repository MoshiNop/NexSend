<div align="center">

<img src="assets/brand/nexsend-icon-squircle.png" alt="NexSend" width="112" height="112">

# NexSend

**Send files, folders and text between your devices over the local network.**<br>
No account, no cloud upload, no telemetry. One Rust engine behind every app.

![Version](https://img.shields.io/badge/version-0.1.0-A3423F)
![Platforms](https://img.shields.io/badge/platforms-Android%20%C2%B7%20Windows%20%C2%B7%20Linux%20%C2%B7%20CLI-2C5F8F)
![Engine](https://img.shields.io/badge/engine-Rust-2F6B52)
![License](https://img.shields.io/badge/license-MIT-4F4FB0)

[Features](#features) ·
[Appearance](#appearance) ·
[Quick start](#quick-start) ·
[How it works](#how-it-works) ·
[Security](#security-at-a-glance) ·
[Documentation](#documentation)

<br>

<img src="assets/screenshots/nexsend-light.png" alt="NexSend on the desktop and on Android" width="860">

</div>

<br>

## Why NexSend

- **Local first.** Devices find each other on the same Wi-Fi or Ethernet and talk directly. Nothing is uploaded anywhere.
- **Encrypted between apps.** Every NexSend-to-NexSend transfer is end-to-end encrypted and checked for integrity, and a short code lets you confirm who is on the other end.
- **Works with what people already have.** A phone without the app can use the built-in browser page. LocalSend devices are supported out of the box, PairDrop on request.
- **One engine, four surfaces.** Android, Windows, Linux and a command-line tool all run the same Rust core, so behaviour is the same everywhere.

## Features

| | |
| :-- | :-- |
| **Files, folders and text** | Nested folders, empty directories and modification times are preserved. Text and links are sent as notes. |
| **Resume and verify** | Interrupted transfers continue from where they stopped. Every chunk and every finished file is checked with BLAKE3. |
| **Pairing** | Automatic discovery on the LAN, QR codes, 6-digit pairing codes and manual `IP:port`. |
| **Receive on your terms** | Ask every time, auto-accept from trusted devices, or accept everything up to a size limit. Choose files and the save folder per transfer. |
| **Web Share** | A page served from your device on port `53320`. Visitors download what you share and upload to you from any browser, with an optional PIN and per-visitor approval. |
| **Folder sync** | One-way incremental sync: only new or changed files are sent when the receiving device trusts the sender. |
| **Offline** | Android can create a local-only hotspot or a Wi-Fi Direct group when there is no router. |
| **Across networks** | An optional relay you host yourself connects your paired devices when they are on different networks. |
| **Interoperability** | LocalSend v2 (on by default, port `53317`) and PairDrop (off by default). |
| **Desktop extras** | Safe Vault, drag and drop, paste with <kbd>Ctrl</kbd>+<kbd>V</kbd>, tray icon, speed limits, clipboard sync between your own devices. |
| **Android extras** | Share sheet and Direct Share targets, Quick Settings tile, APK and split-APK install, gallery routing, Phone Clone migration. |
| **Appearance** | Light, dark or automatic mode, four surface palettes and six accents on Android and desktop. |

The interface is English only.

## Appearance

Light, dark or automatic mode, four surface palettes (Paper, Mist, Sage, Snow) and six accents. Both apps follow the same design; the details are in the [design system](docs/DESIGN_SYSTEM.md).

<div align="center">

<img src="assets/screenshots/nexsend-dark.png" alt="NexSend in dark mode on the desktop and on Android" width="860">

<sub>Rendered from the apps' own interface code with sample data.</sub>

</div>

## Quick start

### Download

Prebuilt files are on the [Releases](https://github.com/MoshiNop/NexSend/releases) page.

| File | For |
| :-- | :-- |
| `NexSend-<version>-android-arm64-v8a.apk` | Most Android phones and tablets. The smaller download |
| `NexSend-<version>-android-universal.apk` | Any supported Android device: 64-bit ARM, 32-bit ARM and x86_64 |
| `NexSend-<version>-windows-x64-setup.exe` | 64-bit Windows |

The Windows installer is not code-signed, so SmartScreen warns the first time it runs. On Android, allow your browser or file manager to install apps when asked. For Linux and the command-line tool, build from source.

### Build from source

The full instructions, with prerequisites for each platform, are in [Building from source](docs/BUILDING.md).

**Desktop (Windows and Linux)**

```bash
npm --prefix apps/desktop ci
npm --prefix apps/desktop run tauri dev      # run the app
npm --prefix apps/desktop run tauri build    # build installers
```

**Android**

```bash
cd apps/android
./gradlew assembleDebug      # needs the Android SDK, NDK and cargo-ndk
```

### Command line

The command-line tool runs from source:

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

Every command and flag is described in the [CLI reference](docs/CLI.md).

### Your first transfer

1. Open NexSend on two devices on the same network. Each appears on the other's **Home** screen.
2. On the sender, choose files and pick the other device.
3. The first time two devices meet, both show the same 6-digit code and four emoji. Compare them and confirm.
4. On the receiver, review the offer and choose **Accept**.

The [User guide](docs/USER_GUIDE.md) covers pairing, Web Share, auto-accept, folder sync and every setting.

## How it works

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

The apps are thin shells. They send commands to the core and draw the state it reports; discovery, cryptography, transfer and storage logic live in one place. [Architecture](docs/ARCHITECTURE.md) explains the modules, the data flows and the wire protocol.

### Ports

| Port | Protocol | Used for | Default |
| :-- | :-- | :-- | :-- |
| `53318` | UDP | Discovery beacons (multicast `224.0.0.167` and subnet broadcast) | On |
| `5353` | UDP | mDNS service `_nexsend._tcp.local` | On |
| `53319` | TCP | Encrypted transfers between NexSend devices | On |
| `53320` | TCP | Web Share page (HTTP) | Starts with the app |
| `53317` | TCP + UDP | LocalSend compatibility | On |
| `53325` | TCP | Relay server, only on the machine that hosts one | Off |

If devices do not see each other, allow these through the firewall. See [Configuration](docs/CONFIGURATION.md#firewall).

## Security at a glance

| What | How |
| :-- | :-- |
| Device identity | An Ed25519 key pair per device. The key is pinned the first time you meet a device; a changed key is refused. |
| Key exchange | Ephemeral X25519, signed by both sides, with a commit-then-reveal step so the verification code cannot be forced by someone in the middle. |
| Encryption | ChaCha20-Poly1305 on every frame, with a counter nonce per direction. |
| Integrity | BLAKE3 per chunk and per file before a file is moved into place. |
| Verification | A 6-digit code plus four emoji, derived from both keys and the session. |
| Received paths | Path traversal, absolute paths, reserved names and symlinks inside the save folder are rejected. Executable file types raise a warning. |

> [!IMPORTANT]
> These guarantees apply to transfers between NexSend apps. **Web Share is plain HTTP on your local network**: a PIN and approvals control who gets in, but the traffic is not encrypted. LocalSend and PairDrop follow their own protocols. Turning PairDrop on contacts a signalling server on the internet (`https://pairdrop.net` unless you set your own).

The project has not had an independent security audit. [Privacy and security](docs/PRIVACY_AND_SECURITY.md) lists what is protected, what is not, and the known limits.

## Documentation

| Guide | What is in it |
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

NexSend is at version `0.1.0`. Android (8.0 and later), Windows and Linux are supported, along with the command-line tool. There is no macOS or iOS app.

Checks run on every change:

```bash
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets
npm --prefix apps/desktop test
cd apps/android && ./gradlew testDebugUnitTest
```

## Contributing

Bug reports and pull requests are welcome. Before you open one, run the checks above; [Building from source](docs/BUILDING.md) explains how to set up each toolchain. Behaviour that touches discovery, pairing or transfer belongs in `nexsend-core`, with a test beside it, so that every app gets the same fix.

## License

[MIT](LICENSE)
