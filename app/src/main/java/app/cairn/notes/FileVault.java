package app.cairn.notes;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.LongConsumer;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Attached files, each encrypted under its own random key and stored beside the vault. Only the
 * reference (ID, size and key) lives in the vault, so files can be far larger than the vault, are
 * never held whole in memory and need no re-encryption when the master password changes.
 *
 * <p>Layout, shared with the desktop's {@code files.rs}: a 24-byte header (magic and file ID) and
 * then 1 MiB chunks sealed with AES-256-GCM. The nonce holds the chunk number and a last-chunk
 * flag and the header is authenticated, so chunks cannot be reordered, dropped or moved between
 * files. A partial download is a file with fewer chunks and resumes at the next one.
 */
final class FileVault {
  static final int CHUNK = 1024 * 1024, TAG = 16, HEADER = 24;
  static final long MAX_SIZE = 16L * 1024 * 1024 * 1024;
  /** Space left free on the device when files arrive by sync. */
  static final long RESERVE = 256L * 1024 * 1024;
  private static final byte[] MAGIC = "CFILE001".getBytes(StandardCharsets.US_ASCII);
  static final int REFERENCE = 48;
  private static final SecureRandom RANDOM = new SecureRandom();

  private final File dir;

  FileVault(File dir) {
    this.dir = dir;
  }

  /** Where a file's contents are and the key that opens them. */
  static final class Ref {
    final String id;
    final long size;
    final byte[] key;

    Ref(String id, long size, byte[] key) {
      this.id = id;
      this.size = size;
      this.key = key;
    }

    int chunks() {
      return size == 0 ? 1 : (int) ((size + CHUNK - 1) / CHUNK);
    }

    int plainLength(int index) {
      return index < chunks() - 1 ? CHUNK : (int) (size - (long) index * CHUNK);
    }

    long sealedLength() {
      return HEADER + size + (long) chunks() * TAG;
    }
  }

  /** The stored file behind an attachment, or null for a small one kept inside the vault. */
  static Ref ref(Note.Attachment a) {
    if (a.data.length != REFERENCE) return null;
    for (int i = 0; i < MAGIC.length; i++) if (a.data[i] != MAGIC[i]) return null;
    long size = ByteBuffer.wrap(a.data, 8, 8).getLong();
    if (size < 0 || size > MAX_SIZE) return null;
    return new Ref(a.id, size, Arrays.copyOfRange(a.data, 16, REFERENCE));
  }

  static long size(Note.Attachment a) {
    Ref r = ref(a);
    return r == null ? a.data.length : r.size;
  }

  static List<Ref> refs(Collection<Note> notes) {
    List<Ref> out = new ArrayList<>();
    for (Note n : notes)
      for (Note.Attachment a : n.attachments) {
        Ref r = ref(a);
        if (r != null) out.add(r);
      }
    return out;
  }

  static Note.Attachment attachment(Ref r, String name, String mime) {
    ByteBuffer b = ByteBuffer.allocate(REFERENCE);
    b.put(MAGIC).putLong(r.size).put(r.key);
    return new Note.Attachment(r.id, name, mime, b.array());
  }

