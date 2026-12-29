package app.cairn.notes;

import java.util.*;

/**
 * Keeps this phone connected to its paired computers while the vault is unlocked: dials each one,
 * retries after failures, follows address changes reported by discovery and fans local changes out
 * to every open connection. Plain Java; {@link MainActivity} supplies the vault and interface.
 */
final class SyncManager {
  interface Listener {
    void changed();

    void pairing(SyncClient client, String name, String code);

    void paired(String name);

    void pairFailed(String reason);

    void vaultUpdated();

    default void exchanged(String name, int received, int sent) {}

    default void fileArrived() {}
  }

  static final class Status {
    byte[] key;
    String name, fingerprint, address, error, transport = "Wi-Fi";
    boolean connected, syncing;
    long lastSync;
    /** Records changed on this phone that the computer does not have yet. */
    int pending;
    /** Files moving now, and ones no connected device has. */
    int files, missingFiles;
    long bytesDone, bytesTotal;
  }

  /** One line of the recent-activity list. */
  static final class Event {
    final long when;
    final String text;
    final boolean problem;

    Event(long when, String text, boolean problem) {
      this.when = when;
      this.text = text;
      this.problem = problem;
    }
  }

  private static final class Transfer {
    int files, missing;
    long done, total;
  }

  enum State { OFF, WAITING, SYNCING, SYNCED, ATTENTION }

  /** The one-line answer to "is it synced?" shown on every main page. */
  static final class Overview {
    State state = State.OFF;
    String title = "Sync is not set up", detail = "";
    int pending;
  }

  private final ArrayDeque<Event> events = new ArrayDeque<>();
  private final Map<SyncClient, Transfer> transfers = new HashMap<>();
  private volatile boolean usbPairing;

  private static final long RETRY_MS = 20_000, DIAL_MS = 1_500;

  private final SyncClient.Host host;
  private final SyncLink.Connector connector;
  private final Map<String, Integer> routeIndex = new HashMap<>();
  private final SyncState state;
  private final Listener listener;
  private final Map<SyncClient, Boolean> clients = new HashMap<>();
  private final Set<SyncClient> syncing = new HashSet<>();
  private final Map<String, Long> retryAt = new HashMap<>();
  /** Failed attempts in a row, so a brief drop reconnects fast and a long absence stays quiet. */
  private final Map<String, Integer> misses = new HashMap<>();
  private final Map<String, String[]> found = new HashMap<>();
  private final Object kick = new Object();
  private volatile boolean stopped;
  private Thread dialer;

  SyncManager(SyncClient.Host host, SyncState state, Listener listener) {
    this(host, state, listener, SyncLink.TCP);
  }

  SyncManager(
      SyncClient.Host host, SyncState state, Listener listener, SyncLink.Connector connector) {
    this.connector = connector;
    this.host = host;
    this.state = state;
    this.listener = listener;
  }

  SyncLink.Connector connector() {
    return connector;
  }

  synchronized SyncState identity() throws java.io.IOException {
    return SyncState.decode(state.encode());
  }

  synchronized boolean bluetoothEnabled() {
    return state.bluetoothEnabled;
  }

  void setBluetooth(boolean on) {
    List<SyncClient> close = new ArrayList<>();
    synchronized (this) {
      state.bluetoothEnabled = on;
      routeIndex.clear();
      retryAt.clear();
      if (!on) for (SyncClient c : clients.keySet()) if (c.host.startsWith("bt:")) close.add(c);
    }
    for (SyncClient c : close) c.close();
    save();
    kick();
    listener.changed();
  }

  void registerPeer(SyncState.Peer p) throws Exception {
    synchronized (this) {
      if (stopped) throw new java.io.IOException("The vault locked");
      if (state.peer(p.key) == null) {
        if (state.peers.size() >= 64) throw new java.io.IOException("Remove an old device first");
        state.peers.add(p);
      }
    }
    byte[] encoded;
    synchronized (this) {
      encoded = state.encode();
    }
    try {
      host.saveState(encoded);
    } finally {
      Arrays.fill(encoded, (byte) 0);
    }
    kick();
    listener.changed();
  }

  SyncClient.Host host() {
    return host;
  }

