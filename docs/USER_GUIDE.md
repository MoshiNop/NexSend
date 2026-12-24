# User guide

How to use NexSend on Android and on the desktop (Windows and Linux). For the command-line tool see the [CLI reference](CLI.md).

**Contents**

- [Ideas you will meet everywhere](#ideas-you-will-meet-everywhere)
- [Desktop app](#desktop-app)
- [Android app](#android-app)
- [Web Share: sharing with a browser](#web-share-sharing-with-a-browser)
- [Sending to LocalSend and PairDrop](#sending-to-localsend-and-pairdrop)
- [Troubleshooting](#troubleshooting)

---

## Ideas you will meet everywhere

### Devices and trust

Every device has a name you choose and a permanent identity key. NexSend remembers the key of each device you meet and sorts devices into four groups:

| Group | Meaning | What it changes |
| :-- | :-- | :-- |
| **Unknown** | A device you have not confirmed | You are asked to compare a verification code before the first transfer |
| **Trusted** | A device you confirmed and chose to trust | No code prompt; eligible for auto-accept, folder sync, the relay and queued sends |
| **My Device** | One of your own devices | Everything Trusted allows, plus clipboard sync, and no size limit when auto-accept is set to *Trusted* |
| **Blocked** | A device you never want to hear from | Its connections are refused and it is hidden from discovery |

A device can also be a **favorite** (the star). That only affects sorting and one auto-accept setting; it is not a trust level.

### The verification code

The first time two devices connect, both show the same **6-digit code and four emoji**. Compare them, by eye or by voice. If they match, nobody is sitting between the two devices.

- **Confirm Once** (Android: **Once**) lets this transfer through and asks again next time.
- **Confirm & Trust Device** (Android: **Trust**) remembers the device, so you are not asked again.
- **Mismatch** cancels. Do not continue if the codes differ.

### Visibility

| Mode | Who can find you |
| :-- | :-- |
| **Everyone** | Any NexSend device on the network |
| **Contacts** (also shown as *Trusted Only*) | Devices you already trust |
| **Hidden** | Nobody. Someone can still reach you with your QR code or pairing code |

*Visible to everyone for 10 minutes* opens the device up briefly and then falls back to Contacts.

### Auto-accept (Quick Save)

| Setting | What is accepted without asking |
| :-- | :-- |
| **Off** / *Ask First* (default) | Nothing |
| **Trusted** / *Trusted Favorites* | Your own devices at any size; trusted devices and favorites up to the size limit |
| **All** / *All Nearby* | Everyone, up to the size limit |

The size limit is 2 GB by default. Choosing **Always Trust** (Android: **Always Accept from** the device) on an incoming transfer also marks that sender as trusted.

### Ways to connect two devices

1. **Automatically.** Both on the same network, both visible: they appear on each other's Home screen.
2. **QR code.** One device shows its QR, the other scans it.
3. **Pairing code.** Type the other device's 6-digit code. This works even when it is Hidden.
4. **Address.** Type its `IP:port` (the transfer port is `53319`).

---

## Desktop app

### Layout

The sidebar has five sections: **Home**, **Files**, **Transfers & History**, **Connect** and **Settings**, with a **Send Files** button above them and your device card below. The header holds a status line, a search box (*Search devices, files and history*), **Scan** and **Pair QR**.

| Shortcut | Action |
| :-- | :-- |
| <kbd>Ctrl</kbd>+<kbd>1</kbd> … <kbd>5</kbd> | Switch section |
| <kbd>Ctrl</kbd>+<kbd>K</kbd> | Search |
| <kbd>Ctrl</kbd>+<kbd>O</kbd> | Choose files |
| <kbd>Ctrl</kbd>+<kbd>R</kbd> | Scan the network |
| <kbd>Ctrl</kbd>+<kbd>V</kbd> | Paste files, a screenshot or text to send |
| <kbd>Esc</kbd> | Close a dialog (approval dialogs need an answer) |

### Sending

1. Add what you want to send. Any of these works:
   - **Select Files to Send**, **Add Folder** or **Send Text / Link** on Home
   - drag files or folders onto the window
   - paste with <kbd>Ctrl</kbd>+<kbd>V</kbd>: copied files and screenshots are queued, copied text opens the note dialog
2. Pick a device under **Nearby devices** and choose **Pick & Send** (it reads **Send (N)** once files are queued).

Files dropped onto a device in the nearby list are sent to it at once. Files dropped anywhere else are staged.

Under **This device** on Home:

| Row | What it does |
| :-- | :-- |
| **Receiving** | Makes you visible to everyone for 10 minutes |
| **Visibility** | Steps through *Everyone*, *Trusted Only*, *Hidden* |
| **Auto-Accept** | Steps through *Ask First*, *Trusted Favorites*, *All Nearby* |
| **Instant Pair Code** | Shows or hides your pairing code, or a QR instead |

**Manual / Code** opens a dialog where you enter a pairing code or an `IP:port`. **Web Link** jumps to Web Share.

### Receiving

An incoming transfer opens **Incoming Transfer from *name***. You can:

- untick files you do not want (**Select All** / **Deselect All**)
- change where this transfer is saved (**Change Folder...**)
- choose **Accept**, **Decline**, or **Always Trust**

If any file looks executable or installable, a security warning is shown. Accept only from people you trust.

When the window is in the background, NexSend raises an operating-system notification for incoming requests, verification prompts and finished transfers.

### Transfers & History

- **Active transfers**: progress, speed and time left, with **Pause** / **Resume** per transfer and per file, **Cancel** per transfer, plus **Pause All** / **Resume All**. A failed or cancelled outgoing transfer can be **Retried**.
- **Staged Queue**: what you have added but not yet sent.
- **Transfer History**: filter by *All*, *Completed*, *Failed / Stopped*, *Sent*, *Received*; search by device or file name; **Open**, **Show in Folder**, **Copy Path**, **Delete from history**, and **Clear History**.

### Files

A view of your downloads folder with filters (*Photos*, *Videos*, *Audio*, *Documents*, *Apps*, *Archives*, *Other*), sorting, and actions: **Open**, **Show in Folder**, **Stage to send**, **Move to Vault**, **Move to Trash**. Trash uses the operating system's Recycle Bin or Trash.

#### Safe Vault

An encrypted folder protected by a passcode.

1. **Files → Safe Vault**. Choose a passcode of at least 6 characters and confirm it.
2. **+ Pick File to Lock** encrypts a file into the vault. **The original file is removed.**
3. **Decrypt & Restore** writes a file back to your downloads folder. **Lock Vault** closes it.

> [!WARNING]
> There is no passcode recovery. If you forget the passcode, the files in the vault cannot be decrypted.

After three wrong passcodes the vault makes you wait: 2 seconds, then 4, 8, 16, 32, and 60 seconds for every attempt after that. The wait survives a restart.

### Connect

The **Connect** section is about sharing with a browser; see [Web Share](#web-share-sharing-with-a-browser). Pairing with another NexSend device is in the header: **Pair QR** opens *Peer Pairing QR & Scanner*, where you can show your QR, scan one with the camera or from an image, and copy your pairing link or code.

### Settings

| Group | What you can change |
| :-- | :-- |
| **Appearance** | **Mode** (Light, Dark, Auto), **Theme** (Paper, Mist, Sage, Snow), **Accent** (Claret, Ochre, Pine, Azure, Iris, Mulberry), **Reduce motion** |
| **Downloads folder** | The folder; optional sub-folders for images, videos, documents and audio, or one per sender; what to do with duplicates (*Rename (copy)*, *Overwrite*, *Skip identical*); clean up incomplete files |
| **Paired & blocked devices** | Mark as My Device, trust or untrust, block or unblock |
| **More** | **Show advanced options** |

Your device name is changed from the device card at the bottom of the sidebar.

#### Advanced options

Turning on **Show advanced options** adds:

| Where | What appears |
| :-- | :-- |
| Settings → **Advanced** | **LAN Share & Ports** (ports, multicast address, ignore VPN adapters, a ready-made firewall command, pause listeners) and **Network Diagnostics** |
| Settings → **Speed & bandwidth** | **Speed Boost** and upload/download limits in MB/s |
| Settings → **Identity** | **Regenerate Identity**. Other devices will see you as a new device |
| Settings → **Clipboard, compatibility & relay** | Clipboard sync for My Devices, LocalSend and its PIN, PairDrop, and the relay address |
| Home and Transfers | **Send Mode** (*One Device*, *Multiple Devices*, *Web Link*; on Transfers the same choice reads *Single*, *Multi*, *Web Link*) and **Sync Folder (Delta)** |
| Connect | **Local LAN Group Room** |

A mode you chose while advanced options were on stays visible after you turn them off, so you can always switch it back.

### Tray and window

Closing the window keeps NexSend running in the tray so it can still receive. The tray menu has **Show NexSend** and **Quit NexSend**.

### "Send with NexSend" in the file manager

Optional scripts add a right-click entry:

```powershell
# Windows (per user, no administrator rights needed)
powershell -ExecutionPolicy Bypass -File packaging\windows\install-context-menu.ps1
```

```bash
# Linux (GNOME Files and KDE Dolphin)
bash packaging/linux/setup-linux-host.sh
```

Run either with `-Uninstall` / `--uninstall` to remove it. Files chosen this way are added to the queue; you still pick the recipient.

---

## Android app

### Layout

A floating dock at the bottom has **Home**, **Files**, **Transfer** and **Connect**, with a round **+** in the middle that opens the send sheet. The top bar shows your device name and visibility, a search button, and a button that opens **Settings**.

### Home

- **Send** and **Receive** tiles.
- **Nearby devices** with a radar. Tap a device to send what you have staged, or to start choosing files. **+ Code** opens *Enter Peer Code or IP*.
- **Quick connect**: **Scan QR**, **Web Share**, **Hotspot**, **Code / IP**.
- **Instant pairing code**: **Reveal My Code**, **Enter Peer Code**.
- **Recent transfers**.

### Sending

Tap **+** (or **Send**) and choose **Files**, **Folder**, **Photos**, **Videos**, **Paste from Clipboard**, or write a **Quick text note**. If no device is chosen yet, the items are staged and the Transfer screen offers **Send to *device***, **Scan QR**, **Enter Code** and **Web Link**.

To send installed apps, go to **Files → Pick & stage → Apps**.

You can also share into NexSend from any other app: choose **NexSend** in the system share sheet, or one of the nearby devices offered as a direct target. Files shared this way are sent straight away only to trusted or favorite devices; for anyone else you confirm with **Send** first.

### Receiving

Tap **Receive** to open **Ready to Receive**: your QR, your pairing code, and **Who can find this device** (*Off*, *Contacts*, *Everyone*, or **Visible to Everyone for 10 min**).

An incoming transfer shows ***name* wants to send** with the file list, the save location (**Save to…** changes it for this transfer), and **Decline**, **Accept**, **Always Accept from *name***. A security warning appears when the transfer contains an executable or an Android package.

**Where files go** (Android 10 and later):

| Type | Folder |
| :-- | :-- |
| Pictures | `Pictures/NexSend` |
| Videos | `Movies/NexSend` |
| Audio | `Music/NexSend` |
| Everything else | `Download/NexSend` |

Turn **Media to gallery** off to put everything in `Download/NexSend`, or pick your own folder under **Save location**.

**Installing apps.** A received `.apk` or split `.apks` bundle shows **Install**. The first time, Android asks you to allow NexSend to install unknown apps; then you confirm the installation in the system dialog.

### Transfer

Three tabs: **Active**, **Queue**, **History**.

- **Active**: a progress dial with speed and time left; **Pause** / **Resume**, **Cancel**, **Retry**; per-file progress under **Files in transfer**; **Pause All**, **Cancel All**, **Clear Finished** when several run at once.
- **Queue**: tick or untick staged items, remove them, or **Clear Queue**.
- **History**: **Open**, **Install** or **Retry** an entry; **Clear History**.

### Connect

- **Web Share**: see [below](#web-share-sharing-with-a-browser).
- **Hotspot** and **Room** tiles.
- **Manual connect**: an address or a pairing code.
- **Nearby & connected**: **Send**, **Mark as My Device**, **Trust**, favorite, and a quick text note to send to the device.
- **Saved devices · Offline**: **Queue for later** holds files until that device is reachable again.

### Without a router

**Home → Hotspot** opens *Offline Direct & Hotspot*:

| Option | How to use it |
| :-- | :-- |
| **Local-Only Hotspot** | **Start Local-Only Hotspot**, then have the other device scan the Wi-Fi QR or join with the shown name and key |
| **Wi-Fi Direct** | **Start 5 GHz Wi-Fi Direct**; the group name, key and a QR are shown |
| **BLE Fast Beacon** | A Bluetooth signal that prompts nearby NexSend devices to look for you. Files still travel over Wi-Fi |

### Settings

| Group | What you can change |
| :-- | :-- |
| Identity card | Device name; visibility (*Everyone*, *Contacts*, *Hidden*) |
| **Receiving** | **Save location**, **Media to gallery**, **Quick Save** (*Off*, *Trusted*, *All*), **Duplicate files** (*Rename*, *Overwrite*, *Skip*) |
| **Privacy & security** | **Verify new devices**, **Private mode** (keeps no transfer history), **Clipboard sync** |
| **Trusted & blocked peers** | Trust, block, mark as My Device, or forget a device |
| **Appearance** | **Mode**, **Theme**, **Accent** (with **System colors** on Android 12 and later), **Reduce motion**, **Notifications**, **Sound & haptics** |
| **More** | **Network and compatibility**, **Device migration**, **About NexSend** |

**Network and compatibility** holds the listening ports, upload and download caps, **Speed boost**, **Ignore VPN adapters**, **Background reliability**, the **LocalSend v2**, **PairDrop** and **Relay server** switches, and **Diagnostics**.

**Stop Background Service & Exit** at the bottom shuts NexSend down completely.

### Phone Clone

**Settings → Device migration** copies a phone's content to another device in one go: pick the target, switch on what to include (**Contacts (.vcf)**, **Photos**, **Videos**, **Audio & Music**, **Documents & Downloads**, **Installed Apps**, and the Safe Vault if you use it), then **Stream to *device***. Contacts arrive as a `.vcf` file that you import on the other phone.

### Quick Settings tile and notifications

Add the **NexSend** tile to Quick Settings to switch between *visible to everyone for 10 minutes* and *Hidden* without opening the app.

While NexSend is running it shows an ongoing notification with **Stop**, and during a transfer **Pause** / **Resume** and **Cancel**. Incoming requests can be answered from the notification with **Accept** or **Decline**.

### Permissions

NexSend asks for a permission only when you use the feature that needs it.

| Permission | Asked when |
| :-- | :-- |
| Notifications | The app is open while you are visible to others, sharing or transferring |
| Camera | You open the QR scanner |
| Nearby Wi-Fi devices (or Location on older Android) | You start a hotspot or Wi-Fi Direct |
| Bluetooth | You turn on the BLE Fast Beacon |
| Contacts | You include contacts in Phone Clone |
| Photos, videos, audio | You ask for the recent-media feed or a media library scan. The system pickers need no permission |

---

## Web Share: sharing with a browser

Web Share turns your device into a small web page that anyone on the same network can open. Use it for a device that does not have NexSend.

1. Open **Connect**. Start sharing if it is not already running (**Start Web Server** on desktop, **Start Sharing** on Android).
2. Add files (**+ Share Files to Web** / **Manage Files**).
3. Give the other person the link, or let them scan the QR with their phone camera.

By default **you approve each browser the first time it opens the page**, and **you approve each upload**. An approval can be for one visit or kept for 30 minutes.

| Option | Effect |
| :-- | :-- |
| **PIN** (desktop: *Protect Web Share with PIN*) | Visitors must enter a PIN of 4 to 32 characters. Five wrong tries from one address in a minute locks that address out briefly |
| **Link expiry** (desktop: *Expiry*) | *Unlimited*, *One-Time* (desktop: *One-Time Download*), *1 Hour*, *24 Hours* (default), *7 Days* |
| **Approve first browser open** (desktop: *Require host approval on first webpage open*) | Ask before a new browser sees anything |
| **Approve uploads** (desktop: *Require host approval for browser uploads*) | Ask before a visitor's files are saved |

Visitors can download single files, download a folder or everything as a ZIP, upload files (up to 8 GiB each) and send you a text note.

> [!IMPORTANT]
> Web Share uses plain HTTP. On a network you do not control, such as a café or hotel Wi-Fi, other people could see the files in transit. For anything sensitive, use a NexSend-to-NexSend transfer instead.

---

## Sending to LocalSend and PairDrop

- **LocalSend** devices on the same network appear among your nearby devices automatically. Send to them as you would to any other device. If the LocalSend device requires a PIN you are asked for it. You can require a PIN for LocalSend devices sending to you (desktop: advanced settings; Android: *Network and compatibility*).
- **PairDrop** is off by default because it needs a signalling server on the internet. Turn it on in the same place to exchange files with PairDrop in a browser.

Transfers to and from these apps use their protocols, not NexSend's own encryption or verification code. See [Protocol adapters](PROTOCOL_ADAPTERS.md).

---

## Troubleshooting

**The devices do not see each other**

- Check that both are on the same network, and not on a guest network that isolates clients from each other.
- Check that neither is **Hidden**. Use *Visible to everyone for 10 minutes* on both.
- Allow NexSend through the firewall: UDP `53318` and TCP `53319` at least. See [Configuration](CONFIGURATION.md#firewall).
- A VPN can hide the local network. NexSend ignores VPN adapters by default; try disconnecting the VPN.
- Connect directly instead: enter the other device's pairing code or `IP:port`.
- Run diagnostics: desktop *Settings → Advanced → Network Diagnostics* (advanced options on), Android *Settings → Network and compatibility → Diagnostics*, or `nexsend-cli diagnostics`.

**The verification codes do not match**

Cancel. Make sure you picked the right device, and try again on a network you trust.

**A device I trusted shows up as new**

A device's ID is derived from its identity key. After a reinstall, a reset or **Regenerate Identity** it has a new key and therefore a new ID, so it appears as an unknown device. Compare the verification code and trust it again; you can forget the old entry.

**"Security alert: Identity public key mismatch"**

A device presented a key that differs from the one saved under the same ID, and the connection was refused. This does not happen in normal use. Do not retry on that network.

**A transfer stopped halfway**

Start it again. Partial files are kept (as `*.nexsend.part`) and the transfer continues from where it stopped. Old partial files are cleaned up automatically; you can also remove them with **Clean Temp** (desktop).

**The browser page says "This share link has expired" or that sharing is paused**

The link passed its expiry, or Web Share was stopped on your device. Start it again and give the visitor the current link.
