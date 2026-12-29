# User guide

How to use NexSend on Android and on the desktop (Windows and Linux). For the command-line tool see the [CLI reference](CLI.md).

**Contents**

- [Installing](#installing)
- [Ideas you will meet everywhere](#ideas-you-will-meet-everywhere)
- [Desktop app](#desktop-app)
- [Android app](#android-app)
- [Web Share: sharing with a browser](#web-share-sharing-with-a-browser)
- [Sending to LocalSend, PairDrop and Quick Share](#sending-to-localsend-pairdrop-and-quick-share)
- [Troubleshooting](#troubleshooting)

---

## Installing

| File | For |
| :-- | :-- |
| `NexSend-<version>-windows-x64-setup.exe` | 64-bit Windows |
| `NexSend-<version>-android-arm64-v8a.apk` | Most Android phones and tablets |
| `NexSend-<version>-android-universal.apk` | Any supported Android device: 64-bit ARM, 32-bit ARM and x86_64 |

All files are on the [Releases](https://github.com/MoshiNop/NexSend/releases) page. The Windows installer is not code-signed, so SmartScreen warns the first time it runs. On Android, allow your browser or file manager to install apps when asked. For Linux and the command-line tool, [build from source](BUILDING.md).

## Ideas you will meet everywhere

### Devices and trust

Every device has a name you choose and a permanent identity key. NexSend remembers the key of each device you meet and sorts devices into four groups:

| Group | Meaning | What it changes |
| :-- | :-- | :-- |
| **Not paired** | A device you have not confirmed | You are asked to compare a verification code before the first transfer |
| **Paired** | A device you confirmed and chose to trust | No code prompt; eligible for auto-accept, folder sync, the relay and queued sends |
| **My device** | One of your own devices | Everything Paired allows, plus clipboard sync, and no size limit when auto-accept is set to *Paired and favorites* |
| **Blocked** | A device you never want to hear from | Its connections are refused and it is hidden from discovery |

A device can also be a **favorite** (the star). That only affects sorting and one auto-accept setting; it is not a trust level.

### The verification code

The first time two devices connect, both show the same **6-digit code and four emoji**. Compare them, by eye or by voice. If they match, nobody is sitting between the two devices.

- **Confirm Once** (Android: **Once**) lets this transfer through and asks again next time.
- **Confirm & Trust Device** (Android: **Match, trust**) remembers the device, so you are not asked again.
- **Mismatch** (Android: **No match**) cancels. Do not continue if the codes differ.

### Visibility

One list, the same in both apps. Every option can be picked at any time, also while the 10 minutes run.

| Option | Who can find you |
| :-- | :-- |
| **Everyone nearby** | Any device on the network |
| **Everyone for 10 minutes** | The same, with a countdown. Afterwards the device returns to what you had before: *Paired devices only* or *Hidden* |
| **Paired devices only** | Your own devices and the ones you paired |
| **Hidden** | Nobody. Someone can still reach you with your QR code or pair code, and you can still send |

### When files arrive

| Option | What is accepted without asking |
| :-- | :-- |
| **Ask every time** (default) | Nothing |
| **Paired and favorites** | Your own devices at any size; paired devices and favorites up to the size limit |
| **Every device** | Everyone, up to the size limit |

The size limit is 2 GB by default; on the desktop you can change it under *Settings → Receiving → Always ask above*. Choosing **Always Trust** (Android: **Always accept from** the device) on an incoming transfer also pairs with that sender.

### Ways to connect two devices

1. **Automatically.** Both on the same network, both visible: they appear on each other's Home screen.
2. **QR code.** One device shows its QR, the other scans it.
3. **Pairing code.** Type the other device's 6-digit code. This works even when it is Hidden.
4. **Address.** Type its `IP:port` (the transfer port is `53319`).

---

## Desktop app

### Layout

The window has three parts that scroll on their own:

- the **sidebar** with **Send files**, the five screens (**Home**, **Files**, **Transfers**, **Connect**, **Settings**) and the card of this computer;
- the **menu** of the open screen: devices on Home, categories in Files, lists in Transfers, pages in Connect and Settings;
- the **view** with whatever you picked in that menu.

The card at the bottom of the sidebar says who can find this computer. Click it to change that, to choose what happens when files arrive, or to rename the computer.

The bar at the top holds the search box and **Pair with QR**.

| Shortcut | Action |
| :-- | :-- |
| <kbd>Ctrl</kbd>+<kbd>1</kbd> … <kbd>5</kbd> | Switch screen |
| <kbd>Ctrl</kbd>+<kbd>K</kbd> | Search |
| <kbd>Ctrl</kbd>+<kbd>O</kbd> | Choose files |
| <kbd>Ctrl</kbd>+<kbd>R</kbd> | Look for devices again |
| <kbd>Ctrl</kbd>+<kbd>V</kbd> | Paste files, a screenshot or text to send |
| <kbd>Esc</kbd> | Close a dialog (approval dialogs need an answer) |

### Sending

Start from either end:

- **Device first.** On Home, click a device and drop files on its page, or use **Choose files to send**. They go out at once. You can also drop files straight onto a device in the menu.
- **Files first.** Use **Send files**, drop files anywhere in the window, or paste with <kbd>Ctrl</kbd>+<kbd>V</kbd>. They wait on Home and under *Transfers → Ready to send* until you click a device.

Files leave **Ready to send** when they are sent. If the transfer fails, is declined or is cancelled, they come back.

**Clear all** empties the files that wait. Text and links go out with **Text or link**.

A paired device that is not on the network is listed under **Paired, away now**. Files you choose for it wait here and go out when it comes back.

**Add by code or address** connects a device that does not show up. **Send without the app** makes a [web link](#web-share-sharing-with-a-browser).

The page of a device also has **Trust** (*My device*, *Paired*, *Not paired*, *Blocked*), the star for favorites, and what you shared with it.

### Receiving

An incoming transfer opens **Incoming Transfer from *name***. You can:

- untick files you do not want (**Select All** / **Deselect All**)
- change where this transfer is saved (**Change Folder...**)
- choose **Accept**, **Decline**, or **Always Trust**

If any file looks executable or installable, a security warning is shown. Accept only from people you trust.

When the window is in the background, NexSend raises an operating-system notification for incoming requests, verification prompts and finished transfers. *Settings → Receiving → Notifications* turns them off.

### Transfers

| Menu entry | What is in it |
| :-- | :-- |
| **In progress** | Progress, speed and time left, with **Pause** / **Resume** and **Cancel**, also per file. **Send this first** moves a waiting transfer to the front. A failed outgoing transfer can be **Retried** |
| **Ready to send** | Files you chose but have not sent, with the device to send them to |
| **All history**, **Sent**, **Received**, **Completed**, **Failed or stopped** | Past transfers: open the file, show it in its folder, retry, or delete the entry |

### Files

Everything other devices sent you. Pick a category in the menu, sort the list, and click a file for its details: **Open**, **Send to a device**, **Show in folder**, **Share as web link**, **Move to Safe Vault**, **Move to Trash**. Tick several files to act on them together. Trash uses the operating system's Recycle Bin or Trash.

The foot of the menu shows how full the disk is and offers to clean up what interrupted transfers left behind.

#### Safe Vault

An encrypted folder protected by a passcode.

1. **Files → Safe Vault**. Choose a passcode of at least 6 characters and confirm it.
2. **+ Pick File to Lock** encrypts a file into the vault. **The original file is removed.**
3. **Decrypt & Restore** writes a file back to your downloads folder. **Lock Vault** closes it.

> [!WARNING]
> There is no passcode recovery. If you forget the passcode, the files in the vault cannot be decrypted.

After three wrong passcodes the vault makes you wait: 2 seconds, then 4, 8, 16, 32, and 60 seconds for every attempt after that. The wait survives a restart.

### Connect

- **Web link**: share with a browser; see [Web Share](#web-share-sharing-with-a-browser).
- **Pair a device**: show your QR code and pair code, scan the other device's code, or type its code or address.
- **Group room** (advanced): everyone who enters the same code can share files and notes with the whole group.

### Settings

The search box at the top also finds settings.

| Page | What you can change |
| :-- | :-- |
| **Receiving** | Who can find this computer, what happens when files arrive, the size above which you are always asked, notifications |
| **My devices** | Trust, block or forget devices; **Clear devices** forgets the unpaired ones, or the paired ones too. NexSend remembers the last 100 devices. Those marked *My device* do not count and are never cleared; blocked devices are not cleared either |
| **Downloads** | The folder; optional sub-folders by type or sender; what to do when a file already exists; remove unfinished files |
| **Appearance** | Mode, theme, accent, reduce motion |
| **Startup and tray** | Start when you sign in, start without a window, keep running when the window is closed |
| **About** | Version, encryption, license and the source code |

**Show advanced options** at the foot of the menu adds:

| Page | What you can change |
| :-- | :-- |
| **Speed** | Speed Boost and upload and download limits in MB/s |
| **Clipboard sync** | Share the clipboard between your own devices |
| **Other apps** | LocalSend and its PIN, PairDrop, Quick Share |
| **Internet relay** | The relay server that connects your paired devices across networks |
| **Network** | **Check my network**, ports, multicast address, VPN adapters, a ready-made firewall command, pause listeners |
| **Security identity** | Create a new identity. Other devices will see you as a new device |

It also adds **Send to** (*One device*, *Several devices*, *Web link*) on Home and Transfers, **Sync a folder** on the page of a device, and the group room. A choice you made there stays visible after you turn advanced options off, so you can always switch it back.

### Tray and window

Closing the window keeps NexSend running in the tray so it can still receive, unless you turn that off under *Settings → Startup and tray*. The tray menu has **Show NexSend** and **Quit NexSend**.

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

A floating dock at the bottom has **Home**, **Files**, **Transfer** and **Connect**, with a round **+** in the middle that opens the send sheet. The top line shows your device name and who can find it: tap it to change that. Next to it are search and **Settings**.

### Home

- **Send** and **Receive** tiles.
- **Nearby devices** on a radar. Tap a device to send the files you chose, or to start choosing. Devices beyond the first six are listed below it. The button beside **Search again** shows all of them as a list instead; NexSend remembers your choice.
- **Paired, away now**: **Send later** keeps files until that device is back. **All devices** opens Connect.
- **Other ways to connect**: **Scan QR**, **Web link**, **Hotspot**, **Code**.
- **Your pair code** and the latest transfers. Tap one to open it; its three-dot menu has **Show in folder**, **Share**, **Retry** and **Remove from history**.

### Sending

Tap **+** (or **Send**) and choose **Files**, **Folder**, **Photos**, **Videos**, **Music**, **Docs**, **Apps** or **Archives**, paste from the clipboard, or write a text. If you started from a device, it is sent there. If not, the Transfer screen opens and lists the devices you can send to.

You can also share into NexSend from any other app: choose **NexSend** in the system share sheet, or one of the nearby devices offered as a direct target. Files shared this way are sent straight away only to paired or favorite devices; for anyone else you confirm with **Send** first.

### Receiving

Tap **Receive**, or the line with your device name, to choose [who can find this device](#visibility) and [what happens when files arrive](#when-files-arrive). The same sheet shows your QR code and pair code.

An incoming transfer shows ***name* wants to send** with the file list, the save location (**Save to…** changes it for this transfer), and **Decline**, **Accept**, **Always accept from *name***. A security warning appears when the transfer contains an executable or an Android package.

**Where files go** (Android 10 and later):

| Type | Folder |
| :-- | :-- |
| Pictures | `Pictures/NexSend` |
| Videos | `Movies/NexSend` |
| Audio | `Music/NexSend` |
| Everything else | `Download/NexSend` |

Turn **Show photos in the gallery** off to put everything in `Download/NexSend`, or pick your own folder under **Save files to**.

**Installing apps.** A received `.apk` or split `.apks` bundle shows **Install**. The first time, Android asks you to allow NexSend to install unknown apps; then you confirm the installation in the system dialog.

### Transfer

Three pages. The screen opens on the one that matters: a transfer that starts, or files you just chose.

- **In progress**: a progress dial with speed and time left; **Pause** / **Resume**, **Cancel**, **Retry**; progress per file. Further transfers are listed below it, each with a cross that cancels it or takes a finished one off the list. **Clear finished** is at the top; **Pause all** and **Cancel all** appear when several run at once.
- **To send**: the devices you can send to, then the files. They leave the list, and the web link, when they are sent, and come back if the transfer fails. Untick a file to leave it out, or use **Clear all**. For a folder, **Sync folder, changes only** sends what is new.
- **History**: tap an entry to open it, or use its three-dot menu; **Clear history**.

### Files

Search, then **Storage**, **Safe Vault** and **Trash**, then your received files and the recent files on this phone. Filter by kind, sort, or tap **Select** to act on several files.

**On this phone** lists the newest 100 files, or the newest 100 of the kind you filter by. Tap **Allow** on the page to give access; Android opens the settings page for it. On Android 10 only photos, videos and audio can be listed.

A new Safe Vault PIN has 6 to 12 digits.

The received list keeps the last 200 files. **Clear received** empties it; the files themselves stay where they were saved.

### Connect

Two pages:

- **Web link**: see [below](#web-share-sharing-with-a-browser). **Share with another app** hands the files or the link to Android's share sheet.
- **Devices**: **Scan QR** and **Show my code**; nearby devices with **Send**, their trust (tap it to change), favorite, and a text; **Paired, away now**; **Add by code or address**; **Hotspot** and **Room**.

### Without a router

**Home → Hotspot** opens *No Wi-Fi around?*:

| Option | How to use it |
| :-- | :-- |
| **Hotspot** | **Start hotspot**, then have the other device scan the code or join with the shown name and password |
| **Wi-Fi Direct** | **Start 5 GHz Wi-Fi Direct**; the group name, key and a QR are shown |
| **Find devices over Bluetooth** | A Bluetooth signal that prompts nearby NexSend devices to look for you. Files still travel over Wi-Fi |

### Settings

| Group | What you can change |
| :-- | :-- |
| Card at the top | The name of this phone |
| **Receiving** | **Who can find this device**, **When files arrive**, **Save files to**, **Show photos in the gallery**, and what to do when a file with that name exists (*Keep both*, *Replace*, *Skip same*) |
| **Privacy & security** | **Verify new devices**, **Private mode** (keeps no transfer history), **Clipboard sync** |
| **Paired and blocked devices** | Change the trust of a device, or forget it. **Clear devices** works as on the desktop, with the same limit of 100 |
| **Appearance** | **Mode**, **Theme**, **Accent** (with **System colors** on Android 12 and later), **Reduce motion**, **Notifications**, **Sound & haptics** |
| **More** | **Network and other apps**, **Move to a new phone**, **About NexSend** |

**Network and other apps** holds the ports, speed limits, **Speed boost**, **Ignore VPN adapters**, **Background reliability**, the **LocalSend**, **PairDrop**, **Quick Share** and relay server switches, and **Check my network**.

**Stop NexSend and close** at the bottom shuts NexSend down completely.

### Move to a new phone

**Settings → Move to a new phone** copies a phone's content to another device in one go: allow access to your photos, videos and music, or go on without them, pick the target, switch on what to include (**Contacts**, **Photos**, **Videos**, **Music and audio**, **Documents and downloads**, **Installed apps**, and the Safe Vault if you use it), then **Send to *device***. Contacts arrive as a `.vcf` file that you import on the other phone.

### Quick Settings tile and notifications

Add the **NexSend** tile to Quick Settings to switch between *visible to everyone for 10 minutes* and *Hidden* without opening the app.

While NexSend is running it shows an ongoing notification with **Stop**, and during a transfer **Pause** / **Resume** and **Cancel**. While files are moving it has a progress bar with the amount, the speed and the time left. Uploads and downloads through the web link show there too. Incoming requests can be answered from the notification with **Accept** or **Decline**.

### Permissions

NexSend asks for a permission only when you use the feature that needs it.

| Permission | Asked when |
| :-- | :-- |
| Notifications | The app is open while you are visible to others, sharing or transferring |
| Camera | You open the QR scanner |
| Nearby Wi-Fi devices (or Location on older Android) | You start a hotspot or Wi-Fi Direct |
| Bluetooth | You turn on finding devices over Bluetooth |
| Contacts | You include contacts when moving to a new phone |
| All files (storage on Android 10 and earlier) | You tap **Allow** on the Files page to list the recent files on this phone |
| Photos, videos, audio | You ask for a media library scan when moving to a new phone. The system pickers need no permission |

---

## Web Share: sharing with a browser

Web Share turns your device into a small web page that anyone on the same network can open. Use it for a device that does not have NexSend.

1. Open **Connect → Web link** and turn it on if it is off.
2. Add files.
3. Give the other person the link, or let them scan the QR with their phone camera.

By default **you approve each browser the first time it opens the page**, and **you approve each upload**. An approval can be for one visit or kept for 30 minutes.

| Option | Effect |
| :-- | :-- |
| **PIN** | Visitors must enter a PIN of 4 to 32 characters. Five wrong tries from one address in a minute locks that address out briefly |
| **Expiry** | No limit, one download, 1 hour, 24 hours (default) or 7 days |
| **Ask me before a new visitor gets in** | Ask before a new browser sees anything |
| **Ask me before a visitor sends files here** (Android: *Ask me before I get files*) | Ask before a visitor's files are saved |

Visitors can download single files, download a folder or everything as a ZIP, upload files (up to 8 GiB each) and send you a text note.

> [!IMPORTANT]
> Web Share uses plain HTTP. On a network you do not control, such as a café or hotel Wi-Fi, other people could see the files in transit. For anything sensitive, use a NexSend-to-NexSend transfer instead.

---

## Sending to LocalSend, PairDrop and Quick Share

- **LocalSend** devices on the same network appear among your nearby devices automatically. Send to them as you would to any other device. If the LocalSend device requires a PIN you are asked for it. You can require a PIN for LocalSend devices sending to you (desktop: *Settings → Other apps*, an advanced page; Android: *Network and other apps*).
- **PairDrop** is off by default because it needs a signalling server on the internet. Turn it on in the same place to exchange files with PairDrop in a browser.
  - PairDrop shows devices to each other when they reach its server from the same public internet address. On one Wi-Fi network that is normally the case. On a phone's hotspot, with a VPN, or with mobile data on, it may not be.
  - *If a device does not appear*, pair it once. Open **PairDrop settings** and press **Create pairing code**. On the other device's PairDrop page press the link icon and enter the code. From then on they find each other on any network.
- **Quick Share** is on by default, and can be turned off in the same place. It exchanges files with Android phones, and Windows PCs with Quick Share, that do not have NexSend. Both devices must be on the same network.
  - *To send to a phone*, press **Quick Share code** and scan the code with the phone's camera. The phone opens Quick Share and appears among your devices. A phone whose Quick Share is already open for receiving appears without the code.
  - *To receive from a phone*, set your visibility to *Everyone*, then share the file on the phone and choose Quick Share.
  - Both devices show the same four-digit code. Compare it before you accept.

Transfers to and from these apps use their protocols, not NexSend's own encryption or verification code. See [Protocol adapters](PROTOCOL_ADAPTERS.md).

---

## Troubleshooting

**The devices do not see each other**

- Check that both are on the same network, and not on a guest network that isolates clients from each other.
- Check that neither is **Hidden**. Choose *Everyone for 10 minutes* on both.
- On Windows, press **Allow in firewall** if the Home screen shows it. Otherwise allow UDP `53318` and TCP `53319` at least. See [Configuration](CONFIGURATION.md#firewall).
- A VPN can hide the local network. NexSend ignores VPN adapters by default; try disconnecting the VPN.
- Connect directly instead: enter the other device's pairing code or `IP:port`.
- Run **Check my network**: desktop *Settings → Network* (search for it, or turn advanced options on), Android *Settings → Network and other apps*, or `nexsend-cli diagnostics`. **Not confirmed** means that no other device has been heard on this network in the last 10 minutes. Open NexSend on another device and check again.

**The verification codes do not match**

Cancel. Make sure you picked the right device, and try again on a network you trust.

**A device I trusted shows up as new**

A device's ID is derived from its identity key. After a reinstall, a reset or a new identity it has a new key and therefore a new ID, so it appears as an unknown device. Compare the verification code and trust it again; you can forget the old entry.

**"Security alert: Identity public key mismatch"**

A device presented a key that differs from the one saved under the same ID, and the connection was refused. This does not happen in normal use. Do not retry on that network.

**A transfer stopped halfway**

Start it again. Partial files are kept (as `*.nexsend.part`) and the transfer continues from where it stopped. Old partial files are cleaned up automatically; you can also remove them on the desktop with *Settings → Downloads → Remove unfinished files*.

**The browser page says "This link has expired" or that sharing is paused**

The link passed its expiry, or Web Share was stopped on your device. Start it again and give the visitor the current link.