  void start() {
    dialer =
        new Thread(
            () -> {
              while (!stopped) {
                dialKnown();
                synchronized (kick) {
                  try {
                    kick.wait(DIAL_MS);
                  } catch (InterruptedException e) {
                    return;
                  }
                }
              }
            },
            "cairn-sync-dialer");
    dialer.setDaemon(true);
    dialer.start();
  }

  void stop() {
    stopped = true;
    List<SyncClient> open;
    synchronized (this) {
      open = new ArrayList<>(clients.keySet());
      clients.clear();
    }
    for (SyncClient c : open) c.close();
    if (dialer != null) dialer.interrupt();
    synchronized (this) {
      state.wipe();
    }
  }

  private void kick() {
    synchronized (kick) {
      kick.notifyAll();
    }
  }

  private static String hex(byte[] key) {
    StringBuilder s = new StringBuilder();
    for (byte b : key) s.append(String.format(Locale.ROOT, "%02x", b & 255));
    return s.toString();
  }

  private void dialKnown() {
    List<SyncClient> start = new ArrayList<>();
    synchronized (this) {
      if (stopped || !state.enabled) return;
      long now = System.currentTimeMillis();
      for (SyncState.Peer p : state.peers) {
        if (connectedTo(p.key)) continue;
        Long when = retryAt.get(hex(p.key));
        if (when != null && when > now) continue;
        String[] seen = found.get(SyncState.deviceId(p.key));
        List<String> routes = new ArrayList<>();
        String network = seen != null ? seen[0] : p.host;
        if (!network.isEmpty()) routes.add(network);
        if (state.bluetoothEnabled) {
          if (!p.bluetooth.isEmpty()) routes.add("bt:" + p.bluetooth);
          for (String bt : connector.bluetoothDevices()) if (!routes.contains(bt)) routes.add(bt);
        }
        if (routes.isEmpty()) continue;
        String address = routes.get(routeIndex.getOrDefault(hex(p.key), 0) % routes.size());
        int port =
            address.startsWith("bt:") ? 0 : (seen != null ? Integer.parseInt(seen[1]) : p.port);
        retryAt.put(hex(p.key), Long.MAX_VALUE);
        SyncClient c = new SyncClient(this, address, port, p.key.clone());
        clients.put(c, Boolean.FALSE);
        start.add(c);
      }
    }
    for (SyncClient c : start) launch(c);
  }

  private void launch(SyncClient c) {
    Thread t = new Thread(c, "cairn-sync");
    t.setDaemon(true);
    t.start();
  }

  private boolean connectedTo(byte[] key) {
    for (SyncClient c : clients.keySet()) {
      byte[] k = c.remoteKey() != null ? c.remoteKey() : c.target;
      if (k != null && Arrays.equals(k, key)) return true;
    }
    return false;
  }

  /** Dials a computer to pair. Its screen and this one then show the same code. */
  void pair(String address, int port) {
    SyncClient c = new SyncClient(this, address, port, null);
    synchronized (this) {
      if (stopped) return;
      clients.put(c, Boolean.FALSE);
    }
    launch(c);
  }

  /** The next computer that connects over the cable is a new one to pair. */
  void pairOverUsb(boolean on) {
    usbPairing = on;
  }

  /** A computer opened a connection over the USB cable. */
  void incoming(SyncLink link) {
    SyncClient c = new SyncClient(this, link, usbPairing);
    synchronized (this) {
      if (stopped || (!state.enabled && !usbPairing)) {
        c.close();
        try {
          link.close();
        } catch (java.io.IOException ignored) {
          // The computer sees the closed connection either way.
        }
        return;
      }
      usbPairing = false;
      clients.put(c, Boolean.FALSE);
    }
    launch(c);
  }

  /** Closes other links to the same computer. Returns whether there were any. */
  boolean replaceOthers(SyncClient c) {
    List<SyncClient> close = new ArrayList<>();
    synchronized (this) {
      for (SyncClient other : clients.keySet())
        if (other != c && other.remoteKey() != null && Arrays.equals(other.remoteKey(), c.remoteKey()))
          close.add(other);
      clients.keySet().removeAll(close);
    }
    for (SyncClient other : close) other.close();
    return !close.isEmpty();
  }

  /** A Cairn computer seen by network discovery. */
  void discovered(String id, String address, int port) {
    synchronized (this) {
      found.put(id, new String[] {address, Integer.toString(port)});
      for (SyncState.Peer p : state.peers)
        if (SyncState.deviceId(p.key).equals(id)) retryAt.remove(hex(p.key));
    }
    kick();
  }

