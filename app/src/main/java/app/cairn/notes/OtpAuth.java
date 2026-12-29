package app.cairn.notes;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Setup data for login codes: typed keys, the otpauth:// addresses in setup QR codes and Google
 * Authenticator's export codes. The desktop's {@code otpauth.rs} follows the same rules.
 */
final class OtpAuth {
  private OtpAuth() {}

  static final class Account {
    String issuer = "", name = "", secret = "", algorithm = "SHA1";
    int digits = 6, period = 30;
    boolean steam;

    /** What Cairn stores: the bare key for ordinary settings, otherwise an otpauth address. */
    String stored() {
      if (!steam && algorithm.equals("SHA1") && digits == 6 && period == 30) return secret;
      return address(false);
    }

    /** A complete setup address, as encoded in a setup QR code. */
    String address(boolean labelled) {
      String label = issuer.isEmpty() ? name : name.isEmpty() ? issuer : issuer + ":" + name;
      StringBuilder out =
          new StringBuilder("otpauth://totp/")
              .append(labelled && !label.isEmpty() ? escape(label) : "Cairn")
              .append("?secret=")
              .append(secret);
      if (labelled && !issuer.isEmpty()) out.append("&issuer=").append(escape(issuer));
      if (!algorithm.equals("SHA1")) out.append("&algorithm=").append(algorithm);
      if (digits != 6) out.append("&digits=").append(digits);
      if (period != 30) out.append("&period=").append(period);
      if (steam) out.append("&encoder=steam");
      return out.toString();
    }

    String displayName() {
      return !issuer.isEmpty() ? issuer : !name.isEmpty() ? name : "Login code";
    }
  }

  /** One scanned Google Authenticator export code. Large exports are split over several. */
  static final class Migration {
    final List<Account> accounts = new ArrayList<>();
    int skipped, batchSize = 1, batchIndex, batchId;
  }

  private static String escape(String s) {
    try {
      return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
    } catch (UnsupportedEncodingException impossible) {
      throw new AssertionError(impossible);
    }
  }

  /** Percent-decoding that leaves malformed escapes as typed instead of refusing the whole code. */
  private static String unescape(String s, boolean plusIsSpace) {
    try {
      return URLDecoder.decode(plusIsSpace ? s : s.replace("+", "%2B"), "UTF-8");
    } catch (UnsupportedEncodingException | IllegalArgumentException e) {
      return s;
    }
  }

  static boolean isMigration(String value) {
    return value.trim().toLowerCase(Locale.ROOT).startsWith("otpauth-migration://");
  }

  static boolean isAddress(String value) {
    String lower = value.trim().toLowerCase(Locale.ROOT);
    return lower.startsWith("otpauth://") || lower.startsWith("steam://");
  }

  /** Reads a typed key or a setup address. */
  static Account parse(String value) {
    String s = value.trim(), lower = s.toLowerCase(Locale.ROOT);
    Account a = new Account();
    if (lower.startsWith("steam://")) {
      a.issuer = "Steam";
      a.steam = true;
      a.digits = 5;
      a.secret = Totp.normalize(s.substring(8));
      return a;
    }
    if (!lower.startsWith("otpauth:")) {
      a.secret = Totp.normalize(s);
      return a;
    }
    if (lower.startsWith("otpauth://hotp"))
      throw new IllegalArgumentException("Counter-based (HOTP) codes are not supported");
    int query = s.indexOf('?');
    if (!lower.startsWith("otpauth://totp") || query < 0)
      throw new IllegalArgumentException("This is not a login code setup address");
    String path = s.substring("otpauth://totp".length(), query);
    String label = unescape(path.startsWith("/") ? path.substring(1) : path, false).trim();
    String tail = s.substring(query + 1);
    if (tail.indexOf('#') >= 0) tail = tail.substring(0, tail.indexOf('#'));
    Map<String, String> args = new HashMap<>();
    for (String part : tail.split("&")) {
      if (part.isEmpty()) continue;
      String[] kv = part.split("=", 2);
      String key = unescape(kv[0], true).toLowerCase(Locale.ROOT);
      if (args.put(key, kv.length == 2 ? unescape(kv[1], true) : "") != null)
        throw new IllegalArgumentException("This setup address repeats a setting");
    }
    int colon = label.indexOf(':');
    a.issuer = args.getOrDefault("issuer", "").trim();
    if (colon >= 0) {
      if (a.issuer.isEmpty()) a.issuer = label.substring(0, colon).trim();
      a.name = label.substring(colon + 1).trim();
    } else a.name = label;
    if (a.name.equalsIgnoreCase(a.issuer)) a.name = "";
    a.issuer = limit(a.issuer, 200);
    a.name = limit(a.name, 200);
    a.steam = args.getOrDefault("encoder", "").equalsIgnoreCase("steam");
    a.algorithm =
        args.getOrDefault("algorithm", "SHA1").toUpperCase(Locale.ROOT).replace("HMAC", "").replace("-", "");
    if (a.algorithm.isEmpty()) a.algorithm = "SHA1";
    a.digits = number(args.get("digits"), a.steam ? 5 : 6);
    a.period = number(args.get("period"), 30);
    if (!Arrays.asList("SHA1", "SHA256", "SHA512").contains(a.algorithm))
      throw new IllegalArgumentException("Unsupported code algorithm: " + limit(a.algorithm, 20));
    if (a.steam ? a.digits != 5 : a.digits < 6 || a.digits > 8)
      throw new IllegalArgumentException("Codes must have 6 to 8 digits");
    if (a.period < 5 || a.period > 600)
      throw new IllegalArgumentException("Unsupported code period");
    a.secret = Totp.normalize(args.getOrDefault("secret", ""));
    return a;
  }

