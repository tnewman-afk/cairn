package app.cairn.notes;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/**
 * One connection from this phone to a computer. The phone always dials and drives each merge round;
 * the computer answers and says CHANGED when its vault changes, so both stay current while the
 * connection is open. Plain Java, so the desktop interoperability test can run it on the JVM.
 */
final class SyncClient implements Runnable {
  /** What the unlocked vault provides. Implementations run these on the interface thread. */
  interface Host {
    /** Copies of every record, the vault version and IDs open in an editor; null when locked. */
    Snapshot snapshot();

    /**
     * Commits if the vault is still at {@code ifVersion}; returns the new version or -1 if stale.
     */
    long apply(long ifVersion, List<Note> upserts, List<String> deletes) throws Exception;

    /** Encrypts and stores the encoded sync state with the vault key. */
    void saveState(byte[] encodedState) throws Exception;

    /** Where attached files are kept, or null when this host has none. Safe on any thread. */
    default FileVault files() {
      return null;
    }

    /** Every attached file the unlocked vault refers to; null when locked. */
    default List<FileVault.Ref> fileRefs() {
      return Collections.emptyList();
    }
  }

  static final class Snapshot {
    final List<Note> notes;
    final long version;
    final Set<String> busy;

    Snapshot(List<Note> notes, long version, Set<String> busy) {
      this.notes = notes;
      this.version = version;
      this.busy = busy;
    }
  }

  static final int PORT = 47812;
  static final int[] PORTS = {PORT, 38512, 28712, 21846};
  private static final long PING_MS = 15_000, REPLY_MS = 60_000, DEBOUNCE_MS = 200;
  private static final Object LOCAL = new Object();

  private final SyncManager manager;
  final String host;
  final int port;
  final boolean pairing;
  final byte[] target;
  private final BlockingQueue<Object> inbox = new LinkedBlockingQueue<>();
  private volatile SyncLink socket;
  private volatile boolean closed, stopped;
  private NoiseXX.Channel channel;
  private byte[] remote;
  volatile String code;
  volatile String remoteName = "";
  private long due = -1;
  /** A connection the computer opened over a USB cable; the phone still drives the protocol. */
  private final SyncLink opened;

  private static final class Move {
    final FileVault.Ref ref;
    final boolean arriving;
    int next;

    Move(FileVault.Ref ref, boolean arriving, int next) {
      this.ref = ref;
      this.arriving = arriving;
      this.next = next;
    }
  }

  /** Files moving on this connection, smallest first. Record rounds go before the next chunk. */
  private final ArrayDeque<Move> moves = new ArrayDeque<>();
  private final Set<String> skipped = new HashSet<>();
  private long bytesDone, bytesTotal;

  /** {@code target} is the paired computer expected at this address, or null to pair. */
  SyncClient(SyncManager manager, String host, int port, byte[] target) {
    this.manager = manager;
    this.host = host;
    this.port = port;
    this.target = target;
    this.pairing = target == null;
    opened = null;
  }

  /** Uses a connection the computer opened over USB. */
  SyncClient(SyncManager manager, SyncLink opened, boolean pairing) {
    this.manager = manager;
    this.opened = opened;
    this.pairing = pairing;
    host = "usb:" + opened.remoteHost();
    port = 0;
    target = null;
  }

  byte[] remoteKey() {
    return remote;
  }

  void localChanged() {
    inbox.offer(LOCAL);
  }

  /** The person's answer to the pairing code. */
  void answer(boolean accept) {
    inbox.offer(accept ? Boolean.TRUE : Boolean.FALSE);
  }

  /** Ends the connection on purpose, for example when the vault locks. */
  void close() {
    stopped = true;
    shutdown();
  }

  private void shutdown() {
    closed = true;
    inbox.offer(new IOException("closed"));
    SyncLink s = socket;
    if (s != null)
      try {
        s.close();
      } catch (IOException ignored) {
      }
  }

