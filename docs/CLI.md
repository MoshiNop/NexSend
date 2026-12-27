# CLI reference

`nexsend-cli` runs the same engine as the apps from a terminal: discover devices, send and receive, sync a folder, host a Web Share page or a relay.

```bash
cargo run -p nexsend-cli -- <command> [args] [flags]

# or build once and use the binary
cargo build --release -p nexsend-cli
./target/release/nexsend-cli <command> [args] [flags]
```

**Contents**

- [Commands at a glance](#commands-at-a-glance)
- [Global flags](#global-flags)
- [Naming the other device](#naming-the-other-device)
- [Commands](#commands)
- [Prompts and unattended use](#prompts-and-unattended-use)
- [Where data is kept](#where-data-is-kept)
- [Exit codes and errors](#exit-codes-and-errors)
- [Recipes](#recipes)

---

## Commands at a glance

| Command | What it does | Ends |
| :-- | :-- | :-- |
| [`discover`](#discover) | Lists NexSend devices on the network | After the scan |
| [`send <target> <paths...>`](#send) | Sends files and folders | After one transfer |
| [`send-text <target> <text...>`](#send-text) | Sends a text or link | After one transfer |
| [`sync <target> <folder>`](#sync) | Sends only new or changed files of a folder | After one transfer |
| [`receive [port] [save_dir]`](#receive) | Waits for one incoming transfer | After one connection |
| [`daemon [save_dir]`](#daemon) | Runs discovery, receiving, Web Share and the compatibility adapters | <kbd>Ctrl</kbd>+<kbd>C</kbd> |
| [`serve-web [paths...]`](#serve-web) | Hosts the Web Share page | <kbd>Ctrl</kbd>+<kbd>C</kbd> |
| [`serve-relay`](#serve-relay) | Hosts a relay for paired devices | <kbd>Ctrl</kbd>+<kbd>C</kbd> |
| [`diagnostics`](#diagnostics) | Checks ports and firewall, and whether other devices are heard | After a few seconds |
| [`snapshot`](#snapshot) | Prints the engine state as JSON | Immediately |
| [`locales`](#locales) | Shows the interface language and its strings | Immediately |
| [`demo`](#demo) | Runs a self-test on this machine | Immediately |
| `help [topic]` | Shows usage. Topics: `send`, `sync`, `send-text`, `serve-web`, `serve-relay` | Immediately |

Running `nexsend-cli` with no arguments prints the usage text.

## Global flags

Flags are accepted by every command. A flag a command does not use is ignored.

| Flag | Value | Meaning |
| :-- | :-- | :-- |
| `-h`, `--help` | | Usage. `nexsend-cli send --help` shows the page for `send` |
| `-p`, `--port` | `1`-`65535` | A port. **Which one depends on the command**, see the table below |
| `-d`, `--dir` | path | Folder where received files are saved |
| `--data-dir` | path | Folder for the identity and saved state |
| `--pin` | 4-32 characters | Web Share PIN |
| `-y`, `--yes` | | Answer every prompt with yes. See [unattended use](#prompts-and-unattended-use) |
| `--trust-senders` | | With `--yes`: also save auto-confirmed devices as trusted |
| `--timeout` | seconds, `1`-`30` | How long to look for devices. Default `3`. Larger values are lowered to 30 with a note |
| `--json` | | Machine-readable output where the command supports it |

What `-p` sets:

| Command | `-p` is the | Default |
| :-- | :-- | :-- |
| `discover`, `send`, `send-text`, `sync` | discovery port to probe | saved setting, initially `53318` |
| `receive` | port to listen on | `53319` |
| `daemon` | transfer port to listen on | saved setting, initially `53319` |
| `serve-web` | HTTP port | `53320` |
| `serve-relay` | relay port | `53325` |

## Naming the other device

`send`, `send-text` and `sync` take a `<target>`. It is tried in this order:

| Form | Example | Notes |
| :-- | :-- | :-- |
| Address and port | `192.168.1.25:53319` | |
| Address only | `192.168.1.25` | Port `53319` is assumed |
| Pairing link | `nexsend://pair?...` | The text behind a pairing QR code |
| Pairing code | `482910` or `482-910` | Any 6 letters or digits; dashes and spaces are ignored |
| Device ID or name | `A1B2C3D4E5F6A7B8`, `studio` | Exact ID, or part of the name, case-insensitive. Looks at known devices first, then scans for `--timeout` seconds |

> [!NOTE]
> Anything that is exactly six letters or digits is treated as a pairing code and is not looked up as a name. To reach a device called `laptop`, use a longer part of its name, its ID or its address.

If a name matches more than one device, the command stops and lists the matches.

## Commands

### `discover`

```bash
nexsend-cli discover [--timeout <secs>] [-p <discovery_port>] [--json]
```

Probes the network by multicast and broadcast and listens for the whole timeout. Prints one line per device with its name, platform, ID and address, or `No nearby NexSend peers discovered within Ns.` With `--json`, an array of devices. Exits `0` even when nothing is found.

### `send`

```bash
nexsend-cli send <TARGET> <PATH...> [-y] [--trust-senders] [-p <disc_port>] [--timeout <secs>] [--json]
```

Sends one or more files and folders in a single transfer. Folder structure, empty directories and modification times are kept.

`--json` prints:

```json
{ "status": "sent", "transfer_id": "...", "file_count": 3, "total_bytes": 1048576,
  "total_human": "1.0 MB", "peer_name": "...", "peer_device_id": "...", "sas_digits": "..." }
```

### `send-text`

```bash
nexsend-cli send-text <TARGET> <TEXT...> [-y] [--json]
```

Sends a note. Several words are joined with spaces, so quoting is optional. JSON status is `sent-text`.

### `sync`

```bash
nexsend-cli sync <TARGET> <FOLDER> [-y] [--json]
```

One-way push of a folder. The sender describes each file by path, size and modification time; the receiver answers with the files it needs.

- The receiver compares against its existing files **only if it trusts the sender**. Otherwise every file is sent and saved under the receiver's normal duplicate rule.
- Nothing is ever deleted on the receiver.
- An unattended CLI receiver opts in with `receive --yes --trust-senders` (or `daemon`).

`--json` reports `total_scanned_entries`, `transferred_files_count`, `skipped_unchanged_count`, `transferred_bytes` and `needed_relative_paths`.

### `receive`

```bash
nexsend-cli receive [port] [save_dir] [-d <save_dir>] [-y] [--trust-senders] [--json]
```

Listens on one port, handles **one connection**, then exits. It does not announce itself, so the sender must use this machine's address, for example `send 192.168.1.30:53319 ...`. There is no time limit on the wait.

A declined, cancelled or failed transfer exits with `1`. `--json` prints `status: "received"` with `total_bytes`, `peer_name`, `peer_device_id`, `sas_digits` and `saved_files`.

To stay discoverable and keep receiving, use [`daemon`](#daemon).

### `daemon`

```bash
nexsend-cli daemon [save_dir] [-p <transfer_port>] [-d <save_dir>] [--pin <code>] [-y] [--trust-senders]
```

The headless equivalent of leaving the app open. It starts:

- discovery on UDP `53318`
- the transfer listener (TCP `53319` unless changed)
- Web Share on `53320`, or a free port if that one is taken
- LocalSend and Quick Share compatibility (on by default), and PairDrop compatibility if it is enabled in the saved settings

It prints its addresses, the Web Share link and access code, the save folder and the auto-accept state, then runs until <kbd>Ctrl</kbd>+<kbd>C</kbd>.

### `serve-web`

```bash
nexsend-cli serve-web [PATHS...] [-p <port>] [-d <save_dir>] [--pin <code>] [-y]
```

Hosts the Web Share page with the given files and folders available for download. Uploads from visitors go to the save folder. Prints the link, the expiring `/s/...` link, the access code, a QR code and the approval mode.

- Symbolic links are refused.
- If the port is in use the command exits with `1`.
- Without `-y`, each new visitor and each upload asks for approval in the terminal.

### `serve-relay`

```bash
nexsend-cli serve-relay [--port 53325] [--json]
```

Hosts a relay that lets paired devices reach each other from different networks. On each device, turn the relay on in settings and enter this machine's host name or IP address, with the port if it is not `53325`. See [what a relay can and cannot see](PRIVACY_AND_SECURITY.md#relay).

### `diagnostics`

```bash
nexsend-cli diagnostics [--json]
```

Reports likely blockers such as a firewall, a VPN or a port that does not answer, and listens for other devices for 4 seconds. If none is heard, the report says `Not Confirmed`: nothing is known to be wrong, but it is not proven that devices reach each other on this network. A copy of NexSend on the same computer does not count. With *Everyone* visibility the command also asks nearby devices to answer.

### `snapshot`

```bash
nexsend-cli snapshot
```

Prints the full engine state (settings, known devices, transfers, Web Share) as JSON. Useful for scripts and bug reports. **The output is not redacted.** It includes device names and addresses, trusted devices' public keys, and the saved Web Share PIN, LocalSend PIN and PairDrop room secrets. Remove those before sharing it.

### `locales`

```bash
nexsend-cli locales [--json]
```

Lists the interface language and its text. Only English ships.

### `demo`

```bash
nexsend-cli demo
```

Starts two engines inside one process, lets them discover each other and sends 64 KiB between them, encrypted and verified. A quick check that a build works on this machine.

## Prompts and unattended use

Prompts are written to standard error and read from standard input.

| Situation | Prompt | Answers |
| :-- | :-- | :-- |
| First contact with a device | `Does the remote code match?` | `y` yes, `t` yes and trust, `n` no |
| Incoming transfer | `Accept transfer?` | `a` accept, `d` decline |
| New Web Share visitor | `Allow visitor access?` | `y` / `N` |
| Upload from a visitor | `Allow upload?` | `a` allow, `t` trust this visitor for 30 minutes, `d` decline |
| LocalSend device needs a PIN | asks for the PIN | blank cancels |

`-y` / `--yes` answers these with yes: verification codes, transfers, visitors and uploads. It cannot supply a LocalSend PIN, so a transfer that asks for one is cancelled.

> [!WARNING]
> With `--yes`, anyone who can reach the port can send files to this machine or open the Web Share page without a person checking. Use it on networks you trust, and combine `serve-web --yes` with `--pin`.

Four things to know before scripting:

- `--trust-senders` only has an effect together with auto-accept. It saves each auto-confirmed device as trusted, which is what allows incremental `sync`.
- If the saved settings have auto-accept set to *All*, the CLI accepts transfers without `-y`.
- `-p` on `send`, `send-text` and `sync` with a pairing-code or device-name target is saved as the discovery port for later runs.
- `daemon -y` and `serve-web -y` switch Web Share visitor and upload approval off **in the saved settings**, and `--pin` is saved too. Later runs keep those values until you change them.

## Where data is kept

**Identity and state** (`--data-dir`):

| Platform | Default |
| :-- | :-- |
| Windows | `%LOCALAPPDATA%\NexSend` |
| Linux and others | `$XDG_DATA_HOME/nexsend`, else `~/.nexsend` |

The folder holds `nexsend-state.json`: the device's identity key, settings, known devices and history. Keep it private.

> [!NOTE]
> On Windows this is also the desktop app's folder, and the desktop app stores the identity key sealed for itself. Once the desktop app has run, the CLI cannot read that state and stops with `Failed to initialize NexSend core state`. Give the CLI its own folder:
>
> ```powershell
> nexsend-cli --data-dir "$env:LOCALAPPDATA\NexSend-CLI" discover
> ```

**Received files** (`--dir`, or the positional `save_dir`): the saved download folder. Until you change it, that is the relative path `Downloads/NexSend`, which resolves under the current directory.

The first run names the device after the computer (`COMPUTERNAME` or `HOSTNAME`), or `NexSend CLI`.

## Exit codes and errors

| Code | Meaning |
| :-- | :-- |
| `0` | Success |
| `1` | Any error: bad arguments, target not found, declined or failed transfer, port in use |

Argument problems print `Argument error:`, `Invalid PIN:`, `Unknown command` or a `Usage:` line. Transfer problems start with `Send error:`, `Send text error:`, `Folder sync error:` or `Receive error:`.

## Recipes

**Send a folder to a device by name**

```bash
nexsend-cli send "studio" ./Photos
```

**A small always-on receiver** (a home server on a network you trust)

```bash
nexsend-cli daemon /srv/inbox --yes --trust-senders
```

**Nightly one-way backup of a folder to that receiver**

```bash
nexsend-cli sync 192.168.1.30:53319 ~/Projects --yes --json
```

**Hand a file to someone without the app**

```bash
nexsend-cli serve-web ./slides.pdf --pin 482910
```

**Use the result in a script**

```bash
if out=$(nexsend-cli send 192.168.1.25 ./build.zip --yes --json); then
  echo "sent to $(printf '%s' "$out" | jq -r .peer_name)"
fi
```
