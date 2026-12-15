package app.cairn.notes;

import android.app.*;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;
import android.provider.OpenableColumns;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

final class PasswordSuite {
  private final MainActivity h;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private String filter = "login", folder = "", query = "", detailId = "";
  VaultDrawer drawer;
  boolean sectionsExpanded = true;
  private TextView results;
  private int limit = 50;
  private String vaultSection = "login";
  private int screen = 1;
  private LinearLayout list;
  private Note draft;
  /** A new item that has not been stored yet; it joins the vault with its first content. */
  private Note fresh;
  /** True while the edited item had no committed password, so typing one cannot lose history. */
  private boolean openPassword;
  private final List<Runnable> secretMasks = new ArrayList<>();
  private final List<Runnable> codeTicks = new ArrayList<>();
  private final Map<String, EditText> inputs = new LinkedHashMap<>();
  private EditText title, body, tags;
  private Button folderInput;
  private String folderQuery = "";
  private TextView saveStatus;
  private boolean binding, dirty;
  private List<Note> previewItems;
  private Pending pending;
  private String pickingItem = "", pickingAttachment = "";
  private List<String> words;
  private static final String[] TYPES = {"login", "card", "identity", "note", "document", "custom"};
  private static final int CSV_IMPORT = 31,
      VAULT_IMPORT = 32,
      ATTACH_IMPORT = 33,
      ATTACH_EXPORT = 34,
      CSV_EXPORT = 35,
      QR_IMPORT = 36;

  private static final class Pending {
    final int kind;
    final Uri uri;
    final String item, attachment;

    Pending(int kind, Uri uri, String item, String attachment) {
      this.kind = kind;
      this.uri = uri;
      this.item = item;
      this.attachment = attachment;
    }
  }

  PasswordSuite(MainActivity h) {
    this.h = h;
  }

  void onPageChange() {
    drawer = null;
    results = null;
    list = null;
    limit = 50;
    hideRevealed();
    secretMasks.clear();
    handler.removeCallbacksAndMessages(null);
    codeTicks.clear();
    if (draft != null) {
      binding = true;
      scrubEditor();
      binding = false;
      draft.clear();
      draft = null;
    }
    inputs.clear();
    dirty = false;
  }

  void onLock() {
    onPageChange();
    clearPreview();
    fresh = null;
    openPassword = false;
    query = "";
    folderQuery = "";
    folder = "";
    filter = "login";
    vaultSection = "login";
    detailId = "";
  }

  void destroy() {
    onLock();
    worker.shutdownNow();
  }

  private void scrubEditor() {
    if (title != null) title.setText("");
    if (body != null) body.setText("");
    if (tags != null) tags.setText("");
    for (EditText e : inputs.values()) e.setText("");
    title = null;
    body = null;
    tags = null;
    folderInput = null;
    saveStatus = null;
  }

  private void clearPreview() {
    if (previewItems != null) previewItems.forEach(Note::clear);
    previewItems = null;
  }

  private Note find(String id) {
    for (Note n : h.notes) if (n.id.equals(id)) return n;
    return null;
  }

  /** The stored item, or the new one still waiting for its first content. */
  private Note editable(String id) {
    Note n = find(id);
    return n != null ? n : fresh != null && fresh.id.equals(id) ? fresh : null;
  }

  private static boolean empty(Note n) {
    if (!n.title.trim().isEmpty() || !n.body.trim().isEmpty() || !n.tags.trim().isEmpty())
      return false;
    if (!n.attachments.isEmpty()) return false;
    for (String value : n.fields.values()) if (!value.trim().isEmpty()) return false;
    return true;
  }

  /** A name for lists and headings, falling back to what identifies the item. */
  private String displayName(Note n) {
    if (!n.title.trim().isEmpty()) return n.title;
    for (String key : new String[] {"url", "username", "email", "full_name", "cardholdername"})
      if (!n.field(key).trim().isEmpty()) return n.field(key);
    return "Untitled " + typeName(n.type).toLowerCase(Locale.ROOT);
  }

  private String typeName(String type) {
    switch (type) {
      case "login":
        return "Login";
      case "card":
        return "Card";
      case "identity":
        return "Identity";
      case "document":
        return "Document";
      case "custom":
        return "Custom item";
      case "folder":
        return "Folder";
      default:
        return "Secure note";
    }
  }

  private String label(String key) {
    switch (key) {
      case "url":
        return "Website";
      case "username":
        return "Username or email";
      case "password":
        return "Password";
      case "totp":
        return "Authenticator key (optional)";
      case "cardholdername":
        return "Cardholder";
      case "cardnumber":
        return "Card number";
      case "expirydate":
        return "Expiry (MM/YY)";
      case "cvc":
        return "CVC (optional)";
      case "pin":
        return "PIN (optional)";
      case "zipcode":
        return "Postcode";
      case "full_name":
        return "Full name";
      case "phone_number":
        return "Phone number";
      case "address1":
        return "Address";
      case "address2":
        return "Address line 2";
      case "idnumber":
        return "ID / passport number";
      case "documentexpiry":
        return "Expiry date (YYYY-MM-DD)";
      case "documenttype":
        return "Document type";
      default:
        return key.startsWith("secret:")
            ? key.substring(7)
            : key.startsWith("text:")
                ? key.substring(5)
                : key.isEmpty() ? "Field" : Character.toUpperCase(key.charAt(0)) + key.substring(1);
    }
  }

  private void header(String title) {
    h.managerMode();
    h.startPage();
    h.scrollPage();
    h.pageHeading(h.page, title);
  }

  private void nav(Runnable action) {
    if (!confirmPasswordBeforeLeaving(() -> nav(action)) && flush()) action.run();
  }

  private boolean storeCandidate(Note candidate) {
    int index = -1;
    Note old = null;
    for (int i = 0; i < h.notes.size(); i++)
      if (h.notes.get(i).id.equals(candidate.id)) {
        index = i;
        old = h.notes.get(i);
        break;
      }
    if (index < 0) h.notes.add(candidate);
    else h.notes.set(index, candidate);
    try {
      h.persist();
      if (old != null) old.clear();
      return true;
    } catch (Exception e) {
      if (index < 0) h.notes.remove(candidate);
      else h.notes.set(index, old);
      candidate.clear();
      return false;
    }
  }

  private boolean transaction(Consumer<List<Note>> edit) {
    List<Note> old = new ArrayList<>(h.notes), updated = new ArrayList<>();
    for (Note n : old) updated.add(n.copy());
    try {
      edit.accept(updated);
      h.notes.clear();
      h.notes.addAll(updated);
      h.persist();
      old.forEach(Note::clear);
      return true;
    } catch (Exception e) {
      h.notes.clear();
      h.notes.addAll(old);
      updated.forEach(Note::clear);
      h.notice(
          "Could not save changes",
          "Check storage and the 8 MiB vault limit. Your previous committed vault is intact.");
      return false;
    }
  }

  /** The item open in the editor, which sync leaves alone until it closes. */
  String editingId() {
    return draft == null ? null : draft.id;
  }

  boolean flush() {
    return saveChanges(false);
  }

  String pendingPassword() {
    EditText input = inputs.get("password");
    if (draft == null || input == null || openPassword) return null;
    String value = input.getText().toString();
    return value.equals(draft.field("password")) ? null : value;
  }

  void restorePendingPassword(String value) {
    if (value != null && draft != null && inputs.containsKey("password"))
      inputs.get("password").setText(value);
  }

