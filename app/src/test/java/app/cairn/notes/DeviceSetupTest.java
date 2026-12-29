package app.cairn.notes;

import static org.junit.Assert.*;

import android.Manifest;
import android.content.Context;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.util.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.ShadowLooper;

@RunWith(RobolectricTestRunner.class)
@Config(shadows = HostAtomicFile.class, sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class DeviceSetupTest {
  ActivityController<MainActivity> controller;
  MainActivity activity;

  @Before
  public void setup() {
    Context context = RuntimeEnvironment.getApplication();
    Shadows.shadowOf(RuntimeEnvironment.getApplication())
        .grantPermissions(Manifest.permission.HIDE_OVERLAY_WINDOWS);
    SessionGrace.setSeconds(context, 0);
    for (File f : Objects.requireNonNull(context.getNoBackupFilesDir().listFiles())) f.delete();
    controller = Robolectric.buildActivity(MainActivity.class).setup();
    activity = controller.get();
  }

  @After
  public void cleanup() {
    SessionGrace.clear();
    controller.pause().stop().destroy();
  }

  List<View> views(View v) {
    List<View> out = new ArrayList<>();
    out.add(v);
    if (v instanceof ViewGroup) {
      ViewGroup g = (ViewGroup) v;
      for (int i = 0; i < g.getChildCount(); i++) out.addAll(views(g.getChildAt(i)));
    }
    return out;
  }

  boolean visible(String text) {
    return views(activity.windowRoot).stream()
        .anyMatch(v -> v instanceof TextView && ((TextView) v).getText().toString().equals(text));
  }

  void click(String label) {
    ((Button)
            views(activity.windowRoot).stream()
                .filter(v -> v instanceof Button && ((Button) v).getText().toString().equals(label))
                .findFirst()
                .orElseThrow())
        .performClick();
  }

  byte[] file() throws Exception {
    byte[] salt = VaultCrypto.randomSalt(),
        key = VaultCrypto.derive(SetupTransferTest.PASSWORD.toCharArray(), salt);
    Note n = new Note();
    n.title = "From existing device";
    try {
      return VaultCrypto.encrypt(NoteCodec.encode(List.of(n)), key, salt);
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  @Test
  public void firstRunOffersJoiningWithoutCreatingASeparateVault() {
    assertTrue(visible("Use an existing vault"));
    assertTrue(visible("Create a new vault"));
    assertFalse(views(activity.windowRoot).stream().anyMatch(v -> v instanceof EditText));
    assertFalse(new VaultStore(activity).exists());
  }

  @Test
  public void creationShowsRequirementBeforeEntryAndSupportsImeNavigation() {
    click("Create a new vault");
    assertTrue(views(activity.windowRoot).stream().anyMatch(v -> v instanceof TextView
        && ((TextView)v).getText().toString().contains("at least 12 characters")));
    List<View> inputs = views(activity.windowRoot).stream().filter(v -> v instanceof EditText).toList();
    ((EditText)inputs.get(0)).onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_NEXT);
    assertTrue(inputs.get(1).hasFocus());
    ((EditText)inputs.get(1)).onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
    assertTrue(visible("Use at least 12 characters. Several random words work well."));
    assertFalse(new VaultStore(activity).exists());
  }

  @Test
  public void cancelWhileOpeningCannotInstallTheReceivedVaultLater() throws Exception {
    SyncState identity = SyncState.generate("New phone");
    activity.acceptDeviceSetup(file(), identity);
    EditText password =
        (EditText)
            views(activity.windowRoot).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    password.setText(SetupTransferTest.PASSWORD);
    click("Unlock notebook");
    click("Cancel restore");
    java.lang.reflect.Field worker = MainActivity.class.getDeclaredField("worker");
    worker.setAccessible(true);
    ((java.util.concurrent.ExecutorService) worker.get(activity))
        .submit(() -> {})
        .get(15, java.util.concurrent.TimeUnit.SECONDS);
    ShadowLooper.idleMainLooper();
    assertFalse(new VaultStore(activity).exists());
    assertFalse(activity.isUnlocked());
    assertTrue(visible("Use an existing vault"));
    assertArrayEquals(new byte[32], identity.secret);
  }

  @Test
  public void receivedVaultUsesExistingPasswordAndInstallsFreshPairing() throws Exception {
    byte[] sealed = file();
    SyncState state = SyncState.generate("New phone");
    SyncState.Peer peer = new SyncState.Peer();
    peer.key = NoiseXX.publicKey(NoiseXX.generatePrivate());
    peer.name = "PC";
    state.peers.add(peer);
    byte[] identity = state.publicKey.clone();
    activity.acceptDeviceSetup(sealed, state);
    assertFalse(new VaultStore(activity).exists());
    assertFalse(visible("Create notebook"));
    assertTrue(visible("Unlock notebook"));
    EditText password =
        (EditText)
            views(activity.windowRoot).stream()
                .filter(v -> v instanceof EditText)
                .findFirst()
                .orElseThrow();
    password.setText(SetupTransferTest.PASSWORD);
    click("Unlock notebook");
    long until = System.currentTimeMillis() + 15000;
    while (!activity.isUnlocked() && System.currentTimeMillis() < until) {
      Thread.sleep(25);
      ShadowLooper.idleMainLooper();
    }
    assertTrue(activity.isUnlocked());
    assertEquals("From existing device", activity.notes.get(0).title);
    assertArrayEquals(sealed, new VaultStore(activity).read());
    byte[] sync = new VaultStore(activity, "sync.cairn").read();
    SyncState saved = SyncState.decode(VaultCrypto.decrypt(sync, activity.vaultKey()));
    assertArrayEquals(identity, saved.publicKey);
    assertEquals(1, saved.peers.size());
    assertEquals(1, saved.peers.get(0).base.size());
    SyncMerge.Plan deletion =
        SyncMerge.plan(
            saved.peers.get(0).base,
            new TreeMap<>(),
            saved.peers.get(0).base,
            Collections.emptySet());
    assertEquals(1, deletion.deleteLocal.size());
    assertTrue(deletion.push.isEmpty());
    saved.wipe();
  }

  @Test
  public void setupCannotOverwriteAnExistingVault() throws Exception {
    byte[] original = file();
    new VaultStore(activity).write(original);
    SyncState incoming = SyncState.generate("Incoming");
    activity.acceptDeviceSetup(file(), incoming);
    assertArrayEquals(original, new VaultStore(activity).read());
    assertArrayEquals(new byte[32], incoming.secret);
  }
}
