package app.cairn.notes;

import android.app.AlertDialog;
import android.os.*;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Wi-Fi sync on the phone: the vault side of {@link SyncClient.Host}, discovery, and the Sync with
 * computer page. Runs only while the vault is unlocked; locking closes every connection and wipes
 * the sync keys from memory.
 */
final class PhoneSync implements SyncClient.Host, SyncManager.Listener {
  private final MainActivity h;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final VaultStore store;
  private SyncManager manager;
  private SyncDiscovery discovery;
  private SyncClient pairingClient;
  private boolean applying, onPage;

  PhoneSync(MainActivity h) {
    this.h = h;
    store = new VaultStore(h, "sync.cairn");
  }

  // Lifecycle

  /** After unlock: reconnect to paired computers if sync was set up. */
  void start() {
    SyncState state = load();
    if (state == null || state.peers.isEmpty()) return;
    begin(state);
  }

  private void begin(SyncState state) {
    stop();
    manager = new SyncManager(this, state, this, new BluetoothSync(h));
    manager.start();
    discovery =
        new SyncDiscovery(
            h,
            found -> {
              if (manager != null && !found.id.isEmpty())
                manager.discovered(found.id, found.host, found.port);
              if (onPage) render();
            });
    if (state.enabled) discovery.start();
  }

  void stop() {
    if (discovery != null) discovery.stop();
    discovery = null;
    if (manager != null) manager.stop();
    manager = null;
    pairingClient = null;
  }

  /** Called after every local commit except those sync made itself. */
  void localChanged() {
    if (manager != null && !applying) manager.localChanged();
  }

  SyncManager manager() {
    if (manager == null) setUp();
    return manager;
  }

  void leftPage() {
    onPage = false;
  }

  SyncState load() {
    byte[] key = h.vaultKey(), salt = h.vaultSalt();
    if (key == null || !store.exists()) return null;
    byte[] plain = null;
    try {
      byte[] file = store.read();
      if (!Arrays.equals(VaultCrypto.salt(file), salt)) return null;
      plain = VaultCrypto.decrypt(file, key);
      return SyncState.decode(plain);
    } catch (Exception e) {
      return null;
    } finally {
      if (plain != null) Arrays.fill(plain, (byte) 0);
    }
  }

  /** Re-encrypts the sync state for a new master password. Call before the old key is wiped. */
  void rekey(byte[] newKey, byte[] newSalt) {
    SyncState state = load();
    if (state == null) return;
    byte[] plain = null;
    try {
      plain = state.encode();
      store.write(VaultCrypto.encrypt(plain, newKey, newSalt));
    } catch (Exception ignored) {
      // Pairings are lost only if this write fails; the computer can be paired again.
    } finally {
      if (plain != null) Arrays.fill(plain, (byte) 0);
      state.wipe();
    }
  }

  // SyncClient.Host: every call runs on the interface thread, which owns the record list.

  private <T> T onMain(Callable<T> task) throws Exception {
    if (Looper.myLooper() == Looper.getMainLooper()) return task.call();
    FutureTask<T> f = new FutureTask<>(task);
    main.post(f);
    try {
      return f.get(30, TimeUnit.SECONDS);
    } catch (ExecutionException e) {
      throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
    }
  }

  @Override
  public SyncClient.Snapshot snapshot() {
    try {
      return onMain(
          () -> {
            if (!h.isUnlocked()) return null;
            List<Note> copy = new ArrayList<>(h.notes.size());
            for (Note n : h.notes) copy.add(n.copy());
            Set<String> busy = new HashSet<>();
            if (h.editingNoteId() != null) busy.add(h.editingNoteId());
            if (h.suite.editingId() != null) busy.add(h.suite.editingId());
            return new SyncClient.Snapshot(copy, h.vaultVersion, busy);
          });
    } catch (Exception e) {
      return null;
    }
  }

  @Override
  public long apply(long ifVersion, List<Note> upserts, List<String> deletes) throws Exception {
    return onMain(
        () -> {
          if (!h.isUnlocked()) throw new IllegalStateException("Locked");
          if (ifVersion != h.vaultVersion) return -1L;
          List<Note> previous = new ArrayList<>(h.notes), next = new ArrayList<>(h.notes);
          SyncMerge.apply(next, upserts, deletes);
          h.notes.clear();
          h.notes.addAll(next);
          applying = true;
          try {
            h.persist();
          } catch (Exception e) {
            h.notes.clear();
            h.notes.addAll(previous);
            throw e;
          } finally {
            applying = false;
          }
          h.refreshAfterSync();
          Set<Note> kept = Collections.newSetFromMap(new IdentityHashMap<>());
          kept.addAll(next);
          for (Note n : previous) if (!kept.contains(n)) n.clear();
          return h.vaultVersion;
        });
  }