  boolean confirmPasswordBeforeLeaving(Runnable action) {
    if (pendingPassword() == null) return false;
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Save password changes?")
            .setMessage(
                "Your password has not been changed yet. Save it now, or discard this password"
                    + " edit. Other fields save automatically.")
            .setNeutralButton("Keep editing", null)
            .setNegativeButton(
                "Discard password",
                (d, w) -> {
                  d.dismiss();
                  if (!h.isUnlocked() || draft == null) return;
                  binding = true;
                  inputs.get("password").setText(draft.field("password"));
                  binding = false;
                  action.run();
                })
            .setPositiveButton(
                "Save changes",
                (d, w) -> {
                  d.dismiss();
                  if (saveChanges(true)) action.run();
                })
            .create());
    return true;
  }

  private boolean saveChanges(boolean explicit) {
    if (draft == null || !h.isUnlocked()) return true;
    boolean stored = find(draft.id) != null;
    if (!dirty && stored && !(explicit && pendingPassword() != null)) return true;
    handler.removeCallbacks(autosave);
    Note n = draft.copy();
    n.title = title.getText().toString();
    n.body = body.getText().toString();
    n.tags = tags.getText().toString();
    n.folder = draft.folder;
    for (Map.Entry<String, EditText> e : inputs.entrySet()) {
      String value = e.getValue().getText().toString();
      if (!e.getKey().equals("password")) n.fields.put(e.getKey(), value);
      else if (openPassword) {
        // First password for this item: nothing saved is replaced, so it saves like other fields.
        if (!value.equals(n.field("password"))) {
          n.fields.put("password", value);
          n.passwordChanged = System.currentTimeMillis();
        }
      } else if (explicit) n.changePassword(value);
    }
    if (!stored && empty(n)) {
      n.clear();
      dirty = false;
      if (saveStatus != null) {
        saveStatus.setTextColor(explicit ? MainActivity.RED : MainActivity.MUTED);
        saveStatus.setText(explicit ? "Add a name or some details first." : "Not saved yet");
      }
      return !explicit;
    }
    String totp = n.field("totp");
    if (!totp.isEmpty())
      try {
        new Totp(totp);
      } catch (IllegalArgumentException e) {
        n.clear();
        status("Not saved: the authenticator key is not valid. Fix or clear it.", true);
        return false;
      }
    n.modified = System.currentTimeMillis();
    if (storeCandidate(n)) {
      draft.clear();
      draft = n.copy();
      dirty = false;
      if (fresh != null && fresh.id.equals(draft.id)) fresh = null;
      status(
          pendingPassword() == null ? "Saved on this phone" : "New password not saved · tap Save",
          false);
      return true;
    }
    status("Not saved. Check storage or shorten this item.", true);
    return false;
  }

  private void status(String message, boolean problem) {
    if (saveStatus == null) return;
    saveStatus.setTextColor(problem ? MainActivity.RED : MainActivity.MUTED);
    saveStatus.setText(message);
  }

  /** Save commits everything, including a changed password, and shows the finished item. */
  private void saveAndShow() {
    if (draft == null) return;
    String id = draft.id;
    if (!saveChanges(true)) return;
    h.hideKeyboard();
    h.replacePage("details", id);
    details(id);
  }

  private final Runnable autosave = this::flush;
  private final MainActivity.SimpleWatcher watcher =
      new MainActivity.SimpleWatcher() {
        public void afterTextChanged(Editable e) {
          if (binding || draft == null) return;
          dirty = true;
          status(pendingPassword() == null ? "Saving…" : "New password not saved · tap Save", false);
          handler.removeCallbacks(autosave);
          handler.postDelayed(autosave, 600);
        }
      };

  void hideRevealed() {
    for (Runnable hide : secretMasks) hide.run();
  }

  String[] navigationContext() {
    return new String[] {filter, folder, query};
  }

  void restoreContext(NavigationHistory.Entry entry) {
    filter = entry.section;
    folder = entry.folder;
    query = entry.query;
  }

  void restoreScreen(NavigationHistory.Entry entry) {
    switch (entry.page) {
      case "suite":
        show();
        break;
      case "section":
        showSection(entry.id);
        break;
      case "details":
        details(entry.id);
        break;
      case "item-editor":
        edit(entry.id);
        break;
      case "history":
        history(entry.id);
        break;
      case "generator":
        generator();
        break;
      case "tools":
        tools();
        break;
      case "health":
        health();
        break;
      case "folders":
        showFolders();
        break;
      case "folder":
        showFolder(entry.id);
        break;
      case "due-dates":
        dueDates();
        break;
      default:
        show();
        break;
    }
  }

  void back() {
    h.navigateBack();
  }

  private String sectionTitle(String section) {
    switch (section) {
      case "login":
        return "Passwords";
      case "card":
        return "Cards";
      case "identity":
        return "Identities";
      case "note":
        return "Secure notes";
      case "document":
        return "Documents";
      case "custom":
        return "Custom";
      case "authenticator":
        return "Authenticator";
      case "favourites":
        return "Favourites";
      case "trash":
        return "Trash";
      default:
        return "All items";
    }
  }

  private boolean inSection(Note note, String section) {
    if (note.type.equals("folder")) return false;
    if (section.equals("trash")) return note.trashedAt != 0;
    if (note.trashedAt != 0) return false;
    if (section.equals("favourites")) return note.pinned;
    if (section.equals("authenticator"))
      return note.type.equals("login") && !note.field("totp").isEmpty();
    return section.equals("all") || section.equals("folder") || note.type.equals(section);
  }

  void show() {
    showSection(vaultSection);
  }

  private static final String[] SECTIONS = {
    "all", "favourites", "login", "card", "identity", "document", "note", "custom", "trash"
  };

  void showSection(String section) {
    if (!h.isUnlocked() || !flush()) return;
    h.visit("section", section);
    if (!filter.equals(section)) {
      folder = "";
      query = "";
    }
    filter = section;
    if (!section.equals("authenticator")) vaultSection = section;
    h.managerMode();
    h.startPage();
    screen = 1;
    boolean codes = section.equals("authenticator");
    if (codes) h.appHeader(h.root, "Codes", "");
    LinearLayout panel = h.column();
    if (codes) h.root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
    else drawer = new VaultDrawer(h, panel, section, SECTIONS, this::sectionTitle,
        s -> (int) h.notes.stream().filter(n -> inSection(n, s)).count(),
        this::showSection, sectionsExpanded);
    results = h.text("", 13, MainActivity.MUTED);

    EditText search =
        h.input(codes ? "Search codes" : "Search " + sectionTitle(section).toLowerCase(Locale.ROOT), false, 240);
    search.setSingleLine(true);
    search.setText(query);
    h.searchRow(panel, search);
    h.gap(panel, h.shortWide() ? 3 : 10);
    if (!h.shortWide()) {
      panel.addView(results);
      h.gap(panel, 10);
    }
    if (!folder.isEmpty())
      h.fullButton(
          panel,
          "Folder: " + folder + " · clear",
          false,
          () -> {
            folder = "";
            showSection(section);
          });
    ScrollView items = UiStyle.scrollArea(new ScrollView(h));
    list = h.column();
    items.addView(list);
    panel.addView(items, new LinearLayout.LayoutParams(-1, 0, 1));
    render();
    search.addTextChangedListener(
        new MainActivity.SimpleWatcher() {
          public void afterTextChanged(Editable value) {
            if (!h.isUnlocked() || list == null) return;
            query = value.toString();
            limit = 50;
            items.scrollTo(0, 0);
            render();
          }
        });
    h.gap(panel, h.shortWide() ? 4 : 10);
    if (!section.equals("trash")) {
      String type = section.equals("authenticator") ? "login" : section;
      boolean typed = Arrays.asList(TYPES).contains(type);
      String add =
          section.equals("authenticator")
              ? "Add account"
              : typed ? "Add " + typeName(type).toLowerCase(Locale.ROOT) : "Add item";
      h.fullButton(
          panel,
          add,
          true,
          () -> {
            if (typed) createItem(type);
            else chooseType();
          });
    }
  }

  private void createItem(String type) {
    if (h.notes.size() >= NoteCodec.MAX_NOTES) {
      h.notice("Vault is full", "Delete an item before adding another.");
      return;
    }
    // Nothing is stored until the item has content, so backing out leaves no empty entry.
    fresh = new Note();
    fresh.type = type;
    if (filter.equals("folder")) fresh.folder = folder;
    edit(fresh.id);
  }

  private void render() {
    if (list == null || !h.isUnlocked()) return;
    for (Runnable tick : codeTicks) handler.removeCallbacks(tick);
    codeTicks.clear();
    hideRevealed();
    secretMasks.clear();
    list.removeAllViews();
    List<Note> items = new ArrayList<>(h.notes);
    items.sort(filter.equals("trash") ? Comparator.comparingLong((Note n) -> n.trashedAt).reversed() :
        Comparator.comparing((Note n) -> !n.pinned)
            .thenComparing(Comparator.comparingLong((Note n) -> n.modified).reversed()));
    String[] terms = Search.terms(query);
    int matches = 0, total = 0;
    for (Note n : items) {
      if (n.type.equals("folder")) continue;
      if (!inSection(n, filter)) continue;
      if ((filter.equals("folder") || !folder.isEmpty()) && !n.folder.equals(folder)) continue;
      String text =
          n.title
              + " "
              + n.folder
              + " "
              + n.tags
              + " "
              + n.field("username")
              + " "
              + n.field("email");
      total++;
      if (!Search.matches(text, terms)) continue;
      if (++matches > limit) continue;
      boolean codes = filter.equals("authenticator");
      LinearLayout surface = h.row();
      surface.setPadding(h.dp(14), h.dp(14), h.dp(14), h.dp(14));
      surface.setBackground(h.controlBackground(MainActivity.WHITE, 0));
      if (!codes) surface.addView(Symbols.badge(h, n.type));
      LinearLayout card = h.column();
      surface.addView(card, new LinearLayout.LayoutParams(0, -2, 1));
      TextView label = h.text(displayName(n), 18, MainActivity.INK);
      label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
      label.setMaxLines(2);
      label.setEllipsize(android.text.TextUtils.TruncateAt.END);
      card.addView(label);
      h.gap(card, 5);
      String preview = (n.pinned ? "★  " : "") + typeName(n.type);
      if (n.type.equals("login") && !n.field("username").isEmpty())
        preview += " · " + n.field("username");
      if (n.type.equals("card")) {
        String digits = n.field("cardnumber").replaceAll("[^0-9]", "");
        if (digits.length() >= 4) preview += " · •••• " + digits.substring(digits.length() - 4);
      }
      if (filter.equals("authenticator")) codePreview(card, n);
      else card.addView(h.text(preview, 14, MainActivity.MUTED));
      if (filter.equals("trash"))
        card.addView(h.text("Deleted " + android.text.format.DateFormat.format("d MMM yyyy · HH:mm", n.trashedAt),
            13, MainActivity.MUTED));
      if (!filter.equals("folder") && !n.folder.isEmpty())
        card.addView(h.text(n.folder, 12, MainActivity.MUTED));
      surface.setFocusable(true);
      surface.setContentDescription(displayName(n) + (n.pinned ? ", favourite" : "") + ", open item");
      surface.setOnClickListener(v -> details(n.id));
      surface.setFilterTouchesWhenObscured(true);
      card.setOnClickListener(v -> surface.performClick());
      card.setFocusable(false);
      list.addView(surface);
      h.gap(list, 7);
    }
    if (results != null) results.setText(
        (terms.length == 0 ? "" : matches + " of ") + total + (total == 1 ? " item" : " items")
            + " · encrypted on this device");
    if (matches > limit) {
      h.fullButton(list, "Show more items", false, () -> { limit += 50; render(); });
    }
    if (matches == 0) {
      h.gap(list, 16);
      list.addView(h.heading(terms.length > 0 ? "No matching items" : "No items here", 25));
      h.gap(list, 8);
      String help = terms.length > 0 ? "Try fewer words or clear your search."
          : filter.equals("trash") ? "Deleted items will appear here for recovery."
          : filter.equals("favourites") ? "Open an item and choose Add to favourites."
          : filter.equals("folder") ? "Add existing items or create a new one in this folder."
          : filter.equals("authenticator") ? "Add an account with an authenticator key."
          : "Use Add to create the first item in this section.";
      list.addView(h.text(help, 15, MainActivity.MUTED));
    }
  }

  private void codePreview(LinearLayout card, Note note) {
    TextView code = h.text("", 29, MainActivity.GREEN);
    code.setTypeface(android.graphics.Typeface.MONOSPACE);
    TextView remaining = h.text("", 12, MainActivity.MUTED);
    LinearLayout values = h.column();
    values.addView(code);
    values.addView(remaining);
    LinearLayout line = h.row();
    line.addView(values, new LinearLayout.LayoutParams(0, -2, 1));
    secretMasks.add(
        () -> {
          code.setText("••• •••");
          remaining.setText("");
        });
    int ticket = h.epoch();
    Runnable tick =
        new Runnable() {
          public void run() {
            if (!h.active(ticket) || !filter.equals("authenticator")) return;
            try {
              Totp totp = new Totp(note.field("totp"));
              long seconds = System.currentTimeMillis() / 1000;
              String value = totp.code(seconds);
              int split = value.length() / 2;
              code.setText(value.substring(0, split) + " " + value.substring(split));
              remaining.setText("New code in " + (totp.period - seconds % totp.period) + "s");
              handler.postDelayed(this, 1000);
            } catch (IllegalArgumentException invalid) {
              code.setText("Check setup");
            }
          }
        };
    codeTicks.add(tick);
    tick.run();
    Button copy =
        h.button(
            "Copy code",
            false,
            () -> {
              try {
                h.copySecret(new Totp(note.field("totp")).code(System.currentTimeMillis() / 1000));
              } catch (IllegalArgumentException ignored) {
              }
            });
    copy.setTextSize(12);
    copy.setPadding(h.dp(10), h.dp(4), h.dp(10), h.dp(4));
    copy.setMinHeight(h.dp(48));
    copy.setMinimumHeight(h.dp(48));
    copy.setContentDescription("Copy code for " + note.title);
    if (h.getResources().getConfiguration().fontScale > 1.2f
        || h.getResources().getConfiguration().screenWidthDp < 365) {
      card.addView(line);
      h.gap(card, 8);
      card.addView(copy, new LinearLayout.LayoutParams(-1, -2));
    } else {
      line.addView(copy, new LinearLayout.LayoutParams(-2, -2));
      card.addView(line);
    }
  }

  private void chooseType() {
    String[] labels = Arrays.stream(TYPES).map(this::typeName).toArray(String[]::new);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Add item")
            .setItems(
                labels,
                (d, w) -> createItem(TYPES[w]))
            .setNegativeButton("Cancel", null)
            .create());
  }

  private List<String> folders() {
    TreeSet<String> f = new TreeSet<>();
    for (Note n : h.notes) {
      if (n.type.equals("folder")) f.add(n.title);
      if (!n.folder.isEmpty()) f.add(n.folder);
    }
    List<String> out = new ArrayList<>();
    out.add("No folder");
    out.addAll(f);
    return out;
  }

  private String[] template(String type) {
    switch (type) {
      case "login":
        return new String[] {"url", "username", "password", "totp"};
      case "card":
        return new String[] {"cardholdername", "cardnumber", "expirydate", "cvc", "pin", "zipcode"};
      case "identity":
        return new String[] {
          "full_name",
          "phone_number",
          "email",
          "address1",
          "address2",
          "city",
          "state",
          "zipcode",
          "country",
          "idnumber"
        };
      case "document":
        return new String[] {"documenttype", "idnumber", "issuer", "documentexpiry"};
      default:
        return new String[0];
    }
  }

  private void keyboard(EditText input, String key) {
    int text = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;
    if (key.equals("url")) input.setInputType(text | InputType.TYPE_TEXT_VARIATION_URI);
    else if (key.equals("username") || key.equals("email"))
      input.setInputType(text | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
    else if (key.equals("phone_number")) input.setInputType(InputType.TYPE_CLASS_PHONE);
  }

  private void edit(String id) {
    Note original = editable(id);
    if (original == null) {
      show();
      return;
    }
    if (fresh != null && !fresh.id.equals(id)) fresh = null;
    boolean redrawn = draft != null && draft.id.equals(id), isNew = find(id) == null;
    if (!redrawn) openPassword = original.field("password").isEmpty();
    Note working = original.copy();
    h.visit("item-editor", id);
    header((isNew ? "New " : "Edit ") + typeName(original.type).toLowerCase(Locale.ROOT));
    screen = 3;
    detailId = id;
    draft = working;
    binding = true;
    h.page.addView(h.text("Name", 13, MainActivity.MUTED));
    h.gap(h.page, 4);
    title = draft.type.equals("note") ? h.noteInput("Title", 240) : h.input("Title", false, 240);
    title.setText(draft.title);
    h.page.addView(title);
    h.gap(h.page, 14);
    title.addTextChangedListener(watcher);
    LinkedHashSet<String> keys = new LinkedHashSet<>(Arrays.asList(template(draft.type)));
    keys.addAll(draft.fields.keySet());
    for (String k : keys) {
      if (k.startsWith("android_")) continue;
      boolean secret = PasswordTools.secret(k);
      h.page.addView(h.text(label(k), 13, MainActivity.MUTED));
      h.gap(h.page, 4);
      EditText e = h.input(label(k), secret, NoteCodec.MAX_FIELD);
      if (!secret) keyboard(e, k);
      e.setSingleLine(!k.equals("recoverycodes"));
      e.setText(draft.field(k));
      inputs.put(k, e);
      if (secret) {
        LinearLayout line = h.revealable(e, secretMasks);
        h.page.addView(line);
        if (k.equals("password")) passwordHelp(e, line.getChildAt(1));
      } else h.page.addView(e);
      h.gap(h.page, 14);
      e.addTextChangedListener(watcher);
    }
    h.page.addView(h.text("Notes", 13, MainActivity.MUTED));
    h.gap(h.page, 4);
    body = h.noteInput("Notes", NoteCodec.MAX_BODY);
    body.setSingleLine(false);
    body.setMinLines(3);
    body.setText(draft.body);
    h.page.addView(body);
    body.addTextChangedListener(watcher);
    h.gap(h.page, 6);
    h.fullButton(h.page, "Copy note", false,
        () -> h.copyNote(draft.type.equals("note") ? title.getText() : "", body.getText()));
    h.gap(h.page, 14);
    h.page.addView(h.text("Tags", 13, MainActivity.MUTED));
    h.gap(h.page, 4);
    tags = h.input("Tags", false, 1024);
    tags.setText(draft.tags);
    h.page.addView(tags);
    tags.addTextChangedListener(watcher);
    h.gap(h.page, 14);
    h.page.addView(h.text("Folder", 13, MainActivity.MUTED));
    h.gap(h.page, 4);
    folderInput =
        h.button(
            folderLabel(draft.folder),
            false,
            () ->
                selectFolder(
                    draft.folder,
                    name -> {
                      if (draft == null) return;
                      draft.folder = name;
                      folderInput.setText(folderLabel(name));
                      dirty = true;
                      flush();
                    }));
    h.page.addView(folderInput, new LinearLayout.LayoutParams(-1, -2));
    binding = false;
    h.gap(h.page, 20);
    h.fullButton(h.page, "Add custom field", false, () -> nav(() -> customField(id)));
    // Save stays in reach below the form, with the save state beside it.
    h.gap(h.root, 8);
    saveStatus = h.text(isNew ? "Not saved yet" : "Saved on this phone", 12, MainActivity.MUTED);
    h.root.addView(saveStatus);
    h.gap(h.root, 6);
    h.root.addView(h.button("Save", true, this::saveAndShow), new LinearLayout.LayoutParams(-1, -2));
    if (isNew && !redrawn) h.focusKeyboard(title);
  }

  private void passwordHelp(EditText password, View reveal) {
    h.gap(h.page, 8);
    Button generate =
        h.button(
            "Generate strong password",
            false,
            () -> {
              password.setText(PasswordTools.password(20, true, true, true, true, true));
              if (password.getTransformationMethod()
                  instanceof android.text.method.PasswordTransformationMethod)
                reveal.performClick();
            });
    generate.setTextSize(13);
    generate.setMinHeight(h.dp(44));
    generate.setMinimumHeight(h.dp(44));
    h.page.addView(generate, new LinearLayout.LayoutParams(-2, -2));
    if (!openPassword) {
      h.gap(h.page, 6);
      h.page.addView(
          h.text(
              "A new password replaces the saved one when you tap Save. The old one stays in"
                  + " Password history.",
              12,
              MainActivity.MUTED));
    }
  }

  private void customField(String id) {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    EditText name = h.input("Field label", false, 200),
        value = h.input("Value", true, NoteCodec.MAX_FIELD);
    CheckBox secret = new CheckBox(h);
    secret.setText("Keep field hidden");
    secret.setChecked(true);
    panel.addView(name);
    panel.addView(value);
    panel.addView(secret);
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle("Custom field")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add", null)
            .create();
    h.secureDialog(dialog);
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              String label = name.getText().toString().trim();
              Note n = editable(id);
              if (label.isEmpty() || n == null) return;
              String k = (secret.isChecked() ? "secret:" : "text:") + label;
              if (n.fields.containsKey(k) || n.fields.size() >= 64) {
                h.notice(
                    "Field already exists or item is full",
                    "Choose another label or remove an unused value.");
                return;
              }
              Note candidate = n.copy();
              candidate.fields.put(k, value.getText().toString());
              if (storeCandidate(candidate)) {
                dialog.dismiss();
                edit(id);
              } else h.notice("Could not save field", "Check free storage.");
            });
  }

  private void details(String id) {
    h.visit("details", id);
    Note n = find(id);
    if (n == null) {
      show();
      return;
    }
    header(displayName(n));
    screen = 2;
    detailId = id;
    h.page.addView(
        h.text(
            typeName(n.type) + (n.folder.isEmpty() ? "" : " · " + n.folder),
            14,
            MainActivity.MUTED));
    h.gap(h.page, 18);
    if (n.trashedAt != 0) {
      h.page.addView(h.text("This item is in Trash.", 15, MainActivity.RED));
      h.fullButton(
          h.page,
          "Restore item",
          true,
          () -> {
            Note c = n.copy();
            c.trashedAt = 0;
            if (storeCandidate(c)) details(id);
          });
      h.fullButton(
          h.page,
          "Delete permanently",
          false,
          () ->
              h.secureDialog(
                  new AlertDialog.Builder(h)
                      .setTitle("Delete permanently?")
                      .setMessage("Older backups and transferred copies still retain this item.")
                      .setNegativeButton("Cancel", null)
                      .setPositiveButton(
                          "Delete",
                          (d, w) -> {
                            if (transaction(all -> all.removeIf(x -> x.id.equals(id)))) show();
                          })
                      .create()));
      return;
    }
    for (Map.Entry<String, String> e : n.fields.entrySet()) {
      if (e.getKey().startsWith("android_") || e.getKey().equals("totp") || e.getValue().isEmpty())
        continue;
      field(h.page, label(e.getKey()), e.getValue(), PasswordTools.secret(e.getKey()));
    }
    if (!n.field("totp").isEmpty()) authenticator(n);
    if (!n.body.isEmpty() || n.type.equals("note")) {
      h.page.addView(h.text("Notes", 13, MainActivity.MUTED));
      h.page.addView(h.noteDisplay(n.body.isEmpty() ? n.title : n.body));
      h.gap(h.page, 8);
      h.fullButton(h.page, "Copy note", false, () -> h.copyNote(n.title, n.body));
      if (n.type.equals("note"))
        h.fullButton(h.page, "Open in Notes", false, () -> h.showEditor(n));
    }
    if (!n.tags.isEmpty()) h.page.addView(h.text("Tags: " + n.tags, 14, MainActivity.MUTED));
    h.gap(h.page, 18);
    h.fullButton(h.page, "Edit", true, () -> edit(id));
    h.actionRow(
        h.page,
        "Move to folder",
        folderLabel(n.folder),
        () ->
            selectFolder(
                n.folder,
                name -> {
                  Note candidate = find(id).copy();
                  candidate.folder = name;
                  if (storeCandidate(candidate)) details(id);
                }));
    h.fullButton(
        h.page,
        n.pinned ? "Remove favourite" : "Add to favourites",
        false,
        () -> {
          Note c = n.copy();
          c.pinned = !c.pinned;
          if (storeCandidate(c)) details(id);
        });
    if (n.type.equals("login")) {
      h.fullButton(h.page, "Password history", false, () -> history(id));
      if (!n.field("android_package").isEmpty()) {
        h.page.addView(h.text("Linked app: " + n.field("android_package"), 13, MainActivity.MUTED));
        h.fullButton(
            h.page,
            "Remove app link",
            false,
            () -> {
              Note c = n.copy();
              c.fields.remove("android_package");
              c.fields.remove("android_signer");
              if (storeCandidate(c)) details(id);
            });
      }
    }
    h.page.addView(h.heading("Attachments", 24));
    h.gap(h.page, 12);
    for (Note.Attachment a : n.attachments) {
      h.page.addView(h.text(a.name + " · " + a.data.length + " bytes", 14, MainActivity.INK));
      h.fullButton(
          h.page,
          "Save decrypted copy: " + a.name,
          false,
          () ->
              h.verifyMaster(
                  "Export decrypted attachment",
                  () -> {
                    pickingItem = id;
                    pickingAttachment = a.id;
                    pick(ATTACH_EXPORT, "application/octet-stream", a.name);
                  }));
      h.fullButton(
          h.page,
          "Remove attachment: " + a.name,
          false,
          () -> {
            Note c = n.copy();
            for (Iterator<Note.Attachment> i = c.attachments.iterator(); i.hasNext(); ) {
              Note.Attachment x = i.next();
              if (x.id.equals(a.id)) {
                Arrays.fill(x.data, (byte) 0);
                i.remove();
              }
            }
            if (storeCandidate(c)) details(id);
          });
    }
    if (n.attachments.size() < 8)
      h.fullButton(
          h.page,
          "Add encrypted attachment",
          false,
          () -> {
            pickingItem = id;
            pick(ATTACH_IMPORT, "*/*", null);
          });
    h.fullButton(h.page, "Share an encrypted copy", false, () -> share(id));
    h.fullButton(
        h.page,
        "Move to Trash",
        false,
        () -> {
          Note c = n.copy();
          c.trashedAt = System.currentTimeMillis();
          if (storeCandidate(c)) show();
        });
  }

  private void field(LinearLayout page, String label, String value, boolean secret) {
    LinearLayout parent = h.column();
    parent.setBackground(h.shape(MainActivity.WHITE, 0, 14));
    parent.setPadding(h.dp(14), h.dp(12), h.dp(14), h.dp(10));
    page.addView(parent);
    h.gap(page, 9);
    parent.addView(h.text(label, 13, MainActivity.MUTED));
    TextView display = h.text(secret ? "••••••••••••" : value, 18, MainActivity.INK);
    h.gap(parent, 4);
    parent.addView(display);
    LinearLayout controls = h.row();
    if (secret) {
      boolean[] shown = {false};
      Button toggle = h.compact("Show", () -> {});
      Runnable hide =
          () -> {
            display.setText("••••••••••••");
            shown[0] = false;
            toggle.setText("Show");
          };
      secretMasks.add(hide);
      toggle.setOnClickListener(
          v -> {
            handler.removeCallbacks(hide);
            if (shown[0]) hide.run();
            else if (h.isUnlocked()) {
              display.setText(value);
              shown[0] = true;
              toggle.setText("Hide");
              handler.postDelayed(hide, 15000);
            }
          });
      LinearLayout.LayoutParams space = new LinearLayout.LayoutParams(-2, -2);
      space.rightMargin = h.dp(8);
      controls.addView(toggle, space);
    }
    Button copy = h.compact("Copy", () -> h.copySecret(value));
    copy.setContentDescription("Copy " + label);
    Symbols.leading(h, copy, R.drawable.ic_copy, 17);
    controls.addView(copy);
    h.gap(parent, 6);
    parent.addView(controls);
  }

  private void authenticator(Note n) {
    h.page.addView(h.heading("Authenticator", 24));
    h.page.addView(
        h.text(
            "Stored with the password. A separate authenticator keeps the factors separate. Phone"
                + " time must be correct.",
            13,
            MainActivity.MUTED));
    TextView code = h.text("", 30, MainActivity.GREEN);
    h.page.addView(code);
    int ticket = h.epoch();
    Runnable tick =
        new Runnable() {
          public void run() {
            if (!h.active(ticket) || screen != 2) return;
            try {
              Totp t = new Totp(n.field("totp"));
              long sec = System.currentTimeMillis() / 1000;
              code.setText(t.code(sec) + "  ·  " + (t.period - sec % t.period) + "s");
              handler.postDelayed(this, 1000);
            } catch (IllegalArgumentException e) {
              code.setText("Check authenticator settings");
            }
          }
        };
    tick.run();
    h.fullButton(
        h.page,
        "Copy current code",
        false,
        () -> {
          try {
            h.copySecret(new Totp(n.field("totp")).code(System.currentTimeMillis() / 1000));
          } catch (IllegalArgumentException ignored) {
          }
        });
  }

  private void history(String id) {
    h.visit("history", id);
    Note n = find(id);
    if (n == null) return;
    header("Password history");
    screen = 4;
    h.page.addView(
        h.text(
            "Up to ten previous versions. Restoring here does not change the password on a"
                + " website.",
            14,
            MainActivity.MUTED));
    for (Note.Revision r : n.history) {
      h.gap(h.page, 16);
      field(
          h.page,
          android.text.format.DateFormat.format("d MMM yyyy HH:mm", r.when).toString(),
          r.value,
          true);
      h.fullButton(
          h.page,
          "Restore this stored password",
          false,
          () -> {
            Note c = find(id).copy();
            c.changePassword(r.value);
            if (storeCandidate(c)) details(id);
          });
    }
    if (n.history.isEmpty())
      h.page.addView(h.text("No previous versions.", 16, MainActivity.MUTED));
  }

  void tools() {
    h.visit("tools", "");
    h.managerMode();
    h.startPage();
    h.scrollPage();
    h.appHeader(h.page, "Tools", "");
    screen = 4;
    h.sectionLabel(h.page, "EVERYDAY TOOLS");
    h.actionRow(h.page, "Passkeys", "Set up sign-in or move passkeys", h::passkeys);
    h.actionRow(h.page, "Generator", "Passwords, passphrases and usernames", this::generator);
    h.actionRow(h.page, "Password health", "Review reused and older passwords", this::health);
    h.actionRow(h.page, "Document due dates", "Review upcoming expiries", this::dueDates);
    h.sectionLabel(h.page, "IMPORT");
    h.actionRow(
        h.page,
        "Import NordPass / browser CSV",
        "Preview before importing",
        () ->
            h.secureDialog(
                new AlertDialog.Builder(h)
                    .setTitle("Import plaintext CSV")
                    .setMessage(
                        "Choose a trusted local file. It contains unencrypted secrets. Review the"
                            + " preview before importing.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Choose file", (d, w) -> pick(CSV_IMPORT, "*/*", null))
                    .create()));
    h.actionRow(
        h.page,
        "Import encrypted Cairn file",
        "Merge an encrypted backup",
        () -> pick(VAULT_IMPORT, "*/*", null));
    h.actionRow(
        h.page,
        "Scan encrypted transfer codes",
        "Copy from another device using its camera codes",
        () -> {
          try {
            h.launchVaultActivity(new Intent(h, ScanActivity.class), QR_IMPORT);
          } catch (Exception e) {
            h.notice("Scanner unavailable", "Use an encrypted file instead.");
          }
        });
    h.sectionLabel(h.page, "BACKUP & EXPORT");
    h.actionRow(
        h.page,
        "Encrypted backup / transfer",
        "Notebook and passwords only • back up passkeys separately",
        h::showTransfer);
    h.actionRow(
        h.page,
        "Export plaintext CSV",
        "Export unencrypted text after verification",
        () ->
            h.verifyMaster(
                "Export plaintext secrets",
                () ->
                    h.secureDialog(
                        new AlertDialog.Builder(h)
                            .setTitle("Export unencrypted CSV?")
                            .setMessage(
                                "This exposes live text fields to the chosen destination."
                                    + " Attachments and history are excluded. Use encrypted backup"
                                    + " for a complete copy. Avoid opening untrusted CSV in a"
                                    + " spreadsheet, which can interpret formulas.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton(
                                "Choose destination",
                                (d, w) -> pick(CSV_EXPORT, "text/csv", "Cairn-export.csv"))
                            .create())));
    h.sectionLabel(h.page, "SYSTEM");
    h.actionRow(
        h.page,
        "Android autofill",
        "Choose Cairn in Android settings",
        () -> {
          try {
            h.startActivity(
                new Intent(
                    "android.settings.REQUEST_SET_AUTOFILL_SERVICE",
                    Uri.parse("package:" + h.getPackageName())));
          } catch (Exception e) {
            h.notice(
                "Open Android settings",
                "Choose Cairn under Passwords and autofill. Tap Unlock Cairn above your keyboard or in the menu. Each request"
                    + " needs unlock and explicit selection.");
          }
        });
  }

  private void dueDates() {
    h.visit("due-dates", "");
    header("Due dates");
    screen = 4;
    h.page.addView(
        h.text(
            "Expiry dates stay encrypted. Check here for upcoming deadlines. Cairn does not send reminders.",
            14,
            MainActivity.MUTED));
    h.gap(h.page, 20);
    boolean any = false;
    LocalDate now = LocalDate.now();
    for (Note n : h.notes) {
      if (n.trashedAt != 0 || !n.type.equals("document") || n.field("documentexpiry").isEmpty())
        continue;
      any = true;
      String status;
      try {
        LocalDate d = LocalDate.parse(n.field("documentexpiry"));
        status =
            d.isBefore(now)
                ? "Expired"
                : d.isAfter(now.plusDays(90)) ? "Later" : "Due within 90 days";
      } catch (java.time.format.DateTimeParseException e) {
        status = "Check date format";
      }
      h.actionRow(h.page, displayName(n), n.field("documentexpiry") + " · " + status,
          () -> details(n.id));
    }
    if (!any) {
      h.page.addView(h.heading("No expiry dates yet", 24));
      h.gap(h.page, 8);
      h.page.addView(h.text("Add a date in YYYY-MM-DD format to a document in Vault.", 16, MainActivity.MUTED));
      h.gap(h.page, 16);
      h.fullButton(h.page, "Open documents", true, () -> showSection("document"));
    }
  }

  private void health() {
    h.visit("health", "");
    header("Password health");
    screen = 4;
    h.page.addView(
        h.text(
            "Checks for reused, old or easily guessed passwords run on this device. This check cannot detect breaches.",
            14,
            MainActivity.MUTED));
    h.gap(h.page, 16);
    Map<String, List<String>> flags = PasswordTools.review(h.notes);
    for (Map.Entry<String, List<String>> e : flags.entrySet()) {
      Note n = find(e.getKey());
      h.actionRow(h.page, displayName(n), String.join(", ", e.getValue()), () -> details(n.id));
    }
    if (flags.isEmpty())
      h.page.addView(h.text("No passwords were flagged by these checks.", 16, MainActivity.MUTED));
  }

  private void askText(String title, String hint, String initial, Consumer<String> accepted) {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    EditText input = h.input(hint, false, 240);
    input.setText(initial);
    panel.addView(input);
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle(title)
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create();
    h.secureDialog(dialog);
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              String s = input.getText().toString().trim();
              if (s.isEmpty()) return;
              dialog.dismiss();
              accepted.accept(s);
            });
  }

  private String folderLabel(String name) {
    return name.isEmpty() ? "Unfiled" : name;
  }

  private boolean hasFolder(String name) {
    for (String existing : folders())
      if (!existing.equals("No folder") && existing.equalsIgnoreCase(name)) return true;
    return false;
  }

  private void folderName(String old, Consumer<String> accepted) {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    EditText input = h.input("Folder name", false, 240);
    input.setText(old);
    panel.addView(input);
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle(old.isEmpty() ? "New folder" : "Rename folder")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .create();
    h.secureDialog(dialog);
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              String name = input.getText().toString().trim();
              if (name.isEmpty()
                  || name.equalsIgnoreCase("No folder")
                  || name.equalsIgnoreCase("Unfiled")) {
                input.setError("Choose a folder name");
                return;
              }
              if (!name.equalsIgnoreCase(old) && hasFolder(name)) {
                input.setError("A folder with this name already exists");
                return;
              }
              boolean saved;
              if (old.isEmpty()) {
                Note marker = new Note();
                marker.type = "folder";
                marker.title = name;
                saved = storeCandidate(marker);
              } else {
                saved =
                    transaction(
                        all -> {
                          for (Note item : all) {
                            if (item.folder.equals(old)) item.folder = name;
                            if (item.type.equals("folder") && item.title.equals(old))
                              item.title = name;
                          }
                        });
              }
              if (saved) {
                dialog.dismiss();
                accepted.accept(name);
              } else input.setError("Could not save folder. Check storage.");
            });
  }

  private void selectFolder(String current, Consumer<String> accepted) {
    List<String> names = folders();
    names.set(0, "Unfiled");
    String[] labels = names.toArray(new String[0]);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Move to folder")
            .setSingleChoiceItems(
                labels,
                current.isEmpty() ? 0 : names.indexOf(current),
                (d, which) -> {
                  d.dismiss();
                  accepted.accept(which == 0 ? "" : names.get(which));
                })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("New folder", (d, w) -> folderName("", accepted))
            .create());
  }

  void showFolders() {
    h.visit("folders", "");
    h.managerMode();
    h.startPage();
    screen = 4;
    h.appHeader(h.root, "Folders", "");
    EditText search = h.input("Search folders", false, 240);
    search.setSingleLine(true);
    search.setText(folderQuery);
    h.searchRow(h.root, search);
    h.gap(h.root, 12);
    ScrollView scroll = UiStyle.scrollArea(new ScrollView(h));
    LinearLayout rows = h.column();
    scroll.addView(rows);
    h.root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    Runnable renderFolders =
        () -> {
          rows.removeAllViews();
          String searchTerm = folderQuery.toLowerCase(Locale.ROOT);
          int matches = 0;
          for (String name : folders()) {
            boolean unfiled = name.equals("No folder");
            String actual = unfiled ? "" : name;
            String display = folderLabel(actual);
            if (!display.toLowerCase(Locale.ROOT).contains(searchTerm)) continue;
            long count =
                h.notes.stream()
                    .filter(
                        n ->
                            !n.type.equals("folder") && n.trashedAt == 0 && n.folder.equals(actual))
                    .count();
            LinearLayout folderRow = h.actionRow(
                rows, display, count + (count == 1 ? " item" : " items"), () -> showFolder(actual));
            folderRow.addView(Symbols.badge(h, "folder"), 0);
            matches++;
          }
          if (matches == 0) rows.addView(h.text("No matching folders", 16, MainActivity.MUTED));
        };
    renderFolders.run();
    search.addTextChangedListener(
        new MainActivity.SimpleWatcher() {
          public void afterTextChanged(Editable value) {
            folderQuery = value.toString();
            renderFolders.run();
          }
        });
    h.gap(h.root, 12);
    h.fullButton(h.root, "New folder", true, () -> folderName("", this::showFolder));
  }

  private void showFolder(String name) {
    if (!name.isEmpty() && !hasFolder(name)) {
      showFolders();
      return;
    }
    h.visit("folder", name);
    if (!filter.equals("folder") || !folder.equals(name)) query = "";
    filter = "folder";
    folder = name;
    header(folderLabel(name));
    screen = 1;
    // Folder lists use the same item rows as Vault, without another category menu.
    LinearLayout heading = h.row();
    long count =
        h.notes.stream()
            .filter(n -> !n.type.equals("folder") && n.trashedAt == 0 && n.folder.equals(name))
            .count();
    heading.addView(
        h.text(count + (count == 1 ? " item" : " items"), 13, MainActivity.MUTED),
        new LinearLayout.LayoutParams(0, -2, 1));
    if (!name.isEmpty())
      heading.addView(h.button("Folder options", false, () -> folderOptions(name)));
    h.page.addView(heading);
    h.gap(h.page, 8);
    EditText search = h.input("Search in " + folderLabel(name), false, 240);
    search.setSingleLine(true);
    search.setText(query);
    h.searchRow(h.page, search);
    h.gap(h.page, 12);
    list = h.column();
    h.page.addView(list);
    render();
    search.addTextChangedListener(
        new MainActivity.SimpleWatcher() {
          public void afterTextChanged(Editable value) {
            query = value.toString();
            render();
          }
        });
    h.gap(h.page, 16);
    if (!name.isEmpty())
      h.fullButton(h.page, "Add existing items", false, () -> chooseFolderItems(name));
    h.fullButton(h.page, "New item", true, this::chooseType);
  }

  private void folderOptions(String name) {
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle(name)
            .setItems(
                new String[] {"Rename folder", "Delete folder"},
                (d, which) -> {
                  d.dismiss();
                  if (which == 0) folderName(name, this::showFolder);
                  else
                    h.secureDialog(
                        new AlertDialog.Builder(h)
                            .setTitle("Delete folder?")
                            .setMessage(
                                "Items in this folder will move to Unfiled. Your saved items will"
                                    + " not be deleted.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton(
                                "Delete folder",
                                (confirmation, button) -> {
                                  if (transaction(
                                      all -> {
                                        for (Note n : all) if (n.folder.equals(name)) n.folder = "";
                                        all.removeIf(
                                            n -> n.type.equals("folder") && n.title.equals(name));
                                      })) showFolders();
                                })
                            .create());
                })
            .setNegativeButton("Cancel", null)
            .create());
  }

  private void chooseFolderItems(String name) {
    List<Note> items = new ArrayList<>();
    for (Note n : h.notes) if (!n.type.equals("folder") && n.trashedAt == 0) items.add(n);
    items.sort(Comparator.comparing(n -> n.title.toLowerCase(Locale.ROOT)));
    if (items.isEmpty()) {
      h.notice("No saved items", "Create an item to add to this folder.");
      return;
    }
    boolean[] selected = new boolean[items.size()];
    String[] labels = new String[items.size()];
    for (int i = 0; i < items.size(); i++) {
      Note n = items.get(i);
      selected[i] = n.folder.equals(name);
      labels[i] =
          displayName(n)
              + " · "
              + typeName(n.type)
              + (n.folder.isEmpty() || n.folder.equals(name) ? "" : " · " + n.folder);
    }
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Items in " + name)
            .setMultiChoiceItems(labels, selected, (d, which, checked) -> selected[which] = checked)
            .setNegativeButton("Cancel", null)
            .setPositiveButton(
                "Save selection",
                (d, w) -> {
                  Map<String, Boolean> selection = new HashMap<>();
                  for (int i = 0; i < items.size(); i++)
                    selection.put(items.get(i).id, selected[i]);
                  if (transaction(
                      all -> {
                        for (Note n : all) {
                          if (Boolean.TRUE.equals(selection.get(n.id))) n.folder = name;
                          else if (selection.containsKey(n.id) && n.folder.equals(name))
                            n.folder = "";
                        }
                      })) showFolder(name);
                })
            .create());
  }

  private List<String> wordList() throws IOException {
    if (words == null) {
      List<String> list = new ArrayList<>();
      try (BufferedReader r =
          new BufferedReader(
              new InputStreamReader(
                  h.getAssets().open("eff_large_wordlist.txt"), StandardCharsets.UTF_8))) {
        String s;
        while ((s = r.readLine()) != null) {
          String[] p = s.trim().split("\\s+");
          if (p.length == 2) list.add(p[1]);
        }
      }
      if (list.size() != 7776) throw new IOException("Wordlist unavailable");
      words = list;
    }
    return words;
  }

  private void generator() {
    h.visit("generator", "");
    header("Generator");
    LinearLayout panel = h.column();
    Spinner mode = new Spinner(h);
    mode.setAdapter(
        new ArrayAdapter<>(
            h,
            android.R.layout.simple_spinner_dropdown_item,
            new String[] {"Password", "Passphrase", "Username"}));
    mode.setMinimumHeight(h.dp(52));
    panel.addView(mode);
    TextView measure = h.text("Characters (12–128)", 14, MainActivity.MUTED);
    panel.addView(measure);
    h.gap(panel, 5);
    EditText length = h.input("Characters (12–128)", false, 3);
    length.setInputType(InputType.TYPE_CLASS_NUMBER);
    length.setText("24");
    panel.addView(length);
    LinearLayout options = h.column();
    CheckBox[] groups = new CheckBox[5];
    String[] labels = {
      "Lowercase", "Uppercase", "Digits", "Symbols", "Exclude ambiguous characters"
    };
    for (int i = 0; i < 5; i++) {
      groups[i] = new CheckBox(h);
      groups[i].setText(labels[i]);
      groups[i].setChecked(true);
      groups[i].setMinHeight(h.dp(48));
      options.addView(groups[i]);
    }
    panel.addView(options);
    TextView output = h.text("", 18, MainActivity.INK);
    output.setTypeface(android.graphics.Typeface.MONOSPACE);
    output.setBackground(h.shape(MainActivity.WHITE, 0, 14));
    output.setPadding(h.dp(16), h.dp(16), h.dp(16), h.dp(16));
    h.gap(panel, 10);
    panel.addView(output);
    h.gap(panel, 12);
    Runnable generate =
        () -> {
          try {
            int m = mode.getSelectedItemPosition();
            output.setText(
                m == 0
                    ? PasswordTools.password(
                        Integer.parseInt(length.getText().toString()),
                        groups[0].isChecked(),
                        groups[1].isChecked(),
                        groups[2].isChecked(),
                        groups[3].isChecked(),
                        groups[4].isChecked())
                    : m == 1
                        ? PasswordTools.passphrase(
                            wordList(), Integer.parseInt(length.getText().toString()))
                        : wordList().get(new java.security.SecureRandom().nextInt(7776))
                            + new java.security.SecureRandom().nextInt(10000));
          } catch (Exception e) {
            output.setText("Check length and character choices.");
          }
        };
    panel.addView(h.button("Generate", true, generate));
    h.gap(panel, 10);
    panel.addView(
        h.button(
            "Copy generated value",
            false,
            () -> {
              if (!output.getText().toString().startsWith("Check"))
                h.copySecret(output.getText().toString());
            }));
    mode.setOnItemSelectedListener(
        new AdapterView.OnItemSelectedListener() {
          public void onNothingSelected(AdapterView<?> p) {}

          public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
            options.setVisibility(pos == 0 ? View.VISIBLE : View.GONE);
            length.setVisibility(pos == 2 ? View.GONE : View.VISIBLE);
            length.setHint(pos == 1 ? "Words (6–12)" : "Characters (12–128)");
            measure.setVisibility(length.getVisibility());
            measure.setText(length.getHint());
            length.setText(pos == 1 ? "6" : "24");
            generate.run();
          }
        });
    h.page.addView(panel);
    generate.run();
  }

  private void pick(int request, String mime, String name) {
    Intent intent =
        new Intent(name == null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
            .setType(mime)
            .addCategory(Intent.CATEGORY_OPENABLE);
    if (name != null) intent.putExtra(Intent.EXTRA_TITLE, name);
    try {
      h.launchVaultActivity(intent, request);
    } catch (Exception e) {
      h.notice("File picker unavailable", "Choose a trusted local file provider.");
    }
  }

  boolean onActivityResult(int request, int result, Intent data) {
    if (request < CSV_IMPORT || request > QR_IMPORT) return false;
    if (request == QR_IMPORT) {
      File file = new File(h.getNoBackupFilesDir(), "scan.pending");
      if (result == Activity.RESULT_OK) pending = new Pending(request, Uri.fromFile(file), "", "");
      else file.delete();
    } else if (result == Activity.RESULT_OK && data != null && data.getData() != null)
      pending = new Pending(request, data.getData(), pickingItem, pickingAttachment);
    pickingItem = "";
    pickingAttachment = "";
    if (pending != null) {
      if (h.isUnlocked()) {
        if (h.active(h.epoch())) resumePending();
      } else h.notice("Unlock to continue", "Unlock your vault to finish the selected operation.");
    }
    return true;
  }

  private static final class WipeBuffer extends ByteArrayOutputStream {
    void wipe() {
      Arrays.fill(buf, (byte) 0);
      reset();
    }
  }

  private byte[] read(Uri uri, int limit) throws IOException {
    try (InputStream in = h.getContentResolver().openInputStream(uri)) {
      if (in == null) throw new IOException("File unavailable");
      WipeBuffer out = new WipeBuffer();
      byte[] buffer = new byte[8192];
      try {
        int n;
        while ((n = in.read(buffer)) != -1) {
          if (out.size() + n > limit) throw new IOException("File exceeds the allowed size");
          out.write(buffer, 0, n);
        }
        return out.toByteArray();
      } finally {
        Arrays.fill(buffer, (byte) 0);
        out.wipe();
      }
    }
  }

  private String filename(Uri uri) {
    String name = "attachment.bin";
    try (Cursor c =
        h.getContentResolver()
            .query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (c != null && c.moveToFirst()) name = c.getString(0);
    } catch (RuntimeException ignored) {
    }
    name = name == null ? "attachment.bin" : name.replaceAll("[\\\\/\\p{Cntrl}]", "_");
    return name.substring(0, Math.min(240, name.length()));
  }

  boolean resumePending() {
    if (pending == null) return false;
    Pending task = pending;
    pending = null;
    try {
      if (task.kind == CSV_IMPORT) {
        byte[] bytes = read(task.uri, 4 * 1024 * 1024);
        List<Note> imported;
        try {
          String csv =
              StandardCharsets.UTF_8
                  .newDecoder()
                  .onMalformedInput(CodingErrorAction.REPORT)
                  .decode(java.nio.ByteBuffer.wrap(bytes))
                  .toString();
          imported = CsvVault.read(csv);
        } finally {
          Arrays.fill(bytes, (byte) 0);
        }
        preview(imported);
      } else if (task.kind == VAULT_IMPORT || task.kind == QR_IMPORT) {
        byte[] sealed;
        try {
          sealed = read(task.uri, VaultCrypto.MAX_FILE);
        } finally {
          if (task.kind == QR_IMPORT) new File(h.getNoBackupFilesDir(), "scan.pending").delete();
        }
        VaultCrypto.validate(sealed);
        passwordPrompt("Open encrypted Cairn file", false, pass -> decryptImport(sealed, pass));
      } else if (task.kind == ATTACH_IMPORT) {
        Note n = find(task.item);
        if (n == null || n.trashedAt != 0 || n.attachments.size() >= 8)
          throw new IOException("Item unavailable or full");
        byte[] bytes = read(task.uri, NoteCodec.MAX_ATTACHMENT);
        Note c = n.copy();
        c.attachments.add(
            new Note.Attachment(
                UUID.randomUUID().toString(),
                filename(task.uri),
                "application/octet-stream",
                bytes));
        if (!storeCandidate(c)) throw new IOException("Could not save attachment");
        details(task.item);
      } else if (task.kind == ATTACH_EXPORT) {
        Note n = find(task.item);
        if (n == null) throw new IOException("Item unavailable");
        Note.Attachment found = null;
        for (Note.Attachment a : n.attachments) if (a.id.equals(task.attachment)) found = a;
        if (found == null) throw new IOException("Attachment unavailable");
        write(task.uri, found.data);
        details(task.item);
        h.notice("Decrypted copy saved", "The destination file is not encrypted by Cairn.");
      } else if (task.kind == CSV_EXPORT) {
        byte[] bytes = CsvVault.write(h.notes).getBytes(StandardCharsets.UTF_8);
        try {
          write(task.uri, bytes);
        } finally {
          Arrays.fill(bytes, (byte) 0);
        }
        show();
        h.notice(
            "CSV exported",
            "The file contains unencrypted secrets. The encrypted vault remains on this phone.");
      }
    } catch (Exception e) {
      show();
      h.notice(
          "File operation failed",
          "The operation did not finish. A destination may contain an incomplete file. "
              + e.getMessage());
    }
    return true;
  }

  private void write(Uri uri, byte[] bytes) throws IOException {
    try (OutputStream out = h.getContentResolver().openOutputStream(uri, "wt")) {
      if (out == null) throw new IOException("Destination unavailable");
      out.write(bytes);
      out.flush();
    }
  }

  private void decryptImport(byte[] sealed, char[] pass) {
    int ticket = h.epoch();
    worker.execute(
        () -> {
          byte[] derived = null, plain = null;
          List<Note> items = null;
          try {
            derived = VaultCrypto.derive(pass, VaultCrypto.salt(sealed));
            plain = VaultCrypto.decrypt(sealed, derived);
            items = NoteCodec.decode(plain);
          } catch (Exception ignored) {
          } finally {
            Arrays.fill(pass, '\0');
            if (derived != null) Arrays.fill(derived, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
          }
          List<Note> result = items;
          h.runOnUiThread(
              () -> {
                if (!h.active(ticket)) {
                  if (result != null) result.forEach(Note::clear);
                  return;
                }
                if (result == null)
                  h.notice(
                      "Could not open file", "Check its password and that the copy is complete.");
                else preview(result);
              });
        });
  }

  private void preview(List<Note> items) {
    clearPreview();
    previewItems = items;
    Set<String> ids = new HashSet<>();
    for (Note n : h.notes) ids.add(n.id);
    long duplicates = items.stream().filter(n -> ids.contains(n.id)).count();
    AlertDialog d =
        new AlertDialog.Builder(h)
            .setTitle("Import these items?")
            .setMessage(
                items.size()
                    + " items read. "
                    + duplicates
                    + " existing IDs will be skipped. Existing items will not be overwritten.")
            .setNegativeButton("Cancel", (x, w) -> clearPreview())
            .setPositiveButton(
                "Import",
                (x, w) -> {
                  if (previewItems == null) return;
                  List<Note> records = previewItems;
                  boolean saved =
                      transaction(
                          all -> {
                            Set<String> known = new HashSet<>();
                            for (Note n : all) known.add(n.id);
                            for (Note n : records) if (known.add(n.id)) all.add(n.copy());
                          });
                  clearPreview();
                  if (saved) {
                    show();
                    h.notice("Import complete", "Imported items are encrypted in this vault.");
                  }
                })
            .create();
    h.secureDialog(d);
    d.setOnCancelListener(x -> clearPreview());
    d.setOnDismissListener(
        x -> {
          if (previewItems == items) clearPreview();
        });
  }

  private void passwordPrompt(String heading, boolean confirm, Consumer<char[]> accepted) {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    EditText first = h.input(confirm ? "New transfer password" : "File password", true, 1024),
        second = confirm ? h.input("Confirm transfer password", true, 1024) : null;
    panel.addView(first);
    if (second != null) panel.addView(second);
    TextView status =
        h.text(
            confirm
                ? "Use a separate password of 12+ characters. The recipient needs it."
                : "Enter the original file password.",
            13,
            MainActivity.MUTED);
    panel.addView(status);
    AlertDialog d =
        new AlertDialog.Builder(h)
            .setTitle(heading)
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue", null)
            .create();
    h.secureDialog(d);
    d.getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              char[] a = new char[first.length()];
              TextUtils.getChars(first.getText(), 0, a.length, a, 0);
              if (confirm) {
                char[] b = new char[second.length()];
                TextUtils.getChars(second.getText(), 0, b.length, b, 0);
                boolean ok = a.length >= 12 && Arrays.equals(a, b);
                Arrays.fill(b, '\0');
                if (!ok) {
                  Arrays.fill(a, '\0');
                  status.setText("Use 12+ characters and enter the same password twice.");
                  return;
                }
              }
              first.setText("");
              if (second != null) second.setText("");
              d.dismiss();
              accepted.accept(a);
            });
  }

  private void share(String id) {
    passwordPrompt(
        "Share an encrypted copy",
        true,
        pass -> {
          int ticket = h.epoch();
          worker.execute(
              () -> {
                byte[] salt = VaultCrypto.randomSalt(), derived = null;
                try {
                  derived = VaultCrypto.derive(pass, salt);
                } catch (RuntimeException ignored) {
                } finally {
                  Arrays.fill(pass, '\0');
                }
                byte[] key = derived;
                h.runOnUiThread(
                    () -> {
                      byte[] plain = null;
                      try {
                        if (!h.active(ticket) || key == null) return;
                        Note n = find(id);
                        if (n == null) return;
                        plain = NoteCodec.encode(Collections.singletonList(n));
                        byte[] sealed = VaultCrypto.encrypt(plain, key, salt);
                        h.secureDialog(
                            new AlertDialog.Builder(h)
                                .setTitle("Share encrypted copy")
                                .setMessage(
                                    "The recipient needs the separate transfer password. Copies"
                                        + " cannot be revoked or expired. QR transport has a size"
                                        + " limit; use a file for attachments.")
                                .setNegativeButton("Cancel", null)
                                .setNeutralButton("Show QR codes", (d, w) -> h.showCodes(sealed))
                                .setPositiveButton(
                                    "Save encrypted file",
                                    (d, w) -> h.showEncryptedTransfer(sealed, "Cairn-item.cairn"))
                                .create());
                      } catch (Exception e) {
                        h.notice("Could not prepare copy", "Check the item and vault size.");
                      } finally {
                        if (key != null) Arrays.fill(key, (byte) 0);
                        if (plain != null) Arrays.fill(plain, (byte) 0);
                      }
                    });
              });
        });
  }
}
