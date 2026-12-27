# Privacy and security

What NexSend protects, how, and where the protection ends. The limits are stated as plainly as the strengths.

**Contents**

- [Privacy in plain language](#privacy-in-plain-language)
- [What is protected, and against whom](#what-is-protected-and-against-whom)
- [How NexSend-to-NexSend transfers are secured](#how-nexsend-to-nexsend-transfers-are-secured)
- [Trust levels and what they unlock](#trust-levels-and-what-they-unlock)
- [Web Share](#web-share)
- [Relay](#relay)
- [LocalSend, PairDrop and Quick Share](#localsend-pairdrop-and-quick-share)
- [Visibility is not anonymity](#visibility-is-not-anonymity)
- [Data at rest](#data-at-rest)
- [Android permissions](#android-permissions)
- [Known limits](#known-limits)
- [Reporting a vulnerability](#reporting-a-vulnerability)

---

## Privacy in plain language

- **No account.** NexSend never asks for an email address, a phone number or a sign-in.
- **No telemetry.** There are no analytics, advertising or crash-reporting components.
- **Local by default.** With default settings, NexSend talks only to devices on your local network or hotspot.
- **Two opt-in features reach beyond the local network**, and both are off until you turn them on:
  - **PairDrop compatibility** connects to a PairDrop signalling server (`https://pairdrop.net` unless you set another).
  - **The relay** connects to a relay server whose address you enter.
- **Private mode** keeps no transfer history.

## What is protected, and against whom

| Situation | Protected? |
| :-- | :-- |
| Someone on the same Wi-Fi records a NexSend-to-NexSend transfer | **Yes.** Content and file names are encrypted. The amount of data is visible |
| Someone on the network alters data in transit | **Yes.** Every frame is authenticated and every file is hashed |
| Someone inserts themselves between two devices meeting for the first time | **Yes, if you compare the verification code.** The codes will differ |
| A device pretends to be one you already trust | **Yes.** Its key will not match the one saved |
| A sender tries to write outside your download folder | **Yes.** Such paths are rejected |
| Someone on the same Wi-Fi watches a **Web Share** download | **No.** Web Share is plain HTTP |
| The operator of a **relay** you use | Sees who talks to whom, when and how much; **not** the content |
| Malware or another user account on your own device | **No.** Out of scope |
| A received file that is itself harmful | **No.** NexSend warns about executable types; it does not scan files |

## How NexSend-to-NexSend transfers are secured

| Layer | Mechanism |
| :-- | :-- |
| **Identity** | One Ed25519 key pair per device, created from the operating system's random source. The device ID is the first 64 bits of SHA-256 of the public key |
| **Key pinning** | The first key seen for a device ID is remembered. A different key later is refused with a security alert |
| **Key exchange** | Ephemeral X25519. Each side signs its profile and ephemeral key (`NEXSEND-KX-V2`). The initiator commits to its message before seeing the responder's and reveals it afterwards |
| **Session keys** | BLAKE3 key derivation over the shared secret, both ephemeral keys and both handshake messages; one key per direction |
| **Encryption** | ChaCha20-Poly1305 on every frame; the frame length is authenticated; counter nonces per direction |
| **Verification code** | Six digits and four emoji from SHA-256 of both public keys and the session. Required until a device is trusted, unless you turn first-contact verification off in settings |
| **Integrity** | BLAKE3 of each chunk and of each complete file before it is moved into place |
| **Discovery** | Beacons are signed, must be fresh (±120 s) and newer than the last from the same device |
| **Path safety** | Traversal, absolute paths, reserved names, over-long or over-deep paths and symbolic links in the save folder are rejected |
| **File-type warning** | Types that can run or install (`.exe`, `.msi`, `.bat`, `.ps1`, `.js`, `.jar`, `.apk`, `.sh`, `.deb`, `.dmg` and others) are flagged before you accept |
| **Limits** | Frame sizes, decompressed chunk size and offer sizes are bounded |

This is a purpose-built protocol over TCP. It is not TLS and has not been independently audited. The exact construction is in [Architecture](ARCHITECTURE.md#connecting-and-verifying).

### Why compare the code

Encryption alone does not tell you *who* you are encrypted to. The first time two devices meet, an attacker on the network could sit between them and hold a separate encrypted session with each. The verification code is derived from both real keys, so with an attacker in the middle the two screens show different codes. The commit-then-reveal step in the handshake stops the attacker from trying many keys until the codes happen to agree.

Six digits and four emoji together are about 40 bits. Compare all of it.

## Trust levels and what they unlock

| Level | Auto-accept (*Trusted* setting) | Auto-accept (*All* setting) | Folder sync sees existing files | Relay and queued sends | Clipboard sync |
| :-- | :-- | :-- | :-- | :-- | :-- |
| Unknown | Only if a favorite, up to the size limit | Up to the size limit | No | No | No |
| Trusted | Up to the size limit | Up to the size limit | Yes | Yes | No |
| My Device | No size limit | Up to the size limit | Yes | Yes | Yes, if both sides enable it |
| Blocked | Refused | Refused | Refused | Refused | Refused |

Auto-accept is **off** by default. Choosing *Always accept* (or *Always Trust*) on an incoming transfer marks the sender as Trusted.

> [!WARNING]
> Auto-accept set to *All* saves files from any device that can reach yours, including unverified LocalSend and Quick Share senders, without asking. Use it only on a network where you trust every device.

## Web Share

Web Share serves a page over **HTTP, without TLS**, to browsers on your local network.

What protects it:

- **Approval.** By default each new browser needs your approval, and so does each upload.
- **PIN.** Optional, 4 to 32 characters. After five wrong attempts from one address within a minute, further tries are refused.
- **Sessions.** An `HttpOnly`, `SameSite=Lax` cookie tied to the visitor's address and the PIN, valid for up to two hours.
- **Request checks.** Requests with an unexpected `Host` header are refused, which defeats DNS-rebinding from a malicious website. State-changing requests must come from the page itself.
- **Limits.** Uploads up to 8 GiB per file and 4096 files per batch; a capped number of live-update connections.
- **Stopping.** Stopping the share cuts transfers in progress and changes the link.

What does not:

- **The traffic is not encrypted.** Anyone who can capture packets on the network can read downloads, uploads, notes and the PIN.
- **The `/s/<slug>` link is not a password.** It locates the page and can expire, but the plain address serves the same page. Access is controlled by approval and the PIN.
- The page contains an optional mode that encrypts in the browser with a key in the link's `#fragment` (AES-256-GCM). Browsers only allow that on HTTPS or `localhost`, so it does not work for a page opened by LAN address, and the apps do not create such links. Treat Web Share as unencrypted.

**Use Web Share for convenience on networks you trust. Use a NexSend-to-NexSend transfer for anything confidential.**

## Relay

A relay joins two of your devices that cannot reach each other directly. The handshake and the encrypted transfer run end to end through it.

| A relay operator can see | A relay operator cannot see |
| :-- | :-- |
| The IP addresses of both devices | File contents |
| When they connect and how much data flows | File names |
| An identifier derived from each device ID, and which device asks for which | Notes and clipboard text |
| **Each device's name, device ID and public key**, because the key exchange messages that start a connection are not encrypted | Session keys |

Other points:

- Devices use a relay only for peers they hold as Trusted or My Device.
- The server does not authenticate its users; anyone who can reach it can use it as a rendezvous point. It enforces connection and rate limits.
- Run your own (`nexsend-cli serve-relay`) on a machine you control. The address is a host name or an IP address, with an optional port (`53325` if omitted). A host name is looked up with the DNS server of the network the device is on.

## LocalSend, PairDrop and Quick Share

These adapters speak other projects' protocols, with those protocols' security properties. NexSend's verification code and encryption do not apply to them.

**LocalSend** (on by default, port `53317`, local network only)

- A sender that connects over HTTPS with a client certificate is identified by that certificate's fingerprint.
- A sender that uses plain HTTP, or presents no certificate, is **unverified**: its name is only a claim. NexSend treats it as Unknown, so it cannot inherit trust, but it can still offer you files.
- You can require a PIN for incoming LocalSend transfers; three wrong attempts from an address are then refused.

**PairDrop** (off by default)

- Contacts the signalling server to find peers, and its STUN servers to establish a connection. When the server can be reached over both IPv4 and IPv6, NexSend connects over both, so the server sees both addresses.
- Files normally go device to device over an encrypted WebRTC data channel.
- If the other side has no WebRTC and the server allows the WebSocket fallback, **file data passes through the server**.

**Quick Share** (on by default, local network only)

- The connection is encrypted, but nothing proves who is at the other end. NexSend treats every Quick Share device as Unknown, and its name is only a claim. **Compare the four-digit code** both devices show before you accept.
- While it is on and your visibility is *Everyone*, the device announces its name to every Quick Share device on the network. In the other modes it does not announce itself and accepts no connections.
- The QR code for a phone is valid for 10 minutes. Anyone on your network who scans it can show themselves to you as the phone, so do not post it.

Turn off whichever you do not use.

## Visibility is not anonymity

Visibility modes control whether a device *announces* itself.

- **Hidden** sends no periodic beacons and answers only a probe that contains the hash of its current pairing code.
- **Contacts** sends its identity only to trusted devices, and finds them with tags that only the right contact can recognise.

But:

- In both modes, when the device **scans** for others or probes a pairing code, that probe carries its signed profile.
- In Contacts mode, **LocalSend compatibility**, if on, still announces the device to LocalSend clients. Hidden mode stops it.
- In Contacts mode, the Android **Bluetooth beacon** (on by default) broadcasts the device ID, the device type and its current pairing code to anyone in radio range. Hidden mode switches the beacon off.
- In Everyone mode, the pairing code travels in every network beacon. The code helps devices find each other; it is **not a secret** and does not replace comparing the verification code.

For the least exposure, use Hidden. To stay reachable by your contacts with less exposure, use Contacts and turn off LocalSend compatibility and the Bluetooth beacon.

## Data at rest

| Data | Protection |
| :-- | :-- |
| Identity key, Windows desktop app | Sealed with Windows data protection (DPAPI) for your user account, in `nexsend-identity.dpapi`. If Windows refuses to seal it, the key stays in `nexsend-state.json` |
| Identity key, Linux | In `nexsend-state.json`, readable only by its owner (file `0600`, folder `0700`) |
| Identity key, Android | In the app's private storage |
| Identity key, CLI on Windows | In `nexsend-state.json` with the folder's normal permissions |
| Settings, PINs, trusted devices, history | In `nexsend-state.json`, not encrypted |
| Received files | Ordinary files in your download folder |
| **Safe Vault**, desktop | Files encrypted with ChaCha20-Poly1305 in 64 KiB chunks. A random vault key is wrapped by a key derived from the passcode with Argon2id (64 MiB, 3 passes). File names are hidden in an encrypted index. Wrong passcodes are delayed: 2 s after the third, doubling to 32 s, then 60 s each, across restarts |
| **Safe Vault**, Android | Files are encrypted by the same engine code; the key is derived from the PIN with PBKDF2-HMAC-SHA256 (600,000 rounds) |

A vault protects files from someone who has the device but not the passcode. It cannot protect against a weak passcode, and **there is no recovery** if the passcode is forgotten.

Anyone who can read `nexsend-state.json` can impersonate the device to those who trust it. Disk encryption and a locked user account are the real protection for data at rest.

## Android permissions

| Permission | Why |
| :-- | :-- |
| Internet, network and Wi-Fi state, multicast | Finding devices and transferring on the local network |
| Nearby Wi-Fi devices; Location on Android 12 and earlier | Hotspot and Wi-Fi Direct. Declared as never used to derive location |
| Bluetooth advertise, scan, connect | The optional proximity beacon |
| Camera | Scanning QR codes |
| All files access; storage on Android 10 and earlier | The optional list of recent files on the Files page. The list is read on the phone and sent nowhere |
| Photos, videos, audio | Phone Clone |
| Contacts | Phone Clone, only if you include contacts |
| Query all packages | Listing your installed apps so you can send them |
| Install packages | Installing a received APK, after you confirm |
| Foreground service, wake lock | Keeping a transfer or Web Share alive in the background |
| Notifications, vibrate | Requests and progress |

The notification permission is requested at first launch on Android 13 and later. The others are requested when the feature that needs them is first used. The manifest also declares the older storage and Bluetooth permissions that Android 12 and earlier need for the same features.

## Known limits

- **No independent audit.** The protocol and its implementation have been reviewed and tested within the project only.
- **Web Share has no transport encryption** (above).
- **A relay learns device identities** (above).
- **Device IDs are 64 bits.** Enough to tell devices apart; pinning the full public key is what prevents impersonation.
- **Unverified LocalSend and Quick Share senders** can offer files under any name (above).
- **The state file is not encrypted**, and outside the Windows desktop app the identity key is stored in it.
- **Vault strength depends on the passcode.** A new vault needs at least 6 characters.
- **No malware scanning.** A warning is shown for executable types; the decision is yours.
- **Trust is per device, not per person.** Whoever holds an unlocked trusted device can send to you.

## Reporting a vulnerability

Please report security problems privately to the maintainers rather than in a public issue, with the steps to reproduce and the version or commit you tested. Allow time for a fix before publishing details.
