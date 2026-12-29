# Using Cairn

The full manual. For an overview, start with the [README](README.md).

**Android and desktop 0.8.0-rc.1 preview** · [Setup, transfer and release gates](PASSKEYS.md). Android 14+ and compatible packaged Windows 11 builds include native provider code. System phone QR is a separate option where supported. Use synthetic accounts until physical device and site validation is complete. Passkeys use your notebook master password and a separate .cairnkeys backup. Ordinary notebook backups and paired sync leave them out.

Android and desktop include **Use an existing vault** on first launch on Windows and Android. Transfer directly from an unlocked phone or computer, compare the code on both screens, and keep the existing master password. No separate empty vault is needed. Optional Bluetooth Classic fallback on Windows and Android shares the same Cairn pairing as Wi-Fi. See [setup and Bluetooth instructions](SYNC.md).

Cairn is a native notes app and password manager with encrypted local storage, for Android and for Windows and Linux. Paired devices sync directly over your own Wi-Fi, with no server or account. Choose Notes or the password manager as the opening screen in **Settings > Open after unlock**. Use the persistent **Vault, Folders, Notes, Codes and Tools** navigation. Phones have a bottom bar; screens at least 600 dp wide have a visible side rail. Settings is directly accessible in the top-level page headers.

Android 8.0 or later. Optional biometrics need Android 11 or later and supported hardware. This candidate has not had an independent security audit. The files in dist are older previews.

## Windows and Linux

Build the [desktop app](desktop/README.md) with `cargo build --release --locked -p cairn` in the desktop directory. Windows and Linux use a portable executable. For an isolated test, set `CAIRN_DATA_DIR` to a new, empty directory before starting the app.

## Sync between phone and computer

Pair once by comparing a six-digit code on both screens. The first sync copies whatever each device is missing, without duplicates. After that, the devices connect whenever both are unlocked on the same network and exchange changes within a second. Edits, new items and deletions merge item by item; deletions stay deleted, and if both devices change the same item the newest edit wins while the other password is kept in history. Connections are encrypted and mutually authenticated (Noise XX: X25519, ChaCha20-Poly1305), limited to local network addresses, and never carry the master password. See [SYNC.md](SYNC.md) for setup, the merge rules and the security design.

## Install

This candidate is for local testing. A debug-signed APK cannot update the retained-key Android preview. Keep your current installation and vault intact. Verify the signing certificate and version code before any in-place update. See [the certificate history](SIGNING.md). Never uninstall to work around a mismatch.

Choose a unique master password of at least 12 characters. There is no account or password reset. Existing backups always require the password they were created with.

## Notes and password suite

In Notes, select text and choose Copy or press Ctrl+C. **Copy note** copies the body exactly and uses the title if the body is empty. You can do this from Vault details and editors too. **Open in Notes** opens the same secure note. The **Aa** control cycles through reading sizes. Sort by title or recent edits and filter to pinned notes.

In Vault, swipe left across the phone list to open sections and right to return. You can also tap the menu beside the current section or tap the active Vault tab again. On phones the picker fills the screen. Back returns to the same filtered list. Tablets can dock sections alongside the list. **All items** searches non-secret metadata across categories. A wide window can keep the menu docked. Use Ctrl+B to toggle it, Ctrl+F for list search and Ctrl+L to lock. Settings lists the shortcuts.

Passwords supports logins, payment cards, identities, secure notes, documents and custom items. Passwords, card numbers, CVCs, PINs, IDs and custom secrets are hidden by default. Tap Show to reveal and Hide to mask immediately; automatic masking still occurs after 15 seconds.

Global navigation stays available from item details and editors. Switching pages saves valid non-password edits and masks revealed fields. An unsaved password prompts Save, Discard password or Keep editing before leaving. On Android 11+, the phone bar hides while the keyboard is open and returns when it closes. Settings remembers whether Notes or Vault opens after unlock. See [UI_DESIGN.md](UI_DESIGN.md) for the layout decisions.

The Folders tab shows named folders and Unfiled with counts. A folder can contain passwords, cards, notes and other item types together. Add existing items using a checked selection, create an item directly in the folder, or use Move to folder on an item. Folder options holds Rename and Delete. Duplicate names are rejected. Deleting a folder moves its items to Unfiled; it does not delete them.

The suite includes:

