package app.cairn.notes;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Test;

public class SetupTransferTest {
  static final String PASSWORD = "existing notebook password";

  static Path binary() {
    Path root = SyncVectorsTest.testdata().getParent();
    for (String n : new String[] {"setup_peer.exe", "setup_peer"}) {
      Path p = root.resolve("target/debug/examples/" + n);
      if (Files.isExecutable(p)) return p;
    }
    return null;
  }

  static class Listener implements SetupTransfer.Listener {
    final BlockingQueue<Object> result = new LinkedBlockingQueue<>();
    String code;

    public void code(String name, String digits, Consumer<Boolean> answer) {
      code = digits;
      answer.accept(true);
    }

    public void received(byte[] sealed, SyncState state) {
      result.add(new Object[] {sealed, state});
    }

    public void done() {
      result.add("done");
    }

    public void error(String message) {
      result.add(new IOException(message));
    }
  }

  @Test
  public void phoneReceivesDesktopVaultWithExistingPassword() throws Exception {
    Path peer = binary();
    assumeTrue("setup peer not built", peer != null);
    Process p =
        new ProcessBuilder(peer.toString()).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
      String first = out.readLine();
      assertTrue(first, first.startsWith("PORT "));
      Listener listener = new Listener();
      try (SetupTransfer transfer = new SetupTransfer(listener)) {
        transfer.receive("127.0.0.1:" + first.substring(5), "Phone", SyncLink.TCP);
        Object value = listener.result.poll(20, TimeUnit.SECONDS);
        assertTrue(String.valueOf(value), value instanceof Object[]);
        Object[] got = (Object[]) value;
        byte[] sealed = (byte[]) got[0];
        SyncState state = (SyncState) got[1];
        byte[] key = VaultCrypto.derive(PASSWORD.toCharArray(), VaultCrypto.salt(sealed));
        assertEquals(
            "Existing item", NoteCodec.decode(VaultCrypto.decrypt(sealed, key)).get(0).title);
        assertEquals(1, state.peers.size());
        assertFalse(Arrays.equals(state.publicKey, state.peers.get(0).key));
        assertEquals("CODE " + listener.code, out.readLine());
        assertEquals("DONE", out.readLine());
        Arrays.fill(key, (byte) 0);
        state.wipe();
      }
    } finally {
      p.destroy();
    }
  }

  @Test
  public void desktopReceivesPhoneVaultWithExistingPassword() throws Exception {
    Path peer = binary();
    assumeTrue("setup peer not built", peer != null);
    Listener listener = new Listener();
    AtomicReference<SyncState.Peer> paired = new AtomicReference<>();
    byte[] salt = VaultCrypto.randomSalt(), key = VaultCrypto.derive(PASSWORD.toCharArray(), salt);
    Note n = new Note();
    n.title = "Existing item";
    n.type = "login";
    byte[] sealed = VaultCrypto.encrypt(NoteCodec.encode(List.of(n)), key, salt);
    try (SetupTransfer transfer = new SetupTransfer(listener)) {
      transfer.offer(
          SyncState.generate("Phone source"),
          new SetupTransfer.Source() {
            public SetupTransfer.Snapshot backup() {
              return new SetupTransfer.Snapshot(sealed, SyncMerge.manifest(List.of(n)));
            }

            public void paired(SyncState.Peer p) {
              paired.set(p);
            }
          });
      Process p =
          new ProcessBuilder(peer.toString(), "receive", "127.0.0.1:" + transfer.port)
              .redirectError(ProcessBuilder.Redirect.INHERIT)
              .start();
      try (BufferedReader out = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
        assertEquals("done", listener.result.poll(20, TimeUnit.SECONDS));
        assertNotNull(paired.get());
        SyncMerge.Plan deletion =
            SyncMerge.plan(
                new TreeMap<>(), paired.get().base, paired.get().base, Collections.emptySet());
        assertEquals(1, deletion.deleteRemote.size());
        assertTrue(deletion.pull.isEmpty());
        assertEquals("CODE " + listener.code, out.readLine());
        assertEquals("RECEIVED", out.readLine());
      } finally {
        p.destroy();
      }
    } finally {
      Arrays.fill(key, (byte) 0);
    }
  }

  @Test
  public void phoneToPhoneRejectionNeverReadsVaultOrPairs() throws Exception {
    Listener source =
        new Listener() {
          public void code(String n, String c, Consumer<Boolean> a) {
            a.accept(false);
          }
        };
    try (SetupTransfer offer = new SetupTransfer(source);
        SetupTransfer receiver = new SetupTransfer(new Listener())) {
      offer.offer(
          SyncState.generate("Source"),
          new SetupTransfer.Source() {
            public SetupTransfer.Snapshot backup() {
              fail("export before confirmation");
              return null;
            }

            public void paired(SyncState.Peer p) {
              fail("paired rejected device");
            }
          });
      Listener target = new Listener();
      try (SetupTransfer t = new SetupTransfer(target)) {
        t.receive("127.0.0.1:" + offer.port, "Target", SyncLink.TCP);
        assertTrue(target.result.poll(5, TimeUnit.SECONDS) instanceof IOException);
      }
    }
  }

  @Test
  public void oldPairingsMigrateAndBothTransportsAreRetained() throws Exception {
    SyncState state = SyncState.generate("Old");
    byte[] encoded = state.encode();
    int flag = 8 + 32 + 32 + 4 + 3 + 1;
    byte[] legacy = new byte[encoded.length - 1];
    System.arraycopy(encoded, 0, legacy, 0, flag);
    System.arraycopy(encoded, flag + 1, legacy, flag, encoded.length - flag - 1);
    System.arraycopy(
        "CSYNC001".getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, legacy, 0, 8);
    SyncState old = SyncState.decode(legacy);
    assertArrayEquals(state.publicKey, old.publicKey);
    assertFalse(old.bluetoothEnabled);
    state.bluetoothEnabled = true;
    SyncState.Peer p = new SyncState.Peer();
    p.key = new byte[32];
    p.host = "192.168.1.1";
    p.port = 47812;
    p.bluetooth = "AA:BB:CC:DD:EE:FF";
    state.peers.add(p);
    SyncState decoded = SyncState.decode(state.encode());
    assertTrue(decoded.bluetoothEnabled);
    assertEquals(p.host, decoded.peers.get(0).host);
    assertEquals(p.bluetooth, decoded.peers.get(0).bluetooth);
  }
}
