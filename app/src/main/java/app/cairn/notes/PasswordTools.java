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