  @Override
  public void run() {
    String failure = null;
    try {
      session();
    } catch (java.net.ConnectException | java.net.SocketTimeoutException
        | java.net.NoRouteToHostException | java.net.UnknownHostException e) {
      failure =
          channel == null
              ? "Not reachable. Unlock Cairn on the computer and use the same network."
              : "The connection dropped. It reconnects by itself.";
    } catch (java.net.SocketException | EOFException e) {
      failure =
          channel == null
              ? "The computer refused the connection. Unlock Cairn there and try again."
              : "The connection dropped. It reconnects by itself.";
    } catch (Exception e) {
      failure = e.getMessage() == null ? "Connection closed" : e.getMessage();
    } finally {
      shutdown();
      if (channel != null) channel.wipe();
      manager.ended(this, stopped ? null : failure);
    }
  }

  /** Only private, link-local, loopback and carrier-grade NAT addresses: never the internet. */
  static boolean allowed(InetAddress a) {
    if (a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()) return true;
    byte[] b = a.getAddress();
    if (b.length == 4) return (b[0] & 255) == 100 && (b[1] & 255) >= 64 && (b[1] & 255) < 128;
    return (b[0] & 0xfe) == 0xfc;
  }

  private void session() throws Exception {
    SyncLink s = opened != null ? opened : manager.connector().connect(host, port, false);
    socket = s;
    if (closed) {
      s.close();
      throw new IOException("closed");
    }
    s.timeout(15000);
    InputStream in = new BufferedInputStream(s.input());
    OutputStream out = new BufferedOutputStream(s.output());
    DataInputStream data = new DataInputStream(in);
    byte[] secret = manager.secret();
    NoiseXX hs = new NoiseXX(secret, null);
    Arrays.fill(secret, (byte) 0);
    NoiseXX.writeFrame(out, hs.message1());
    remote = hs.readMessage2(NoiseXX.readFrame(data));
    // The computer's identity is checked before this phone reveals its own.
    if (!pairing && (opened != null ? !manager.knows(remote) : !Arrays.equals(remote, target)))
      throw new IOException("A different device answered at this address");
    // A cable is faster and steadier, so it takes over from an open Wi-Fi or Bluetooth link.
    if (opened != null && !pairing && manager.replaceOthers(this)) Thread.sleep(400);
    NoiseXX.writeFrame(out, hs.message3());
    byte[] handshake = hs.handshakeHash();
    channel = new NoiseXX.Channel(hs.split(), in, out);
    s.timeout(45_000);
    Thread reader = new Thread(this::read, "cairn-sync-read");
    reader.setDaemon(true);
    reader.start();

    channel.send(SyncWire.hello(manager.name(), pairing));
    SyncWire.Msg hello = reply(SyncWire.HELLO, 15_000);
    if (hello.protocol != SyncWire.PROTOCOL)
      throw fail("Update Cairn on both devices to the same version");
    remoteName = hello.text.trim().isEmpty() ? "Cairn computer" : hello.text.trim();
    if (pairing) ceremony(handshake);
    manager.connected(this, remoteName);
    due = System.currentTimeMillis();
    serve();
  }

  private void read() {
    try {
      while (!closed) inbox.put(SyncWire.decode(channel.receive()));
    } catch (Exception e) {
      inbox.offer(e instanceof IOException ? e : new IOException("Connection closed"));
    }
  }

  private IOException fail(String message) {
    try {
      channel.send(SyncWire.error(message));
    } catch (IOException ignored) {
    }
    return new IOException(message);
  }