  void localChanged() {
    notifyClients(null);
  }

  void syncNow() {
    synchronized (this) {
      retryAt.clear();
    }
    notifyClients(null);
    kick();
  }

  private void notifyClients(SyncClient except) {
    List<SyncClient> open;
    synchronized (this) {
      open = new ArrayList<>();
      for (Map.Entry<SyncClient, Boolean> e : clients.entrySet())
        if (e.getValue() && e.getKey() != except) open.add(e.getKey());
    }
    for (SyncClient c : open) c.localChanged();
  }

  void remove(byte[] key) {
    List<SyncClient> close = new ArrayList<>();
    synchronized (this) {
      state.peers.removeIf(p -> Arrays.equals(p.key, key));
      for (SyncClient c : clients.keySet())
        if (c.remoteKey() != null && Arrays.equals(c.remoteKey(), key)) close.add(c);
    }
    for (SyncClient c : close) c.close();
    save();
    listener.changed();
  }

  synchronized List<Event> events() {
    return new ArrayList<>(events);
  }

  private synchronized void log(String text, boolean problem) {
    Event last = events.peekFirst();
    if (last != null && last.text.equals(text) && last.problem == problem) events.pollFirst();
    events.addFirst(new Event(System.currentTimeMillis(), text, problem));
    while (events.size() > 30) events.pollLast();
  }

  private String peerName(SyncClient c) {
    SyncState.Peer p = c.remoteKey() == null ? null : state.peer(c.remoteKey());
    return p == null ? c.remoteName : p.name;
  }

  static String transport(String host) {
    return host.startsWith("bt:") ? "Bluetooth" : host.startsWith("usb:") ? "USB cable" : "Wi-Fi";
  }

  /** How many records differ from what a computer is known to have. */
  private static int pending(Map<String, byte[]> local, Map<String, byte[]> base) {
    int n = 0;
    for (Map.Entry<String, byte[]> e : local.entrySet())
      if (!Arrays.equals(e.getValue(), base.get(e.getKey()))) n++;
    for (String id : base.keySet()) if (!local.containsKey(id)) n++;
    return n;
  }

  Overview overview(Map<String, byte[]> local) {
    Overview o = new Overview();
    List<Status> all = status(local);
    if (all.isEmpty()) return o;
    if (!enabled()) {
      o.title = "Sync is paused";
      o.detail = "Changes stay on this phone";
      return o;
    }
    Status active = null, connected = null, problem = null, recent = null;
    for (Status s : all) {
      o.pending = Math.max(o.pending, s.pending);
      if (s.connected && (s.syncing || s.files > 0)) active = s;
      if (s.connected) connected = s;
      if (!s.connected && attention(s.error)) problem = s;
      if (recent == null || s.lastSync > recent.lastSync) recent = s;
    }
    if (active != null) {
      o.state = State.SYNCING;
      o.title = "Syncing with " + active.name;
      o.detail =
          active.files > 0
              ? active.files + (active.files == 1 ? " file · " : " files · ") + percent(active) + "%"
              : "Checking for changes";
    } else if (problem != null) {
      o.state = State.ATTENTION;
      o.title = "Sync needs attention";
      o.detail = problem.error;
    } else if (connected != null && !connected.error.isEmpty()) {
      o.state = State.ATTENTION;
      o.title = "Synced, with a warning";
      o.detail = connected.error;
    } else if (connected != null && connected.pending > 0) {
      o.pending = connected.pending;
      o.state = State.WAITING;
      o.title = o.pending + (o.pending == 1 ? " change" : " changes") + " to send";
      o.detail = "Connected to " + connected.name + ". An open item syncs when you close it.";
    } else if (connected != null) {
      o.state = State.SYNCED;
      o.title = "Up to date with " + connected.name;
      o.detail = "Connected over " + connected.transport;
      for (Status s : all)
        if (!s.connected && s.pending > 0)
          o.detail += ". " + s.pending + (s.pending == 1 ? " change waits" : " changes wait") + " for " + s.name;
      o.pending = 0;
    } else {
      o.state = State.WAITING;
      o.title =
          o.pending == 0
              ? "Nothing waiting to sync"
              : o.pending + (o.pending == 1 ? " change" : " changes") + " waiting to sync";
      o.detail = "Open Cairn on " + (all.size() == 1 ? recent.name : "your other device");
    }
    return o;
  }

