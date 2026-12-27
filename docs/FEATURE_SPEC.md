# Feature reference

What NexSend does and where. Everything listed here is implemented in version `0.1.1`; a short list of what is not is at the end.

**Legend:** ● available · ◐ available with advanced options on, or in part · — not available

**Contents**

- [Finding and pairing devices](#finding-and-pairing-devices)
- [Sending](#sending)
- [Receiving](#receiving)
- [Transfers](#transfers)
- [Sharing with a browser](#sharing-with-a-browser)
- [Reach beyond one network](#reach-beyond-one-network)
- [Working with other apps](#working-with-other-apps)
- [Privacy and safety](#privacy-and-safety)
- [Files and storage](#files-and-storage)
- [Platform integration](#platform-integration)
- [Appearance](#appearance)
- [Not available](#not-available)

---

## Finding and pairing devices

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Automatic discovery on the local network | ● | ● | ● | Signed UDP beacons and mDNS. VPN and virtual adapters are ignored by default |
| Visibility: Everyone nearby, Paired devices only, Hidden | ● | ● | — | Hidden devices answer only their own pairing code |
| Visible to everyone for 10 minutes | ● | ● | — | Can be changed or ended at any time. Returns to the earlier mode, or to paired devices only if that was Everyone |
| Pair by QR code | ● | ● | ◐ | Scan with the camera or from an image. The CLI accepts the link text as a target |
| Pair by 6-digit code | ● | ● | ● | |
| Connect by address | ● | ● | ● | A handshake with the address fetches and pins the device's real identity |
| Favorites | ● | ● | — | |

## Sending

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Files | ● | ● | ● | |
| Folders with their structure, empty directories and file times | ● | ● | ● | |
| Text and links | ● | ● | ● | |
| Photos and videos from the gallery | ● | — | — | |
| Installed apps (APK) | ● | — | — | |
| Clipboard contents | ● | ● | — | Desktop: paste files, screenshots or text with Ctrl+V |
| Drag and drop | — | ● | — | |
| Staging queue: collect first, choose the device later | ● | ● | — | Sent files leave it; after a failure they come back |
| Several recipients at once | ◐ | ◐ | — | Android through a room; desktop through *Send Mode → Multiple Devices* |
| Hold a send until the device is online | ● | ● | — | For trusted devices |
| Incremental folder sync | ● | ◐ | ● | One-way; sends new and changed files only when the receiver trusts the sender |

## Receiving

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Review before saving | ● | ● | ● | |
| Choose which files to keep | ● | ● | — | |
| Choose the folder for one transfer | ● | ● | ● | |
| Auto-accept: off, trusted, all | ● | ● | ◐ | CLI: `--yes` |
| Size limit on auto-accept | ● | ● | ● | Fixed at 2 GB; there is no control for it in the apps |
| Warning for executable and installable files | ● | ● | — | |
| Existing files: rename, overwrite, skip identical | ● | ● | ◐ | The CLI follows the saved setting (rename by default) and has no flag for it |
| Sort into folders by type | ● | ● | — | Android routes media to the gallery folders |
| Sort into folders by sender | — | ● | — | |
| Install a received APK or split APK | ● | — | — | |

## Transfers

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| End-to-end encryption and integrity checks | ● | ● | ● | Always on between NexSend devices |
| Verification code on first contact | ● | ● | ● | Six digits and four emoji |
| Resume after interruption | ● | ● | ● | |
| Pause, resume, cancel | ● | ● | — | Pause and resume per transfer and per file; cancel per transfer |
| Retry | ● | ● | — | |
| Live speed and time left | ● | ● | ● | |
| Per-chunk compression | ● | ● | ● | Applied where it helps |
| Speed limits | ● | ◐ | — | |
| Transfer history | ● | ● | — | The newest 200 transfers. Desktop adds filters and search |
| Private mode: keep no history | ● | — | — | |
| Notifications | ● | ● | — | |

## Sharing with a browser

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Host the Web Share page | ● | ● | ● | `serve-web`, or as part of `daemon` |
| Visitors download files, folders (ZIP) or everything | ● | ● | ● | |
| Visitors upload files and send notes | ● | ● | ● | |
| PIN | ● | ● | ● | |
| Approve each new browser | ● | ● | ● | On by default |
| Approve each upload | ● | ● | ● | On by default |
| Link expiry, including one-time | ● | ● | — | |
| QR code for the link | ● | ● | ● | |

## Reach beyond one network

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Local-only hotspot | ● | — | — | |
| Wi-Fi Direct | ● | — | — | |
| Bluetooth beacon to wake nearby devices | ● | — | — | Files still travel over Wi-Fi |
| Use a relay for paired devices | ● | ◐ | — | Off by default |
| Host a relay | — | — | ● | `serve-relay` |
| Group room on the local network | ● | ◐ | — | |

## Working with other apps

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| LocalSend v2 | ● | ● | ◐ | On by default. CLI: in `daemon` |
| PairDrop | ● | ◐ | — | Off by default; uses a server on the internet |
| Quick Share | ● | ● | ◐ | On by default; same network only. CLI: in `daemon`, when on in the saved settings |
| Clipboard sync between your own devices | ● | ◐ | — | Off by default; text only |

## Privacy and safety

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Trust, My Device, block | ● | ● | ◐ | CLI: trust at the prompt, or `--trust-senders` |
| Key pinning | ● | ● | ● | |
| Safe Vault | ● | ● | — | Passcode-protected encrypted folder |
| Identity key sealed by the operating system | — | ◐ | — | Windows desktop app (DPAPI) |
| Regenerate identity | — | ◐ | — | |
| Diagnostics | ● | ◐ | ● | |

## Files and storage

| Feature | Android | Desktop | CLI | Notes |
| :-- | :-: | :-: | :-: | :-- |
| Browse received files by type | ● | ● | — | |
| Storage overview | ● | ● | — | |
| Trash | ● | ● | — | Desktop uses the system Recycle Bin or Trash |
| Clean up incomplete files | — | ● | — | Stale partial files are also removed automatically everywhere |
| Phone Clone: contacts, media, documents, apps | ● | — | — | |

## Platform integration

| Feature | Android | Desktop | CLI |
| :-- | :-: | :-: | :-: |
| System share sheet and Direct Share targets | ● | — | — |
| Quick Settings tile | ● | — | — |
| Background service with notification controls | ● | — | — |
| Tray icon, close to tray | — | ● | — |
| "Send with NexSend" in the file manager | — | ● | — |
| Keyboard shortcuts | — | ● | — |
| JSON output for scripts | — | — | ● |

## Appearance

| Feature | Android | Desktop |
| :-- | :-: | :-: |
| Light, dark, automatic | ● | ● |
| Four surface palettes | ● | ● |
| Six accents | ● | ● |
| Accent from system colors | ● (Android 12+) | — |
| Reduce motion | ● | ● |

## Not available

- macOS, iOS and iPadOS apps.
- Encrypted (HTTPS) Web Share.
- Two-way folder sync, or deleting files on the receiver during sync.
- Transfers over Bluetooth.
- Languages other than English.
