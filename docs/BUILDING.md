# Building from source

How to set up each toolchain, build, test and package NexSend.

**Contents**

- [What you need](#what-you-need)
- [Rust workspace and CLI](#rust-workspace-and-cli)
- [Desktop app](#desktop-app)
- [Android app](#android-app)
- [Checks before a pull request](#checks-before-a-pull-request)
- [Continuous integration](#continuous-integration)
- [Common problems](#common-problems)

---

## What you need

| To build | Install |
| :-- | :-- |
| Anything | [Rust](https://rustup.rs) (stable) |
| Desktop app | Node.js 20 with npm; on Linux the WebKitGTK packages below; on Windows the Microsoft C++ build tools and WebView2 (part of Windows 11) |
| Android app | JDK 17, the Android SDK (platform 35), the Android NDK, and preferably `cargo-ndk` |

**Linux packages for the desktop app** (Debian and Ubuntu names):

```bash
sudo apt-get install -y libwebkit2gtk-4.1-dev libgtk-3-dev librsvg2-dev \
  libayatana-appindicator3-dev libssl-dev patchelf
```

**Rust pieces for Android:**

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk
```

## Rust workspace and CLI

The workspace has four crates: `nexsend-core`, `nexsend-ffi`, `nexsend-cli` and the desktop shell `apps/desktop/src-tauri`.

```bash
cargo test --workspace --all-targets
cargo clippy --workspace --all-targets -- -D warnings

# The command-line tool
cargo build --release -p nexsend-cli        # target/release/nexsend-cli
cargo run -p nexsend-cli -- demo            # self-test on this machine
```

> [!NOTE]
> `cargo test --workspace` and `cargo clippy --workspace` compile the desktop shell, which embeds the built web interface. Build it once first: `npm --prefix apps/desktop ci && npm --prefix apps/desktop run build`.

Check dependencies with [`cargo audit`](https://crates.io/crates/cargo-audit). The configuration in `.cargo/audit.toml` ignores no advisory. CI does not run it; run it yourself before a release.

## Desktop app

```bash
cd apps/desktop
npm ci

npm run tauri dev        # run with live reload
npm test                 # interface tests
npx tsc --noEmit         # type check
npm run build            # production web bundle into dist/

cargo test -p nexsend-desktop     # tests of the Rust shell (run from anywhere in the repo)
```

### Installers

```bash
npm run tauri build                       # every bundle the platform supports
npm run tauri build -- --bundles nsis     # Windows: one setup .exe
npm run tauri build -- --bundles deb      # Linux: a .deb
```

Bundles are written under `target/release/bundle/` at the repository root:

| Platform | Bundle | Path |
| :-- | :-- | :-- |
| Windows | NSIS installer | `target/release/bundle/nsis/NexSend_<version>_x64-setup.exe` |
| Windows | MSI | `target/release/bundle/msi/` |
| Linux | `.deb`, `.rpm`, AppImage | `target/release/bundle/deb/`, `rpm/`, `appimage/` |

The installers are not code-signed. Windows SmartScreen warns about an unsigned installer the first time it runs.

## Android app

The Gradle build compiles the Rust engine for Android and packages it with the app, so a plain build needs Rust and the NDK. It uses `cargo ndk` when that is installed and otherwise calls `cargo build` with the NDK's compiler as the linker.

Point Gradle at the SDK with `apps/android/local.properties`:

```properties
sdk.dir=/path/to/Android/Sdk
```

The NDK is found under `sdk.dir/ndk`, or through `ANDROID_NDK_HOME`, `ANDROID_NDK_ROOT` or `ndk.dir`.

```bash
cd apps/android

./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # unit tests
```

### Build switches

| Switch | Effect |
| :-- | :-- |
| `-PnexsendAbi=arm64-v8a` | Build only the listed ABIs (comma-separated). The default is all three: `arm64-v8a`, `armeabi-v7a`, `x86_64` |
| `-PskipRustBuild=true` | Do not compile Rust; use the libraries already in `app/src/main/jniLibs`. Fails if one is missing |
| `-PallowUnsignedOrDebugRelease=true` | Let a release build proceed without a release keystore by signing with the debug key. For local testing only |

### Signed release build

Create `apps/android/keystore.properties` (it is ignored by git, as are `*.jks` and `*.keystore`):

```properties
storeFile=release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

`storeFile` is relative to `apps/android`. Then:

```bash
./gradlew -PnexsendAbi=arm64-v8a assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Without the keystore, a release build stops with an error rather than producing an unsigned APK.

Verify the result:

```bash
$ANDROID_HOME/build-tools/<version>/apksigner verify --verbose --print-certs \
  app/build/outputs/apk/release/app-release.apk
```

> [!CAUTION]
> Keep the release keystore and its passwords safe and out of the repository. Android only installs an update over an existing app when both are signed with the same key.

### Screen gallery

The unit tests include a gallery that renders every screen on the JVM, without a device, and reports text that is cut off or overlaps.

```bash
./gradlew testDebugUnitTest -Pgallery=all
# app/build/gallery/*.png and app/build/gallery/overflow_report.txt
```

| Switch | Example | Meaning |
| :-- | :-- | :-- |
| `-Pgallery=` | `all`, `home,settings` | Which screens to render |
| `-Pgallery.width=` | `320,360,412` | Screen widths in dp |
| `-Pgallery.theme=` | `light,dark` | Modes |
| `-Pgallery.font=` | `1.0,1.3` | Font scales |
| `-Pgallery.skin=`, `-Pgallery.accent=` | `mist`, `azure` | Surface palette and accent |
| `-Pgallery.matrix=` | `default`, `full`, `smoke` | Preset combinations |

Use it after any interface change, at the narrowest width and the largest font scale.

## Checks before a pull request

```bash
# Rust
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace --all-targets

# Desktop
npm --prefix apps/desktop test
npm --prefix apps/desktop run build

# Android
cd apps/android && ./gradlew testDebugUnitTest
```

Guidelines:

- Behaviour belongs in `nexsend-core`, with a test in the same crate. The apps stay thin.
- A bug fix comes with a test that fails without it.
- New settings go in `AppSettings` with `#[serde(default)]`, so older state files still load.
- Interface colors come from the theme. Do not hard-code a palette or accent value: users can change both.

## Continuous integration

`.github/workflows/ci.yml` runs on pushes to `main` and on every pull request. It only checks the code. Installers are built and signed by hand, as described above.

| Job | Runs on | Steps |
| :-- | :-- | :-- |
| Rust | Ubuntu and Windows | `cargo clippy -D warnings` and `cargo test` for the whole workspace, and a start of the command-line tool |
| Desktop interface | Ubuntu | `tsc --noEmit` and `npm test` |
| Android | Ubuntu | Unit tests and lint, without the Rust library |

The Rust version is fixed in the workflow (`RUST_VERSION`). When you raise it, fix the new lints in the same change. Code that is compiled only for Android is not covered, so build the APK after changing it. Dependabot proposes updates of the actions once a month.

## Common problems

**`cargo test` fails in `nexsend-desktop` with a missing `dist` folder**<br>
Build the web interface first: `npm --prefix apps/desktop run build`.

**`Android NDK not found`**<br>
Install an NDK from the SDK manager, or set `ANDROID_NDK_HOME`.

**`cargo ndk build failed`, or `cargo build for <target> failed`**<br>
Check that the three Rust Android targets are added, then read the compiler output above the message.

**`Release keystore (keystore.properties) is missing`**<br>
Add the keystore as described above, or pass `-PallowUnsignedOrDebugRelease=true` for a local test build.

**Gradle picks up the wrong Java**<br>
Set `JAVA_HOME` to a JDK 17 before running `./gradlew`.
