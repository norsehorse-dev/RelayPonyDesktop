# Releasing RelayPony Desktop

Each release ships installers for every platform: a notarized **`.dmg`** (macOS, Apple Silicon);
**`.deb`**, portable **`.tar.gz`**, and **`.AppImage`** builds for Linux in both **x86_64** and
**aarch64**; and an **`.msi`** plus a portable **`.zip`** (Windows, x64). CI builds and publishes the Linux and Windows assets on
every tag; the macOS `.dmg` is notarized on a Mac and uploaded to the release. An AUR package
(`relaypony-bin`) covers both Linux arches; see below.

The website (relaypony.app/desktop.php) links to the **stable asset names** `RelayPony-macOS.dmg`,
`RelayPony-linux.deb`, `RelayPony-linux-x86_64.tar.gz`, `RelayPony-x86_64.AppImage`,
`RelayPony-linux-arm64.deb`, `RelayPony-linux-aarch64.tar.gz`, `RelayPony-aarch64.AppImage`,
`RelayPony-windows.msi`, and `RelayPony-windows-portable.zip` through `/releases/latest/download/…`, so every release must attach its assets
under exactly those names.

Bump `packageVersion` in `build.gradle.kts` before tagging a new version.

The protocol core comes from the `RelayPonyAndroid` submodule. Before tagging, check that its pin is
the Android commit you mean to ship (`git submodule status`), and that a fresh clone builds:
CI checks out submodules recursively, so an unpushed or stale pin fails there, not on your machine.

## Cutting a release

### 1. CI builds Linux + Windows and publishes (no secrets required)

Push a version tag. `.github/workflows/release.yml` builds the `.deb`, portable `.tar.gz`, and
`.AppImage` on both an x86_64 (`ubuntu-latest`) and an arm64 (`ubuntu-24.04-arm`) runner, plus the
`.msi` and the portable `.zip` on a Windows runner, then creates the GitHub Release with those eight
assets. The `.dmg` from step 2 makes nine. CI never signs or
notarizes, so no repository secrets are needed.

```sh
git tag v2.0.2
git push origin v2.0.2
```

### 2. Notarize the macOS dmg on a Mac and upload it

CI does not build the `.dmg`. Notarize it locally and upload it to the release CI just created.
`source ~/.pgpony-release-env` first — that file exports `MACOS_SIGN_IDENTITY` (the certificate's full
name) and the three `NOTARIZATION_*` values, shared across the Pony-family apps.

```sh
source ~/.pgpony-release-env
./gradlew notarizeDmg -Pcompose.desktop.mac.notarization.teamID="$NOTARIZATION_TEAM_ID"
xcrun stapler validate build/compose/binaries/main/dmg/RelayPony-*.dmg
cp build/compose/binaries/main/dmg/RelayPony-*.dmg RelayPony-macOS.dmg
gh release upload v2.0.2 RelayPony-macOS.dmg --repo norsehorse-dev/RelayPonyDesktop
```

The release must exist before `gh release upload`, so run this once CI has published. Until the `.dmg`
is up, the site's macOS download link 404s — notarization takes a few minutes on Apple's side, so you
can start it while the tag build runs and upload the moment the release appears. `stapler validate`
printing "The validate action worked!" confirms it is signed, notarized, and stapled.

macOS notarization gotchas learned the hard way:

- `MACOS_SIGN_IDENTITY` must be the certificate **name**, not its SHA-1 hash — Compose looks it up by name.
- Only **one** `Developer ID Application` cert may be in the keychain, or codesign reports
  "multiple matching certificates." List them with
  `security find-certificate -a -c "Developer ID Application" -Z | grep "SHA-1 hash"` and delete the
  keyless extras with `security delete-certificate -Z <hash>`.
- The team ID goes through `-Pcompose.desktop.mac.notarization.teamID=…`; the DSL `teamId` property
  does not exist in Compose 1.11.1.

### 3. Publish the AUR package (Arch)

`packaging/aur/PKGBUILD` builds `relaypony-bin` from the release tarball, so a release carrying
`RelayPony-linux-x86_64.tar.gz` must exist first. Then bump `pkgver`, run `updpkgsums`, regenerate
`.SRCINFO`, and push to the AUR — full steps in `packaging/aur/README.md`.

## Building any installer by hand

Each installer can also be built directly on its own OS, e.g. to test before tagging.

