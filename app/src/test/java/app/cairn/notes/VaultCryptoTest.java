package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.AEADBadTagException;
import org.junit.Test;

public class VaultCryptoTest {
  private final byte[] key = new byte[32];
  private final byte[] salt = new byte[16];

  @Test
  public void encryptedRoundTripIncludesUnicode() throws Exception {
    byte[] plain = "Private notes: café, 日本語, £42".getBytes(StandardCharsets.UTF_8);
    byte[] sealed = VaultCrypto.encrypt(plain, key, salt);
    assertArrayEquals(plain, VaultCrypto.decrypt(sealed, key));
    assertFalse(new String(sealed, StandardCharsets.UTF_8).contains("Private notes"));
  }

  @Test
  public void everySaveUsesDifferentNonce() throws Exception {
    byte[] a = VaultCrypto.encrypt(new byte[64], key, salt),
        b = VaultCrypto.encrypt(new byte[64], key, salt);
    assertFalse(Arrays.equals(Arrays.copyOfRange(a, 24, 36), Arrays.copyOfRange(b, 24, 36)));
    assertFalse(Arrays.equals(a, b));
  }

  @Test
  public void everyByteIsAuthenticatedOrRejectedByParser() throws Exception {
    byte[] sealed = VaultCrypto.encrypt("secret".getBytes(StandardCharsets.UTF_8), key, salt);
    for (int i = 0; i < sealed.length; i++) {
      byte[] edited = sealed.clone();
      edited[i] ^= 1;
      try {
        VaultCrypto.decrypt(edited, key);
        fail("Accepted changed byte " + i);
      } catch (IOException | AEADBadTagException expected) {
      }
    }
  }

  @Test(expected = AEADBadTagException.class)
  public void wrongKeyCannotOpen() throws Exception {
    byte[] sealed = VaultCrypto.encrypt(new byte[32], key, salt);
    byte[] wrong = key.clone();
    wrong[0] = 1;
    VaultCrypto.decrypt(sealed, wrong);
  }

  @Test(expected = IOException.class)
  public void truncationFails() throws Exception {
    byte[] sealed = VaultCrypto.encrypt(new byte[100], key, salt);
    VaultCrypto.decrypt(Arrays.copyOf(sealed, 40), key);
  }

  @Test(expected = IOException.class)
  public void hugeInputRejectedBeforeDecryption() throws Exception {
    VaultCrypto.validate(new byte[VaultCrypto.MAX_FILE + 1]);
  }

  @Test
  public void argon2idMatchesIndependentImplementation() {
    byte[] sequentialSalt = new byte[16];
    for (int i = 0; i < 16; i++) sequentialSalt[i] = (byte) i;
    char[] password = "correct horse battery staple".toCharArray();
    byte[] actual = VaultCrypto.derive(password, sequentialSalt);
    StringBuilder hex = new StringBuilder();
    for (byte b : actual) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
    assertEquals(
        "0d1a3c6523c8f06e4e0af9c515aa5b5448cfebd6838f2d52c3d8b6ef8ddc3c2e", hex.toString());
    Arrays.fill(actual, (byte) 0);
    Arrays.fill(password, '\0');
  }

  @Test
  public void randomSaltChangesKeys() {
    byte[] first =
        VaultCrypto.derive("a long unique password".toCharArray(), VaultCrypto.randomSalt());
    byte[] second =
        VaultCrypto.derive("a long unique password".toCharArray(), VaultCrypto.randomSalt());
    assertFalse(Arrays.equals(first, second));
    Arrays.fill(first, (byte) 0);
    Arrays.fill(second, (byte) 0);
  }
}
