package app.cairn.notes;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.lang.reflect.Field;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.annotation.GraphicsMode.Mode;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(shadows = HostAtomicFile.class, sdk = 35, qualifiers = "w393dp-h852dp-xxhdpi")
@GraphicsMode(Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public class SecurityLifecycleTest {
  private ActivityController<MainActivity> controller;
  private MainActivity activity;

  @Before
  public void setup() throws Exception {
    Context app = RuntimeEnvironment.getApplication();
    // Android grants this normal manifest permission at install; model that grant in Robolectric.
    Shadows.shadowOf(RuntimeEnvironment.getApplication())
        .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS);
    SessionGrace.setSeconds(RuntimeEnvironment.getApplication(), 0);
    for (File f : Objects.requireNonNull(app.getNoBackupFilesDir().listFiles())) f.delete();
    byte[] salt = VaultCrypto.randomSalt();
    char[] pw = "testing password with several words".toCharArray();
    byte[] key = VaultCrypto.derive(pw, salt);
    Note note = new Note();
    note.title = "Secret title";
    note.body = "Hidden body";
    byte[] plain = NoteCodec.encode(List.of(note));
    new VaultStore(app).write(VaultCrypto.encrypt(plain, key, salt));
    Arrays.fill(key, (byte) 0);
    Arrays.fill(plain, (byte) 0);
    Arrays.fill(pw, '\0');
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    activity = controller.get();
  }

  @After
  public void teardown() {
    SessionGrace.clear();
    if (controller != null) controller.pause().stop().destroy();
  }

  private View root() {
    return activity.findViewById(android.R.id.content);
  }

  private List<View> descendants(View view) {
    List<View> out = new ArrayList<>();
    out.add(view);
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) out.addAll(descendants(group.getChildAt(i)));
    }
    return out;
  }

  private void click(String text) {
    View button =
        descendants(root()).stream()
            .filter(v -> v instanceof Button && ((Button) v).getText().toString().equals(text))
            .findFirst()
            .orElseThrow();
    button.performClick();
  }

  private boolean visible(String text) {
    return descendants(root()).stream()
        .anyMatch(v -> v instanceof TextView && ((TextView) v).getText().toString().contains(text));
  }

  private byte[] sessionKey() throws Exception {
    Field f = MainActivity.class.getDeclaredField("key");
    f.setAccessible(true);
    return (byte[]) f.get(activity);
  }

  private void unlock() throws Exception {
    EditText password =
        (EditText)
            descendants(root()).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    password.setText("testing password with several words");
    click("Unlock notebook");
    long deadline = System.currentTimeMillis() + 15000;
    while (sessionKey() == null && System.currentTimeMillis() < deadline) {
      Thread.sleep(30);
      ShadowLooper.idleMainLooper();
    }
    assertNotNull("Unlock completed", sessionKey());
    assertTrue(visible("Secret title"));
  }

  private void capture(String name) throws Exception {
    View view = activity.getWindow().getDecorView();
    view.measure(
        View.MeasureSpec.makeMeasureSpec(1179, View.MeasureSpec.EXACTLY),
        View.MeasureSpec.makeMeasureSpec(2556, View.MeasureSpec.EXACTLY));
    view.layout(0, 0, 1179, 2556);
    Bitmap bitmap = Bitmap.createBitmap(1179, 2556, Bitmap.Config.ARGB_8888);
    view.draw(new Canvas(bitmap));
    File dir = new File("build/qa");
    dir.mkdirs();
    try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png"))) {
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
    bitmap.recycle();
  }

  @Test
  public void topActivityLossLocksNotebook() throws Exception {
    unlock();
    byte[] held = sessionKey();
    activity.onTopResumedActivityChanged(false);
    assertNull(sessionKey());
    assertArrayEquals(new byte[32], held);
    assertFalse(visible("Secret title"));
  }

  @Test
  public void onlyLocalSyncNetworkingAndSecureWindow() throws Exception {
    // Optional classic Bluetooth connects only to system-paired devices; no radio scanning.
    String[] requested =
        activity
            .getPackageManager()
            .getPackageInfo(activity.getPackageName(), PackageManager.GET_PERMISSIONS)
            .requestedPermissions;
    java.util.List<String> declared = java.util.Arrays.asList(requested);
    assertTrue(declared.contains(Manifest.permission.INTERNET));
    assertTrue(declared.contains(Manifest.permission.BLUETOOTH_CONNECT));
    for (String p : declared)
      assertFalse(
          p,
          p.matches(
              ".*(LOCATION|BLUETOOTH_SCAN|BLUETOOTH_ADVERTISE|BLUETOOTH_ADMIN|WIFI_STATE|NETWORK_STATE|NEARBY).*"));
    assertTrue(
        (activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE) != 0);
  }

  @Test
  public void pausingClearsKeyAndPlaintextViews() throws Exception {
    unlock();
    capture("notes");
    byte[] oldKey = sessionKey();
    controller.pause();
    assertNull(sessionKey());
    assertArrayEquals(new byte[32], oldKey);
    assertFalse(visible("Secret title"));
    assertFalse(visible("Hidden body"));
    assertTrue(visible("NOTEBOOK LOCKED"));
    capture("locked");
    controller.resume();
  }

  @Test
  public void inactivityLocksNotebook() throws Exception {
    unlock();
    byte[] oldKey = sessionKey();
    ShadowLooper.idleMainLooper(61, java.util.concurrent.TimeUnit.SECONDS);
    assertNull(sessionKey());
    assertArrayEquals(new byte[32], oldKey);
    assertFalse(visible("Secret title"));
  }

  @Test
  public void passwordWidgetIsClearedOnBackground() {
    EditText password =
        (EditText)
            descendants(root()).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    password.setText("should disappear");
    controller.pause();
    assertEquals("", password.getText().toString());
    controller.resume();
  }

  @Test
  public void editorFlushesBeforeBackgroundLock() throws Exception {
    unlock();
    descendants(root()).stream()
        .filter(
            v ->
                v instanceof TextView && ((TextView) v).getText().toString().equals("Secret title"))
        .findFirst()
        .orElseThrow()
        .getParent();
    View titleView =
        descendants(root()).stream()
            .filter(
                v ->
                    v instanceof TextView
                        && ((TextView) v).getText().toString().equals("Secret title"))
            .findFirst()
            .orElseThrow();
    ((View) titleView.getParent()).performClick();
    List<EditText> edits = new ArrayList<>();
    for (View v : descendants(root())) if (v instanceof EditText) edits.add((EditText) v);
    assertEquals(2, edits.size());
    capture("editor");
    edits.get(1).setText("Saved before leaving");
    controller.pause();
    byte[] sealed = new VaultStore(activity).read();
    byte[] derived =
        VaultCrypto.derive(
            "testing password with several words".toCharArray(), VaultCrypto.salt(sealed));
    byte[] plain = VaultCrypto.decrypt(sealed, derived);
    assertEquals("Saved before leaving", NoteCodec.decode(plain).get(0).body);
    assertEquals("", edits.get(1).getText().toString());
    Arrays.fill(plain, (byte) 0);
    Arrays.fill(derived, (byte) 0);
    controller.resume();
  }

  @Test
  public void rejectedWritesLeavePreviousCiphertextReadable() throws Exception {
    VaultStore store = new VaultStore(activity);
    byte[] before = store.read();
    try {
      store.write(new byte[80]);
      fail("Accepted bad format");
    } catch (IOException expected) {
    }
    assertArrayEquals(before, store.read());
  }

  private void freshInstall() {
    controller.pause().stop().destroy();
    for (File f :
        Objects.requireNonNull(
            RuntimeEnvironment.getApplication().getNoBackupFilesDir().listFiles())) f.delete();
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    activity = controller.get();
  }

  @Test
  public void importedNotebookIsWrittenOnlyAfterAuthentication() throws Exception {
    byte[] encrypted = new VaultStore(activity).read();
    freshInstall();
    capture("welcome");
    File imported = File.createTempFile("cairn-test", ".cairn");
    try {
      try (FileOutputStream out = new FileOutputStream(imported)) {
        out.write(encrypted);
      }
      activity.onActivityResult(
          11, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(imported)));
      assertFalse(new VaultStore(activity).exists());
      long deadline = System.currentTimeMillis() + 15000;
      while (!visible("RESTORE NOTEBOOK") && System.currentTimeMillis() < deadline) {
        Thread.sleep(20);
        ShadowLooper.idleMainLooper();
      }
      assertFalse("nothing is stored before the password", new VaultStore(activity).exists());
      unlock();
      assertArrayEquals(encrypted, new VaultStore(activity).read());
    } finally {
      imported.delete();
    }
  }

  @Test
  public void transferCannotReplaceAnExistingNotebook() throws Exception {
    byte[] before = new VaultStore(activity).read();
    File other = File.createTempFile("cairn-hostile", ".cairn");
    try {
      try (FileOutputStream out = new FileOutputStream(other)) {
        out.write(new byte[128]);
      }
      activity.onActivityResult(11, Activity.RESULT_OK, new Intent().setData(Uri.fromFile(other)));
      assertArrayEquals(before, new VaultStore(activity).read());
    } finally {
      other.delete();
    }
  }

  @Test
  public void transferPageExplainsPasswordRequirement() throws Exception {
    unlock();
    activity.showTransfer();
    assertTrue(visible("current master password"));
    capture("transfer");
  }
}
