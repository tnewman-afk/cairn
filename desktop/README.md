# Cairn for Windows and Linux

The desktop edition of Cairn: the same encrypted notes and password vault as the Android app, with the same look, file format and security rules. It syncs over Wi-Fi or a USB cable, with optional Bluetooth fallback on Windows. See [setup instructions](../SYNC.md).

The app uses Rust and egui with OpenGL. Windows builds also compile the C++ packaged COM provider using MSVC and Windows SDK 10.0.26100.7175 or later. Run windows/package.ps1 after building the release executable to prepare an unsigned MSIX. The standalone executable includes phone QR instructions and encrypted backup transfer. Windows needs a trusted installed package for native passkey registration. See [passkey setup and limitations](../PASSKEYS.md).

## Windows Quick Search preview

Open **Settings → Quick Search**. Closing to the notification area, minimising there and enabling a shortcut are independent and off by default. Right-click the tray icon for Open Cairn, Quick Search, Lock and Exit. Lock when minimised also applies to hiding in the tray. Leave that protection on for an immediate lock. Turning it off permits reuse of an unlocked session until manual, Windows session or idle lock. The panel does not reset the idle timer.

The suggested shortcut is **Ctrl+Alt+Space**. Choose Space or a letter with one of the listed modifier combinations. Windows registers only the chosen chord. Cairn uses no keyboard hook. Alt or Ctrl+Alt alone would interfere with ordinary modifier use. If a chord is unavailable, choose another and enable again. A locked invocation brings up the normal unlock screen. Invoke again after unlocking.

The bar opens empty. Type for up to four suggestions or use the chevron (Ctrl+Down) to browse all logins, eight rows at a time. Clearing the query or hiding the panel resets results. The frosted border uses the Windows backdrop when supported and a solid fallback otherwise. The panel opens centred one fifth down the foreground display's work area. Drag the Cairn mark to move it until you hide it. Search titles, usernames, email, domains, folders and tags. Use Up/Down to select, Enter to edit, Tab to move between actions and Esc to go back or hide. Fill a replacement password only to change it. Ctrl+S saves. Use Open full from the results for other fields. If sync changes the vault during an edit, go back and reopen the login. Lock clears the panel and discards its unsaved changes. Only the preferences are written to quick-settings.txt. The standalone preview uses the same default data path as Cairn. Set CAIRN_DATA_DIR to a disposable directory when testing.

### Record menus

Right-click a record in Vault, Folders, Codes or Notes. A focused card also supports Shift+F10. Login menus offer copy actions for available fields and valid linked authenticator codes. Note copy uses the current draft, falling back to its title if empty. Move to Trash requires confirmation. Right-click a trashed item to restore it.

## Run

Windows 10/11 (x64): run `cairn.exe` from the **Desktop build** workflow artifact, or build it yourself (below). Windows SmartScreen may warn because the preview is not code-signed.

CI validates tests, release builds and checksums even when GitHub's artifact storage quota prevents downloads. Upload failures appear as warnings in the run summary. In that case, use a retained preview in `dist/` or build the desired commit locally.

Linux (x64, X11 or Wayland, OpenGL 2+): run `cairn`. File dialogs use the desktop portal (`xdg-desktop-portal`), which current GNOME and KDE desktops provide.

Your vault is stored in:

- Windows: `%LOCALAPPDATA%\Cairn\vault.cairn`
- Linux: `~/.local/share/cairn/vault.cairn` (folder mode 700, files 600)

`sync.cairn` (sync identity and paired devices) and `settings.txt` (non-secret preferences) live beside it. Set `CAIRN_DATA_DIR` to use another folder.

## Moving in

- **First launch:** choose **Use an existing vault**. On your phone or other computer, unlock Cairn and choose **Set up another device** in sync settings. Enter its transfer address (or select Bluetooth on Windows), compare the code on both screens, then unlock here with the same existing password. No separate empty vault is created. Both apps need 0.7.0 or newer.

- **From your phone:** create a notebook on the computer, then pair it with the phone (**Settings > Devices and sync**). Everything copies across and stays in step. See [SYNC.md](../SYNC.md).
- **Or from a backup:** on the first screen choose **Open encrypted backup** and pick a `.cairn` file saved by the phone. It opens with the phone's master password.

## What matches the phone

- Same pages and wording: Vault (Passwords, Cards, Identities, Documents, Secure notes, Custom, Favourites, Trash), Folders, Notes, Codes and Tools, with Settings in the page header. On wide windows the list and the item sit side by side.
- Same palette, Noto Serif headings, Roboto text and rounded cards, rendered from the phone's colour values and icon geometry.
- Same vault format: `CAIRN001`, Argon2id v1.3 (64 MiB, t=3, p=1), AES-256-GCM with the header authenticated, and the expanded record format with the same limits. Files move between devices either way.
- Secrets hidden until **Show**, re-masked after 15 seconds. **Copy** warns first, keeps the value out of Windows clipboard history and cloud clipboard (and KDE's history), and clears Cairn's own copy after 30 seconds.
- Passwords change only on **Save changes** or **Save and close**; leaving with an unsaved password asks Save, Discard or Keep editing. Other fields save after a 600 ms pause. Ten-version password history.
- Generators (EFF word list), login codes with or without a login, read from the screen, a picture or a key, password health, document due dates, folders, encrypted files up to 16 GB with drag and drop, NordPass/browser CSV import, verified CSV export, encrypted backups and encrypted item copies.

## Finding and copying notes

Use **Sections** or Ctrl+B in Vault. Ctrl+1 through Ctrl+5 switch pages and Ctrl+L locks. In Notes, Ctrl+N creates a draft and Ctrl+S saves it. Select text and press Ctrl+C, or use **Copy note** to copy the body. A title-only note copies its title. The first copy asks for confirmation. Cut is disabled so cancellation cannot remove a selection. Searching Vault never examines note bodies or passwords.

## Desktop security

On Windows, optional Bluetooth Classic fallback uses the same authenticated device identity as Wi-Fi. Pair in system Bluetooth settings, then enable fallback in Cairn on both devices. Wi-Fi is tried first when connecting. Linux currently uses Wi-Fi. See [SYNC.md](../SYNC.md) for first-run setup and transport details.

- Locks when the computer locks (Windows), when minimised (optional), after 1–30 idle minutes (default 5) and on **Lock**. Locking drops the key and records from memory (zeroised where Rust owns the bytes) and stops sync.
- On Windows the window is excluded from screenshots, recordings and screen sharing (`WDA_EXCLUDEFROMCAPTURE`), like the phone's secure window. Linux has no equivalent.
- Unlock attempts back off after failures. Writes go to a temporary file that is synced and renamed, then read back and compared, with recovery from an interrupted rename.
- Copy and cut are disabled in password fields.

The same limits apply as on the phone: a compromised computer or a malicious program running as you can read an unlocked vault, and the operating system, graphics driver and input methods may keep copies of text. See [SECURITY.md](../SECURITY.md).

## Build

Install Rust (stable, via rustup). On Windows the MSVC build tools are required.

```sh
cd desktop
cargo test --workspace
cargo build --release -p cairn
```

The binary is `target/release/cairn(.exe)`. Linux builds need no system development packages: windowing, OpenGL, clipboard and dialogs are loaded at run time.

Layout:

- `crates/cairn-core`: vault format, crypto, tools, CSV, TOTP and the sync engine (Noise channel, discovery, merge, pairing). No interface code.
- `crates/cairn-desktop`: the egui application.
- `testdata`: fixtures shared with the Android tests (Noise vectors, a record and a vault written by Rust).
