# Development signing

# Current signing key (0.5.1 onward)

Version 0.5.1 (code 7) and later are signed with a new key, alias `cairn`, certificate SHA-256 `38c155249f536851a1a33527eb22955f3ae517b02bce52cb9ca41eab304c7c3b`. It could not update the earlier 0.5.0 install, so that install was removed once. Later builds update in place.

The keystore is kept outside Git in `C:\Users\1thom\CairnKeys\` (`cairn-release.keystore`, `signing.env`); keep a private backup. Copies are stored as GitHub Actions secrets `CAIRN_KEYSTORE_BASE64`, `CAIRN_SIGNING_STORE_PASSWORD`, `CAIRN_SIGNING_KEY_PASSWORD` and `CAIRN_SIGNING_KEY_ALIAS`. Build locally with `CAIRN_SIGNING_KEYSTORE` pointing at the keystore (forward slashes), then `adb install -r app/build/outputs/apk/debug/app-debug.apk`.

If the local copy is unavailable, explicitly dispatch **Android build** with **signed_preview** enabled on the desired trusted branch. That job uses the Actions secrets, verifies the retained certificate above, removes the temporary keystore, and puts the APK and checksums in a **draft** release for private download/review. It does not publish a release. This avoids the Actions artifact-storage quota. Only this manually selected delivery job has `contents: write`; normal PR/push validation remains read-only and uses a disposable key. Never dispatch signed builds from unreviewed code.



The completed `dist/Cairn-v0.2.0.apk`, `dist/Cairn-v0.2.1.apk`, `dist/Cairn-v0.3.0.apk` `dist/Cairn-v0.4.0.apk` and `dist/Cairn-v0.5.0.apk` previews use this certificate SHA-256:

`27ba03c6d0773d4ced6b038c576946c9b99d91749ecbb50ade7e692ad42637ec`

The private key is retained separately as `Cairn-development-signing.keystore` in the owner's local delivery folder, outside Git. Keep a private backup of that file: future updates to this preview must reuse it. The development alias is `AndroidDebugKey`; store/key passwords are `android`. These defaults are for development and are not a production signing process. Never upload the keystore as a public artifact or commit it.

## Build an update with the retained key

Set `CAIRN_SIGNING_KEYSTORE` to the keystore's absolute path, then run the normal build. For example, in PowerShell with JDK 17 and Android SDK 35 configured:

```powershell
$env:CAIRN_SIGNING_KEYSTORE = 'C:\private\Cairn-development-signing.keystore'
.\gradlew.bat --no-daemon clean testDebugUnitTest lintDebug assembleDebug
```

The output is `app/build/outputs/apk/debug/app-debug.apk`, with application debugging disabled. Optional overrides are `CAIRN_SIGNING_STORE_PASSWORD`, `CAIRN_SIGNING_KEY_ALIAS` and `CAIRN_SIGNING_KEY_PASSWORD`. Without `CAIRN_SIGNING_KEYSTORE`, Gradle uses the machine's default debug keystore. GitHub Actions deliberately uses a disposable CI key; its artifacts cannot provide a stable update identity.

The completed APK was built and tested in GitHub Actions, then signed locally with the retained key. APK payload entries were checked against the CI artifact after signing.

Version 0.5.0 has version code 6 and the same certificate as the completed 0.2.0 (2), 0.2.1 (3) 0.3.0 (4) and 0.4.0 (5) builds. Android can update that installation in place; keep the installed app and open the newer APK. No vault format or master-password change is required.

## Earlier previews

The original 0.1.0 certificate was `d5d0fd4fe72ffade2257854ecbe95e9bc076da7d1613739396416b313f289e5f`; its key was lost in a temporary workspace reset. The interrupted 0.2.0 certificate was `b11c18375f8d116715a31efd79ea9fea3e922bb18a099370ad9b2a1a5e22415c`; its key was saved in ChatGPT's Library and was not available to this local build.

Android cannot update either of those previews with this APK. Export and verify an encrypted backup and its password before uninstalling, then install and restore. Uninstalling deletes local app data.

For production, use a controlled signing/update process and a separately secured release key. Never commit keystores, vaults, wrappers or passwords.
