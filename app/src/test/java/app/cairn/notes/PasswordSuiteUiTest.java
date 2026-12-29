package app.cairn.notes;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;

@RunWith(RobolectricTestRunner.class)
@Config(shadows = HostAtomicFile.class, sdk = 35, qualifiers = "w393dp-h852dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class PasswordSuiteUiTest {
  private ActivityController<MainActivity> controller;
  private MainActivity a;

  @Before
  public void setup() throws Exception {
    Context c = RuntimeEnvironment.getApplication();
    Shadows.shadowOf(RuntimeEnvironment.getApplication())
        .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS);
    SessionGrace.setSeconds(RuntimeEnvironment.getApplication(), 0);
    for (File f : Objects.requireNonNull(c.getNoBackupFilesDir().listFiles())) f.delete();
    Note note = new Note();
    note.title = "Weekend plans";
    note.body = "Train at 9.30";
    Note login = new Note();
    login.type = "login";
    login.title = "Example account";
    login.fields.put("username", "person@example.test");
    login.changePassword("Example!test-credential-42");
    login.fields.put("totp", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
    Note card = new Note();
    card.type = "card";
    card.title = "Everyday card";
    card.fields.put("cardnumber", "4242424242424242");
    card.fields.put("cvc", "123");
    byte[] salt = VaultCrypto.randomSalt(),
        key = VaultCrypto.derive("testing password with several words".toCharArray(), salt),
        plain = NoteCodec.encode(Arrays.asList(note, login, card));
    new VaultStore(c).write(VaultCrypto.encrypt(plain, key, salt));
    Arrays.fill(key, (byte) 0);
    Arrays.fill(plain, (byte) 0);
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    a = controller.get();
    a.getPreferences(Context.MODE_PRIVATE).edit().clear().commit();
    unlock();
  }

  @After
  public void teardown() {
    SessionGrace.clear();
    if (controller != null) controller.pause().stop().destroy();
  }

  private View root() {
    return a.findViewById(android.R.id.content);
  }

  private List<View> views(View v) {
    List<View> out = new ArrayList<>();
    out.add(v);
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) out.addAll(views(g.getChildAt(i)));
    }
    return out;
  }

  private void click(String text) {
    View target =
        views(root()).stream()
            .filter(v -> (v instanceof TextView && text.contentEquals(((TextView) v).getText()))
                        || (v instanceof ImageButton && text.equals(v.getContentDescription())))
            .filter(v -> control(v) != null)
            .findFirst()
            .orElseThrow(() -> new AssertionError("Missing action: " + text));
    control(target).performClick();
  }

  /** The view a touch here would activate: the nearest clickable one around it. */
  private static View control(View v) {
    while (v != null && !v.isClickable()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
    return v;
  }

  /** Chooses from the sheet of actions that is open. */
  private void choose(String label) {
    View sheet = ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
    control(
            views(sheet).stream()
                .filter(v -> v instanceof TextView && label.contentEquals(((TextView) v).getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing choice: " + label)))
        .performClick();
    ShadowLooper.idleMainLooper();
  }

  private static void eventually(java.util.function.BooleanSupplier done) throws Exception {
    long until = System.currentTimeMillis() + 15000;
    while (!done.getAsBoolean() && System.currentTimeMillis() < until) {
      Thread.sleep(20);
      ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS);
    }
    assertTrue("timed out", done.getAsBoolean());
  }

  private void clickSection(String section) {
    View pane = root().findViewWithTag("vault-sections");
    assertNotNull(pane);
    if (pane.getVisibility() != View.VISIBLE) click("Open vault sections");
    click(section);
  }

  private boolean atPasswords() {
    return views(root()).stream()
        .anyMatch(
            v ->
                v instanceof EditText
                    && "Search passwords".contentEquals(((EditText) v).getHint()));
  }

  private boolean visible(String text) {
    return views(root()).stream()
        .anyMatch(v -> v instanceof TextView && ((TextView) v).getText().toString().contains(text));
  }

  private void unlock() throws Exception {
    EditText p =
        (EditText)
            views(root()).stream().filter(v -> v instanceof EditText).findFirst().orElseThrow();
    p.setText("testing password with several words");
    click("Unlock notebook");
    long until = System.currentTimeMillis() + 15000;
    while (!a.isUnlocked() && System.currentTimeMillis() < until) {
      Thread.sleep(30);
      ShadowLooper.idleMainLooper();
    }
    assertTrue(a.isUnlocked());
  }

  private void suite() {
    click("Vault");
    ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS);
    assertTrue(atPasswords());
  }

  private void open(String title) {
    if (!visible(title)) {
      Note note = a.notes.stream().filter(n -> n.title.equals(title)).findFirst().orElseThrow();
      String section =
          note.type.equals("card")
              ? "Cards"
              : note.type.equals("login") ? "Passwords" : "Secure notes";
      clickSection(section);
    }
    View v =
        views(root()).stream()
            .filter(w -> w instanceof TextView && ((TextView) w).getText().toString().equals(title))
            .findFirst()
            .orElseThrow();
    if (control(v) != null) control(v).performClick();
  }

  private void capture(String name) throws Exception {
    View v = a.getWindow().getDecorView();
    v.measure(
        View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(2556, View.MeasureSpec.EXACTLY));
    v.layout(0, 0, 1179, 2556);
    Bitmap b = Bitmap.createBitmap(1179, 2556, Bitmap.Config.ARGB_8888);
    v.draw(new Canvas(b));
    File dir = new File("build/qa");
    dir.mkdirs();
    try (FileOutputStream o = new FileOutputStream(new File(dir, name + ".png"))) {
      b.compress(Bitmap.CompressFormat.PNG, 100, o);
    }
    b.recycle();
  }

  @Test
  public void selectionAndCopyAreLimitedToNoteFields() {
    open("Weekend plans");
    EditText body = inputByHint("Start writing…");
    body.setSelection(5, 0);
    assertTrue(body.onTextContextMenuItem(android.R.id.copy));
    dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();
    ClipboardManager cm = a.getSystemService(ClipboardManager.class);
    assertFalse(cm.hasPrimaryClip());
    body.setSelection(0, 5);
    assertTrue(body.onTextContextMenuItem(android.R.id.copy));
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertTrue("Train".contentEquals(cm.getPrimaryClip().getItemAt(0).getText()));
    assertTrue(cm.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    assertFalse(body.onTextContextMenuItem(android.R.id.cut));
    assertFalse(body.onTextContextMenuItem(android.R.id.shareText));
    assertFalse(a.input("Password", true, 40).onTextContextMenuItem(android.R.id.copy));
    click("Done");
    suite();
    clickSection("Secure notes");
    open("Weekend plans");
    TextView display = (TextView) views(root()).stream().filter(v -> v instanceof TextView
        && ((TextView)v).isTextSelectable() && "Train at 9.30".contentEquals(((TextView)v).getText()))
        .findFirst().orElseThrow();
    android.text.Selection.setSelection((android.text.Spannable)display.getText(), 6, 8);
    assertTrue(display.onTextContextMenuItem(android.R.id.copy));
    assertTrue("at".contentEquals(cm.getPrimaryClip().getItemAt(0).getText()));
    click("Edit");
    inputByHint("Notes").setText("Edited\nline two");
    click("Copy note");
    assertTrue("Edited\nline two".contentEquals(cm.getPrimaryClip().getItemAt(0).getText()));
  }

  @Test
  public void drawerSearchShortcutsAndEmptyStates() {
    suite();
    clickSection("All items");
    assertTrue(visible("3 items"));
    assertTrue(visible("Everyday card"));
    EditText search = inputByHint("Search all items");
    search.setText(" PERSON    account ");
    assertTrue(visible("1 of 3"));
    assertFalse(visible("Everyday card"));
    search.setText("credential-42");
    assertTrue(visible("No matching items"));
    views(root()).stream().filter(v -> "Clear search".equals(v.getContentDescription()))
        .findFirst().orElseThrow().performClick();
    assertTrue(visible("Everyday card"));
    clickSection("Trash");
    assertTrue(visible("Deleted items will appear"));
    clickSection("Favourites");
    assertTrue(visible("Open an item and choose"));
    KeyEvent hotkey = new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_B, 0, KeyEvent.META_CTRL_ON);
    assertTrue(a.onKeyShortcut(KeyEvent.KEYCODE_B, hotkey));
    assertEquals(View.VISIBLE, root().findViewWithTag("vault-sections").getVisibility());
    a.onBackPressed();
    assertTrue(root().findViewWithTag("vault-toggle").hasFocus());
    assertTrue(a.onKeyShortcut(KeyEvent.KEYCODE_3, hotkey));
    assertTrue(visible("New note"));
  }

  @Test
  public void noteToolsAndQueryAreSessionOnly() throws Exception {
    inputByHint("Search your notes").setText("TRAIN weekend");
    open("Weekend plans");
    assertTrue(visible("3 words"));
    float size = inputByHint("Start writing…").getTextSize();
    click("Aa");
    assertTrue(size < inputByHint("Start writing…").getTextSize());
    click("Done");
    assertTrue("TRAIN weekend".contentEquals(inputByHint("Search your notes").getText()));
    click("Pinned");
    assertFalse(visible("Weekend plans"));
    click("All notes");
    click("Recent");
    assertTrue(visible("A–Z"));
    a.lockNow();
    unlock();
    assertEquals(0, inputByHint("Search your notes").length());
    assertTrue(visible("Recent"));
    assertTrue(Search.excerpt("x".repeat(260) + "train", Search.terms("Train")).contains("train"));
    assertEquals(3, Search.words("  café  東京\nthree "));
  }

  @Test
  public void notesLinkAndTrashKeepTheFinalUnsavedEdit() {
    suite();
    clickSection("Secure notes");
    open("Weekend plans");
    click("Open in Notes");
    inputByHint("Start writing…").setText("Last change before moving");
    click("Delete");
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertFalse(visible("Weekend plans"));
    click("Vault");
    clickSection("Trash");
    assertTrue(visible("Deleted "));
    open("Weekend plans");
    click("Restore item");
    assertTrue(visible("Last change before moving"));
  }

  @Test
  public void narrowLargeTextKeepsDrawerAndEditorUsable() {
    android.content.res.Configuration config =
        new android.content.res.Configuration(a.getResources().getConfiguration());
    config.fontScale = 1.5f;
    config.screenWidthDp = 320;
    a.getResources().updateConfiguration(config, a.getResources().getDisplayMetrics());
    suite();
    click("Open vault sections");
    View panel = root().findViewWithTag("vault-sections");
    assertEquals(View.VISIBLE, panel.getVisibility());
    View node = views(panel).stream().filter(v -> v.getContentDescription() != null &&
        v.getContentDescription().toString().startsWith("Passwords,")).findFirst().orElseThrow();
    assertTrue(node.isSelected() && node.isFocusable());
    assertTrue(node.getMinimumHeight() >= a.dp(48));
    a.onBackPressed();
    click("Notes");
    open("Weekend plans");
    assertTrue(visible("Copy note"));
    assertTrue(inputByHint("Start writing…").getTextSize() >= a.dp(18));
  }

  @Test
  public void phoneSectionsReplaceTheShellAndRestoreSearch() {
    suite();
    inputByHint("Search passwords").setText("example");
    click("Open vault sections");
    assertEquals(View.GONE, a.root.getVisibility());
    assertEquals(View.GONE, a.windowRoot.findViewWithTag("bottom-navigation").getVisibility());
    assertTrue(a.suite.drawer.fullScreen());
    click("Close vault sections");
    assertEquals(View.VISIBLE, a.root.getVisibility());
    assertEquals(View.VISIBLE, a.windowRoot.findViewWithTag("bottom-navigation").getVisibility());
    assertTrue(root().findViewWithTag("vault-toggle").hasFocus());
    assertEquals("example", inputByHint("Search passwords").getText().toString());
    click("Vault");
    assertTrue(a.suite.drawer.fullScreen());
    click("Cards");
    assertTrue(visible("Everyday card"));
    assertFalse(a.suite.drawer.fullScreen());
  }

  @Test
  @Config(qualifiers = "w1024dp-h768dp-xhdpi")
  public void tabletSectionsDockAndCollapse() {
    suite();
    assertFalse(a.suite.drawer.fullScreen());
    assertEquals(View.VISIBLE, root().findViewWithTag("vault-sections").getVisibility());
    assertEquals(View.VISIBLE, a.root.getVisibility());
    click("Collapse vault sections");
    assertEquals(View.GONE, root().findViewWithTag("vault-sections").getVisibility());
    click("Open vault sections");
    click("Cards");
    assertEquals(View.VISIBLE, root().findViewWithTag("vault-sections").getVisibility());
    assertTrue(visible("Everyday card"));
  }

  @Test
  public void longListsLoadInBatches() {
    for (int k = 0; k < 60; k++) {
      Note n = new Note();
      n.title = "Sample " + k;
      a.notes.add(n);
    }
    a.showNotes();
    assertTrue(visible("Show more notes"));
    click("Show more notes");
    assertFalse(visible("Show more notes"));
    suite();
    clickSection("All items");
    assertTrue(visible("Show more items"));
    click("Show more items");
    assertFalse(visible("Show more items"));
  }

  @Test
  public void singleLineSecretFieldsKeepPasswordMask() {
    EditText p = a.input("Secret", true, 100);
    p.setSingleLine(true);
    p.setText("fixture-secret");
    assertTrue(
        p.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
    assertFalse(
        p.getTransformationMethod()
            .getTransformation(p.getText(), p)
            .toString()
            .contains("fixture-secret"));
    p.setSingleLine(false);
    assertTrue(
        p.getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
  }

  @Test
  public void defaultNotesAndAnimatedSwitcher() throws Exception {
    assertTrue(visible("Weekend plans"));
    assertFalse(visible("Everyday card"));
    suite();
    assertEquals(View.GONE, root().findViewWithTag("vault-sections").getVisibility());
    click("Open vault sections");
    assertEquals(View.VISIBLE, root().findViewWithTag("vault-sections").getVisibility());
    assertTrue(visible("Cards"));
    a.onBackPressed();
    assertTrue(atPasswords());
    assertFalse(visible("Everyday card"));
    assertFalse(visible("Example!test-credential-42"));
    capture("password-suite");
  }

  @Test
  public void cardDetailsMasked() throws Exception {
    suite();
    open("Everyday card");
    assertFalse(visible("4242424242424242"));
    assertFalse(visible("123"));
    capture("card-details");
  }

  @Test
  public void passwordAndAuthenticatorRenderThenRehide() throws Exception {
    suite();
    open("Example account");
    assertFalse(visible("Example!test-credential-42"));
    assertTrue(visible("Login code"));
    capture("login-details");
    click("Show");
    assertTrue(visible("Example!test-credential-42"));
    click("Hide");
    assertFalse(visible("Example!test-credential-42"));
    click("Show");
    ShadowLooper.idleMainLooper(16, TimeUnit.SECONDS);
    assertFalse(visible("Example!test-credential-42"));
    assertTrue(visible("Show"));
  }

  @Test
  public void explicitPasswordSaveSurvivesLockAndPreservesHistory() throws Exception {
    suite();
    open("Example account");
    click("Edit");
    EditText field =
        (EditText)
            views(root()).stream()
                .filter(
                    v ->
                        v instanceof EditText && "Password".contentEquals(((EditText) v).getHint()))
                .findFirst()
                .orElseThrow();
    field.setText("Changed!long-test-password-77");
    assertTrue(
        field.getTransformationMethod()
            instanceof android.text.method.PasswordTransformationMethod);
    capture("login-edit");
    click("Save");
    controller.pause();
    assertFalse(a.isUnlocked());
    assertEquals("", field.getText().toString());
    byte[] sealed = new VaultStore(a).read(),
        key =
            VaultCrypto.derive(
                "testing password with several words".toCharArray(), VaultCrypto.salt(sealed)),
        plain = VaultCrypto.decrypt(sealed, key);
    Note n =
        NoteCodec.decode(plain).stream()
            .filter(x -> x.type.equals("login"))
            .findFirst()
            .orElseThrow();
    assertEquals("Changed!long-test-password-77", n.field("password"));
    assertEquals("Example!test-credential-42", n.history.get(0).value);
    Arrays.fill(key, (byte) 0);
    Arrays.fill(plain, (byte) 0);
    controller.resume();
  }

  private EditText inputByHint(String hint) {
    return (EditText)
        views(root()).stream()
            .filter(v -> v instanceof EditText && hint.contentEquals(((EditText) v).getHint()))
            .findFirst()
            .orElseThrow();
  }

  private Note login() {
    return a.notes.stream().filter(n -> n.type.equals("login")).findFirst().orElseThrow();
  }

  private AlertDialog dialog() {
    return ShadowAlertDialog.getLatestAlertDialog();
  }

  private void folderName(String name) {
    EditText input =
        (EditText)
            views(dialog().getWindow().getDecorView()).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    input.setText(name);
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    ShadowLooper.idleMainLooper();
  }

  private void createFolder(String name) {
    click("Folders");
    click("New folder");
    folderName(name);
  }

  @Test
  public void passwordHistoryOnlyRecordsDeliberateSaves() {
    suite();
    open("Example account");
    click("Edit");
    String original = login().field("password");
    long changed = login().passwordChanged;
    EditText password = inputByHint("Password");
    for (String partial : new String[] {"N", "New incomplete", "New complete password!42"}) {
      password.setText(partial);
      ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
      assertEquals(original, login().field("password"));
      assertEquals(changed, login().passwordChanged);
      assertTrue(login().history.isEmpty());
    }
    inputByHint("Title").setText("Renamed while typing");
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    assertEquals("Renamed while typing", login().title);
    click("Save");
    assertEquals("New complete password!42", login().field("password"));
    assertEquals(1, login().history.size());
    assertEquals(original, login().history.get(0).value);
    // Save lands on the item itself, with the secret masked again.
    assertTrue(visible("Renamed while typing"));
    assertTrue(visible("Edit"));
    assertFalse(visible("New complete password!42"));
    click("Edit");
    click("Save");
    assertEquals(1, login().history.size());
    click("Edit");
    inputByHint("Password").setText("Second completed password!43");
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    click("Save");
    assertEquals(2, login().history.size());
    assertEquals("New complete password!42", login().history.get(0).value);
  }

  @Test
  public void unsavedPasswordCannotLeakIntoDiskOrHistoryOnLock() throws Exception {
    suite();
    open("Example account");
    click("Edit");
    inputByHint("Password").setText("Half typed");
    inputByHint("Title").setText("Other fields still autosave");
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    a.lockNow();
    byte[] sealed = new VaultStore(a).read();
    byte[] key =
        VaultCrypto.derive(
            "testing password with several words".toCharArray(), VaultCrypto.salt(sealed));
    byte[] plain = VaultCrypto.decrypt(sealed, key);
    List<Note> saved = NoteCodec.decode(plain);
    Note n = saved.stream().filter(x -> x.type.equals("login")).findFirst().orElseThrow();
    assertEquals("Example!test-credential-42", n.field("password"));
    assertEquals("Other fields still autosave", n.title);
    assertTrue(n.history.isEmpty());
    assertFalse(new String(plain, java.nio.charset.StandardCharsets.UTF_8).contains("Half typed"));
    saved.forEach(Note::clear);
    Arrays.fill(key, (byte) 0);
    Arrays.fill(plain, (byte) 0);
  }

  @Test
  public void leavingPasswordEditOffersSaveDiscardAndKeepEditing() {
    suite();
    open("Example account");
    click("Edit");
    inputByHint("Password").setText("Pending password!42");
    click("Folders");
    assertTrue(dialog().isShowing());
    dialog().getButton(AlertDialog.BUTTON_NEUTRAL).performClick();
    ShadowLooper.idleMainLooper();
    assertEquals("Pending password!42", inputByHint("Password").getText().toString());
    a.onBackPressed();
    dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertTrue(visible("Edit"));
    assertEquals("Example!test-credential-42", login().field("password"));
    assertTrue(login().history.isEmpty());
    click("Edit");
    inputByHint("Password").setText("Saved using prompt!42");
    click("Folders");
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertTrue(visible("Search folders") || inputByHint("Search folders") != null);
    assertEquals("Saved using prompt!42", login().field("password"));
    assertEquals(1, login().history.size());
  }

  @Test
  public void resizingPreservesUnsavedPasswordWithoutCreatingHistory() {
    suite();
    open("Example account");
    click("Edit");
    inputByHint("Password").setText("Still typing!42");
    android.content.res.Configuration c =
        new android.content.res.Configuration(a.getResources().getConfiguration());
    c.screenWidthDp = 800;
    a.getResources().updateConfiguration(c, a.getResources().getDisplayMetrics());
    a.onConfigurationChanged(c);
    assertEquals("Still typing!42", inputByHint("Password").getText().toString());
    assertTrue(login().history.isEmpty());
    assertEquals("Example!test-credential-42", login().field("password"));
    click("Save");
    assertEquals(1, login().history.size());
  }

  @Test
  public void folderTabShowsCountsAndMixedItemTypes() throws Exception {
    createFolder("Travel");
    assertTrue(visible("No items here"));
    click("Add existing items");
    ListView items = dialog().getListView();
    for (int i = 0; i < items.getCount(); i++) {
      items.setItemChecked(i, true);
      items
          .getOnItemClickListener()
          .onItemClick(items, items.getChildAt(i), i, items.getItemIdAtPosition(i));
    }
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertTrue(visible("Example account"));
    assertTrue(visible("Everyday card"));
    assertTrue(visible("Weekend plans"));
    assertTrue(
        a.notes.stream()
            .filter(n -> !n.type.equals("folder"))
            .allMatch(n -> n.folder.equals("Travel")));
    capture("folder-contents");
    open("Example account");
    a.onBackPressed();
    assertTrue(visible("Add existing items"));
    a.onBackPressed();
    assertTrue(visible("Travel"));
    assertTrue(visible("3 items"));
    capture("folders-home");
    inputByHint("Search folders").setText("does not exist");
    assertFalse(visible("Travel"));
    assertTrue(visible("No matching folders"));
  }

  @Test
  public void folderRenameRejectsDuplicateAndDeleteKeepsItems() {
    createFolder("Travel");
    click("Add existing items");
    ListView items = dialog().getListView();
    for (int i = 0; i < items.getCount(); i++) {
      items.setItemChecked(i, true);
      items
          .getOnItemClickListener()
          .onItemClick(items, items.getChildAt(i), i, items.getItemIdAtPosition(i));
    }
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    click("Folder options");
    dialog().getListView().performItemClick(null, 0, 0);
    folderName("Trips");
    assertTrue(
        a.notes.stream()
            .filter(n -> !n.type.equals("folder"))
            .allMatch(n -> n.folder.equals("Trips")));
    click("Folders");
    click("New folder");
    folderName("trips");
    assertTrue(dialog().isShowing());
    assertEquals(1, a.notes.stream().filter(n -> n.type.equals("folder")).count());
    dialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();
    click("Trips");
    click("Folder options");
    dialog().getListView().performItemClick(null, 1, 1);
    assertTrue(dialog().isShowing());
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertEquals(3, a.notes.size());
    assertTrue(a.notes.stream().allMatch(n -> n.folder.isEmpty()));
    click("Unfiled");
    assertTrue(visible("Example account"));
    assertTrue(visible("Everyday card"));
  }

  @Test
  public void itemsCanMoveFoldersAndNewItemsInheritFolder() {
    createFolder("Travel");
    click("New item");
    choose("Login");
    inputByHint("Title").setText("Travel account");
    inputByHint("Password").setText("Deliberately saved first password!42");
    click("Save");
    Note item =
        a.notes.stream().filter(n -> n.title.equals("Travel account")).findFirst().orElseThrow();
    assertEquals("Travel", item.folder);
    assertTrue(item.history.isEmpty());
    assertTrue(visible("Travel account"));
    open("Travel account");
    click("Move to folder");
    dialog().getListView().performItemClick(null, 0, 0);
    assertEquals(
        "",
        a.notes.stream()
            .filter(n -> n.title.equals("Travel account"))
            .findFirst()
            .orElseThrow()
            .folder);
    a.onBackPressed();
    assertFalse(visible("Travel account"));
  }

  @Test
  public void abandonedNewItemsAndNotesAreNeverStored() throws Exception {
    byte[] before = new VaultStore(a).read();
    click("New note");
    a.onBackPressed();
    suite();
    click("Add login");
    assertTrue(visible("New login"));
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    click("Save");
    assertTrue(visible("Add a name or some details first."));
    a.onBackPressed();
    assertTrue(atPasswords());
    click("Add login");
    a.lockNow();
    assertArrayEquals(before, new VaultStore(a).read());
    unlock();
    assertEquals(3, a.notes.size());
  }

  @Test
  public void newLoginCanRevealItsPasswordAndSaveShowsTheItem() throws Exception {
    suite();
    click("Add login");
    inputByHint("Title").setText("Fresh account");
    EditText password = inputByHint("Password");
    password.setText("First typed");
    ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS);
    password.setText("First typed, then finished!42");
    assertTrue(
        password.getTransformationMethod()
            instanceof android.text.method.PasswordTransformationMethod);
    click("Show");
    assertFalse(
        password.getTransformationMethod()
            instanceof android.text.method.PasswordTransformationMethod);
    click("Hide");
    assertTrue(
        password.getTransformationMethod()
            instanceof android.text.method.PasswordTransformationMethod);
    click("Generate strong password");
    assertEquals(20, password.length());
    assertFalse(
        password.getTransformationMethod()
            instanceof android.text.method.PasswordTransformationMethod);
    password.setText("First typed, then finished!42");
    capture("login-new");
    click("Save");
    assertTrue(visible("Fresh account"));
    assertTrue(visible("Edit"));
    assertFalse(visible("First typed, then finished!42"));
    Note saved =
        a.notes.stream().filter(n -> n.title.equals("Fresh account")).findFirst().orElseThrow();
    assertEquals("First typed, then finished!42", saved.field("password"));
    assertTrue(saved.history.isEmpty());
    a.onBackPressed();
    assertTrue(atPasswords());
    assertTrue(visible("Fresh account"));
  }

  @Test
  public void toolsRender() throws Exception {
    suite();
    click("Tools");
    for (String text :
        Arrays.asList(
            "Import NordPass / browser CSV", "Android autofill", "Folders", "Document due dates"))
      assertTrue(visible(text));
    capture("suite-tools");
  }

  @Test
  public void backReturnsThroughCardsEditorDetailsAndSectionWithoutLocking() throws Exception {
    suite();
    open("Everyday card");
    click("Edit");
    a.onBackPressed();
    assertTrue(a.isUnlocked());
    assertTrue(visible("Everyday card"));
    assertTrue(visible("Card number"));
    a.onBackPressed();
    assertTrue(a.isUnlocked());
    assertTrue(visible("Add card"));
    assertFalse(visible("Example account"));
    capture("cards-section");
    a.onBackPressed();
    assertTrue(atPasswords());
    assertTrue(a.isUnlocked());
    click("Tools");
    click("Password health");
    a.onBackPressed();
    assertTrue(visible("Document due dates"));
    a.onBackPressed();
    assertTrue(atPasswords());
    click("Settings");
    a.onBackPressed();
    assertTrue(atPasswords());
    a.onBackPressed();
    assertTrue(visible("Weekend plans"));
    assertTrue(a.isUnlocked());
  }

  @Test
  public void backFromNotesSecurityAndTransferReturnsToNotes() {
    click("Settings");
    a.onBackPressed();
    assertTrue(a.isUnlocked());
    assertTrue(visible("Weekend plans"));
    a.showTransfer();
    a.onBackPressed();
    assertTrue(a.isUnlocked());
    assertTrue(visible("Weekend plans"));
  }

  @Test
  public void defaultScreenPreferenceSurvivesLockAndCanBeChangedBack() throws Exception {
    click("Settings");
    click("Open after unlock: Notes");
    AlertDialog choice = ShadowAlertDialog.getLatestAlertDialog();
    choice.getListView().performItemClick(null, 1, 1);
    a.lockNow();
    unlock();
    assertTrue(atPasswords());
    assertFalse(visible("Weekend plans"));
    click("Settings");
    capture("startup-preferences");
    click("Open after unlock: Password manager");
    choice = ShadowAlertDialog.getLatestAlertDialog();
    choice.getListView().performItemClick(null, 0, 0);
    a.lockNow();
    unlock();
    assertTrue(visible("Weekend plans"));
    assertTrue(a.isUnlocked());
  }

  @Test
  public void ownedFilePickerReturnsToToolsWithoutUnlockingAgain() throws Exception {
    suite();
    click("Tools");
    click("Import encrypted Cairn file");
    controller.pause();
    a.onTopResumedActivityChanged(false);
    assertTrue(a.isUnlocked());
    assertEquals(View.INVISIBLE, a.root.getVisibility());
    a.onActivityResult(32, Activity.RESULT_CANCELED, null);
    controller.resume();
    assertTrue(a.isUnlocked());
    assertEquals(View.VISIBLE, a.root.getVisibility());
    assertTrue(visible("Import encrypted Cairn file"));
    a.onBackPressed();
    assertTrue(atPasswords());
  }

  @Test
  public void selectedEncryptedFileContinuesWithoutUnlockingDestinationAgain() throws Exception {
    File file = File.createTempFile("cairn-selected", ".cairn");
    try {
      try (FileOutputStream out = new FileOutputStream(file)) {
        out.write(new VaultStore(a).read());
      }
      suite();
      click("Tools");
      click("Import encrypted Cairn file");
      controller.pause();
      a.onActivityResult(32, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(file)));
      controller.resume();
      assertTrue(a.isUnlocked());
      eventually(
          () -> {
            AlertDialog d = ShadowAlertDialog.getLatestAlertDialog();
            return d != null && "Open encrypted Cairn file".contentEquals(String.valueOf(Shadows.shadowOf(d).getTitle()));
          });
      AlertDialog prompt = ShadowAlertDialog.getLatestAlertDialog();
      assertEquals("Open encrypted Cairn file", Shadows.shadowOf(prompt).getTitle().toString());
      assertTrue(visible("Import encrypted Cairn file"));
      prompt.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
      assertTrue(a.isUnlocked());
    } finally {
      file.delete();
    }
  }

  @Test
  public void filePickerTimeoutStillLocksAndScrubsTheVault() {
    suite();
    click("Tools");
    click("Import encrypted Cairn file");
    controller.pause();
    assertTrue(a.isUnlocked());
    ShadowLooper.idleMainLooper(61, TimeUnit.SECONDS);
    assertFalse(a.isUnlocked());
    assertFalse(visible("Example account"));
    a.onActivityResult(32, Activity.RESULT_CANCELED, null);
    controller.resume();
    assertFalse(a.isUnlocked());
  }

  @Test
  public void screenOffStillLocksDuringAnOwnedFilePicker() throws Exception {
    suite();
    click("Tools");
    click("Import encrypted Cairn file");
    controller.pause();
    assertTrue(a.isUnlocked());
    Field receiverField = MainActivity.class.getDeclaredField("screenOff");
    receiverField.setAccessible(true);
    BroadcastReceiver receiver = (BroadcastReceiver) receiverField.get(a);
    receiver.onReceive(a, new Intent(Intent.ACTION_SCREEN_OFF));
    assertFalse(a.isUnlocked());
    assertFalse(visible("Example account"));
    a.onActivityResult(32, Activity.RESULT_CANCELED, null);
    controller.resume();
    assertFalse(a.isUnlocked());
  }

  @Test
  public void arbitraryExternalActivityCannotReceiveTheFilePickerGrace() {
    try {
      a.launchVaultActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.test")), 99);
      fail("Unrelated activities cannot suppress background locking");
    } catch (IllegalArgumentException expected) {
      controller.pause();
      assertFalse(a.isUnlocked());
    }
  }

  @Test
  public void backgroundScrubsSuiteAndKey() throws Exception {
    suite();
    open("Example account");
    Field f = MainActivity.class.getDeclaredField("key");
    f.setAccessible(true);
    byte[] held = (byte[]) f.get(a);
    controller.pause();
    assertFalse(a.isUnlocked());
    assertArrayEquals(new byte[32], held);
    assertFalse(visible("person@example.test"));
    assertFalse(visible("Example account"));
    controller.resume();
  }

  @Test
  public void csvWaitsForUnlockAndConfirmation() throws Exception {
    byte[] before = new VaultStore(a).read();
    File file = File.createTempFile("cairn-test", ".csv");
    try {
      try (FileOutputStream out = new FileOutputStream(file)) {
        out.write(
            "name,url,username,password\nImported account,https://example.test,user,Imported!long-test-password\n"
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
      }
      controller.pause();
      a.onActivityResult(31, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(file)));
      controller.resume();
      assertArrayEquals(before, new VaultStore(a).read());
      ShadowAlertDialog.getLatestAlertDialog()
          .getButton(AlertDialog.BUTTON_POSITIVE)
          .performClick();
      ShadowLooper.idleMainLooper();
      unlock();
      assertArrayEquals(before, new VaultStore(a).read());
      AlertDialog preview = ShadowAlertDialog.getLatestAlertDialog();
      assertEquals("Import", preview.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
      preview.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
      ShadowLooper.idleMainLooper();
      clickSection("Passwords");
      assertTrue(visible("Imported account"));
      assertFalse(visible("Imported!long-test-password"));
      assertTrue(
          a.notes.stream()
              .anyMatch(
                  n ->
                      n.title.equals("Imported account")
                          && n.field("password").equals("Imported!long-test-password")));
    } finally {
      file.delete();
    }
  }

  @Test
  public void bottomNavigationIsAvailableFromItemDetailsAndMasksOnSwitch() {
    suite();
    open("Example account");
    click("Show");
    assertTrue(visible("Example!test-credential-42"));
    for (String label : AppNavigation.LABELS) assertTrue(visible(label));
    assertNotNull(a.windowRoot.findViewWithTag("bottom-navigation"));
    click("Notes");
    assertTrue(visible("Weekend plans"));
    assertFalse(visible("Example!test-credential-42"));
    assertTrue(a.isUnlocked());
  }

  @Test
  public void changingMainTabsSavesTheOpenEditor() {
    suite();
    open("Example account");
    click("Edit");
    EditText name =
        (EditText)
            views(root()).stream()
                .filter(
                    v -> v instanceof EditText && "Title".contentEquals(((EditText) v).getHint()))
                .findFirst()
                .orElseThrow();
    name.setText("Updated account");
    click("Notes");
    click("Vault");
    assertTrue(visible("Updated account"));
    assertTrue(a.isUnlocked());
  }

  @Test
  public void codesAreVisibleWithoutOpeningAccountDetails() throws Exception {
    click("Codes");
    assertTrue(visible("Example account"));
    assertTrue(visible("In your login"));
    assertTrue(
        views(root()).stream()
            .anyMatch(v -> v instanceof TextView && ((TextView) v).getText().toString().matches("\\d{3} \\d{3}")));
    assertFalse(visible("Example!test-credential-42"));
    capture("codes-tab");
  }

  @Test
  public void generatorIsAPageWithPersistentNavigation() throws Exception {
    click("Tools");
    click("Generator");
    assertTrue(visible("Generate"));
    assertNotNull(a.windowRoot.findViewWithTag("bottom-navigation"));
    capture("generator-page");
    a.onBackPressed();
    assertTrue(visible("Document due dates"));
    assertTrue(a.isUnlocked());
  }

  @Test
  @Config(qualifiers = "w800dp-h1280dp-xhdpi")
  public void wideScreensUseAPersistentRail() throws Exception {
    click("Vault");
    assertNotNull(a.windowRoot.findViewWithTag("navigation-rail"));
    assertNull(a.windowRoot.findViewWithTag("bottom-navigation"));
    for (String label : AppNavigation.LABELS) assertTrue(visible(label));
    capture("wide-rail");
  }

  @Test
  public void vaultTabRemembersItemTypeWithinSession() {
    suite();
    clickSection("Cards");
    click("Notes");
    click("Vault");
    assertTrue(visible("Everyday card"));
    assertFalse(visible("Example account"));
    assertTrue(visible("Add card"));
    click("Codes");
    click("Vault");
    assertTrue(visible("Add card"));
    assertTrue(a.isUnlocked());
  }

  @Test
  public void changingLayoutWidthPreservesEditorAndSession() {
    suite();
    open("Example account");
    click("Edit");
    EditText name =
        (EditText)
            views(root()).stream()
                .filter(
                    v -> v instanceof EditText && "Title".contentEquals(((EditText) v).getHint()))
                .findFirst()
                .orElseThrow();
    name.setText("Saved through resize");
    android.content.res.Configuration configuration =
        new android.content.res.Configuration(a.getResources().getConfiguration());
    configuration.screenWidthDp = 800;
    a.getResources().updateConfiguration(configuration, a.getResources().getDisplayMetrics());
    a.onConfigurationChanged(configuration);
    assertTrue(a.isUnlocked());
    assertNotNull(a.windowRoot.findViewWithTag("navigation-rail"));
    a.onBackPressed();
    assertTrue(visible("Saved through resize"));
  }

  @Test
  public void lockingRemovesGlobalNavigation() {
    a.lockNow();
    assertNull(a.windowRoot.findViewWithTag("bottom-navigation"));
    assertNull(a.windowRoot.findViewWithTag("navigation-rail"));
    assertFalse(a.isUnlocked());
  }

  @Test
  public void masterRotationPreservesItemsAndOldBackup() throws Exception {
    byte[] old = new VaultStore(a).read();
    Field f = MainActivity.class.getDeclaredField("key");
    f.setAccessible(true);
    byte[] held = (byte[]) f.get(a);
    click("Settings");
    click("Change master password");
    AlertDialog verify = ShadowAlertDialog.getLatestAlertDialog();
    EditText p =
        (EditText)
            views(verify.getWindow().getDecorView()).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    p.setText("testing password with several words");
    verify.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    long until = System.currentTimeMillis() + 15000;
    while (ShadowAlertDialog.getLatestAlertDialog() == verify
        && System.currentTimeMillis() < until) {
      Thread.sleep(30);
      ShadowLooper.idleMainLooper();
    }
    AlertDialog change = ShadowAlertDialog.getLatestAlertDialog();
    List<View> fields = views(change.getWindow().getDecorView());
    for (View v : fields)
      if (v instanceof EditText) ((EditText) v).setText("new testing password with several words");
    change.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    until = System.currentTimeMillis() + 15000;
    while (a.isUnlocked() && System.currentTimeMillis() < until) {
      Thread.sleep(30);
      ShadowLooper.idleMainLooper();
    }
    assertFalse(a.isUnlocked());
    assertArrayEquals(new byte[32], held);
    byte[] current = new VaultStore(a).read(),
        newKey =
            VaultCrypto.derive(
                "new testing password with several words".toCharArray(), VaultCrypto.salt(current)),
        oldKey =
            VaultCrypto.derive(
                "testing password with several words".toCharArray(), VaultCrypto.salt(old));
    assertEquals(3, NoteCodec.decode(VaultCrypto.decrypt(current, newKey)).size());
    assertEquals(3, NoteCodec.decode(VaultCrypto.decrypt(old, oldKey)).size());
    byte[] wrong =
        VaultCrypto.derive(
            "testing password with several words".toCharArray(), VaultCrypto.salt(current));
    assertThrows(Exception.class, () -> VaultCrypto.decrypt(current, wrong));
    Arrays.fill(newKey, (byte) 0);
    Arrays.fill(oldKey, (byte) 0);
    Arrays.fill(wrong, (byte) 0);
  }

  private static final String KEY = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

  private View described(String part) {
    return views(root()).stream()
        .filter(v -> v.isClickable() && String.valueOf(v.getContentDescription()).contains(part))
        .findFirst()
        .orElseThrow(() -> new AssertionError("Nothing described as " + part));
  }

  private Note stored(String title) {
    return a.notes.stream().filter(n -> n.title.equals(title)).findFirst().orElse(null);
  }

  /** Hands over accounts the way the scanner does. */
  private void scan(String target, String... addresses) {
    List<OtpAuth.Account> accounts = new ArrayList<>();
    for (String address : addresses) accounts.add(OtpAuth.parse(address));
    a.suite.codes.target = target;
    a.suite.codes.received(accounts, 0);
    ShadowLooper.idleMainLooper();
  }

  @Test
  public void codesCanBeAddedWithoutAnyLogin() throws Exception {
    click("Codes");
    click("Add code");
    choose("Enter setup key");
    inputByHint("Title").setText("Mail service");
    click("Save");
    assertTrue(visible("Add the setup key"));
    assertNull(stored("Mail service"));
    inputByHint("Setup key").setText("gezd gnbv gy3t qojq gezd gnbv gy3t qojq");
    click("Save");
    Note code = stored("Mail service");
    assertEquals("authenticator", code.type);
    assertEquals(KEY, code.field("totp"));
    assertTrue(code.field("password").isEmpty());
    click("Codes");
    assertTrue(visible("Mail service"));
    capture("codes-standalone");
  }

  @Test
  public void scannedCodesLinkToRecordsAndMarkThemInTheVault() throws Exception {
    Note login = stored("Everyday card");
    Note other = new Note();
    other.type = "login";
    other.title = "Forge";
    other.fields.put("username", "me@example.test");
    a.notes.add(other);
    a.persist();
    scan("", "otpauth://totp/Forge:me@example.test?secret=" + KEY + "7777&issuer=Forge");
    // The matching login is offered; accepting shows the code beside its password.
    assertEquals("Link to your login?", Shadows.shadowOf(dialog()).getTitle().toString());
    dialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertEquals(1, a.suite.codes.linkedTo(other.id).size());
    assertTrue(visible("Login code · Forge"));
    capture("linked-code");
    suite();
    assertNotNull(described("Forge, has a login code"));
    assertNotNull(described("Example account, has a login code"));
    capture("vault-indicators");
    // The same key again is recognised instead of stored twice.
    int before = a.notes.size();
    scan("", "otpauth://totp/Forge:me@example.test?secret=" + KEY + "7777&issuer=Forge");
    assertEquals("Already in Cairn", Shadows.shadowOf(dialog()).getTitle().toString());
    assertEquals(before, a.notes.size());
    assertNotNull(login);
  }

  @Test
  public void scanningFromALoginFillsItsOwnCode() throws Exception {
    Note login = new Note();
    login.type = "login";
    login.title = "Bare login";
    a.notes.add(login);
    a.persist();
    scan(login.id, "otpauth://totp/Any:me?secret=" + KEY + "&digits=8");
    assertEquals(8, OtpAuth.parse(stored("Bare login").field("totp")).digits);
    assertTrue(visible("Bare login"));
    assertTrue(visible("Login code"));
  }

  @Test
  public void deletingOffersUndo() throws Exception {
    suite();
    described("More for Example account").performClick();
    choose("Move to Trash");
    assertTrue(stored("Example account").trashedAt != 0);
    assertTrue(visible("Example account moved to Trash"));
    click("Undo");
    assertEquals(0, stored("Example account").trashedAt);
  }

  @Test
  public void largeFilesAreEncryptedBesideTheVaultAndSurviveBackup() throws Exception {
    File source = File.createTempFile("cairn-large", ".bin");
    try {
      byte[] data = new byte[3 * FileVault.CHUNK + 99];
      new Random(3).nextBytes(data);
      java.nio.file.Files.write(source.toPath(), data);
      long before = new VaultStore(a).read().length;
      suite();
      open("Example account");
      click("Add files");
      controller.pause();
      a.onActivityResult(PasswordSuite.ATTACH_IMPORT, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(source)));
      controller.resume();
      eventually(() -> stored("Example account").attachments.size() == 1);
      Note.Attachment file = stored("Example account").attachments.get(0);
      FileVault.Ref ref = FileVault.ref(file);
      assertEquals(data.length, ref.size);
      assertArrayEquals(data, a.files.contents(ref, data.length));
      assertTrue("the vault itself stays small", new VaultStore(a).read().length < before + 2000);
      suite();
      assertNotNull(described("Example account, has a login code, 1 file"));
      open("Example account");
      assertTrue(visible("1 FILE"));
      capture("details-file");
    } finally {
      source.delete();
    }
  }

  @Test
  public void darkThemeKeepsTextReadable() throws Exception {
    Palette.preferences(a).edit().putString("theme", "dark").commit();
    try {
      Palette.use(true);
      for (int[] pair :
          new int[][] {
            {Palette.INK, Palette.PAPER}, {Palette.INK, Palette.WHITE}, {Palette.MUTED, Palette.PAPER},
            {Palette.MUTED, Palette.WHITE}, {Palette.GREEN, Palette.PAPER}, {Palette.GREEN, Palette.TINT},
            {Palette.RED, Palette.PAPER}, {Palette.AMBER, Palette.WHITE}, {Palette.ON_FILL, Palette.FILL}
          }) assertTrue(Integer.toHexString(pair[0]) + " on " + Integer.toHexString(pair[1]), contrast(pair[0], pair[1]) >= 4.5);
      Palette.use(false);
      for (int[] pair :
          new int[][] {
            {Palette.INK, Palette.PAPER}, {Palette.MUTED, Palette.PAPER}, {Palette.MUTED, Palette.WHITE},
            {Palette.MUTED, Palette.FIELD}, {Palette.GREEN, Palette.TINT}, {Palette.RED, Palette.PAPER},
            {Palette.AMBER, Palette.PAPER}, {Palette.ON_FILL, Palette.FILL}
          }) assertTrue(Integer.toHexString(pair[0]) + " on " + Integer.toHexString(pair[1]), contrast(pair[0], pair[1]) >= 4.5);
    } finally {
      Palette.preferences(a).edit().clear().commit();
      Palette.use(false);
    }
  }

  private static double contrast(int a, int b) {
    double x = android.graphics.Color.luminance(a) + .05, y = android.graphics.Color.luminance(b) + .05;
    return Math.max(x, y) / Math.min(x, y);
  }
}
