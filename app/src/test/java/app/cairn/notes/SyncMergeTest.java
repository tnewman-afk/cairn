package app.cairn.notes;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/** The same scenarios as the desktop's merge tests: union, no duplicates, deletes and conflicts. */
public class SyncMergeTest {
  private static Note note(String title) {
    Note n = new Note();
    n.type = "login";
    n.title = title;
    return n;
  }

  private static Note byTitle(List<Note> list, String title) {
    for (Note n : list) if (n.title.equals(title)) return n;
    return null;
  }

  /** One round with the same steps as the network protocol. */
  private static void sync(List<Note> a, List<Note> b, Map<String, byte[]> base) throws Exception {
    SyncMerge.Plan p =
        SyncMerge.plan(SyncMerge.manifest(a), SyncMerge.manifest(b), base, Collections.emptySet());
    List<Note> fetched = new ArrayList<>();
    for (String id : p.fetch()) for (Note n : b) if (n.id.equals(id)) fetched.add(n.copy());
    SyncMerge.Outcome o = SyncMerge.resolve(p, a, fetched);
    List<Note> remoteUpserts = new ArrayList<>();
    for (Note n : o.remoteUpserts) remoteUpserts.add(n.copy());
    SyncMerge.apply(a, o.localUpserts, o.localDeletes);
    SyncMerge.apply(b, remoteUpserts, o.remoteDeletes);
    base.clear();
    base.putAll(o.agreed);
    Map<String, byte[]> ma = SyncMerge.manifest(a), mb = SyncMerge.manifest(b);
    assertEquals(ma.keySet(), mb.keySet());
    for (String id : ma.keySet()) assertArrayEquals(ma.get(id), mb.get(id));
  }

  @Test
  public void firstSyncCopiesMissingItemsWithoutDuplicates() throws Exception {
    List<Note> phone = new ArrayList<>(), pc = new ArrayList<>();
    for (String t : new String[] {"Phone 1", "Phone 2", "Phone 3", "Phone 4"}) phone.add(note(t));
    pc.add(note("PC only"));
    Note twin = note("Same on both");
    twin.fields.put("password", "x");
    Note twin2 = twin.copy();
    Note separate = new Note();
    separate.type = twin2.type;
    separate.title = twin2.title;
    separate.fields.putAll(twin2.fields);
    phone.add(twin);
    pc.add(separate);
    sync(phone, pc, new TreeMap<>());
    assertEquals(6, phone.size());
    assertEquals(6, pc.size());
  }

  @Test
  public void editsDeletesAndConflicts() throws Exception {
    List<Note> phone = new ArrayList<>(), pc = new ArrayList<>();
    for (String t : new String[] {"One", "Two", "Three", "Four"}) phone.add(note(t));
    Map<String, byte[]> base = new TreeMap<>();
    sync(phone, pc, base);

    byTitle(pc, "One").body = "edited on pc";
    String two = byTitle(phone, "Two").id;
    phone.remove(byTitle(phone, "Two"));
    sync(phone, pc, base);
    assertEquals("edited on pc", byTitle(phone, "One").body);
    assertNull("deleted items stay deleted", byTitle(pc, "Two"));

    byTitle(phone, "Three").body = "kept";
    pc.remove(byTitle(pc, "Three"));
    sync(phone, pc, base);
    assertEquals("an edit beats a deletion", "kept", byTitle(pc, "Three").body);

    Note a = byTitle(phone, "Four"), b = byTitle(pc, "Four");
    a.changePassword("from-phone");
    a.modified = 100;
    b.changePassword("from-pc");
    b.modified = 200;
    sync(phone, pc, base);
    Note merged = byTitle(phone, "Four");
    assertEquals("from-pc", merged.field("password"));
    boolean kept = false;
    for (Note.Revision r : merged.history) kept |= r.value.equals("from-phone");
    assertTrue("the losing password stays in history", kept);
    assertFalse(two.isEmpty());
  }

  @Test
  public void recordsOpenInAnEditorWait() {
    List<Note> phone = new ArrayList<>(List.of(note("Editing")));
    SyncMerge.Plan p =
        SyncMerge.plan(
            SyncMerge.manifest(phone),
            new TreeMap<>(),
            new TreeMap<>(),
            Collections.singleton(phone.get(0).id));
    assertTrue(p.noop());
  }
}
