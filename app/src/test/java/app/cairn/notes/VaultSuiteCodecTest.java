package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.*;
import java.util.*;
import org.junit.Test;

public class VaultSuiteCodecTest {
  private Note login() {
    Note n = new Note();
    n.type = "login";
    n.title = "Example";
    n.fields.put("username", "person@example.test");
    n.changePassword("Old-test-password-123!");
    n.changePassword("New-test-password-456!");
    n.tags = "work";
    n.folder = "Accounts";
    return n;
  }

  private void rejected(Note n) throws Exception {
    assertThrows(IOException.class, () -> NoteCodec.encode(Collections.singletonList(n)));
  }

  @Test
  public void completeItemRoundTrip() throws Exception {
    Note n = login();
    n.attachments.add(
        new Note.Attachment(
            UUID.randomUUID().toString(),
            "test.bin",
            "application/octet-stream",
            new byte[] {1, 2, 3}));
    Note x = NoteCodec.decode(NoteCodec.encode(Collections.singletonList(n))).get(0);
    assertEquals(n.type, x.type);
    assertEquals(n.fields, x.fields);
    assertEquals(n.folder, x.folder);
    assertEquals(n.tags, x.tags);
    assertEquals("Old-test-password-123!", x.history.get(0).value);
    assertArrayEquals(new byte[] {1, 2, 3}, x.attachments.get(0).data);
  }

  @Test
  public void readsOriginalPayload() throws Exception {
    ByteArrayOutputStream b = new ByteArrayOutputStream();
    DataOutputStream o = new DataOutputStream(b);
    o.writeInt(1);
    for (String s :
        new String[] {UUID.randomUUID().toString(), "Original title", "Original body"}) {
      byte[] v = s.getBytes("UTF-8");
      o.writeInt(v.length);
      o.write(v);
    }
    o.writeLong(123);
    o.writeBoolean(true);
    Note n = NoteCodec.decode(b.toByteArray()).get(0);
    assertEquals("note", n.type);
    assertEquals("Original body", n.body);
    assertTrue(n.pinned);
  }

  @Test
  public void rejectsUnknownType() throws Exception {
    Note n = login();
    n.type = "untrusted";
    rejected(n);
  }

  @Test
  public void rejectsExcessiveFields() throws Exception {
    Note n = login();
    for (int i = 0; i < 65; i++) n.fields.put("secret:" + i, "value");
    rejected(n);
  }

  @Test
  public void rejectsLargeAttachment() throws Exception {
    Note n = login();
    n.attachments.add(
        new Note.Attachment(
            UUID.randomUUID().toString(), "large", "bin", new byte[NoteCodec.MAX_ATTACHMENT + 1]));
    rejected(n);
  }

  @Test
  public void boundsPasswordHistory() throws Exception {
    Note n = login();
    for (int i = 0; i < 20; i++) n.changePassword("version" + i);
    assertEquals(10, n.history.size());
    n.history.add(new Note.Revision("extra", 1));
    rejected(n);
  }

  @Test
  public void copyAndClearDoNotEraseOriginalAttachment() {
    Note n = login();
    n.attachments.add(new Note.Attachment(UUID.randomUUID().toString(), "a", "b", new byte[] {7}));
    Note copy = n.copy();
    byte[] held = copy.attachments.get(0).data;
    copy.clear();
    assertArrayEquals(new byte[] {0}, held);
    assertArrayEquals(new byte[] {7}, n.attachments.get(0).data);
    assertFalse(n.fields.isEmpty());
  }

  @Test
  public void rejectsNegativeDatesAndEmptyField() throws Exception {
    Note n = login();
    n.passwordChanged = -1;
    rejected(n);
    n.passwordChanged = 1;
    n.fields.put("", "x");
    rejected(n);
  }

  @Test
  public void duplicateAttachmentIdsRejected() throws Exception {
    Note n = login();
    String id = UUID.randomUUID().toString();
    n.attachments.add(new Note.Attachment(id, "one", "bin", new byte[0]));
    n.attachments.add(new Note.Attachment(id, "two", "bin", new byte[0]));
    rejected(n);
  }
}
