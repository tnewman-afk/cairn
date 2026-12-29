<div align="center">

<img src="docs/images/banner.svg" width="100%" alt="Cairn: notes and passwords, encrypted on your devices and nowhere else.">

<br>

![Android 8+](https://img.shields.io/badge/Android-8%2B-245C43?style=flat-square)
![Windows 10/11](https://img.shields.io/badge/Windows-10%20%2F%2011-245C43?style=flat-square)
![Linux](https://img.shields.io/badge/Linux-X11%20%2F%20Wayland-245C43?style=flat-square)
[![Android build](https://img.shields.io/github/actions/workflow/status/tnewman-afk/cairn/android.yml?branch=main&style=flat-square&label=android%20build)](../../actions/workflows/android.yml)
[![MIT](https://img.shields.io/badge/license-MIT-68907A?style=flat-square)](LICENSE)

**[Download](#download)** · **[What it does](#what-it-does)** · **[Sync](#sync-without-a-server)** · **[Security](#security)** · **[Manual](GUIDE.md)** · **[Build](#build)**

</div>

A cairn is a small stack of stones that marks the way. This one keeps your notes, passwords, cards
and login codes in one encrypted vault, on your phone and your computer. There is no account, no
server, no analytics and no ads.

<p align="center"><img src="docs/images/vault.png" width="92%" alt="The vault on Windows: a list of logins beside one that is open, with its password hidden and its login code counting down"></p>

<p align="center"><img src="docs/images/phone.png" width="92%" alt="Four Android screens: the password list with symbols for login codes and files, one login open, and the login codes page in the light and dark themes"></p>

<p align="center"><sub>The Windows and Android apps with a made-up vault.</sub></p>

> [!IMPORTANT]
> Cairn is a development preview and has had no independent security audit. There is no password
> reset: if you forget the master password, nobody can open the vault. Keep an encrypted backup.

## Download

| | File | Version |
|---|---|---|
| **Windows** 10/11, x64 | [Cairn-desktop-v0.6.0-windows-x64.exe](dist/Cairn-desktop-v0.6.0-windows-x64.exe) | 0.6.0 |
| **Linux** x64 | [Cairn-desktop-v0.6.0-linux-x64](dist/Cairn-desktop-v0.6.0-linux-x64) (`chmod +x` first) | 0.6.0 |
| **Android** 8 or later | [Cairn-v0.5.0.apk](dist/Cairn-v0.5.0.apk) | 0.5.0, without sync |

The desktop app is one file of 8 to 13 MB, with no installer. Checksums are in
[`dist/SHA256SUMS`](dist/SHA256SUMS). Windows SmartScreen may warn, because the preview isn't code-signed.

These files are older previews. Everything described here is in 0.8.0, which is in the source but has no
ready-made download yet: [build it](#build).
Builds from different signing keys can't update each other, so read [Install](GUIDE.md#install) before
replacing an app that already holds a vault.

## What it does

| | |
|---|---|
| **Vault** | Logins, cards, identities, documents, secure notes and custom items, with folders, tags, favourites and trash |
| **Login codes** | A full authenticator. Scan a QR code, read it from your screen, or move everything over from Google Authenticator. No password needed, and any code can be linked to a login |
| **Files** | Attach anything, up to 16 GB a file. Pictures, text and PDFs open inside the app |
| **Notes** | A plain, quiet editor with search and pinning, that saves as you type |
| **Generators** | Passwords, usernames, and passphrases from the 7,776-word EFF list |
| **Password health** | Finds reused, easily guessed and old passwords, all on the device |
| **History and Undo** | The last ten versions of every password, a trash, and Undo where it matters |
| **Moving in** | Imports NordPass and browser CSV files |
| **Moving about** | One encrypted backup file with your files inside, or QR codes shown on one screen and scanned by the other |
| **On Android** | Biometric unlock (Android 11+) with a hardware-backed key, and autofill that saves new logins and has the login code ready for the next step |
| **On Windows** | A Quick Search bar, and drag and drop for files |
| **Light and dark** | Follows your phone or computer, or stays as you like it |

## Sync without a server

Pair a phone and a computer once by checking that both show the same six digits. From then on they
find each other on your own Wi-Fi, or over a USB cable, whenever both are unlocked. A symbol on every page
tells you whether everything is synced, and one tap shows what is connected, what is waiting and what just moved.

```mermaid
sequenceDiagram
  participant P as Phone
  participant C as Computer
  P->>C: Encrypted handshake (Noise XX)
  Note over P,C: Both screens show the same six digits
  P->>C: Confirmed by you
  C->>P: Confirmed by you
  loop Whenever both are unlocked
    P->>C: What changed here
    C->>P: What changed there
  end
```

- Changes appear on the other device within about a second.
- Items merge one by one, so nothing is duplicated and what you delete stays deleted.
- If both devices changed the same item, the newest edit wins. The other password goes into history, and text both rewrote is kept as a second note.
- Files continue where they stopped if the connection drops.
- Connections outside private network addresses are refused. The master password is never sent.

How merging and pairing work in detail: [SYNC.md](SYNC.md).

## Security

| | |
|---|---|
| **Encryption** | AES-256-GCM over the whole vault, titles included, with a fresh nonce for every save |
| **Files** | A separate random key for each file, kept inside the vault |
| **Master password** | Argon2id with 64 MiB of memory and 3 passes. At least 12 characters, never stored |
| **Sync** | Noise XX: X25519 and ChaCha20-Poly1305, both sides authenticated |
| **Biometrics** | A key that can't leave the phone's secure hardware. Adding a fingerprint invalidates it |
| **Locking** | On screen-off, when the computer locks, and when idle |
| **Screen capture** | Blocked on Android where supported, and on Windows |
| **Clipboard** | Marked sensitive, and cleared after 30 seconds |

A phone or computer that is itself compromised can read an unlocked vault, whatever Cairn does. The
file format, threat model and limits are in [SECURITY.md](SECURITY.md), and test evidence is in
[VALIDATION.md](VALIDATION.md).

## Build

**Desktop.** Install Rust (stable), and on Windows the MSVC build tools:

```sh
cd desktop
cargo test --workspace
cargo build --release -p cairn
```

**Android.** Use JDK 17, Android SDK 35 and Build Tools 35.0.0. The project pins Android Gradle Plugin 8.10.1, Gradle 8.13 and the Gradle distribution checksum.

```sh
(cd desktop && cargo build --locked -p cairn-core --examples)
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest assembleRelease
```

Use `gradlew.bat` on Windows. Initial dependency downloads require a connection; the installed app does not. Output: `app/build/outputs/apk/debug/app-debug.apk`. The checked-in APK and its checksum are in `dist/`.

Signing keys and local build settings are excluded. Use a controlled signing/update process before production distribution. A build signed with another key cannot update an existing installation in place.

For updates to the checked-in preview, set `CAIRN_SIGNING_KEYSTORE` to the absolute path of the separately delivered `Cairn-development-signing.keystore` before building. See [SIGNING.md](SIGNING.md) for credentials and optional environment overrides. Without this setting, Android generates or uses the machine's default debug key.

The **Android build** GitHub Actions workflow runs the same tests, lint and package checks, plus user-flow checks on an Android 15 emulator for code and build changes on pushes and pull requests. Its `Cairn-ci-preview` artifact uses a disposable CI signing key and is intended for validation; use `dist/Cairn-v0.5.0.apk` for a preview with a retained update identity. Full reports are attached when Actions storage is available. Upload failures are reported separately from test/build results, with a warning and run summary. Test totals and lint counts remain in the run summary even when artifact storage is full.

## More

- [GUIDE.md](GUIDE.md): the full manual, from biometrics to moving a vault offline
- [CHANGELOG.md](CHANGELOG.md): what is new
- [Desktop app](desktop/README.md), [interface decisions](UI_DESIGN.md) and [signing](SIGNING.md)
- [Comparison with NordPass](NORDPASS_FEATURE_REVIEW.md)

## Licence and credits

[MIT](LICENSE). Bouncy Castle 1.86 and ZXing Core 3.5.4 provide runtime crypto/QR components. JUnit 4.13.2 and Robolectric 4.17 support tests. EFF's wordlist is under CC BY 4.0; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Licences are also available from Settings.

Copy was edited using [Peter Yang's No AI Slop](https://github.com/petergyang/no-ai-slop) and [Blader's Humanizer](https://github.com/blader/humanizer). Cairn has its own implementation and interface and is not affiliated with Nord Security.
