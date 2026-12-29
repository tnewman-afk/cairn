package app.cairn.notes;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * This phone's sync identity, paired computers and the merge base for each. It is stored as {@code
 * sync.cairn} in the vault's envelope and key, so it cannot be read while Cairn is locked. It never
 * enters backups or transfers: copying it would clone this phone's identity.
 */
final class SyncState {
  private static final byte[] MARKER = "CSYNC002".getBytes(StandardCharsets.US_ASCII);

  byte[] secret, publicKey;
  String name;
  boolean enabled = true;
  boolean bluetoothEnabled;
  final List<Peer> peers = new ArrayList<>();

  static final class Peer {
    byte[] key;
    String name = "", host = "", bluetooth = "";
    int port;
    long lastSync;
    TreeMap<String, byte[]> base = new TreeMap<>();

    /** Not stored: the last connection problem, for display. */
    String error = "";
  }

  static SyncState generate(String name) {
    SyncState s = new SyncState();
    s.secret = NoiseXX.generatePrivate();
    s.publicKey = NoiseXX.publicKey(s.secret);
    s.name = name;
    return s;
  }

  Peer peer(byte[] key) {
    for (Peer p : peers) if (Arrays.equals(p.key, key)) return p;
    return null;
  }

  private static void string(DataOutputStream o, String s) throws IOException {
    byte[] b = s.getBytes(StandardCharsets.UTF_8);
    o.writeInt(b.length);
    o.write(b);
  }

  private static String string(DataInputStream in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > 4096 || n > in.available()) throw new IOException("Invalid sync state");
    byte[] b = new byte[n];
    in.readFully(b);
    return new String(b, StandardCharsets.UTF_8);
  }

  byte[] encode() throws IOException {
    NoteCodec.WipeBuffer b = new NoteCodec.WipeBuffer();
    try {
      DataOutputStream o = new DataOutputStream(b);
      o.write(MARKER);
      o.write(secret);
      o.write(publicKey);
      string(o, name);
      o.writeBoolean(enabled);
      o.writeBoolean(bluetoothEnabled);
      o.writeInt(peers.size());
      for (Peer p : peers) {
        o.write(p.key);
        string(o, p.name);
        string(o, p.host);
        o.writeInt(p.port);
        string(o, p.bluetooth);
        o.writeLong(p.lastSync);
        o.writeInt(p.base.size());
        for (Map.Entry<String, byte[]> e : p.base.entrySet()) {
          string(o, e.getKey());
          o.write(e.getValue());
        }
      }
      return b.toByteArray();
    } finally {
      b.wipe();
    }
  }

  static SyncState decode(byte[] bytes) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    byte[] marker = new byte[8];
    in.readFully(marker);
    boolean v2 = Arrays.equals(marker, MARKER);
    if (!v2 && !Arrays.equals(marker, "CSYNC001".getBytes(StandardCharsets.US_ASCII)))
      throw new IOException("Not a sync state file");
    SyncState s = new SyncState();
    s.secret = new byte[32];
    in.readFully(s.secret);
    s.publicKey = new byte[32];
    in.readFully(s.publicKey);
    s.name = string(in);
    s.enabled = in.readUnsignedByte() == 1;
    s.bluetoothEnabled = v2 && in.readUnsignedByte() == 1;
    int peers = in.readInt();
    if (peers < 0 || peers > 64) throw new IOException("Invalid sync state");
    for (int i = 0; i < peers; i++) {
      Peer p = new Peer();
      p.key = new byte[32];
      in.readFully(p.key);
      p.name = string(in);
      p.host = string(in);
      p.port = in.readInt();
      if (v2) p.bluetooth = string(in);
      p.lastSync = in.readLong();
      int n = in.readInt();
      if (n < 0 || n > NoteCodec.MAX_NOTES * 2 || p.port < 0 || p.port > 65535)
        throw new IOException("Invalid sync state");
      for (int j = 0; j < n; j++) {
        String id = string(in);
        byte[] h = new byte[32];
        in.readFully(h);
        p.base.put(id, h);
      }
      s.peers.add(p);
    }
    if (in.available() != 0) throw new IOException("Invalid sync state");
    return s;
  }

  /** Short, comparable form of a device key, as shown on the desktop. */
  static String fingerprint(byte[] key) {
    byte[] d = SyncMerge.sha256("cairn-device".getBytes(StandardCharsets.US_ASCII), key);
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < 6; i++) {
      if (i > 0) s.append(':');
      s.append(String.format(Locale.ROOT, "%02X", d[i] & 255));
    }
    return s.toString();
  }

  /** The ID computers advertise on the network, to find a paired computer at a new address. */
  static String deviceId(byte[] key) {
    byte[] d = SyncMerge.sha256("cairn-device-id".getBytes(StandardCharsets.US_ASCII), key);
    StringBuilder s = new StringBuilder();
    for (int i = 0; i < 8; i++) s.append(String.format(Locale.ROOT, "%02x", d[i] & 255));
    return s.toString();
  }

  void wipe() {
    if (secret != null) Arrays.fill(secret, (byte) 0);
    for (Peer p : peers) p.base.clear();
  }
}