  @Override
  public void saveState(byte[] encoded) throws Exception {
    byte[] copy = encoded.clone();
    onMain(
        () -> {
          try {
            byte[] key = h.vaultKey(), salt = h.vaultSalt();
            if (key == null) throw new IllegalStateException("Locked");
            store.write(VaultCrypto.encrypt(copy, key, salt));
            return null;
          } finally {
            Arrays.fill(copy, (byte) 0);
          }
        });
  }

  // SyncManager.Listener: called from network threads.

  @Override
  public void changed() {
    main.post(
        () -> {
          if (onPage && h.isUnlocked()) render();
        });
  }

  @Override
  public void pairing(SyncClient client, String name, String code) {
    main.post(() -> showCode(client, name, code));
  }

  @Override
  public void paired(String name) {
    main.post(
        () -> {
          pairingClient = null;
          if (!h.isUnlocked()) return;
          h.notice(
              "Paired with " + name,
              "Cairn is copying the items each device is missing. While both apps are open, changes"
                  + " appear on the other device within a second.");
          if (onPage) render();
        });
  }

  @Override
  public void pairFailed(String reason) {
    main.post(
        () -> {
          pairingClient = null;
          if (h.isUnlocked()) h.notice("Pairing did not finish", reason);
        });
  }

  @Override
  public void vaultUpdated() {}

  // Interface

  void show() {
    h.visit("sync", "");
    onPage = true;
    render();
  }

  private void render() {
    h.startPage();
    onPage = true;
    h.scrollPage();
    h.pageHeading(h.page, "Sync with computer", "Wi-Fi sync");
    LinearLayout page = h.page;
    page.addView(
        h.text(
            "Keep this phone and Cairn on your Windows or Linux computer in step over your own"
                + " Wi-Fi. Nothing goes through the internet or a server.",
            15,
            MainActivity.MUTED));
    if (manager != null) {
      h.sectionLabel(page, "THIS PHONE");
      page.addView(h.text(manager.deviceName(), 16, MainActivity.INK));
      page.addView(h.text("Device key " + manager.fingerprint(), 12, MainActivity.MUTED));
      boolean on = manager.enabled();
      h.actionRow(
          page,
          "Sync on Wi-Fi: " + (on ? "On" : "Off"),
          on ? "Connects to paired computers while Cairn is unlocked" : "Pairings are kept",
          () -> {
            manager.setEnabled(!on);
            if (on) discovery.stop();
            else discovery.start();
          });
      h.sectionLabel(page, "PAIRED COMPUTERS");
      List<SyncManager.Status> peers = manager.status();
      if (peers.isEmpty()) page.addView(h.text("None yet.", 15, MainActivity.MUTED));
      for (SyncManager.Status s : peers) {
        String status;
        if (s.connected && s.syncing) status = "Connected over " + s.transport + " · syncing…";
        else if (s.connected)
          status =
              "Connected over "
                  + s.transport
                  + (s.lastSync > 0 ? " · up to date " + time(s.lastSync) : "");
        else if (!s.error.isEmpty()) status = "Not connected · " + s.error;
        else if (s.lastSync > 0) status = "Last synced " + time(s.lastSync);
        else status = "Waiting for the computer";
        h.actionRow(
            page,
            s.name,
            status + "\nKey " + s.fingerprint,
            () ->
                h.secureDialog(
                    new AlertDialog.Builder(h)
                        .setTitle(s.name)
                        .setMessage(
                            "Removing stops syncing with this computer. Items already copied stay"
                                + " on both devices.")
                        .setNeutralButton("Close", null)
                        .setNegativeButton(
                            "Remove",
                            (d, w) -> {
                              if (manager != null) manager.remove(s.key);
                            })
                        .setPositiveButton(
                            "Sync now",
                            (d, w) -> {
                              if (manager != null) manager.syncNow();
                            })
                        .create()));
      }
    }
    h.sectionLabel(page, "ADD ANOTHER DEVICE");
    h.fullButton(page, "Set up another device", false, () -> h.deviceSetup.offer(false));
    h.fullButton(page, "Bluetooth fallback", false, () -> h.deviceSetup.enableBluetooth());
    h.fullButton(page, "Pair computer over Bluetooth", false, () -> h.deviceSetup.pairBluetooth());
    if (manager != null)
      page.addView(
          h.text(
              "Bluetooth fallback: " + (manager.bluetoothEnabled() ? "On" : "Off"),
              13,
              MainActivity.MUTED));
    h.sectionLabel(page, "PAIR A COMPUTER");
    page.addView(
        h.text(
            "1. On the computer, open Cairn and choose Settings > Devices and sync > Pair a phone"
                + " or computer.\n2. Choose the computer below.\n3. Check that both screens show"
                + " the same six-digit code.",
            14,
            MainActivity.INK));
    h.gap(page, 10);
    if (manager == null) {
      h.fullButton(page, "Look for computers", true, this::setUp);
    } else {
      List<SyncDiscovery.Found> found = discovery.computers();
      Set<String> paired = new HashSet<>();
      for (SyncManager.Status s : manager.status()) paired.add(SyncState.deviceId(s.key));
      int shown = 0;
      for (SyncDiscovery.Found f : found) {
        if (paired.contains(f.id)) continue;
        shown++;
        h.actionRow(page, f.name, "Pair · " + f.host, () -> pair(f.host, f.port, f.name));
      }
      if (shown == 0)
        page.addView(
            h.text(
                "Looking for computers on this Wi-Fi… Open pairing on the computer if it is not"
                    + " listed.",
                14,
                MainActivity.MUTED));
    }
    h.gap(page, 6);
    h.fullButton(page, "Enter the computer's address", false, this::askAddress);
    h.sectionLabel(page, "HOW IT KEEPS YOUR DATA SAFE");
    page.addView(
        h.text(
            "Only computers you pair can connect. Each connection is encrypted and authenticated"
                + " with the devices' keys (Noise XX, X25519, ChaCha20-Poly1305), and only local"
                + " network addresses are used. Sync never sends your master password; each device"
                + " keeps its own. Items merge one by one: new items are copied, deletions follow,"
                + " and if both devices change the same item the newest edit wins while older"
                + " passwords stay in history. Cairn requests the Internet permission only to open"
                + " these local connections.",
            13,
            MainActivity.MUTED));
    h.gap(page, 20);
  }