  private static String limit(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max);
  }

  private static int number(String s, int fallback) {
    if (s == null || s.trim().isEmpty()) return fallback;
    try {
      return Integer.parseInt(s.trim());
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException("This setup address has an invalid number");
    }
  }

  // Google Authenticator export: a small protobuf inside a Base64 query value.

  private static final class Proto {
    final byte[] b;
    int at;
    final int end;

    Proto(byte[] b, int at, int end) {
      this.b = b;
      this.at = at;
      this.end = end;
    }

    boolean more() {
      return at < end;
    }

    long varint() {
      long v = 0;
      for (int shift = 0; shift < 64; shift += 7) {
        if (at >= end) throw new IllegalArgumentException("Damaged export code");
        byte x = b[at++];
        v |= (x & 127L) << shift;
        if (x >= 0) return v;
      }
      throw new IllegalArgumentException("Damaged export code");
    }

    Proto message() {
      long n = varint();
      if (n < 0 || n > end - at) throw new IllegalArgumentException("Damaged export code");
      Proto p = new Proto(b, at, at + (int) n);
      at += (int) n;
      return p;
    }

    void skip(int wire) {
      if (wire == 0) varint();
      else if (wire == 2) message();
      else if (wire == 1 || wire == 5) {
        at += wire == 1 ? 8 : 4;
        if (at > end) throw new IllegalArgumentException("Damaged export code");
      } else throw new IllegalArgumentException("Damaged export code");
    }

    byte[] bytes() {
      return Arrays.copyOfRange(b, at, end);
    }

    String text() {
      return new String(b, at, end - at, StandardCharsets.UTF_8);
    }
  }

  static Migration migration(String value) {
    String s = value.trim();
    int data = s.indexOf("data=");
    if (!isMigration(s) || data < 0)
      throw new IllegalArgumentException("This is not a Google Authenticator export code");
    String raw = s.substring(data + 5).split("[&#]", 2)[0];
    byte[] bytes;
    try {
      bytes =
          Base64.getMimeDecoder()
              .decode(unescape(raw, false).replace(' ', '+').replace('-', '+').replace('_', '/'));
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("Damaged export code");
    }
    Migration m = new Migration();
    try {
      Proto p = new Proto(bytes, 0, bytes.length);
      while (p.more()) {
        long tag = p.varint();
        int field = (int) (tag >>> 3), wire = (int) (tag & 7);
        if (field == 1 && wire == 2) entry(m, p.message());
        else if (field == 3 && wire == 0) m.batchSize = (int) p.varint();
        else if (field == 4 && wire == 0) m.batchIndex = (int) p.varint();
        else if (field == 5 && wire == 0) m.batchId = (int) p.varint();
        else p.skip(wire);
      }
    } finally {
      Arrays.fill(bytes, (byte) 0);
    }
    if (m.batchSize < 1 || m.batchSize > 100 || m.batchIndex < 0 || m.batchIndex >= m.batchSize)
      throw new IllegalArgumentException("Damaged export code");
    if (m.accounts.isEmpty() && m.skipped == 0)
      throw new IllegalArgumentException("This export code has no accounts");
    return m;
  }

  private static void entry(Migration m, Proto p) {
    Account a = new Account();
    long algorithm = 0, digits = 0, type = 0;
    while (p.more()) {
      long tag = p.varint();
      int field = (int) (tag >>> 3), wire = (int) (tag & 7);
      if (field == 1 && wire == 2) {
        byte[] key = p.message().bytes();
        a.secret = Totp.encode(key);
        Arrays.fill(key, (byte) 0);
      } else if (field == 2 && wire == 2) a.name = p.message().text().trim();
      else if (field == 3 && wire == 2) a.issuer = p.message().text().trim();
      else if (field == 4 && wire == 0) algorithm = p.varint();
      else if (field == 5 && wire == 0) digits = p.varint();
      else if (field == 6 && wire == 0) type = p.varint();
      else p.skip(wire);
    }
    if (type == 1 || algorithm == 4 || a.secret.length() * 5 / 8 < Totp.MIN_KEY_BYTES) {
      m.skipped++;
      return;
    }
    a.algorithm = algorithm == 2 ? "SHA256" : algorithm == 3 ? "SHA512" : "SHA1";
    a.digits = digits == 2 ? 8 : 6;
    int colon = a.name.indexOf(':');
    if (colon > 0) {
      if (a.issuer.isEmpty()) a.issuer = a.name.substring(0, colon).trim();
      if (a.name.substring(0, colon).trim().equalsIgnoreCase(a.issuer))
        a.name = a.name.substring(colon + 1).trim();
    }
    a.issuer = limit(a.issuer, 200);
    a.name = limit(a.name, 200);
    m.accounts.add(a);
  }
}
