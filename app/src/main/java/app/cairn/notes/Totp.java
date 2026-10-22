package app.cairn.notes;

import java.net.*;
import java.nio.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;

public final class Totp {
  public final String secret, algorithm;
  public final int digits, period;

  public Totp(String value) {
    String s = value.trim(), algo = "SHA1";
    int d = 6, p = 30;
    if (s.startsWith("otpauth:")) {
      try {
        URI uri = new URI(s);
        if (!"totp".equals(uri.getHost())
            || !"otpauth".equals(uri.getScheme())
            || uri.getRawQuery() == null) throw new IllegalArgumentException();
        Map<String, String> args = new HashMap<>();
        for (String part : uri.getRawQuery().split("&")) {
          String[] kv = part.split("=", 2);
          String k = URLDecoder.decode(kv[0], "UTF-8"),
              v = kv.length == 2 ? URLDecoder.decode(kv[1], "UTF-8") : "";
          if (args.put(k, v) != null) throw new IllegalArgumentException();
        }
        s = args.getOrDefault("secret", "");
        algo = args.getOrDefault("algorithm", "SHA1");
        d = Integer.parseInt(args.getOrDefault("digits", "6"));
        p = Integer.parseInt(args.getOrDefault("period", "30"));
      } catch (Exception e) {
        throw new IllegalArgumentException("Invalid TOTP URI");
      }
    }
    algorithm = algo.toUpperCase(Locale.ROOT);
    digits = d;
    period = p;
    secret = s.replace(" ", "").toUpperCase(Locale.ROOT);
    if (!Arrays.asList("SHA1", "SHA256", "SHA512").contains(algorithm)
        || (d != 6 && d != 8)
        || (p != 30 && p != 60)) throw new IllegalArgumentException("Unsupported TOTP settings");
    byte[] key = decode(secret);
    Arrays.fill(key, (byte) 0);
  }

  static byte[] decode(String s) {
    String raw = s.replaceAll("=+$", "");
    int pad = s.length() - raw.length();
    if (raw.isEmpty()
        || raw.length() > 1024
        || !raw.matches("[A-Z2-7]+")
        || !(raw.length() % 8 == 0
            || raw.length() % 8 == 2
            || raw.length() % 8 == 4
            || raw.length() % 8 == 5
            || raw.length() % 8 == 7)
        || pad > 0 && (s.length() % 8 != 0 || pad != (8 - raw.length() % 8) % 8))
      throw new IllegalArgumentException("Invalid Base32 secret");
    byte[] out = new byte[raw.length() * 5 / 8];
    int bits = 0, value = 0, i = 0;
    for (char c : raw.toCharArray()) {
      int n = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
      value = (value << 5) | n;
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        out[i++] = (byte) (value >> bits);
      }
    }
    if (bits > 0 && (value & ((1 << bits) - 1)) != 0)
      throw new IllegalArgumentException("Invalid Base32 padding");
    if (out.length < 10) throw new IllegalArgumentException("Secret is too short");
    return out;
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
      return String.format(
          Locale.ROOT, "%0" + digits + "d", n % (digits == 6 ? 1000000 : 100000000));
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException(e);
    } finally {
      Arrays.fill(key, (byte) 0);
      if (hash != null) Arrays.fill(hash, (byte) 0);
    }
  }
}
