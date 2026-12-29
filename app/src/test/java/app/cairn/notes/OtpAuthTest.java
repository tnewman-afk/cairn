package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;

public class OtpAuthTest {
  @Test
  public void readsSetupAddresses() {
    OtpAuth.Account a =
        OtpAuth.parse(
            "otpauth://totp/ACME%20Co:john@example.com?secret=JBSW Y3DP-ehpk3pxp&issuer=ACME%20Co"
                + "&digits=8&algorithm=SHA256&period=60");
    assertEquals("ACME Co", a.issuer);
    assertEquals("john@example.com", a.name);
    assertEquals("JBSWY3DPEHPK3PXP", a.secret);
    OtpAuth.Account again = OtpAuth.parse(a.address(true));
    assertEquals(a.issuer + a.name + a.secret, again.issuer + again.name + again.secret);
    assertEquals(60, OtpAuth.parse(a.stored()).period);
    assertEquals("JBSWY3DPEHPK3PXP", OtpAuth.parse("jbsw y3dp ehpk 3pxp").stored());
    // Raw spaces and stray percent signs appear in real QR codes.
    OtpAuth.Account raw = OtpAuth.parse("otpauth://totp/My Site 100%:me?secret=JBSWY3DPEHPK3PXP");
    assertEquals("My Site 100%", raw.issuer);
    assertEquals("me", raw.name);
  }

  @Test
  public void readsGoogleAuthenticatorExports() throws Exception {
    ByteArrayOutputStream entry = new ByteArrayOutputStream();
    entry.write(new byte[] {0x0a, 10});
    entry.write("Hello!".getBytes(StandardCharsets.US_ASCII));
    entry.write(new byte[] {(byte) 0xde, (byte) 0xad, (byte) 0xbe, (byte) 0xef, 0x12, 15});
    entry.write("Example:alice@g".getBytes(StandardCharsets.US_ASCII));
    entry.write(new byte[] {0x1a, 7});
    entry.write("Example".getBytes(StandardCharsets.US_ASCII));
    entry.write(new byte[] {0x20, 1, 0x28, 1, 0x30, 2});
    byte[] totp = entry.toByteArray(), hotp = totp.clone();
    hotp[hotp.length - 1] = 1;
    ByteArrayOutputStream payload = new ByteArrayOutputStream();
    for (byte[] e : new byte[][] {totp, hotp}) {
      payload.write(new byte[] {0x0a, (byte) e.length});
      payload.write(e);
    }
    payload.write(new byte[] {0x10, 1, 0x18, 2, 0x20, 1, 0x28, 7});
    String data = Base64.getEncoder().encodeToString(payload.toByteArray());
    OtpAuth.Migration m =
        OtpAuth.migration(
            "otpauth-migration://offline?data=" + java.net.URLEncoder.encode(data, "UTF-8"));
    assertEquals(1, m.accounts.size());
    assertEquals(1, m.skipped);
    assertEquals(2, m.batchSize);
    assertEquals(1, m.batchIndex);
    assertEquals("JBSWY3DPEHPK3PXP", m.accounts.get(0).secret);
    assertEquals("Example", m.accounts.get(0).issuer);
    assertEquals("alice@g", m.accounts.get(0).name);
    assertThrows(
        IllegalArgumentException.class, () -> OtpAuth.migration("otpauth-migration://offline?data=AAAA"));
  }
}
