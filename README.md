# Cairn

Version 0.7.0 adds **Use an existing vault** on first launch on Windows and Android. Transfer directly from an unlocked phone or computer, compare the code on both screens, and keep the existing master password. No separate empty vault is needed. Optional Bluetooth Classic fallback on Windows and Android shares the same Cairn pairing as Wi-Fi. See [setup and Bluetooth instructions](SYNC.md).

Cairn is a native notes app and password manager with encrypted local storage, for Android and for Windows and Linux. Paired devices sync directly over your own Wi-Fi, with no server or account. Choose Notes or the password manager as the opening screen in **Settings > Open after unlock**. Use the persistent **Vault, Folders, Notes, Codes and Tools** navigation. Phones have a bottom bar; screens at least 600 dp wide have a visible side rail. Settings is directly accessible in the top-level page headers.

Android 8.0 or later. Optional biometrics need Android 11 or later and supported hardware. Version 0.5.0 is a development preview without an independent security audit.

## Windows and Linux

The desktop app in [desktop/](desktop/README.md) is a single native Rust executable with the same pages, look, vault format and security rules. Run [Cairn-desktop-v0.6.0-windows-x64.exe](dist/Cairn-desktop-v0.6.0-windows-x64.exe) on Windows 10/11 or [Cairn-desktop-v0.6.0-linux-x64](dist/Cairn-desktop-v0.6.0-linux-x64) on Linux (`chmod +x` first). No installer is needed. You can also build it with `cargo build --release -p cairn` in `desktop/`.

## Sync between phone and computer

Pair once by comparing a six-digit code on both screens. The first sync copies whatever each device is missing, without duplicates. After that, the devices connect whenever both are unlocked on the same network and exchange changes within a second. Edits, new items and deletions merge item by item; deletions stay deleted, and if both devices change the same item the newest edit wins while the other password is kept in history. Connections are encrypted and mutually authenticated (Noise XX: X25519, ChaCha20-Poly1305), limited to local network addresses, and never carry the master password. See [SYNC.md](SYNC.md) for setup, the merge rules and the security design.

## Install

Download [Cairn-v0.5.0.apk](dist/Cairn-v0.5.0.apk) and open it on your phone. Allow installation from the app used to open the file. Debugging is disabled; the APK uses a development signing key.

**Updating from the completed 0.2.0, 0.2.1, 0.3.0 or 0.4.0 build:** install this APK over the existing app. The signing certificate is unchanged and your local vault is retained. Do not uninstall to update. Version 0.5.0 gives Folders its own bottom-bar destination, searchable contents and item counts. Add or move saved items without going through Tools. Password changes require Save changes or Save and close; typing pauses do not add password history. Earlier navigation, biometric and file-picker fixes are retained.

**If you installed an earlier preview:** this completed build uses the retained signing certificate documented in [SIGNING.md](SIGNING.md). It differs from both the original 0.1.0 preview and the interrupted 0.2.0 build saved in ChatGPT's Library. Android cannot update either of those installations in place. First export an encrypted backup from the old app and verify that you have a complete, readable copy and its password. Only then uninstall, install this APK and choose **Open encrypted backup**. Uninstalling deletes local app data. The new app reads the original notes format. Saving uses the expanded format, which older versions cannot read.

Choose a unique master password of at least 12 characters. There is no account or password reset. Existing backups always require the password they were created with.

## Notes and password suite

Notes retain the original editor, search and pinning. Passwords supports logins, payment cards, identities, secure notes, documents and custom items. Passwords, card numbers, CVCs, PINs, IDs and custom secrets are hidden by default. Tap Show to reveal and Hide to mask immediately; automatic masking still occurs after 15 seconds.

Global navigation stays available from item details and editors. Switching pages saves valid non-password edits and masks revealed fields. An unsaved password prompts Save, Discard password or Keep editing before leaving. On Android 11+, the phone bar hides while the keyboard is open and returns when it closes. Settings remembers whether Notes or Vault opens after unlock. See [UI_DESIGN.md](UI_DESIGN.md) for the layout decisions.

The Folders tab shows named folders and Unfiled with counts. A folder can contain passwords, cards, notes and other item types together. Add existing items using a checked selection, create an item directly in the folder, or use Move to folder on an item. Folder options holds Rename and Delete. Duplicate names are rejected. Deleting a folder moves its items to Unfiled; it does not delete them.

