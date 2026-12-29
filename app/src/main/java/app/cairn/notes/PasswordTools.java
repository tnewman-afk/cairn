package app.cairn.notes;

import java.security.SecureRandom;
import java.util.*;

public final class PasswordTools {
  private static final SecureRandom RANDOM = new SecureRandom();

  public static String password(
      int length,
      boolean lower,
      boolean upper,
      boolean digits,
      boolean symbols,
      boolean unambiguous) {
    if (length < 12 || length > 128) throw new IllegalArgumentException("Choose 12–128 characters");
    List<String> groups = new ArrayList<>();
    if (lower) groups.add("abcdefghijklmnopqrstuvwxyz");
    if (upper) groups.add("ABCDEFGHIJKLMNOPQRSTUVWXYZ");
    if (digits) groups.add("0123456789");
    if (symbols) groups.add("!@#$%^&*()-_=+[]{}:,.?");
    if (groups.isEmpty()) throw new IllegalArgumentException("Select a character group");
    if (unambiguous) groups.replaceAll(s -> s.replaceAll("[Il1O0o]", ""));
    String all = String.join("", groups);
    char[] out = new char[length];
    int i = 0;
    for (String g : groups) out[i++] = g.charAt(RANDOM.nextInt(g.length()));
    while (i < length) out[i++] = all.charAt(RANDOM.nextInt(all.length()));
    for (i = length - 1; i > 0; i--) {
      int j = RANDOM.nextInt(i + 1);
      char c = out[i];
      out[i] = out[j];
      out[j] = c;
    }
    return new String(out);
  }

  public static String passphrase(List<String> words, int count) {
    if (words.size() != 7776 || count < 6 || count > 12)
      throw new IllegalArgumentException("Use 6–12 words");
    List<String> out = new ArrayList<>();
    for (int i = 0; i < count; i++) out.add(words.get(RANDOM.nextInt(words.size())));
    return String.join("-", out);
  }

  public static boolean secret(String key) {
    return key.startsWith("secret:")
        || Arrays.asList(
                "password", "cardnumber", "cvc", "pin", "idnumber", "totp", "recoverycodes")
            .contains(key);
  }

  public static boolean weak(String password) {
    String s = password.toLowerCase(Locale.ROOT);
    return s.length() < 14
        || s.matches("(.)\\1{5,}")
        || s.contains("password")
        || s.contains("qwerty")
        || s.contains("123456")
        || s.contains("letmein");
  }

  static final String[] STRENGTH = {"Very weak", "Weak", "Fair", "Strong", "Very strong"};

  /** A rough 0-4 rating from length, variety, runs and well-known patterns. Shared with the desktop. */
  static int strength(String password) {
    int pool = 0;
    if (password.matches("(?s).*[a-z].*")) pool += 26;
    if (password.matches("(?s).*[A-Z].*")) pool += 26;
    if (password.matches("(?s).*[0-9].*")) pool += 10;
    if (password.matches("(?s).*[^a-zA-Z0-9].*")) pool += 24;
    double length = 0;
    for (int i = 0; i < password.length(); i++) {
      int step = i == 0 ? 9 : Math.abs(password.charAt(i) - password.charAt(i - 1));
      length += step <= 1 ? .3 : 1;
    }
    double bits = pool == 0 ? 0 : length * Math.log(pool) / Math.log(2);
    String lower = password.toLowerCase(Locale.ROOT);
    for (String common : new String[] {"password", "qwerty", "letmein", "welcome", "admin", "123456", "abc123", "iloveyou"})
      if (lower.contains(common)) bits -= common.length() * 5;
    return bits < 30 ? 0 : bits < 50 ? 1 : bits < 68 ? 2 : bits < 88 ? 3 : 4;
  }

  public static Map<String, List<String>> review(List<Note> items) {
    Map<String, Integer> counts = new HashMap<>();
    for (Note n : items)
      if (n.type.equals("login") && n.trashedAt == 0 && !n.field("password").isEmpty())
        counts.merge(n.field("password"), 1, Integer::sum);
    Map<String, List<String>> out = new LinkedHashMap<>();
    for (Note n : items) {
      if (!n.type.equals("login") || n.trashedAt != 0 || n.field("password").isEmpty()) continue;
      List<String> flags = new ArrayList<>();
      if (weak(n.field("password"))) flags.add("Short or common pattern");
      if (counts.get(n.field("password")) > 1) flags.add("Reused");
      if (n.passwordChanged > 0 && System.currentTimeMillis() - n.passwordChanged > 90L * 86400000)
        flags.add("Over 90 days old");
      if (!flags.isEmpty()) out.put(n.id, flags);
    }
    return out;
  }
}
