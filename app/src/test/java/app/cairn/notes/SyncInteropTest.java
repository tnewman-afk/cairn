package app.cairn.notes;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/**
 * Pairs and syncs the phone's sync code with the real desktop engine over a socket. Runs when the
 * desktop test peer is built: {@code cargo build -p cairn-core --example peer} in desktop/.
 */
public class SyncInteropTest {
  private static Path peerBinary() {
    Path root = SyncVectorsTest.testdata().getParent();
    for (String name : new String[] {"peer.exe", "peer"}) {
      Path p = root.resolve("target/debug/examples/" + name);
      if (Files.isExecutable(p)) return p;
    }
    return null;
  }

  /** An in-memory vault standing in for MainActivity. */
  static final class MemHost implements SyncClient.Host {
    final List<Note> notes = new ArrayList<>();
    long version = 1;
    final FileVault files;

    MemHost(FileVault files) {
      this.files = files;
    }

    @Override
    public FileVault files() {
      return files;
    }

    @Override
    public synchronized List<FileVault.Ref> fileRefs() {
      return files == null ? Collections.emptyList() : FileVault.refs(notes);
    }

    @Override
    public synchronized SyncClient.Snapshot snapshot() {
      List<Note> copy = new ArrayList<>();
      for (Note n : notes) copy.add(n.copy());
      return new SyncClient.Snapshot(copy, version, Collections.emptySet());
    }

    @Override
    public synchronized long apply(long ifVersion, List<Note> upserts, List<String> deletes) {
      if (ifVersion != version) return -1;
      SyncMerge.apply(notes, upserts, deletes);
      return ++version;
    }

    @Override
    public void saveState(byte[] encoded) throws IOException {
      SyncState.decode(encoded);
    }

    MemHost() {
      this(null);
    }

    synchronized void edit(java.util.function.Consumer<List<Note>> f) {
      f.accept(notes);
      version++;
    }

    synchronized String titles() {
      List<String> t = new ArrayList<>();
      for (Note n : notes) t.add(n.title);
      Collections.sort(t);
      return String.join("|", t);
    }
  }

  private static Note login(String title) {
    Note n = new Note();
    n.type = "login";
    n.title = title;
    return n;
  }

  private static void eventually(String what, java.util.function.BooleanSupplier ok) throws Exception {
    long deadline = System.currentTimeMillis() + 20_000;
    while (!ok.getAsBoolean()) {
      assertTrue("timed out: " + what, System.currentTimeMillis() < deadline);
      Thread.sleep(25);
    }
  }

  @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

  private static String await(BlockingQueue<String> lines, String prefix, String wanted) throws Exception {
    String seen = null;
    long deadline = System.currentTimeMillis() + 20_000;
    while (System.currentTimeMillis() < deadline && !wanted.equals(seen)) {
      String l = lines.poll(1, TimeUnit.SECONDS);
      if (l != null && l.startsWith(prefix)) seen = l.substring(prefix.length());
    }
    return seen;
  }

  private static String hash(byte[] b) {
    StringBuilder s = new StringBuilder();
    for (byte x : SyncMerge.sha256(b)) s.append(String.format("%02x", x & 255));
    return s.toString();
  }

