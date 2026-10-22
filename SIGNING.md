# Development signing

The APK uses a development certificate with SHA-256:

`b11c18375f8d116715a31efd79ea9fea3e922bb18a099370ad9b2a1a5e22415c`

The private key is retained separately as `Cairn-development-signing.keystore` for future preview updates. It is excluded from this repository. The conventional development alias is `AndroidDebugKey`; store/key passwords are `android`. The file itself must remain private. These defaults are for development and are not a production signing process.

Future preview builds must explicitly reuse this key to update the installation in place. A fresh Android build environment otherwise generates another debug key. The first 0.1.0 preview used a different key, which was lost in a workspace reset; that installation needs a verified encrypted backup, uninstall/reinstall and restore as described in README.

For production, use a controlled signing/update process and a separately secured release key. Never commit keystores, vaults, wrappers or passwords.
