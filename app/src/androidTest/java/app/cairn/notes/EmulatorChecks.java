package app.cairn.notes;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Real-Android user-story checks. Refuses to seed or change data on physical devices. */
public final class EmulatorChecks extends Instrumentation {
  private static final String PASSWORD = "Emulator only testing password 123";
  private MainActivity activity;
  private int passed;
  private String interop;
  private final List<String> checks = new ArrayList<>();

  @Override
  public void onCreate(Bundle arguments) {
    super.onCreate(arguments);
    interop = arguments == null ? null : arguments.getString("passkeys");
    start();
  }

  @Override
  public void onStart() {
    Bundle result = new Bundle();
    try {
      if (!Build.HARDWARE.equals("ranchu") && !Build.HARDWARE.equals("goldfish"))
        throw new IllegalStateException("These fixture-seeding checks are emulator-only");
      if (interop != null) {
        if ("master".equals(interop)) checkMasterPrompt();
        else if ("export".equals(interop)) checkPasskeys();
        else if ("verify".equals(interop)) verifyWindowsPasskey();
        else throw new AssertionError("Unknown passkey test");
        result.putString("status","passed");
        result.putString("stream",String.join("\n",checks));
        finish(Activity.RESULT_OK,result);
        return;
      }
      if (Build.VERSION.SDK_INT >= 34) checkPasskeys();
      clearFixture();
      activity = (MainActivity) startActivitySync(new Intent(getTargetContext(), MainActivity.class)
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitFor(this::active, "Welcome did not appear");
      waitForIdleSync();
      capture("welcome");
      click("Create a new vault");
      capture("create");
      click("Back to setup");
      require(visible("Use an existing vault"), "New vault setup can return to the welcome screen");
      main(() -> activity.finish());
      waitForIdleSync();
      seed();
      // Connect the input automation service before launching the app, not at the first Back.
      getUiAutomation();
      activity =
          (MainActivity)
              startActivitySync(
                  new Intent(getTargetContext(), MainActivity.class)
                      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
      waitFor(this::active, "Lock screen did not appear");
      waitForIdleSync();
      capture("locked");
      unlock();
      require(visible("Emulator note"), "Notes opens by default");
      click("Emulator note");
      setInput("Start writing…", "North path\nMeet at noon · café");
      waitFor(() -> visible("6 words"), "Word count did not settle");
      waitFor(() -> visible("Saved on this phone"), "Autosave did not finish");
      capture("note-editor");
      main(() -> {
        EditText body = (EditText) views(activity.root).stream().filter(v -> v instanceof EditText
            && "Start writing…".contentEquals(((EditText)v).getHint())).findFirst().orElseThrow();
        body.requestFocus();
        body.setSelection(0, 5);
      });
      sendKeySync(new KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON));
      sendKeySync(new KeyEvent(0, 0, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_C, 0, KeyEvent.META_CTRL_ON));
      waitFor(() -> !active(), "First-copy confirmation did not take focus");
      waitForIdleSync();
      main(() -> {
        try {
          java.lang.reflect.Field field = MainActivity.class.getDeclaredField("activeDialog");
          field.setAccessible(true);
          AlertDialog dialog = (AlertDialog)field.get(activity);
          if (dialog == null) throw new AssertionError("Missing first-copy warning");
          dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        } catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
      });
      waitFor(this::active, "Copy prompt did not close");
      require(clipMatches("North"), "Ctrl+C sends only the selection with the sensitive flag");
      click("Copy note");
      require(clipMatches("North path\nMeet at noon · café"), "Copy note keeps line breaks and Unicode");
      click("Done");
      main(() -> activity.lockNow());
      unlock();
      click("Emulator note");
      require(visible("Meet at noon"), "Edited note survives lock and unlock");
      click("Done");
      capture("notes-list");
      click("Settings");
      require(visible("Keyboard shortcuts") && visible("Version "), "Settings shows shortcut help and version");
      back();
      require(
          unlocked() && visible("Emulator note"), "Back from Notes settings preserves the session");
      click("Tools");
      click("Encrypted backup / transfer");
      capture("transfer");
      back();
      require(unlocked() && visible("Generator"), "Back from transfer returns to Tools");
      click("Vault");
      require(
          visible("Add login") && !visible("Daily debit card"),
          "Vault opens directly to saved passwords");
      capture("vault-home");
      swipe(.72f, .55f, .27f, .55f);
      assertFullScreenSections("bottom-navigation");
      capture("swipe-open");
      swipe(.25f, .42f, .8f, .42f);
      require(!activity.suite.drawer.fullScreen() && visible("Add login"),
          "Right swipe restores Vault without opening a row");
      swipe(.60f, .55f, .51f, .55f);
      require(!activity.suite.drawer.fullScreen(), "Short drag settles on the current page");
      click("Open vault sections");
      click("All items");
      capture("all-items");
      swipe(.55f, .7f, .48f, .4f);
      require(!activity.suite.drawer.fullScreen(), "Vertical scrolling keeps Vault visible");
      swipe(.75f, .45f, .25f, .45f);
      require(activity.suite.drawer.fullScreen(), "Swipe across a card cancels its tap");
      systemKey(KeyEvent.KEYCODE_BACK);
      waitFor(() -> !activity.suite.drawer.fullScreen(), "Back dismisses after swipe");
      back();
      require(
          activity.windowRoot.findViewWithTag("bottom-navigation") != null,
          "Phone has a persistent bottom navigation bar");
      for (String label : AppNavigation.LABELS)
        require(visible(label), label + " is directly accessible");
      click("Open vault sections");
      assertFullScreenSections("bottom-navigation");
      capture("vault-drawer");
      systemKey(KeyEvent.KEYCODE_BACK);
      waitFor(() -> activity.windowRoot.findViewWithTag("vault-sections").getVisibility()
          == View.GONE, "Back closes the drawer");
      require(visible("Add login"), "Drawer closes without leaving the section");
      click("Vault");
      assertFullScreenSections("bottom-navigation");
      click("Cards");
      require(
          visible("Daily debit card") && !visible("Email account"),
          "Cards is separate from passwords");
      require(visible("Add card"), "Card creation has its own action");
      capture("cards");
      click("Daily debit card");
      click("Edit");
      setInput("Cardholder", "Updated cardholder");
      main(
          () -> {
            EditText field =
                (EditText)
                    views(activity.root).stream()
                        .filter(
                            v ->
                                v instanceof EditText
                                    && "Cardholder".contentEquals(((EditText) v).getHint()))
                        .findFirst()
                        .orElseThrow();
            field.requestFocus();
            ((android.view.inputmethod.InputMethodManager)
                    activity.getSystemService(Context.INPUT_METHOD_SERVICE))
                .showSoftInput(field, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
          });
      waitFor(
          () -> {
            AtomicReference<Boolean> visible = new AtomicReference<>(false);
            main(
                () ->
                    visible.set(
                        activity.root.getRootWindowInsets().isVisible(WindowInsets.Type.ime())));
            return visible.get();
          },
          "Editor keyboard did not open");
      require(
          activity.windowRoot.findViewWithTag("bottom-navigation").getVisibility() == View.GONE,
          "Bottom bar makes room for the editor keyboard");
      capture("editor-keyboard");
      back();
      require(
          unlocked() && visible("Updated cardholder"),
          "Editor Back saves and returns to card details");
      require(
          activity.windowRoot.findViewWithTag("bottom-navigation").getVisibility() == View.VISIBLE,
          "Bottom navigation returns after keyboard dismissal");
      back();
      require(unlocked() && visible("Add card"), "Details Back returns to Cards");
      gestureBack();
      require(
          unlocked() && visible("Add login"), "Android edge Back gesture returns to vault home");
      click("Open vault sections");
      click("Passwords");
      require(visible("Email account") && !visible("Daily debit card"), "Passwords excludes cards");
      click("Email account");
      click("Show");
      require(visible("Emulator!login-secret-45"), "Show reveals the password");
      click("Hide");
      require(!visible("Emulator!login-secret-45"), "Hide immediately masks the password");
      click("Show");
      SystemClock.sleep(16000);
      require(
          !visible("Emulator!login-secret-45") && visible("Show"),
          "Automatic masking resets the reveal button");
      capture("password-details");
      back();
      // Deliberate saves, not typing pauses, define password history.
      click("Email account");
      click("Edit");
      setInput("Password", "Partial");
      SystemClock.sleep(900);
      setInput("Password", "Completed emulator password!46");
      SystemClock.sleep(900);
      require(
          loginNote().history.isEmpty()
              && loginNote().field("password").equals("Emulator!login-secret-45"),
          "Typing pauses do not commit passwords or history");
      capture("password-save");
      click("Save");
      require(
          loginNote().history.size() == 1
              && loginNote().history.get(0).value.equals("Emulator!login-secret-45"),
          "Explicit Save records exactly one previous password");
      require(visible("Edit"), "Save shows the saved item");
      click("Edit");
      click("Save");
      require(loginNote().history.size() == 1, "Repeated Save does not duplicate history");
      click("Edit");
      setInput("Password", "Unfinished next password");
      click("Folders");
      main(() -> (activeDialog()).getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
      require(
          loginNote().field("password").equals("Completed emulator password!46")
              && loginNote().history.size() == 1,
          "Discard leaves saved password and history intact");
      click("New folder");
      main(
          () -> {
            AlertDialog dialog = activeDialog();
            EditText name =
                (EditText)
                    views(dialog.getWindow().getDecorView()).stream()
                        .filter(v -> v instanceof EditText)
                        .findFirst()
                        .orElseThrow();
            name.setText("Travel");
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          });
      require(visible("Add existing items"), "New folder opens its own contents page");
      click("Add existing items");
      main(
          () -> {
            AlertDialog dialog = activeDialog();
            ListView list = dialog.getListView();
            for (int i = 0; i < list.getCount(); i++)
              if (list.getItemAtPosition(i).toString().startsWith("Email account")
                  || list.getItemAtPosition(i).toString().startsWith("Daily debit card"))
                list.performItemClick(list.getChildAt(i), i, list.getItemIdAtPosition(i));
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
          });
      require(
          visible("Email account") && visible("Daily debit card") && !visible("Passport"),
          "Folders show assigned passwords and cards together");
      capture("folder-contents");
      click("Daily debit card");
      back();
      require(
          visible("Add existing items") && visible("Email account"),
          "Item Back preserves the folder context");
      back();
      require(visible("Travel") && visible("2 items"), "Folder home shows membership counts");
      capture("folders-home");
      click("Vault");
      for (String section :
          new String[] {
            "Identities", "Secure notes", "Documents", "Custom", "Codes", "Favourites", "Trash"
          }) {
        if (!section.equals("Codes")) click("Open vault sections");
        click(section);
        require(unlocked() && visible(section), section + " opens as its own page");
        back();
        require(visible("Add login"), section + " returns to vault home");
      }
      click("Codes");
      require(visible("In your login") && visible("tap to copy"), "Codes appear without opening details");
      capture("codes");
      int before = activity.notes.size();
      main(() -> {
        activity.suite.codes.target = "";
        activity.suite.codes.received(
            Collections.singletonList(
                OtpAuth.parse("otpauth://totp/Lantern:me@example.test?secret=JBSWY3DPEHPK3PXPJBSWY3DP&issuer=Lantern")),
            0);
      });
      waitForIdleSync();
      require(
          activity.notes.size() == before + 1 && visible("Lantern"),
          "A scanned code is stored without a login around it");
      capture("codes-standalone");
      byte[] file = new byte[2 * FileVault.CHUNK + 321];
      new Random(8).nextBytes(file);
      FileVault.Ref stored = activity.files.add(new ByteArrayInputStream(file), n -> {});
      require(
          activity.files.has(stored) && Arrays.equals(file, activity.files.contents(stored, file.length)),
          "Attached files encrypt and open with the device's own cipher");
      activity.files.delete(stored.id);
      byte[] key = new byte[32], sealed = NoiseXX.aead(true, key, 7, new byte[] {1}, file, 0, 60_000);
      require(
          Arrays.equals(Arrays.copyOf(file, 60_000), NoiseXX.aead(false, key, 7, new byte[] {1}, sealed, 0, sealed.length)),
          "The device's sync cipher round-trips");
      click("Tools");
      click("Password health");
      capture("health");
      back();
      click("Document due dates");
      capture("due-dates");
      back();
      click("Generator");
      require(
          visible("Generate") && activity.windowRoot.findViewWithTag("bottom-navigation") != null,
          "Generator is a dedicated page with navigation");
      capture("generator");
      back();
      capture("tools");
      click("Tools");
      click("Password health");
      back();
      require(unlocked() && visible("Document due dates"), "Back from a tool returns to Tools");
      click("Import encrypted Cairn file");
      waitFor(() -> !active(), "File picker did not open");
      require(unlocked(), "Opening Cairn's file picker does not instantly lock the vault");
      systemKey(KeyEvent.KEYCODE_BACK);
      waitFor(this::active, "File picker did not return");
      require(
          unlocked() && visible("Import encrypted Cairn file"),
          "Canceling the picker returns to the same Tools page");
      back();
      click("Settings");
      chooseStartup(1);
      capture("preferences");
      click("Sync with computer");
      capture("sync");
      back();
      main(() -> activity.lockNow());
      unlock();
      require(visible("Add login"), "Password manager startup preference is honored after unlock");
      restartActivity();
      unlock();
      require(visible("Add login"), "Startup preference survives activity restart");
      // Exercise the opt-in window separately from the immediate-lock navigation fixtures.
      main(() -> SessionGrace.setSeconds(activity, 15));
      main(() -> activity.lockNow());
      unlock();
      restartActivity();
      waitFor(this::unlocked, "Enabled grace did not reopen the vault after activity restart");
      require(visible("Add login"), "Enabled grace reopens the saved startup page without a prompt");
      main(() -> activity.lockNow());
      require(
          !unlocked() && visible("Unlock notebook"), "Explicit Lock clears the grace window");
      main(() -> SessionGrace.setSeconds(activity, 0));
      unlock();
      click("Settings");
      chooseStartup(0);
      main(() -> activity.lockNow());
      unlock();
      require(visible("Emulator note"), "Notes can be restored as the startup page");
      main(
          () ->
              activity.setRequestedOrientation(
                  android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
      waitFor(
          () -> activity.windowRoot.findViewWithTag("navigation-rail") != null,
          "Landscape did not adapt to the navigation rail");
      require(unlocked() && visible("Emulator note"), "Rotation preserves the page and session");
      capture("landscape-rail");
      click("Vault");
      click("Open vault sections");
      assertFullScreenSections("navigation-rail");
      capture("vault-wide");
      click("Close vault sections");
      require(activity.windowRoot.findViewWithTag("vault-sections").getVisibility() == View.GONE,
          "Landscape returns to the section list");
      capture("vault-wide-collapsed");
      click("Notes");
      main(
          () ->
              activity.setRequestedOrientation(
                  android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
      waitFor(
          () -> activity.windowRoot.findViewWithTag("bottom-navigation") != null,
          "Portrait did not restore bottom navigation");
      require(unlocked(), "Portrait restores the bottom bar without locking");
      // A normal Home/background transition must still lock; this is not the picker exception.
      systemKey(KeyEvent.KEYCODE_HOME);
      waitFor(() -> !active(), "Home did not background Cairn");
      require(!unlocked(), "Ordinary backgrounding still locks the vault");
      result.putString(
          "stream", "Cairn emulator checks passed: " + passed + "\n" + String.join("\n", checks));
      result.putInt("passed", passed);
      result.putString("status", "passed");
      writeResults(result.getString("stream"));
      finish(Activity.RESULT_OK, result);
    } catch (Throwable failure) {
      StringWriter trace = new StringWriter();
      failure.printStackTrace(new PrintWriter(trace));
      result.putString(
          "stream",
          "FAILED after " + passed + " checks\n" + String.join("\n", checks) + "\n" + trace);
      result.putString("status", "failed");
      try {
        if (activity != null) capture("failure");
        writeResults(result.getString("stream"));
      } catch (Exception ignored) {
      }
      finish(Activity.RESULT_CANCELED, result);
    }
  }

  private Note loginNote() {
    return activity.notes.stream().filter(n -> n.type.equals("login")).findFirst().orElseThrow();
  }

  private AlertDialog activeDialog() {
    try {
      java.lang.reflect.Field field = MainActivity.class.getDeclaredField("activeDialog");
      field.setAccessible(true);
      return (AlertDialog) field.get(activity);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }

  private boolean clipMatches(String expected) {
    AtomicReference<Boolean> ok = new AtomicReference<>(false);
    main(() -> {
      ClipboardManager manager = activity.getSystemService(ClipboardManager.class);
      ClipData clip = manager.getPrimaryClip();
      ok.set(clip != null && expected.contentEquals(clip.getItemAt(0).getText())
          && clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    });
    return ok.get();
  }

  private void clearFixture() throws Exception {
    Context context = getTargetContext();
    File[] attached = new File(context.getNoBackupFilesDir(), "files").listFiles();
    if (attached != null) for (File file : attached) file.delete();
    for (File file : Objects.requireNonNull(context.getNoBackupFilesDir().listFiles())) {
      if (!file.delete()) throw new IOException("Could not reset emulator fixture");
    }
    context.getSharedPreferences("MainActivity", Context.MODE_PRIVATE).edit().clear().commit();
    Palette.preferences(context).edit().clear().commit();
    // These flows assert immediate locking. Do not inherit the production 45-second grace default.
    SessionGrace.setSeconds(context, 0);
  }

  private void seed() throws Exception {
    Context context = getTargetContext();
    List<Note> notes = new ArrayList<>();
    String[] types = {"note", "login", "card", "identity", "document", "custom"};
    String[] titles = {
      "Emulator note",
      "Email account",
      "Daily debit card",
      "Personal identity",
      "Passport",
      "Door code"
    };
    for (int i = 0; i < types.length; i++) {
      Note n = new Note();
      n.type = types[i];
      n.title = titles[i];
      if (n.type.equals("login")) {
        n.fields.put("username", "tester@example.test");
        n.changePassword("Emulator!login-secret-45");
        n.fields.put("totp", "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
      }
      if (n.type.equals("card")) {
        n.fields.put("cardholdername", "Test cardholder");
        n.fields.put("cardnumber", "4242424242424242");
      }
      if (n.type.equals("custom")) n.fields.put("secret:Door code", "123456");
      notes.add(n);
    }
    byte[] salt = VaultCrypto.randomSalt(),
        key = VaultCrypto.derive(PASSWORD.toCharArray(), salt),
        plain = NoteCodec.encode(notes);
    try {
      new VaultStore(context).write(VaultCrypto.encrypt(plain, key, salt));
    } finally {
      Arrays.fill(key, (byte) 0);
      Arrays.fill(plain, (byte) 0);
      notes.forEach(Note::clear);
    }
  }

  private void restartActivity() {
    main(() -> activity.finish());
    waitForIdleSync();
    activity =
        (MainActivity)
            startActivitySync(
                new Intent(getTargetContext(), MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
  }

  private void unlock() throws Exception {
    waitFor(this::active, "Cairn did not receive window focus");
    main(
        () -> {
          EditText password =
              (EditText)
                  views(activity.windowRoot).stream()
                      .filter(v -> v instanceof EditText)
                      .findFirst()
                      .orElseThrow();
          password.setText(PASSWORD);
        });
    click("Unlock notebook");
    waitFor(this::unlocked, "Unlock did not complete", 60000);
  }

  private void chooseStartup(int index) throws Exception {
    click(index == 1 ? "Open after unlock: Notes" : "Open after unlock: Password manager");
    main(
        () -> {
          try {
            java.lang.reflect.Field field = MainActivity.class.getDeclaredField("activeDialog");
            field.setAccessible(true);
            AlertDialog dialog = (AlertDialog) field.get(activity);
            dialog.getListView().performItemClick(null, index, index);
          } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
          }
        });
  }

  private List<View> views(View view) {
    List<View> out = new ArrayList<>();
    out.add(view);
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) out.addAll(views(group.getChildAt(i)));
    }
    return out;
  }

  /** The view a touch here would activate: the nearest clickable one around it. */
  private static View control(View v) {
    while (v != null && !v.isClickable()) v = v.getParent() instanceof View ? (View) v.getParent() : null;
    return v;
  }

  private void click(String text) throws Exception {
    main(
        () -> {
          View found =
              views(activity.windowRoot).stream()
                  .filter(
                      v -> (v instanceof TextView && text.contentEquals(((TextView) v).getText()))
                        || (v instanceof ImageButton && text.equals(v.getContentDescription())))
                  .filter(v -> control(v) != null)
                  .findFirst()
                  .orElseThrow(
                      () -> new AssertionError("Missing control: " + text));
          View target = control(found);
          if (!target.performClick()) throw new AssertionError("Not clickable: " + text);
        });
    waitForIdleSync();
  }

  private void setInput(String hint, String value) {
    main(
        () ->
            ((EditText)
                    views(activity.windowRoot).stream()
                        .filter(
                            v ->
                                v instanceof EditText
                                    && hint.contentEquals(((EditText) v).getHint()))
                        .findFirst()
                        .orElseThrow())
                .setText(value));
  }

  private boolean visible(String text) {
    AtomicReference<Boolean> result = new AtomicReference<>(false);
    main(
        () ->
            result.set(
                views(activity.windowRoot).stream()
                    .anyMatch(
                        v ->
                            v instanceof TextView
                                && ((TextView) v).getText().toString().contains(text))));
    return result.get();
  }

  private boolean unlocked() {
    AtomicReference<Boolean> value = new AtomicReference<>();
    main(() -> value.set(activity.isUnlocked()));
    return value.get();
  }

  private boolean active() {
    AtomicReference<Boolean> value = new AtomicReference<>();
    main(() -> value.set(activity.hasWindowFocus()));
    return value.get();
  }

  private void main(Runnable action) {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    runOnMainSync(
        () -> {
          try {
            action.run();
          } catch (Throwable e) {
            failure.set(e);
          }
        });
    if (failure.get() != null) throw new AssertionError("UI action failed", failure.get());
  }

  private void back() throws Exception {
    hideIme();
    AtomicReference<View> previous = new AtomicReference<>();
    main(() -> previous.set(activity.root));
    systemKey(KeyEvent.KEYCODE_BACK);
    waitFor(() -> changedPage(previous.get()), "Back did not reach the previous page");
  }

  private boolean changedPage(View previous) {
    AtomicReference<Boolean> result = new AtomicReference<>(false);
    main(() -> result.set(activity.root != previous || activity.isFinishing()));
    return result.get();
  }

  private void hideIme() throws Exception {
    main(() -> activity.hideKeyboard());
    waitFor(
        () -> {
          AtomicReference<Boolean> hidden = new AtomicReference<>(false);
          main(
              () -> {
                WindowInsets insets = activity.root.getRootWindowInsets();
                hidden.set(insets != null && !insets.isVisible(WindowInsets.Type.ime()));
              });
          return hidden.get();
        },
        "Keyboard did not close before navigation");
  }

  private void systemKey(int code) {
    long now = SystemClock.uptimeMillis();
    for (int action : new int[] {KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
      KeyEvent event =
          new KeyEvent(
              now,
              SystemClock.uptimeMillis(),
              action,
              code,
              0,
              0,
              KeyCharacterMap.VIRTUAL_KEYBOARD,
              0,
              KeyEvent.FLAG_FROM_SYSTEM,
              InputDevice.SOURCE_KEYBOARD);
      if (!getUiAutomation().injectInputEvent(event, true))
        throw new AssertionError("System key injection failed: " + code);
      SystemClock.sleep(50);
    }
  }

  private void swipe(float x, float y, float toX, float toY) {
    waitForIdleSync();
    int w = activity.windowRoot.getWidth(), h = activity.windowRoot.getHeight();
    long down = SystemClock.uptimeMillis();
    for (int i = 0; i <= 10; i++) {
      int action = i == 0 ? MotionEvent.ACTION_DOWN : i == 10 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
      MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
          (x + (toX - x) * i / 10) * w, (y + (toY - y) * i / 10) * h, 0);
      event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
      getUiAutomation().injectInputEvent(event, true);
      event.recycle();
      SystemClock.sleep(16);
    }
    SystemClock.sleep(300);
    waitForIdleSync();
  }

  private void gestureBack() throws Exception {
    hideIme();
    AtomicReference<View> previous = new AtomicReference<>();
    main(() -> previous.set(activity.root));
    AtomicReference<Integer> width = new AtomicReference<>(), height = new AtomicReference<>();
    main(
        () -> {
          width.set(activity.root.getRootView().getWidth());
          height.set(activity.root.getRootView().getHeight());
        });
    long down = SystemClock.uptimeMillis();
    for (int i = 0; i <= 12; i++) {
      int action =
          i == 0
              ? MotionEvent.ACTION_DOWN
              : i == 12 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
      MotionEvent event =
          MotionEvent.obtain(
              down, down + i * 25, action, 1 + width.get() * .35f * i / 12, height.get() * .5f, 0);
      event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
      getUiAutomation().injectInputEvent(event, true);
      event.recycle();
      SystemClock.sleep(25);
    }
    waitFor(() -> changedPage(previous.get()), "Edge Back did not reach the previous page");
  }

  private interface Check {
    boolean get();
  }

  private void waitFor(Check check, String error) throws Exception {
    waitFor(check, error, 15000);
  }

  private void waitFor(Check check, String error, long timeout) throws Exception {
    long end = SystemClock.uptimeMillis() + timeout;
    while (!check.get() && SystemClock.uptimeMillis() < end) SystemClock.sleep(100);
    if (!check.get()) throw new AssertionError(error);
    waitForIdleSync();
  }

  private void require(boolean condition, String label) {
    if (!condition) throw new AssertionError(label);
    checks.add("PASS " + label);
    passed++;
    try {
      writeResults(String.join("\n", checks));
    } catch (IOException e) {
      throw new RuntimeException(e);
    }
  }

  private File reportDirectory() {
    File directory = getTargetContext().getExternalFilesDir("ui-checks");
    if (directory == null) throw new IllegalStateException("No report directory");
    directory.mkdirs();
    return directory;
  }

  private void assertFullScreenSections(String tag) {
    waitForIdleSync();
    main(() -> {
      View shell = activity.windowRoot;
      View menu = shell.findViewWithTag("vault-sections");
      require(menu.isShown() && menu.getWidth() > 0
          && menu.getWidth() == shell.getWidth() - shell.getPaddingLeft() - shell.getPaddingRight()
          && menu.getHeight() == shell.getHeight() - shell.getPaddingTop() - shell.getPaddingBottom()
          && !activity.root.isShown() && !shell.findViewWithTag(tag).isShown(),
          "Sections occupy the full usable window and hide " + tag);
    });
  }

  private byte[] fixture(String name) throws Exception {
    return java.nio.file.Files.readAllBytes(new File(reportDirectory(),name).toPath());
  }

  private void verifyWindowsPasskey() throws Exception {
    var verifier = java.security.Signature.getInstance("SHA256withECDSA");
    var factory = java.security.KeyFactory.getInstance("EC");
    verifier.initVerify(factory.generatePublic(new java.security.spec.X509EncodedKeySpec(fixture("android.spki"))));
    verifier.update(fixture("win.auth"));
    byte[] digest = new byte[32];
    Arrays.fill(digest,(byte)8);
    verifier.update(digest);
    require(verifier.verify(fixture("win.sig")),"Windows signed with the original Android passkey");
    try (var source = Passkeys.open(fixture("windows.cairnkeys"),PASSWORD.toCharArray());
         var target = new Passkeys()) {
      require(target.merge(source)==2 && target.merge(source)==0,"Windows to Android merge is idempotent");
      var login = new WebAuthn(false,"{\"rpId\":\"example.org\",\"challenge\":\"AAAAAAAAAAAAAAAAAAAAAA\"}");
      login.bind("https://example.org",digest);
      var signed = new org.json.JSONObject(login.assertWith(target.entries.get(1))).getJSONObject("response");
      verifier.initVerify(factory.generatePublic(new java.security.spec.X509EncodedKeySpec(fixture("windows.spki"))));
      verifier.update(Base64.getUrlDecoder().decode(signed.getString("authenticatorData")));
      verifier.update(digest);
      require(verifier.verify(Base64.getUrlDecoder().decode(signed.getString("signature"))),
          "Android signed with the original Windows passkey");
    }
  }

  // Only the synthetic test APK supplies a pre-verified request. No production test entry point.
  private void checkMasterPrompt() throws Exception {
    Context ctx = getTargetContext();
    if (!new VaultStore(ctx).exists()) seed();
    PasskeyActivity screen = (PasskeyActivity)startActivitySync(
        new Intent(ctx,PasskeyActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    waitForIdleSync();
    main(() -> {
      try {
        WebAuthn test = new WebAuthn(true,
            "{\"rp\":{\"id\":\"example.org\",\"name\":\"Test\"},\"user\":{\"name\":\"Fixture\",\"id\":\"AQI\"},"
            +"\"pubKeyCredParams\":[{\"type\":\"public-key\",\"alg\":-7}],\"challenge\":\"AAAAAAAAAAAAAAAAAAAAAA\"}");
        byte[] hash = new byte[32];
        test.bind("https://example.org",hash);
        var request = PasskeyActivity.class.getDeclaredField("request");
        request.setAccessible(true);
        request.set(screen,test);
        var supplied = PasskeyActivity.class.getDeclaredField("supplied");
        supplied.setAccessible(true);
        supplied.set(screen,hash);
        var unlock = PasskeyActivity.class.getDeclaredMethod("unlock",int.class,android.net.Uri.class,String.class);
        unlock.setAccessible(true);
        unlock.invoke(screen,0,null,"https://example.org");
      } catch(Exception error) { throw new AssertionError(error); }
    });
    waitForIdleSync();
    main(() -> {
      View decor = screen.getWindow().getDecorView();
      List<View> fields = new ArrayList<>();
      Button submit = null;
      for (View v : views(decor)) {
        if (v instanceof EditText) fields.add(v);
        if (v instanceof Button && "Save to Cairn".contentEquals(((Button)v).getText())) submit=(Button)v;
      }
      require(fields.size()==1 && "Master password".contentEquals(fields.get(0).getContentDescription()),
          "First creation shows exactly one master password field");
      Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);
      decor.draw(new Canvas(bitmap));
      try (OutputStream out = new FileOutputStream(new File(reportDirectory(),"passkey-master.png"))) {
        bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
      } catch(IOException err) { throw new AssertionError(err); }
      ((EditText)fields.get(0)).setText(PASSWORD);
      Objects.requireNonNull(submit).performClick();
    });
    waitFor(screen::isFinishing, "Save with fixture master password did not finish",30000);
    try (MasterPasskeys session = MasterPasskeys.open(ctx,PASSWORD.toCharArray(),new char[0])) {
      require(session.keys.entries.stream().anyMatch(k -> k.rp.equals("example.org")),
          "Saved passkey reopens with the existing notebook password");
    }
  }

  private void checkPasskeys() throws Exception {
    Context ctx = getTargetContext();
    android.content.pm.ServiceInfo service = ctx.getPackageManager().getServiceInfo(
        new ComponentName(ctx,CairnProvider.class),android.content.pm.PackageManager.GET_META_DATA);
    require(service.enabled && "android.permission.BIND_CREDENTIAL_PROVIDER_SERVICE".equals(service.permission)
        && service.metaData.containsKey("android.credentials.provider"), "System-only credential provider enabled");
    PasskeyCaller.registrable(ctx.getAssets().open("public_suffix_list.dat"),"example.org");
    WebAuthn request = new WebAuthn(true,
        "{\"rp\":{\"id\":\"example.org\",\"name\":\"Test\"},\"user\":{\"name\":\"Fixture\",\"id\":\"AQI\"},"
        +"\"pubKeyCredParams\":[{\"type\":\"public-key\",\"alg\":-7}],\"challenge\":\"AAAAAAAAAAAAAAAAAAAAAA\"}");
    request.bind("android:apk-key-hash:fixture",null);
    try (Passkeys keys = new Passkeys()) {
      org.json.JSONObject created = new org.json.JSONObject(request.register(keys)).getJSONObject("response");
      byte[] backup = keys.seal(PASSWORD.toCharArray());
      if ("export".equals(interop)) {
        java.nio.file.Files.write(new File(reportDirectory(),"android.cairnkeys").toPath(),backup);
        java.nio.file.Files.write(new File(reportDirectory(),"android.spki").toPath(),
            Base64.getUrlDecoder().decode(created.getString("publicKey")));
      }
      try (Passkeys recovered = Passkeys.open(backup,PASSWORD.toCharArray())) {
        WebAuthn login = new WebAuthn(false,"{\"rpId\":\"example.org\",\"challenge\":\"AAAAAAAAAAAAAAAAAAAAAA\"}");
        login.bind("android:apk-key-hash:fixture",null);
        org.json.JSONObject assertion = new org.json.JSONObject(login.assertWith(recovered.entries.get(0)))
            .getJSONObject("response");
        var decoder = Base64.getUrlDecoder();
        var verifier = java.security.Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(java.security.KeyFactory.getInstance("EC").generatePublic(
            new java.security.spec.X509EncodedKeySpec(decoder.decode(created.getString("publicKey")))));
        verifier.update(decoder.decode(assertion.getString("authenticatorData")));
        verifier.update(WebAuthn.hash(decoder.decode(assertion.getString("clientDataJSON"))));
        require(verifier.verify(decoder.decode(assertion.getString("signature"))),
            "Android device ES256 assertion verifies after encrypted restore");
      }
    }
    PasskeyActivity screen = (PasskeyActivity)startActivitySync(new Intent(ctx,PasskeyActivity.class)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    waitForIdleSync();
    main(() -> {
      View decor = screen.getWindow().getDecorView();
      Bitmap bitmap = Bitmap.createBitmap(decor.getWidth(),decor.getHeight(),Bitmap.Config.ARGB_8888);
      decor.draw(new Canvas(bitmap));
      try (OutputStream out = new FileOutputStream(new File(reportDirectory(),"passkeys.png"))) {
        bitmap.compress(Bitmap.CompressFormat.PNG,100,out);
      } catch(IOException err) { throw new AssertionError(err); }
      screen.finish();
    });
    waitForIdleSync();
  }

  private void capture(String name) throws Exception {
    if (activity.suite.drawer != null) SystemClock.sleep(300);
    main(
        () -> {
          View decor = activity.getWindow().getDecorView();
          Bitmap image =
              Bitmap.createBitmap(decor.getWidth(), decor.getHeight(), Bitmap.Config.ARGB_8888);
          decor.draw(new Canvas(image));
          try (OutputStream out =
              new FileOutputStream(new File(reportDirectory(), name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
          } catch (IOException e) {
            throw new RuntimeException(e);
          } finally {
            image.recycle();
          }
        });
  }

  private void writeResults(String text) throws IOException {
    try (OutputStream out = new FileOutputStream(new File(reportDirectory(), interop==null ? "results.txt" : "passkey-results.txt"))) {
      out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
  }
}
