package app.cairn.notes;

import android.annotation.TargetApi;
import android.app.*;
import android.content.Context;
import android.hardware.biometrics.*;
import android.os.*;
import android.security.keystore.*;
import android.util.AtomicFile;
import java.io.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

public final class BiometricUnlock {
  private static final String ALIAS = "cairn.biometric.v1";
  private static final byte[] MAGIC = {'C', 'B', 'I', 'O', '0', '0', '0', '1'};
  private final Context context;
  private final AtomicFile file;
  private CancellationSignal signal;
  private byte[] pendingKey;

  public interface Callback {
    void success(byte[] key);

    void error(String message);
  }

  public BiometricUnlock(Context c) {
    context = c;
    file = new AtomicFile(new File(c.getNoBackupFilesDir(), "biometric.wrap"));
  }

  public boolean available() {
    if (Build.VERSION.SDK_INT < 30) return false;
    BiometricManager m = context.getSystemService(BiometricManager.class);
    KeyguardManager k = context.getSystemService(KeyguardManager.class);
    return m != null
        && k != null
        && k.isDeviceSecure()
        && m.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            == BiometricManager.BIOMETRIC_SUCCESS;
  }

  private KeyStore store() throws GeneralSecurityException, IOException {
    KeyStore s = KeyStore.getInstance("AndroidKeyStore");
    s.load(null);
    return s;
  }

  public boolean enabled(byte[] salt) {
    if (Build.VERSION.SDK_INT < 30) return false;
    try {
      return Arrays.equals(salt, Arrays.copyOfRange(read(), 8, 24)) && store().containsAlias(ALIAS);
    } catch (Exception e) {
      return false;
    }
  }

  public void cancel() {
    if (signal != null) {
      signal.cancel();
      signal = null;
    }
    if (pendingKey != null) {
      Arrays.fill(pendingKey, (byte) 0);
      pendingKey = null;
    }
  }

  public void disable() {
    cancel();
    file.delete();
    try {
      store().deleteEntry(ALIAS);
    } catch (Exception ignored) {
    }
  }

