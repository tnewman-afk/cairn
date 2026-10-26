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

  @Test
  public void pairsAndSyncsWithDesktopEngine() throws Exception {
    Path binary = peerBinary();
    assumeTrue("desktop test peer not built", binary != null);
    Process peer = new ProcessBuilder(binary.toString(), "Desk 1,Shared login").start();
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

      MemHost phone = new MemHost();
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
