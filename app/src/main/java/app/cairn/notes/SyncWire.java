package app.cairn.notes;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/**
 * Sync messages inside the encrypted channel, laid out like the desktop's {@code wire.rs}: one type
 * byte, then big-endian fields. Strings are an int length and strict UTF-8; records and hashes are
 * byte arrays.
 */
final class SyncWire {
  private SyncWire() {}

  /** 2 adds attached files and login-code items; both devices must understand them. */
  static final int PROTOCOL = 2;
  static final int HELLO = 1, PAIR_COMMIT = 2, PAIR_NONCE = 3, PAIR_CONFIRM = 4, PAIR_REJECT = 5;
  static final int GET_MANIFEST = 6, MANIFEST = 7, GET_RECORDS = 8, RECORDS = 9, APPLY = 10;
  static final int APPLIED = 11, CHANGED = 12, PING = 13, PONG = 14, LOCKED = 15, ERROR = 16;
  static final int GET_FILES = 17, FILES = 18, GET_CHUNK = 19, CHUNK = 20, PUT_CHUNK = 21;
  static final int CHUNK_STORED = 22, SYNCED = 23;
  private static final int MAX_ITEMS = 6000, MAX_FILES = 300_000;

  /** A decoded message. Only the fields used by its type are set. */
  static final class Msg {
    final int type;
    int protocol;
    String text = "";
    boolean flag;
    long version;
    byte[] hash;
    /** The file and chunk a transfer message is about. */
    String id = "";
    int index;
    byte[] data;
    /** Files a device still needs, with the next chunk it wants. */
    final Map<String, Integer> wanted = new LinkedHashMap<>();
    final List<String> ids = new ArrayList<>();
    final List<byte[]> hashes = new ArrayList<>();
    final List<byte[]> records = new ArrayList<>();

    Msg(int type) {
      this.type = type;
    }

    void wipe() {
      for (byte[] r : records) Arrays.fill(r, (byte) 0);
    }
  }

  private static void string(DataOutputStream o, String s) throws IOException {
    byte[] b = s.getBytes(StandardCharsets.UTF_8);
    o.writeInt(b.length);
    o.write(b);
  }