  @TargetApi(30)
  static KeyGenParameterSpec spec(boolean strongBox) {
    return new KeyGenParameterSpec.Builder(
            ALIAS, KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
        .setKeySize(256)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setRandomizedEncryptionRequired(true)
        .setUserAuthenticationRequired(true)
        .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        .setInvalidatedByBiometricEnrollment(true)
        .setUnlockedDeviceRequired(true)
        .setIsStrongBoxBacked(strongBox)
        .build();
  }

  @TargetApi(30)
  private SecretKey createKey() throws GeneralSecurityException, IOException {
    KeyGenerator g = KeyGenerator.getInstance("AES", "AndroidKeyStore");
    SecretKey key;
    try {
      g.init(spec(true));
      key = g.generateKey();
    } catch (StrongBoxUnavailableException | InvalidAlgorithmParameterException e) {
      g.init(spec(false));
      key = g.generateKey();
    }
    KeyInfo info =
        (KeyInfo)
            SecretKeyFactory.getInstance("AES", "AndroidKeyStore").getKeySpec(key, KeyInfo.class);
    boolean hardware = info.isInsideSecureHardware();
    if (Build.VERSION.SDK_INT >= 31)
      hardware =
          info.getSecurityLevel() == KeyProperties.SECURITY_LEVEL_STRONGBOX
              || info.getSecurityLevel() == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT;
    if (!hardware) {
      disable();
      throw new GeneralSecurityException("Hardware storage unavailable");
    }
    return key;
  }

  private byte[] read() throws IOException {
    try (InputStream in = file.openRead()) {
      byte[] b = new byte[84];
      int n = 0, c;
      while (n < b.length && (c = in.read(b, n, b.length - n)) != -1) n += c;
      if (n != 84 || in.read() != -1 || !Arrays.equals(MAGIC, Arrays.copyOf(b, 8)))
        throw new IOException("Invalid wrapper");
      return b;
    }
  }

  private void write(byte[] b) throws IOException {
    FileOutputStream out = null;
    try {
      out = file.startWrite();
      out.write(b);
      out.getFD().sync();
      file.finishWrite(out);
    } catch (IOException e) {
      if (out != null) file.failWrite(out);
      throw e;
    }
    if (!Arrays.equals(b, read())) throw new IOException("Wrapper save failed");
  }

  @TargetApi(30)
  public void authenticate(
      Activity activity, boolean enroll, byte[] sessionKey, byte[] salt, Callback callback) {
    if (!available()) {
      callback.error("Strong device biometrics are unavailable. Use your master password.");
      return;
    }
    cancel();
    byte[] aad = new byte[24];
    System.arraycopy(MAGIC, 0, aad, 0, 8);
    System.arraycopy(salt, 0, aad, 8, 16);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      final byte[] wrapped;
      if (enroll) {
        if (sessionKey == null || sessionKey.length != 32) throw new GeneralSecurityException();
        disable();
        cipher.init(Cipher.ENCRYPT_MODE, createKey());
        wrapped = null;
      } else {
        byte[] b = read();
        if (!Arrays.equals(aad, Arrays.copyOf(b, 24))) throw new GeneralSecurityException();
        SecretKey key = (SecretKey) store().getKey(ALIAS, null);
        if (key == null) throw new GeneralSecurityException();
        cipher.init(
            Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, Arrays.copyOfRange(b, 24, 36)));
        wrapped = Arrays.copyOfRange(b, 36, 84);
      }
      authenticatePreparedCipher(activity, enroll, cipher, sessionKey, aad, wrapped, callback);
    } catch (Exception e) {
      if (enroll) disable();
      else cancel();
      callback.error(
          "Could not use hardware-protected biometrics. Your master password still works.");
    }
  }

  @TargetApi(30)
  void authenticatePreparedCipher(
      Activity activity,
      boolean enroll,
      Cipher cipher,
      byte[] sessionKey,
      byte[] aad,
      byte[] wrapped,
      Callback callback) {
    pendingKey = enroll ? sessionKey.clone() : null;
    signal = new CancellationSignal();
    CancellationSignal op = signal;
    new BiometricPrompt.Builder(activity)
        .setTitle(enroll ? "Enable biometric unlock" : "Unlock Cairn")
        .setSubtitle("Use your strong device biometric")
        .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
        .setConfirmationRequired(true)
        .setNegativeButton("Use password", activity.getMainExecutor(), (d, w) -> cancel())
        .build()
        .authenticate(
            new BiometricPrompt.CryptoObject(cipher),
            signal,
            activity.getMainExecutor(),
            new BiometricPrompt.AuthenticationCallback() {
              @Override
              public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                if (op.isCanceled() || signal != op) return;
                try {
                  if (result.getCryptoObject() == null
                      || result.getCryptoObject().getCipher() != cipher)
                    throw new GeneralSecurityException();
                  // Keystore may cache an unauthenticated AAD update and fail doFinal even
                  // after a successful fingerprint. Send all data only after authentication.
                  cipher.updateAAD(aad);
                  if (enroll) {
                    if (pendingKey == null) throw new GeneralSecurityException();
                    byte[] sealed = cipher.doFinal(pendingKey), iv = cipher.getIV();
                    if (iv.length != 12 || sealed.length != 48)
                      throw new GeneralSecurityException();
                    byte[] b = new byte[84];
                    System.arraycopy(aad, 0, b, 0, 24);
                    System.arraycopy(iv, 0, b, 24, 12);
                    System.arraycopy(sealed, 0, b, 36, 48);
                    write(b);
                    cancel();
                    callback.success(null);
                  } else {
                    byte[] key = cipher.doFinal(wrapped);
                    cancel();
                    if (key.length != 32) {
                      Arrays.fill(key, (byte) 0);
                      throw new GeneralSecurityException();
                    }
                    callback.success(key);
                  }
                } catch (Exception e) {
                  if (enroll) disable();
                  else cancel();
                  callback.error(
                      "Biometric key unavailable. Use your master password and enable it again in"
                          + " Security.");
                }
              }

              @Override
              public void onAuthenticationError(int code, CharSequence message) {
                if (signal == op) {
                  cancel();
                  callback.error(
                      "Biometric authentication ended. Your master password still works.");
                }
              }
            });
  }
}