  @Test
  public void pairsAndSyncsWithDesktopEngine() throws Exception {
    Path binary = peerBinary();
    assumeTrue("desktop test peer not built", binary != null);
    ProcessBuilder launch = new ProcessBuilder(binary.toString(), "Desk 1,Shared login");
    int cable;
    try (java.net.ServerSocket free = new java.net.ServerSocket(0)) {
      cable = free.getLocalPort();
    }
    launch.environment().put("CAIRN_TEST_USB", "127.0.0.1:" + cable);
    Process peer = launch.start();
    BlockingQueue<String> lines = new LinkedBlockingQueue<>();
    Thread reader =
        new Thread(
            () -> {
              try (BufferedReader r =
                  new BufferedReader(new InputStreamReader(peer.getInputStream(), StandardCharsets.UTF_8))) {
                for (String l; (l = r.readLine()) != null; ) lines.add(l);
              } catch (IOException ignored) {
              }
            });
    reader.setDaemon(true);
    reader.start();
    Writer commands = new OutputStreamWriter(peer.getOutputStream(), StandardCharsets.UTF_8);
    try {
      String first = lines.poll(20, TimeUnit.SECONDS);
      assertNotNull(first);
      int port = Integer.parseInt(first.substring("PORT ".length()));

      MemHost phone = new MemHost(new FileVault(temp.newFolder("files")));
      phone.edit(n -> {
        n.add(login("Phone 1"));
        n.add(login("Phone 2"));
        n.add(login("Phone 3"));
        n.add(login("Phone 4"));
      });
      String[] shownCode = new String[1];
      boolean[] paired = new boolean[1];
      SyncManager manager =
          new SyncManager(
              phone,
              SyncState.generate("JUnit phone"),
              new SyncManager.Listener() {
                public void changed() {}

                public void pairing(SyncClient c, String name, String code) {
                  shownCode[0] = code;
                  c.answer(true);
                }

                public void paired(String name) {
                  paired[0] = true;
                }

                public void pairFailed(String reason) {
                  fail("pairing failed: " + reason);
                }

                public void vaultUpdated() {}
              });
      manager.start();
      manager.pair("127.0.0.1", port);

      String union = "Desk 1|Phone 1|Phone 2|Phone 3|Phone 4|Shared login";
      eventually("first sync", () -> phone.titles().equals(union));
      assertTrue(paired[0]);
      String desktopCode = null, desktopTitles = null;
      long deadline = System.currentTimeMillis() + 20_000;
      while (System.currentTimeMillis() < deadline && !union.equals(desktopTitles)) {
        String l = lines.poll(1, TimeUnit.SECONDS);
        if (l == null) continue;
        if (l.startsWith("CODE ")) desktopCode = l.substring(5);
        if (l.startsWith("TITLES ")) desktopTitles = l.substring(7);
      }
      assertEquals("both screens show one code", shownCode[0], desktopCode);
      assertEquals(union, desktopTitles);

      // A change on the computer arrives over the open connection.
      commands.write("add Added on desk\n");
      commands.flush();
      eventually("live update", () -> phone.titles().contains("Added on desk"));

      // A deletion on the phone reaches the computer and is not resurrected.
      phone.edit(n -> n.removeIf(x -> x.title.equals("Phone 2")));
      manager.localChanged();
      String expected = "Added on desk|Desk 1|Phone 1|Phone 3|Phone 4|Shared login";
      String seen = null;
      deadline = System.currentTimeMillis() + 20_000;
      while (System.currentTimeMillis() < deadline && !expected.equals(seen)) {
        String l = lines.poll(1, TimeUnit.SECONDS);
        if (l != null && l.startsWith("TITLES ")) seen = l.substring(7);
      }
      assertEquals(expected, seen);
      assertEquals(expected, phone.titles());
      assertEquals(1, manager.status().size());
      assertTrue(manager.status().get(0).connected);
      assertEquals("Wi-Fi", manager.status().get(0).transport);

      // A file attached on the phone arrives whole on the computer, and the other way round.
      byte[] data = new byte[2 * FileVault.CHUNK + 12345];
      new Random(4).nextBytes(data);
      FileVault.Ref ref = phone.files.add(new ByteArrayInputStream(data), n -> {});
      phone.edit(n -> n.get(0).attachments.add(FileVault.attachment(ref, "phone.bin", "")));
      manager.localChanged();
      assertEquals("phone.bin:" + hash(data), await(lines, "FILES ", "phone.bin:" + hash(data)));
      commands.write("attach Desk 1\n");
      commands.flush();
      byte[] desk = new byte[2_500_000];
      for (int i = 0; i < desk.length; i++) desk[i] = (byte) (i * 7);
      eventually(
          "file from the computer",
          () ->
              phone.fileRefs().stream()
                  .anyMatch(r -> !r.id.equals(ref.id) && r.size == desk.length && phone.files.has(r)));
      for (FileVault.Ref r : phone.fileRefs())
        if (!r.id.equals(ref.id)) assertArrayEquals(desk, phone.files.contents(r, 5_000_000));

      // Plugging in a cable takes over from Wi-Fi without losing anything.
      UsbLink usb =
          new UsbLink(
              new UsbLink.Listener() {
                public void cable(boolean connected) {}

                public void incoming(SyncLink link) {
                  manager.incoming(link);
                }
              },
              n -> {
                try {
                  return n.isLoopback();
                } catch (java.net.SocketException e) {
                  return false;
                }
              },
              cable);
      usb.start();
      eventually(
          "cable takes over",
          () -> {
            SyncManager.Status s = manager.status().get(0);
            return s.connected && s.transport.equals("USB cable");
          });
      phone.edit(n -> n.add(login("Added over USB")));
      manager.localChanged();
      String wired = "Added on desk|Added over USB|Desk 1|Phone 1|Phone 3|Phone 4|Shared login";
      assertEquals(wired, await(lines, "TITLES ", wired));
      eventually(
          "nothing left to sync",
          () ->
              manager.overview(SyncMerge.manifest(phone.snapshot().notes)).state
                  == SyncManager.State.SYNCED);
      phone.edit(n -> n.add(login("Not sent yet")));
      SyncManager.Overview o = manager.overview(SyncMerge.manifest(phone.snapshot().notes));
      assertEquals(1, o.pending);
      assertEquals(SyncManager.State.WAITING, o.state);
      assertTrue(manager.events().size() > 3);
      usb.stop();
      manager.stop();
    } finally {
      try {
        commands.write("quit\n");
        commands.flush();
      } catch (IOException ignored) {
      }
      peer.destroy();
    }
  }
}
