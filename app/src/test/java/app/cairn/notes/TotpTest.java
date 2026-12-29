package app.cairn.notes;

import static org.junit.Assert.*;

import org.junit.Test;

public class TotpTest {
  private String base32(String s) {
    String chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    StringBuilder out = new StringBuilder();
    int bits = 0, value = 0;
    for (byte b : s.getBytes(java.nio.charset.StandardCharsets.US_ASCII)) {
      value = (value << 8) | (b & 255);
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        out.append(chars.charAt((value >> bits) & 31));
      }
    }
    if (bits > 0) out.append(chars.charAt((value << (5 - bits)) & 31));
    return out.toString();
  }

  private void vectors(String algorithm, String seed, String[] expected) {
    Totp t =
        new Totp(
            "otpauth://totp/test?secret=" + base32(seed) + "&algorithm=" + algorithm + "&digits=8");
    long[] times = {59, 1111111109, 1111111111, 1234567890, 2000000000, 20000000000L};
    for (int i = 0; i < times.length; i++)
      assertEquals(algorithm + " " + times[i], expected[i], t.code(times[i]));
  }

  @Test
  public void rfcSha1() {
    vectors(
        "SHA1",
        "12345678901234567890",
        new String[] {"94287082", "07081804", "14050471", "89005924", "69279037", "65353130"});
  }

  @Test
  public void rfcSha256() {
    vectors(
        "SHA256",
        "12345678901234567890123456789012",
        new String[] {"46119246", "68084774", "67062674", "91819424", "90698825", "77737706"});
  }

  @Test
  public void rfcSha512() {
    vectors(
        "SHA512",
        "1234567890123456789012345678901234567890123456789012345678901234",
        new String[] {"90693936", "25091201", "99943326", "93441116", "38618901", "47863826"});
  }

  @Test
  public void sixDigitDefault() {
    assertEquals("287082", new Totp(base32("12345678901234567890")).code(59));
  }

  @Test
  public void period60UsesCounter() {
    String secret = base32("12345678901234567890");
    Totp a = new Totp(secret), b = new Totp("otpauth://totp/test?secret=" + secret + "&period=60");
    assertEquals(a.code(30), b.code(60));
  }

  @Test
  public void rejectsHotpDuplicateAndUnsupportedSettings() {
    String secret = base32("12345678901234567890");
    for (String s :
        new String[] {
          "otpauth://hotp/test?secret=" + secret,
          "otpauth://totp/test?secret=" + secret + "&secret=" + secret,
          "otpauth://totp/test?secret=" + secret + "&digits=12",
          "otpauth://totp/test?secret=" + secret + "&period=0"
        }) assertThrows(IllegalArgumentException.class, () -> new Totp(s));
  }

  @Test
  public void acceptsKeysAsSitesIssueThem() {
    String key = base32("12345678901234567890");
    assertEquals("287082", new Totp(key.toLowerCase().replaceAll("(.{4})", "$1-")).code(59));
    // Sites hand out keys of 26 or 13 characters whose last bits are not zero.
    assertEquals(6, new Totp("GEZDGNBVGY3TQOJQGEZDGNBVGZ").code(59).length());
    assertEquals(6, new Totp("GEZDGNBVGY3TQ").code(59).length());
    assertEquals("4287082", new Totp("otpauth://totp/x?secret=" + key + "&digits=7").code(59));
    assertEquals("PV9M4", new Totp("steam://" + key).code(59));
    assertEquals("123 456", Totp.grouped("123456"));
    assertEquals(key, Totp.encode(Totp.decode(key)));
  }

  @Test
  public void rejectsMalformedBase32() {
    for (String s :
        new String[] {"", "A", "ABCDEFGH!", "MZXW6===", "A1INVALID", "ABCDEFGHIJKLMN0P"})
      assertThrows(IllegalArgumentException.class, () -> new Totp(s));
  }
}
