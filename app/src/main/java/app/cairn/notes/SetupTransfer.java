package app.cairn.notes;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Existing-vault onboarding. Never sends a password, derived key, or another device's identity. */
final class SetupTransfer implements AutoCloseable {
  static final int PORT = 47813;

  interface Listener {
    void code(String name, String digits, Consumer<Boolean> answer);

    void received(byte[] sealed, SyncState identity);

    void done();

    void error(String message);
  }

  static final class Snapshot {
    final byte[] sealed;
    final TreeMap<String, byte[]> base;

    Snapshot(byte[] sealed, TreeMap<String, byte[]> base) {
      this.sealed = sealed;
      this.base = base;
    }
  }

  interface Source {
    Snapshot backup() throws Exception;

    void paired(SyncState.Peer peer) throws Exception;
  }

  private final Listener listener;
  private final List<SyncLink> links = new CopyOnWriteArrayList<>();
  private volatile boolean closed;
  private ServerSocket server;
  private ScheduledExecutorService timer =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            Thread t = new Thread(r, "cairn-setup-timer");
            t.setDaemon(true);
            return t;
          });
  int port;

  SetupTransfer(Listener listener) {
    this.listener = listener;
  }

  private void launch(Runnable r) {
    Thread t = new Thread(r, "cairn-setup");
    t.setDaemon(true);
    t.start();
  }

  private static byte[] text(int kind, String name) {
    byte[] n = name.substring(0, Math.min(60, name.length())).getBytes(StandardCharsets.UTF_8);
    byte[] out = new byte[n.length + 1];
    out[0] = (byte) kind;
    System.arraycopy(n, 0, out, 1, n.length);
    return out;
  }

  private static String name(byte[] b, int kind) throws IOException {
    if (b.length < 1 || b.length > 241 || b[0] != kind)
      throw new IOException("Invalid setup message");
    return new String(b, 1, b.length - 1, StandardCharsets.UTF_8);
  }

  private static byte[] hash(byte[] b, int kind) throws IOException {
    if (b.length != 33 || b[0] != kind) throw new IOException("Invalid setup message");
    return Arrays.copyOfRange(b, 1, 33);
  }

  private static void sendHash(NoiseXX.Channel c, int kind, byte[] h) throws IOException {
    byte[] b = new byte[33];
    b[0] = (byte) kind;
    System.arraycopy(h, 0, b, 1, 32);
    c.send(b);
  }

  private static byte[] commit(byte[] n) {
    return SyncMerge.sha256("cairn-setup-commit".getBytes(StandardCharsets.US_ASCII), n);
  }

  private void approve(NoiseXX.Channel c, String name, String code) throws Exception {
    BlockingQueue<Boolean> answer = new ArrayBlockingQueue<>(1);
    listener.code(name, code, b -> answer.offer(b));
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
    Boolean yes = null;
    while (!closed && yes == null && System.nanoTime() < until)
      yes = answer.poll(200, TimeUnit.MILLISECONDS);
    c.send(new byte[] {(byte) (Boolean.TRUE.equals(yes) && !closed ? 45 : 46)});
    if (!Boolean.TRUE.equals(yes) || closed) throw new IOException("Transfer cancelled");
    if (!Arrays.equals(c.receive(), new byte[] {45}))
      throw new IOException("The other device declined the transfer");
  }

  void receive(String address, String deviceName, SyncLink.Connector connector) {
    launch(
        () -> {
          NoiseXX.Channel c = null;
          SyncState state = SyncState.generate(deviceName);
          try {
            String host = address;
            int p = PORT;
            if (!address.startsWith("bt:")) {
              int colon = address.lastIndexOf(':');
              if (colon > 0) {
                host = address.substring(0, colon);
                p = Integer.parseInt(address.substring(colon + 1));
              }
              if (p < 1 || p > 65535) throw new IOException("Invalid port");
            }
            SyncLink link = connector.connect(host, p, true);
            links.add(link);
            if (closed) throw new IOException("Transfer cancelled");
            link.timeout(15000);
            InputStream in = new BufferedInputStream(link.input());
            OutputStream out = new BufferedOutputStream(link.output());
            NoiseXX hs = new NoiseXX(state.secret, null);
            NoiseXX.writeFrame(out, hs.message1());
            byte[] remote = hs.readMessage2(NoiseXX.readFrame(new DataInputStream(in)));
            NoiseXX.writeFrame(out, hs.message3());
            byte[] transcript = hs.handshakeHash();
            c = new NoiseXX.Channel(hs.split(), in, out);
            link.timeout(125000);
            c.send(text(40, deviceName));
            String who = name(c.receive(), 41);
            byte[] commitment = hash(c.receive(), 42), mine = NoiseXX.generatePrivate();
            sendHash(c, 43, mine);
            byte[] theirs = hash(c.receive(), 44);
            if (!MessageDigest.isEqual(commit(theirs), commitment))
              throw new IOException("Pairing check failed");
            approve(c, who, SyncClient.pairingCode(transcript, mine, theirs));
            byte[] payload = c.receive();
            if (payload.length < 2 || payload[0] != 47 || payload.length > VaultCrypto.MAX_FILE + 1)
              throw new IOException("Invalid transferred vault");
            byte[] sealed = Arrays.copyOfRange(payload, 1, payload.length);
            VaultCrypto.salt(sealed);
            SyncState.Peer peer = new SyncState.Peer();
            peer.key = remote;
            peer.name = who;
            peer.host = link.remoteHost();
            peer.port = SyncClient.PORT;
            peer.bluetooth = link.remoteBluetooth();
            state.peers.add(peer);
            state.bluetoothEnabled = !peer.bluetooth.isEmpty();
            c.send(new byte[] {48});
            if (!closed) {
              listener.received(sealed, state);
              state = null;
            }
          } catch (Exception e) {
            if (!closed)
              listener.error(e.getMessage() == null ? "Transfer did not finish" : e.getMessage());
          } finally {
            if (state != null) state.wipe();
            if (c != null) c.wipe();
            close();
          }
        });
  }

  void offer(SyncState identity, Source source) throws IOException {
    server = new ServerSocket();
    server.setReuseAddress(true);
    try {
      server.bind(new InetSocketAddress(PORT));
    } catch (IOException e) {
      server.bind(new InetSocketAddress(0));
    }
    port = server.getLocalPort();
    timer.schedule(this::close, 120, TimeUnit.SECONDS);
    launch(
        () -> {
          try {
            while (!closed) {
              Socket s = server.accept();
              if (!SyncClient.allowed(s.getInetAddress())) {
                s.close();
                continue;
              }
              serve(SyncLink.tcp(s), identity, source);
            }
          } catch (IOException e) {
            if (!closed) listener.error("Could not accept the transfer connection");
          }
        });
  }

  synchronized void serve(SyncLink link, SyncState identity, Source source) {
    NoiseXX.Channel c = null;
    try {
      if (closed) {
        link.close();
        return;
      }
      links.add(link);
      link.timeout(15000);
      InputStream in = new BufferedInputStream(link.input());
      OutputStream out = new BufferedOutputStream(link.output());
      NoiseXX hs = new NoiseXX(identity.secret, null);
      NoiseXX.writeFrame(out, hs.respondMessage1(NoiseXX.readFrame(new DataInputStream(in))));
      byte[] remote = hs.readMessage3(NoiseXX.readFrame(new DataInputStream(in))),
          transcript = hs.handshakeHash();
      byte[][] keys = hs.split();
      c = new NoiseXX.Channel(new byte[][] {keys[1], keys[0]}, in, out);
      link.timeout(125000);
      String who = name(c.receive(), 40);
      c.send(text(41, identity.name));
      byte[] mine = NoiseXX.generatePrivate();
      sendHash(c, 42, commit(mine));
      byte[] theirs = hash(c.receive(), 43);
      sendHash(c, 44, mine);
      approve(c, who, SyncClient.pairingCode(transcript, theirs, mine));
      Snapshot snapshot = source.backup();
      byte[] sealed = snapshot.sealed;
      byte[] b = new byte[sealed.length + 1];
      b[0] = 47;
      System.arraycopy(sealed, 0, b, 1, sealed.length);
      c.send(b);
      if (!Arrays.equals(c.receive(), new byte[] {48}))
        throw new IOException("Transfer was not received");
      SyncState.Peer peer = new SyncState.Peer();
      peer.key = remote;
      peer.name = who;
      peer.host = link.remoteHost();
      peer.port = SyncClient.PORT;
      peer.bluetooth = link.remoteBluetooth();
      peer.base = new TreeMap<>(snapshot.base);
      source.paired(peer);
      listener.done();
      close();
    } catch (Exception e) {
      if (!closed)
        listener.error(e.getMessage() == null ? "Transfer did not finish" : e.getMessage());
    } finally {
      if (c != null) c.wipe();
      links.remove(link);
      try {
        link.close();
      } catch (IOException ignored) {
      }
    }
  }

  public void close() {
    closed = true;
    timer.shutdownNow();
    if (server != null)
      try {
        server.close();
      } catch (IOException ignored) {
      }
    for (SyncLink link : links)
      try {
        link.close();
      } catch (IOException ignored) {
      }
    links.clear();
  }
}
