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
  }

  static final class Status {
    byte[] key;
    String name, fingerprint, address, error, transport = "Wi-Fi";
    boolean connected, syncing;
    long lastSync;
  }

  private static final long RETRY_MS = 20_000, DIAL_MS = 5_000;

  private final SyncClient.Host host;
  private final SyncLink.Connector connector;
  private final Map<String, Integer> routeIndex = new HashMap<>();
  private final SyncState state;
  private final Listener listener;
  private final Map<SyncClient, Boolean> clients = new HashMap<>();
  private final Set<SyncClient> syncing = new HashSet<>();
  private final Map<String, Long> retryAt = new HashMap<>();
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

  synchronized List<Status> status() {
    List<Status> out = new ArrayList<>();
    for (SyncState.Peer p : state.peers) {
      Status s = new Status();
      s.key = p.key.clone();
      s.name = p.name;
      s.fingerprint = SyncState.fingerprint(p.key);
      s.address = p.host.isEmpty() ? "" : p.host + ":" + p.port;
      s.error = p.error;
      s.lastSync = p.lastSync;
      for (Map.Entry<SyncClient, Boolean> e : clients.entrySet()) {
        byte[] k = e.getKey().remoteKey();
        if (e.getValue() && k != null && Arrays.equals(k, p.key)) {
          s.connected = true;
          s.transport = e.getKey().host.startsWith("bt:") ? "Bluetooth" : "Wi-Fi";
          s.syncing = syncing.contains(e.getKey());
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
      } else {
        p.host = c.host;
        p.port = c.port;
      }
      routeIndex.remove(hex(p.key));
      p.error = "";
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
      } else {
        p.host = c.host;
        p.port = c.port;
      }
      routeIndex.remove(hex(p.key));
      state.peers.add(p);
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
  }

  void ended(SyncClient c, String failure) {
    synchronized (this) {
      clients.remove(c);
      syncing.remove(c);
      if (stopped) return;
      byte[] key = c.remoteKey() != null ? c.remoteKey() : c.target;
      SyncState.Peer p = key == null ? null : state.peer(key);
      if (p != null) {
        if (failure != null) {
          p.error = failure;
          routeIndex.merge(hex(p.key), 1, Integer::sum);
        }
        retryAt.put(
            hex(p.key),
            System.currentTimeMillis()
                + (failure == null ? 2_000 : state.bluetoothEnabled ? 2_000 : RETRY_MS));
      }
    }
    if (c.pairing && failure != null && (c.remoteKey() == null || !knows(c.remoteKey())))
      listener.pairFailed(failure);
    listener.changed();
  }
}
