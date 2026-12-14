package app.cairn.notes;

import java.util.Locale;

/** Session-only queries. Vault callers supply non-secret metadata only. */
final class Search {
  static String[] terms(String query) {
    String clean = query.trim().toLowerCase(Locale.ROOT);
    return clean.isEmpty() ? new String[0] : clean.split("\\s+");
  }

  static boolean matches(String text, String[] terms) {
    if (terms.length == 0) return true;
    String lower = text.toLowerCase(Locale.ROOT);
    for (String term : terms) if (!lower.contains(term)) return false;
    return true;
  }

  static String excerpt(String body, String[] terms) {
    int start = 0;
    if (body.length() > 160 && terms.length > 0) {
      String lower = body.toLowerCase(Locale.ROOT);
      for (String term : terms) {
        int at = lower.indexOf(term);
        if (at >= 0) { start = Math.max(0, Math.min(body.length(), at) - 28); break; }
      }
    }
    if (start > 0 && Character.isLowSurrogate(body.charAt(start))) start--;
    int end = Math.min(body.length(), start + 180);
    if (end < body.length() && Character.isLowSurrogate(body.charAt(end))) end--;
    return (start > 0 ? "…" : "") + body.substring(start, end).replaceAll("\\s+", " ").trim()
        + (end < body.length() ? "…" : "");
  }

  static int words(CharSequence body) {
    int count = 0;
    boolean space = true;
    for (int i = 0; i < body.length(); i++) {
      char ch = body.charAt(i);
      if (Character.isWhitespace(ch)) space = true;
      else if (space && Character.isLetterOrDigit(Character.codePointAt(body, i))) {
        count++;
        space = false;
      }
    }
    return count;
  }
}