  /** Waits for a reply of one type, answering pings and noting change notices meanwhile. */
  private SyncWire.Msg reply(int type, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (true) {
      long left = deadline - System.currentTimeMillis();
      Object o = left > 0 ? inbox.poll(left, TimeUnit.MILLISECONDS) : null;
      if (o == null) throw new IOException("The computer stopped responding");
      if (o instanceof IOException) throw (IOException) o;
      if (o == LOCAL) {
        due = System.currentTimeMillis() + DEBOUNCE_MS;
        continue;
      }
      if (!(o instanceof SyncWire.Msg)) continue;
      SyncWire.Msg m = (SyncWire.Msg) o;
      if (m.type == SyncWire.PING) channel.send(SyncWire.simple(SyncWire.PONG));
      else if (m.type == SyncWire.CHANGED) due = System.currentTimeMillis() + DEBOUNCE_MS;
      else if (m.type == SyncWire.ERROR) throw new IOException(m.text);
      else if (m.type == SyncWire.LOCKED) throw new IOException("The computer locked");
      else if (m.type == type) return m;
      else if (m.type != SyncWire.PONG) throw fail("Unexpected message");
    }
  }

  static String pairingCode(byte[] handshake, byte[] initiatorNonce, byte[] responderNonce) {
    byte[] d =
        SyncMerge.sha256(
            "cairn-pair-code".getBytes(StandardCharsets.US_ASCII),
            handshake,
            initiatorNonce,
            responderNonce);
    long n =
        (((d[0] & 255L) << 24) | ((d[1] & 255) << 16) | ((d[2] & 255) << 8) | (d[3] & 255))
            % 1_000_000;
    return String.format(Locale.ROOT, "%03d %03d", n / 1000, n % 1000);
  }

  private void ceremony(byte[] handshake) throws Exception {
    byte[] commitment = reply(SyncWire.PAIR_COMMIT, 15_000).hash;
    byte[] mine = NoiseXX.generatePrivate();
    channel.send(SyncWire.hashMessage(SyncWire.PAIR_NONCE, mine));
    byte[] theirs = reply(SyncWire.PAIR_NONCE, 15_000).hash;
    byte[] expected =
        SyncMerge.sha256("cairn-pair-commit".getBytes(StandardCharsets.US_ASCII), theirs);
    if (!MessageDigest.isEqual(expected, commitment)) throw fail("Pairing check failed");
    code = pairingCode(handshake, mine, theirs);
    manager.pairingCode(this, remoteName, code);
    long deadline = System.currentTimeMillis() + 120_000;
    boolean confirmed = false, confirmedThere = false;
    while (!(confirmed && confirmedThere)) {
      long left = deadline - System.currentTimeMillis();
      Object o = left > 0 ? inbox.poll(left, TimeUnit.MILLISECONDS) : null;
      if (o == null) throw new IOException("Pairing timed out");
      if (o instanceof IOException) throw (IOException) o;
      if (o == Boolean.TRUE) {
        confirmed = true;
        channel.send(SyncWire.simple(SyncWire.PAIR_CONFIRM));
      } else if (o == Boolean.FALSE) {
        channel.send(SyncWire.simple(SyncWire.PAIR_REJECT));
        throw new IOException("Pairing cancelled");
      } else if (o instanceof SyncWire.Msg) {
        SyncWire.Msg m = (SyncWire.Msg) o;
        if (m.type == SyncWire.PAIR_CONFIRM) confirmedThere = true;
        else if (m.type == SyncWire.PAIR_REJECT)
          throw new IOException(remoteName + " declined pairing");
        else if (m.type == SyncWire.ERROR) throw new IOException(m.text);
        else if (m.type == SyncWire.PING) channel.send(SyncWire.simple(SyncWire.PONG));
      }
    }
    manager.paired(this, remoteName);
  }