  static int percent(Status s) {
    return s.bytesTotal <= 0 ? 0 : (int) Math.min(99, s.bytesDone * 100 / s.bytesTotal);
  }

  /** Problems that waiting will not fix. */
  private static boolean attention(String error) {
    return error.contains("Update Cairn") || error.contains("not paired") || error.contains("different device");
  }

  synchronized List<Status> status() {
    return status(null);
  }

  synchronized List<Status> status(Map<String, byte[]> local) {
    List<Status> out = new ArrayList<>();
    for (SyncState.Peer p : state.peers) {
      Status s = new Status();
      s.key = p.key.clone();
      s.name = p.name;
      s.fingerprint = SyncState.fingerprint(p.key);
      s.address = p.host.isEmpty() ? "" : p.host + ":" + p.port;
      s.error = p.error;
      s.lastSync = p.lastSync;
      if (local != null) s.pending = pending(local, p.base);
      for (Map.Entry<SyncClient, Boolean> e : clients.entrySet()) {
        byte[] k = e.getKey().remoteKey();
        if (e.getValue() && k != null && Arrays.equals(k, p.key)) {
          s.connected = true;
          s.transport = transport(e.getKey().host);
          s.syncing = syncing.contains(e.getKey());
          Transfer t = transfers.get(e.getKey());
          if (t != null) {
            s.files = t.files;
            s.missingFiles = t.missing;
            s.bytesDone = t.done;
            s.bytesTotal = t.total;
          }
        }
      }
      out.add(s);
    }
    return out;
  }

  synchronized boolean enabled() {
    return state.enabled;
  }

  /** Turning sync off keeps the pairings; turning it back on reconnects. */
  void setEnabled(boolean on) {
    synchronized (this) {
      state.enabled = on;
    }
    save();
    if (on) kick();
    else {
      List<SyncClient> open;
      synchronized (this) {
        open = new ArrayList<>(clients.keySet());
      }
      for (SyncClient c : open) c.close();
    }
    listener.changed();
  }

  synchronized String deviceName() {
    return state.name;
  }

  synchronized String fingerprint() {
    return SyncState.fingerprint(state.publicKey);
  }

  private void save() {
    byte[] plain = null;
    try {
      synchronized (this) {
        if (stopped) return;
        plain = state.encode();
      }
      host.saveState(plain);
    } catch (Exception ignored) {
      // The next successful round saves again; an old base only makes that round repeat work.
    } finally {
      if (plain != null) Arrays.fill(plain, (byte) 0);
    }
  }

  // Callbacks from SyncClient threads.

  synchronized byte[] secret() {
    return state.secret.clone();
  }

  synchronized String name() {
    return state.name;
  }

  synchronized boolean knows(byte[] key) {
    return state.peer(key) != null;
  }

  void connected(SyncClient c, String name) {
    synchronized (this) {
      if (!clients.containsKey(c)) return;
      SyncState.Peer p = state.peer(c.remoteKey());
      if (p == null) return;
      // Two dials can reach the same computer at once; keep the first.
      for (Map.Entry<SyncClient, Boolean> e : clients.entrySet())
        if (e.getKey() != c && e.getValue() && Arrays.equals(e.getKey().remoteKey(), p.key)) {
          c.close();
          return;
        }
      clients.put(c, Boolean.TRUE);
      p.name = name;
      if (c.host.startsWith("bt:")) {
        p.bluetooth = c.host.substring(3);
        state.bluetoothEnabled = true;
      } else if (!c.host.startsWith("usb:")) {
        p.host = c.host;
        p.port = c.port;
      }
      routeIndex.remove(hex(p.key));
      misses.remove(hex(p.key));
      p.error = "";
      log("Connected to " + name + " over " + transport(c.host), false);
      retryAt.remove(hex(p.key));
    }
    save();
    listener.changed();
  }

  void pairingCode(SyncClient c, String name, String code) {
    listener.pairing(c, name, code);
  }

  void paired(SyncClient c, String name) {
    synchronized (this) {
      state.peers.removeIf(p -> Arrays.equals(p.key, c.remoteKey()));
      SyncState.Peer p = new SyncState.Peer();
      p.key = c.remoteKey().clone();
      p.name = name;
      if (c.host.startsWith("bt:")) {
        p.bluetooth = c.host.substring(3);
        state.bluetoothEnabled = true;
      } else if (!c.host.startsWith("usb:")) {
        p.host = c.host;
        p.port = c.port;
      }
      routeIndex.remove(hex(p.key));
      state.peers.add(p);
      log("Paired with " + name, false);
    }
    save();
    listener.paired(name);
  }

