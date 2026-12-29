package app.cairn.notes;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * Three-way record merge used by sync; the desktop's {@code merge.rs} applies the same rules.
 *
 * <p>Each side lists {@code id -> SHA-256(record bytes)}. The initiator keeps the list both sides
 * agreed on after their last sync (the base). Comparing local, remote and base per record tells an
 * edit from a deletion without trusting clocks: unchanged-on-one-side records follow the other
 * side, a deletion propagates unless the other side edited the record, and edits on both sides
 * keep the newest while merging password history. New records that exist only on one side each
 * are compared by content so identical items created separately collapse to the smaller ID.
 */
final class SyncMerge {
  private SyncMerge() {}

  static byte[] sha256(byte[]... parts) {
    try {
      MessageDigest d = MessageDigest.getInstance("SHA-256");
      for (byte[] p : parts) d.update(p);
      return d.digest();
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static byte[] recordHash(Note n) {
    byte[] bytes = null;
    try {
      bytes = NoteCodec.recordBytes(n);
      return sha256(bytes);
    } catch (IOException e) {
      throw new IllegalStateException("Stored records are valid", e);
    } finally {
      if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }
  }

  static TreeMap<String, byte[]> manifest(List<Note> notes) {
    TreeMap<String, byte[]> m = new TreeMap<>();
    for (Note n : notes) m.put(n.id, recordHash(n));
    return m;
  }

  private static void put(MessageDigest d, String s) {
    byte[] b = s.getBytes(StandardCharsets.UTF_8);
    d.update(new byte[] {(byte) (b.length >>> 24), (byte) (b.length >>> 16), (byte) (b.length >>> 8), (byte) b.length});
    d.update(b);
  }

  /** Content identity, ignoring ID, timestamps, favourite state and history. */
  static String fingerprint(Note n) {
    try {
      MessageDigest d = MessageDigest.getInstance("SHA-256");
      d.update("cairn-fingerprint-1".getBytes(StandardCharsets.US_ASCII));
      for (String s : new String[] {n.type, n.title, n.body, n.folder, n.tags}) put(d, s);
      d.update((byte) (n.trashedAt != 0 ? 1 : 0));
      List<String> keys = new ArrayList<>(n.fields.keySet());
      Collections.sort(keys);
      for (String k : keys) {
        put(d, k);
        put(d, n.fields.get(k));
      }
      List<String> files = new ArrayList<>();
      for (Note.Attachment a : n.attachments)
        files.add(a.name + "\u0000" + a.mime + "\u0000" + Base64.getEncoder().encodeToString(sha256(a.data)));
      Collections.sort(files);
      for (String f : files) put(d, f);
      return Base64.getEncoder().encodeToString(d.digest());
    } catch (java.security.NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  static final class Plan {
    final List<String> pull = new ArrayList<>(), push = new ArrayList<>();
    final List<String> deleteLocal = new ArrayList<>(), deleteRemote = new ArrayList<>();
    final List<String> conflicts = new ArrayList<>(), newLocal = new ArrayList<>();
    final List<String> newRemote = new ArrayList<>();
    final TreeMap<String, byte[]> agreed = new TreeMap<>();

    List<String> fetch() {
      List<String> out = new ArrayList<>(pull);
      out.addAll(conflicts);
      return out;
    }

    boolean noop() {
      return pull.isEmpty()
          && push.isEmpty()
          && deleteLocal.isEmpty()
          && deleteRemote.isEmpty()
          && conflicts.isEmpty();
    }
  }

  static Plan plan(
      Map<String, byte[]> local,
      Map<String, byte[]> remote,
      Map<String, byte[]> base,
      Set<String> busy) {
    Plan p = new Plan();
    TreeSet<String> ids = new TreeSet<>(local.keySet());
    ids.addAll(remote.keySet());
    for (String id : ids) {
      if (busy.contains(id)) continue;
      byte[] l = local.get(id), r = remote.get(id), b = base.get(id);
      if (l != null && r != null && Arrays.equals(l, r)) p.agreed.put(id, l);
      else if (l != null && r == null) {
        if (b == null) {
          p.push.add(id);
          p.newLocal.add(id);
        } else if (Arrays.equals(b, l)) p.deleteLocal.add(id);
        else p.push.add(id);
      } else if (l == null) {
        if (b == null) {
          p.pull.add(id);
          p.newRemote.add(id);
        } else if (Arrays.equals(b, r)) p.deleteRemote.add(id);
        else p.pull.add(id);
      } else if (Arrays.equals(b, l)) p.pull.add(id);
      else if (Arrays.equals(b, r)) p.push.add(id);
      else p.conflicts.add(id);
    }
    return p;
  }

  static final class Outcome {
    final List<Note> localUpserts = new ArrayList<>(), remoteUpserts = new ArrayList<>();
    final List<String> localDeletes = new ArrayList<>(), remoteDeletes = new ArrayList<>();
    final TreeMap<String, byte[]> agreed = new TreeMap<>();

    boolean localChanges() {
      return !localUpserts.isEmpty() || !localDeletes.isEmpty();
    }

    boolean remoteChanges() {
      return !remoteUpserts.isEmpty() || !remoteDeletes.isEmpty();
    }
  }

  static Outcome resolve(Plan plan, List<Note> local, List<Note> fetched) throws IOException {
    Map<String, Note> mine = new HashMap<>(), theirs = new HashMap<>();
    for (Note n : local) mine.put(n.id, n);
    for (Note n : fetched) theirs.put(n.id, n);
    Outcome out = new Outcome();
    out.agreed.putAll(plan.agreed);

    Set<String> skipPush = new HashSet<>(), skipPull = new HashSet<>();
    Map<String, Deque<String>> byPrint = new HashMap<>();
    for (String id : plan.newRemote) {
      Note n = theirs.get(id);
      if (n == null) throw new IOException("Peer did not send a requested record");
      byPrint.computeIfAbsent(fingerprint(n), k -> new ArrayDeque<>()).push(id);
    }
    for (String lid : plan.newLocal) {
      Note ln = need(mine, lid);
      Deque<String> candidates = byPrint.get(fingerprint(ln));
      if (candidates == null || candidates.isEmpty()) continue;
      String rid = candidates.pop();
      skipPush.add(lid);
      skipPull.add(rid);
      if (lid.compareTo(rid) < 0) {
        out.remoteDeletes.add(rid);
        out.remoteUpserts.add(ln);
        out.agreed.put(lid, recordHash(ln));
      } else {
        out.localDeletes.add(lid);
        Note rn = theirs.get(rid);
        out.agreed.put(rid, recordHash(rn));
        out.localUpserts.add(rn);
      }
    }
    for (String id : plan.push) {
      if (skipPush.contains(id)) continue;
      Note n = need(mine, id);
      out.agreed.put(id, recordHash(n));
      out.remoteUpserts.add(n);
    }
    for (String id : plan.pull) {
      if (skipPull.contains(id)) continue;
      Note n = theirs.get(id);
      if (n == null) throw new IOException("Peer did not send a requested record");
      out.agreed.put(id, recordHash(n));
      out.localUpserts.add(n);
    }
    for (String id : plan.conflicts) {
      Note r = theirs.get(id);
      if (r == null) throw new IOException("Peer did not send a requested record");
      Note merged = mergeConflict(need(mine, id), r);
      out.agreed.put(id, recordHash(merged));
      out.localUpserts.add(merged);
      out.remoteUpserts.add(merged);
      Note other = otherVersion(need(mine, id), r);
      if (other != null) {
        out.agreed.put(other.id, recordHash(other));
        out.localUpserts.add(other);
        out.remoteUpserts.add(other);
      }
    }
    out.localDeletes.addAll(plan.deleteLocal);
    out.remoteDeletes.addAll(plan.deleteRemote);
    return out;
  }

  private static Note need(Map<String, Note> m, String id) throws IOException {
    Note n = m.get(id);
    if (n == null) throw new IOException("Local record changed during sync");
    return n;
  }

  private static int compareHash(byte[] a, byte[] b) {
    for (int i = 0; i < a.length; i++) {
      int c = Integer.compare(a[i] & 255, b[i] & 255);
      if (c != 0) return c;
    }
    return 0;
  }

  private static int order(Note local, Note remote) {
    int order = Long.compare(local.modified, remote.modified);
    return order != 0 ? order : compareHash(recordHash(local), recordHash(remote));
  }

  /**
   * When both sides rewrote the same text, the older text as a note of its own, so nothing a
   * person wrote disappears. Null when the newer text already contains it.
   */
  static Note otherVersion(Note local, Note remote) {
    Note winner = order(local, remote) > 0 ? local : remote, loser = winner == local ? remote : local;
    if (loser.body.trim().isEmpty() || loser.trashedAt != 0 || winner.body.contains(loser.body.trim()))
      return null;
    String title = loser.title.trim().isEmpty() ? "Untitled note" : loser.title;
    String suffix = " (other version)";
    if (title.length() + suffix.length() > NoteCodec.MAX_TITLE)
      title = title.substring(0, title.offsetByCodePoints(0, Math.min(title.codePointCount(0, title.length()), 100)));
    Note copy = new Note(UUID.randomUUID().toString(), title + suffix, loser.body, loser.modified, false);
    copy.folder = loser.folder;
    copy.tags = loser.tags;
    return copy;
  }

  /** Both sides edited one record: the later edit wins and both password histories are kept. */
  static Note mergeConflict(Note local, Note remote) {
    int order = order(local, remote);
    Note winner = order > 0 ? local : remote, loser = order > 0 ? remote : local;
    Note merged = winner.copy();
    List<Note.Revision> revisions = new ArrayList<>(winner.history);
    revisions.addAll(loser.history);
    String lost = loser.field("password");
    if (!lost.isEmpty() && !lost.equals(winner.field("password")))
      revisions.add(
          new Note.Revision(lost, loser.passwordChanged > 0 ? loser.passwordChanged : loser.modified));
    revisions.sort(
        (a, b) -> a.when != b.when ? Long.compare(b.when, a.when) : a.value.compareTo(b.value));
    // A file added on either side survives. Removing one again is easy; losing one is not.
    Set<String> files = new HashSet<>();
    for (Note.Attachment a : merged.attachments) files.add(a.id);
    for (Note.Attachment a : loser.attachments)
      if (merged.attachments.size() < NoteCodec.MAX_ATTACHMENTS && files.add(a.id))
        merged.attachments.add(new Note.Attachment(a.id, a.name, a.mime, a.data.clone()));
    String current = merged.field("password");
    Set<String> seen = new HashSet<>();
    merged.history.clear();
    for (Note.Revision r : revisions)
      if (!r.value.equals(current) && seen.add(r.value) && merged.history.size() < 10)
        merged.history.add(new Note.Revision(r.value, r.when));
    return merged;
  }

  /**
   * Applies changes in place so list order stays stable. Replaced and removed records are not
   * wiped here: the caller may still need them to roll back a failed save.
   */
  static void apply(List<Note> notes, List<Note> upserts, Collection<String> deletes) {
    Set<String> gone = new HashSet<>(deletes);
    notes.removeIf(n -> gone.contains(n.id));
    for (Note u : upserts) {
      int index = -1;
      for (int i = 0; i < notes.size(); i++)
        if (notes.get(i).id.equals(u.id)) {
          index = i;
          break;
        }
      if (index < 0) notes.add(u.copy());
      else notes.set(index, u.copy());
    }
  }
}
