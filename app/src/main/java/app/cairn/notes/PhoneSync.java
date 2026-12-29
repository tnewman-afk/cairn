package app.cairn.notes;

import android.app.AlertDialog;
import android.content.*;
import android.os.*;
import android.text.format.DateUtils;
import android.view.*;
import android.widget.*;
import java.net.*;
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
  private UsbLink usb;
  private long manifestVersion = -1;
  private TreeMap<String, byte[]> manifest;
  private boolean refreshing, screenHeld;
  /** Parts of the open sync page that update in place, so scrolling is never interrupted. */
  private LinearLayout statusBox, devicesBox, routesBox, foundBox, activityBox;
  private FrameLayout indicator;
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
              changed();
            });
    if (state.enabled) discovery.start();
    usb =
        new UsbLink(
            new UsbLink.Listener() {
              public void cable(boolean connected) {
                main.post(
                    () -> {
                      if (h.isUnlocked() && connected && manager != null && !manager.status().isEmpty())
                        h.feedback.show("USB cable network found. Connecting…", null, null);
                      changed();
                    });
              }

              public void incoming(SyncLink link) {
                SyncManager m = manager;
                if (m != null) m.incoming(link);
              }
            });
    usb.start();
  }

  void stop() {
    if (usb != null) usb.stop();
    usb = null;
    manifest = null;
    manifestVersion = -1;
    indicator = null;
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
    keepScreenOn(false);
    statusBox = devicesBox = routesBox = foundBox = activityBox = null;
    indicator = null;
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

  @Override
  public FileVault files() {
    return h.files;
  }

  @Override
  public List<FileVault.Ref> fileRefs() {
    try {
      return onMain(() -> h.isUnlocked() ? FileVault.refs(h.notes) : null);
    } catch (Exception e) {
      return null;
    }
  }

  // SyncManager.Listener: called from network threads.

  /** Many small updates arrive while files move, so redraw a few times a second at most. */
  @Override
  public void changed() {
    main.post(
        () -> {
          if (refreshing) return;
          refreshing = true;
          main.postDelayed(
              () -> {
                refreshing = false;
                refresh();
              },
              150);
        });
  }

  @Override
  public void exchanged(String name, int received, int sent) {
    if (received == 0) return;
    main.post(
        () -> {
          if (h.isUnlocked() && !onPage)
            h.feedback.show(
                "Received " + received + (received == 1 ? " item" : " items") + " from " + name, null, null);
        });
  }

  @Override
  public void fileArrived() {
    main.post(h::refreshAfterSync);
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
          Feedback.confirm(h.windowRoot);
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

  /** Whether this phone has been paired with anything. */
  boolean configured() {
    return manager != null && !manager.status().isEmpty();
  }

  private SyncManager.Overview overview() {
    if (manager == null) return new SyncManager.Overview();
    return manager.overview(localManifest());
  }

  private TreeMap<String, byte[]> localManifest() {
    if (manifest == null || manifestVersion != h.vaultVersion) {
      manifest = SyncMerge.manifest(h.notes);
      manifestVersion = h.vaultVersion;
    }
    return manifest;
  }

  private static int colour(SyncManager.State state) {
    switch (state) {
      case SYNCED:
      case SYNCING:
        return Palette.GREEN;
      case ATTENTION:
        return Palette.AMBER;
      default:
        return Palette.MUTED;
    }
  }

  /** The small sync symbol in every page header. It answers "is it synced?" without a tap. */
  void addIndicator(LinearLayout header) {
    if (!configured()) return;
    indicator = new FrameLayout(h);
    ImageButton button = Symbols.action(h, R.drawable.ic_sync, "Sync", () -> h.openSync());
    indicator.addView(button, new FrameLayout.LayoutParams(h.dp(48), h.dp(48)));
    TextView mark = h.text("", 10, Palette.ON_FILL);
    mark.setGravity(Gravity.CENTER);
    mark.setLineSpacing(0, 1);
    mark.setIncludeFontPadding(false);
    mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    FrameLayout.LayoutParams p = new FrameLayout.LayoutParams(-2, h.dp(16), Gravity.TOP | Gravity.END);
    p.setMargins(0, h.dp(6), h.dp(5), 0);
    mark.setMinWidth(h.dp(16));
    mark.setPadding(h.dp(4), 0, h.dp(4), 0);
    indicator.addView(mark, p);
    header.addView(indicator);
    updateIndicator(overview());
  }

  private void updateIndicator(SyncManager.Overview o) {
    if (indicator == null) return;
    ImageButton button = (ImageButton) indicator.getChildAt(0);
    TextView mark = (TextView) indicator.getChildAt(1);
    button.setColorFilter(colour(o.state));
    button.setContentDescription("Sync. " + o.title + ". " + o.detail);
    button.setTooltipText(o.title);
    boolean moving = o.state == SyncManager.State.SYNCING;
    if (moving && android.animation.ValueAnimator.areAnimatorsEnabled()) {
      if (button.getTag() == null) {
        button.setTag("turning");
        turn(button);
      }
    } else {
      button.setTag(null);
      button.animate().cancel();
      button.setRotation(0);
    }
    String sign =
        o.state == SyncManager.State.SYNCED
            ? "✓"
            : o.state == SyncManager.State.ATTENTION
                ? "!"
                : o.state == SyncManager.State.WAITING && o.pending > 0
                    ? o.pending > 99 ? "99+" : String.valueOf(o.pending)
                    : "";
    mark.setText(sign);
    mark.setVisibility(sign.isEmpty() ? View.GONE : View.VISIBLE);
    mark.setTextColor(Palette.dark ? 0xff121714 : 0xffffffff);
    mark.setBackground(h.shape(colour(o.state), 0, 8));
  }

  private void turn(View v) {
    if (v.getTag() == null) return;
    v.setRotation(0);
    v.animate().rotation(360).setDuration(1100).withEndAction(() -> turn(v)).start();
  }

  void settingsRow(LinearLayout page) {
    SyncManager.Overview o = overview();
    LinearLayout row =
        h.actionRow(
            page,
            "Sync with computer",
            configured() ? o.title + ". " + o.detail : "Over Wi-Fi, a USB cable or Bluetooth. No account needed",
            this::show);
    row.addView(
        Symbols.badge(h, R.drawable.ic_sync, new int[] {Palette.TINT, colour(o.state)}), 0);
  }

  private void render() {
    h.startPage();
    onPage = true;
    h.scrollPage();
    h.pageHeading(h.page, "Device sync");
    LinearLayout page = h.page;
    statusBox = h.column();
    page.addView(statusBox);
    if (manager != null && configured()) {
      h.sectionLabel(page, "YOUR DEVICES");
      devicesBox = h.column();
      page.addView(devicesBox);
    }
    h.sectionLabel(page, "WAYS TO CONNECT");
    routesBox = h.column();
    page.addView(routesBox);
    if (manager != null && configured()) {
      h.sectionLabel(page, "RECENT ACTIVITY");
      activityBox = h.column();
      page.addView(activityBox);
    }
    h.sectionLabel(page, configured() ? "PAIR ANOTHER COMPUTER" : "PAIR A COMPUTER");
    page.addView(
        h.text(
            "1. On the computer, open Cairn and choose Settings > Devices and sync > Pair a phone"
                + " or computer.\n2. Choose the computer below.\n3. Check that both screens show"
                + " the same six-digit code.",
            14,
            Palette.INK));
    h.gap(page, 10);
    if (manager == null) h.fullButton(page, "Look for computers", true, this::setUp);
    foundBox = h.column();
    page.addView(foundBox);
    h.fullButton(page, "Enter the computer's address", false, this::askAddress);
    h.sectionLabel(page, "SET UP A NEW PHONE OR COMPUTER");
    page.addView(
        h.text("Copies this whole vault to a device that does not have Cairn set up yet.", 14, Palette.MUTED));
    h.gap(page, 8);
    h.fullButton(page, "Set up another device", false, () -> h.deviceSetup.offer(false));
    h.sectionLabel(page, "HOW IT KEEPS YOUR DATA SAFE");
    page.addView(
        h.text(
            "Only devices you pair can connect, and every connection is encrypted and checked with"
                + " the devices' own keys (Noise XX, X25519, ChaCha20-Poly1305). Only local network"
                + " addresses are used and your master password is never sent. Items merge one by"
                + " one: new items are copied, deletions follow, and if both devices change the same"
                + " item the newest edit wins while older passwords stay in history.",
            13,
            Palette.MUTED));
    if (manager != null) {
      h.gap(page, 10);
      page.addView(
          h.text("This phone: " + manager.deviceName() + "\nKey " + manager.fingerprint(), 12, Palette.MUTED));
    }
    h.gap(page, 20);
    refresh();
  }

  /** Redraws only what changes: the header symbol and, on the sync page, its live sections. */
  private void refresh() {
    if (!h.isUnlocked()) return;
    SyncManager.Overview o = overview();
    updateIndicator(o);
    if (!onPage || statusBox == null) return;
    if (configured() != (devicesBox != null)) {
      render();
      return;
    }
    List<SyncManager.Status> peers =
        manager == null ? Collections.emptyList() : manager.status(localManifest());
    boolean moving = false;
    for (SyncManager.Status s : peers) moving |= s.files > 0;
    // Long transfers need no touches, so waiting for one on this page counts as using the app.
    if (moving) h.stayAwake();
    keepScreenOn(moving);
    showStatus(o, peers);
    showDevices(peers);
    showRoutes();
    showFound(peers);
    showActivity();
  }

  private void keepScreenOn(boolean on) {
    if (on == screenHeld) return;
    screenHeld = on;
    if (on) h.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    else h.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
  }

  private void showStatus(SyncManager.Overview o, List<SyncManager.Status> peers) {
    statusBox.removeAllViews();
    LinearLayout card = h.column();
    card.setBackground(h.shape(o.state == SyncManager.State.SYNCED ? Palette.TINT : Palette.WHITE, 0, 18));
    card.setPadding(h.dp(18), h.dp(18), h.dp(18), h.dp(16));
    LinearLayout top = h.row();
    int icon =
        o.state == SyncManager.State.SYNCED
            ? R.drawable.ic_check
            : o.state == SyncManager.State.ATTENTION ? R.drawable.ic_alert : R.drawable.ic_sync;
    top.addView(Symbols.badge(h, icon, new int[] {Palette.PAPER, colour(o.state)}));
    LinearLayout words = h.column();
    TextView title = h.text(configured() ? o.title : "Keep your devices in step", 19, Palette.INK);
    title.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
    title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    words.addView(title);
    words.addView(
        h.text(
            configured()
                ? o.detail
                : "Pair once by comparing a code. After that, changes appear on the other device"
                    + " within a second. No account and no server.",
            14,
            Palette.MUTED));
    top.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    card.addView(top);
    for (SyncManager.Status s : peers)
      if (s.files > 0) {
        h.gap(card, 12);
        ProgressBar bar = new ProgressBar(h, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(100);
        bar.setProgress(SyncManager.percent(s));
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Palette.GREEN));
        card.addView(bar, new LinearLayout.LayoutParams(-1, -2));
        card.addView(
            h.text(
                FileVault.readable(s.bytesDone)
                    + " of "
                    + FileVault.readable(s.bytesTotal)
                    + ". Cairn stays open on this page until it finishes.",
                13,
                Palette.MUTED));
      }
    if (configured()) {
      h.gap(card, 12);
      LinearLayout controls = h.row();
      boolean on = manager.enabled();
      if (on) {
        Button now = h.compact("Sync now", () -> {
          Feedback.tick(h.windowRoot);
          manager.syncNow();
          if (discovery != null) {
            discovery.stop();
            discovery.start();
          }
          h.feedback.show("Looking for your devices…", null, null);
        });
        controls.addView(now);
        controls.addView(new View(h), new LinearLayout.LayoutParams(h.dp(8), 1));
      }
      controls.addView(
          h.compact(
              on ? "Pause sync" : "Resume sync",
              () -> {
                manager.setEnabled(!on);
                if (on) discovery.stop();
                else discovery.start();
                refresh();
              }));
      card.addView(controls);
    }
    statusBox.addView(card);
  }

  private void showDevices(List<SyncManager.Status> peers) {
    if (devicesBox == null) return;
    devicesBox.removeAllViews();
    for (SyncManager.Status s : peers) {
      StringBuilder line = new StringBuilder();
      if (s.connected) line.append("Connected over ").append(s.transport).append(s.syncing ? " · syncing" : "");
      else line.append("Not connected");
      line.append(s.lastSync > 0 ? " · synced " + ago(s.lastSync) : " · never synced");
      if (s.pending > 0)
        line.append("\n").append(s.pending).append(s.pending == 1 ? " change" : " changes").append(" to send");
      if (s.missingFiles > 0)
        line.append("\n").append(s.missingFiles).append(s.missingFiles == 1 ? " file" : " files").append(" not received yet");
      if (!s.error.isEmpty()) line.append("\n").append(s.error);
      LinearLayout row =
          h.actionRow(
              devicesBox,
              s.name,
              line.toString(),
              () ->
                  h.secureDialog(
                      new AlertDialog.Builder(h)
                          .setTitle(s.name)
                          .setMessage(
                              line
                                  + "\n\nDevice key "
                                  + s.fingerprint
                                  + "\n\nRemoving stops syncing with this computer. Items already"
                                  + " copied stay on both devices.")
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
      int icon =
          !s.connected
              ? R.drawable.ic_device
              : s.transport.equals("Bluetooth")
                  ? R.drawable.ic_bluetooth
                  : s.transport.equals("USB cable") ? R.drawable.ic_usb : R.drawable.ic_wifi;
      row.addView(
          Symbols.badge(
              h, icon, new int[] {s.connected ? Palette.TINT : Palette.FIELD, s.connected ? Palette.GREEN : Palette.MUTED}),
          0);
    }
  }

  /** True when the phone has an address on a Wi-Fi or wired network. */
  private static boolean onLocalNetwork() {
    try {
      for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces()))
        if (n.isUp() && n.getName().matches("(wlan|eth|ap|swlan)\\d+"))
          for (InetAddress a : Collections.list(n.getInetAddresses()))
            if (a instanceof Inet4Address && a.isSiteLocalAddress()) return true;
    } catch (SocketException | NullPointerException ignored) {
      // No networks.
    }
    return false;
  }

  private void route(int icon, boolean ready, String title, String detail, Runnable action) {
    LinearLayout row = h.actionRow(routesBox, title, detail, action);
    row.addView(
        Symbols.badge(
            h, icon, new int[] {ready ? Palette.TINT : Palette.FIELD, ready ? Palette.GREEN : Palette.MUTED}),
        0);
  }

  private void showRoutes() {
    routesBox.removeAllViews();
    boolean wifi = onLocalNetwork(), cable = usb != null && usb.connected();
    boolean bluetooth = manager != null && manager.bluetoothEnabled();
    route(
        R.drawable.ic_wifi,
        wifi,
        "Wi-Fi: " + (wifi ? "Ready" : "Not connected"),
        wifi
            ? "Works when both devices are on the same network"
            : "Join the same Wi-Fi as your computer",
        () -> {
          if (wifi)
            h.notice(
                "Wi-Fi sync",
                "Keep both devices on the same network and Cairn unlocked on both. Guest networks"
                    + " often stop devices from seeing each other. If the computer is not found,"
                    + " allow Cairn through its firewall or use a USB cable.");
          else open(new Intent(android.provider.Settings.ACTION_WIFI_SETTINGS));
        });
    route(
        R.drawable.ic_usb,
        cable,
        "USB cable: " + (cable ? "Ready" : "Not connected"),
        cable
            ? configured() ? "Connects by itself and takes over from Wi-Fi" : "Tap to pair over this cable"
            : "Fast, private and works without Wi-Fi. Tap for steps",
        () -> {
          if (cable && !configured()) pairCable();
          else cableHelp(cable);
        });
    route(
        R.drawable.ic_bluetooth,
        bluetooth,
        "Bluetooth: " + (bluetooth ? "On" : "Off"),
        bluetooth
            ? "Used when Wi-Fi is not available. Slow for large files"
            : "A fallback for Windows computers already paired in system settings",
        () ->
            h.secureDialog(
                new AlertDialog.Builder(h)
                    .setTitle("Bluetooth")
                    .setItems(
                        new String[] {
                          "Pair a computer over Bluetooth",
                          bluetooth ? "Turn off Bluetooth fallback" : "Turn on Bluetooth fallback"
                        },
                        (d, which) -> {
                          d.dismiss();
                          if (which == 0) h.deviceSetup.pairBluetooth();
                          else h.deviceSetup.enableBluetooth();
                        })
                    .setNegativeButton("Cancel", null)
                    .create()));
  }

  private void open(Intent settings) {
    try {
      h.startActivity(settings);
    } catch (ActivityNotFoundException e) {
      h.notice("Open Android settings", "This screen could not be opened from Cairn.");
    }
  }

  private void cableHelp(boolean connected) {
    AlertDialog.Builder dialog = new AlertDialog.Builder(h);
    if (connected) dialog.setNeutralButton("Pair a computer", (d, w) -> pairCable());
    h.secureDialog(
        dialog
            .setTitle("Sync over a USB cable")
            .setMessage(
                (connected ? "The cable network is ready.\n\n" : "")
                    + "1. Connect the phone to the computer with a USB data cable.\n"
                    + "2. Turn on USB tethering in Android settings.\n"
                    + "3. Unlock Cairn on both. They connect by themselves.\n\n"
                    + "Tethering makes a private network on the cable, and Cairn listens only"
                    + " there. While it is on, the computer can also use the phone's internet"
                    + " connection, so turn it off when you are done.")
            .setNegativeButton("Close", null)
            .setPositiveButton(
                "Open settings",
                (d, w) -> {
                  try {
                    h.startActivity(new Intent("android.settings.TETHER_SETTINGS"));
                  } catch (ActivityNotFoundException | SecurityException e) {
                    open(new Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS));
                  }
                })
            .create());
  }

  private void pairCable() {
    if (manager == null) setUp();
    if (manager == null) return;
    manager.pairOverUsb(true);
    AlertDialog dialog =
        new AlertDialog.Builder(h)
            .setTitle("Pair over the cable")
            .setMessage(
                "On the computer, choose Settings > Devices and sync > Pair a phone or computer. A"
                    + " code appears on both screens in a few seconds.")
            .setNegativeButton(
                "Cancel",
                (d, w) -> {
                  if (manager != null) manager.pairOverUsb(false);
                })
            .create();
    h.secureDialog(dialog);
  }

  private void showFound(List<SyncManager.Status> peers) {
    if (foundBox == null) return;
    foundBox.removeAllViews();
    if (manager == null || discovery == null) return;
    Set<String> paired = new HashSet<>();
    for (SyncManager.Status s : peers) paired.add(SyncState.deviceId(s.key));
    int shown = 0;
    for (SyncDiscovery.Found f : discovery.computers()) {
      if (paired.contains(f.id)) continue;
      shown++;
      h.actionRow(foundBox, f.name, "Pair · " + f.host, () -> pair(f.host, f.port, f.name));
    }
    if (shown == 0) {
      foundBox.addView(
          h.text(
              "Looking for computers on this network… Open pairing on the computer if it is not"
                  + " listed.",
              14,
              Palette.MUTED));
      h.gap(foundBox, 10);
    }
  }

  private void showActivity() {
    if (activityBox == null) return;
    activityBox.removeAllViews();
    List<SyncManager.Event> events = manager.events();
    if (events.isEmpty())
      activityBox.addView(h.text("Nothing yet since you unlocked Cairn.", 14, Palette.MUTED));
    for (SyncManager.Event e : events.subList(0, Math.min(8, events.size()))) {
      LinearLayout line = h.row();
      line.setPadding(h.dp(4), h.dp(5), 0, h.dp(5));
      line.addView(h.text(e.text, 14, e.problem ? Palette.AMBER : Palette.INK), new LinearLayout.LayoutParams(0, -2, 1));
      TextView when = h.text(ago(e.when), 12, Palette.MUTED);
      when.setPadding(h.dp(10), 0, 0, 0);
      line.addView(when);
      activityBox.addView(line);
    }
  }

  private static String ago(long ms) {
    long now = System.currentTimeMillis();
    if (now - ms < 60_000) return "just now";
    return DateUtils.getRelativeTimeSpanString(ms, now, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE)
        .toString();
  }

  /** The name the owner gave this phone, which means more than a model number. */
  private String phoneName() {
    String name = android.provider.Settings.Global.getString(h.getContentResolver(), "device_name");
    if (name == null || name.trim().isEmpty()) name = Build.MODEL;
    if (name == null || name.trim().isEmpty()) name = "Android phone";
    return name.length() > 60 ? name.substring(0, 60) : name;
  }

  /** Creates this phone's sync identity on first use and starts discovery. */
  void setUp() {
    if (manager == null) {
      SyncState state = load();
      if (state == null) {
        state = SyncState.generate(phoneName());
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
    panel.addView(h.text("Shown on the computer under Devices and sync.", 13, Palette.MUTED));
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
    digits.setTextColor(Palette.GREEN);
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), h.dp(8), h.dp(24), 0);
    panel.addView(
        h.text(
            "Check that " + name + " shows the same code. Confirm only if they match.",
            15,
            Palette.INK));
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
