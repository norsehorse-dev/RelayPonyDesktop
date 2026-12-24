# RelayPony Desktop

[![License: Apache 2.0](https://img.shields.io/badge/License-Apache_2.0-1f9cf0.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/norsehorse-dev/RelayPonyDesktop?color=1f9cf0)](https://github.com/norsehorse-dev/RelayPonyDesktop/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/norsehorse-dev/RelayPonyDesktop/total?color=1f9cf0)](https://github.com/norsehorse-dev/RelayPonyDesktop/releases)
![Platform](https://img.shields.io/badge/platform-macOS_%7C_Linux-1f9cf0)

Encrypted, direct device-to-device file transfer for **macOS, Linux, and Windows** — the desktop
member of the [RelayPony](https://relaypony.app) family.

RelayPony sends files straight between your devices, end-to-end encrypted with the
[age](https://age-encryption.org) protocol: over the local network when they share one, and over the
internet (peer to peer, with a relay that only sees ciphertext as the fallback) when they don't. No
cloud storage, no account. The desktop
app pairs with the RelayPony iOS and Android apps by QR code and moves files both ways; leave it
running and your computer becomes a drop target for every paired device.

## Not a rewrite

This app compiles the **exact** protocol code the RelayPony Android app ships: its crypto, transport
and session modules, the age core from AgePony and the PonyDirect internet transport, all taken
straight from the pinned [RelayPonyAndroid](https://github.com/norsehorse-dev/RelayPonyAndroid)
submodule. One tested implementation means guaranteed interop across every device you own, and no
copy that can drift. Only `com.relaypony.desktop` under [`src/`](src/) is desktop-specific: the
Compose UI, the CLI, jmdns discovery, and the file-backed identity, trust and settings stores.

## Build & run

Requires JDK 17 and [rustup](https://rustup.rs). The build pins a Java 17 toolchain, so a newer JDK
on its own is not enough, though a 17 installed beside it is found automatically. The build compiles the word-code
pairing core (RelayPonyPake, Rust) for your OS, using the toolchain the crate pins. Clone with the
submodules:

```sh
git clone --recursive https://github.com/norsehorse-dev/RelayPonyDesktop.git
./gradlew run                      # launch the GUI
./gradlew run --args="pair"        # CLI: pair with another device (also: devices, receive, send, doctor, selftest)
```

An existing clone needs `git submodule update --init --recursive`. To build against another
RelayPonyAndroid checkout, pass `-Prelaypony.androidDir=/path/to/RelayPonyAndroid`.

## Native installers

```sh
./gradlew packageDmg               # macOS → build/compose/binaries/main/dmg/RelayPony-5.0.2.dmg
./gradlew packageDeb               # Linux → build/compose/binaries/main/deb/relaypony_5.0.2_*.deb
./gradlew packageDistributionForCurrentOS
```

jpackage builds an installer only for the OS it runs on, so build the `.dmg` on macOS and the
`.deb` on a Linux host. Users need no separate JDK: the macOS and
Linux installers carry the Java runtime, and the Windows one is a native program.

Windows also gets a portable zip, `RelayPony-windows-portable.zip`: unzip it anywhere and run
`RelayPony.exe`, with nothing installed. It keeps its identity, paired devices and settings in a
`data` folder beside the exe, so the folder can live on a USB stick. `RELEASING.md` has the build steps.

## Command line

The installed app is also a command line. On Linux run `relaypony` (the AUR package puts it on the
PATH), on Windows `relaypony-cli.exe` in the folder RelayPony is installed in or unzipped to:

```sh
relaypony-cli send photo.jpg --to "My Phone"
relaypony-cli receive --dir D:\Inbox
relaypony-cli help
```

`send` works on the local network only, and only to a device this computer is paired with. Errors go
to stderr and the exit code says what happened:

| Code | Meaning |
|---|---|
| 0 | Done |
| 1 | The connection, relay or transfer failed, or pairing didn't finish |
| 2 | The command line is wrong, or a file on it doesn't exist |
| 3 | The device wasn't found |
| 4 | The device isn't paired with this computer, or it refused the files |

## Security

Trust is keyed to each device's **age public key**, never its display name. Pairing is mutual: one
device scans the other's QR code and both confirm the same eight-digit code, matching the phones.
Only paired devices can send here unless you allow others in Settings, and each send carries a
signed HELLO so another device can't pose as a paired one. The
transfer is age (X25519 + ChaCha20-Poly1305) end to end. See the RelayPony protocol spec in the
core repositories for the frozen, cipher-agnostic wire format.

## License

Apache-2.0. See [LICENSE](LICENSE).
