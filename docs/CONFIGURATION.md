# Configuration

Settings, their defaults, the ports NexSend uses, and where it keeps its data.

**Contents**

- [Ports](#ports)
- [Firewall](#firewall)
- [Settings](#settings)
- [Where data is stored](#where-data-is-stored)
- [Files NexSend leaves in your download folder](#files-nexsend-leaves-in-your-download-folder)

---

## Ports

| Port | Protocol | Direction | Purpose | Can be changed |
| :-- | :-- | :-- | :-- | :-- |
| `53318` | UDP | in and out | Discovery: multicast group `224.0.0.167` and per-subnet broadcast | Yes |
| `5353` | UDP | in and out | mDNS, service `_nexsend._tcp.local`, and Quick Share while it is on | No |
| `53319` | TCP | in | Encrypted transfers between NexSend devices | Yes |
| `53320` | TCP | in | Web Share page (HTTP) | Yes |
| `53317` | TCP and UDP | in and out | LocalSend compatibility | No |
| `53321` | TCP | in | Quick Share compatibility, only while it is on. A free port is used if this one is taken | No |
| `53325` | TCP | in | Relay server, only where you run `nexsend-cli serve-relay` | Yes (`--port`) |

If the Web Share port is busy, the apps and `daemon` choose a free one and show it in the link.

Change the discovery, transfer and Web Share ports in **Settings → Advanced → LAN Share & Ports** on desktop (advanced options on) or **Settings → Network and compatibility → Edit Ports & Rebind** on Android. Devices must use the same discovery port to find each other automatically.

## Firewall

Discovery needs UDP `53318`; receiving needs TCP `53319`. Open `53320` if you use Web Share and `53317` for LocalSend. Quick Share needs UDP `5353` and TCP `53321`.

**Windows**: when the firewall keeps other devices out, the app says so on its Home screen. **Allow in firewall** adds the rule after Windows asks for your permission. On networks marked *Public*, which is how Windows marks a phone hotspot, only devices on the same subnet are let in.

To do it by hand (PowerShell as administrator; limits the rules to networks marked *Private*):

```powershell
New-NetFirewallRule -DisplayName "NexSend (TCP)" -Direction Inbound -Protocol TCP `
  -LocalPort 53317,53319,53320,53321 -Action Allow -Profile Private
New-NetFirewallRule -DisplayName "NexSend (UDP)" -Direction Inbound -Protocol UDP `
  -LocalPort 53317,53318,5353 -Action Allow -Profile Private
```

The desktop app can also show its own command: **Settings → Advanced → LAN Share & Ports → Copy Firewall Cmd**. The context-menu installer also accepts `-ConfigureFirewall`.

**Linux** (ufw)

```bash
sudo ufw allow 53319/tcp
sudo ufw allow 53320/tcp
sudo ufw allow 53321/tcp
sudo ufw allow 53317
sudo ufw allow 53318/udp
sudo ufw allow 5353/udp
```

**Android** needs no firewall changes.

> [!TIP]
> Guest and public Wi-Fi networks often block devices from talking to each other ("client isolation"). No firewall rule on your device fixes that; use a hotspot or another network.

## Settings

Settings live in the engine and are the same on every platform, although each app shows only the ones that make sense there. The names below are the fields in `nexsend-state.json` and in `nexsend-cli snapshot`. The source of truth is `AppSettings` in [`crates/nexsend-core/src/settings.rs`](../crates/nexsend-core/src/settings.rs).

### Identity and visibility

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `device_name` | `NexSend Device` (the CLI uses the computer name) | The name other devices see |
| `visibility_mode` | `Everyone` | `Everyone`, `ContactsOnly` or `Hidden` |
| `require_sas_verification_on_first_connect` | `true` | Ask to compare the verification code with any device that is not yet trusted |

### Receiving

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `quick_save_mode` | `Off` | Auto-accept: `Off`, `Favorites` (your devices, trusted devices and favorites) or `On` (everyone) |
| `auto_accept_max_size_mb` | `2048` | Largest transfer that is auto-accepted. With auto-accept set to *Trusted*, your own devices are not limited; with *All*, every sender is |
| `conflict_resolution_policy` | `Rename` | When a file already exists: `Rename`, `Overwrite` or `SkipIdentical` |
| `save_rules.default_download_dir` | Desktop: the system Downloads folder. CLI: `Downloads/NexSend` | Where received files go |
| `save_rules.route_images_to_pictures` and the matching rules for videos, documents and audio | `false` | Sort received files into sub-folders by type |
| `save_rules.create_per_sender_subfolder` | `false` | One sub-folder per sending device |
| `save_to_gallery` | `true` | Android: put pictures, videos and audio into the media folders |

### Network

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `discovery_port` | `53318` | UDP discovery port |
| `transfer_port` | `53319` | TCP transfer port |
| `multicast_address` | `224.0.0.167` | Discovery multicast group |
| `ignore_virtual_vpn_interfaces` | `true` | Skip VPN, container and virtual adapters during an active scan. Announcements always skip them |
| `speed_boost_enabled` | `true` | Use large chunks (1 MiB on a LAN). Off uses 64 KiB chunks. The CLI always sends 256 KiB chunks |
| `max_upload_bytes_per_sec`, `max_download_bytes_per_sec` | `0` | Speed limits. `0` means unlimited |

### Web Share

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `browser_share_auto_start` | `true` | Start the Web Share server with the app |
| `browser_share_port` | `53320` | HTTP port |
| `browser_share_pin` | none | PIN of 4 to 32 characters |
| `browser_share_require_visitor_approval` | `true` | Approve each browser the first time it opens the page |
| `browser_share_require_upload_approval` | `true` | Approve each upload |
| `large_file_link_expiry` | `24h` | Link lifetime: `1h`, `24h`, `7d`, `one-time` or `unlimited` |

### Compatibility, relay and clipboard

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `enable_localsend_compat` | `true` | Talk to LocalSend devices on port `53317` |
| `localsend_pin` | none | PIN that LocalSend devices must supply to send to you |
| `enable_pairdrop_compat` | `false` | Talk to PairDrop. **Connects to the signalling server below** |
| `pairdrop_server_url` | `https://pairdrop.net` | PairDrop server to use |
| `enable_quickshare_compat` | `true` | Talk to Quick Share on Android phones |
| `enable_internet_relay_opt_in` | `false` | Use a relay for paired devices on other networks |
| `relay_server_url` | empty | Relay address: a host name or IP address with an optional port (`53325` if omitted), such as `relay.example.com:53325` |
| `enable_clipboard_sync` | `false` | Share copied text with your own devices. Both sides must turn it on and mark each other as My Device |

### Privacy, appearance and desktop behaviour

| Setting | Default | Meaning |
| :-- | :-- | :-- |
| `privacy_no_history_mode` | `false` | Keep no transfer history |
| `enable_notifications` | `true` | Show notifications for requests and finished transfers |
| `enable_sound_and_haptics` | `true` | Android: sounds and vibration |
| `theme` | `System` | Mode: `Light`, `Dark` or `System` (shown as *Auto*) |
| `ui_skin` | `paper` | Surface palette: `paper`, `mist`, `sage`, `snow` |
| `ui_accent` | `claret` | Accent: `claret`, `ochre`, `pine`, `azure`, `iris`, `mulberry`, or `dynamic` (Android 12 and later) |
| `close_to_tray` | `true` | Desktop: closing the window keeps NexSend running in the tray |
| `launch_minimized` | `false` | Desktop: start hidden in the tray |

> [!NOTE]
> `encryption_enabled` and `secure_share_aes256` appear in the state file for compatibility with older versions. They are always `true` and do not select a cipher: NexSend-to-NexSend transfers always use ChaCha20-Poly1305.

Older state files that store `theme` as `Amoled` or `Dynamic` are converted on load to dark mode with the `snow` palette and to the `dynamic` accent.

## Where data is stored

| Platform | Folder |
| :-- | :-- |
| Windows (desktop app and CLI) | `%LOCALAPPDATA%\NexSend` |
| Linux desktop app | `$XDG_DATA_HOME/nexsend`, else `~/.local/share/nexsend` |
| Linux CLI | `$XDG_DATA_HOME/nexsend`, else `~/.nexsend` |
| Android | The app's private storage |

| File | Contents |
| :-- | :-- |
| `nexsend-state.json` | Identity key, settings (including PINs), known and trusted devices, transfer history, queued sends. On Linux the file is readable only by its owner (`0600`) |
| `nexsend-identity.dpapi` | Windows desktop app only: the identity key, sealed with Windows data protection for your user account. The state file then holds a placeholder instead of the key |
| `vault/` | Desktop Safe Vault: `keyslot.json`, `config.json` (format and lockout state), the encrypted index `index.nxvault`, and one `<uuid>.nxvault` per file |
| `trash/` | Desktop: items removed when the system Recycle Bin or Trash is unavailable |
| `nexsend-ipc.lock` | Desktop: lets a second launch hand its files to the running app |

Back up `nexsend-state.json` (and `nexsend-identity.dpapi` on Windows) to keep a device's identity and its trusted devices. Deleting them makes the device appear as a new one to everybody. On Windows the sealed identity can only be opened by the same Windows user account on the same machine, so a copy restored elsewhere starts with a new identity.

The desktop app also remembers four display choices in the window's own storage: whether advanced options are shown, reduced motion, and the mode and palette used for the very first paint.

## Files NexSend leaves in your download folder

| Pattern | What it is |
| :-- | :-- |
| `<name>.nexsend.<id>.part` | A file still being received |
| `<id>.nexsend.resume.json` | Which chunks of an interrupted transfer have arrived |

Both are removed when the transfer completes. Leftovers from abandoned transfers are cleaned up automatically after a while, and the desktop app has **Clean Temp** in Files and **Clean Incomplete / Temp Files** in Settings.