### Linux (`.deb`, `.tar.gz`, `.AppImage`)

```sh
sudo apt install -y openjdk-17-jdk fakeroot desktop-file-utils
./gradlew packageDeb createDistributable
tar -czf RelayPony-linux-x86_64.tar.gz -C build/compose/binaries/main/app RelayPony
```

On an `aarch64` host the identical steps produce the ARM build — name the outputs `RelayPony-linux-arm64.deb`,
`RelayPony-linux-aarch64.tar.gz`, and `RelayPony-aarch64.AppImage`, and fetch `appimagetool-aarch64.AppImage`.
CI does exactly this on the `ubuntu-24.04-arm` runner.

For the AppImage, assemble an AppDir from that app image and run `appimagetool`:

```sh
APPDIR=RelayPony.AppDir
rm -rf "$APPDIR"; mkdir -p "$APPDIR"
cp -r build/compose/binaries/main/app/RelayPony/* "$APPDIR/"
cp packaging/appimage/AppRun "$APPDIR/AppRun"; chmod +x "$APPDIR/AppRun"
cp packaging/appimage/relaypony.desktop "$APPDIR/relaypony.desktop"
cp packaging/relaypony.png "$APPDIR/relaypony.png"
wget -q https://github.com/AppImage/appimagetool/releases/download/continuous/appimagetool-x86_64.AppImage
chmod +x appimagetool-x86_64.AppImage
ARCH=x86_64 ./appimagetool-x86_64.AppImage --appimage-extract-and-run "$APPDIR" RelayPony-x86_64.AppImage
```

### Windows (`.msi`)

Windows ships a native program, compiled ahead of time with GraalVM, with no Java in it. Install a JDK 17
to compile with, a JDK 21 to run Gradle on, **GraalVM CE 25** (put its folder in `GRAAL`), Visual Studio's
C++ tools and **WiX Toolset 3.x** (jpackage shells out to WiX's `candle.exe`/`light.exe`, and WiX 4/5 will
not work; `choco install wixtoolset` gets 3.14). Then, at the repo root:

```bat
gradlew.bat createDistributable
pwsh packaging/windows/build-native.ps1
gradlew.bat packageMsi -Prelaypony.nativeApp=build/native/RelayPony
```

`build-native.ps1` runs the Java app first, to record what it looks up on Windows, so it opens windows
and presses keys for a minute. A feature that uses something new by name (a system dialog, a JNA call,
a resource file) has to be reached by that run or be listed in
`packaging/native/reachability-metadata.json`, or it fails in the native program only.

The unsigned installer lands at `build\compose\binaries\main\msi\RelayPony-<version>.msi`. It is not
code-signed, so Windows SmartScreen warns on first run — users click **More info -> Run anyway**.

The app is `app\relaypony.dll`. `RelayPony.exe` and `relaypony-cli.exe` (the console program for the command
line) are small launchers for it, from `packaging/windows/launcher.c`. The release workflow installs the
`.msi`, then runs `packaging/windows/smoke-test.ps1` against it and the portable copy: output, exit codes,
a moved Downloads folder, the relay, word codes, a transfer and the window.

### Windows portable (`.zip`)

The portable copy is `build\native\RelayPony` with one extra file. `portable.txt` next to `RelayPony.exe` tells
the app to keep its identity, paired devices and settings in a `data` folder beside the exe, where
the installer version uses `%APPDATA%\relaypony`. Build it after the `.msi`, so the marker never
ends up inside the installer:

```bat
copy packaging\windows\portable.txt build\native\RelayPony\portable.txt
powershell Compress-Archive -Path build\native\RelayPony -DestinationPath RelayPony-windows-portable.zip
```

The zip needs nothing installed. If the folder is somewhere the app
can't write, it falls back to `%APPDATA%\relaypony` so it still starts.

### Publishing entirely by hand (no CI)

If you build them all on their own machines, attach them under the stable names in one shot:

```sh
gh release create v2.0.2 \
  RelayPony-macOS.dmg RelayPony-linux.deb RelayPony-linux-x86_64.tar.gz \
  RelayPony-x86_64.AppImage RelayPony-windows.msi RelayPony-windows-portable.zip \
  --repo norsehorse-dev/RelayPonyDesktop --title "RelayPony Desktop 2.0.2" --generate-notes
```
