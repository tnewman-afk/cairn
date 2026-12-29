package app.cairn.notes;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.*;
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
  final CodesUi codes;
  final FilesUi filesUi;
  /** Set when a login is opened to type its setup key. */
  private boolean focusKey;
  private static final String[] TYPES = {
    "login", "authenticator", "card", "identity", "note", "document", "custom"
  };
  static final int CSV_IMPORT = 31,
      VAULT_IMPORT = 32,
      ATTACH_IMPORT = 33,
      ATTACH_EXPORT = 34,
      CSV_EXPORT = 35,
      QR_IMPORT = 36,
      CODE_SCAN = 37,
      CODE_PICTURE = 38;

  private static final class Pending {
    final int kind;
    final Uri uri;
    final List<Uri> uris;
    final String item, attachment;

    Pending(int kind, List<Uri> uris, String item, String attachment) {
      this.kind = kind;
      this.uris = uris;
      uri = uris.isEmpty() ? null : uris.get(0);
      this.item = item;
      this.attachment = attachment;
    }
  }

  PasswordSuite(MainActivity h) {
    this.h = h;
    codes = new CodesUi(h, this);
    filesUi = new FilesUi(h, this);
  }

  // For the code and file screens

  List<Runnable> masks() {
    return secretMasks;
  }

  /** The item whose own page is open. */
  String detail() {
    return screen == 2 ? detailId : "";
  }

  /** Shows an item's page, without stacking the same page twice. */
  void open(String id) {
    details(id);
  }

  void saveFailed() {
    Feedback.reject(h.windowRoot);
    h.notice(
        "Could not save changes",
        "Check free storage. Your previous vault is intact and nothing was lost.");
  }

  /** Fields the app manages itself. */
  static boolean internal(String key) {
    return key.startsWith("android_") || key.equals(CodesUi.LINK);
  }

  /** What search looks at. Passwords, codes, card numbers and note contents are never included. */
  String searchText(Note n) {
    StringBuilder text = new StringBuilder(n.title);
    for (String part : new String[] {n.folder, n.tags, typeName(n.type)}) text.append(' ').append(part);
    for (String key : new String[] {"username", "email", "url", "full_name", "cardholdername", "issuer", "documenttype"})
      text.append(' ').append(n.field(key));
    for (Note.Attachment a : n.attachments) text.append(' ').append(a.name);
    return text.toString();
  }

  void offerUndo(String id, String message) {
    Feedback.tick(h.windowRoot);
    h.feedback.show(
        message,
        "Undo",
        () -> {
          Note n = find(id);
          if (n == null) return;
          Note c = n.copy();
          c.trashedAt = 0;
          if (!storeCandidate(c)) saveFailed();
          else if (c.type.equals("note") && !drawerPage()) h.showNotes();
          else if (!refreshList()) details(id);
        });
  }

  private boolean drawerPage() {
    return list != null;
  }

  /** Redraws an open list where it is. False when no list is showing. */
  boolean refreshList() {
    if (list == null) return false;
    render();
    return true;
  }

  void enterKey(String recordId) {
    focusKey = true;
    if (recordId.isEmpty()) createItem("authenticator");
    else edit(recordId);
  }

  void pickQrPicture() {
    pick(CODE_PICTURE, "image/*", null);
  }

  void pickFiles(String id) {
    pickingItem = id;
    pick(ATTACH_IMPORT, "*/*", null);
  }

  void pickExport(String id, String attachment, String name) {
    pickingItem = id;
    pickingAttachment = attachment;
    pick(ATTACH_EXPORT, "application/octet-stream", name);
  }

  void onPageChange() {
    drawer = null;
    results = null;
    list = null;
    limit = 50;
    hideRevealed();
    secretMasks.clear();
    handler.removeCallbacksAndMessages(null);
    codes.clear();
    filesUi.close();
    screen = 0;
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
    codes.target = "";
    focusKey = false;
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

  Note find(String id) {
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
  String displayName(Note n) {
    if (!n.title.trim().isEmpty()) return n.title;
    for (String key : new String[] {"url", "username", "email", "full_name", "cardholdername"})
      if (!n.field(key).trim().isEmpty()) return n.field(key);
    return "Untitled " + typeName(n.type).toLowerCase(Locale.ROOT);
  }

  String typeName(String type) {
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
      case "authenticator":
        return "Login code";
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
        return "Login code key (optional)";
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

  boolean storeCandidate(Note candidate) {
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

  boolean transaction(Consumer<List<Note>> edit) {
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
      saveFailed();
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
        saveStatus.setTextColor(explicit ? Palette.RED : Palette.MUTED);
        saveStatus.setText(explicit ? "Add a name or some details first." : "Not saved yet");
      }
      return !explicit;
    }
    String totp = n.field("totp").trim();
    if (n.type.equals("authenticator") && totp.isEmpty()) {
      n.clear();
      dirty = false;
      status(explicit ? "Add the setup key, or scan the QR code." : "Add the setup key to save this code", explicit);
      return !explicit;
    }
    if (!totp.isEmpty())
      try {
        OtpAuth.Account account = OtpAuth.parse(totp);
        // A pasted setup address also names the service and account.
        if (explicit && n.type.equals("authenticator") && OtpAuth.isAddress(totp)) {
          if (n.title.trim().isEmpty()) n.title = account.displayName();
          if (n.field("username").trim().isEmpty() && !account.issuer.isEmpty()) n.fields.put("username", account.name);
        }
        if (explicit) n.fields.put("totp", account.stored());
      } catch (IllegalArgumentException e) {
        n.clear();
        status("Not saved. " + e.getMessage() + ".", true);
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
    saveStatus.setTextColor(problem ? Palette.RED : Palette.MUTED);
    saveStatus.setText(message);
  }

  /** Save commits everything, including a changed password, and shows the finished item. */
  private void saveAndShow() {
    if (draft == null) return;
    String id = draft.id;
    if (!saveChanges(true)) {
      Feedback.reject(h.windowRoot);
      return;
    }
    Feedback.confirm(h.windowRoot);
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
      case "file":
        filesUi.open(entry.id);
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
        return "Login codes";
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
      return note.type.equals("authenticator") || note.type.equals("login") && !note.field("totp").isEmpty();
    return section.equals("all") || section.equals("folder") || note.type.equals(section);
  }

  void show() {
    showSection(vaultSection);
  }

  private static final String[] SECTIONS = {
    "all", "favourites", "login", "authenticator", "card", "identity", "document", "note", "custom", "trash"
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
    boolean codePage = section.equals("authenticator");
    if (codePage) h.appHeader(h.root, "Codes", "");
    LinearLayout panel = h.column();
    if (codePage) h.root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
    else drawer = new VaultDrawer(h, panel, section, SECTIONS, this::sectionTitle,
        s -> (int) h.notes.stream().filter(n -> inSection(n, s)).count(),
        this::showSection, sectionsExpanded);
    results = h.text("", 13, Palette.MUTED);

    EditText search =
        h.input(codePage ? "Search codes" : "Search " + sectionTitle(section).toLowerCase(Locale.ROOT), false, 240);
    search.setSingleLine(true);
    search.setText(query);
    h.searchRow(panel, search);
    h.gap(panel, h.shortWide() ? 3 : 6);
    if (!h.shortWide()) {
      LinearLayout info = h.row();
      results.setPadding(h.dp(4), 0, 0, 0);
      info.addView(results, new LinearLayout.LayoutParams(0, -2, 1));
      if (section.equals("trash")) {
        if (h.notes.stream().anyMatch(n -> inSection(n, "trash"))) {
          Button empty = h.compact("Empty Trash", this::emptyTrash);
          empty.setTextColor(Palette.RED);
          empty.setBackground(h.controlBackground(0, 0));
          info.addView(empty);
        }
      } else if (!codePage) info.addView(sortButton(() -> showSection(section)));
      info.setMinimumHeight(h.dp(codePage ? 34 : 48));
      panel.addView(info);
      h.gap(panel, 4);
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
      boolean typed = Arrays.asList(TYPES).contains(section);
      String add = codePage ? "Add code" : typed ? "Add " + typeName(section).toLowerCase(Locale.ROOT) : "Add item";
      Button button =
          h.button(
              add,
              true,
              () -> {
                if (codePage) codes.add("");
                else if (typed) createItem(section);
                else chooseType();
              });
      button.setTag("add");
      panel.addView(button, new LinearLayout.LayoutParams(-1, -2));
      h.gap(panel, 4);
    }
  }

  private boolean alphabetical() {
    return Palette.preferences(h).getBoolean("vault_az", false);
  }

  private Button sortButton(Runnable redraw) {
    boolean az = alphabetical();
    Button sort =
        h.compact(
            az ? "A–Z" : "Recent",
            () -> {
              Palette.preferences(h).edit().putBoolean("vault_az", !az).apply();
              Feedback.tick(h.windowRoot);
              redraw.run();
            });
    Symbols.leading(h, sort, R.drawable.ic_sort, 18);
    sort.setBackground(h.controlBackground(0, 0));
    sort.setContentDescription(az ? "Sorted by name. Sort by recent edits" : "Sorted by recent edits. Sort by name");
    return sort;
  }

  private void emptyTrash() {
    long count = h.notes.stream().filter(n -> inSection(n, "trash")).count();
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Empty Trash?")
            .setMessage(
                count
                    + (count == 1 ? " item" : " items")
                    + " will be deleted for good, here and on paired devices when they next sync."
                    + " Older backups keep their copies.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton(
                "Delete all",
                (d, w) -> {
                  if (transaction(all -> all.removeIf(n -> inSection(n, "trash")))) {
                    showSection("trash");
                    Feedback.confirm(h.windowRoot);
                    h.feedback.show("Trash emptied", null, null);
                  }
                })
            .create());
  }

  private void createItem(String type) {
    if (h.notes.size() >= NoteCodec.MAX_NOTES) {
      h.notice("Vault is full", "Delete an item before adding another.");
      return;
    }
    if (type.equals("authenticator") && !focusKey) {
      codes.add("");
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
    codes.clear();
    hideRevealed();
    secretMasks.clear();
    list.removeAllViews();
    boolean codePage = filter.equals("authenticator");
    List<Note> items = new ArrayList<>(h.notes);
    Comparator<Note> byName = Comparator.comparing(this::displayName, String.CASE_INSENSITIVE_ORDER);
    items.sort(
        filter.equals("trash")
            ? Comparator.comparingLong((Note n) -> n.trashedAt).reversed()
            : Comparator.comparing((Note n) -> !n.pinned)
                .thenComparing(
                    // Codes keep their place so people find them without reading.
                    codePage || alphabetical()
                        ? byName
                        : Comparator.comparingLong((Note n) -> n.modified).reversed()));
    Set<String> linked = new HashSet<>();
    for (Note n : h.notes)
      if (n.type.equals("authenticator") && n.trashedAt == 0 && !n.field(CodesUi.LINK).isEmpty())
        linked.add(n.field(CodesUi.LINK));
    String[] terms = Search.terms(query);
    int matches = 0, total = 0, elsewhere = 0;
    for (Note n : items) {
      if (n.type.equals("folder")) continue;
      boolean here =
          inSection(n, filter)
              && !((filter.equals("folder") || !folder.isEmpty()) && !n.folder.equals(folder));
      if (!here) {
        if (terms.length > 0 && n.trashedAt == 0 && Search.matches(searchText(n), terms)) elsewhere++;
        continue;
      }
      total++;
      if (!Search.matches(searchText(n), terms)) continue;
      if (++matches > limit) continue;
      if (codePage) codes.row(list, n, () -> quickActions(n.id));
      else row(n, linked.contains(n.id));
    }
    if (results != null)
      results.setText(
          (terms.length == 0 ? "" : matches + " of ")
              + total
              + (codePage ? total == 1 ? " code" : " codes" : total == 1 ? " item" : " items")
              + (codePage && total > 0 ? " · tap to copy" : ""));
    if (matches > limit)
      h.fullButton(list, "Show more items", false, () -> { limit += 50; render(); });
    if (matches == 0) emptyList(terms.length > 0, codePage);
    if (elsewhere > 0 && !filter.equals("all")) {
      h.gap(list, 8);
      String more = elsewhere + (elsewhere == 1 ? " match" : " matches") + " in other sections";
      h.fullButton(
          list,
          more,
          false,
          () -> {
            String keep = query;
            filter = "all";
            folder = "";
            query = keep;
            showSection("all");
          });
    }
  }

  private void emptyList(boolean searching, boolean codePage) {
    h.gap(list, 28);
    if (!searching) {
      ImageView picture = Symbols.badge(h, filter.equals("folder") ? "folder" : filter);
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(h.dp(56), h.dp(56));
      p.leftMargin = h.dp(4);
      list.addView(picture, p);
      h.gap(list, 14);
    }
    TextView title =
        h.heading(searching ? "No matching items" : codePage ? "No login codes yet" : "No items here", 25);
    title.setPadding(h.dp(4), 0, 0, 0);
    list.addView(title);
    h.gap(list, 8);
    String help =
        searching
            ? "Try fewer words or clear your search."
            : filter.equals("trash")
                ? "Deleted items will appear here for recovery."
                : filter.equals("favourites")
                    ? "Open an item and choose Add to favourites."
                    : filter.equals("folder")
                        ? "Add existing items or create a new one in this folder."
                        : codePage
                            ? "Use Cairn as your authenticator. When a site offers an authenticator"
                                + " app, choose Add code and scan its QR code. You do not need to"
                                + " save a password too."
                            : "Use Add to create the first item in this section.";
    TextView text = h.text(help, 15, Palette.MUTED);
    text.setPadding(h.dp(4), 0, h.dp(12), 0);
    list.addView(text);
  }

  /** The line under an item's name: what tells it apart from similar ones. */
  private String summary(Note n) {
    List<String> parts = new ArrayList<>();
    if (!n.type.equals(filter)) parts.add(typeName(n.type));
    String detail = "";
    switch (n.type) {
      case "login":
      case "authenticator":
        detail = n.field("username").isEmpty() ? website(n.field("url")) : n.field("username");
        break;
      case "card":
        String digits = n.field("cardnumber").replaceAll("[^0-9]", "");
        if (digits.length() >= 4) detail = "•••• " + digits.substring(digits.length() - 4);
        break;
      case "identity":
        detail = n.field("email").isEmpty() ? n.field("phone_number") : n.field("email");
        break;
      case "document":
        detail = n.field("documentexpiry").isEmpty() ? n.field("documenttype") : "Expires " + n.field("documentexpiry");
        break;
      default:
    }
    if (!detail.isEmpty() && !detail.equals(displayName(n))) parts.add(detail);
    if (!filter.equals("folder") && !n.folder.isEmpty()) parts.add(n.folder);
    if (parts.isEmpty()) parts.add(typeName(n.type));
    return String.join(" · ", parts);
  }

  private static String website(String url) {
    return url.trim().replaceFirst("^[a-zA-Z]+://", "").replaceFirst("^www\\.", "").replaceFirst("/.*$", "");
  }

  private void row(Note n, boolean linkedCode) {
    String name = displayName(n);
    boolean code = linkedCode || n.type.equals("login") && !n.field("totp").isEmpty();
    LinearLayout surface = h.row();
    surface.setPadding(h.dp(14), h.dp(11), h.dp(2), h.dp(11));
    surface.setMinimumHeight(h.dp(68));
    surface.setBackground(h.controlBackground(Palette.WHITE, 0));
    surface.addView(Symbols.avatar(h, n.type, name));
    LinearLayout words = h.column();
    TextView label = h.text(name, 17, Palette.INK);
    label.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
    label.setMaxLines(2);
    label.setEllipsize(TextUtils.TruncateAt.END);
    words.addView(label);
    TextView under =
        h.text(
            filter.equals("trash")
                ? "Deleted " + android.text.format.DateFormat.format("d MMM yyyy · HH:mm", n.trashedAt)
                : summary(n),
            14,
            Palette.MUTED);
    under.setMaxLines(1);
    under.setEllipsize(TextUtils.TruncateAt.END);
    words.addView(under);
    surface.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    // What the record holds, visible before opening it.
    StringBuilder spoken = new StringBuilder(name);
    if (n.pinned) {
      indicator(surface, R.drawable.ic_favourites, Palette.AMBER);
      spoken.append(", favourite");
    }
    if (code) {
      indicator(surface, R.drawable.ic_code, Palette.GREEN);
      spoken.append(", has a login code");
    }
    if (!n.attachments.isEmpty()) {
      indicator(surface, R.drawable.ic_attach, Palette.MUTED);
      int count = n.attachments.size();
      if (count > 1) surface.addView(h.text(String.valueOf(count), 12, Palette.MUTED));
      spoken.append(", ").append(count).append(count == 1 ? " file" : " files");
    }
    surface.addView(Symbols.action(h, R.drawable.ic_more, "More for " + name, () -> quickActions(n.id)));
    surface.setFocusable(true);
    surface.setContentDescription(spoken + ", open item");
    surface.setOnClickListener(v -> details(n.id));
    surface.setOnLongClickListener(
        v -> {
          Feedback.hold(v);
          quickActions(n.id);
          return true;
        });
    surface.setFilterTouchesWhenObscured(true);
    list.addView(surface);
    h.gap(list, 7);
  }

  private void indicator(LinearLayout row, int icon, int colour) {
    ImageView mark = Symbols.mark(h, icon, colour, 18);
    ((LinearLayout.LayoutParams) mark.getLayoutParams()).setMarginStart(h.dp(7));
    row.addView(mark);
  }

  /** The most useful things to do with an item, without opening it. */
  private void quickActions(String id) {
    Note n = find(id);
    if (n == null) return;
    Sheet sheet = new Sheet(h, displayName(n));
    if (n.trashedAt != 0) {
      sheet.add(R.drawable.ic_refresh, "Restore item", "", () -> {
        Note c = n.copy();
        c.trashedAt = 0;
        if (storeCandidate(c)) {
          showSection("trash");
          h.feedback.show("Item restored", null, null);
        } else saveFailed();
      });
      sheet.show();
      return;
    }
    if (!n.field("username").isEmpty() && (n.type.equals("login") || n.type.equals("authenticator")))
      sheet.add(R.drawable.ic_identity, "Copy username", n.field("username"), () -> h.copySecret(n.field("username")));
    if (!n.field("password").isEmpty())
      sheet.add(R.drawable.ic_key, "Copy password", "", () -> h.copySecret(n.field("password")));
    if (!n.field("totp").isEmpty() && CodesUi.valid(n))
      sheet.add(R.drawable.ic_code, "Copy login code", "", () -> codes.copy(n));
    for (Note code : codes.linkedTo(id))
      sheet.add(R.drawable.ic_code, "Copy login code", displayName(code), () -> codes.copy(code));
    if (n.type.equals("card") && !n.field("cardnumber").isEmpty())
      sheet.add(R.drawable.ic_card, "Copy card number", "", () -> h.copySecret(n.field("cardnumber")));
    if (n.type.equals("note"))
      sheet.add(R.drawable.ic_copy, "Copy note", "", () -> h.copyNote(n.title, n.body));
    if (web(n.field("url")) != null)
      sheet.add(R.drawable.ic_globe, "Open website", website(n.field("url")), () -> browse(n.field("url")));
    if (filter.equals("authenticator"))
      sheet.add(R.drawable.ic_all, "View details", "", () -> details(id));
    if (n.type.equals("authenticator") && codes.record(n) == null)
      sheet.add(R.drawable.ic_link, "Link to a record", "Show this code beside a password", () -> codes.chooseRecord(n));
    sheet
        .add(R.drawable.ic_edit, "Edit", "", () -> edit(id))
        .add(R.drawable.ic_favourites, n.pinned ? "Remove from favourites" : "Add to favourites", "", () -> favourite(id))
        .danger(R.drawable.ic_trash, "Move to Trash", "", () -> trash(id))
        .show();
  }

  private void favourite(String id) {
    Note n = find(id);
    if (n == null) return;
    Note c = n.copy();
    c.pinned = !c.pinned;
    if (!storeCandidate(c)) {
      saveFailed();
      return;
    }
    Feedback.tick(h.windowRoot);
    if (!refreshList()) details(id);
  }

  private void trash(String id) {
    Note n = find(id);
    if (n == null) return;
    String name = displayName(n);
    Note c = n.copy();
    c.trashedAt = System.currentTimeMillis();
    if (!storeCandidate(c)) {
      saveFailed();
      return;
    }
    if (!refreshList()) h.leaveDeleted(filter.equals("authenticator") ? () -> showSection("authenticator") : this::show);
    offerUndo(id, name + " moved to Trash");
  }

  /** A safe web address for a saved site, or null. Only ordinary web links are ever opened. */
  static Uri web(String url) {
    String s = url.trim();
    if (s.isEmpty() || s.contains(" ")) return null;
    if (!s.contains("://")) s = "https://" + s;
    Uri u = Uri.parse(s);
    boolean ok =
        ("https".equalsIgnoreCase(u.getScheme()) || "http".equalsIgnoreCase(u.getScheme()))
            && u.getHost() != null
            && u.getHost().contains(".");
    return ok ? u : null;
  }

  private void browse(String url) {
    Uri u = web(url);
    if (u == null) return;
    try {
      h.startActivity(new Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE));
    } catch (ActivityNotFoundException e) {
      h.notice("No browser found", "Install a browser to open websites.");
    }
  }

  private void chooseType() {
    Sheet sheet = new Sheet(h, "Add item");
    String[] help = {
      "Website or app, username and password",
      "Scan a QR code or enter a setup key",
      "Payment card with number and expiry",
      "Name, address and contact details",
      "Private text with files",
      "Passport, licence or contract with an expiry date",
      "Your own fields"
    };
    for (int i = 0; i < TYPES.length; i++) {
      String type = TYPES[i];
      sheet.add(Symbols.icon(type), typeName(type), help[i], () -> createItem(type));
    }
    sheet.show();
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
      case "authenticator":
        return new String[] {"username", "totp"};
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

  void edit(String id) {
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
    h.page.addView(h.text(draft.type.equals("authenticator") ? "Service" : "Name", 13, Palette.MUTED));
    h.gap(h.page, 4);
    title = draft.type.equals("note") ? h.noteInput("Title", 240) : h.input("Title", false, 240);
    title.setText(draft.title);
    h.page.addView(title);
    h.gap(h.page, 14);
    title.addTextChangedListener(watcher);
    LinkedHashSet<String> keys = new LinkedHashSet<>(Arrays.asList(template(draft.type)));
    keys.addAll(draft.fields.keySet());
    boolean codeItem = draft.type.equals("authenticator");
    for (String k : keys) {
      if (internal(k)) continue;
      boolean secret = PasswordTools.secret(k);
      String name =
          codeItem && k.equals("username") ? "Account (optional)" : codeItem && k.equals("totp") ? "Setup key" : label(k);
      h.page.addView(h.text(name, 13, Palette.MUTED));
      h.gap(h.page, 4);
      EditText e = h.input(name, secret, NoteCodec.MAX_FIELD);
      if (!secret) keyboard(e, k);
      e.setSingleLine(!k.equals("recoverycodes"));
      e.setText(draft.field(k));
      inputs.put(k, e);
      if (secret) {
        LinearLayout line = h.revealable(e, secretMasks);
        h.page.addView(line);
        if (k.equals("password")) passwordHelp(e, line.getChildAt(1));
        if (k.equals("totp")) {
          h.gap(h.page, 8);
          Button scan =
              h.compact(
                  "Scan QR code",
                  () -> {
                    String target = isNew ? "" : id;
                    if (draft.type.equals("login") && isNew) {
                      if (!flush() || find(id) == null) {
                        status("Add a name first, then scan the code.", true);
                        return;
                      }
                      target = id;
                    }
                    codes.scan(draft.type.equals("login") ? target : "");
                  });
          Symbols.leading(h, scan, R.drawable.ic_qr, 18);
          h.page.addView(scan, new LinearLayout.LayoutParams(-2, -2));
        }
      } else h.page.addView(e);
      h.gap(h.page, 14);
      e.addTextChangedListener(watcher);
    }
    h.page.addView(h.text("Notes", 13, Palette.MUTED));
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
    h.page.addView(h.text("Tags", 13, Palette.MUTED));
    h.gap(h.page, 4);
    tags = h.input("Tags", false, 1024);
    tags.setText(draft.tags);
    h.page.addView(tags);
    tags.addTextChangedListener(watcher);
    h.gap(h.page, 14);
    h.page.addView(h.text("Folder", 13, Palette.MUTED));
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
    saveStatus = h.text(isNew ? "Not saved yet" : "Saved on this phone", 12, Palette.MUTED);
    h.root.addView(saveStatus);
    h.gap(h.root, 6);
    h.root.addView(h.button("Save", true, this::saveAndShow), new LinearLayout.LayoutParams(-1, -2));
    boolean key = focusKey;
    focusKey = false;
    if (key && !isNew && inputs.containsKey("totp")) h.focusKeyboard(inputs.get("totp"));
    else if (isNew && !redrawn) h.focusKeyboard(title);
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
    LinearLayout meter = h.column();
    strengthMeter(meter, password.getText().toString());
    h.page.addView(meter);
    password.addTextChangedListener(
        new MainActivity.SimpleWatcher() {
          public void afterTextChanged(Editable value) {
            strengthMeter(meter, value.toString());
          }
        });
    h.gap(h.page, 8);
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
              Palette.MUTED));
    }
  }

  /** Four bars and a word. Only a rough guide, worked out on the phone. */
  void strengthMeter(LinearLayout into, String password) {
    into.removeAllViews();
    if (password.isEmpty()) return;
    int level = PasswordTools.strength(password);
    int colour = level <= 1 ? Palette.RED : level == 2 ? Palette.AMBER : Palette.GREEN;
    LinearLayout line = h.row();
    for (int i = 1; i <= 4; i++) {
      View bar = new View(h);
      bar.setBackground(h.shape(i <= level ? colour : Palette.LINE, 0, 2));
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, h.dp(4), 1);
      p.setMarginEnd(h.dp(5));
      line.addView(bar, p);
    }
    TextView word = h.text(PasswordTools.STRENGTH[level], 13, colour);
    word.setContentDescription("Password strength: " + PasswordTools.STRENGTH[level]);
    word.setPadding(h.dp(6), 0, 0, 0);
    line.addView(word);
    into.addView(line);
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

  void details(String id) {
    h.visit("details", id);
    Note n = find(id);
    if (n == null) {
      show();
      return;
    }
    h.managerMode();
    h.startPage();
    h.scrollPage();
    screen = 2;
    detailId = id;
    LinearLayout bar = h.row();
    bar.addView(Symbols.action(h, R.drawable.ic_back, "Back", this::back));
    bar.addView(new View(h), new LinearLayout.LayoutParams(0, 1, 1));
    if (n.trashedAt == 0) {
      ImageButton star =
          Symbols.action(
              h, R.drawable.ic_favourites, n.pinned ? "Remove favourite" : "Add to favourites", () -> favourite(id));
      star.setSelected(n.pinned);
      star.setColorFilter(n.pinned ? Palette.AMBER : Palette.MUTED);
      if (n.pinned) star.setBackground(h.controlBackground(Palette.tile("favourites")[0], 0));
      bar.addView(star);
      Button edit = h.compact("Edit", () -> edit(id));
      edit.setTextColor(Palette.ON_FILL);
      edit.setBackground(h.controlBackground(Palette.FILL, 0));
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, -2);
      p.setMargins(h.dp(6), 0, h.dp(4), 0);
      bar.addView(edit, p);
    }
    h.headerActions(bar, false);
    h.page.addView(bar);
    h.gap(h.page, 14);
    String name = displayName(n);
    LinearLayout who = h.row();
    View avatar = Symbols.avatar(h, n.type, name);
    who.addView(avatar);
    LinearLayout words = h.column();
    words.addView(h.heading(name, 27));
    words.addView(h.text(typeName(n.type) + (n.folder.isEmpty() ? "" : " · " + n.folder), 14, Palette.MUTED));
    who.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    h.page.addView(who);
    h.gap(h.page, 18);
    if (n.trashedAt != 0) {
      h.page.addView(h.text("This item is in Trash.", 15, Palette.RED));
      h.gap(h.page, 10);
      h.fullButton(
          h.page,
          "Restore item",
          true,
          () -> {
            Note c = n.copy();
            c.trashedAt = 0;
            if (storeCandidate(c)) {
              details(id);
              Feedback.confirm(h.windowRoot);
            } else saveFailed();
          });
      h.fullButton(
          h.page,
          "Delete permanently",
          false,
          () ->
              h.secureDialog(
                  new AlertDialog.Builder(h)
                      .setTitle("Delete permanently?")
                      .setMessage(
                          "Paired devices delete it when they next sync. Older backups and shared"
                              + " copies still keep it.")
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
      String key = e.getKey();
      if (internal(key) || key.equals("totp") || e.getValue().isEmpty()) continue;
      field(
          h.page,
          n.type.equals("authenticator") && key.equals("username") ? "Account" : label(key),
          key.equals("cardnumber") ? grouped(e.getValue()) : e.getValue(),
          e.getValue(),
          PasswordTools.secret(key),
          key.equals("url") && web(e.getValue()) != null ? () -> browse(e.getValue()) : null);
    }
    if (!n.field("totp").isEmpty()) codes.card(h.page, n, "Login code");
    List<Note> linked = codes.linkedTo(id);
    for (Note code : linked)
      codes.card(
          h.page,
          code,
          "Login code · " + displayName(code) + (code.field("username").isEmpty() ? "" : " · " + code.field("username")));
    if (n.type.equals("login") && n.field("totp").isEmpty() && linked.isEmpty()) {
      Button add = h.button("Add login code", false, () -> codes.add(id));
      Symbols.leading(h, add, R.drawable.ic_code, 19);
      h.page.addView(add, new LinearLayout.LayoutParams(-1, -2));
      h.gap(h.page, 10);
    }
    if (n.type.equals("authenticator")) {
      Note record = codes.record(n);
      LinearLayout row =
          h.actionRow(
              h.page,
              record == null ? "Link to a record" : "Linked to " + displayName(record),
              record == null ? "Show this code beside a password" : "Open, change or remove the link",
              () -> {
                if (record == null) {
                  codes.chooseRecord(n);
                  return;
                }
                new Sheet(h, "Linked to " + displayName(record))
                    .add(Symbols.icon(record.type), "Open " + displayName(record), "", () -> details(record.id))
                    .add(R.drawable.ic_link, "Link to another record", "", () -> codes.chooseRecord(n))
                    .danger(R.drawable.ic_close, "Remove link", "The code stays in Codes", () -> codes.link(id, "", true))
                    .show();
              });
      row.addView(Symbols.badge(h, R.drawable.ic_link, Palette.tile("login")), 0);
    }
    if (!n.body.isEmpty() || n.type.equals("note")) {
      LinearLayout card = h.column();
      card.setBackground(h.shape(Palette.WHITE, 0, 16));
      card.setPadding(h.dp(16), h.dp(13), h.dp(16), h.dp(11));
      card.addView(h.text("Notes", 13, Palette.MUTED));
      card.addView(h.noteDisplay(n.body.isEmpty() ? n.title : n.body));
      h.gap(card, 8);
      LinearLayout controls = h.row();
      Button copy = h.compact("Copy note", () -> h.copyNote(n.title, n.body));
      Symbols.leading(h, copy, R.drawable.ic_copy, 17);
      controls.addView(copy);
      if (n.type.equals("note")) {
        controls.addView(new View(h), new LinearLayout.LayoutParams(h.dp(8), 1));
        controls.addView(h.compact("Open in Notes", () -> h.showEditor(n)));
      }
      card.addView(controls);
      h.page.addView(card);
      h.gap(h.page, 9);
    }
    if (!n.tags.trim().isEmpty()) {
      h.gap(h.page, 4);
      h.page.addView(h.text("Tags: " + n.tags, 14, Palette.MUTED));
    }
    filesUi.section(h.page, n);
    h.sectionLabel(h.page, "MANAGE");
    option(R.drawable.ic_folder, "Move to folder", folderLabel(n.folder), () ->
        selectFolder(
            n.folder,
            target -> {
              Note now = find(id);
              if (now == null) return;
              Note candidate = now.copy();
              candidate.folder = target;
              if (storeCandidate(candidate)) details(id);
              else saveFailed();
            }));
    if (n.type.equals("login"))
      option(
          R.drawable.ic_refresh,
          "Password history",
          n.history.isEmpty() ? "No earlier passwords" : n.history.size() + (n.history.size() == 1 ? " earlier password" : " earlier passwords"),
          () -> history(id));
    if (n.type.equals("login") && !n.field("android_package").isEmpty())
      option(R.drawable.ic_link, "Remove app link", "Fills " + n.field("android_package"), () -> {
        Note c = n.copy();
        c.fields.remove("android_package");
        c.fields.remove("android_signer");
        if (storeCandidate(c)) details(id);
        else saveFailed();
      });
    if (!n.field("totp").isEmpty() && CodesUi.valid(n))
      option(R.drawable.ic_qr, "Show setup QR code", "Use this login code in another app too", () -> codes.showSetupCode(n));
    option(R.drawable.ic_export, "Share an encrypted copy", "Protected by its own password", () -> share(id));
    option(R.drawable.ic_trash, "Move to Trash", "You can restore it later", () -> trash(id));
    h.gap(h.page, 6);
    TextView when =
        h.text("Last edited " + android.text.format.DateFormat.format("d MMM yyyy, HH:mm", n.modified), 12, Palette.MUTED);
    when.setGravity(Gravity.CENTER);
    h.page.addView(when);
    h.gap(h.page, 20);
  }

  private void option(int icon, String title, String detail, Runnable run) {
    LinearLayout row = h.actionRow(h.page, title, detail, run);
    row.addView(Symbols.badge(h, icon, Palette.tile(icon == R.drawable.ic_trash ? "trash" : "all")), 0);
  }

  /** Card numbers in groups of four, as printed. */
  static String grouped(String number) {
    String digits = number.replaceAll("[\\s-]", "");
    if (!digits.matches("\\d{12,19}")) return number;
    return digits.replaceAll("(\\d{4})(?=\\d)", "$1 ");
  }

  private void field(LinearLayout page, String label, String value, boolean secret) {
    field(page, label, value, value, secret, null);
  }

  private void field(LinearLayout page, String label, String shownAs, String value, boolean secret, Runnable open) {
    LinearLayout parent = h.row();
    parent.setBackground(h.shape(Palette.WHITE, 0, 16));
    parent.setPadding(h.dp(16), h.dp(9), h.dp(6), h.dp(9));
    parent.setMinimumHeight(h.dp(66));
    page.addView(parent);
    h.gap(page, 9);
    LinearLayout words = h.column();
    words.addView(h.text(label, 13, Palette.MUTED));
    TextView display = h.text(secret ? "••••••••••••" : shownAs, 17, Palette.INK);
    words.addView(display);
    parent.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    if (secret) {
      boolean[] shown = {false};
      Button toggle = h.compact("Show", () -> {});
      toggle.setBackground(h.controlBackground(0, 0));
      Runnable hide =
          () -> {
            display.setText("••••••••••••");
            display.setTypeface(android.graphics.Typeface.DEFAULT);
            shown[0] = false;
            toggle.setText("Show");
          };
      secretMasks.add(hide);
      toggle.setOnClickListener(
          v -> {
            handler.removeCallbacks(hide);
            if (shown[0]) hide.run();
            else if (h.isUnlocked()) {
              h.stayAwake();
              display.setText(shownAs);
              // Letters and digits that look alike are easier to tell apart in a fixed-width font.
              display.setTypeface(android.graphics.Typeface.MONOSPACE);
              shown[0] = true;
              toggle.setText("Hide");
              handler.postDelayed(hide, 15000);
            }
          });
      parent.addView(toggle);
    }
    if (open != null) parent.addView(Symbols.action(h, R.drawable.ic_globe, "Open " + label.toLowerCase(Locale.ROOT), open));
    parent.addView(Symbols.action(h, R.drawable.ic_copy, "Copy " + label, () -> h.copySecret(value)));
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
            Palette.MUTED));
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
      h.page.addView(h.text("No previous versions.", 16, Palette.MUTED));
  }

  void tools() {
    h.visit("tools", "");
    h.managerMode();
    h.startPage();
    h.scrollPage();
    h.appHeader(h.page, "Tools", "");
    screen = 4;
    h.sectionLabel(h.page, "EVERYDAY TOOLS");
    tool(R.drawable.ic_refresh, "Generator", "Passwords, passphrases and usernames", this::generator);
    int flagged = PasswordTools.review(h.notes).size();
    tool(R.drawable.ic_alert, "Password health", flagged == 0 ? "Nothing to fix right now" : flagged + " to review", this::health);
    tool(R.drawable.ic_document, "Document due dates", "Review upcoming expiries", this::dueDates);
    tool(R.drawable.ic_key, "Passkeys", "Set up sign-in or move passkeys", h::passkeys);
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
        "Copy items shown as codes on another device",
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
        "One encrypted file with your vault and attached files",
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
        "Fill and save logins in other apps",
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

  private void tool(int icon, String title, String detail, Runnable run) {
    LinearLayout row = h.actionRow(h.page, title, detail, run);
    row.addView(Symbols.badge(h, icon, Palette.tile("all")), 0);
  }

  private void dueDates() {
    h.visit("due-dates", "");
    header("Due dates");
    screen = 4;
    h.page.addView(
        h.text(
            "Expiry dates stay encrypted. Check here for upcoming deadlines. Cairn does not send reminders.",
            14,
            Palette.MUTED));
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
      h.page.addView(h.text("Add a date in YYYY-MM-DD format to a document in Vault.", 16, Palette.MUTED));
      h.gap(h.page, 16);
      h.fullButton(h.page, "Open documents", true, () -> showSection("document"));
    }
  }

  private void health() {
    h.visit("health", "");
    header("Password health");
    screen = 4;
    Map<String, List<String>> flags = PasswordTools.review(h.notes);
    long total =
        h.notes.stream()
            .filter(n -> n.type.equals("login") && n.trashedAt == 0 && !n.field("password").isEmpty())
            .count();
    LinearLayout card = h.column();
    card.setBackground(h.shape(flags.isEmpty() ? Palette.TINT : Palette.WHITE, 0, 18));
    card.setPadding(h.dp(18), h.dp(16), h.dp(18), h.dp(16));
    card.addView(
        h.heading(
            total == 0
                ? "No passwords yet"
                : flags.isEmpty() ? "All " + total + " look good" : flags.size() + " of " + total + " need a look",
            24));
    h.gap(card, 4);
    card.addView(
        h.text(
            "Checks for reused, old or easily guessed passwords, on this phone only. It cannot tell"
                + " whether a password has leaked.",
            14,
            Palette.MUTED));
    h.page.addView(card);
    String[] problems = {"Reused", "Short or common pattern", "Over 90 days old"};
    String[] titles = {"REUSED", "EASY TO GUESS", "OVER 90 DAYS OLD"};
    String[] advice = {
      "If one site leaks it, the others are open too. Change these first.",
      "Replace with a generated password.",
      "Fine if strong and unique. Change any you have shared."
    };
    Set<String> shown = new HashSet<>();
    for (int i = 0; i < problems.length; i++) {
      List<Note> group = new ArrayList<>();
      for (Map.Entry<String, List<String>> e : flags.entrySet())
        if (e.getValue().contains(problems[i]) && shown.add(e.getKey())) group.add(find(e.getKey()));
      if (group.isEmpty()) continue;
      group.sort(Comparator.comparing(this::displayName, String.CASE_INSENSITIVE_ORDER));
      h.sectionLabel(h.page, titles[i] + " · " + group.size());
      h.page.addView(h.text(advice[i], 14, Palette.MUTED));
      h.gap(h.page, 8);
      for (Note n : group) {
        String name = displayName(n);
        String detail = n.field("username");
        List<String> also = new ArrayList<>(flags.get(n.id));
        also.remove(problems[i]);
        if (!also.isEmpty()) detail += (detail.isEmpty() ? "Also: " : " · also: ") + String.join(", ", also).toLowerCase(Locale.ROOT);
        LinearLayout row = h.actionRow(h.page, name, detail, () -> details(n.id));
        row.addView(Symbols.avatar(h, "login", name), 0);
      }
    }
    h.gap(h.page, 16);
  }

  void askText(String title, String hint, String initial, Consumer<String> accepted) {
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
          if (matches == 0) rows.addView(h.text("No matching folders", 16, Palette.MUTED));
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
        h.text(count + (count == 1 ? " item" : " items"), 13, Palette.MUTED),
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
    screen = 4;
    int[] mode = {0}, lengths = {20, 6};
    LinearLayout tabs = h.row();
    h.page.addView(tabs);
    h.gap(h.page, 14);
    LinearLayout card = h.column();
    card.setBackground(h.shape(Palette.WHITE, 0, 18));
    card.setPadding(h.dp(18), h.dp(16), h.dp(18), h.dp(16));
    TextView output = h.text("", 21, Palette.INK);
    output.setTypeface(android.graphics.Typeface.MONOSPACE);
    output.setMinHeight(h.dp(64));
    output.setGravity(Gravity.CENTER_VERTICAL);
    output.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    card.addView(output);
    h.gap(card, 10);
    LinearLayout meter = h.column();
    card.addView(meter);
    h.page.addView(card);
    h.gap(h.page, 12);
    LinearLayout controls = h.column();
    TextView measure = h.text("", 15, Palette.INK);
    controls.addView(measure);
    SeekBar slider = new SeekBar(h);
    slider.setProgressTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
    slider.setThumbTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
    slider.setMinimumHeight(h.dp(48));
    slider.setPadding(h.dp(16), h.dp(14), h.dp(16), h.dp(14));
    controls.addView(slider, new LinearLayout.LayoutParams(-1, -2));
    LinearLayout options = h.column();
    CheckBox[] groups = new CheckBox[5];
    String[] labels = {
      "Lowercase (a–z)", "Uppercase (A–Z)", "Digits (0–9)", "Symbols (!@#…)", "Leave out look-alikes such as l, 1, O and 0"
    };
    for (int i = 0; i < 5; i++) {
      groups[i] = new CheckBox(h);
      groups[i].setText(labels[i]);
      groups[i].setTextColor(Palette.INK);
      groups[i].setTextSize(15);
      groups[i].setButtonTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
      groups[i].setChecked(true);
      groups[i].setMinHeight(h.dp(48));
      options.addView(groups[i]);
    }
    controls.addView(options);
    Runnable generate =
        () -> {
          try {
            java.security.SecureRandom random = new java.security.SecureRandom();
            String value =
                mode[0] == 0
                    ? PasswordTools.password(
                        lengths[0],
                        groups[0].isChecked(),
                        groups[1].isChecked(),
                        groups[2].isChecked(),
                        groups[3].isChecked(),
                        groups[4].isChecked())
                    : mode[0] == 1
                        ? PasswordTools.passphrase(wordList(), lengths[1])
                        : wordList().get(random.nextInt(7776)) + random.nextInt(10000);
            output.setText(value);
            meter.removeAllViews();
            if (mode[0] != 2) strengthMeter(meter, value);
          } catch (Exception e) {
            output.setText("");
            meter.removeAllViews();
            meter.addView(h.text("Choose at least one kind of character.", 14, Palette.RED));
          }
        };
    Runnable[] arrange = {null};
    arrange[0] =
        () -> {
          tabs.removeAllViews();
          String[] names = {"Password", "Passphrase", "Username"};
          for (int i = 0; i < names.length; i++) {
            int which = i;
            boolean chosen = mode[0] == i;
            Button tab =
                h.compact(
                    names[i],
                    () -> {
                      mode[0] = which;
                      Feedback.tick(h.windowRoot);
                      arrange[0].run();
                    });
            tab.setSelected(chosen);
            tab.setBackground(h.controlBackground(chosen ? Palette.TINT : 0, chosen ? 0 : Palette.LINE));
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
            if (i > 0) p.setMarginStart(h.dp(6));
            tabs.addView(tab, p);
          }
          controls.setVisibility(mode[0] == 2 ? View.GONE : View.VISIBLE);
          options.setVisibility(mode[0] == 0 ? View.VISIBLE : View.GONE);
          if (mode[0] < 2) {
            int low = mode[0] == 0 ? 12 : 6, high = mode[0] == 0 ? 64 : 12, now = lengths[mode[0]];
            slider.setMax(high - low);
            slider.setProgress(now - low);
            measure.setText(now + (mode[0] == 0 ? " characters" : " words"));
          }
          generate.run();
        };
    slider.setOnSeekBarChangeListener(
        new SeekBar.OnSeekBarChangeListener() {
          public void onProgressChanged(SeekBar bar, int progress, boolean person) {
            if (!person || mode[0] > 1) return;
            lengths[mode[0]] = progress + (mode[0] == 0 ? 12 : 6);
            measure.setText(lengths[mode[0]] + (mode[0] == 0 ? " characters" : " words"));
            h.stayAwake();
            generate.run();
          }

          public void onStartTrackingTouch(SeekBar bar) {}

          public void onStopTrackingTouch(SeekBar bar) {}
        });
    for (CheckBox group : groups) group.setOnCheckedChangeListener((b, on) -> generate.run());
    h.page.addView(controls);
    h.gap(h.page, 14);
    LinearLayout actions = h.row();
    Button again = h.button("Generate", false, generate);
    actions.addView(again, new LinearLayout.LayoutParams(0, -2, 1));
    actions.addView(new View(h), new LinearLayout.LayoutParams(h.dp(10), 1));
    actions.addView(
        h.button("Copy", true, () -> h.copySecret(output.getText().toString())),
        new LinearLayout.LayoutParams(0, -2, 1));
    h.page.addView(actions);
    h.gap(h.page, 16);
    arrange[0].run();
  }

  private void pick(int request, String mime, String name) {
    Intent intent =
        new Intent(name == null ? Intent.ACTION_OPEN_DOCUMENT : Intent.ACTION_CREATE_DOCUMENT)
            .setType(mime)
            .addCategory(Intent.CATEGORY_OPENABLE);
    if (name != null) intent.putExtra(Intent.EXTRA_TITLE, name);
    if (request == ATTACH_IMPORT) intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
    try {
      h.launchVaultActivity(intent, request);
    } catch (Exception e) {
      h.notice("File picker unavailable", "Choose a trusted local file provider.");
    }
  }

  boolean onActivityResult(int request, int result, Intent data) {
    if (request < CSV_IMPORT || request > CODE_PICTURE) return false;
    if (request == QR_IMPORT) {
      File file = new File(h.getNoBackupFilesDir(), "scan.pending");
      if (result == Activity.RESULT_OK)
        pending = new Pending(request, Collections.singletonList(Uri.fromFile(file)), "", "");
      else file.delete();
    } else if (request == CODE_SCAN) {
      if (result == Activity.RESULT_OK) pending = new Pending(request, Collections.emptyList(), codes.target, "");
    } else if (result == Activity.RESULT_OK && data != null) {
      List<Uri> uris = new ArrayList<>();
      ClipData many = data.getClipData();
      if (many != null && request == ATTACH_IMPORT)
        for (int i = 0; i < many.getItemCount(); i++) {
          if (many.getItemAt(i).getUri() != null) uris.add(many.getItemAt(i).getUri());
        }
      else if (data.getData() != null) uris.add(data.getData());
      if (!uris.isEmpty())
        pending = new Pending(request, uris, request == CODE_PICTURE ? codes.target : pickingItem, pickingAttachment);
    }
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
      } else if (task.kind == QR_IMPORT) {
        byte[] sealed;
        try {
          sealed = read(task.uri, VaultCrypto.MAX_FILE);
        } finally {
          new File(h.getNoBackupFilesDir(), "scan.pending").delete();
        }
        VaultCrypto.validate(sealed);
        passwordPrompt("Open encrypted Cairn file", false, pass -> decryptImport(sealed, pass));
      } else if (task.kind == VAULT_IMPORT) {
        byte[][] sealed = {null};
        h.tasks.run(
            "Reading Cairn file",
            0,
            progress -> {
              try (InputStream in = h.getContentResolver().openInputStream(task.uri)) {
                if (in == null) throw new IOException("File unavailable");
                sealed[0] = BackupBundle.read(in, h.files, progress);
              }
            },
            () -> passwordPrompt("Open encrypted Cairn file", false, pass -> decryptImport(sealed[0], pass)),
            e -> h.notice("Could not read this file", "Choose a complete .cairn file made by Cairn."));
      } else if (task.kind == CODE_SCAN) {
        codes.target = task.item;
        codes.received(ScanActivity.take(), ScanActivity.skipped());
      } else if (task.kind == CODE_PICTURE) {
        codePicture(task);
      } else if (task.kind == ATTACH_IMPORT) {
        filesUi.add(task.item, task.uris);
      } else if (task.kind == ATTACH_EXPORT) {
        filesUi.save(task.item, task.attachment, task.uri);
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

  private void codePicture(Pending task) {
    String[] found = {null};
    h.tasks.run(
        "Reading picture",
        0,
        progress -> {
          byte[] bytes = read(task.uri, 40 * 1024 * 1024);
          try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 2600) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            android.graphics.Bitmap b = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            if (b == null) throw new IOException("Not a picture");
            found[0] = ScanActivity.decode(b);
            b.recycle();
          } finally {
            Arrays.fill(bytes, (byte) 0);
          }
        },
        () -> {
          String value = found[0];
          try {
            if (value == null)
              throw new IllegalArgumentException("No QR code was found in this picture. Crop it closer to the code and try again");
            List<OtpAuth.Account> accounts = new ArrayList<>();
            int skipped = 0;
            if (OtpAuth.isMigration(value)) {
              OtpAuth.Migration m = OtpAuth.migration(value);
              accounts.addAll(m.accounts);
              skipped = m.skipped;
            } else if (OtpAuth.isAddress(value)) accounts.add(OtpAuth.parse(value));
            else throw new IllegalArgumentException("That QR code is not for login codes");
            codes.target = task.item;
            codes.received(accounts, skipped);
          } catch (IllegalArgumentException e) {
            Feedback.reject(h.windowRoot);
            h.notice("Could not add a code", e.getMessage() + ".");
          }
        },
        e -> h.notice("Could not read this picture", "Choose a screenshot or photo of the QR code."));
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
            Palette.MUTED);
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
                        List<FileVault.Ref> refs = FileVault.refs(Collections.singletonList(n));
                        h.secureDialog(
                            new AlertDialog.Builder(h)
                                .setTitle("Share encrypted copy")
                                .setMessage(
                                    "The other person needs Cairn and the separate transfer"
                                        + " password. A copy cannot be taken back or made to expire."
                                        + (refs.isEmpty() ? "" : " QR codes leave out attached files; the file includes them."))
                                .setNegativeButton("Cancel", null)
                                .setNeutralButton("Show QR codes", (d, w) -> h.showCodes(sealed))
                                .setPositiveButton(
                                    "Save encrypted file",
                                    (d, w) -> h.showEncryptedTransfer(sealed, refs, "Cairn-item.cairn"))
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
