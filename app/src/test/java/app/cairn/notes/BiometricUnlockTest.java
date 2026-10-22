package app.cairn.notes;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import java.io.File;
import java.nio.file.Files;
import java.security.*;
import java.security.spec.AlgorithmParameterSpec;
import java.util.*;
import java.util.concurrent.Executor;
import javax.crypto.*;
import javax.crypto.spec.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, shadows = BiometricUnlockTest.Prompt.class)
public class BiometricUnlockTest {
  private ActivityController<Activity> controller;
  private BiometricUnlock biometrics;
  private File wrapper;
  private byte[] vaultKey, aad;
  private SecretKey wrappingKey;
  private Outcome outcome;

  @Before
  public void setup() {
    Context context = RuntimeEnvironment.getApplication();
    for (File f : Objects.requireNonNull(context.getNoBackupFilesDir().listFiles())) f.delete();
    wrapper = new File(context.getNoBackupFilesDir(), "biometric.wrap");
    controller = Robolectric.buildActivity(Activity.class).setup();
    biometrics = new BiometricUnlock(context);
    vaultKey = new byte[32];
    new SecureRandom().nextBytes(vaultKey);
    aad = new byte[24];
    System.arraycopy(new byte[] {'C', 'B', 'I', 'O', '0', '0', '0', '1'}, 0, aad, 0, 8);
    System.arraycopy(VaultCrypto.randomSalt(), 0, aad, 8, 16);
    wrappingKey = new SecretKeySpec(new byte[32], "AES");
    outcome = new Outcome();
  }

  @After
  public void teardown() {
    biometrics.cancel();
    controller.pause().stop().destroy();
    Arrays.fill(vaultKey, (byte) 0);
  }

  private GuardedCipher encryptor() throws Exception {
    GuardedCipher cipher = new GuardedCipher();
    cipher.init(Cipher.ENCRYPT_MODE, wrappingKey);
    return cipher;
  }

  private void enroll(GuardedCipher cipher) {
    biometrics.authenticatePreparedCipher(
        controller.get(), true, cipher, vaultKey, aad, null, outcome);
  }

  @Test
  public void enrollmentWaitsForAuthenticationBeforeAadAndPersistsReadableWrapper()
      throws Exception {
    GuardedCipher cipher = encryptor();
    enroll(cipher);
    byte[] pending = ReflectionHelpers.getField(biometrics, "pendingKey");
    assertNotSame(vaultKey, pending);
    assertEquals(0, cipher.spi.aadCalls);
    assertEquals(0, cipher.spi.finalCalls);
    assertFalse(wrapper.exists());
    cipher.spi.authenticated = true;
    Prompt.succeed(Prompt.crypto);
    assertEquals(1, outcome.successes);
    assertNull(outcome.error);
    assertNull(outcome.key);
    assertEquals(1, cipher.spi.aadCalls);
    assertArrayEquals(new byte[32], pending);
    byte[] stored = Files.readAllBytes(wrapper.toPath());
    assertEquals(84, stored.length);
    assertArrayEquals(aad, Arrays.copyOf(stored, 24));
    Cipher read = Cipher.getInstance("AES/GCM/NoPadding", "SunJCE");
    read.init(
        Cipher.DECRYPT_MODE,
        wrappingKey,
        new GCMParameterSpec(128, Arrays.copyOfRange(stored, 24, 36)));
    read.updateAAD(aad);
    assertArrayEquals(vaultKey, read.doFinal(Arrays.copyOfRange(stored, 36, 84)));
  }

  @Test
  public void unlockWaitsForAuthenticationAndStillAuthenticatesTheHeader() throws Exception {
    Cipher encrypt = Cipher.getInstance("AES/GCM/NoPadding", "SunJCE");
    encrypt.init(Cipher.ENCRYPT_MODE, wrappingKey);
    encrypt.updateAAD(aad);
    byte[] sealed = encrypt.doFinal(vaultKey);
    for (boolean tampered : new boolean[] {false, true}) {
      outcome = new Outcome();
      GuardedCipher cipher = new GuardedCipher();
      cipher.init(Cipher.DECRYPT_MODE, wrappingKey, new GCMParameterSpec(128, encrypt.getIV()));
      byte[] header = aad.clone();
      if (tampered) header[8] ^= 1;
      biometrics.authenticatePreparedCipher(
          controller.get(), false, cipher, null, header, sealed, outcome);
      assertEquals(0, cipher.spi.aadCalls);
      assertEquals(0, cipher.spi.finalCalls);
      cipher.spi.authenticated = true;
      Prompt.succeed(Prompt.crypto);
      if (tampered) {
        assertEquals(0, outcome.successes);
        assertNull(outcome.key);
        assertNotNull(outcome.error);
      } else {
        assertEquals(1, outcome.successes);
        assertArrayEquals(vaultKey, outcome.key);
        assertNull(outcome.error);
      }
    }
  }

  @Test
  public void cancellationWipesPendingKeyAndIgnoresLateSuccess() throws Exception {
    GuardedCipher cipher = encryptor();
    enroll(cipher);
    byte[] pending = ReflectionHelpers.getField(biometrics, "pendingKey");
    biometrics.cancel();
    assertTrue(Prompt.cancellation.isCanceled());
    assertArrayEquals(new byte[32], pending);
    cipher.spi.authenticated = true;
    Prompt.succeed(Prompt.crypto);
    assertEquals(0, cipher.spi.aadCalls);
    assertEquals(0, cipher.spi.finalCalls);
    assertEquals(0, outcome.successes);
    assertFalse(wrapper.exists());
  }

