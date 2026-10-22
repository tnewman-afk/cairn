package app.cairn.notes;

import java.util.*;

public final class Note {
  public final String id;
  public String title, body, type = "note", folder = "", tags = "";
  public long modified, trashedAt, passwordChanged;
  public boolean pinned;
  public final LinkedHashMap<String, String> fields = new LinkedHashMap<>();
  public final List<Revision> history = new ArrayList<>();
  public final List<Attachment> attachments = new ArrayList<>();

  public Note() {
    this(UUID.randomUUID().toString(), "", "", System.currentTimeMillis(), false);
  }

  public Note(String id, String title, String body, long modified, boolean pinned) {
    this.id = id;
    this.title = title;
    this.body = body;
    this.modified = modified;
    this.pinned = pinned;
  }

  public String field(String key) {
    return fields.getOrDefault(key, "");
  }

  public void changePassword(String value) {
    String old = field("password");
    if (!value.equals(old)) {
      if (!old.isEmpty()) history.add(0, new Revision(old, System.currentTimeMillis()));
      while (history.size() > 10) history.remove(history.size() - 1);
      passwordChanged = System.currentTimeMillis();
      fields.put("password", value);
    }
  }

  public Note copy() {
    Note n = new Note(id, title, body, modified, pinned);
    n.type = type;
    n.folder = folder;
    n.tags = tags;
    n.trashedAt = trashedAt;
    n.passwordChanged = passwordChanged;
    n.fields.putAll(fields);
    for (Revision r : history) n.history.add(new Revision(r.value, r.when));
    for (Attachment a : attachments)
      n.attachments.add(new Attachment(a.id, a.name, a.mime, a.data.clone()));
    return n;
  }

  public void clear() {
    title = "";
    body = "";
    folder = "";
    tags = "";
    fields.clear();
    history.clear();
    for (Attachment a : attachments) Arrays.fill(a.data, (byte) 0);
    attachments.clear();
  }

  public static final class Revision {
    public final String value;
    public final long when;

    public Revision(String value, long when) {
      this.value = value;
      this.when = when;
    }
  }

  public static final class Attachment {
    public final String id, name, mime;
    public final byte[] data;

    public Attachment(String id, String name, String mime, byte[] data) {
      this.id = id;
      this.name = name;
      this.mime = mime;
      this.data = data;
    }
  }
}
