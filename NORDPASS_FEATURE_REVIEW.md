# NordPass feature review

Reviewed against NordPass's official personal/business feature pages and support material on 21–22 October 2026. Cairn keeps its AES-256-GCM/Argon2id design and paper/green notes interface. This compares capabilities; it does not claim security equivalence, full interchange compatibility or feature parity.

| Reference capability | Cairn 0.2.0 |
| --- | --- |
| Passwords, cards, personal information, secure notes | Offline typed records; secrets masked by default |
| Documents and attachments | Encrypted files, document metadata and in-app expiry review |
| Custom fields | Visible or hidden fields on each item |
| Folders, search and organisation | Type filters, flat folders, tags, favourites, Trash and nonsecret search |
| Generator | Local passwords, EFF passphrases and usernames |
| Password history | Ten prior versions with copy/restore |
| Authenticator | Local TOTP; manual secret/URI setup |
| Biometrics and autolock | Opt-in hardware-backed strong-biometric key wrapping; lifecycle/idle lock |
| Password health | Local reuse/common-pattern/age flags; no external breach data |
| Import/export | NordPass/browser CSV, encrypted backups, explicit plaintext text export |
| Sharing | Separate-password encrypted item copies by QR/file; copies cannot be recalled |
| Multiple devices | Manual QR/file copying and merge; no continuous sync |
| Emergency access | A tested encrypted backup and separately entrusted password can support a physical handover plan; no timed delegation |
| Email masking | Store existing aliases as usernames; alias creation/forwarding needs a mail service and is excluded |
| Breach/dark-web monitoring | Excluded: current monitoring needs external data |
| Cloud sync/web vault | Excluded from the server-free design |
| Revocable links/shared-folder permissions | Excluded: recipients can retain offline copies |
| Passkeys | Deferred: offline signing is possible, but a credential-provider implementation needs its own origin/security review |
| Autofill/autosave | Native Android login fill only, exact package/certificate links and explicit choice. Web/WebView, automatic capture and card/address fill deferred |
| Document reminders/OCR/card scanning | In-app dates only; background notifications and scanning not implemented |
| Desktop/browser extensions | Outside this Android build |
| Server-account MFA/recovery/security-key login | No Cairn account; the master password is portable, biometrics are local |
| Business admin, groups, SSO/SCIM, roles, policies, activity/audit reports, sharing hub and integrations | Excluded: require organisational identity/server infrastructure |

NordPass's pages differ on which plans include the authenticator. No vendor subscription entitlement is used here. Cairn's health checks are bounded heuristics and do not reproduce a proprietary scoring algorithm. CSV supports the published columns and retains unknown columns as hidden custom fields where possible; it does not promise full NordPass history/attachment interchange.

Primary references:

- [Personal features](https://nordpass.com/features/personal/)
- [Business features](https://nordpass.com/features/)
- [Free/Premium capabilities](https://support.nordpass.com/hc/en-us/articles/360006700458-Premium-vs-Free-version-of-NordPass)
- [CSV columns and import preview](https://support.nordpass.com/hc/en-us/articles/360002377217-How-to-organize-CSV-file-for-import-to-NordPass)
- [Custom fields](https://support.nordpass.com/hc/en-us/articles/13323795030289-How-to-add-Custom-Fields-to-your-items)
- [Password history](https://support.nordpass.com/hc/en-us/articles/9805570155281-How-to-use-NordPass-password-history-feature)
- [Documents](https://support.nordpass.com/hc/en-us/articles/36113158693393-How-to-add-and-manage-documents-in-NordPass)
- [Attachments](https://support.nordpass.com/hc/en-us/articles/43785604725137-Attach-files-to-NordPass-items-on-Mobile)
- [Authenticator](https://nordpass.com/nordpass-authenticator/)
- [Emergency access](https://support.nordpass.com/hc/en-us/articles/5691777958929-How-to-give-Emergency-Access-in-NordPass)