  void syncing(SyncClient c, boolean active) {
    synchronized (this) {
      if (active) syncing.add(c);
      else syncing.remove(c);
    }
    listener.changed();
  }

  synchronized TreeMap<String, byte[]> base(byte[] key) {
    SyncState.Peer p = state.peer(key);
    return p == null ? new TreeMap<>() : new TreeMap<>(p.base);
  }

  void commitBase(
      byte[] key, Map<String, byte[]> agreed, Map<String, byte[]> old, Set<String> busy) {
    synchronized (this) {
      SyncState.Peer p = state.peer(key);
      if (p == null) return;
      TreeMap<String, byte[]> base = new TreeMap<>(agreed);
      for (String id : busy) if (old.containsKey(id)) base.put(id, old.get(id));
      p.base = base;
      p.lastSync = System.currentTimeMillis();
      p.error = "";
    }
    save();
    listener.changed();
  }

  void vaultUpdated(SyncClient c) {
    listener.vaultUpdated();
    notifyClients(c);
  }

  synchronized void note(SyncClient c, String message) {
    SyncState.Peer p = c.remoteKey() == null ? null : state.peer(c.remoteKey());
    if (p != null) p.error = message;
    log(message, true);
  }

  private int filesMoved;

  private static String filesLine(boolean arrived, int n, String name) {
    String files = n == 1 ? "a file" : n + " files";
    return arrived ? "Received " + files + " from " + name : "Sent " + files + " to " + name;
  }

  private static String items(int n) {
    return n + (n == 1 ? " item" : " items");
  }

  /** A merge round finished. Rounds that moved nothing are not worth a line. */
  void exchanged(SyncClient c, int received, int sent) {
    if (received + sent == 0) return;
    String name;
    synchronized (this) {
      name = peerName(c);
      log(
          received == 0
              ? "Sent " + items(sent) + " to " + name
              : sent == 0
                  ? "Received " + items(received) + " from " + name
                  : "Received " + items(received) + " and sent " + items(sent) + ", " + name,
          false);
    }
    listener.exchanged(name, received, sent);
  }

  void transfer(SyncClient c, int files, long done, long total, int missing) {
    synchronized (this) {
      Transfer t = transfers.computeIfAbsent(c, k -> new Transfer());
      t.files = files;
      t.done = done;
      t.total = total;
      if (missing >= 0) t.missing = missing;
    }
    listener.changed();
  }

  void fileMoved(SyncClient c, boolean arrived) {
    synchronized (this) {
      // A batch of files reads as one line that counts up.
      String name = peerName(c), before = filesLine(arrived, filesMoved, name);
      Event last = events.peekFirst();
      boolean same = last != null && last.text.equals(before);
      if (same) events.pollFirst();
      filesMoved = same ? filesMoved + 1 : 1;
      log(filesLine(arrived, filesMoved, name), false);
    }
    if (arrived) {
      listener.fileArrived();
      notifyClients(c);
    }
  }

  void ended(SyncClient c, String failure) {
    synchronized (this) {
      boolean open = Boolean.TRUE.equals(clients.remove(c));
      syncing.remove(c);
      transfers.remove(c);
      if (stopped) return;
      if (open) log("Disconnected from " + peerName(c), false);
      byte[] key = c.remoteKey() != null ? c.remoteKey() : c.target;
      SyncState.Peer p = key == null ? null : state.peer(key);
      if (p != null) {
        if (failure != null) {
          p.error = failure;
          routeIndex.merge(hex(p.key), 1, Integer::sum);
          if (attention(failure)) log(failure, true);
        }
        retryAt.put(
            hex(p.key),
            System.currentTimeMillis()
                + (failure == null || state.bluetoothEnabled
                    ? 2_000
                    : Math.min(RETRY_MS, 1_500L << Math.min(5, misses.merge(hex(p.key), 1, Integer::sum) - 1))));
      }
    }
    if (c.pairing && failure != null && (c.remoteKey() == null || !knows(c.remoteKey())))
      listener.pairFailed(failure);
    listener.changed();
  }
}
