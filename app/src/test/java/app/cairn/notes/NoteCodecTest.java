package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.*;
import java.util.*;
import org.junit.Test;

public class NoteCodecTest {
  @Test
  public void preservesAllEncryptedMetadata() throws Exception {
    Note note = new Note();
    note.title = "Travel £";
    note.body = "First line\n第二行";
    note.pinned = true;
    List<Note> restored = NoteCodec.decode(NoteCodec.encode(List.of(note)));
    assertEquals(1, restored.size());
    Note b = restored.get(0);
    assertEquals(note.id, b.id);
    assertEquals(note.title, b.title);
    assertEquals(note.body, b.body);
    assertEquals(note.modified, b.modified);
    assertTrue(b.pinned);
  }

  @Test
  public void emptyNotebookRoundTrip() throws Exception {
    assertTrue(NoteCodec.decode(NoteCodec.encode(List.of())).isEmpty());
  }

  @Test(expected = IOException.class)
  public void negativeCountRejected() throws Exception {
    NoteCodec.decode(new byte[] {-1, -1, -1, -1});
  }

  @Test(expected = IOException.class)
  public void excessiveCountRejected() throws Exception {
    NoteCodec.decode(new byte[] {0, 0, 127, 127});
  }

  @Test(expected = IOException.class)
  public void trailingBytesRejected() throws Exception {
    NoteCodec.decode(new byte[] {0, 0, 0, 0, 1});
  }

  @Test(expected = IOException.class)
  public void duplicateIdsRejected() throws Exception {
    Note n = new Note();
    NoteCodec.encode(List.of(n, n));
  }

  @Test(expected = IOException.class)
  public void oversizeTitleRejected() throws Exception {
    Note n = new Note();
    n.title = "a".repeat(241);
    NoteCodec.encode(List.of(n));
  }

  @Test
  public void malformedPayloadsFailWithoutAllocatingFromAttackerLength() throws Exception {
    byte[] valid = NoteCodec.encode(List.of(new Note()));
    for (int length = 0; length < valid.length; length++) {
      try {
        NoteCodec.decode(Arrays.copyOf(valid, length));
        fail("Accepted truncation " + length);
      } catch (IOException expected) {
      }
    }
    byte[] malicious = {0, 0, 0, 1, 127, -1, -1, -1};
    try {
      NoteCodec.decode(malicious);
      fail("Accepted hostile string length");
    } catch (IOException expected) {
    }
  }
}