  private void serve() throws Exception {
    while (!closed) {
      long now = System.currentTimeMillis();
      if (due >= 0 && due <= now) {
        due = -1;
        manager.syncing(this, true);
        try {
          round();
          planFiles();
        } finally {
          manager.syncing(this, false);
        }
        continue;
      }
      long wait = !moves.isEmpty() ? 0 : due >= 0 ? Math.min(due - now, PING_MS) : PING_MS;
      Object o = inbox.poll(wait, TimeUnit.MILLISECONDS);
      if (o == null && !moves.isEmpty()) {
        moveChunk();
        continue;
      }
      if (o == null) {
        if (due < 0) channel.send(SyncWire.simple(SyncWire.PING));
        continue;
      }
      if (o instanceof IOException) throw (IOException) o;
      if (o == LOCAL) {
        due = System.currentTimeMillis() + DEBOUNCE_MS;
        continue;
      }
      if (!(o instanceof SyncWire.Msg)) continue;
      SyncWire.Msg m = (SyncWire.Msg) o;
      switch (m.type) {
        case SyncWire.PING:
          channel.send(SyncWire.simple(SyncWire.PONG));
          break;
        case SyncWire.PONG:
          break;
        case SyncWire.CHANGED:
          due = System.currentTimeMillis() + DEBOUNCE_MS;
          break;
        case SyncWire.LOCKED:
          throw new IOException("The computer locked");
        case SyncWire.ERROR:
          throw new IOException(m.text);
        default:
          throw fail("Unexpected message");
      }
    }
  }

  private void round() throws Exception {
    for (int attempt = 0; attempt < 4; attempt++) {
      SyncClient.Snapshot snap = manager.host().snapshot();
      if (snap == null) throw new IOException("closed");
      try {
        if (roundOnce(snap)) return;
      } finally {
        for (Note n : snap.notes) n.clear();
      }
    }
    manager.note(this, "Items kept changing during sync. Cairn will try again.");
  }

  /** Returns false when either side changed meanwhile and the round should run again. */
  private boolean roundOnce(Snapshot snap) throws Exception {
    TreeMap<String, byte[]> local = SyncMerge.manifest(snap.notes);
    channel.send(SyncWire.simple(SyncWire.GET_MANIFEST));
    SyncWire.Msg manifest = reply(SyncWire.MANIFEST, REPLY_MS);
    TreeMap<String, byte[]> remoteManifest = new TreeMap<>();
    for (int i = 0; i < manifest.ids.size(); i++) {
      String id = manifest.ids.get(i);
      if (!validId(id)) throw fail("Invalid record ID");
      remoteManifest.put(id, manifest.hashes.get(i));
    }
    TreeMap<String, byte[]> base = manager.base(remote);
    SyncMerge.Plan plan = SyncMerge.plan(local, remoteManifest, base, snap.busy);
    if (plan.noop()) {
      manager.commitBase(remote, plan.agreed, base, snap.busy);
      channel.send(SyncWire.synced(manifest.version, snap.busy));
      return true;
    }
    List<Note> fetched = new ArrayList<>();
    List<String> fetch = plan.fetch();
    try {
      if (!fetch.isEmpty()) {
        channel.send(SyncWire.getRecords(fetch));
        SyncWire.Msg records = reply(SyncWire.RECORDS, REPLY_MS);
        Set<String> wanted = new HashSet<>(fetch);
        try {
          for (byte[] b : records.records) {
            Note n = NoteCodec.parseRecord(b);
            fetched.add(n);
            if (!wanted.contains(n.id)) throw fail("Unexpected record");
          }
        } finally {
          records.wipe();
        }
      }
      SyncMerge.Outcome outcome;
      try {
        outcome = SyncMerge.resolve(plan, snap.notes, fetched);
      } catch (IOException changed) {
        return false;
      }
      long agreedVersion = manifest.version;
      if (outcome.remoteChanges()) {
        channel.send(
            SyncWire.apply(manifest.version, outcome.remoteUpserts, outcome.remoteDeletes));
        SyncWire.Msg applied = reply(SyncWire.APPLIED, REPLY_MS);
        if (!applied.flag) return false;
        agreedVersion = applied.version;
      }
      if (outcome.localChanges()) {
        if (manager.host().apply(snap.version, outcome.localUpserts, outcome.localDeletes) < 0)
          return false;
        manager.vaultUpdated(this);
      }
      manager.commitBase(remote, outcome.agreed, base, snap.busy);
      channel.send(SyncWire.synced(agreedVersion, snap.busy));
      manager.exchanged(
          this,
          outcome.localUpserts.size() + outcome.localDeletes.size(),
          outcome.remoteUpserts.size() + outcome.remoteDeletes.size());
      return true;
    } finally {
      for (Note n : fetched) n.clear();
    }
  }