  private static String time(long ms) {
    return DateFormat.format("d MMM HH:mm", ms).toString();
  }

  /** Creates this phone's sync identity on first use and starts discovery. */
  void setUp() {
    if (manager == null) {
      SyncState state = load();
      if (state == null) {
        state = SyncState.generate(Build.MODEL == null ? "Android phone" : Build.MODEL);
        byte[] plain = null;
        try {
          plain = state.encode();
          store.write(VaultCrypto.encrypt(plain, h.vaultKey(), h.vaultSalt()));
        } catch (Exception e) {
          h.notice("Could not set up sync", "Check free storage and try again.");
          return;
        } finally {
          if (plain != null) Arrays.fill(plain, (byte) 0);
        }
      }
      state.enabled = true;
      begin(state);
    }
    render();
  }

  private void askAddress() {
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    EditText input = h.input("192.168.1.20:47812", false, 64);
    input.setSingleLine(true);
    panel.addView(input);
    panel.addView(h.text("Shown on the computer under Devices and sync.", 13, MainActivity.MUTED));
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle("Computer address")
            .setView(panel)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Pair", null)
            .create();
    h.secureDialog(dialog);
    dialog
        .getButton(AlertDialog.BUTTON_POSITIVE)
        .setOnClickListener(
            v -> {
              String text = input.getText().toString().trim();
              int colon = text.lastIndexOf(':');
              String host = colon > 0 ? text.substring(0, colon) : text;
              int port = SyncClient.PORT;
              try {
                if (colon > 0) port = Integer.parseInt(text.substring(colon + 1));
              } catch (NumberFormatException e) {
                port = -1;
              }
              if (host.isEmpty()
                  || port <= 0
                  || port > 65535
                  || !host.matches("[0-9a-fA-F.:\\[\\]]+")) {
                input.setError("Enter an address like 192.168.1.20:47812");
                return;
              }
              dialog.dismiss();
              if (manager == null) setUp();
              pair(host, port, host);
            });
  }

  private void pair(String host, int port, String name) {
    if (manager == null) return;
    manager.pair(host, port);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Connecting to " + name)
            .setMessage("Make sure pairing is open on the computer. A code appears next.")
            .setNegativeButton("Cancel", null)
            .create());
  }

  private void showCode(SyncClient client, String name, String code) {
    if (!h.isUnlocked()) {
      client.answer(false);
      return;
    }
    pairingClient = client;
    TextView digits = h.heading(code, 40);
    digits.setGravity(Gravity.CENTER);
    digits.setTextColor(MainActivity.GREEN);
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), h.dp(8), h.dp(24), 0);
    panel.addView(
        h.text(
            "Check that " + name + " shows the same code. Confirm only if they match.",
            15,
            MainActivity.INK));
    h.gap(panel, 12);
    panel.addView(digits);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Pair with " + name + "?")
            .setView(panel)
            .setCancelable(false)
            .setNegativeButton("Codes don't match", (d, w) -> client.answer(false))
            .setPositiveButton(
                "Codes match",
                (d, w) -> {
                  client.answer(true);
                  h.notice(
                      "Waiting for " + name,
                      "Confirm the code on the computer too. Syncing starts when both sides"
                          + " confirm.");
                })
            .create());
  }
}
