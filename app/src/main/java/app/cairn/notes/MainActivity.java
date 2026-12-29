package app.cairn.notes;

import static app.cairn.notes.Palette.*;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.*;
import android.text.format.DateFormat;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
  private static final int OPEN_FILE = 11, SAVE_FILE = 12, SCAN = 13;
  private static final long IDLE_MS = 60_000;
  static final int[] AUTO_LOCK = {30, 60, 120, 300, 600};
  private final Handler handler = new Handler(Looper.getMainLooper());
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private VaultStore store;
  PasswordSuite suite;
  PhoneSync phoneSync;
  DeviceSetup deviceSetup;
  private SyncState pendingSetup;
  private boolean createChosen;

  /** Advances with every committed save so sync can tell when the vault changed under it. */
  long vaultVersion = 1;

  private BiometricUnlock biometrics;
  private SensitiveClipboard clipboard;
  private boolean managerMode;
  Feedback feedback;
  FileTasks tasks;
  /** Attached files, encrypted beside the vault. */
  FileVault files;
  private List<FileVault.Ref> exportRefs = Collections.emptyList();
  private final NavigationHistory navigation = new NavigationHistory();
  private android.window.OnBackInvokedCallback systemBack;
  private int externalRequest = -1;
  private long externalDeadline;
  private boolean externalReturned;
  private byte[] key, salt, importBytes, exportBytes;
  final List<Note> notes = new ArrayList<>();
  LinearLayout root, page, list, windowRoot;
  private EditText title, body;
  private TextView saveStatus;
  private Note editing;
  private String noteQuery = "";
  private boolean pinnedOnly, alphabetical;
  private int noteLimit = 50, noteOffset;
  private TextView noteResults;
  private ScrollView noteScroll;
  private Button retry;
  private int readingSize = 18;
  private final Runnable wordCount = () -> updateWordCount();
  private TextView statistics;
  private boolean binding, dirty, resumed, busy, lostEdits;
  private boolean offerBiometrics = true;
  private int generation;
  private long retryAfter;
  private int failures;
  private AlertDialog activeDialog;
  private Bitmap qrBitmap;
  private final Runnable idleLock =
      () -> {
        SessionGrace.clear();
        lock(true);
      };
  private final Runnable autosave = this::saveEditor;
  private final BroadcastReceiver screenOff =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          SessionGrace.clear();
          lock(true);
        }
      };

  @Override
  public void onCreate(Bundle state) {
    Palette.apply(this);
    super.onCreate(null);
    Palette.window(this);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    if (Build.VERSION.SDK_INT >= 31) getWindow().setHideOverlayWindows(true);
    store = new VaultStore(this);
    files = new FileVault(new File(getNoBackupFilesDir(), "files"));
    feedback = new Feedback(this);
    tasks = new FileTasks(this);
    suite = new PasswordSuite(this);
    phoneSync = new PhoneSync(this);
    deviceSetup = new DeviceSetup(this);
    biometrics = new BiometricUnlock(this);
    clipboard = new SensitiveClipboard(this);
    if (Build.VERSION.SDK_INT >= 33) {
      systemBack = this::onBackPressed;
      getOnBackInvokedDispatcher()
          .registerOnBackInvokedCallback(
              android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, systemBack);
    }
    if (Build.VERSION.SDK_INT >= 33)
      registerReceiver(
          screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), Context.RECEIVER_NOT_EXPORTED);
    else registerReceiver(screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    showGate();
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    /* Never put text or keys into saved state. */
  }

  @Override
  protected void onResume() {
    super.onResume();
    resumed = true;
    if (externalRequest != -1) {
      boolean continueSession = externalReturned && handoffActive() && key != null;
      externalRequest = -1;
      externalReturned = false;
      externalDeadline = 0;
      if (!continueSession && key != null) lock(true);
      if (root != null) root.setVisibility(View.VISIBLE);
      if (windowRoot != null) windowRoot.setVisibility(View.VISIBLE);
      if (continueSession) {
        restoreScreen(navigation.current(suite.navigationContext()));
        suite.resumePending();
      }
    }
    armLock();
    if (lostEdits) showSaveWarning();
    else if (key == null && !resumeGrace()) promptBiometrics();
  }

  @Override
  protected void onStop() {
    offerBiometrics = true;
    super.onStop();
  }

  /** Goes straight to the biometric prompt, once each time Cairn comes to the foreground locked. */
  private void promptBiometrics() {
    if (!offerBiometrics || key != null || busy || !resumed || importBytes != null) return;
    offerBiometrics = false;
    if (biometricEnabled()) unlockWithBiometrics(true);
  }

  /** Reopens the vault without a prompt while the post-authentication grace window is open. */
  private boolean resumeGrace() {
    if (oneTask() || busy || externalRequest != -1 || store == null || !store.exists()) return false;
    byte[][] saved = SessionGrace.take(this);
    if (saved == null) return false;
    final byte[] graceKey = saved[0], graceSalt = saved[1];
    final int ticket = generation;
    busy = true;
    worker.execute(
        () -> {
          List<Note> loaded = null;
          byte[] plain = null;
          try {
            byte[] sealed = store.read();
            if (!Arrays.equals(graceSalt, VaultCrypto.salt(sealed))) throw new IOException();
            plain = VaultCrypto.decrypt(sealed, graceKey);
            loaded = NoteCodec.decode(plain);
          } catch (Exception ignored) {
          } finally {
            if (plain != null) Arrays.fill(plain, (byte) 0);
          }
          List<Note> items = loaded;
          handler.post(
              () -> {
                if (ticket != generation || !resumed || key != null) {
                  Arrays.fill(graceKey, (byte) 0);
                  if (items != null) items.forEach(Note::clear);
                  if (ticket == generation) busy = false;
                  return;
                }
                busy = false;
                if (items == null) {
                  Arrays.fill(graceKey, (byte) 0);
                  SessionGrace.clear();
                  promptBiometrics();
                  return;
                }
                key = graceKey;
                salt = graceSalt;
                notes.clear();
                notes.addAll(items);
                afterUnlock();
                armLock();
              });
        });
    return true;
  }

  @Override
  protected void onPause() {
    resumed = false;
    if (handoffActive()) {
      biometrics.cancel();
      suite.hideRevealed();
      hideKeyboard();
      if (root != null) root.setVisibility(View.INVISIBLE);
      if (windowRoot != null) windowRoot.setVisibility(View.INVISIBLE);
    } else lock(true);
    super.onPause();
  }

  @Override
  protected void onDestroy() {
    resumed = false;
    navigation.clear();
    noteQuery = "";
    pinnedOnly = alphabetical = false;
    noteOffset = 0;
    noteLimit = 50;
    externalRequest = -1;
    externalDeadline = 0;
    externalReturned = false;
    if (Build.VERSION.SDK_INT >= 33 && systemBack != null)
      getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(systemBack);
    generation++;
    phoneSync.stop();
    if (deviceSetup != null) deviceSetup.stop();
    suite.destroy();
    tasks.destroy();
    feedback.clear();
    biometrics.cancel();
    if (!oneTask()) clipboard.clear();
    unregisterReceiver(screenOff);
    handler.removeCallbacksAndMessages(null);
    worker.shutdownNow();
    if (key != null) Arrays.fill(key, (byte) 0);
    key = null;
    notes.forEach(Note::clear);
    notes.clear();
    scrub(windowRoot);
    super.onDestroy();
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration configuration) {
    super.onConfigurationChanged(configuration);
    if (key == null || !resumed || externalRequest != -1 || windowRoot == root) return;
    boolean wide = configuration.screenWidthDp >= 600;
    boolean wasWide = "app-shell-wide".equals(windowRoot.getTag());
    if ((wide != wasWide || suite.drawer != null) && saveEditor() && suite.flush()) {
      boolean reopen = suite.drawer != null && suite.drawer.fullScreen();
      String passwordEdit = suite.pendingPassword();
      hideKeyboard();
      restoreScreen(navigation.current(suite.navigationContext()));
      suite.restorePendingPassword(passwordEdit);
      if (reopen && suite.drawer != null
          && (configuration.screenWidthDp < 840 || configuration.screenHeightDp < 600)) {
        suite.drawer.toggle();
      }
    }
  }

  @Override
  public void onTopResumedActivityChanged(boolean top) {
    if (Build.VERSION.SDK_INT >= 29) super.onTopResumedActivityChanged(top);
    if (!top && key != null && !handoffActive()) lock(true);
  }

  @Override
  public void onUserInteraction() {
    super.onUserInteraction();
    armLock();
  }

  private void armLock() {
    handler.removeCallbacks(idleLock);
    if (key != null && resumed) handler.postDelayed(idleLock, autoLock(this) * 1000L);
  }

  /** Work the person started counts as activity. */
  void stayAwake() {
    armLock();
  }

  static int autoLock(Context c) {
    return Palette.preferences(c).getInt("auto_lock", 60);
  }

  /** For example "2 minutes". */
  static String duration(int seconds) {
    if (seconds < 60) return seconds + " seconds";
    return seconds / 60 + (seconds == 60 ? " minute" : " minutes");
  }

  int dp(float n) {
    return (int) (getResources().getDisplayMetrics().density * n + .5f);
  }

  private static boolean blank(String value) {
    for (int i = 0; i < value.length(); i++)
      if (!Character.isWhitespace(value.charAt(i))) return false;
    return true;
  }

  GradientDrawable shape(int colour, int stroke, int radius) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(colour);
    d.setCornerRadius(dp(radius));
    if (stroke != 0) d.setStroke(dp(1), stroke);
    return d;
  }

  TextView text(String value, int size, int colour) {
    TextView t = new TextView(this);
    t.setText(value);
    t.setTextSize(size);
    t.setTextColor(colour);
    t.setLineSpacing(dp(3), 1);
    t.setSaveEnabled(false);
    return t;
  }

  TextView heading(String value, int size) {
    TextView t = text(value, size, INK);
    if (Build.VERSION.SDK_INT >= 28) t.setAccessibilityHeading(true);
    t.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    return t;
  }

  LinearLayout column() {
    LinearLayout v = new LinearLayout(this);
    v.setOrientation(LinearLayout.VERTICAL);
    return v;
  }

  LinearLayout row() {
    LinearLayout v = new LinearLayout(this);
    v.setGravity(Gravity.CENTER_VERTICAL);
    return v;
  }

  void gap(LinearLayout parent, int n) {
    View v = new View(this);
    parent.addView(v, new LinearLayout.LayoutParams(1, dp(n)));
  }

  void pageHeading(LinearLayout parent, String title) {
    LinearLayout bar = row();
    bar.addView(Symbols.action(this, R.drawable.ic_back, "Back", this::navigateBack));
    TextView label = heading(title, 27);
    label.setPadding(dp(5), 0, 0, 0);
    bar.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
    headerActions(bar, false);
    parent.addView(bar);
    gap(parent, 16);
  }

  void line(LinearLayout parent) {
    View v = new View(this);
    v.setBackgroundColor(LINE);
    parent.addView(v, new LinearLayout.LayoutParams(-1, dp(1)));
  }

  void startPage() {
    if (suite != null) suite.onPageChange();
    if (phoneSync != null) phoneSync.leftPage();
    handler.removeCallbacks(wordCount);
    statistics = null;
    retry = null;
    noteResults = null;
    noteScroll = null;
    list = null;
    editing = null;
    title = null;
    body = null;
    saveStatus = null;
    root = column();
    root.setBackgroundColor(PAPER);
    root.setPadding(dp(24), dp(12), dp(24), dp(14));
    root.setFitsSystemWindows(true);
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          v.setPadding(
              dp(24) + insets.getSystemWindowInsetLeft(),
              dp(12) + insets.getSystemWindowInsetTop(),
              dp(24) + insets.getSystemWindowInsetRight(),
              dp(14) + insets.getSystemWindowInsetBottom());
          return insets.consumeSystemWindowInsets();
        });
    root.setFilterTouchesWhenObscured(true);
    if (Build.VERSION.SDK_INT >= 30)
      root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
    windowRoot =
        key != null && !oneTask()
            ? AppNavigation.mount(this, root, selectedDestination())
            : root;
    setContentView(windowRoot);
    feedback.pageChanged();
    if (key != null && resumed && android.animation.ValueAnimator.areAnimatorsEnabled()) {
      root.setAlpha(0);
      root.animate().alpha(1).setDuration(130).start();
    }
  }

  void scrollPage() {
    ScrollView scroll = UiStyle.scrollArea(new ScrollView(this));
    scroll.setFillViewport(true);
    scroll.setClipToPadding(false);
    // A system focus tint on the entire form looks like a disabled screen.
    // Individual controls keep their own keyboard focus indicators.
    scroll.setDefaultFocusHighlightEnabled(false);
    page = column();
    scroll.addView(page);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
  }

  void brand(LinearLayout parent, String caption) {
    LinearLayout r = row();
    r.addView(new Mark(this), new LinearLayout.LayoutParams(dp(34), dp(34)));
    TextView name = text("cairn", 25, INK);
    name.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
    p.leftMargin = dp(10);
    r.addView(name, p);
    TextView status = text(caption, 12, MUTED);
    r.addView(status);
    parent.addView(r);
    gap(parent, 32);
  }

  android.graphics.drawable.Drawable controlBackground(int fill, int border) {
    android.graphics.drawable.StateListDrawable states = new android.graphics.drawable.StateListDrawable();
    states.addState(new int[] {android.R.attr.state_pressed},
        shape(fill == FILL ? (dark ? 0xff3d8c68 : 0xff173f2e) : PRESS, fill == FILL ? 0 : GREEN, 14));
    GradientDrawable focused = shape(fill, GREEN, 14);
    focused.setStroke(dp(3), fill == FILL ? 0xff83c6a2 : GREEN);
    states.addState(new int[] {android.R.attr.state_focused}, focused);
    states.addState(new int[] {}, shape(fill, border, 14));
    return states;
  }

  Button button(String label, boolean primary, Runnable click) {
    Button b = new Button(this);
    b.setText(label);
    b.setAllCaps(false);
    b.setTextSize(15);
    b.setTextColor(primary ? ON_FILL : GREEN);
    b.setTypeface(null, Typeface.BOLD);
    b.setBackground(controlBackground(primary ? FILL : PAPER, primary ? 0 : LINE));
    UiStyle.flatControl(b);
    b.setMinHeight(dp(52));
    b.setPadding(dp(18), dp(8), dp(18), dp(8));
    b.setFilterTouchesWhenObscured(true);
    b.setOnClickListener(
        v -> {
          armLock();
          click.run();
        });
    return b;
  }

  Button compact(String label, Runnable action) {
    Button b = button(label, false, action);
    b.setMinWidth(dp(48));
    b.setMinimumWidth(dp(48));
    b.setMinimumHeight(dp(48));
    b.setMinHeight(dp(48));
    b.setTextSize(14);
    b.setPadding(dp(10), dp(6), dp(10), dp(6));
    return b;
  }

  void fullButton(LinearLayout parent, String label, boolean primary, Runnable click) {
    parent.addView(button(label, primary, click), new LinearLayout.LayoutParams(-1, -2));
    if (parent != root) gap(parent, 10);
  }

  EditText input(String hint, boolean password, int max) {
    return input(hint, password, max, false);
  }

  EditText noteInput(String hint, int max) {
    return input(hint, false, max, true);
  }

  private EditText input(String hint, boolean password, int max, boolean noteText) {
    EditText e =
        new EditText(this) {
          @Override
          public void setSingleLine(boolean singleLine) {
            super.setSingleLine(singleLine);
            if ((getInputType() & InputType.TYPE_MASK_VARIATION)
                == InputType.TYPE_TEXT_VARIATION_PASSWORD) {
              setTransformationMethod(
                  android.text.method.PasswordTransformationMethod.getInstance());
            }
          }

          @Override
          public boolean onTextContextMenuItem(int id) {
            if (noteText && id == android.R.id.copy) return copySelection(this);
            if (id == android.R.id.copy || id == android.R.id.cut || id == android.R.id.shareText)
              return false;
            return super.onTextContextMenuItem(id);
          }
        };
    e.setTextSize(17);
    e.setTextColor(INK);
    e.setHintTextColor(MUTED);
    e.setHint(hint);
    e.setBackground(controlBackground(WHITE, LINE));
    UiStyle.flatControl(e);
    UiStyle.scrollArea(e);
    e.setPadding(dp(16), dp(14), dp(16), dp(14));
    e.setInputType(
        password
            ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
            : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    if (password) {
      e.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
      e.setTypeface(Typeface.DEFAULT);
    }
    e.setImeOptions(
        EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    e.setSaveEnabled(false);
    e.setFreezesText(false);
    e.setFilterTouchesWhenObscured(true);
    e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(max)});
    if (noteText) {
      selectableNote(e);
    } else {
      e.setCustomSelectionActionModeCallback(noClipboard);
      e.setCustomInsertionActionModeCallback(noClipboard);
    }
    e.addTextChangedListener(
        new SimpleWatcher() {
          public void afterTextChanged(Editable text) {
            if (!binding && key != null && resumed) armLock();
          }
        });
    return e;
  }

  /**
   * Puts a Show/Hide control beside a masked input so people can check what they typed. The
   * action that masks it again is added to {@code masks} when one is given.
   */
  LinearLayout revealable(EditText input, List<Runnable> masks) {
    LinearLayout line = row();
    line.addView(input, new LinearLayout.LayoutParams(0, -2, 1));
    Button toggle = button("Show", false, () -> {});
    toggle.setTextSize(13);
    toggle.setMinWidth(0);
    toggle.setMinimumWidth(0);
    toggle.setPadding(dp(14), dp(4), dp(14), dp(4));
    toggle.setContentDescription("Show " + input.getHint());
    Runnable mask =
        () -> {
          input.setTransformationMethod(
              android.text.method.PasswordTransformationMethod.getInstance());
          toggle.setText("Show");
          toggle.setContentDescription("Show " + input.getHint());
        };
    toggle.setOnClickListener(
        v -> {
          armLock();
          int cursor = input.getSelectionEnd();
          if (input.getTransformationMethod()
              instanceof android.text.method.PasswordTransformationMethod) {
            input.setTransformationMethod(null);
            toggle.setText("Hide");
            toggle.setContentDescription("Hide " + input.getHint());
          } else mask.run();
          if (cursor >= 0) input.setSelection(Math.min(cursor, input.length()));
        });
    if (masks != null) masks.add(mask);
    LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-2, dp(52));
    p.leftMargin = dp(8);
    line.addView(toggle, p);
    return line;
  }

  /** Starts typing in a new, empty form without an extra tap. */
  void focusKeyboard(EditText field) {
    field.requestFocus();
    field.post(
        () -> {
          if (field.isAttachedToWindow() && field.hasFocus())
            ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        });
  }

  private boolean copySelection(TextView field) {
    int start = field.getSelectionStart(), end = field.getSelectionEnd();
    if (key == null || start < 0 || end < 0 || start == end) return false;
    copySecret(field.getText().subSequence(Math.min(start, end), Math.max(start, end)).toString());
    return true;
  }

  private void selectableNote(TextView field) {
    // Keep Android's native handles, keyboard shortcuts and accessibility selection.
    // Do not offer Share, Process Text, Autofill or Cut for private text.
    if (Build.VERSION.SDK_INT >= 28)
      field.setTextClassifier(android.view.textclassifier.TextClassifier.NO_OP);
    ActionMode.Callback actions = new ActionMode.Callback() {
      private boolean prepare(Menu menu) {
        for (int k = menu.size() - 1; k >= 0; k--) {
          MenuItem item = menu.getItem(k);
          int id = item.getItemId();
          if (id != android.R.id.selectAll && id != android.R.id.copy
              && id != android.R.id.paste && id != android.R.id.pasteAsPlainText)
            item.setVisible(false);
        }
        return true;
      }
      public boolean onCreateActionMode(ActionMode mode, Menu menu) { return prepare(menu); }
      public boolean onPrepareActionMode(ActionMode mode, Menu menu) { return prepare(menu); }
      public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
        if (item.getItemId() != android.R.id.copy) return false;
        copySelection(field);
        mode.finish();
        return true;
      }
      public void onDestroyActionMode(ActionMode mode) {}
    };
    field.setCustomSelectionActionModeCallback(actions);
    field.setCustomInsertionActionModeCallback(actions);
  }

  TextView noteDisplay(String value) {
    TextView field = new TextView(this) {
      @Override public boolean onTextContextMenuItem(int id) {
        if (id == android.R.id.copy) return copySelection(this);
        if (id == android.R.id.shareText || id == android.R.id.cut) return false;
        return super.onTextContextMenuItem(id);
      }
    };
    field.setSaveEnabled(false);
    field.setTextSize(18);
    field.setTextColor(INK);
    field.setLineSpacing(dp(4), 1);
    field.setTextIsSelectable(true);
    field.setText(value);
    selectableNote(field);
    return field;
  }

  void copyNote(CharSequence title, CharSequence body) {
    String value = body.length() == 0 ? title.toString() : body.toString();
    if (value.isEmpty()) {
      feedback.show("Write something to copy first.", null, null);
    } else copySecret(value);
  }

  private final ActionMode.Callback noClipboard =
      new ActionMode.Callback() {
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
          return false;
        }

        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
          menu.clear();
          return false;
        }

        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
          return false;
        }

        public void onDestroyActionMode(ActionMode mode) {}
      };

  void hideKeyboard() {
    View focused = getCurrentFocus();
    if (focused != null)
      ((InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
          .hideSoftInputFromWindow(focused.getWindowToken(), 0);
  }

  private void dismissDialog() {
    if (activeDialog != null) {
      if (activeDialog.getWindow() != null) scrub(activeDialog.getWindow().getDecorView());
      activeDialog.dismiss();
      activeDialog = null;
    }
    if (qrBitmap != null) {
      qrBitmap.recycle();
      qrBitmap = null;
    }
  }

  void secureDialog(AlertDialog dialog) {
    dismissDialog();
    activeDialog = dialog;
    dialog.show();
    if (dialog.getWindow() != null) {
      dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
      UiStyle.dialogContents(dialog.getWindow().getDecorView());
    }
    dialog.setOnDismissListener(
        d -> {
          if (dialog.getWindow() != null) scrub(dialog.getWindow().getDecorView());
          if (activeDialog == dialog) activeDialog = null;
        });
  }

  void notice(String title, String message) {
    secureDialog(
        new AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("OK", null)
            .create());
  }

  private void gate(int icon, String title, String detail, Runnable run) {
    LinearLayout row = actionRow(page, title, detail, run);
    row.addView(Symbols.badge(this, icon, Palette.tile("all")), 0);
  }

  private void showGate() {
    startPage();
    scrollPage();
    brand(page, "ENCRYPTED STORAGE");
    boolean existing = store.exists(), importing = importBytes != null;
    if (!existing && !importing && !createChosen) {
      page.addView(heading("Welcome to Cairn", 38));
      gap(page, 18);
      page.addView(
          text(
              "Passwords, login codes, notes and files, encrypted on this phone and nowhere else."
                  + " No account, no server.",
              17,
              MUTED));
      gap(page, 24);
      fullButton(
          page,
          "Create a new vault",
          true,
          () -> {
            createChosen = true;
            showGate();
          });
      sectionLabel(page, "ALREADY USE CAIRN?");
      gate(R.drawable.ic_device, "Use an existing vault", "Copy it from your other phone or computer", () -> deviceSetup.receive());
      gate(R.drawable.ic_attach, "Open encrypted backup", "Restore a .cairn file", this::openImport);
      gate(R.drawable.ic_qr, "Scan transfer codes", "From your old phone's screen", this::scan);
      gate(R.drawable.ic_key, "Passkeys", "Restore a .cairnkeys file", this::passkeys);
      return;
    }
    TextView label =
        text(importing ? "RESTORE NOTEBOOK" : existing ? "NOTEBOOK LOCKED" : "WELCOME", 11, GREEN);
    label.setLetterSpacing(.13f);
    page.addView(label);
    gap(page, 16);
    page.addView(
        heading(
            importing
                ? "Open your\ntransferred notes"
                : existing ? "Welcome back" : "Create your vault",
            38));
    gap(page, 18);
    page.addView(
        text(
            importing
                ? "Enter the password used on your existing device."
                : existing
                    ? "Unlock your notes and passwords on this phone."
                    : "Cairn encrypts your notes on this phone. Use at least 12 characters."
                        + " Choose a unique password you can remember. It cannot be reset.",
            16,
            MUTED));
    gap(page, 28);
    EditText password = input("Password", true, 1024);
    password.setSingleLine(true);
    page.addView(revealable(password, null));
    gap(page, 12);
    boolean creating = !existing && !importing;
    EditText confirm = creating ? input("Confirm password", true, 1024) : null;
    if (confirm != null) {
      confirm.setSingleLine(true);
      page.addView(revealable(confirm, null));
      gap(page, 12);
    }
    TextView error = text("", 14, RED);
    error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    page.addView(error);
    gap(page, 10);
    Button submit =
        button(
            creating ? "Create notebook" : "Unlock notebook",
            true,
            () -> {
              if (busy) return;
              if (SystemClock.elapsedRealtime() < retryAfter) {
                error.setText("Wait a moment before trying again.");
                return;
              }
              char[] pass = new char[password.length()];
              TextUtils.getChars(password.getText(), 0, password.length(), pass, 0);
              if (creating) {
                char[] repeated = new char[confirm.length()];
                TextUtils.getChars(confirm.getText(), 0, confirm.length(), repeated, 0);
                boolean match = Arrays.equals(pass, repeated);
                Arrays.fill(repeated, '\0');
                if (pass.length < 12 || !match) {
                  Arrays.fill(pass, '\0');
                  error.setText(
                      !match
                          ? "The passwords do not match."
                          : "Use at least 12 characters. Several random words work well.");
                  return;
                }
              }
              password.setText("");
              if (confirm != null) confirm.setText("");
              hideKeyboard();
              error.setText(creating ? "Creating notebook…" : "Opening notebook…");
              unlock(pass, creating, error);
            });
    if (creating) {
      password.setImeOptions(password.getImeOptions() | EditorInfo.IME_ACTION_NEXT);
      password.setOnEditorActionListener((v, action, event) -> {
        if (action != EditorInfo.IME_ACTION_NEXT) return false;
        confirm.requestFocus();
        return true;
      });
    }
    EditText last = creating ? confirm : password;
    last.setImeOptions(last.getImeOptions() | EditorInfo.IME_ACTION_DONE);
    last.setOnEditorActionListener((v, action, event) ->
        action == EditorInfo.IME_ACTION_DONE && submit.performClick());
    page.addView(submit, new LinearLayout.LayoutParams(-1, -2));
    gap(page, 24);
    if (existing && biometricEnabled())
      fullButton(page, "Unlock with biometrics", false, () -> unlockWithBiometrics(false));
    if (resumed && !busy && (existing && !biometricEnabled() || importing)) focusKeyboard(password);
    if (creating) fullButton(page, "Back to setup", false, this::onBackPressed);
    if (importing)
      fullButton(
          page,
          "Cancel restore",
          false,
          () -> {
            generation++;
            busy = false;
            importBytes = null;
            if (pendingSetup != null) pendingSetup.wipe();
            pendingSetup = null;
            showGate();
          });
    gap(page, 20);
    page.addView(
        text(
            creating
                ? "Keep your password somewhere safe. Losing it means losing access to your notes."
                : "Cairn locks when you leave the app or after " + duration(autoLock(this)) + " without a touch.",
            13,
            MUTED));
    gap(page, 24);
  }

  private void unlock(char[] password, boolean creating, TextView status) {
    busy = true;
    final int ticket = generation;
    final byte[] imported = importBytes;
    worker.execute(
        () -> {
          byte[] derived = null, plain = null, localSalt = null, encrypted = null;
          List<Note> opened = null;
          Exception failure = null;
          try {
            encrypted = creating ? null : imported != null ? imported : store.read();
            localSalt = creating ? VaultCrypto.randomSalt() : VaultCrypto.salt(encrypted);
            derived = VaultCrypto.derive(password, localSalt);
            if (creating) {
              opened = new ArrayList<>();
              plain = NoteCodec.encode(opened);
              encrypted = VaultCrypto.encrypt(plain, derived, localSalt);
            } else {
              plain = VaultCrypto.decrypt(encrypted, derived);
              opened = NoteCodec.decode(plain);
            }
          } catch (Exception e) {
            failure = e;
          } finally {
            Arrays.fill(password, '\0');
            if (plain != null) Arrays.fill(plain, (byte) 0);
          }
          byte[] newKey = derived, newSalt = localSalt, sealed = encrypted;
          List<Note> loaded = opened;
          Exception problem = failure;
          handler.post(
              () -> {
                if (ticket != generation || !resumed) {
                  if (newKey != null) Arrays.fill(newKey, (byte) 0);
                  if (loaded != null) loaded.forEach(Note::clear);
                  return;
                }
                busy = false;
                if (problem != null) {
                  if (newKey != null) Arrays.fill(newKey, (byte) 0);
                  failures++;
                  retryAfter =
                      SystemClock.elapsedRealtime()
                          + Math.min(30_000L, 1000L << Math.min(failures, 5));
                  status.setText(
                      "Could not open the notebook. Check the password and that the backup is"
                          + " complete.");
                  return;
                }
                try {
                  if (creating || imported != null) {
                    if (store.exists())
                      throw new IOException("A notebook already exists on this phone");
                    if (pendingSetup != null) {
                      TreeMap<String, byte[]> base = SyncMerge.manifest(loaded);
                      for (SyncState.Peer peer : pendingSetup.peers)
                        peer.base = new TreeMap<>(base);
                      byte[] encoded = pendingSetup.encode();
                      try {
                        new VaultStore(this, "sync.cairn")
                            .write(VaultCrypto.encrypt(encoded, newKey, newSalt));
                      } catch (java.security.GeneralSecurityException e) {
                        throw new IOException("Could not encrypt pairing", e);
                      } finally {
                        Arrays.fill(encoded, (byte) 0);
                      }
                    }
                    store.write(sealed);
                  }
                } catch (IOException e) {
                  Arrays.fill(newKey, (byte) 0);
                  loaded.forEach(Note::clear);
                  status.setText(
                      "Could not save the notebook. Check available storage and try again.");
                  return;
                }
                key = newKey;
                salt = newSalt;
                notes.clear();
                notes.addAll(loaded);
                importBytes = null;
                if (pendingSetup != null) pendingSetup.wipe();
                pendingSetup = null;
                failures = 0;
                retryAfter = 0;
                SessionGrace.remember(this, key, salt);
                afterUnlock();
                armLock();
              });
        });
  }

  void acceptDeviceSetup(byte[] sealed, SyncState identity) {
    if (store.exists()) {
      identity.wipe();
      return;
    }
    if (pendingSetup != null) pendingSetup.wipe();
    pendingSetup = identity;
    importBytes = sealed;
    showGate();
  }

  @Override
  public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
    super.onRequestPermissionsResult(request, permissions, results);
    if (request == DeviceSetup.REQUEST_BLUETOOTH && deviceSetup != null)
      deviceSetup.permissionResult();
  }

  private void lock(boolean save) {
    if (pendingSetup != null) {
      pendingSetup.wipe();
      pendingSetup = null;
      importBytes = null;
    }
    boolean failed = save && (!saveEditor() | !suite.flush());
    phoneSync.stop();
    if (deviceSetup != null) deviceSetup.stop();
    suite.onLock();
    tasks.cancel();
    feedback.clear();
    navigation.clear();
    noteQuery = "";
    pinnedOnly = alphabetical = false;
    noteOffset = 0;
    noteLimit = 50;
    externalRequest = -1;
    externalReturned = false;
    externalDeadline = 0;
    biometrics.cancel();
    if (root != null) root.animate().cancel();
    generation++;
    busy = false;
    handler.removeCallbacks(autosave);
    handler.removeCallbacks(idleLock);
    dismissDialog();
    hideKeyboard();
    binding = true;
    scrub(windowRoot);
    binding = false;
    if (list != null) list.removeAllViews();
    list = null;
    if (key != null) Arrays.fill(key, (byte) 0);
    key = null;
    salt = null;
    notes.forEach(Note::clear);
    notes.clear();
    editing = null;
    dirty = false;
    showGate();
    if (failed) {
      lostEdits = true;
      if (resumed) showSaveWarning();
    }
  }

  private void showSaveWarning() {
    lostEdits = false;
    notice(
        "Latest edit was not saved",
        "The notebook locked, but storage failed. The last successfully saved version remains on"
            + " this phone.");
  }

  private void scrub(View view) {
    if (view instanceof EditText) ((EditText) view).setText("");
    else if (view instanceof TextView) ((TextView) view).setText("");
    else if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) scrub(group.getChildAt(i));
    }
  }

  void persist() throws Exception {
    if (key == null) throw new IllegalStateException("Locked");
    byte[] plain = NoteCodec.encode(notes);
    try {
      store.write(VaultCrypto.encrypt(plain, key, salt));
    } finally {
      Arrays.fill(plain, (byte) 0);
    }
    vaultVersion++;
    phoneSync.localChanged();
  }

  byte[] vaultKey() {
    return key;
  }

  byte[] vaultSalt() {
    return salt;
  }

  String editingNoteId() {
    return editing == null ? null : editing.id;
  }

  /** Redraws the current screen with records sync just changed, unless an editor is open. */
  void refreshAfterSync() {
    if (key == null || editing != null || suite.editingId() != null || !resumed) return;
    if (activeDialog != null && activeDialog.isShowing()) return;
    if (noteScroll != null) {
      renderNotes(noteQuery);
      return;
    }
    if (suite.refreshList()) return;
    NavigationHistory.Entry now = navigation.current(suite.navigationContext());
    // The sync page updates itself.
    if (now != null && Arrays.asList("sync", "security", "transfer", "generator", "tools").contains(now.page)) return;
    restoreScreen(navigation.current(suite.navigationContext()));
  }

  private boolean saveEditor() {
    handler.removeCallbacks(autosave);
    if (!dirty || editing == null || key == null || title == null || body == null) return true;
    // A new note joins the notebook with its first words, so an empty one is never stored.
    boolean stored = notes.contains(editing);
    if (!stored && blank(title.getText().toString()) && blank(body.getText().toString())) {
      dirty = false;
      if (saveStatus != null) saveStatus.setText("New note");
      return true;
    }
    String previousTitle = editing.title, previousBody = editing.body;
    long previousTime = editing.modified;
    editing.title = title.getText().toString();
    editing.body = body.getText().toString();
    editing.modified = System.currentTimeMillis();
    if (!stored) notes.add(editing);
    try {
      persist();
      dirty = false;
      if (saveStatus != null) {
        if (retry != null) retry.setVisibility(View.GONE);
        saveStatus.setText("Saved on this phone");
        saveStatus.setTextColor(MUTED);
      }
      return true;
    } catch (Exception e) {
      if (!stored) notes.remove(editing);
      editing.title = previousTitle;
      editing.body = previousBody;
      editing.modified = previousTime;
      if (saveStatus != null) {
        if (retry != null) retry.setVisibility(View.VISIBLE);
        saveStatus.setText("Not saved. Check storage or shorten this note.");
        saveStatus.setTextColor(RED);
      }
      return false;
    }
  }

  void showNotes() {
    if (key == null) {
      showGate();
      return;
    }
    visit("notes", "");
    managerMode = false;
    editing = null;
    startPage();
    appHeader(root, "Notes", "");
    EditText search = input("Search your notes", false, 240);
    search.setSingleLine(true);
    search.setText(noteQuery);
    searchRow(root, search);
    gap(root, shortWide() ? 0 : 6);
    LinearLayout tools = row();
    Button pinFilter = compact(pinnedOnly ? "All notes" : "Pinned", () -> {
      pinnedOnly = !pinnedOnly;
      noteOffset = 0;
      showNotes();
    });
    pinFilter.setSelected(pinnedOnly);
    pinFilter.setBackground(controlBackground(pinnedOnly ? TINT : 0, 0));
    Symbols.leading(this, pinFilter, R.drawable.ic_pin, 17);
    pinFilter.setContentDescription(pinnedOnly ? "Show all notes" : "Show pinned notes only");
    tools.addView(pinFilter);
    tools.addView(new View(this), new LinearLayout.LayoutParams(dp(6), 1));
    Button sort = compact(alphabetical ? "A–Z" : "Recent", () -> {
      alphabetical = !alphabetical;
      noteOffset = 0;
      showNotes();
    });
    Symbols.leading(this, sort, R.drawable.ic_sort, 18);
    sort.setBackground(controlBackground(0, 0));
    sort.setContentDescription(alphabetical ? "Sorted by title. Sort by recent edits"
        : "Sorted by recent edits. Sort by title");
    tools.addView(sort);
    noteResults = text("", 13, MUTED);
    noteResults.setGravity(Gravity.END);
    tools.addView(noteResults, new LinearLayout.LayoutParams(0, -2, 1));
    root.addView(tools);
    gap(root, shortWide() ? 0 : 5);
    ScrollView scroll = UiStyle.scrollArea(new ScrollView(this));
    noteScroll = scroll;
    list = column();
    scroll.addView(list);
    root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    renderNotes(noteQuery);
    scroll.post(() -> { if (scroll == noteScroll) scroll.scrollTo(0, noteOffset); });
    search.addTextChangedListener(
        new SimpleWatcher() {
          public void afterTextChanged(Editable e) {
            if (binding || !isUnlocked() || scroll != noteScroll) return;
            noteQuery = e.toString();
            noteLimit = 50;
            noteOffset = 0;
            scroll.scrollTo(0, 0);
            renderNotes(noteQuery);
          }
        });
    gap(root, shortWide() ? 4 : 12);
    fullButton(
        root,
        "New note",
        true,
        () -> {
          if (notes.size() >= NoteCodec.MAX_NOTES) {
            notice("Notebook is full", "Delete a note before creating another.");
            return;
          }
          showEditor(new Note());
        });
  }

  private void renderNotes(String query) {
    if (list == null || key == null) return;
    list.removeAllViews();
    String[] terms = Search.terms(query);
    List<Note> sorted = new ArrayList<>();
    for (Note n : notes) {
      if (!n.type.equals("note") || n.trashedAt != 0 || (pinnedOnly && !n.pinned)) continue;
      if (terms.length == 0 || Search.matches(n.title + " " + n.body, terms)) sorted.add(n);
    }
    Comparator<Note> order = alphabetical
        ? Comparator.comparing(n -> n.title, String.CASE_INSENSITIVE_ORDER)
        : Comparator.comparingLong((Note n) -> n.modified).reversed();
    sorted.sort(Comparator.comparing((Note n) -> !n.pinned).thenComparing(order));
    int matches = sorted.size();
    if (noteResults != null) noteResults.setText(matches + (matches == 1 ? " note" : " notes"));
    for (Note n : sorted.subList(0, Math.min(noteLimit, matches))) {
      LinearLayout card = column();
      card.setPadding(dp(18), dp(18), dp(18), dp(18));
      card.setBackground(controlBackground(WHITE, 0));
      TextView label = heading(blank(n.title) ? "Untitled note" : n.title, 22);
      label.setMaxLines(2);
      label.setEllipsize(TextUtils.TruncateAt.END);
      card.addView(label);
      gap(card, 8);
      TextView preview = text(blank(n.body) ? "Start writing…" : Search.excerpt(n.body, terms), 15, MUTED);
      preview.setMaxLines(2);
      preview.setEllipsize(TextUtils.TruncateAt.END);
      card.addView(preview);
      gap(card, 12);
      card.addView(
          text(
              (n.pinned ? "Pinned · " : "") + DateFormat.format("d MMM yyyy · HH:mm", n.modified),
              13,
              MUTED));
      card.setFocusable(true);
      card.setContentDescription((blank(n.title) ? "Untitled note" : n.title) + ", open note");
      card.setOnClickListener(
          v -> {
            hideKeyboard();
            showEditor(n);
          });
      list.addView(card, new LinearLayout.LayoutParams(-1, -2));
      gap(list, 12);
    }
    if (matches > noteLimit)
      fullButton(list, "Show more notes", false, () -> { noteLimit += 50; renderNotes(noteQuery); });
    if (matches == 0 && pinnedOnly && terms.length == 0) {
      gap(list, 18);
      list.addView(heading("No pinned notes", 26));
      list.addView(text("Open a note and choose Pin to keep it here.", 16, MUTED));
      return;
    }
    if (matches == 0) {
      gap(list, 32);
      list.addView(
          heading(
              notes.stream().noneMatch(n -> n.type.equals("note") && n.trashedAt == 0)
                  ? "No notes yet"
                  : "No matching notes",
              28));
      gap(list, 14);
      list.addView(
          text(
              notes.stream().noneMatch(n -> n.type.equals("note") && n.trashedAt == 0)
                  ? "Tap New note to start writing."
                  : "Try a different word or clear the search.",
              16,
              MUTED));
    }
  }

  private void updateWordCount() {
    if (statistics == null || body == null || key == null) return;
    int words = Search.words(body.getText());
    statistics.setText(words + (words == 1 ? " word" : " words"));
  }

  void showEditor(Note note) {
    if (key == null || !note.type.equals("note") || note.trashedAt != 0) return;
    managerMode = false;
    if (noteScroll != null) noteOffset = noteScroll.getScrollY();
    visit("note-editor", note.id);
    startPage();
    editing = note;
    dirty = false;
    LinearLayout toolbar = row();
    ImageButton trash = Symbols.action(this, R.drawable.ic_trash, "Delete", () -> {
      secureDialog(
          new AlertDialog.Builder(this)
              .setTitle("Delete this note?")
              .setMessage(
                  "Move this note to Vault → Trash? Older backups keep their"
                      + " copies.")
              .setNegativeButton("Cancel", null)
              .setPositiveButton(
                  "Delete",
                  (d, which) -> {
                    if (!saveEditor()) return;
                    if (!notes.contains(note)) {
                      editing = null;
                      dirty = false;
                      hideKeyboard();
                      showNotes();
                      return;
                    }
                    note.trashedAt = System.currentTimeMillis();
                    try {
                      persist();
                      editing = null;
                      dirty = false;
                      hideKeyboard();
                      showNotes();
                      suite.offerUndo(note.id, "Note moved to Trash");
                    } catch (Exception e) {
                      note.trashedAt = 0;
                      notice("Could not delete", "Check free storage and try again.");
                    }
                  })
              .create());
    });
    trash.setColorFilter(RED);
    ImageButton pin = Symbols.action(this, R.drawable.ic_pin, note.pinned ? "Unpin" : "Pin", () -> {
      if (!saveEditor()) return;
      note.pinned = !note.pinned;
      try {
        persist();
        showEditor(note);
      } catch (Exception e) {
        note.pinned = !note.pinned;
        notice("Could not save", "Check free storage and try again.");
      }
    });
    pin.setSelected(note.pinned);
    if (note.pinned) pin.setBackground(controlBackground(TINT, 0));
    Button typeSize = compact("Aa", () -> {
      readingSize = readingSize == 18 ? 21 : readingSize == 21 ? 24 : 18;
      body.setTextSize(readingSize);
      body.announceForAccessibility("Text size " + readingSize);
    });
    typeSize.setContentDescription("Change reading size");
    typeSize.setBackground(controlBackground(0, 0));

    Button copy = compact("Copy note", () -> copyNote(title.getText(), body.getText()));
    copy.setBackground(controlBackground(0, 0));
    if (getResources().getConfiguration().screenWidthDp >= 380
        && getResources().getConfiguration().fontScale <= 1.1f)
      Symbols.leading(this, copy, R.drawable.ic_copy, 18);
    boolean stack = getResources().getConfiguration().screenWidthDp < 350
        || (getResources().getConfiguration().screenWidthDp < 480
            && getResources().getConfiguration().fontScale > 1.2f);
    Button done = compact("Done", () -> {
      if (saveEditor()) {
        hideKeyboard();
        navigateBack();
      }
    });
    done.setTextColor(ON_FILL);
    done.setBackground(controlBackground(FILL, 0));
    toolbar.addView(done);
    toolbar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
    toolbar.addView(copy);
    if (stack) {
      root.addView(toolbar);
      toolbar = row();
      toolbar.setGravity(Gravity.END);
    }
    toolbar.addView(pin);
    toolbar.addView(typeSize);
    toolbar.addView(trash);
    root.addView(toolbar);
    gap(root, shortWide() ? 0 : 8);
    boolean fresh = !notes.contains(note);
    saveStatus = text(fresh ? "New note" : "Saved on this phone", 13, MUTED);
    saveStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    LinearLayout meta = row();
    meta.addView(saveStatus, new LinearLayout.LayoutParams(0, -2, 1));
    statistics = text("", 13, MUTED);
    meta.addView(statistics);
    retry = compact("Retry", this::saveEditor);
    retry.setVisibility(View.GONE);
    meta.addView(retry);
    root.addView(meta);
    gap(root, 4);
    title = noteInput("Title", NoteCodec.MAX_TITLE);
    title.setBackgroundColor(Color.TRANSPARENT);
    title.setPadding(0, dp(6), 0, dp(8));
    title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
    title.setTextSize(28);
    title.setSingleLine(false);
    title.setMaxLines(shortWide() ? 1 : 3);
    title.setText(note.title);
    root.addView(title);
    line(root);
    gap(root, 4);
    body = noteInput("Start writing…", NoteCodec.MAX_BODY);
    body.setBackgroundColor(Color.TRANSPARENT);
    body.setPadding(0, dp(8), 0, dp(18));
    body.setInputType(
        InputType.TYPE_CLASS_TEXT
            | InputType.TYPE_TEXT_FLAG_MULTI_LINE
            | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
    body.setGravity(Gravity.TOP | Gravity.START);
    body.setTextSize(readingSize);
    body.setLineSpacing(dp(5), 1);
    body.setText(note.body);
    updateWordCount();
    root.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
    TextWatcher watcher =
        new SimpleWatcher() {
          public void afterTextChanged(Editable e) {
            if (binding || key == null) return;
            dirty = true;
            saveStatus.setText("Saving…");
            handler.removeCallbacks(wordCount);
            handler.postDelayed(wordCount, 250);
            handler.removeCallbacks(autosave);
            handler.postDelayed(autosave, 600);
            armLock();
          }
        };
    title.addTextChangedListener(watcher);
    body.addTextChangedListener(watcher);
    if (fresh) focusKeyboard(title);
  }

  void passkeys() {
    startActivity(new Intent(this, PasskeyActivity.class));
  }

  void showTransfer() {
    if (!saveEditor()) return;
    visit("transfer", "");
    startPage();
    scrollPage();
    pageHeading(page, "Backup & transfer");
    long last = Palette.preferences(this).getLong("last_backup", 0);
    long days = (System.currentTimeMillis() - last) / 86_400_000L;
    page.addView(
        text(
            last == 0
                ? "No backup has been saved from this phone yet. There is no password reset and no"
                    + " cloud copy, so keep one."
                : "Last backup saved "
                    + (days == 0 ? "today" : days == 1 ? "yesterday" : days + " days ago")
                    + ".",
            16,
            last == 0 || days > 30 ? AMBER : MUTED));
    gap(page, 14);
    List<FileVault.Ref> refs = FileVault.refs(notes);
    long size = 0;
    for (FileVault.Ref r : refs) size += r.size;
    fullButton(page, "Save encrypted backup", true, this::exportBackup);
    page.addView(
        text(
            refs.isEmpty()
                ? "One encrypted .cairn file with everything in your vault. It opens with your"
                    + " current master password."
                : "One encrypted .cairn file with everything in your vault, including "
                    + refs.size()
                    + (refs.size() == 1 ? " attached file (" : " attached files (")
                    + FileVault.readable(size)
                    + "). It opens with your current master password.",
            14,
            MUTED));
    sectionLabel(page, "MOVE TO ANOTHER PHONE");
    page.addView(
        text(
            "On the new phone, open Cairn and choose Scan transfer codes, then enter your current"
                + " password there."
                + (refs.isEmpty() ? "" : " Attached files are too large for codes. Use a backup file or sync for those."),
            14,
            MUTED));
    gap(page, 10);
    fullButton(page, "Show transfer codes", false, this::showQr);
    actionRow(page, "Passkeys", "Back up separately or restore a .cairnkeys file", this::passkeys);
    gap(page, 12);
    page.addView(
        text(
            "Backups and codes are encrypted, but anyone who copies them can keep guessing your"
                + " password. Use a long, unique one, and prefer local storage in Android’s file"
                + " picker: other file apps may upload what you save.",
            13,
            MUTED));
    gap(page, 18);
  }

  private void showQr() {
    try {
      showCodes(store.read());
    } catch (Exception e) {
      notice("Could not read vault", "Try a file backup.");
    }
  }

  void showCodes(byte[] encrypted) {
    try {
      List<String> frames = QrTransfer.split(encrypted);
      LinearLayout panel = column();
      panel.setPadding(dp(16), dp(8), dp(16), dp(8));
      TextView count = text("", 14, INK);
      count.setGravity(Gravity.CENTER);
      panel.addView(count);
      gap(panel, 12);
      ImageView qr = new ImageView(this);
      qr.setContentDescription("Encrypted notebook transfer QR code");
      qr.setAdjustViewBounds(true);
      panel.addView(qr, new LinearLayout.LayoutParams(-1, -2));
      gap(panel, 12);
      panel.addView(
          text(
              "Scan each code with Cairn on the new phone. Tap Next after it registers.",
              14,
              MUTED));
      gap(panel, 16);
      LinearLayout controls = row();
      final int[] index = {0};
      Runnable render =
          () -> {
            try {
              int px =
                  Math.min(
                      1000, Math.max(600, getResources().getDisplayMetrics().widthPixels - dp(96)));
              Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
              hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M);
              hints.put(EncodeHintType.MARGIN, 4);
              BitMatrix matrix =
                  new MultiFormatWriter()
                      .encode(frames.get(index[0]), BarcodeFormat.QR_CODE, px, px, hints);
              Bitmap bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.RGB_565);
              int[] pixels = new int[px * px];
              for (int y = 0; y < px; y++)
                for (int x = 0; x < px; x++)
                  pixels[y * px + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
              bitmap.setPixels(pixels, 0, px, 0, 0, px, px);
              Bitmap old = qrBitmap;
              qrBitmap = bitmap;
              qr.setImageBitmap(bitmap);
              if (old != null) old.recycle();
              count.setText("Code " + (index[0] + 1) + " of " + frames.size());
            } catch (Exception e) {
              dismissDialog();
              notice("Could not show codes", "Try saving an encrypted file backup instead.");
            }
          };
      controls.addView(
          button(
              "Previous",
              false,
              () -> {
                index[0] = (index[0] + frames.size() - 1) % frames.size();
                render.run();
              }),
          new LinearLayout.LayoutParams(0, dp(48), 1));
      View space = new View(this);
      controls.addView(space, new LinearLayout.LayoutParams(dp(8), 1));
      controls.addView(
          button(
              "Next",
              true,
              () -> {
                index[0] = (index[0] + 1) % frames.size();
                render.run();
              }),
          new LinearLayout.LayoutParams(0, dp(48), 1));
      panel.addView(controls);
      ScrollView scroll = UiStyle.scrollArea(new ScrollView(this));
      scroll.addView(panel);
      secureDialog(
          new AlertDialog.Builder(this)
              .setTitle("Transfer notebook")
              .setView(scroll)
              .setPositiveButton("Close", (d, w) -> dismissDialog())
              .create());
      render.run();
    } catch (Exception e) {
      notice(
          "Use a file backup",
          "This notebook is too large for transfer codes, or could not be read. Try saving an"
              + " encrypted backup.");
    }
  }

  private void exportBackup() {
    try {
      exportBytes = store.read();
      exportRefs = FileVault.refs(notes);
      Intent intent =
          new Intent(Intent.ACTION_CREATE_DOCUMENT)
              .setType("application/octet-stream")
              .addCategory(Intent.CATEGORY_OPENABLE)
              .putExtra(
                  Intent.EXTRA_TITLE,
                  "Cairn-" + DateFormat.format("yyyy-MM-dd", new Date()) + ".cairn");
      launchVaultActivity(intent, SAVE_FILE);
    } catch (Exception e) {
      exportBytes = null;
      notice(
          "Could not open backup destination",
          "Check that a file picker is available and try again.");
    }
  }

  private void openImport() {
    if (store.exists()) return;
    try {
      startActivityForResult(
          new Intent(Intent.ACTION_OPEN_DOCUMENT)
              .setType("*/*")
              .addCategory(Intent.CATEGORY_OPENABLE),
          OPEN_FILE);
    } catch (ActivityNotFoundException e) {
      notice(
          "File picker unavailable", "Use transfer codes or install a trusted local file manager.");
    }
  }

  private void scan() {
    if (!store.exists()) startActivityForResult(new Intent(this, ScanActivity.class), SCAN);
  }

  @Override
  protected void onActivityResult(int request, int result, Intent data) {
    super.onActivityResult(request, result, data);
    if (request == externalRequest) {
      externalReturned = true;
      if (!handoffActive() && key != null) lock(true);
    }
    if (suite.onActivityResult(request, result, data)) return;
    if (request == SAVE_FILE) {
      byte[] snapshot = exportBytes;
      exportBytes = null;
      if (result != RESULT_OK || data == null || data.getData() == null || snapshot == null) return;
      List<FileVault.Ref> refs = exportRefs;
      exportRefs = Collections.emptyList();
      android.net.Uri to = data.getData();
      int[] missing = {0};
      tasks.run(
          "Saving encrypted copy",
          BackupBundle.size(snapshot, refs, files),
          progress -> {
            try (OutputStream out = getContentResolver().openOutputStream(to, "wt")) {
              if (out == null) throw new IOException();
              missing[0] = BackupBundle.write(out, snapshot, refs, files, progress);
            }
          },
          () -> {
            Feedback.confirm(windowRoot);
            Palette.preferences(this).edit().putLong("last_backup", System.currentTimeMillis()).apply();
            notice(
                "Backup saved",
                "The file is encrypted. Keep the password you used when you made this backup."
                    + (missing[0] == 0
                        ? ""
                        : "\n\n" + missing[0] + (missing[0] == 1 ? " attached file is" : " attached files are")
                            + " not on this phone yet and could not be included. Sync first, then"
                            + " back up again."));
          },
          e -> {
            Feedback.reject(windowRoot);
            notice(
                "Backup failed",
                FileTasks.explain(e)
                    + " The destination may contain an incomplete file. Do not rely on it.");
          });
      return;
    }
    if (store.exists()) return;
    try {
      if (request == OPEN_FILE && result == RESULT_OK && data != null && data.getData() != null) {
        android.net.Uri from = data.getData();
        byte[][] read = {null};
        tasks.run(
            "Reading backup",
            0,
            progress -> {
              try (InputStream in = getContentResolver().openInputStream(from)) {
                if (in == null) throw new IOException();
                read[0] = BackupBundle.read(in, files, progress);
              }
            },
            () -> {
              if (store.exists()) return;
              importBytes = read[0];
              showGate();
            },
            e ->
                notice(
                    "Could not read backup",
                    "Choose a complete Cairn backup file or scan the transfer codes again."));
      } else if (request == SCAN) {
        File pending = new File(getNoBackupFilesDir(), "scan.pending");
        try {
          if (result == RESULT_OK)
            try (InputStream in = new FileInputStream(pending)) {
              importBytes = VaultStore.readBounded(in);
              showGate();
            }
        } finally {
          if (pending.exists() && !pending.delete()) pending.deleteOnExit();
        }
      }
    } catch (Exception e) {
      importBytes = null;
      showGate();
      notice(
          "Could not read backup",
          "Choose a complete Cairn backup file or scan the transfer codes again.");
    }
  }

  @Override
  public void onBackPressed() {
    if (key == null && createChosen && !store.exists() && importBytes == null && !busy) {
      createChosen = false;
      hideKeyboard();
      showGate();
      return;
    }
    if (key == null) {
      super.onBackPressed();
      return;
    }
    navigateBack();
  }

  /** True when another app opened Cairn for a single job, such as filling or saving a login. */
  protected boolean oneTask() {
    return false;
  }

  boolean isUnlocked() {
    return key != null;
  }

  int epoch() {
    return generation;
  }

  boolean active(int ticket) {
    return generation == ticket && key != null && resumed;
  }

  protected void afterUnlock() {
    navigation.clear();
    sweepFiles();
    if (getPreferences(MODE_PRIVATE).getBoolean("open_password_manager", false)) suite.show();
    else showNotes();
    suite.resumePending();
    phoneSync.start();
  }

  /** Deletes files whose records are gone. Only safe with the whole vault open and no import. */
  private void sweepFiles() {
    List<Note> references = new ArrayList<>();
    for (Note n : notes) {
      Note r = new Note();
      r.attachments.addAll(n.attachments);
      references.add(r);
    }
    int ticket = generation;
    tasks.first(
        () -> {
          if (ticket == generation) files.sweep(references);
        });
  }

  void visit(String page, String id) {
    if (key != null) navigation.visit(page, id, suite.navigationContext());
  }

  /** Shows {@code page} in place of the current one, which Back will then skip. */
  void replacePage(String page, String id) {
    if (key != null) navigation.replace(page, id, suite.navigationContext());
  }

  void navigateBack() {
    if (activeDialog != null && activeDialog.isShowing()) {
      dismissDialog();
      return;
    }
    if (suite.drawer != null && suite.drawer.dismiss()) return;
    if (suite.confirmPasswordBeforeLeaving(this::navigateBack)) return;
    if (key == null || !saveEditor() || !suite.flush()) return;
    hideKeyboard();
    NavigationHistory.Entry target = navigation.back();
    if (target != null) restoreScreen(target);
    else moveTaskToBack(true);
  }

  private void restoreScreen(NavigationHistory.Entry target) {
    if (target == null || key == null) return;
    navigation.restoring = true;
    try {
      suite.restoreContext(target);
      switch (target.page) {
        case "notes":
          showNotes();
          break;
        case "note-editor":
          Note note =
              notes.stream()
                  .filter(n -> n.id.equals(target.id) && n.trashedAt == 0)
                  .findFirst()
                  .orElse(null);
          if (note == null) showNotes();
          else showEditor(note);
          break;
        case "security":
          showSecurity();
          break;
        case "sync":
          phoneSync.show();
          break;
        case "transfer":
          showTransfer();
          break;
        default:
          suite.restoreScreen(target);
          break;
      }
    } finally {
      navigation.restoring = false;
    }
  }

  private boolean handoffActive() {
    return key != null && externalRequest != -1 && SystemClock.elapsedRealtime() < externalDeadline;
  }

  void launchVaultActivity(Intent intent, int request) {
    String action = intent.getAction();
    boolean document =
        Intent.ACTION_OPEN_DOCUMENT.equals(action) || Intent.ACTION_CREATE_DOCUMENT.equals(action);
    boolean scanner =
        intent.getComponent() != null
            && ScanActivity.class.getName().equals(intent.getComponent().getClassName())
            && getPackageName().equals(intent.getComponent().getPackageName());
    if (!document && !scanner) throw new IllegalArgumentException("Unsupported vault handoff");
    if (key == null || !saveEditor() || !suite.flush()) return;
    suite.hideRevealed();
    externalRequest = request;
    externalReturned = false;
    externalDeadline = SystemClock.elapsedRealtime() + IDLE_MS;
    handler.removeCallbacks(idleLock);
    handler.postDelayed(idleLock, IDLE_MS);
    try {
      startActivityForResult(intent, request);
    } catch (RuntimeException e) {
      externalRequest = -1;
      externalDeadline = 0;
      if (root != null) root.setVisibility(View.VISIBLE);
      if (windowRoot != null) windowRoot.setVisibility(View.VISIBLE);
      throw e;
    }
  }

  void managerMode() {
    managerMode = true;
  }

  /** Leaves the page of an item that was just deleted, going back to the list it came from. */
  void leaveDeleted(Runnable otherwise) {
    NavigationHistory.Entry target = navigation.back();
    while (target != null && Arrays.asList("details", "item-editor", "history", "file").contains(target.page))
      target = navigation.back();
    if (target != null) restoreScreen(target);
    else otherwise.run();
  }

  void returnHome() {
    navigateBack();
  }

  private String selectedDestination() {
    NavigationHistory.Entry current = navigation.current(suite.navigationContext());
    if (current == null) return "Vault";
    if (current.page.equals("notes") || current.page.equals("note-editor")) return "Notes";
    if (current.page.equals("security") || current.page.equals("sync")) return "Settings";
    if (current.page.equals("section"))
      return current.id.equals("authenticator") ? "Codes" : "Vault";
    if (current.page.equals("folders")
        || current.page.equals("folder")
        || (Arrays.asList("details", "item-editor", "history").contains(current.page)
            && current.section.equals("folder"))) return "Folders";
    if (Arrays.asList("tools", "health", "due-dates", "transfer", "generator")
        .contains(current.page)) return "Tools";
    return current.section.equals("authenticator") ? "Codes" : "Vault";
  }

  void openSync() {
    if (suite.confirmPasswordBeforeLeaving(this::openSync)) return;
    if (key == null || !saveEditor() || !suite.flush()) return;
    hideKeyboard();
    phoneSync.show();
  }

  void openDestination(String destination) {
    if (suite.confirmPasswordBeforeLeaving(() -> openDestination(destination))) return;
    if (key == null || !saveEditor() || !suite.flush()) return;
    armLock();
    hideKeyboard();
    dismissDialog();
    switch (destination) {
      case "Folders":
        suite.showFolders();
        break;
      case "Notes":
        showNotes();
        break;
      case "Codes":
        suite.showSection("authenticator");
        break;
      case "Tools":
        suite.tools();
        break;
      case "Settings":
        showSecurity();
        break;
      default:
        suite.show();
        break;
    }
  }

  @Override
  public boolean onKeyShortcut(int code, KeyEvent event) {
    if (key != null && event.hasModifiers(KeyEvent.META_CTRL_ON) && !isFinishing()
        && !oneTask()) {
      if (code == KeyEvent.KEYCODE_L) { lockNow(); return true; }
      if (code == KeyEvent.KEYCODE_B && suite.drawer != null) {
        suite.drawer.toggle();
        return true;
      }
      if (code >= KeyEvent.KEYCODE_1 && code <= KeyEvent.KEYCODE_5) {
        openDestination(AppNavigation.LABELS[code - KeyEvent.KEYCODE_1]);
        return true;
      }
      if (code == KeyEvent.KEYCODE_F) {
        EditText search = root.findViewWithTag("local-search");
        if (search != null) {
          if (suite.drawer != null) suite.drawer.dismiss();
          focusKeyboard(search);
          search.selectAll();
          return true;
        }
      }
      if (code == KeyEvent.KEYCODE_S && editing != null) { saveEditor(); return true; }
      if (code == KeyEvent.KEYCODE_N) {
        View add = root.findViewWithTag("add");
        if (add != null) return add.performClick();
      }
    }
    return super.onKeyShortcut(code, event);
  }

  @Override
  public boolean onKeyDown(int code, KeyEvent event) {
    if (key != null && code == KeyEvent.KEYCODE_ESCAPE && suite.drawer != null
        && suite.drawer.dismiss()) return true;
    return super.onKeyDown(code, event);
  }

  void searchRow(LinearLayout parent, EditText search) {
    search.setTag("local-search");
    Symbols.leading(this, search, R.drawable.ic_search, 20);
    search.setBackground(controlBackground(FIELD, 0));
    search.setTextSize(16);
    search.setPadding(dp(14), dp(11), dp(12), dp(11));
    search.setMinimumHeight(dp(50));
    LinearLayout bar = row();
    bar.addView(search, new LinearLayout.LayoutParams(0, -2, 1));
    Button clear = compact("×", () -> { search.setText(""); focusKeyboard(search); });
    clear.setTextSize(21);
    clear.setContentDescription("Clear search");
    clear.setVisibility(search.length() == 0 ? View.GONE : View.VISIBLE);
    LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
    params.leftMargin = dp(6);
    bar.addView(clear, params);
    search.addTextChangedListener(new SimpleWatcher() {
      public void afterTextChanged(Editable value) {
        clear.setVisibility(value.length() == 0 ? View.GONE : View.VISIBLE);
      }
    });
    parent.addView(bar);
  }

  boolean shortWide() {
    android.content.res.Configuration c = getResources().getConfiguration();
    return c.screenHeightDp < 500 && c.screenWidthDp >= 600;
  }

  void appHeader(LinearLayout parent, String title, String subtitle) {
    LinearLayout header = row();
    if (title.equals("Settings")) header.addView(Symbols.action(this, R.drawable.ic_back, "Back", this::navigateBack));
    header.addView(heading(title, 30), new LinearLayout.LayoutParams(0, -2, 1));
    headerActions(header, !title.equals("Settings"));
    parent.addView(header);
    if (!subtitle.isEmpty()) parent.addView(text(subtitle, 13, MUTED));
    gap(parent, shortWide() ? 4 : 12);
  }

  void headerActions(LinearLayout header, boolean settings) {
    if (key != null && !oneTask()) phoneSync.addIndicator(header);
    if (settings) header.addView(Symbols.action(this, R.drawable.ic_settings, "Settings",
        () -> openDestination("Settings")));
    header.addView(Symbols.action(this, R.drawable.ic_lock, "Lock", this::lockNow));
  }

  void sectionLabel(LinearLayout parent, String label) {
    gap(parent, 18);
    TextView text = text(label, 12, GREEN);
    text.setTypeface(null, Typeface.BOLD);
    text.setLetterSpacing(.09f);
    text.setPadding(dp(4), 0, 0, dp(4));
    if (Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
    parent.addView(text);
    gap(parent, 6);
  }

  LinearLayout actionRow(LinearLayout parent, String label, String description, Runnable action) {
    LinearLayout row = row();
    row.setMinimumHeight(dp(68));
    row.setBackground(controlBackground(WHITE, 0));
    row.setPadding(dp(14), dp(13), dp(12), dp(13));
    LinearLayout copy = column();
    TextView title = text(label, 16, INK);
    title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    copy.addView(title);
    if (!description.isEmpty()) {
      gap(copy, 3);
      copy.addView(text(description, 14, MUTED));
    }
    row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
    ImageView arrow = new ImageView(this);
    arrow.setImageResource(R.drawable.ic_right);
    arrow.setColorFilter(MUTED);
    arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    row.addView(arrow);
    row.setFocusable(true);
    row.setContentDescription(label + ". " + description);
    row.setFilterTouchesWhenObscured(true);
    row.setOnClickListener(
        v -> {
          armLock();
          action.run();
        });
    // The title shares the row's action; the row supplies the accessible label.
    title.setOnClickListener(
        v -> {
          armLock();
          action.run();
        });
    title.setFocusable(false);
    title.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    title.setFilterTouchesWhenObscured(true);
    parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
    gap(parent, 5);
    return row;
  }

  void lockNow() {
    SessionGrace.clear();
    lock(true);
  }

  private void putOnClipboard(String value) {
    try {
      clipboard.copy(value);
      Feedback.confirm(windowRoot);
      feedback.show("Copied. Clears in 30 seconds.", null, null);
    } catch (RuntimeException unavailable) {
      notice("Could not copy", "The clipboard is unavailable. Try again.");
    }
  }

  /** Copies without a message of its own, for a screen that is about to close. */
  void copyQuietly(String value) {
    try {
      clipboard.copy(value);
    } catch (RuntimeException unavailable) {
      // Filling the login matters more than copying its code.
    }
  }

  void copySecret(String value) {
    if (key == null || value.isEmpty()) return;
    if (Palette.preferences(this).getBoolean("copy_explained", false)) {
      putOnClipboard(value);
      return;
    }
    secureDialog(
        new AlertDialog.Builder(this)
            .setTitle("About copying")
            .setMessage(
                "Your keyboard and the app you paste into can read what you copy. Cairn marks it"
                    + " as sensitive and clears it after 30 seconds. You will only see this once.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton(
                "Copy",
                (d, w) -> {
                  if (key != null) {
                    Palette.preferences(this).edit().putBoolean("copy_explained", true).apply();
                    putOnClipboard(value);
                  }
                })
            .create());
  }

  void showEncryptedTransfer(byte[] encrypted, List<FileVault.Ref> refs, String name) {
    exportBytes = encrypted;
    exportRefs = refs;
    try {
      launchVaultActivity(
          new Intent(Intent.ACTION_CREATE_DOCUMENT)
              .setType("application/octet-stream")
              .addCategory(Intent.CATEGORY_OPENABLE)
              .putExtra(Intent.EXTRA_TITLE, name),
          SAVE_FILE);
    } catch (Exception e) {
      exportBytes = null;
      notice("File picker unavailable", "Try QR transfer instead.");
    }
  }

  /** A settings row with its current value, opening a short list of choices. */
  private void choiceRow(String label, String value, String title, String[] names, int selected, java.util.function.IntConsumer chosen) {
    actionRow(
        page,
        label,
        value,
        () ->
            secureDialog(
                new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setSingleChoiceItems(
                        names,
                        selected,
                        (dialog, which) -> {
                          dialog.dismiss();
                          Feedback.tick(windowRoot);
                          chosen.accept(which);
                        })
                    .setNegativeButton("Cancel", null)
                    .create()));
  }

  void showSecurity() {
    if (key == null) return;
    visit("security", "");
    startPage();
    scrollPage();
    appHeader(page, "Settings", "");
    sectionLabel(page, "SYNC");
    phoneSync.settingsRow(page);
    sectionLabel(page, "APPEARANCE");
    int mode = Palette.mode(this);
    choiceRow("Theme", MODE_NAMES[mode], "Theme", MODE_NAMES, mode, which -> {
      if (which == mode) return;
      Palette.preferences(this).edit().putString("theme", MODES[which]).apply();
      // Stay unlocked through the redraw when the person allows that at all.
      if (SessionGrace.seconds(this) > 0) SessionGrace.remember(this, key, salt);
      recreate();
    });
    boolean openManager = getPreferences(MODE_PRIVATE).getBoolean("open_password_manager", false);
    actionRow(
        page,
        "Open after unlock: " + (openManager ? "Password manager" : "Notes"),
        "Choose your starting screen",
        () ->
            secureDialog(
                new AlertDialog.Builder(this)
                    .setTitle("Open after unlock")
                    .setSingleChoiceItems(
                        new String[] {"Notes", "Password manager"},
                        openManager ? 1 : 0,
                        (dialog, which) -> {
                          getPreferences(MODE_PRIVATE)
                              .edit()
                              .putBoolean("open_password_manager", which == 1)
                              .apply();
                          dialog.dismiss();
                          showSecurity();
                        })
                    .setNegativeButton("Cancel", null)
                    .create()));
    boolean buzz = Feedback.vibrates(this);
    actionRow(page, "Vibration feedback: " + (buzz ? "On" : "Off"), "A short tap when you copy, save or scan", () -> {
      Palette.preferences(this).edit().putBoolean("haptics", !buzz).apply();
      Feedback.confirm(windowRoot);
      showSecurity();
    });
    sectionLabel(page, "SECURITY");
    boolean enabled = biometrics.enabled(salt);
    actionRow(
        page,
        enabled ? "Disable biometric unlock" : "Enable biometric unlock",
        enabled ? "On. Uses your fingerprint or face" : "Use an enrolled strong fingerprint or face",
        () -> {
          if (enabled) {
            biometrics.disable();
            showSecurity();
          } else if (!biometrics.available())
            notice(
                "Biometrics unavailable",
                "Android 11+, a strong enrolled biometric and hardware-backed key storage are"
                    + " required. Your master password still works.");
          else verifyMaster("Enable biometric unlock", this::enrollBiometrics);
        });
    String[] locks = new String[AUTO_LOCK.length];
    int current = 0;
    for (int i = 0; i < locks.length; i++) {
      locks[i] = duration(AUTO_LOCK[i]);
      if (AUTO_LOCK[i] == autoLock(this)) current = i;
    }
    choiceRow("Lock when idle", "After " + locks[current], "Lock when idle", locks, current, which -> {
      Palette.preferences(this).edit().putInt("auto_lock", AUTO_LOCK[which]).apply();
      armLock();
      showSecurity();
    });
    int grace = SessionGrace.seconds(this);
    String[] waits = new String[SessionGrace.CHOICES.length];
    int wait = 0;
    for (int i = 0; i < waits.length; i++) {
      int sec = SessionGrace.CHOICES[i];
      waits[i] = sec == 0 ? "Lock straight away" : sec + " seconds";
      if (sec == grace) wait = i;
    }
    choiceRow(
        "Lock when you leave",
        grace == 0 ? "Straight away" : "Reopens without a prompt for " + grace + " seconds",
        "Lock when you leave Cairn",
        waits,
        wait,
        which -> {
          SessionGrace.setSeconds(this, SessionGrace.CHOICES[which]);
          if (SessionGrace.CHOICES[which] > 0) SessionGrace.remember(this, key, salt);
          showSecurity();
        });
    actionRow(
        page,
        "Change master password",
        "Verify your current password first",
        () -> verifyMaster("Verify master password", this::askNewPassword));
    actionRow(page, "Passkeys", "Sign-in provider and encrypted backup", this::passkeys);
    sectionLabel(page, "YOUR DATA");
    actionRow(page, "Backup & transfer", "Save an encrypted copy or move to another phone", this::showTransfer);
    sectionLabel(page, "ABOUT CAIRN");
    actionRow(page, "Keyboard shortcuts", "Navigation, search and editing",
        () -> notice("Keyboard shortcuts",
            "Ctrl+1–5   Switch pages\nCtrl+L   Lock\nCtrl+B   Toggle vault sections\n"
            + "Ctrl+N   Add an item\nCtrl+F   Search the list\nCtrl+S   Save the open note\nCtrl+C   Copy selection"));
    actionRow(
        page,
        "Open-source licences",
        "Libraries and acknowledgements",
        () -> {
          try (InputStream in = getAssets().open("open_source_licenses.txt")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) b.write(buf, 0, n);
            ScrollView v = UiStyle.scrollArea(new ScrollView(this));
            TextView t = text(b.toString("UTF-8"), 13, INK);
            t.setPadding(dp(20), dp(12), dp(20), dp(12));
            v.addView(t);
            secureDialog(
                new AlertDialog.Builder(this)
                    .setTitle("Open-source licences")
                    .setView(v)
                    .setPositiveButton("Close", null)
                    .create());
          } catch (IOException e) {
            notice("Licences unavailable", "See THIRD_PARTY_NOTICES.md in the source repository.");
          }
        });
    gap(page, 14);
    try {
      page.addView(text("Version " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName, 14, MUTED));
    } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
      // The installed package normally supplies the version.
    }
    gap(page, 8);
    page.addView(
        text(
            "Everything is encrypted on this phone. There is no account and no server. Sync talks"
                + " only to devices you pair, over your own network, Bluetooth or a cable. Cairn"
                + " locks when you leave, when the screen turns off and when idle.",
            13,
            MUTED));
    gap(page, 10);
    page.addView(
        text(
            "There is no master-password reset, so keep a tested encrypted backup. This preview has"
                + " not had an independent security audit.",
            13,
            MUTED));
    gap(page, 18);
  }

  private boolean biometricEnabled() {
    try {
      return biometrics.available() && biometrics.enabled(VaultCrypto.salt(store.read()));
    } catch (Exception e) {
      return false;
    }
  }

  private void enrollBiometrics() {
    if (Build.VERSION.SDK_INT < 30) return;
    int ticket = generation;
    biometrics.authenticate(
        this,
        true,
        key,
        salt,
        new BiometricUnlock.Callback() {
          public void success(byte[] ignored) {
            if (active(ticket)) {
              showSecurity();
              notice(
                  "Biometric unlock enabled",
                  "Your master password is unchanged. This key works only on this phone.");
            }
          }

          public void error(String message) {
            if (active(ticket)) notice("Biometrics not enabled", message);
          }
        });
  }

  private void unlockWithBiometrics(boolean quiet) {
    if (busy || Build.VERSION.SDK_INT < 30) return;
    int ticket = generation;
    try {
      byte[] localSalt = VaultCrypto.salt(store.read());
      biometrics.authenticate(
          this,
          false,
          null,
          localSalt,
          new BiometricUnlock.Callback() {
            public void error(String message) {
              if (ticket == generation && resumed && !quiet)
                notice("Use your master password", message);
            }

            public void success(byte[] openedKey) {
              if (ticket != generation || !resumed || key != null) {
                Arrays.fill(openedKey, (byte) 0);
                return;
              }
              busy = true;
              worker.execute(
                  () -> {
                    List<Note> loaded = null;
                    byte[] plain = null;
                    try {
                      byte[] sealed = store.read();
                      if (!Arrays.equals(localSalt, VaultCrypto.salt(sealed)))
                        throw new IOException();
                      plain = VaultCrypto.decrypt(sealed, openedKey);
                      loaded = NoteCodec.decode(plain);
                    } catch (Exception ignored) {
                    } finally {
                      if (plain != null) Arrays.fill(plain, (byte) 0);
                    }
                    List<Note> items = loaded;
                    handler.post(
                        () -> {
                          if (ticket != generation || !resumed) {
                            Arrays.fill(openedKey, (byte) 0);
                            if (items != null) items.forEach(Note::clear);
                            return;
                          }
                          busy = false;
                          if (items == null) {
                            Arrays.fill(openedKey, (byte) 0);
                            biometrics.disable();
                            notice(
                                "Use your master password",
                                "The biometric key could not authenticate this vault.");
                            return;
                          }
                          key = openedKey;
                          salt = localSalt;
                          notes.clear();
                          notes.addAll(items);
                          SessionGrace.remember(MainActivity.this, key, salt);
                          afterUnlock();
                          armLock();
                        });
                  });
            }
          });
    } catch (Exception e) {
      if (!quiet) notice("Use your master password", "Biometric unlock is unavailable.");
    }
  }

  void verifyMaster(String reason, Runnable authorized) {
    if (key == null) return;
    LinearLayout panel = column();
    panel.setPadding(dp(24), 0, dp(24), 0);
    EditText password = input("Master password", true, 1024);
    password.setSingleLine(true);
    panel.addView(password);
    TextView status = text("", 13, RED);
    panel.addView(status);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle(reason)
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Continue", null)
            .create();
    secureDialog(dialog);
    boolean[] working = {false};
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (working[0] || SystemClock.elapsedRealtime() < retryAfter) return;
              working[0] = true;
              char[] pass = new char[password.length()];
              TextUtils.getChars(password.getText(), 0, pass.length, pass, 0);
              password.setText("");
              int ticket = generation;
              byte[] localSalt = salt.clone();
              status.setText("Checking password…");
              worker.execute(
                  () -> {
                    byte[] derived = null;
                    try {
                      derived = VaultCrypto.derive(pass, localSalt);
                    } catch (RuntimeException ignored) {
                    } finally {
                      Arrays.fill(pass, '\0');
                    }
                    byte[] candidate = derived;
                    handler.post(
                        () -> {
                          if (!active(ticket) || activeDialog != dialog) {
                            if (candidate != null) Arrays.fill(candidate, (byte) 0);
                            return;
                          }
                          working[0] = false;
                          boolean match =
                              candidate != null
                                  && java.security.MessageDigest.isEqual(key, candidate);
                          if (candidate != null) Arrays.fill(candidate, (byte) 0);
                          if (!match) {
                            failures++;
                            retryAfter =
                                SystemClock.elapsedRealtime()
                                    + Math.min(30000L, 1000L << Math.min(failures, 5));
                            status.setText("Incorrect password. Wait a moment and try again.");
                            return;
                          }
                          failures = 0;
                          retryAfter = 0;
                          dismissDialog();
                          authorized.run();
                        });
                  });
            });
  }

  private void askNewPassword() {
    LinearLayout panel = column();
    panel.setPadding(dp(24), 0, dp(24), 0);
    EditText first = input("New master password", true, 1024),
        second = input("Confirm new password", true, 1024);
    panel.addView(first);
    panel.addView(second);
    TextView status = text("Use 12+ characters. This also updates linked passkeys. Older backups keep their old password.", 13, MUTED);
    panel.addView(status);
    AlertDialog dialog =
        new AlertDialog.Builder(this)
            .setTitle("Change master password")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Change password", null)
            .create();
    secureDialog(dialog);
    boolean[] working = {false};
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              if (working[0]) return;
              char[] a = new char[first.length()], b = new char[second.length()];
              TextUtils.getChars(first.getText(), 0, a.length, a, 0);
              TextUtils.getChars(second.getText(), 0, b.length, b, 0);
              boolean valid = a.length >= 12 && Arrays.equals(a, b);
              Arrays.fill(b, '\0');
              if (!valid) {
                Arrays.fill(a, '\0');
                status.setText("Use 12+ characters and enter the same password twice.");
                return;
              }
              working[0] = true;
              first.setText("");
              second.setText("");
              status.setText("Changing password…");
              int ticket = generation;
              worker.execute(
                  () -> {
                    byte[] newSalt = VaultCrypto.randomSalt(), derived = null;
                    try {
                      derived = VaultCrypto.derive(a, newSalt);
                    } catch (RuntimeException ignored) {
                    } finally {
                      Arrays.fill(a, '\0');
                    }
                    byte[] newKey = derived;
                    handler.post(
                        () -> {
                          if (!active(ticket) || activeDialog != dialog) {
                            if (newKey != null) Arrays.fill(newKey, (byte) 0);
                            return;
                          }
                          byte[] plain = null;
                          try {
                            if (newKey == null) throw new IOException();
                            plain = NoteCodec.encode(notes);
                            MasterPasskeys.rotate(this, key, salt, newKey, newSalt,
                                VaultCrypto.encrypt(plain, newKey, newSalt));
                            phoneSync.rekey(newKey, newSalt);
                            Arrays.fill(key, (byte) 0);
                            key = newKey;
                            salt = newSalt;
                            biometrics.disable();
                            dismissDialog();
                            SessionGrace.clear();
                            lock(false);
                            notice(
                                "Password changed",
                                "Unlock with the new password. Older backups retain their original"
                                    + " password. Biometrics can be enabled again in Security.");
                          } catch (Exception e) {
                            if (newKey != null) Arrays.fill(newKey, (byte) 0);
                            working[0] = false;
                            status.setText("Could not save. The previous password remains in use.");
                          } finally {
                            if (plain != null) Arrays.fill(plain, (byte) 0);
                          }
                        });
                  });
            });
  }

  abstract static class SimpleWatcher implements TextWatcher {
    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

    public void onTextChanged(CharSequence s, int start, int before, int count) {}
  }

  static final class Mark extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    Mark(Context c) {
      super(c);
      setContentDescription("Cairn");
    }

    @Override
    protected void onDraw(Canvas c) {
      float u = getWidth() / 34f;
      paint.setColor(GREEN);
      c.drawRoundRect(0, 0, getWidth(), getHeight(), 10 * u, 10 * u, paint);
      paint.setColor(PAPER);
      c.drawRoundRect(7 * u, 23 * u, 27 * u, 27 * u, 2 * u, 2 * u, paint);
      c.drawRoundRect(10 * u, 16 * u, 24 * u, 21 * u, 2.5f * u, 2.5f * u, paint);
      c.drawOval(14 * u, 7 * u, 21 * u, 14 * u, paint);
    }
  }
}
