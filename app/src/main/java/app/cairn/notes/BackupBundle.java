package app.cairn.notes;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.LongConsumer;

/**
 * An encrypted backup that carries attached files. It is the encrypted vault followed by each
 * encrypted file as stored; the keys for the files are inside the vault. Without files a backup
 * stays a plain vault file, which older versions can open too. Shared with {@code bundle.rs}.
 */
final class BackupBundle {
  private BackupBundle() {}

  private static final byte[] MAGIC = "CAIRNBK1".getBytes(StandardCharsets.US_ASCII);

  static long size(byte[] vault, List<FileVault.Ref> refs, FileVault files) {
    long total = vault.length;
    for (FileVault.Ref r : refs) if (files.has(r)) total += r.sealedLength();
    return total;
  }

  /** Returns how many attached files were not on this device and so are missing from the backup. */
  static int write(OutputStream to, byte[] vault, List<FileVault.Ref> refs, FileVault files, LongConsumer progress)
      throws IOException {
    int missing = 0;
    List<FileVault.Ref> present = new ArrayList<>();
    for (FileVault.Ref r : refs)
      if (files.has(r)) present.add(r);
      else missing++;
    if (present.isEmpty()) {
      to.write(vault);
      to.flush();
      return missing;
    }
    DataOutputStream out = new DataOutputStream(new BufferedOutputStream(to, 1 << 16));
    out.write(MAGIC);
    out.writeInt(vault.length);
    out.write(vault);
    long done = vault.length;
    byte[] buffer = new byte[1 << 16];
    for (FileVault.Ref r : present) {
      out.writeByte(1);
      out.write(FileVault.idBytes(r.id));
      out.writeLong(r.sealedLength());
      try (InputStream in = new FileInputStream(files.complete(r.id))) {
        long left = r.sealedLength();
        while (left > 0) {
          if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Cancelled");
          int n = in.read(buffer, 0, (int) Math.min(buffer.length, left));
          if (n < 0) throw new EOFException("A file changed during the backup");
          out.write(buffer, 0, n);
          left -= n;
          done += n;
          progress.accept(done);
        }
      }
    }
    out.writeByte(0);
    out.flush();
    return missing;
  }

  /**
   * Reads a backup of either kind. Files are stored under their own IDs and stay unreadable until
   * the vault is unlocked; ones no record refers to are removed after the next unlock.
   */
  static byte[] read(InputStream from, FileVault files, LongConsumer progress) throws IOException {
    PushbackInputStream in = new PushbackInputStream(new BufferedInputStream(from, 1 << 16), 8);
    byte[] start = new byte[8];
    int have = 0;
    for (int n; have < 8 && (n = in.read(start, have, 8 - have)) > 0; ) have += n;
    in.unread(start, 0, have);
    if (!Arrays.equals(start, MAGIC)) return VaultStore.readBounded(in);
    DataInputStream data = new DataInputStream(in);
    data.readFully(start);
    int length = data.readInt();
    if (length < 0 || length > VaultCrypto.MAX_FILE) throw new IOException("Invalid vault size");
    byte[] vault = new byte[length];
    data.readFully(vault);
    VaultCrypto.validate(vault);
    long done = length;
    for (int kind; (kind = data.readUnsignedByte()) != 0; ) {
      if (kind != 1) throw new IOException("Unknown backup entry");
      String id = new UUID(data.readLong(), data.readLong()).toString();
      long size = data.readLong();
      if (size < FileVault.HEADER + FileVault.TAG
          || size > FileVault.MAX_SIZE + FileVault.HEADER + (FileVault.MAX_SIZE / FileVault.CHUNK + 1) * FileVault.TAG)
        throw new IOException("Invalid file size");
      if (files.complete(id).exists()) {
        // This device already has the file. Never replace a stored one from a backup.
        for (long left = size; left > 0; ) {
          long n = data.skip(left);
          if (n <= 0) {
            data.readByte();
            n = 1;
          }
          left -= n;
        }
      } else files.adopt(id, data, size);
      done += size;
      progress.accept(done);
    }
    return vault;
  }
}