  private static String string(DataInputStream in, int max) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > max * 4 || n > in.available()) throw new IOException("Invalid text");
    byte[] b = new byte[n];
    in.readFully(b);
    String s =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(b))
            .toString();
    if (s.length() > max) throw new IOException("Text limit");
    return s;
  }

  private static int count(DataInputStream in) throws IOException {
    return count(in, MAX_ITEMS);
  }

  private static int count(DataInputStream in, int max) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > max) throw new IOException("Invalid count");
    return n;
  }

  private static byte[] hash(DataInputStream in) throws IOException {
    byte[] h = new byte[32];
    in.readFully(h);
    return h;
  }

  private static byte[] blob(DataInputStream in) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > VaultCrypto.MAX_FILE || n > in.available()) throw new IOException("Invalid data");
    byte[] b = new byte[n];
    in.readFully(b);
    return b;
  }

  static byte[] hello(String name, boolean pairing) throws IOException {
    return build(HELLO, o -> {
      o.writeInt(PROTOCOL);
      string(o, name);
      o.writeBoolean(pairing);
    });
  }

  static byte[] hashMessage(int type, byte[] h) throws IOException {
    return build(type, o -> o.write(h));
  }

  static byte[] simple(int type) throws IOException {
    return build(type, o -> {});
  }

  static byte[] getRecords(List<String> ids) throws IOException {
    return build(GET_RECORDS, o -> {
      o.writeInt(ids.size());
      for (String id : ids) string(o, id);
    });
  }

  static byte[] manifest(long version, Map<String, byte[]> entries) throws IOException {
    return build(MANIFEST, o -> {
      o.writeLong(version);
      o.writeInt(entries.size());
      for (Map.Entry<String, byte[]> e : entries.entrySet()) {
        string(o, e.getKey());
        o.write(e.getValue());
      }
    });
  }

  static byte[] records(List<Note> notes) throws IOException {
    return build(RECORDS, o -> {
      o.writeInt(notes.size());
      for (Note n : notes) writeRecord(o, n);
    });
  }

  static byte[] apply(long ifVersion, List<Note> upserts, List<String> deletes) throws IOException {
    return build(APPLY, o -> {
      o.writeLong(ifVersion);
      o.writeInt(upserts.size());
      for (Note n : upserts) writeRecord(o, n);
      o.writeInt(deletes.size());
      for (String id : deletes) string(o, id);
    });
  }

  static byte[] applied(boolean ok, long version) throws IOException {
    return build(APPLIED, o -> {
      o.writeBoolean(ok);
      o.writeLong(version);
    });
  }

  static byte[] files(Collection<String> have, Map<String, Integer> wanted) throws IOException {
    return build(FILES, o -> {
      o.writeInt(have.size());
      for (String id : have) string(o, id);
      o.writeInt(wanted.size());
      for (Map.Entry<String, Integer> e : wanted.entrySet()) {
        string(o, e.getKey());
        o.writeInt(e.getValue());
      }
    });
  }

  static byte[] getChunk(String id, int index) throws IOException {
    return build(GET_CHUNK, o -> {
      string(o, id);
      o.writeInt(index);
    });
  }

  /** {@code type} is CHUNK or PUT_CHUNK. Empty data means the file is no longer available. */
  static byte[] chunk(int type, String id, int index, byte[] data) throws IOException {
    return build(type, o -> {
      string(o, id);
      o.writeInt(index);
      o.writeInt(data.length);
      o.write(data);
    });
  }

  /** Both vaults agreed when the computer's was at {@code version}, except for these records. */
  static byte[] synced(long version, Collection<String> except) throws IOException {
    return build(SYNCED, o -> {
      o.writeLong(version);
      o.writeInt(except.size());
      for (String id : except) string(o, id);
    });
  }

  static byte[] error(String message) throws IOException {
    return build(ERROR, o -> string(o, message));
  }

  private static void writeRecord(DataOutputStream o, Note n) throws IOException {
    byte[] b = NoteCodec.recordBytes(n);
    try {
      o.writeInt(b.length);
      o.write(b);
    } finally {
      Arrays.fill(b, (byte) 0);
    }
  }

  private interface Body {
    void write(DataOutputStream o) throws IOException;
  }

  private static byte[] build(int type, Body body) throws IOException {
    NoteCodec.WipeBuffer b = new NoteCodec.WipeBuffer();
    try {
      DataOutputStream o = new DataOutputStream(b);
      o.writeByte(type);
      body.write(o);
      return b.toByteArray();
    } finally {
      b.wipe();
    }
  }

  static Msg decode(byte[] bytes) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    Msg m = new Msg(in.readUnsignedByte());
    switch (m.type) {
      case HELLO:
        m.protocol = in.readInt();
        m.text = string(in, 240);
        m.flag = in.readUnsignedByte() == 1;
        break;
      case PAIR_COMMIT:
      case PAIR_NONCE:
        m.hash = hash(in);
        break;
      case MANIFEST:
        m.version = in.readLong();
        for (int i = 0, n = count(in); i < n; i++) {
          m.ids.add(string(in, 36));
          m.hashes.add(hash(in));
        }
        break;
      case GET_RECORDS:
        for (int i = 0, n = count(in); i < n; i++) m.ids.add(string(in, 36));
        break;
      case RECORDS:
        for (int i = 0, n = count(in); i < n; i++) m.records.add(blob(in));
        break;
      case APPLY:
        m.version = in.readLong();
        for (int i = 0, n = count(in); i < n; i++) m.records.add(blob(in));
        for (int i = 0, n = count(in); i < n; i++) m.ids.add(string(in, 36));
        break;
      case APPLIED:
        m.flag = in.readUnsignedByte() == 1;
        m.version = in.readLong();
        break;
      case FILES:
        for (int i = 0, n = count(in, MAX_FILES); i < n; i++) m.ids.add(string(in, 36));
        for (int i = 0, n = count(in, MAX_FILES); i < n; i++) {
          String id = string(in, 36);
          m.wanted.put(id, in.readInt());
        }
        break;
      case GET_CHUNK:
      case CHUNK:
      case PUT_CHUNK:
        m.id = string(in, 36);
        m.index = in.readInt();
        if (m.type != GET_CHUNK) m.data = blob(in);
        break;
      case SYNCED:
        m.version = in.readLong();
        for (int i = 0, n = count(in); i < n; i++) m.ids.add(string(in, 36));
        break;
      case CHUNK_STORED:
        m.flag = in.readUnsignedByte() == 1;
        break;
      case ERROR:
        m.text = string(in, 1000);
        break;
      case PAIR_CONFIRM:
      case PAIR_REJECT:
      case GET_MANIFEST:
      case GET_FILES:
      case CHANGED:
      case PING:
      case PONG:
      case LOCKED:
        break;
      default:
        throw new IOException("Unknown message");
    }
    if (in.available() != 0) throw new IOException("Trailing message data");
    return m;
  }
}
