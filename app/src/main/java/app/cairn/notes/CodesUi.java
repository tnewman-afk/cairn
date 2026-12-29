package app.cairn.notes;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import java.util.*;

/**
 * Login codes: the live list, adding by QR code, screenshot or key, and links between a code and
 * the record it belongs to. A code can live on its own, so nothing else has to be filled in.
 */
final class CodesUi {
  /** The record a stand-alone code belongs to. Kept out of forms and lists of fields. */
  static final String LINK = "linked_item";

  private static final class Live {
    final Totp totp;
    final TextView code, next;
    final CodeRing ring;

    Live(Totp totp, TextView code, TextView next, CodeRing ring) {
      this.totp = totp;
      this.code = code;
      this.next = next;
      this.ring = ring;
    }
  }

  private final MainActivity h;
  private final PasswordSuite suite;
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final List<Live> live = new ArrayList<>();
  private int epoch;
  /** The record waiting for the code being scanned, or empty. */
  String target = "";

  CodesUi(MainActivity h, PasswordSuite suite) {
    this.h = h;
    this.suite = suite;
  }

  static boolean valid(Note n) {
    try {
      new Totp(n.field("totp"));
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** Stand-alone codes linked to a record. */
  List<Note> linkedTo(String id) {
    List<Note> out = new ArrayList<>();
    for (Note n : h.notes)
      if (n.type.equals("authenticator") && n.trashedAt == 0 && n.field(LINK).equals(id)) out.add(n);
    out.sort(Comparator.comparing(n -> suite.displayName(n), String.CASE_INSENSITIVE_ORDER));
    return out;
  }

  /** The record a stand-alone code is linked to, unless it was deleted. */
  Note record(Note code) {
    String id = code.field(LINK);
    Note n = id.isEmpty() ? null : suite.find(id);
    return n == null || n.trashedAt != 0 ? null : n;
  }

  // Live codes. One clock updates every code on the page.

  void clear() {
    live.clear();
    handler.removeCallbacksAndMessages(null);
  }

  private final Runnable tick =
      new Runnable() {
        @Override
        public void run() {
          if (!h.active(epoch) || live.isEmpty()) return;
          long now = System.currentTimeMillis();
          for (Live l : live) update(l, now / 1000);
          handler.postDelayed(this, 1000 - now % 1000 + 5);
        }
      };

  private void update(Live l, long seconds) {
    int left = l.totp.remaining(seconds);
    String value = Totp.grouped(l.totp.code(seconds));
    if (!value.contentEquals(l.code.getText())) l.code.setText(value);
    l.code.setTextColor(left <= 5 ? Palette.RED : Palette.GREEN);
    l.ring.set(left, l.totp.period);
    if (l.next != null) {
      l.next.setText(
          left <= 7 ? "Next " + Totp.grouped(l.totp.code(seconds + left)).replace(' ', '\u00a0') : "");
      l.next.setVisibility(left <= 7 ? View.VISIBLE : View.INVISIBLE);
    }
  }

  private void follow(Live l) {
    epoch = h.epoch();
    live.add(l);
    update(l, System.currentTimeMillis() / 1000);
    handler.removeCallbacks(tick);
    handler.postDelayed(tick, 1000 - System.currentTimeMillis() % 1000 + 5);
  }

  void copy(Note n) {
    try {
      h.copySecret(new Totp(n.field("totp")).code(System.currentTimeMillis() / 1000));
    } catch (IllegalArgumentException e) {
      Feedback.reject(h.windowRoot);
      h.feedback.show("This setup key is not valid. Edit the item to fix it.", null, null);
    }
  }

  private TextView digits(int size) {
    TextView code = h.text("", size, Palette.GREEN);
    code.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
    code.setLetterSpacing(.02f);
    code.setMaxLines(1);
    code.setAutoSizeTextTypeUniformWithConfiguration(16, size, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    return code;
  }

  /** One code in the Codes list. A tap copies it, like every authenticator people already know. */
  void row(LinearLayout list, Note n, Runnable menu) {
    LinearLayout surface = h.row();
    surface.setPadding(h.dp(14), h.dp(13), h.dp(4), h.dp(13));
    surface.setBackground(h.controlBackground(Palette.WHITE, 0));
    String name = suite.displayName(n), account = n.field("username");
    surface.addView(Symbols.avatar(h, n.type, name));
    LinearLayout words = h.column();
    TextView label = h.text(name, 16, Palette.INK);
    label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    label.setMaxLines(1);
    label.setEllipsize(android.text.TextUtils.TruncateAt.END);
    words.addView(label);
    Note record = n.type.equals("authenticator") ? record(n) : n;
    String detail = account.equals(name) ? "" : account;
    if (record != null) {
      String place = record == n ? "In your login" : "Linked to " + suite.displayName(record);
      detail = detail.isEmpty() ? place : detail + " · " + place;
    }
    if (!detail.isEmpty()) {
      TextView under = h.text(detail, 13, Palette.MUTED);
      under.setMaxLines(1);
      under.setEllipsize(android.text.TextUtils.TruncateAt.END);
      words.addView(under);
    }
    LinearLayout line = h.row();
    TextView code = digits(29), next = h.text("", 13, Palette.MUTED);
    next.setPadding(h.dp(12), 0, 0, 0);
    next.setMaxLines(1);
    next.setAutoSizeTextTypeUniformWithConfiguration(8, 13, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
    line.addView(code, new LinearLayout.LayoutParams(0, -2, 1.4f));
    line.addView(next, new LinearLayout.LayoutParams(0, h.dp(20), 1));
    words.addView(line);
    surface.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    CodeRing ring = new CodeRing(h);
    surface.addView(ring, new LinearLayout.LayoutParams(h.dp(34), h.dp(34)));
    surface.addView(Symbols.action(h, R.drawable.ic_more, "More for " + name, menu));
    surface.setFocusable(true);
    surface.setFilterTouchesWhenObscured(true);
    surface.setContentDescription("Copy code for " + name + (account.isEmpty() ? "" : ", " + account));
    surface.setOnClickListener(v -> copy(n));
    surface.setOnLongClickListener(
        v -> {
          Feedback.hold(v);
          menu.run();
          return true;
        });
    list.addView(surface, new LinearLayout.LayoutParams(-1, -2));
    h.gap(list, 8);
    try {
      follow(new Live(new Totp(n.field("totp")), code, next, ring));
      suite.masks().add(() -> code.setText("••• •••"));
    } catch (IllegalArgumentException invalid) {
      code.setText("Check setup key");
      code.setTextColor(Palette.RED);
      ring.setVisibility(View.GONE);
      surface.setOnClickListener(v -> suite.open(n.id));
    }
  }

  /** The code on an item's own page. */
  void card(LinearLayout page, Note n, String title) {
    LinearLayout card = h.column();
    card.setBackground(h.shape(Palette.WHITE, 0, 16));
    card.setPadding(h.dp(16), h.dp(13), h.dp(12), h.dp(11));
    LinearLayout top = h.row();
    LinearLayout words = h.column();
    words.addView(h.text(title, 13, Palette.MUTED));
    TextView code = digits(34), next = h.text("", 13, Palette.MUTED);
    words.addView(code);
    words.addView(next);
    top.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    CodeRing ring = new CodeRing(h);
    top.addView(ring, new LinearLayout.LayoutParams(h.dp(46), h.dp(46)));
    card.addView(top);
    h.gap(card, 6);
    LinearLayout controls = h.row();
    Button copy = h.compact("Copy code", () -> copy(n));
    Symbols.leading(h, copy, R.drawable.ic_copy, 17);
    controls.addView(copy);
    if (n.type.equals("authenticator") && !n.id.equals(suite.detail())) {
      controls.addView(new View(h), new LinearLayout.LayoutParams(h.dp(8), 1));
      controls.addView(h.compact("Open", () -> suite.open(n.id)));
    }
    card.addView(controls);
    page.addView(card);
    h.gap(page, 10);
    try {
      follow(new Live(new Totp(n.field("totp")), code, next, ring));
      suite.masks().add(() -> code.setText("••• •••"));
    } catch (IllegalArgumentException invalid) {
      code.setText("Check setup key");
      code.setTextColor(Palette.RED);
      ring.setVisibility(View.GONE);
      next.setVisibility(View.GONE);
      copy.setVisibility(View.GONE);
    }
  }

  // Adding

  /** {@code recordId} is the login the code is for, or empty for one of its own. */
  void add(String recordId) {
    Sheet sheet =
        new Sheet(h, "Add a login code")
            .add(R.drawable.ic_qr, "Scan QR code", "From the site's two-step login page", () -> scan(recordId))
            .add(R.drawable.ic_key, "Enter setup key", "Type or paste the key the site shows", () -> suite.enterKey(recordId))
            .add(R.drawable.ic_image, "Choose a screenshot", "Read the QR code from a saved picture", () -> {
              target = recordId;
              suite.pickQrPicture();
            });
    if (!recordId.isEmpty()) {
      List<Note> free = new ArrayList<>();
      for (Note n : h.notes)
        if (n.type.equals("authenticator") && n.trashedAt == 0 && record(n) == null) free.add(n);
      if (!free.isEmpty())
        sheet.add(R.drawable.ic_link, "Link a saved code", "Use one you already have in Codes", () -> chooseCode(recordId, free));
    }
    sheet.show();
  }

  void scan(String recordId) {
    target = recordId;
    try {
      h.launchVaultActivity(
          new Intent(h, ScanActivity.class).putExtra(ScanActivity.LOGIN_CODES, true), PasswordSuite.CODE_SCAN);
    } catch (Exception e) {
      h.notice("Scanner unavailable", "Type the setup key instead.");
    }
  }

  private static String key(String stored) {
    try {
      return OtpAuth.parse(stored).secret;
    } catch (IllegalArgumentException e) {
      return "";
    }
  }

  /** Stores scanned accounts, then shows where they went. */
  void received(List<OtpAuth.Account> accounts, int unsupported) {
    String recordId = target;
    target = "";
    if (accounts == null || accounts.isEmpty()) {
      if (unsupported > 0)
        h.notice("Nothing to add", "Those are counter-based codes, which Cairn does not support.");
      return;
    }
    Note login = recordId.isEmpty() ? null : suite.find(recordId);
    if (login != null && accounts.size() == 1 && login.type.equals("login") && login.field("totp").isEmpty()) {
      Note c = login.copy();
      c.fields.put("totp", accounts.get(0).stored());
      c.modified = System.currentTimeMillis();
      if (suite.storeCandidate(c)) {
        suite.open(recordId);
        added("Login code added");
      } else suite.saveFailed();
      return;
    }
    Set<String> known = new HashSet<>();
    for (Note n : h.notes)
      if (n.trashedAt == 0 && !n.field("totp").isEmpty()) known.add(key(n.field("totp")));
    List<Note> fresh = new ArrayList<>();
    for (OtpAuth.Account a : accounts) {
      if (!known.add(a.secret)) continue;
      Note n = new Note();
      n.type = "authenticator";
      n.title = a.displayName();
      if (!a.issuer.isEmpty()) n.fields.put("username", a.name);
      n.fields.put("totp", a.stored());
      if (login != null) n.fields.put(LINK, login.id);
      fresh.add(n);
    }
    int repeated = accounts.size() - fresh.size();
    if (fresh.isEmpty()) {
      h.notice(
          accounts.size() == 1 ? "Already in Cairn" : "Nothing new to add",
          accounts.size() == 1
              ? "You already have the code for " + accounts.get(0).displayName() + "."
              : "All " + accounts.size() + " codes are already here.");
      return;
    }
    if (h.notes.size() + fresh.size() > NoteCodec.MAX_NOTES) {
      h.notice("Vault is full", "Delete some items before adding more codes.");
      return;
    }
    if (accounts.size() == 1) {
      store(fresh, repeated, unsupported);
      return;
    }
    StringBuilder names = new StringBuilder();
    for (Note n : fresh.subList(0, Math.min(12, fresh.size())))
      names.append("\n• ").append(n.title).append(n.field("username").isEmpty() ? "" : " (" + n.field("username") + ")");
    if (fresh.size() > 12) names.append("\n• and ").append(fresh.size() - 12).append(" more");
    if (repeated > 0) names.append("\n\n").append(repeated).append(" already in Cairn will be skipped.");
    if (unsupported > 0) names.append("\n\n").append(unsupported).append(" counter-based codes are not supported.");
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Add " + fresh.size() + (fresh.size() == 1 ? " code?" : " codes?"))
            .setMessage(names.substring(1))
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Add", (d, w) -> store(fresh, repeated, unsupported))
            .create());
  }

  private void store(List<Note> fresh, int repeated, int unsupported) {
    if (!suite.transaction(all -> {
      for (Note n : fresh) all.add(n.copy());
    })) return;
    suite.showSection("authenticator");
    if (fresh.size() > 1) {
      added(fresh.size() + " codes added");
      return;
    }
    Note code = suite.find(fresh.get(0).id);
    added(code.title + " added");
    Note match = record(code) == null ? suggestion(code) : null;
    if (match != null)
      h.secureDialog(
          new AlertDialog.Builder(h)
              .setTitle("Link to your login?")
              .setMessage(
                  "This looks like the code for “"
                      + suite.displayName(match)
                      + "”. Linking shows it beside the password. The code also stays in Codes.")
              .setNegativeButton("Keep separate", null)
              .setPositiveButton("Link", (d, w) -> link(code.id, match.id, false))
              .create());
  }

  private void added(String message) {
    Feedback.confirm(h.windowRoot);
    h.feedback.show(message, null, null);
  }

  private static String plain(String s) {
    return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
  }

  /** A login for the same service without a code, preferring the same account name. */
  Note suggestion(Note code) {
    String service = plain(code.title), account = code.field("username").trim();
    if (service.length() < 3) return null;
    Note found = null;
    for (Note n : h.notes) {
      if (!n.type.equals("login") || n.trashedAt != 0 || !n.field("totp").isEmpty() || !linkedTo(n.id).isEmpty())
        continue;
      if (!plain(n.title).contains(service) && !plain(n.field("url")).contains(service)) continue;
      if (!account.isEmpty() && account.equalsIgnoreCase(n.field("username").trim())) return n;
      if (found == null) found = n;
      else if (account.isEmpty()) return null;
    }
    return found;
  }

  // Links

  void link(String codeId, String recordId, boolean stay) {
    Note code = suite.find(codeId);
    if (code == null) return;
    String before = code.field(LINK);
    Note c = code.copy();
    if (recordId.isEmpty()) c.fields.remove(LINK);
    else c.fields.put(LINK, recordId);
    c.modified = System.currentTimeMillis();
    if (!suite.storeCandidate(c)) {
      suite.saveFailed();
      return;
    }
    suite.open(stay || recordId.isEmpty() ? codeId : recordId);
    Feedback.confirm(h.windowRoot);
    h.feedback.show(
        recordId.isEmpty() ? "Link removed. The code is still in Codes." : "Code linked",
        "Undo",
        () -> link(codeId, before, true));
  }

  private void chooseCode(String recordId, List<Note> free) {
    free.sort(Comparator.comparing(n -> suite.displayName(n), String.CASE_INSENSITIVE_ORDER));
    String[] labels = new String[free.size()];
    for (int i = 0; i < labels.length; i++) {
      Note n = free.get(i);
      labels[i] = suite.displayName(n) + (n.field("username").isEmpty() ? "" : " · " + n.field("username"));
    }
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Link a saved code")
            .setItems(labels, (d, which) -> link(free.get(which).id, recordId, false))
            .setNegativeButton("Cancel", null)
            .create());
  }

  /** Lets the person choose which record a stand-alone code belongs to. */
  void chooseRecord(Note code) {
    List<Note> records = new ArrayList<>();
    for (Note n : h.notes)
      if (n.trashedAt == 0 && !n.type.equals("folder") && !n.type.equals("authenticator")) records.add(n);
    if (records.isEmpty()) {
      h.notice("No records yet", "Add a login first, then link this code to it.");
      return;
    }
    Note best = suggestion(code);
    records.sort(
        Comparator.comparing((Note n) -> n != best)
            .thenComparing(n -> !n.type.equals("login"))
            .thenComparing(n -> suite.displayName(n), String.CASE_INSENSITIVE_ORDER));
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(20), h.dp(4), h.dp(20), 0);
    EditText search = h.input("Search", false, 240);
    search.setSingleLine(true);
    panel.addView(search);
    h.gap(panel, 8);
    ScrollView scroll = UiStyle.scrollArea(new ScrollView(h));
    LinearLayout rows = h.column();
    scroll.addView(rows);
    panel.addView(scroll, new LinearLayout.LayoutParams(-1, h.dp(320)));
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle("Link “" + suite.displayName(code) + "” to")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .create();
    Runnable render =
        () -> {
          rows.removeAllViews();
          String[] terms = Search.terms(search.getText().toString());
          int shown = 0;
          for (Note n : records) {
            if (!Search.matches(suite.searchText(n), terms)) continue;
            if (++shown > 60) break;
            LinearLayout row =
                h.actionRow(
                    rows,
                    suite.displayName(n),
                    suite.typeName(n.type) + (n.field("username").isEmpty() ? "" : " · " + n.field("username")),
                    () -> {
                      dialog.dismiss();
                      link(code.id, n.id, true);
                    });
            row.addView(Symbols.avatar(h, n.type, suite.displayName(n)), 0);
          }
          if (shown == 0) rows.addView(h.text("No matching records", 15, Palette.MUTED));
        };
    search.addTextChangedListener(
        new MainActivity.SimpleWatcher() {
          public void afterTextChanged(android.text.Editable value) {
            render.run();
          }
        });
    render.run();
    h.secureDialog(dialog);
  }

  // Moving a code to another authenticator

  static Bitmap qr(String value, int size) throws WriterException {
    Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
    hints.put(EncodeHintType.MARGIN, 3);
    BitMatrix m = new MultiFormatWriter().encode(value, BarcodeFormat.QR_CODE, size, size, hints);
    int[] pixels = new int[size * size];
    for (int y = 0; y < size; y++)
      for (int x = 0; x < size; x++) pixels[y * size + x] = m.get(x, y) ? Color.BLACK : Color.WHITE;
    Bitmap b = Bitmap.createBitmap(size, size, Bitmap.Config.RGB_565);
    b.setPixels(pixels, 0, size, 0, 0, size, size);
    return b;
  }

  void showSetupCode(Note n) {
    h.verifyMaster(
        "Show setup QR code",
        () -> {
          try {
            OtpAuth.Account a = OtpAuth.parse(n.field("totp"));
            a.issuer = suite.displayName(n);
            a.name = n.field("username");
            Bitmap picture = qr(a.address(true), 720);
            LinearLayout panel = h.column();
            panel.setPadding(h.dp(24), h.dp(8), h.dp(24), 0);
            ImageView view = new ImageView(h);
            view.setImageBitmap(picture);
            view.setAdjustViewBounds(true);
            view.setContentDescription("Setup QR code for " + a.issuer);
            panel.addView(view);
            h.gap(panel, 10);
            panel.addView(
                h.text(
                    "Scan this in another authenticator to make the same codes there. Anyone who"
                        + " sees it can do that too.",
                    14,
                    Palette.MUTED));
            h.secureDialog(
                new AlertDialog.Builder(h)
                    .setTitle(a.issuer)
                    .setView(panel)
                    .setPositiveButton("Done", null)
                    .create());
          } catch (IllegalArgumentException | WriterException e) {
            h.notice("Could not show the code", "Check this item's setup key.");
          }
        });
  }
}
