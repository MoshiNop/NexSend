# NexSend documentation

Start with the guide that matches what you want to do.

## Using NexSend

| Guide | Read it when you want to |
| :-- | :-- |
| [User guide](USER_GUIDE.md) | Send and receive with the Android or desktop app, pair devices, share with a browser, change settings |
| [CLI reference](CLI.md) | Use `nexsend-cli` from a terminal or a script |
| [Configuration](CONFIGURATION.md) | Look up a setting or a port, open the firewall, find where data is stored |
| [Feature reference](FEATURE_SPEC.md) | Check what each platform supports |

## Understanding NexSend

| Guide | Read it when you want to |
| :-- | :-- |
| [Privacy and security](PRIVACY_AND_SECURITY.md) | Know what is protected, what is not, and the known limits |
| [Architecture](ARCHITECTURE.md) | See how the engine, the apps and the wire protocol fit together |
| [Protocol adapters](PROTOCOL_ADAPTERS.md) | Learn how LocalSend, PairDrop and Quick Share support works |
| [Design system](DESIGN_SYSTEM.md) | Understand the colors, type and components |

## Working on NexSend

| Guide | Read it when you want to |
| :-- | :-- |
| [Building from source](BUILDING.md) | Set up a toolchain, build, test, sign and package |
| [Architecture](ARCHITECTURE.md#modules) | Find the module that owns a behaviour |
| [Protocol adapters](PROTOCOL_ADAPTERS.md#adding-a-protocol-adapter) | Add support for another protocol |
| [Design system](DESIGN_SYSTEM.md#adding-a-palette-or-an-accent) | Add a palette or an accent |

## Quick answers

| Question | Answer |
| :-- | :-- |
| Which ports does it use? | UDP `53318` and `5353`, TCP `53319` and `53320`, `53317` for LocalSend, and TCP `53321` for Quick Share. [Details](CONFIGURATION.md#ports) |
| Is everything encrypted? | Transfers between NexSend apps, yes. Web Share is plain HTTP. [Details](PRIVACY_AND_SECURITY.md#what-is-protected-and-against-whom) |
| Does it use the internet? | Not by default. PairDrop and the relay do, and both are opt-in. [Details](PRIVACY_AND_SECURITY.md#privacy-in-plain-language) |
| Why can the devices not see each other? | Usually a firewall, a guest network or a VPN. [Troubleshooting](USER_GUIDE.md#troubleshooting) |
| Where do received files go? | Desktop: your Downloads folder. Android: `Pictures`, `Movies`, `Music` or `Download`, each under `NexSend`. [Details](USER_GUIDE.md#receiving-1) |
| How do I run it without a screen? | `nexsend-cli daemon`. [Details](CLI.md#daemon) |
