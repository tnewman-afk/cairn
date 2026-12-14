package app.cairn.notes;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Authenticate the notebook even on first enrollment. Only the passkey subkey leaves verify(). */
final class MasterPasskeys implements AutoCloseable {
  static final String PENDING = "passkeys-rotation.cairnkeys";
  static final class Legacy extends Exception {}
  static final class WrongMaster extends Exception {}

  private final Context context;
  private final VaultStore file;
  private final byte[] salt;
  private final byte[] subkey;
  private byte[] snapshot;
  final Passkeys keys;

  private MasterPasskeys(Context context, byte[] salt, byte[] subkey, byte[] snapshot, Passkeys keys) {
    this.context = context;
    this.file = new VaultStore(context, Passkeys.FILE);
    this.salt = salt;
    this.subkey = subkey;
    this.snapshot = snapshot;
    this.keys = keys;
  }

  static byte[] derive(byte[] master) throws Exception {
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(master, "HmacSHA256"));
    return mac.doFinal("Cairn/local-passkeys/v1".getBytes(StandardCharsets.US_ASCII));
  }

  private static byte[] verify(byte[] vault, byte[] salt, char[] password) throws Exception {
    byte[] master = VaultCrypto.derive(password, salt);
    try {
      byte[] plain;
      try {
        plain = VaultCrypto.decrypt(vault, master);
      } catch (java.security.GeneralSecurityException invalid) {
        throw new WrongMaster();
      }
      Arrays.fill(plain, (byte) 0);
      return derive(master);
    } finally {
      Arrays.fill(master, (byte) 0);
    }
  }

  private static Passkeys decode(byte[] data, byte[] key) throws Exception {
    byte[] plain = VaultCrypto.decrypt(data, key);
    try { return Passkeys.decode(plain); }
    finally { Arrays.fill(plain, (byte) 0); }
  }

  private static byte[] seal(Passkeys keys, byte[] key, byte[] salt) throws Exception {
    byte[] plain = keys.encode();
    try { return VaultCrypto.encrypt(plain, key, salt); }
    finally { Arrays.fill(plain, (byte) 0); }
  }

  static MasterPasskeys open(Context context, char[] password, char[] previous) throws Exception {
    byte[] vault = new VaultStore(context).read();
    byte[] salt = VaultCrypto.salt(vault);
    byte[] key = verify(vault, salt, password);
    Passkeys keys = null;
    try {
      byte[] data;
      synchronized (VaultStore.class) {
        requireCurrent(context, salt);
        data = recover(context, salt, key);
      }
      boolean legacy = data != null && !Arrays.equals(VaultCrypto.salt(data), salt);
      if (data == null) keys = new Passkeys();
      else if (legacy) {
        try {
          keys = Passkeys.open(data, previous.length == 0 ? password : previous);
        } catch (java.security.GeneralSecurityException invalid) {
          throw new Legacy();
        }
      } else keys = decode(data, key);
      MasterPasskeys session = new MasterPasskeys(context, salt, key, data, keys);
      if (legacy) session.save();
      return session;
    } catch (Exception failure) {
      Arrays.fill(key, (byte) 0);
      if (keys != null) keys.close();
      throw failure;
    }
  }

  private static void requireCurrent(Context context, byte[] salt) throws Exception {
    if (!Arrays.equals(VaultCrypto.salt(new VaultStore(context).read()), salt))
      throw new IOException("Notebook changed");
  }

  void save() throws Exception {
    byte[] encrypted = seal(keys, subkey, salt);
    synchronized (VaultStore.class) {
      requireCurrent(context, salt);
      if (!Arrays.equals(snapshot, file.exists() ? file.read() : null))
        throw new IOException("Passkeys changed");
      file.write(encrypted);
      snapshot = encrypted;
    }
  }

  byte[] snapshot() { return snapshot; }
  byte[] choiceKey() { return subkey.clone(); }

  private static void clearPending(Context context) {
    new AtomicFile(new File(context.getNoBackupFilesDir(), PENDING)).delete();
  }

  // The committed notebook salt decides which ciphertext won after an interrupted rotation.
  private static byte[] recover(Context context, byte[] salt, byte[] key) throws Exception {
    VaultStore file = new VaultStore(context, Passkeys.FILE);
    VaultStore pending = new VaultStore(context, PENDING);
    byte[] current = file.exists() ? file.read() : null;
    if (!pending.exists()) return current;
    if (current != null && Arrays.equals(VaultCrypto.salt(current), salt)) {
      try (Passkeys checked = decode(current, key)) { clearPending(context); }
      return current;
    }
    byte[] next = pending.read();
    if (!Arrays.equals(VaultCrypto.salt(next), salt)) throw new IOException("Incomplete rotation");
    try (Passkeys checked = decode(next, key)) {
      file.write(next);
      clearPending(context);
    }
    return next;
  }

  static void rotate(Context context, byte[] oldKey, byte[] oldSalt, byte[] newKey,
      byte[] newSalt, byte[] notebook) throws Exception {
    synchronized (VaultStore.class) {
      requireCurrent(context, oldSalt);
      if (!Arrays.equals(VaultCrypto.salt(notebook), newSalt)) throw new IOException();
      byte[] oldSubkey = derive(oldKey);
      byte[] staged = null;
      try {
        byte[] before = recover(context, oldSalt, oldSubkey);
        // An unlinked RC4/5 file stays recoverable with its original passphrase.
        if (before != null && Arrays.equals(VaultCrypto.salt(before), oldSalt)) {
          try (Passkeys keys = decode(before, oldSubkey)) {
            byte[] next = derive(newKey);
            try { staged = seal(keys, next, newSalt); }
            finally { Arrays.fill(next, (byte) 0); }
          }
          new VaultStore(context, PENDING).write(staged);
        }
      } finally { Arrays.fill(oldSubkey, (byte) 0); }
      new VaultStore(context).write(notebook);
      if (staged != null) {
        try {
          new VaultStore(context, Passkeys.FILE).write(staged);
          clearPending(context);
        } catch (IOException retryOnOpen) {
          // The notebook commit succeeded. The verified staging file is authoritative.
        }
      }
    }
  }

  @Override public void close() {
    keys.close();
    Arrays.fill(subkey, (byte) 0);
  }
}
