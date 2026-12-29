# Changelog

## 0.8.0-rc.1

Both devices need this version to sync with each other. Existing vaults open as they are.

**Login codes**
- Codes works as an authenticator of its own. Adding a code no longer needs a login, a password or anything else.
- Scan the QR code a site shows with the camera, choose a screenshot, or let the computer read it from the screen. Google Authenticator exports bring over every account at once.
- Link a code to any record, or let Cairn suggest the login it belongs to.
- Tap a code to copy it. A ring shows the time left and the next code appears for the last seconds.
- Keys are accepted the way sites hand them out: spaces, dashes, lower case, odd lengths, 7 digits, unusual periods and Steam.

**Files**
- Attach files of up to 16 GB, 100 per item. The limit was 1 MB each and 8 per item.
- Pictures, text and PDFs open inside the app. Drop files onto an item on the computer.
- Backups and shared copies include the files.

**Sync**
- Every page shows whether everything is synced. The sync page shows what is connected and how, what is waiting, what just moved, and what to do when something is wrong.
- Sync over a USB cable.
- Files sync too, and continue where they stopped.
- Fixed: after Wi-Fi dropped, the computer refused the phone for up to 45 seconds.
- Fixed: the computer picked a random port on every start when Windows had reserved the usual one, which broke saved addresses.
- Fixed: when both devices rewrote the same note, the older text was lost. It is now kept as a second note. Files from both sides are kept.
- Fixed: saving an item open on the computer could undo a change that had just arrived from the phone.

**Everywhere**
- Dark theme, on both apps.
- Lists show which items have a login code, files or a star, and offer the common actions without opening the item.
- Undo for Trash, removed files and links. Empty Trash.
- Search also looks at websites, services and file names, and points out matches in other sections. Lists can be sorted by name.
- A strength meter, clearer password health and a simpler generator.
- Vibration on copy, save and scan, which can be turned off.
- The idle lock can be set from 30 seconds to 10 minutes on Android.
- Autofill can save. After you type a login into an app or website, Android offers to save it to Cairn, which can add it, update the one you have or link it.
- Autofill can be searched, fills the username in forms that do not label it, and copies the login code for the next step.
- New items on the computer are stored with their first content, as on the phone, so backing out leaves nothing behind.
- Fixed: on Android a copied secret was never cleared once you had switched to another app.
