# Cairn navigation and folders

The primary jobs are finding saved information and saving intentional changes. Navigation should expose the collections people use, and typing should never manufacture password revisions.

## Chosen layout

Phones have five bottom destinations, **Vault, Folders, Notes, Codes and Tools**. At 600 dp and wider these become a scrollable rail. Settings and Lock use labelled icon buttons with 48 dp minimum targets. Subpages lead with Back and their title. The editor groups Done, Copy note, Pin, reading size and Delete in one toolbar that can wrap for larger text. Deletion requires confirmation.

Vault opens to Passwords. Open the menu beside the current category or tap the active Vault destination again. On phones the picker takes the whole usable window. The rest of the shell leaves layout and focus order until the picker closes. System insets are respected. Back or Escape returns to the previous list and search. Ctrl+B toggles the picker and Ctrl+F returns to search. Nine sections have distinct symbols, names and counts. The current section has a selected state and tinted background.

On Android, a leftward swipe within an undocked Vault list opens the full-screen picker. A rightward swipe there returns to the list. The gesture leaves the screen edges and the search box alone. Dragging shifts the page slightly and fades it. Releasing beyond the threshold brings in the new page over 230 ms. Short drags settle back in 150 ms. Disabling Android animations removes the motion and fade.

A landscape phone uses a grid when space permits. Android docks the section list only with at least 840 dp of width and 600 dp of height. A taller tablet can collapse that pane independently. Desktop windows dock the pane from 1,100 logical points, with a full-window picker below 720 points and a floating side pane between those widths. The desktop toolbar uses the active section as its heading.

## Folder browsing

- Folder home shows a searchable list of names and item counts, plus Unfiled. There is one New folder action.
- Opening a folder shows its actual items across types, a search field, Add existing items and New item. Item rows identify their type. Back from an item returns to the same folder.
- Add existing items uses a checked selection. Selected items move into this folder; deselected members move to Unfiled. Unselected items in other folders stay where they are.
- Items created here inherit the folder. Existing item details have Move to folder; the editor uses the same labelled chooser, with New folder available inside it.
- Rename and Delete appear once under Folder options, instead of repeating a management button stack for every folder. Delete confirms that items will move to Unfiled and preserves them.
- Names are trimmed, length-bounded and checked for case-insensitive duplicates. Rename updates every reference atomically. Existing vault folder names remain readable; no format migration is needed.

## Password saves and history

Other editor fields keep the 600 ms autosave. A changed password stays in memory, with one Save action fixed below the form and the save status beside it. Save and explicit history restore are deliberate commits; Save then shows the item's details, so the result is visible. An item with no saved password yet has nothing to protect, so its first password saves like the other fields. Only a changed committed password adds the previous saved value to history and updates its age; identical saves do nothing.

Every hidden field in the editor, and the master password on the lock screen, has Show/Hide. The password field offers Generate strong password in place. New items and notes are not stored until they have content: leaving an empty one creates nothing, and Save on an empty item asks for a name or details. Lists name an untitled item by its website or username.

When biometric unlock is enabled, Cairn opens the biometric prompt as soon as it comes to the foreground locked, once per visit; cancelling leaves the password field, and the manual Lock button does not re-prompt.

Back or a main-tab change with a pending password offers Save changes, Discard password or Keep editing. Locking scrubs unsaved password input and retains the committed password. Width changes preserve the draft in memory without committing it. The UI states these rules next to the save control. Existing history is retained.

## Interaction rules

- Keep the warm paper, green accent and serif headings. Use labels alongside navigation icons and an accessible selected state.
- Touch targets remain at least 44 dp. The phone bar retreats while the keyboard is open on Android 11+.
- Main navigation masks revealed fields. Ordinary backgrounding, idle timeout and screen-off still lock; file-picker handoffs retain the bounded session policy.
- Navigation is absent from locked and autofill gates. Navigation history contains destinations and search context, never passwords.

## Validation

Exercise folders with passwords, cards and notes; count, search, move, rename, delete, duplicate-name rejection, inherited folder on creation and Back context. Type several password fragments with autosave pauses, save once, save again, discard, lock and rotate. Check committed storage and history as well as the visible UI. Retain the existing cryptography, lifecycle, keyboard, file-picker and navigation checks.

## Desktop and sync

The Windows/Linux app keeps the same destinations in an 88 px rail with the same drawn icons, colours, serif headings and card shapes. Wide windows place the item list and the selected item side by side; narrow windows show one at a time with Back. The phone reaches sync from **Settings > Sync with computer**. The desktop reaches it from **Settings** or **Tools > Devices and sync**, and the page header shows whether a paired device is connected. Pairing shows the six-digit code large on both screens with **Codes match** and **Codes don't match**. Records open in an editor are not changed by sync until the editor closes.

## 0.8.0: one look, two themes

- Colours are roles, not constants (`Palette.java`, `theme::colour`). Text roles keep at least 4.5:1 contrast in light and dark; a test checks the pairs.
- A row answers three questions before it is opened: what it is (initial and name), which one (account, card ending, expiry) and what it holds (symbols for a login code, files and favourites). The symbols are also in the spoken description.
- Codes keep alphabetical order, so a code is always where it was. The whole row copies, as in other authenticators.
- Actions that can be undone happen at once and offer Undo. Only permanent or outward actions ask first.
- Sync status is a sentence with a next step, never a protocol error. Counts are per device.
