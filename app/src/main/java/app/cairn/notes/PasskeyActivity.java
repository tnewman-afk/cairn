package app.cairn.notes;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import androidx.credentials.*;
import androidx.credentials.provider.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** A new verification for every operation, independent of notebook unlock and grace periods. */
public final class PasskeyActivity extends Activity {
  private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
  private static final int BACKUP = 12, RESTORE = 13;
  private final Handler clock = new Handler(Looper.getMainLooper());
  private final List<EditText> secrets = new ArrayList<>();
  private LinearLayout page;
  private VaultStore file;
  private WebAuthn request;
  private CallingAppInfo caller;
  private byte[] supplied;
  private volatile int epoch;
  private boolean refresh, returnedFromSettings, settingsUnavailable, onHome;
  private int ink, muted, green, paper;

  @Override protected void onCreate(Bundle state) {
    super.onCreate(null);
    setResult(RESULT_CANCELED);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    if (Build.VERSION.SDK_INT >= 31) getWindow().setHideOverlayWindows(true);
    file = new VaultStore(this,Passkeys.FILE);
    boolean night = (getResources().getConfiguration().uiMode & 48) == 32;
    ink = night ? 0xffeef5ed : 0xff182e26;
    muted = night ? 0xffb5c9bd : 0xff465c52;
    green = night ? 0xff9bdbb6 : 0xff215b42;
    paper = night ? 0xff13241d : 0xfff6f5ef;
    getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(paper));
    if (Build.VERSION.SDK_INT >= 30) {
      int bars = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
          | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
      WindowInsetsController controller = getWindow().getDecorView().getWindowInsetsController();
      if (controller!=null) controller.setSystemBarsAppearance(night ? 0 : bars,bars);
    }
    try {
      String action = getIntent().getAction();
      if (action == null) { home(); return; }
      if (Build.VERSION.SDK_INT < 34) throw new IllegalArgumentException();
      if ("app.cairn.CREATE".equals(action)) {
        var r = PendingIntentHandler.retrieveProviderCreateCredentialRequest(getIntent());
        var key = (CreatePublicKeyCredentialRequest)r.getCallingRequest();
        ProviderSetup.chosen();
        caller = r.getCallingAppInfo();
        supplied = key.getClientDataHash();
        request = new WebAuthn(true,key.getRequestJson());
      } else if ("app.cairn.GET".equals(action)) {
        var r = PendingIntentHandler.retrieveProviderGetCredentialRequest(getIntent());
        caller = r.getCallingAppInfo();
        Passkeys.require(r.getCredentialOptions().size()==1);
        var key = (GetPublicKeyCredentialOption)r.getCredentialOptions().get(0);
        supplied = key.getClientDataHash();
        request = new WebAuthn(false,key.getRequestJson());
      } else throw new IllegalArgumentException();
      start("Check request");
      text(request.rp,22,green);
      text("Requested by "+caller.getPackageName()+". Cairn checks the app or browser before you enter your master password. For apps this contacts the site over HTTPS.",16,muted);
      button("Verify request",() -> work("Checking the site and caller…", () -> {
        String origin = PasskeyCaller.verify(this,caller,request.rp,supplied);
        request.bind(origin,supplied);
        return () -> unlock(0,null,origin);
      }, "Cairn could not verify this site and app. Check your connection or use a supported browser."));
      cancel();
    } catch (Exception invalid) { error("This passkey request is unsupported or incomplete."); }
  }

  private int dp(int v) { return Math.round(v*getResources().getDisplayMetrics().density); }

  private void start(String title) {
    busy=false;
    onHome=false;
    clear();
    ScrollView scroll = new ScrollView(this);
    scroll.setFilterTouchesWhenObscured(true);
    scroll.setFitsSystemWindows(true);
    scroll.setBackgroundColor(paper);
    page = new LinearLayout(this);
    page.setOrientation(LinearLayout.VERTICAL);
    int edge = Math.max(dp(22),(getResources().getDisplayMetrics().widthPixels-dp(520))/2);
    page.setPadding(edge,dp(12),edge,dp(36));
    scroll.addView(page);
    setContentView(scroll);
    text("CAIRN    /    PASSKEYS",12,green).setLetterSpacing(.10f);
    TextView heading = text(title,30,ink);
    if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
    setTitle(title);
    clock.removeCallbacksAndMessages(null);
    clock.postDelayed(this::finish,120000);
  }

  private TextView text(String body, int size, int color) {
    TextView v = new TextView(this);
    v.setText(body);
    v.setTextSize(size);
    v.setTextColor(color);
    v.setLineSpacing(0,1.1f);
    if (size>=20 || size==12) v.setTypeface(Typeface.DEFAULT_BOLD);
    v.setPadding(0,dp(size==21 ? 18 : 5),0,dp(9));
    page.addView(v);
    return v;
  }

  private void button(String label, Runnable task) {
    Button b = new Button(this);
    b.setAllCaps(false);
    b.setText(label);
    b.setTextSize(16);
    boolean alt = label.equals("Cancel") || label.equals("Done");
    b.setTextColor(alt ? green : paper);
    b.setMinHeight(dp(52));
    b.setPadding(dp(12),dp(10),dp(12),dp(10));
    b.setFilterTouchesWhenObscured(true);
    GradientDrawable background = new GradientDrawable();
    background.setCornerRadius(dp(16));
    background.setColor(alt ? paper : green);
    b.setBackground(new android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x66949d97),background,null));
    b.setOnFocusChangeListener((view,focus) -> background.setStroke(focus ? dp(3) : 0,0xffcc852b));
    b.setOnClickListener(v -> { if (hasWindowFocus()) task.run(); });
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1,-2);
    lp.topMargin = dp(10);
    page.addView(b,lp);
  }

  private EditText password(String hint) {
    text(hint,15,ink);
    EditText field = new EditText(this);
    field.setContentDescription(hint);
    field.setMinHeight(dp(50));
    field.setTextColor(ink);
    field.setSingleLine();
    field.setSaveEnabled(false);
    field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
    field.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
    field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(1024)});
    field.setFilterTouchesWhenObscured(true);
    secrets.add(field);
    page.addView(field);
    return field;
  }

  private static char[] value(EditText box) {
    if (box==null) return new char[0];
    char[] out = new char[box.length()];
    box.getText().getChars(0,out.length,out,0);
    return out;
  }

  private void clear() {
    for (EditText box : secrets) box.getText().clear();
    secrets.clear();
  }

  private void cancel() { button("Cancel",this::finish); }

  private void home() {
    start("Passkeys");
    onHome = true;
    if (Build.VERSION.SDK_INT >= 34) {
      providerStatus();
    } else text("Using passkeys requires Android 14 or newer. You can move encrypted backups here.",16,muted);
    text("Move to another device",21,ink);
    text("Your master password protects passkeys. Save a separate encrypted backup to move them. Notebook backups, CSV and sync exclude passkeys.",16,muted);
    if (file.exists()) {
      button("Review passkeys",() -> unlock(1,null,null));
      button("Back up passkeys",() -> pick(BACKUP));
    }
    button("Restore from backup",() -> pick(RESTORE));
    text("Using a PC?",21,ink);
    text("Choose another device at the PC sign-in prompt. Scan its QR with your phone camera, with Bluetooth on nearby. This needs phone support for cross-device sign-in.",15,muted);
    button("Done",this::finish);
  }

  @androidx.annotation.RequiresApi(34)
  private void providerStatus() {
    var keys = ProviderSetup.passkeys(this);
    var fill = ProviderSetup.autofill(this);
    text("Passkey service   ·   " + keys.label, 21, ink);
    text("Password autofill   ·   " + fill.label, 16, muted);
    text(ProviderSetup.advice(keys, fill, returnedFromSettings), 16, ink);
    if (keys != ProviderSetup.State.ON && ("xiaomi".equalsIgnoreCase(Build.MANUFACTURER)
        || "redmi".equalsIgnoreCase(Build.BRAND) || "poco".equalsIgnoreCase(Build.BRAND))) {
      text("On HyperOS, search Settings for 通行密钥 (passkeys) or 智能密码管理. If Cairn isn’t offered, encrypted backups still work.", 15, muted);
    }
    if (settingsUnavailable) {
      text("This phone didn’t open Android’s provider screen. Search Settings for Passwords and accounts.", 15, muted);
    } else if (keys == ProviderSetup.State.OFF && !returnedFromSettings) {
      button("Open provider settings", this::settings);
    }
    if (keys != ProviderSetup.State.ON && (returnedFromSettings || settingsUnavailable
        || keys == ProviderSetup.State.UNKNOWN)) {
      button("Check again", this::home);
      if (keys == ProviderSetup.State.OFF && !settingsUnavailable)
        button("Open provider settings", this::settings);
    }

    ProviderSetup.Stage stage = ProviderSetup.probe.stage(SystemClock.elapsedRealtime());
    if (stage == ProviderSetup.Stage.IDLE) {
      button("Check browser handoff", () -> {
        ProviderSetup.probe.begin(SystemClock.elapsedRealtime());
        home();
      });
      return;
    }
    String message = switch (stage) {
      case WAITING -> "For two minutes, Cairn checks for a create request. Switch to your browser, try creating a test passkey, cancel the prompt and return here. No account or site details are recorded.";
      case MISSED -> "No create request reached Cairn in two minutes. Check your phone’s provider options or try another browser.";
      case OFFERED -> "Android asked Cairn to save a passkey. Cairn replied, but its save screen hasn’t opened. Check the picker for other providers.";
      case CHOSEN -> "Cairn’s save screen was requested. This confirms the handoff only. You can cancel without saving.";
      default -> "";
    };
    TextView info = text(message, 16, green);
    info.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    button(stage == ProviderSetup.Stage.WAITING ? "Stop check" : "Dismiss result", () -> {
      ProviderSetup.probe.stop();
      home();
    });
    // Keep the non-secret diagnostic page visible through the two-minute check.
    clock.removeCallbacksAndMessages(null);
    clock.postDelayed(this::finish, 245000);
    pollHandoff(stage);
  }

  @androidx.annotation.RequiresApi(34)
  private void pollHandoff(ProviderSetup.Stage previous) {
    clock.postDelayed(() -> {
      if (!onHome || isFinishing() || isDestroyed() || !hasWindowFocus()) return;
      if (previous != ProviderSetup.probe.stage(SystemClock.elapsedRealtime())) home();
      else pollHandoff(previous);
    }, 1000);
  }

  @androidx.annotation.RequiresApi(34)
  private void settings() {
    if (ProviderSetup.passkeys(this) != ProviderSetup.State.OFF) {
      home();
      return;
    }
    try {
      startActivityForResult(ProviderSetup.settings(this), 14);
    } catch (RuntimeException unavailable) {
      settingsUnavailable = true;
      home();
    }
  }

  private void pick(int op) {
    Intent picker = new Intent(op==BACKUP ? Intent.ACTION_CREATE_DOCUMENT : Intent.ACTION_OPEN_DOCUMENT);
    picker.addCategory(Intent.CATEGORY_OPENABLE).setType(op==BACKUP ? "application/octet-stream" : "*/*");
    if (op==BACKUP) picker.putExtra(Intent.EXTRA_TITLE,"Cairn-passkeys.cairnkeys");
    try { startActivityForResult(picker,op); }
    catch (RuntimeException unavailable) { error("No system file picker is available."); }
  }

  @Override protected void onActivityResult(int op, int result, Intent data) {
    super.onActivityResult(op,result,data);
    if (op == 14) {
      // An OEM may return OK for autofill alone. Always re-read both framework services.
      returnedFromSettings = true;
      refresh = false;
      home();
      return;
    }
    if (result!=RESULT_OK || data==null || data.getData()==null) return;
    if (!"content".equals(data.getData().getScheme())) { error("Choose a document from Files."); return; }
    refresh=false;
    unlock(op,data.getData(),null);
  }

  private void unlock(int op, Uri uri, String origin) {
    unlock(op, uri, origin, false);
  }

  private void unlock(int op, Uri uri, String origin, boolean migrate) {
    if (!new VaultStore(this).exists()) {
      error("Create or restore your Cairn notebook first, then use its master password here.");
      return;
    }
    boolean fresh = !file.exists();
    if (fresh && op==0 && !request.create) { error("Restore your passkeys in Cairn first."); return; }
    start(op==0 ? (request.create ? "Save passkey" : "Sign in") :
        op==BACKUP ? "Encrypted backup" : op==RESTORE ? "Restore passkeys" : "Review passkeys");
    if (op==0) {
      text(request.rp,22,green);
      text(supplied==null ? caller.getPackageName() : origin,15,muted);
      if (request.create) text(request.account,18,ink);
    }
    if (op==RESTORE) text("Adds missing passkeys. Existing accounts are kept. Only open a backup you trust.",16,muted);
    EditText local = password("Master password");
    if (migrate) text("Enter your previous passkey passphrase once to link existing passkeys to your master password.",16,muted);
    EditText old = migrate ? password("Previous passkey passphrase") : null;
    EditText source = op==RESTORE ? password("Backup password (if different)") : null;
    TextView warning = text("",15,ink);
    button(op==0 ? (request.create ? "Save to Cairn" : "Choose account") :
        op==BACKUP ? "Write backup" : op==RESTORE ? "Merge passkeys" : "Unlock", () -> {
      if (local.length() == 0 || (old != null && old.length() == 0)) {
        warning.setText(migrate ? "Enter both passwords." : "Enter your master password.");
        return;
      }
      char[] password = value(local), previous = value(old);
      char[] from = value(source);
      int session = epoch;
      work("Opening encrypted passkeys…", () -> {
        try {
          if (session != epoch) throw new IOException();
          try (MasterPasskeys opened = MasterPasskeys.open(this, password, previous)) {
            Passkeys keys = opened.keys;
            byte[] before = opened.snapshot();
            Passkeys.require(session==epoch);
            if (op==RESTORE) {
              int added;
              try (InputStream input = getContentResolver().openInputStream(uri);
                   Passkeys backup = Passkeys.open(VaultStore.readBounded(input),from.length==0 ? password : from)) {
                added = keys.merge(backup);
              }
              Passkeys.require(session==epoch);
              opened.save();
              return () -> message("Restore complete",added+" passkeys added. Duplicate keys were kept once.");
            }
            if (op==BACKUP) {
              Passkeys.require(session==epoch);
              byte[] backup = keys.seal(password);
              Passkeys.require(session==epoch);
              try (OutputStream out = getContentResolver().openOutputStream(uri,"wt")) {
                out.write(backup);
                out.flush();
              }
              try (InputStream in = getContentResolver().openInputStream(uri)) {
                Passkeys.require(Arrays.equals(backup,VaultStore.readBounded(in)));
              }
              for (var key : keys.entries) key.backed=true;
              opened.save();
              return () -> message("Backup verified","Restore with the master password you used when making this backup.");
            }
            if (op==0 && request.create) {
              String json = request.register(keys);
              Passkeys.require(session==epoch);
              opened.save();
              return () -> complete(json);
            }
            List<String> accounts = new ArrayList<>();
            List<byte[]> ids = new ArrayList<>();
            for (var key : keys.entries) {
              if (op!=0 || request.matches(key)) {
                accounts.add(key.rp+"\n"+key.label);
                ids.add(key.id);
              }
            }
            if (op==1) return () -> review(accounts);
            if (ids.isEmpty()) return () -> error("No matching passkey here. Try another device or restore a backup.");
            // Hand off only the list and a short-lived decryption key. Never keep the password.
            return new Choice(accounts,ids,before,opened.choiceKey());
          } catch (MasterPasskeys.Legacy previousNeeded) {
            return () -> {
              unlock(op,uri,origin,true);
              if (migrate) android.widget.Toast.makeText(this,"Check the previous passkey passphrase.",android.widget.Toast.LENGTH_LONG).show();
            };
          } catch (MasterPasskeys.WrongMaster wrong) {
            return () -> error("Couldn’t unlock the notebook. Check your Cairn master password.");
          }
        } finally {
          Arrays.fill(password,'\0');
          Arrays.fill(previous,'\0');
          Arrays.fill(from,'\0');
        }
      }, "Check the backup password and file. An unsupported, conflicting or duplicate registration cannot be saved.");
    });
    cancel();
  }

  private boolean busy;
  private Choice choice;
  private final class Choice implements Runnable {
    final List<String> names;
    final List<byte[]> ids;
    final byte[] snapshot, key;
    Choice(List<String> names,List<byte[]> ids,byte[] snapshot,byte[] key) {
      this.names=names; this.ids=ids; this.snapshot=snapshot; this.key=key;
    }
    void wipe() { Arrays.fill(key,(byte)0); }
    @Override public void run() {
      start("Choose an account");
      choice = this;
      text("Sign in to "+request.rp,18,ink);
      for (int i=0; i<names.size(); i++) {
        byte[] id = ids.get(i);
        button(names.get(i),() -> {
          byte[] token = key.clone();
          wipe();
          choice = null;
          work("Signing in…",() -> {
            try {
              Passkeys.require(Arrays.equals(snapshot,file.read()));
              Passkeys.require(Arrays.equals(VaultCrypto.salt(snapshot),
                  VaultCrypto.salt(new VaultStore(PasskeyActivity.this).read())));
              byte[] plain = VaultCrypto.decrypt(snapshot,token);
              try (Passkeys keys = Passkeys.decode(plain)) {
                for (var entry : keys.entries) if (Arrays.equals(id,entry.id)) {
                  String json = request.assertWith(entry);
                  return () -> complete(json);
                }
                throw new IOException();
              } finally { Arrays.fill(plain,(byte)0); }
            } finally { Arrays.fill(token,(byte)0); }
          },"The passkey changed. Try signing in again.");
        });
      }
      cancel();
    }
  }

  private void review(List<String> accounts) {
    start("Your passkeys");
    busy=true;
    text(accounts.size()+" saved on this device",16,muted);
    for (String label : accounts) text(label,17,ink);
    button("Done",this::home);
  }

  private void complete(String json) {
    Intent result = new Intent();
    if (request.create)
      PendingIntentHandler.setCreateCredentialResponse(result,new CreatePublicKeyCredentialResponse(json));
    else PendingIntentHandler.setGetCredentialResponse(result,
        new GetCredentialResponse(new PublicKeyCredential(json)));
    setResult(RESULT_OK,result);
    finish();
  }

  private void message(String title,String reason) {
    start(title);
    text(reason,17,muted);
    button("Done",this::finish);
  }

  private void error(String reason) { message("Couldn’t continue",reason); }

  private void work(String status,Callable<Runnable> job,String failure) {
    int session = epoch;
    start(status);
    busy=true;
    page.addView(new ProgressBar(this));
    cancel();
    WORK.execute(() -> {
      try {
        Runnable result = job.call();
        runOnUiThread(() -> {
          if (session==epoch && !isFinishing() && !isDestroyed()) result.run();
          else if (result instanceof Choice stale) stale.wipe();
        });
      } catch (Exception invalid) {
        runOnUiThread(() -> { if (session==epoch && !isFinishing()) error(failure); });
      }
    });
  }

  @Override protected void onResume() {
    super.onResume();
    if (refresh) { refresh = false; home(); }
  }

  @Override public void finish() {
    expire();
    super.finish();
  }

  @Override protected void onStop() {
    super.onStop();
    if (request!=null || !secrets.isEmpty() || choice!=null || busy) finish();
    else refresh = true;
    expire();
  }

  private void expire() {
    ++epoch;
    clock.removeCallbacksAndMessages(null);
    clear();
    if (choice!=null) choice.wipe();
    choice = null;
  }

  @Override protected void onDestroy() { expire(); super.onDestroy(); }
}
