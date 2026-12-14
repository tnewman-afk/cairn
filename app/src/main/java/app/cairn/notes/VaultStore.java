package app.cairn.notes;

import android.content.Context;
import android.util.AtomicFile;
import java.io.*;
import java.util.Arrays;

public final class VaultStore {
  private final AtomicFile file;

  public VaultStore(Context context) {
    this(context, "vault.cairn");
  }

  /** Another encrypted file in the same private, non-backed-up directory (sync.cairn). */
  public VaultStore(Context context, String name) {
    file = new AtomicFile(new File(context.getNoBackupFilesDir(), name));
  }

  public boolean exists() {
    return file.getBaseFile().exists() || new File(file.getBaseFile() + ".bak").exists();
  }

  public byte[] read() throws IOException {
    synchronized (VaultStore.class) {
      return readLocked();
    }
  }

  private byte[] readLocked() throws IOException {
    try (InputStream in = file.openRead()) {
      return readBounded(in);
    }
  }

  public static byte[] readBounded(InputStream in) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[8192];
    int n;
    while ((n = in.read(b)) != -1) {
      if (out.size() + n > VaultCrypto.MAX_FILE) throw new IOException("File is larger than 8 MiB");
      out.write(b, 0, n);
    }
    byte[] result = out.toByteArray();
    VaultCrypto.validate(result);
    return result;
  }

  public void write(byte[] encrypted) throws IOException {
    synchronized (VaultStore.class) {
      writeLocked(encrypted);
    }
  }

  private void writeLocked(byte[] encrypted) throws IOException {
    VaultCrypto.validate(encrypted);
    FileOutputStream out = null;
    boolean finished = false;
    try {
      out = file.startWrite();
      out.write(encrypted);
      out.getFD().sync();
      file.finishWrite(out);
      finished = true;
      // AtomicFile can log rename failures instead of throwing. Confirm the committed ciphertext.
      if (!Arrays.equals(read(), encrypted)) throw new IOException("Vault commit did not complete");
    } catch (IOException e) {
      if (out != null && !finished) file.failWrite(out);
      throw e;
    }
  }
}
