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
  public void unsupportedKeyboardStyleFallsBackToMenu() {
    Context c = RuntimeEnvironment.getApplication();
    android.app.PendingIntent auth = android.app.PendingIntent.getActivity(c, 19,
        new Intent(c, AutofillActivity.class), android.app.PendingIntent.FLAG_IMMUTABLE);
    var spec = new android.widget.inline.InlinePresentationSpec.Builder(
        new android.util.Size(1, 1), new android.util.Size(256, 96)).build();
    assertNull(CairnAutofillService.chip(spec, auth));
    AutofillTargets t = new AutofillTargets();
    t.password = new android.widget.EditText(c).getAutofillId();
    var menu = CairnAutofillService.menu(t,
        new android.widget.RemoteViews(c.getPackageName(), android.R.layout.simple_list_item_1),
        auth).build();
    assertNotNull(menu);
  }

  @Test
  public void websiteAutofillRequiresPinnedBrowserAndExactHttpsHost() {
    Context c = RuntimeEnvironment.getApplication();
    String chrome = "f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83";
    assertEquals(1, AutofillTargets.browser(c, "com.android.chrome", chrome));
    assertEquals(-1, AutofillTargets.browser(c, "com.android.chrome", "wrong"));
    assertEquals(-1, AutofillTargets.browser(c, "org.mozilla.firefox", chrome));
    assertEquals(0, AutofillTargets.browser(c, "example.nativeapp", chrome));
    Note n = new Note();
    n.type = "login";
    n.fields.put("url", "https://EXAMPLE.org:443/signin");
    assertTrue(AutofillTargets.website(n, "example.org"));
    assertFalse(AutofillTargets.website(n, "login.example.org"));
    assertFalse(AutofillTargets.website(n, null));
    for (String url : new String[]{"http://example.org", "https://example.org.evil.test",
        "https://example.org@evil.test", "https://evil.test@example.org", "https://example.org:8443",
        "example.org", "https://example.org\\@evil.test", "https://example.org."}) {
      n.fields.put("url", url);
      assertFalse(url, AutofillTargets.website(n, "example.org"));
    }
    n.fields.put("url", "https://example.org");
    n.trashedAt = 1;
    assertFalse(AutofillTargets.website(n, "example.org"));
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