  static byte[] idBytes(String id) {
    UUID u = UUID.fromString(id);
    return ByteBuffer.allocate(16).putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits()).array();
  }

  private static byte[] header(String id) {
    return ByteBuffer.allocate(HEADER).put(MAGIC).put(idBytes(id)).array();
  }

  private static byte[] crypt(int mode, String id, byte[] key, int index, boolean last, byte[] data, int length)
      throws IOException {
    try {
      byte[] nonce = ByteBuffer.allocate(12).put(new byte[7]).putInt(index).put((byte) (last ? 1 : 0)).array();
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
      c.updateAAD(header(id));
      return c.doFinal(data, 0, length);
    } catch (GeneralSecurityException e) {
      throw new IOException("This file is damaged", e);
    }
  }

  static byte[] seal(String id, byte[] key, int index, boolean last, byte[] plain, int length) throws IOException {
    return crypt(Cipher.ENCRYPT_MODE, id, key, index, last, plain, length);
  }

  File complete(String id) {
    return new File(dir, id + ".bin");
  }

  private File partial(String id) {
    return new File(dir, id + ".part");
  }

  boolean has(Ref r) {
    return complete(r.id).length() == r.sealedLength();
  }

  /** Chunks already stored, for showing progress and resuming a download. */
  int received(Ref r) {
    if (has(r)) return r.chunks();
    long n = partial(r.id).length() - HEADER;
    return n <= 0 ? 0 : (int) Math.min(r.chunks() - 1, n / (CHUNK + TAG));
  }

  long freeSpace() {
    dir.mkdirs();
    return dir.getUsableSpace();
  }

  private void prepare() throws IOException {
    if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())
      throw new IOException("Private storage is unavailable");
  }

  private static int fill(InputStream in, byte[] buffer) throws IOException {
    int have = 0;
    while (have < buffer.length) {
      int n = in.read(buffer, have, buffer.length - have);
      if (n < 0) break;
      have += n;
    }
    return have;
  }

  private static void interrupted() throws IOException {
    if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
  }

  /** Encrypts a stream into a new file. Nothing is left behind when it fails or is interrupted. */
  Ref add(InputStream in, LongConsumer progress) throws IOException {
    prepare();
    String id = UUID.randomUUID().toString();
    byte[] key = new byte[32];
    RANDOM.nextBytes(key);
    File part = partial(id);
    byte[] now = new byte[CHUNK], next = new byte[CHUNK];
    boolean done = false;
    try (FileOutputStream file = new FileOutputStream(part)) {
      OutputStream out = new BufferedOutputStream(file, 1 << 16);
      out.write(header(id));
      long size = 0;
      int have = fill(in, now), index = 0;
      while (true) {
        interrupted();
        int ahead = have == CHUNK ? fill(in, next) : 0;
        boolean last = ahead == 0;
        out.write(seal(id, key, index++, last, now, have));
        size += have;
        if (size > MAX_SIZE) throw new IOException("Files can be up to 16 GB");
        progress.accept(size);
        if (last) break;
        byte[] swap = now;
        now = next;
        next = swap;
        have = ahead;
      }
      out.flush();
      file.getFD().sync();
      file.close();
      commit(id);
      done = true;
      return new Ref(id, size, key);
    } finally {
      Arrays.fill(now, (byte) 0);
      Arrays.fill(next, (byte) 0);
      if (!done) part.delete();
    }
  }

  private void commit(String id) throws IOException {
    if (partial(id).renameTo(complete(id))) return;
    partial(id).delete();
    throw new IOException("Could not store the file");
  }

  private static long offset(int index) {
    return HEADER + (long) index * (CHUNK + TAG);
  }

  /** One encrypted chunk as stored, for sync and backups. */
  byte[] sealed(Ref r, int index) throws IOException {
    if (index < 0 || index >= r.chunks()) throw new IOException("Invalid chunk");
    try (RandomAccessFile f = new RandomAccessFile(complete(r.id), "r")) {
      f.seek(offset(index));
      byte[] b = new byte[r.plainLength(index) + TAG];
      f.readFully(b);
      return b;
    }
  }

  /** One decrypted chunk. The caller wipes it. */
  byte[] chunk(Ref r, int index) throws IOException {
    byte[] b = sealed(r, index);
    return crypt(Cipher.DECRYPT_MODE, r.id, r.key, index, index == r.chunks() - 1, b, b.length);
  }

  /**
   * Adds the next chunk of a file arriving from another device, after checking that it opens with
   * the file's key. Returns true when the file is complete.
   */
  synchronized boolean receive(Ref r, int index, byte[] sealed) throws IOException {
    prepare();
    if (has(r)) return true;
    if (index != received(r) || sealed.length != r.plainLength(index) + TAG)
      throw new IOException("Unexpected chunk");
    boolean last = index == r.chunks() - 1;
    Arrays.fill(crypt(Cipher.DECRYPT_MODE, r.id, r.key, index, last, sealed, sealed.length), (byte) 0);
    try (RandomAccessFile f = new RandomAccessFile(partial(r.id), "rw")) {
      if (index == 0) {
        f.setLength(0);
        f.write(header(r.id));
      }
      f.setLength(offset(index));
      f.seek(offset(index));
      f.write(sealed);
      if (last) f.getFD().sync();
    }
    if (last) commit(r.id);
    return last;
  }

  /** Writes the decrypted contents to a destination the person chose. */
  void export(Ref r, OutputStream out, LongConsumer progress) throws IOException {
    long done = 0;
    for (int i = 0; i < r.chunks(); i++) {
      interrupted();
      byte[] plain = chunk(r, i);
      try {
        out.write(plain);
        done += plain.length;
        progress.accept(done);
      } finally {
        Arrays.fill(plain, (byte) 0);
      }
    }
    out.flush();
  }

  /** Small files whole, for previews. The caller wipes the result. */
  byte[] contents(Ref r, int max) throws IOException {
    if (r.size > max) throw new IOException("This file is too large to preview");
    ByteBuffer out = ByteBuffer.allocate((int) r.size);
    for (int i = 0; i < r.chunks(); i++) {
      byte[] plain = chunk(r, i);
      out.put(plain);
      Arrays.fill(plain, (byte) 0);
    }
    return out.array();
  }

  /** Stores an already encrypted file from a backup. Its contents are checked whenever read. */
  void adopt(String id, InputStream in, long length) throws IOException {
    prepare();
    File part = partial(id);
    boolean done = false;
    try (FileOutputStream out = new FileOutputStream(part)) {
      byte[] buffer = new byte[1 << 16];
      for (long left = length; left > 0; ) {
        interrupted();
        int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
        if (n < 0) throw new EOFException("The backup is incomplete");
        out.write(buffer, 0, n);
        left -= n;
      }
      out.getFD().sync();
      done = true;
    } finally {
      if (!done) part.delete();
    }
    commit(id);
  }

  void delete(String id) {
    complete(id).delete();
    partial(id).delete();
  }

  /** Removes files no record refers to any more. Run right after unlocking, before any import. */
  void sweep(Collection<Note> notes) {
    Set<String> keep = new HashSet<>();
    for (Ref r : refs(notes)) keep.add(r.id);
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      String name = f.getName();
      int dot = name.lastIndexOf('.');
      if (dot < 0 || !keep.contains(name.substring(0, dot))) f.delete();
    }
  }

  static String readable(long bytes) {
    if (bytes < 1024) return bytes + (bytes == 1 ? " byte" : " bytes");
    String[] units = {"KB", "MB", "GB"};
    double value = bytes;
    int unit = -1;
    do {
      value /= 1024;
      unit++;
    } while (value >= 1023.95 && unit < 2);
    return String.format(Locale.getDefault(), value < 10 ? "%.1f %s" : "%.0f %s", value, units[unit]);
  }
}
