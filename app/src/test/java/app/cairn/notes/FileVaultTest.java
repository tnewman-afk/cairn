package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.*;
import java.util.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FileVaultTest {
  @Rule public TemporaryFolder temp = new TemporaryFolder();

  private static byte[] data(int length) {
    byte[] b = new byte[length];
    new Random(length).nextBytes(b);
    return b;
  }

  private FileVault store(String name) {
    return new FileVault(new File(temp.getRoot(), name));
  }

  @Test
  public void roundTripsAtChunkBoundaries() throws Exception {
    FileVault files = store("a");
    int c = FileVault.CHUNK;
    for (int length : new int[] {0, 1, c - 1, c, c + 1, 2 * c, 2 * c + 77}) {
      byte[] data = data(length);
      FileVault.Ref r = files.add(new ByteArrayInputStream(data), n -> {});
      assertTrue(files.has(r));
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      files.export(r, out, n -> {});
      assertArrayEquals(data, out.toByteArray());
      Note.Attachment a = FileVault.attachment(r, "a", "b");
      assertEquals(length, FileVault.size(a));
      assertArrayEquals(r.key, FileVault.ref(a).key);
      // Contents never appear in the stored file.
      if (length > 100)
        assertFalse(
            new String(java.nio.file.Files.readAllBytes(files.complete(r.id).toPath()), "ISO-8859-1")
                .contains(new String(Arrays.copyOf(data, 32), "ISO-8859-1")));
    }
  }

  @Test
  public void resumesDownloadsAndRejectsTampering() throws Exception {
    FileVault from = store("a"), to = store("b");
    byte[] data = data(2 * FileVault.CHUNK + 5);
    FileVault.Ref r = from.add(new ByteArrayInputStream(data), n -> {});
    assertFalse(to.receive(r, 0, from.sealed(r, 0)));
    assertEquals(1, to.received(r));
    assertThrows(IOException.class, () -> to.receive(r, 2, from.sealed(r, 2)));
    assertThrows(IOException.class, () -> to.receive(r, 1, from.sealed(r, 0)));
    byte[] bad = from.sealed(r, 1);
    bad[4] ^= 1;
    assertThrows(IOException.class, () -> to.receive(r, 1, bad));
    assertFalse(to.receive(r, 1, from.sealed(r, 1)));
    assertTrue(to.receive(r, 2, from.sealed(r, 2)));
    assertArrayEquals(data, to.contents(r, data.length));
  }

  @Test
  public void failedImportsAndUnusedFilesAreRemoved() throws Exception {
    FileVault files = store("a");
    InputStream broken =
        new InputStream() {
          int left = 3 * FileVault.CHUNK;

          public int read() throws IOException {
            if (left-- == 0) throw new IOException("unplugged");
            return 7;
          }
        };
    assertThrows(IOException.class, () -> files.add(broken, n -> {}));
    assertEquals(0, new File(temp.getRoot(), "a").list().length);
    FileVault.Ref kept = files.add(new ByteArrayInputStream(data(9)), n -> {});
    FileVault.Ref gone = files.add(new ByteArrayInputStream(data(9)), n -> {});
    Note n = new Note();
    n.attachments.add(FileVault.attachment(kept, "a", "b"));
    files.sweep(Collections.singletonList(n));
    assertTrue(files.has(kept));
    assertFalse(files.has(gone));
  }

  @Test
  public void backupCarriesFilesToAnEmptyPhone() throws Exception {
    FileVault from = store("a"), to = store("b");
    byte[] vault = VaultCrypto.encrypt(new byte[] {1, 2, 3}, new byte[32], new byte[16]);
    byte[] data = data(FileVault.CHUNK + 9);
    FileVault.Ref r = from.add(new ByteArrayInputStream(data), n -> {});
    FileVault.Ref absent = new FileVault.Ref(UUID.randomUUID().toString(), 5, new byte[32]);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertEquals(1, BackupBundle.write(out, vault, Arrays.asList(r, absent), from, n -> {}));
    assertArrayEquals(vault, BackupBundle.read(new ByteArrayInputStream(out.toByteArray()), to, n -> {}));
    assertArrayEquals(data, to.contents(r, data.length));
    byte[] cut = Arrays.copyOf(out.toByteArray(), out.size() - 40);
    assertThrows(
        IOException.class, () -> BackupBundle.read(new ByteArrayInputStream(cut), store("c"), n -> {}));
    // Without files, and from older versions, a backup is an ordinary vault file.
    ByteArrayOutputStream plain = new ByteArrayOutputStream();
    BackupBundle.write(plain, vault, Collections.emptyList(), from, n -> {});
    assertArrayEquals(vault, plain.toByteArray());
    assertArrayEquals(vault, BackupBundle.read(new ByteArrayInputStream(vault), to, n -> {}));
  }

  @Test
  public void conflictingEditsKeepFilesFromBothDevices() throws Exception {
    Note a = new Note();
    Note b = a.copy();
    a.modified = 5;
    b.modified = 9;
    a.attachments.add(new Note.Attachment(UUID.randomUUID().toString(), "phone", "", new byte[1]));
    b.attachments.add(new Note.Attachment(UUID.randomUUID().toString(), "desk", "", new byte[1]));
    assertEquals(2, SyncMerge.mergeConflict(a, b).attachments.size());
  }

  @Test
  public void conflictingTextKeepsTheOlderVersion() {
    Note a = new Note();
    a.title = "Plan";
    Note b = a.copy();
    a.body = "Meet at ten";
    a.modified = 5;
    b.body = "Meet at the harbour";
    b.modified = 9;
    assertEquals("Meet at the harbour", SyncMerge.mergeConflict(a, b).body);
    Note other = SyncMerge.otherVersion(a, b);
    assertEquals("Plan (other version)", other.title);
    assertEquals("Meet at ten", other.body);
    b.body = "Meet at ten, by the harbour";
    assertNull(SyncMerge.otherVersion(a, b));
  }

  @Test
  public void sizesReadNaturally() {
    assertEquals("1 byte", FileVault.readable(1));
    assertEquals("250 MB", FileVault.readable(250L << 20));
  }
}