  /** Compares which attached files each side holds and queues the ones that need to move. */
  private void planFiles() throws Exception {
    moves.clear();
    bytesDone = bytesTotal = 0;
    FileVault files = manager.host().files();
    List<FileVault.Ref> refs = manager.host().fileRefs();
    if (files == null || refs == null) return;
    channel.send(SyncWire.simple(SyncWire.GET_FILES));
    SyncWire.Msg there = reply(SyncWire.FILES, REPLY_MS);
    Set<String> have = new HashSet<>(there.ids), seen = new HashSet<>();
    List<Move> queue = new ArrayList<>();
    int waiting = 0;
    long free = refs.isEmpty() ? 0 : files.freeSpace() - FileVault.RESERVE;
    boolean full = false;
    refs = new ArrayList<>(refs);
    refs.sort(Comparator.comparingLong(r -> r.size));
    for (FileVault.Ref r : refs) {
      if (!seen.add(r.id)) continue;
      if (files.has(r)) {
        Integer next = there.wanted.get(r.id);
        if (next != null && next >= 0 && next < r.chunks() && !skipped.contains(r.id))
          queue.add(new Move(r, false, next));
      } else if (!have.contains(r.id)) waiting++;
      else if (r.size > free) full = true;
      else if (!skipped.contains(r.id)) {
        free -= r.size;
        queue.add(new Move(r, true, files.received(r)));
      }
    }
    for (Move m : queue) {
      moves.add(m);
      bytesTotal += m.ref.size;
      bytesDone += Math.min(m.ref.size, (long) m.next * FileVault.CHUNK);
    }
    if (full) manager.note(this, "Some files are waiting. Free up space on this phone to receive them.");
    manager.transfer(this, moves.size(), bytesDone, bytesTotal, waiting);
  }

  /** Moves one chunk, so edits made meanwhile still sync within a second. */
  private void moveChunk() throws Exception {
    Move m = moves.peek();
    FileVault files = manager.host().files();
    boolean finished = false;
    String problem = null;
    if (m.arriving) {
      channel.send(SyncWire.getChunk(m.ref.id, m.next));
      SyncWire.Msg chunk = reply(SyncWire.CHUNK, REPLY_MS);
      if (!chunk.id.equals(m.ref.id) || chunk.index != m.next) throw fail("Unexpected file data");
      if (chunk.data.length == 0) problem = "A file is no longer on the computer";
      else
        try {
          finished = files.receive(m.ref, m.next, chunk.data);
        } catch (IOException e) {
          problem = "A file could not be stored here. Check free space.";
        }
    } else {
      byte[] sealed = new byte[0];
      try {
        sealed = files.sealed(m.ref, m.next);
      } catch (IOException e) {
        problem = "A file on this phone could not be read";
      }
      if (problem == null) {
        channel.send(SyncWire.chunk(SyncWire.PUT_CHUNK, m.ref.id, m.next, sealed));
        if (!reply(SyncWire.CHUNK_STORED, REPLY_MS).flag)
          problem = "The computer could not store a file. Check its free space.";
        else finished = m.next == m.ref.chunks() - 1;
      }
    }
    if (problem != null) {
      skipped.add(m.ref.id);
      moves.poll();
      manager.note(this, problem);
    } else {
      bytesDone = Math.min(bytesTotal, bytesDone + m.ref.plainLength(m.next));
      m.next++;
      if (finished) {
        moves.poll();
        manager.fileMoved(this, m.arriving);
      }
    }
    manager.transfer(this, moves.size(), bytesDone, bytesTotal, -1);
  }

  static boolean validId(String id) {
    try {
      return UUID.fromString(id).toString().equals(id);
    } catch (IllegalArgumentException e) {
      return false;
    }
  }
}
