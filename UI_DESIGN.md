# Navigation redesign

The primary task is finding and using saved information. Opening the password manager should show saved passwords immediately. Frequently used destinations should be visible while viewing or editing an item.

## Layouts considered

| Layout | Strength | Cost | Decision |
| --- | --- | --- | --- |
| Dashboard of large menu cards | Explains every category on first use | Each task starts with another menu choice; navigation disappears on deeper screens | Replace |
| Phone drawer / hamburger sidebar | Can hold many destinations | Hides the available pages and takes an extra tap; difficult to use one-handed | Avoid on phones |
| Visible bottom navigation, with a rail on wide screens | Five stable destinations, selected-state feedback, direct switching from details | Needs careful division between primary destinations and item types | Use |

## Structure

- **Vault:** opens saved passwords. Eight compact, labelled page tabs keep Passwords, Cards, Identities, Documents, Secure notes, Custom, Favourites and Trash visible. Each item type has its own list, search and contextual Add action; Trash exposes recovery and deletion.
- **Notes:** writing-focused list and editor, with one clear New note action.
- **Codes:** live verification codes and Copy code are visible on the list itself.
- **Tools:** labelled groups for everyday tools, organization, import and backup. Rows carry short explanations. Generator is a full page with Back and persistent navigation.
- **Settings:** opening-screen preference, biometric unlock, master-password change and licences. Short explanations replace large introductory paragraphs.

On phones the five destinations use a bottom bar. At 600 dp and wider, the same destinations move to a persistent 88 dp rail. This is a layout adaptation, without adding a hidden drawer or changing destination meanings.

## Interaction and visual rules

- Keep the existing warm paper, green accent and serif headings, with a smaller header so content gets more room.
- Selected destinations use colour, background and accessible selected state. Icons are accompanied by text.
- Navigation controls have at least 44 dp touch targets. Global navigation remains visible on item pages and retreats while the keyboard is open on Android 11+.
- Main-tab switches save valid edits, dismiss transient dialogs and mask revealed fields. Invalid edits keep the user in the editor with its existing error.
- Vault remembers the last item type within the unlocked session. Locking clears this context; password-manager startup begins with Passwords.
- Rotation switches between bar and rail without locking or losing valid edits. Wide layouts place all item tabs on one row when space permits.
- Android Back follows actual page history. Back from Generator returns to Tools; Back from an editor saves and returns to the item.
- Lock is available in top-level headers. Navigation disappears at the password gate. File-picker handoffs hide the entire app shell and retain the bounded timeout from 0.3.0.
- Authentication and autofill gates do not acquire the main navigation shell.

## Validation

Check the actual Android phone layout, keyboard behaviour, code list, selected tabs, nested Back, generator page, picker return and startup preference. Capture wide-screen rail and phone layouts. Verify that tab changes save drafts and mask revealed secrets, locking removes navigation, and the existing cryptography/lifecycle suite still passes.