The suite includes:

- Dedicated Passwords, Cards, Authenticator, Identities, Secure notes, Documents, Custom items, Favourites and Trash pages, plus search, folders and tags. Search uses titles, usernames, emails, folders and tags; it does not search secret fields.
- Password, passphrase and username generators using `SecureRandom`. Passphrases use the bundled 7,776-word EFF list, with 6–12 words.
- Ten previous deliberately saved password versions, with reveal, copy and restore. Typing pauses and repeated saves of the same value do not add revisions. Restoring a stored value does not change a website's password.
- Local review of reuse, short/common patterns and passwords over 90 days old. These are review flags, not breach detection or a strength guarantee.
- The Codes page displays live TOTP values directly, with a countdown and Copy code. Secrets remain encrypted at rest. Supports a Base32 secret or `otpauth://totp` URI: SHA-1/256/512, 6/8 digits and 30/60-second periods. Setup is entered or pasted; authenticator-secret QR scanning is not included.
- Encrypted attachments and document metadata, including expiry dates reviewed inside the app. No background date index or notifications.
- NordPass/browser CSV import with confirmation before merge, and explicit plaintext CSV export after master-password verification.
- Encrypted backups, QR transfer and individual encrypted item copies using a separate transfer password.
- Conservative native-app login autofill, with a fresh unlock and explicit selection for each request.

Android Back returns to the previous page and saves valid non-password edits. Pending password changes ask for a decision before leaving. At the first page it leaves the app, which locks the vault.

Non-password edits save after a 600 ms typing pause, on Back and before locking. A saved password changes only on explicit Save or a confirmed history restore; the first password typed into an item saves like any other field. Save shows the finished item. A new item or note is stored with its first content, so backing out of an empty one leaves nothing behind. Locking discards unsaved password input and retains the last deliberately saved password. Forced termination can lose the final unsaved keystrokes. Check the save status. A failed save during locking retains the last committed ciphertext and may lose the latest edit.

## Biometric unlock

After unlocking, open **Settings > Enable biometric unlock**, enter the master password again, then complete the system biometric prompt.

Cairn never saves the master password. A non-exportable Android Keystore AES key wraps the derived vault key. Enabling is refused if hardware-backed storage is unavailable. StrongBox is preferred; a trusted execution environment is the permitted fallback. Every cryptographic operation needs a strong biometric. Cairn does not accept the device PIN, pattern or password as a biometric fallback.

Biometrics add another local access route and extend trust to the phone's biometric/Keystore implementation. They leave the master password unchanged. Backups and transfers still need their original password. Adding a biometric invalidates the device key. Changing the master password rotates the salt/key and disables biometric unlock until enabled again. Physical-device validation remains necessary.

## Autofill and copying

Open **Tools > Android autofill** to select Cairn in Android settings. Each request opens the private authentication activity. Unlock and choose a login. First use requires confirming a link to the app's exact package name and signing certificate. A different certificate cannot silently inherit that link. Remove the link from the login details if it needs to change.

Only native Android login forms are supported. Browser/WebView autofill, automatic credential capture, payment/address autofill and passkeys are not included. A credential-provider implementation and website-origin verification need separate review.

Copying is explicit. Cairn warns before the first copy, marks clipboard data sensitive and tries to clear its own unchanged copy after 30 seconds. It preserves a later copy from another app. The timer is best effort while the process is alive; keyboards and other apps can access clipboard contents under Android's rules. The vault locks when you leave, while the copied value remains briefly available for pasting.

## Move or share offline

1. On the old phone choose **Tools > Encrypted backup / transfer > Show transfer codes** or save an encrypted `.cairn` backup.
2. On a fresh installation choose **Scan transfer codes** or **Open encrypted backup**.
3. Scan every frame or select the file, then enter the original master password.
4. Check the restored contents before deleting the old copy.

For an existing destination vault, use **Tools > Import encrypted Cairn file** or **Scan encrypted transfer codes**. Unlock the destination, enter the source password and confirm the preview. Existing UUIDs are skipped; items are never overwritten. This is a one-off copy/merge; for ongoing updates between your own devices, use Wi-Fi sync.

For one item, choose **Share an encrypted copy**, set a separate transfer password, then save a file or show its QR frames. Recipients can retain copies permanently. Offline copies cannot be revoked or made to expire.

