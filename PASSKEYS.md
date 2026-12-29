# Cairn passkeys · 0.7.0-rc.6 preview

Use disposable accounts until system registration, recovery and real site sign-in have passed on the target devices. Keep another working sign-in method.

## Android

Open **Tools → Passkeys** or **Settings → Passkeys**. On a new phone the welcome page also has a Passkeys button. Android 14 or newer is needed to save and use a passkey through [Credential Manager](https://developer.android.com/identity/sign-in/credential-provider). Choose **Open provider settings**, enable Cairn if offered and return to check the status. Enabling autofill alone does not enable passkeys.

Create or restore a notebook in Cairn first. Start at the website or app, select its create-passkey option, choose Cairn and check the site and account. Enter your notebook master password to save. To sign in, choose Cairn, check the site, enter your master password and select the account. An unlocked notebook, biometrics grace period or unlocked screen never authorizes a signature by itself.

**Upgrading from RC4 or RC5** · If your existing passkeys used a different passphrase, enter it once when Cairn asks to link them. Changing the master password then updates the linked passkeys on that device. Keep the original password for older backups.

The provider uses Android framework APIs via AndroidX Credentials, without the Play Services adapter. Xiaomi's [HyperOS documentation](https://dev.mi.com/xiaomihyperos/documentation/detail?pId=1927) lists mainland China and international managers separately. On a mainland ROM check 智能密码管理 as well as system provider settings. A listed Xiaomi manager does not establish that a third-party provider can be enabled. A phone that lacks the chooser can still use Cairn's encrypted file transfer. Neither native use nor phone QR is guaranteed on that ROM.

### Android setup check

Open **Tools → Passkeys**. The two status lines refer to Cairn in the current Android profile. Android can combine both services in one settings row. The word “Passkeys” may be missing from that page. Android reports [passkey service status](https://developer.android.com/reference/android/credentials/CredentialManager#isEnabledCredentialProviderService(android.content.ComponentName)) separately from [autofill status](https://developer.android.com/reference/android/view/autofill/AutofillManager#hasEnabledAutofillServices()).

- **Passkey service On** means Android reports that the Cairn provider is enabled. A browser may still use another route.
- **Passkey service Off** with **Password autofill On** means Android confirms password filling but does not report the passkey service enabled. Check **Additional services** in the system provider screen. On HyperOS, try searching Settings for **Passwords and accounts**, **通行密钥** or **智能密码管理**. Return to Cairn to recheck. Some mainland ROMs may limit provider selection.
- **Couldn’t check** means the platform check failed. It does not establish that the service is disabled.

For a routing check, tap **Check browser handoff**, switch to one browser, attempt to create a test passkey and cancel the prompt. Return to this page within two minutes. Use one attempt at a time. The check observes create queries from any app in this profile. It cannot identify the caller, prove successful registration, force the browser to use the Android picker or change the phone's settings.

The check is off by default. While active it keeps only an in-memory stage and deadline. It records no site, username, credential data or request contents. Stop the check to clear it immediately. It stops observing after two minutes, and the result expires after two more minutes or when Android ends the process. If the check disappears after switching apps, retry without closing Cairn.

## Windows

Use **Tools → Passkeys**. A compatible Windows 11 build and a trusted, installed MSIX are needed for the native provider. Use **Register with Windows** once, then enable Cairn in Windows passkey settings. The desktop EXE on its own supports backup and phone sign-in guidance. The MSIX manifest uses a preview identity. Establish the approved publisher, package identity and provider RP identifier before distribution. See the [Windows plug-in sample and SDK requirements](https://learn.microsoft.com/en-us/samples/microsoft/windows-classic-samples/passkeymanager/).

For a phone sign-in, choose the site's passkey option, select another device in the Windows or browser prompt, and choose a phone or tablet. Scan the displayed code with the phone camera, choose Cairn if offered and verify the requested site. Keep both devices nearby, online and with Bluetooth enabled. The OS generates the code for that particular request. Cairn's pairing scanner and encrypted transfer QR codes are separate. See [Microsoft's QR guidance](https://support.microsoft.com/en-gb/accounts-billing/security/troubleshoot-signing-in-with-a-passkey). There is no browser extension or standalone Cairn QR authenticator.

## Move passkeys

1. On the source open Passkeys and choose **Back up passkeys**. Select a new file in a trusted location. Enter the notebook master password. Wait for readback verification.
2. Move the encrypted .cairnkeys file. Keep the password used at export separately. Anyone with both can use the credentials.
3. On the destination choose **Restore from backup**. Enter the destination notebook master password. Supply the password used when the backup was made if it differs. Confirm the merge.
4. Test a fresh sign-in before retiring the original device. Restoring copies the key. It does not revoke the original or old backups. Revoke a compromised credential at the website and enroll a new one.
5. Repeat the backup after new enrollments. The notebook backup, CSV, note transfer codes, Bluetooth and Wi-Fi sync do not carry passkeys. Existing hardware-bound or other providers' credentials cannot be converted by opening a Cairn backup. Register a new Cairn passkey at each site instead.

## Format and trust boundaries

The local passkeys.cairnkeys store uses a CAIRN001 envelope with the notebook salt and a fresh AES-GCM nonce. Its encryption key is HMAC-SHA256 of the ASCII label Cairn/local-passkeys/v1 under the Argon2id-derived notebook key. During rotation, Cairn stages the encrypted passkeys before writing the notebook. The committed notebook salt identifies which copy to use after an interruption. Portable exports use the same envelope with an independent random salt, 64 MiB Argon2id derivation from the master password and a fresh nonce. Use the backup command for transfer. There is no change to notebook or sync formats. Plaintext starts with CRNKEY01 followed by a big-endian u16 count up to 500. Each entry has two u16-length UTF-8 fields (ASCII RP ID, account label), a u8-length user handle of 1–64 bytes, 32-byte credential ID, a byte for backup state and a 32-byte big-endian P-256 private scalar. The importer checks authentication, bounds, duplicate IDs, conflicts, scalar domain and trailing data before committing. The same ID, RP, handle and signing key merge once. Restored entries are marked backed up.

The supported subset is discoverable ES256, none attestation, backup eligibility, zero counters and explicit user verification with the notebook master password. Review against [WebAuthn](https://www.w3.org/TR/webauthn-3/) before release. There is no enterprise attestation, PRF, hardware binding, related-origin delegation, password reset, automatic passkey sync or passkey deletion UI in this preview.

Android queries offer generic entries only. Privileged browser origins require a release signing identity from a curated subset of the [published Android list](https://www.gstatic.com/gpm-passkeys-privileged-apps/apps.json) and an HTTPS origin within the RP domain. Native Android sign-in checks the installed package signing history against the requested domain's direct HTTPS Digital Asset Links document, without redirects, before opening the vault. This may require internet access and discloses the verification request to that domain. The bundled Mozilla public suffix list includes private rules. Refresh from https://publicsuffix.org/list/public_suffix_list.dat with python validation/normalize_suffixes.py PATH_TO_LIST and review changes to both lists before release.

Windows checks packaged identity, enabled state and the OS signature on the encoded request using the Windows operation public key. Each activation accepts one CTAP request and uses a protected window and a fresh master password check. Windows Hello integration is not included. The app does not register on launch, enable providers or change OS policy. File locking serializes provider and desktop changes.

## Deployment gates

- Perform independent review of request verification, CTAP/CBOR responses, consent, cancellation, memory handling and the backup format. Test failed writes, interrupted saves, wrong passwords, old backups and conflicting imports. Keep a recovery account.
- Run end-to-end creation and assertion from a trusted browser and a correctly linked native app, plus rejection from an unlinked app. Exercise multiple accounts, lock, background, cancel, screen rotation, connectivity loss, exclusions and restore on a second phone.
- On a physical HyperOS 4 mainland China build record model, OS and Android API, actual provider chooser, browser and scanner availability. Test with the shipped system components and without installing Google services. Confirm phone QR separately. If absent, document that combination as unsupported.
- On a clean Windows 11 machine use an authorized signed package. Check packaged COM activation, Windows settings, cancel and timeout, OS operation signature validation, real site registration and authentication, and the alternate system QR flow. Verify recovery between signed Android and Windows installations, including app upgrades and package data paths.
- Sign only after these checks and review. Do not deploy unsigned packages or test-signed APKs as production releases.