- Dedicated Passwords, Cards, Authenticator, Identities, Secure notes, Documents, Custom items, Favourites and Trash pages, plus search, folders and tags. Search uses titles, usernames, emails, folders and tags; it does not search secret fields.
- Password, passphrase and username generators using `SecureRandom`. Passphrases use the bundled 7,776-word EFF list, with 6–12 words.
- Ten previous deliberately saved password versions, with reveal, copy and restore. Typing pauses and repeated saves of the same value do not add revisions. Restoring a stored value does not change a website's password.
- Local review of reuse, short/common patterns and passwords over 90 days old. These are review flags, not breach detection or a strength guarantee.
- **Login codes.** Codes works as an authenticator on its own: no login or password is needed. Choose **Add code**, then scan the QR code a site shows, choose a screenshot, or type the setup key. On a computer Cairn can read the QR code straight from the screen, from a copied picture or from a file. Google Authenticator exports (**Transfer accounts > Export**) bring over every account at once. Tap a code to copy it. The ring shows the time left, and the next code appears for the last seconds. SHA-1/256/512, 6 to 8 digits, unusual periods and Steam codes work; counter-based (HOTP) codes do not.
- **Links.** A code can be linked to a login or any other record and then shows beside the password too. Cairn offers this when a new code matches a login. Unlinking or deleting the record keeps the code.
- **Files.** Attach any kind of file to any item, up to 16 GB each and 100 per item. Each is encrypted separately, so a large video does not slow the vault down. Pictures, text and (on Android) PDFs open inside Cairn. On a computer you can drop files onto an open item.
- **At a glance.** Lists mark items that have a login code, files or a favourite star. Press and hold a row, use its ⋮ button, or right-click on a computer, to copy a username, password or code without opening it.
- **Undo.** Moving an item to Trash, removing a file and linking a code can be undone from the message that appears.
- Document expiry dates, reviewed inside the app. There are no background notifications.
- NordPass/browser CSV import with confirmation before merge, and explicit plaintext CSV export after master-password verification.
- Encrypted backups, QR transfer and individual encrypted item copies using a separate transfer password.
- Native app and supported HTTPS browser login autofill, with a fresh unlock and explicit selection for each request. New and changed logins can be saved from the app or website you typed them into.

Android Back returns to the previous page and saves valid non-password edits. Pending password changes ask for a decision before leaving. At the first page it leaves the app, which locks the vault.

Non-password edits save after a 600 ms typing pause, on Back and before locking. A saved password changes only on explicit Save or a confirmed history restore; the first password typed into an item saves like any other field. Save shows the finished item. A new item or note is stored with its first content, so backing out of an empty one leaves nothing behind. Locking discards unsaved password input and retains the last deliberately saved password. Forced termination can lose the final unsaved keystrokes. Check the save status. A failed save during locking retains the last committed ciphertext and may lose the latest edit.

## Appearance and feedback

**Settings > Theme** follows the phone or computer, or stays light or dark. On Android a short vibration confirms copying, saving and scanning; turn it off in **Settings > Vibration feedback**.

## Biometric unlock

After unlocking, open **Settings > Enable biometric unlock**, enter the master password again, then complete the system biometric prompt.

Cairn never saves the master password. A non-exportable Android Keystore AES key wraps the derived vault key. Enabling is refused if hardware-backed storage is unavailable. StrongBox is preferred; a trusted execution environment is the permitted fallback. Every cryptographic operation needs a strong biometric. Cairn does not accept the device PIN, pattern or password as a biometric fallback.

Biometrics add another local access route and extend trust to the phone's biometric/Keystore implementation. They leave the master password unchanged. Backups and transfers still need their original password. Adding a biometric invalidates the device key. Changing the master password rotates the salt/key and disables biometric unlock until enabled again. Physical-device validation remains necessary.

## Autofill and copying

Open **Tools > Android autofill** to select Cairn in Android settings. On Android 11+ tap **Unlock Cairn** on Gboard or use the system autofill menu. Unlock with biometrics if enabled or enter your master password, then choose a login. For native apps, first use requires confirming a link to the app's exact package name and signing certificate. A different certificate cannot silently inherit that link. Remove the link from the login details if it needs to change.

After you sign in, sign up or change a password by hand, Android asks **Save to Cairn?** Tap **Save** and unlock Cairn to check the details first. Cairn suggests what to do: save a new login, update the one you have (the old password goes to its history), or link a login you already saved without an app or website. If it is already in Cairn, it says so and changes nothing. If you do nothing for two minutes the typed password is forgotten.

Some sites ask for the username and the password on separate pages. Cairn then sees only the password, so add the username on the save screen.

For browser logins, save the full HTTPS URL in the login. Cairn requires a supported browser with a matching release signature and an unambiguous HTTPS host reported for the form. Only logins for that exact host appear. Subdomains must match. WebViews in other apps, missing or mixed website identities, and card/address fill are unsupported. New-password forms are not filled, but can be saved. The separate passkey provider uses Credential Manager.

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

Cairn locks on ordinary backgrounding, screen-off, losing the top activity in multi-window mode and the idle time you choose in Settings (one minute by default). Only file pickers and the Cairn scanner launched by the unlocked vault receive the bounded one-minute handoff described above. It restricts screenshots/overlays where supported, excludes Android backups, stores ciphertext in private `noBackupFilesDir` and clears session-key arrays and interface text on lock. Android, the keyboard, `String` and the garbage collector may retain copies. A compromised phone or keyboard can read an unlocked vault.

There are no accounts, analytics, ads or crash-reporting SDKs. Android uses Internet permission for local connections and for direct HTTPS site association checks when you verify a native-app passkey request. It offers optional Bluetooth Classic connections to system-paired devices. Android 12 and later request Nearby devices access when you choose Bluetooth. Cairn does not request Bluetooth scanning, location or broad file access. Camera access, biometric unlock and overlay protection serve the corresponding local features.

Limits: 8 MiB per encrypted vault, 3,000 records including folders/Trash, 64 fields per item, 10 password-history entries, 100 files per item at up to 16 GB each, limited by free space. Files do not count towards the vault size. Titles allow 240 UTF-16 units, notes 262,144, fields 16,384. CSV input is limited to 4 MiB and 3,000 data rows.

Read [SECURITY.md](SECURITY.md), [VALIDATION.md](VALIDATION.md) and the researched [NordPass feature comparison](NORDPASS_FEATURE_REVIEW.md).
