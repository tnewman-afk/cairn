package app.cairn.notes;

import static org.junit.Assert.*;

import android.content.*;
import android.content.pm.*;
import android.security.keystore.*;
import java.util.concurrent.TimeUnit;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@LooperMode(LooperMode.Mode.PAUSED)
public class DevicePolicyTest {
  @Test
  public void biometricKeyNeedsStrongPerUseAuthentication() {
    KeyGenParameterSpec s = BiometricUnlock.spec(false);
    assertTrue(s.isUserAuthenticationRequired());
    assertEquals(0, s.getUserAuthenticationValidityDurationSeconds());
    assertEquals(KeyProperties.AUTH_BIOMETRIC_STRONG, s.getUserAuthenticationType());
    assertTrue(s.isInvalidatedByBiometricEnrollment());
    assertTrue(s.isUnlockedDeviceRequired());
    assertEquals(256, s.getKeySize());
    assertArrayEquals(new String[] {KeyProperties.BLOCK_MODE_GCM}, s.getBlockModes());
    assertTrue(s.isRandomizedEncryptionRequired());
  }

  @Test
  public void strongBoxPreferredSpec() {
    assertTrue(BiometricUnlock.spec(true).isStrongBoxBacked());
    assertFalse(BiometricUnlock.spec(false).isStrongBoxBacked());
  }

  @Test
  public void missingHardwareDoesNotEnableBiometrics() {
    BiometricUnlock b = new BiometricUnlock(RuntimeEnvironment.getApplication());
    assertFalse(b.available());
    assertFalse(b.enabled(new byte[16]));
    b.disable();
  }

  @Test
  public void autofillRequiresExactLiveLoginBinding() {
    Note n = new Note();
    n.type = "login";
    n.fields.put("android_package", "app.example");
    n.fields.put("android_signer", "abc");
    assertTrue(AutofillTargets.matches(n, "app.example", "abc"));
    assertFalse(AutofillTargets.matches(n, "app.other", "abc"));
    assertFalse(AutofillTargets.matches(n, "app.example", "xyz"));
    assertFalse(AutofillTargets.matches(n, "app.example", ""));
    n.trashedAt = 1;
    assertFalse(AutofillTargets.matches(n, "app.example", "abc"));
  }

  @Test
  public void authActivityPrivateAndServiceSystemBound() throws Exception {
    Context c = RuntimeEnvironment.getApplication();
    PackageManager p = c.getPackageManager();
    assertFalse(p.getActivityInfo(new ComponentName(c, AutofillActivity.class), 0).exported);
    ServiceInfo info = p.getServiceInfo(new ComponentName(c, CairnAutofillService.class), 0);
    assertTrue(info.exported);
    assertEquals("android.permission.BIND_AUTOFILL_SERVICE", info.permission);
  }

  @Test
  public void clipboardExpiresOwnCopyAndPreservesNewCopy() {
    Context c = RuntimeEnvironment.getApplication();
    ClipboardManager m = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
    SensitiveClipboard s = new SensitiveClipboard(c);
    s.copy("test-secret");
    assertTrue(
        m.getPrimaryClipDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    org.robolectric.shadows.ShadowLooper.idleMainLooper(31, TimeUnit.SECONDS);
    assertFalse(m.hasPrimaryClip());
    s.copy("another-test-secret");
    m.setPrimaryClip(ClipData.newPlainText("Other app", "keep me"));
    org.robolectric.shadows.ShadowLooper.idleMainLooper(31, TimeUnit.SECONDS);
    assertEquals("keep me", m.getPrimaryClip().getItemAt(0).getText().toString());
  }
}
