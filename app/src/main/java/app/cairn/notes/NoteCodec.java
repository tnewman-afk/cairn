package app.cairn.notes;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** All metadata, including titles, IDs, timestamps and pin state, lives inside the ciphertext. */
public final class NoteCodec {
  private NoteCodec() {}

  public static final int MAX_NOTES = 3000, MAX_TITLE = 240, MAX_BODY = 262144;

  private static void string(DataOutputStream out, String s, int max) throws IOException {
    if (s.length() > max) throw new IOException("Note is too long");
    byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
    try {
      out.writeInt(bytes.length);
      out.write(bytes);
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
  }

  private static String string(DataInputStream in, int max) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > max * 4 || n > in.available()) throw new IOException("Invalid text length");
    byte[] b = new byte[n];
    in.readFully(b);
    try {
      String result =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(b))
              .toString();
      if (result.length() > max) throw new IOException("Text limit");
      return result;
    } finally {
      Arrays.fill(b, (byte) 0);
    }
  }

  static final class WipeBuffer extends ByteArrayOutputStream {
    void wipe() {
      Arrays.fill(buf, (byte) 0);
      reset();
    }
  }

  public static final int VERSION = -20261021, MAX_ATTACHMENT = 1024 * 1024, MAX_ATTACHMENTS = 100, MAX_FIELD = 16384;
  private static final Set<String> TYPES =
      new HashSet<>(
          Arrays.asList("note", "login", "card", "identity", "document", "custom", "folder", "authenticator"));

  private static int count(DataInputStream in, int max) throws IOException {
    int n = in.readInt();
    if (n < 0 || n > max) throw new IOException("Invalid count");
    return n;
  }

  private static String uuid(String id) throws IOException {
    try {
      if (!UUID.fromString(id).toString().equals(id)) throw new IllegalArgumentException();
      return id;
    } catch (IllegalArgumentException e) {
      throw new IOException("Invalid ID");
    }
  }

  /** One record in the expanded format. The same bytes identify a record during sync. */
  static void writeRecord(DataOutputStream o, Note n) throws IOException {
    uuid(n.id);
    if (!TYPES.contains(n.type)
        || n.modified < 0
        || n.trashedAt < 0
        || n.passwordChanged < 0) throw new IOException("Invalid item");
    string(o, n.id, 36);
    string(o, n.title, MAX_TITLE);
    string(o, n.body, MAX_BODY);
    o.writeLong(n.modified);
    o.writeBoolean(n.pinned);
    string(o, n.type, 20);
    string(o, n.folder, 240);
    string(o, n.tags, 1024);
    o.writeLong(n.trashedAt);
    o.writeLong(n.passwordChanged);
    if (n.fields.size() > 64 || n.history.size() > 10 || n.attachments.size() > MAX_ATTACHMENTS)
      throw new IOException("Item limit");
    o.writeInt(n.fields.size());
    for (Map.Entry<String, String> e : n.fields.entrySet()) {
      if (e.getKey().isEmpty()) throw new IOException("Empty field");
      string(o, e.getKey(), 240);
      string(o, e.getValue(), MAX_FIELD);
    }
    o.writeInt(n.history.size());
    for (Note.Revision r : n.history) {
      if (r.when < 0) throw new IOException("History date");
      string(o, r.value, MAX_FIELD);
      o.writeLong(r.when);
    }
    o.writeInt(n.attachments.size());
    Set<String> aids = new HashSet<>();
    for (Note.Attachment a : n.attachments) {
      uuid(a.id);
      if (!aids.add(a.id) || a.data.length > MAX_ATTACHMENT)
        throw new IOException("Attachment limit");
      string(o, a.id, 36);
      string(o, a.name, 240);
      string(o, a.mime, 240);
      o.writeInt(a.data.length);
      o.write(a.data);
    }
  }

  static Note readRecord(DataInputStream in, boolean modern) throws IOException {
    String id = uuid(string(in, 36));
    String title = string(in, MAX_TITLE), body = string(in, MAX_BODY);
    long time = in.readLong();
    int pin = in.readUnsignedByte();
    if (time < 0 || pin > 1) throw new IOException("Invalid metadata");
    Note n = new Note(id, title, body, time, pin == 1);
    try {
      if (modern) readExpanded(in, n);
      return n;
    } catch (IOException | RuntimeException e) {
      n.clear();
      throw e;
    }
  }

  private static void readExpanded(DataInputStream in, Note n) throws IOException {
    n.type = string(in, 20);
    if (!TYPES.contains(n.type)) throw new IOException("Unknown item type");
    n.folder = string(in, 240);
    n.tags = string(in, 1024);
    n.trashedAt = in.readLong();
    n.passwordChanged = in.readLong();
    if (n.trashedAt < 0 || n.passwordChanged < 0) throw new IOException("Invalid date");
    int fields = count(in, 64);
    for (int j = 0; j < fields; j++) {
      String k = string(in, 240), v = string(in, MAX_FIELD);
      if (k.isEmpty() || n.fields.put(k, v) != null)
        throw new IOException("Duplicate/empty field");
    }
    int history = count(in, 10);
    for (int j = 0; j < history; j++) {
      String v = string(in, MAX_FIELD);
      long when = in.readLong();
      if (when < 0) throw new IOException("Invalid history date");
      n.history.add(new Note.Revision(v, when));
    }
    int attachments = count(in, MAX_ATTACHMENTS);
    Set<String> aids = new HashSet<>();
    for (int j = 0; j < attachments; j++) {
      String aid = uuid(string(in, 36)), name = string(in, 240), mime = string(in, 240);
      if (!aids.add(aid)) throw new IOException("Duplicate attachment");
      int len = count(in, MAX_ATTACHMENT);
      if (len > in.available()) throw new IOException("Truncated attachment");
      byte[] data = new byte[len];
      in.readFully(data);
      n.attachments.add(new Note.Attachment(aid, name, mime, data));
    }
  }

  /** A single record on its own, as sent over sync and hashed for comparison. */
  public static byte[] recordBytes(Note n) throws IOException {
    WipeBuffer b = new WipeBuffer();
    try {
      writeRecord(new DataOutputStream(b), n);
      return b.toByteArray();
    } finally {
      b.wipe();
    }
  }

  public static Note parseRecord(byte[] bytes) throws IOException {
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    Note n = readRecord(in, true);
    if (in.available() != 0) {
      n.clear();
      throw new IOException("Trailing record data");
    }
    return n;
  }

  public static byte[] encode(List<Note> notes) throws IOException {
    if (notes.size() > MAX_NOTES) throw new IOException("Too many records");
    WipeBuffer b = new WipeBuffer();
    try {
      DataOutputStream o = new DataOutputStream(b);
      o.writeInt(VERSION);
      o.writeInt(notes.size());
      Set<String> ids = new HashSet<>();
      for (Note n : notes) {
        if (!ids.add(n.id)) throw new IOException("Invalid item");
        writeRecord(o, n);
        if (b.size() > VaultCrypto.MAX_FILE - VaultCrypto.HEADER - 16)
          throw new IOException("Vault is full");
      }
      return b.toByteArray();
    } finally {
      b.wipe();
    }
  }

  public static List<Note> decode(byte[] bytes) throws IOException {
    if (bytes.length > VaultCrypto.MAX_FILE) throw new IOException("Vault is too large");
    DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
    int marker = in.readInt();
    boolean modern = marker == VERSION;
    int size = modern ? count(in, MAX_NOTES) : marker;
    if (size < 0 || size > MAX_NOTES) throw new IOException("Invalid count");
    List<Note> notes = new ArrayList<>();
    Set<String> ids = new HashSet<>();
    try {
      for (int i = 0; i < size; i++) {
        Note n = readRecord(in, modern);
        if (!ids.add(n.id)) {
          n.clear();
          throw new IOException("Duplicate ID");
        }
        notes.add(n);
      }
      if (in.available() != 0) throw new IOException("Trailing vault data");
      return notes;
    } catch (IOException | RuntimeException e) {
      notes.forEach(Note::clear);
      throw e;
    }
  }
}
