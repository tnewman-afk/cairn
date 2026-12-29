package app.cairn.notes;

import java.nio.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

/**
 * RFC 6238 codes from a Base32 key or an otpauth:// address. Sites issue keys of odd lengths, with
 * dashes, lower case or stray trailing bits, so those are accepted the way other authenticators do.
 */
public final class Totp {
  private static final String STEAM = "23456789BCDFGHJKMNPQRTVWXY";
  static final int MIN_KEY_BYTES = 5;

  public final String secret, algorithm;
  public final int digits, period;
  /** Steam Guard shows five letters and digits instead of a number. */
  public final boolean steam;

  public Totp(String value) {
    this(OtpAuth.parse(value));
  }

  Totp(OtpAuth.Account a) {
    secret = a.secret;
    algorithm = a.algorithm;
    digits = a.digits;
    period = a.period;
    steam = a.steam;
  }

  /** Upper case without spaces, dashes or padding. Throws when it cannot be a Base32 key. */
  static String normalize(String value) {
    String raw = value.replaceAll("[\\s\\-]", "").replaceAll("=+$", "").toUpperCase(Locale.ROOT);
    if (raw.isEmpty()) throw new IllegalArgumentException("Enter a setup key");
    if (raw.length() > 1024 || !raw.matches("[A-Z2-7]+"))
      throw new IllegalArgumentException("A setup key has only the letters A–Z and digits 2–7");
    if (raw.length() * 5 / 8 < MIN_KEY_BYTES)
      throw new IllegalArgumentException("This setup key is too short");
    return raw;
  }

  static byte[] decode(String raw) {
    byte[] out = new byte[raw.length() * 5 / 8];
    int bits = 0, value = 0, i = 0;
    for (int at = 0; at < raw.length(); at++) {
      value = (value << 5) | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(raw.charAt(at));
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        out[i++] = (byte) (value >> bits);
      }
    }
    return out;
  }

  static String encode(byte[] key) {
    StringBuilder out = new StringBuilder();
    int bits = 0, value = 0;
    for (byte b : key) {
      value = (value << 8) | (b & 255);
      bits += 8;
      while (bits >= 5) {
        bits -= 5;
        out.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((value >> bits) & 31));
      }
    }
    if (bits > 0) out.append("ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".charAt((value << (5 - bits)) & 31));
    return out.toString();
  }

  /** Seconds until the code changes. */
  public int remaining(long seconds) {
    return (int) (period - seconds % period);
  }

  /** The code in readable groups, for example {@code 123 456}. */
  static String grouped(String code) {
    int split = code.length() == 5 ? 5 : code.length() / 2;
    return split == code.length() ? code : code.substring(0, split) + " " + code.substring(split);
  }

  public String code(long seconds) {
    if (seconds < 0) throw new IllegalArgumentException("Invalid time");
    byte[] key = decode(secret), hash = null;
    try {
      Mac mac = Mac.getInstance("Hmac" + algorithm);
      mac.init(new SecretKeySpec(key, "Hmac" + algorithm));
      hash = mac.doFinal(ByteBuffer.allocate(8).putLong(seconds / period).array());
      int offset = hash[hash.length - 1] & 15;
      int n =
          ((hash[offset] & 127) << 24)
              | ((hash[offset + 1] & 255) << 16)
              | ((hash[offset + 2] & 255) << 8)
              | (hash[offset + 3] & 255);
      if (steam) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < digits; i++, n /= STEAM.length()) out.append(STEAM.charAt(n % STEAM.length()));
        return out.toString();
      }
      int modulo = 1;
      for (int i = 0; i < digits; i++) modulo *= 10;
      return String.format(Locale.ROOT, "%0" + digits + "d", n % modulo);
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    } finally {
      Arrays.fill(key, (byte) 0);
      if (hash != null) Arrays.fill(hash, (byte) 0);
    }
  }
}