  @Test
  public void aDifferentCryptoObjectCannotEnableBiometrics() throws Exception {
    GuardedCipher cipher = encryptor();
    enroll(cipher);
    cipher.spi.authenticated = true;
    Prompt.succeed(new BiometricPrompt.CryptoObject(encryptor()));
    assertEquals(0, cipher.spi.aadCalls);
    assertEquals(0, outcome.successes);
    assertNotNull(outcome.error);
    assertFalse(wrapper.exists());
  }

  @Test
  public void unsuccessfulScanAndPromptErrorNeverUseTheCipher() throws Exception {
    GuardedCipher cipher = encryptor();
    enroll(cipher);
    byte[] pending = ReflectionHelpers.getField(biometrics, "pendingKey");
    Prompt.callback.onAuthenticationFailed();
    assertEquals(0, cipher.spi.aadCalls);
    assertNull(outcome.error);
    Prompt.callback.onAuthenticationError(
        BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "Canceled");
    assertArrayEquals(new byte[32], pending);
    assertEquals(0, cipher.spi.finalCalls);
    assertEquals(0, outcome.successes);
    assertNotNull(outcome.error);
    assertFalse(wrapper.exists());
  }

  private static final class Outcome implements BiometricUnlock.Callback {
    int successes;
    byte[] key;
    String error;

    public void success(byte[] openedKey) {
      successes++;
      key = openedKey;
    }

    public void error(String message) {
      error = message;
    }
  }

  @Implements(value = BiometricPrompt.class, minSdk = 30)
  public static class Prompt {
    static BiometricPrompt.CryptoObject crypto;
    static BiometricPrompt.AuthenticationCallback callback;
    static CancellationSignal cancellation;

    @Implementation
    protected void authenticate(
        BiometricPrompt.CryptoObject object,
        CancellationSignal signal,
        Executor executor,
        BiometricPrompt.AuthenticationCallback cb) {
      crypto = object;
      cancellation = signal;
      callback = cb;
    }

    static void succeed(BiometricPrompt.CryptoObject object) {
      BiometricPrompt.AuthenticationResult result =
          ReflectionHelpers.callConstructor(
              BiometricPrompt.AuthenticationResult.class,
              ClassParameter.from(BiometricPrompt.CryptoObject.class, object),
              ClassParameter.from(int.class, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_BIOMETRIC));
      callback.onAuthenticationSucceeded(result);
    }
  }

  private static final class GuardedCipher extends Cipher {
    final GuardedSpi spi;

    GuardedCipher() throws Exception {
      this(new GuardedSpi());
    }

    private GuardedCipher(GuardedSpi spi) {
      super(spi, new Provider("AuthenticationGuard", "1.0", "Test cipher") {}, "AES/GCM/NoPadding");
      this.spi = spi;
    }
  }

  /** Models Keystore's sticky error when AAD is submitted before per-operation authentication. */
  private static final class GuardedSpi extends CipherSpi {
    final Cipher delegate = Cipher.getInstance("AES/GCM/NoPadding", "SunJCE");
    boolean authenticated, rejectedEarlyUpdate;
    int aadCalls, finalCalls;

    GuardedSpi() throws Exception {}

    protected void engineSetMode(String mode) {}

    protected void engineSetPadding(String padding) {}

    protected int engineGetBlockSize() {
      return delegate.getBlockSize();
    }

    protected int engineGetOutputSize(int size) {
      return delegate.getOutputSize(size);
    }

    protected byte[] engineGetIV() {
      return delegate.getIV();
    }

    protected AlgorithmParameters engineGetParameters() {
      return delegate.getParameters();
    }

    protected void engineInit(int mode, Key key, SecureRandom random) throws InvalidKeyException {
      delegate.init(mode, key, random);
    }

    protected void engineInit(int mode, Key key, AlgorithmParameterSpec params, SecureRandom random)
        throws InvalidKeyException, InvalidAlgorithmParameterException {
      delegate.init(mode, key, params, random);
    }

    protected void engineInit(int mode, Key key, AlgorithmParameters params, SecureRandom random)
        throws InvalidKeyException, InvalidAlgorithmParameterException {
      delegate.init(mode, key, params, random);
    }

    protected void engineUpdateAAD(byte[] input, int offset, int length) {
      aadCalls++;
      if (!authenticated) {
        rejectedEarlyUpdate = true;
        return;
      }
      delegate.updateAAD(input, offset, length);
    }

    protected byte[] engineUpdate(byte[] input, int offset, int length) {
      throw new AssertionError("Unexpected multipart data update");
    }

    protected int engineUpdate(
        byte[] input, int offset, int length, byte[] output, int outputOffset) {
      throw new AssertionError("Unexpected multipart data update");
    }

    protected byte[] engineDoFinal(byte[] input, int offset, int length)
        throws IllegalBlockSizeException, BadPaddingException {
      finalCalls++;
      if (!authenticated || rejectedEarlyUpdate)
        throw new IllegalBlockSizeException("Key not authenticated");
      return delegate.doFinal(input, offset, length);
    }

    protected int engineDoFinal(
        byte[] input, int offset, int length, byte[] output, int outputOffset)
        throws IllegalBlockSizeException, BadPaddingException, ShortBufferException {
      if (output.length - outputOffset < engineGetOutputSize(length))
        throw new ShortBufferException();
      byte[] result = engineDoFinal(input, offset, length);
      System.arraycopy(result, 0, output, outputOffset, result.length);
      return result.length;
    }
  }
}
