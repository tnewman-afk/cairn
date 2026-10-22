package app.cairn.notes;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.bouncycastle.crypto.generators.Argon2BytesGenerator;
import org.bouncycastle.crypto.params.Argon2Parameters;

/** Fixed, versioned format. Untrusted imports cannot choose KDF costs or allocations. */
public final class VaultCrypto {
  private VaultCrypto() {}

  public static final int MAX_FILE = 8 * 1024 * 1024;
  public static final int HEADER = 36;
  public static final int MEMORY_KIB = 65536, ITERATIONS = 3, LANES = 1;
  private static final byte[] MAGIC = {'C', 'A', 'I', 'R', 'N', '0', '0', '1'};
  private static final SecureRandom RANDOM = new SecureRandom();

  public static byte[] randomSalt() {
    byte[] salt = new byte[16];
    RANDOM.nextBytes(salt);
    return salt;
  }

  /** Caller owns and must clear password and resulting key. */
  public static byte[] derive(char[] password, byte[] salt) {
    if (salt.length != 16) throw new IllegalArgumentException("Salt length");
    Argon2Parameters params =
        new Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(MEMORY_KIB)
            .withIterations(ITERATIONS)
            .withParallelism(LANES)
            .withSalt(salt)
            .build();
    byte[] key = new byte[32];
    try {
      Argon2BytesGenerator generator = new Argon2BytesGenerator();
      generator.init(params);
      generator.generateBytes(password, key);
      return key;
    } catch (RuntimeException e) {
      Arrays.fill(key, (byte) 0);
      throw e;
    } finally {
      params.clear();
    }
  }

  public static void validate(byte[] file) throws IOException {
    if (file.length < HEADER + 16 || file.length > MAX_FILE)
      throw new IOException("Invalid vault size");
    for (int i = 0; i < MAGIC.length; i++)
      if (file[i] != MAGIC[i]) throw new IOException("Unsupported vault format");
  }

  public static byte[] salt(byte[] file) throws IOException {
    validate(file);
    return Arrays.copyOfRange(file, 8, 24);
  }

  public static byte[] encrypt(byte[] plain, byte[] key, byte[] salt)
      throws GeneralSecurityException {
    if (plain.length > MAX_FILE - HEADER - 16 || salt.length != 16 || key.length != 32)
      throw new IllegalArgumentException("Vault limit exceeded");
    byte[] header = new byte[HEADER];
    System.arraycopy(MAGIC, 0, header, 0, 8);
    System.arraycopy(salt, 0, header, 8, 16);
    byte[] nonce = new byte[12];
    RANDOM.nextBytes(nonce);
    System.arraycopy(nonce, 0, header, 24, 12);
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
    cipher.updateAAD(header);
    byte[] sealed = cipher.doFinal(plain);
    byte[] file = Arrays.copyOf(header, HEADER + sealed.length);
    System.arraycopy(sealed, 0, file, HEADER, sealed.length);
    return file;
  }

  public static byte[] decrypt(byte[] file, byte[] key)
      throws IOException, GeneralSecurityException {
    validate(file);
    if (key.length != 32) throw new IllegalArgumentException("Key length");
    Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
    cipher.init(
        Cipher.DECRYPT_MODE,
        new SecretKeySpec(key, "AES"),
        new GCMParameterSpec(128, Arrays.copyOfRange(file, 24, 36)));
    cipher.updateAAD(file, 0, HEADER);
    return cipher.doFinal(file, HEADER, file.length - HEADER);
  }
}
