package app.cairn.notes;

import java.io.*;
import java.util.*;

public final class CsvVault {
  public static List<List<String>> parse(String text) throws IOException {
    if (text.length() > 4 * 1024 * 1024) throw new IOException("CSV is too large");
    if (text.startsWith("\ufeff")) text = text.substring(1);
    List<List<String>> rows = new ArrayList<>();
    List<String> row = new ArrayList<>();
    StringBuilder cell = new StringBuilder();
    boolean quote = false, closed = false, start = true;
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (quote) {
        if (c == '"') {
          if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
            cell.append('"');
            i++;
          } else {
            quote = false;
            closed = true;
          }
        } else cell.append(c);
      } else if (c == '"') {
        if (!start) throw new IOException("Unexpected quote");
        quote = true;
        start = false;
      } else if (c == ',' || c == '\r' || c == '\n') {
        row.add(cell.toString());
        cell.setLength(0);
        closed = false;
        start = true;
        if (c != ',') {
          if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
          rows.add(row);
          row = new ArrayList<>();
          if (rows.size() > 3001) throw new IOException("Too many rows");
        }
      } else {
        if (closed) throw new IOException("Text after quote");
        cell.append(c);
        start = false;
      }
      if (cell.length() > NoteCodec.MAX_BODY) throw new IOException("CSV cell too large");
      if (row.size() > 100) throw new IOException("Too many columns");
    }
    if (quote) throw new IOException("Unclosed quote");
    if (cell.length() > 0 || !row.isEmpty() || closed) {
      row.add(cell.toString());
      rows.add(row);
    }
    return rows;
  }

  public static List<Note> read(String text) throws IOException {
    List<List<String>> rows = parse(text);
    if (rows.isEmpty()) throw new IOException("Empty CSV");
    List<String> headers = new ArrayList<>();
    for (String h : rows.get(0)) headers.add(h.trim().toLowerCase(Locale.ROOT));
    if (new HashSet<>(headers).size() != headers.size() || headers.contains(""))
      throw new IOException("Duplicate/empty headers");
    if (!headers.contains("name") && !headers.contains("title") && !headers.contains("url"))
      throw new IOException("Unrecognised CSV columns");
    List<Note> out = new ArrayList<>();
    for (int i = 1; i < rows.size(); i++) {
      List<String> r = rows.get(i);
      if (r.size() == 1 && r.get(0).isEmpty()) continue;
      if (r.size() != headers.size()) throw new IOException("Inconsistent CSV columns");
      Map<String, String> values = new LinkedHashMap<>();
      for (int j = 0; j < headers.size(); j++) values.put(headers.get(j), r.get(j));
      Note n = new Note();
      n.title = values.getOrDefault("name", values.getOrDefault("title", "Imported item"));
      n.body = values.getOrDefault("note", values.getOrDefault("notes", ""));
      n.folder = values.getOrDefault("folder", "");
      n.tags = values.getOrDefault("tags", "");
      String type = values.getOrDefault("type", "");
      if (Arrays.asList("login", "card", "identity", "document", "custom", "note").contains(type))
        n.type = type;
      else
        n.type =
            !values.getOrDefault("cardnumber", "").isEmpty()
                ? "card"
                : !values.getOrDefault("full_name", "").isEmpty()
                    ? "identity"
                    : (headers.contains("password") || headers.contains("url")) ? "login" : "note";
      for (Map.Entry<String, String> e : values.entrySet()) {
        String k = e.getKey(), v = e.getValue();
        if (v.isEmpty()
            || Arrays.asList(
                    "name",
                    "title",
                    "note",
                    "notes",
                    "folder",
                    "tags",
                    "type",
                    "android_package",
                    "android_signer")
                .contains(k)) continue;
        if (k.equals("login_uri")) k = "url";
        if (k.equals("login_username")) k = "username";
        if (k.equals("login_password")) k = "password";
        if (!KNOWN.contains(k) && !k.startsWith("secret:") && !k.startsWith("text:"))
          k = "secret:" + k;
        n.fields.put(k, v);
      }
      if (n.fields.containsKey("password")) n.passwordChanged = System.currentTimeMillis();
      out.add(n);
    }
    byte[] validation = NoteCodec.encode(out);
    Arrays.fill(validation, (byte) 0);
    return out;
  }

  private static final Set<String> KNOWN =
      new HashSet<>(
          Arrays.asList(
              "url",
              "username",
              "password",
              "totp",
              "cardholdername",
              "cardnumber",
              "cvc",
              "pin",
              "expirydate",
              "zipcode",
              "full_name",
              "phone_number",
              "email",
              "address1",
              "address2",
              "city",
              "country",
              "state",
              "idnumber",
              "documenttype",
              "issuer",
              "documentexpiry"));

  private static String escape(String value) {
    return "\"" + value.replace("\"", "\"\"") + "\"";
  }

  public static String write(List<Note> items) {
    LinkedHashSet<String> headers =
        new LinkedHashSet<>(Arrays.asList("name", "type", "note", "folder", "tags"));
    for (Note n : items)
      if (n.trashedAt == 0 && !n.type.equals("folder"))
        for (String k : n.fields.keySet()) if (!k.startsWith("android_")) headers.add(k);
    StringBuilder out = new StringBuilder();
    List<String> h = new ArrayList<>(headers);
    out.append(String.join(",", h.stream().map(CsvVault::escape).toArray(String[]::new)))
        .append("\r\n");
    for (Note n : items) {
      if (n.trashedAt != 0 || n.type.equals("folder")) continue;
      List<String> values = new ArrayList<>();
      for (String k : h)
        values.add(
            escape(
                k.equals("name")
                    ? n.title
                    : k.equals("type")
                        ? n.type
                        : k.equals("note")
                            ? n.body
                            : k.equals("folder")
                                ? n.folder
                                : k.equals("tags") ? n.tags : n.field(k)));
      out.append(String.join(",", values)).append("\r\n");
    }
    return out.toString();
  }
}