QR codes carry ciphertext, public salt, nonce and format data. They contain no password or decryption key. Anyone who copies them can attempt offline password guesses. The limit is 128 frames of 600 ciphertext bytes each; use a file for larger vaults or attachments.

Cairn's file pickers and QR scanner retain the session for up to one minute. Returning within that window continues the operation without unlocking again. Screen-off, timeout or process death requires another unlock; imported encrypted files always need their original password. Background UI and revealed values are hidden during the handoff. Use local or USB storage for offline operation: other file-provider apps have their own connections. CSV and attachment exports expose plaintext to the selected destination. CSV excludes Trash, history and attachments; encrypted backup preserves the whole vault.

## Security and limits

AES-256-GCM encrypts the whole vault, including titles and metadata. Argon2id v1.3 uses 65,536 KiB, 3 iterations, 1 lane and a 256-bit key. Each save has a fresh random 96-bit nonce. Creation and master-password changes use a fresh 16-byte salt. The header is authenticated.

Cairn locks on ordinary backgrounding, screen-off, losing the top activity in multi-window mode and one idle minute. Only file pickers and the Cairn scanner launched by the unlocked vault receive the bounded one-minute handoff described above. It restricts screenshots/overlays where supported, excludes Android backups, stores ciphertext in private `noBackupFilesDir` and clears session-key arrays and interface text on lock. Android, the keyboard, `String` and the garbage collector may retain copies. A compromised phone or keyboard can read an unlocked vault.

There are no servers, accounts, analytics, ads or crash-reporting SDKs. Requested permissions are optional camera access, biometrics, hiding overlays and, from 0.6.0, Internet access for Wi-Fi sync. Android requires that permission to open any socket. Cairn uses it only to connect to paired computers at local network addresses, and only after you set up sync. No Bluetooth, location, Wi-Fi state, broad storage or notification permission is requested. The autofill service requires Android's binding permission.

Limits: 8 MiB per encrypted vault, 3,000 records including folders/Trash, 64 fields per item, 10 password-history entries, 8 attachments per item at 1 MiB each. Titles allow 240 UTF-16 units, notes 262,144, fields 16,384. CSV input is limited to 4 MiB and 3,000 data rows.

Read [SECURITY.md](SECURITY.md), [VALIDATION.md](VALIDATION.md) and the researched [NordPass feature comparison](NORDPASS_FEATURE_REVIEW.md).

## Build

Use JDK 17, Android SDK 35 and Build Tools 35.0.0. The project pins Android Gradle Plugin 8.10.1, Gradle 8.13 and the Gradle distribution checksum.

```sh
./gradlew clean testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows. Initial dependency downloads require a connection; the installed app does not. Output: `app/build/outputs/apk/debug/app-debug.apk`. The checked-in APK and its checksum are in `dist/`.

Signing keys and local build settings are excluded. Use a controlled signing/update process before production distribution. A build signed with another key cannot update an existing installation in place.

For updates to the checked-in preview, set `CAIRN_SIGNING_KEYSTORE` to the absolute path of the separately delivered `Cairn-development-signing.keystore` before building. See [SIGNING.md](SIGNING.md) for credentials and optional environment overrides. Without this setting, Android generates or uses the machine's default debug key.

The **Android build** GitHub Actions workflow runs the same tests, lint and package checks, plus user-flow checks on an Android 15 emulator for code and build changes on pushes and pull requests. Its `Cairn-ci-preview` artifact uses a disposable CI signing key and is intended for validation; use `dist/Cairn-v0.5.0.apk` for a preview with a retained update identity. Full reports are attached when Actions storage is available. Upload failures are reported separately from test/build results, with a warning and run summary. Test totals and lint counts remain in the run summary even when artifact storage is full.

Bouncy Castle 1.86 and ZXing Core 3.5.4 provide runtime crypto/QR components. JUnit 4.13.2 and Robolectric 4.17 support tests. EFF's wordlist is under CC BY 4.0; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). Licences are also available from Settings.

Copy was edited using [Peter Yang's No AI Slop](https://github.com/petergyang/no-ai-slop) and [Blader's Humanizer](https://github.com/blader/humanizer). Cairn has its own implementation and interface and is not affiliated with Nord Security.
