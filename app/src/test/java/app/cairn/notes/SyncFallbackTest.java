package app.cairn.notes;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.Test;

public class SyncFallbackTest {
  private static void eventually(java.util.function.BooleanSupplier yes) throws Exception {
    long until = System.currentTimeMillis() + 20000;
    while (!yes.getAsBoolean()) {
      assertTrue("Timed out waiting for fallback sync", System.currentTimeMillis() < until);
      Thread.sleep(25);
    }
  }

  @Test
  public void wifiLossUsesSecondaryStreamWithSameKeyAndMergeBase() throws Exception {
    Path root = SyncVectorsTest.testdata().getParent();
    Path peer =
        root.resolve(
            "target/debug/examples/peer"
                + (System.getProperty("os.name").startsWith("Windows") ? ".exe" : ""));
    assumeTrue(Files.isExecutable(peer));
    Process desktop =
        new ProcessBuilder(peer.toString(), "Existing desk item")
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    SyncManager manager = null;
    try (BufferedReader lines =
            new BufferedReader(new InputStreamReader(desktop.getInputStream()));
        Writer commands = new OutputStreamWriter(desktop.getOutputStream())) {
      int port = Integer.parseInt(lines.readLine().substring(5));
      AtomicBoolean wifi = new AtomicBoolean(true);
      AtomicReference<SyncLink> wifiLink = new AtomicReference<>();
      AtomicInteger confirmations = new AtomicInteger();
      SyncLink.Connector connector =
          new SyncLink.Connector() {
            public List<String> bluetoothDevices() {
              return List.of("bt:AA:BB:CC:DD:EE:FF");
            }

            public SyncLink connect(String host, int p, boolean setup) throws IOException {
              if (host.startsWith("bt:")) return SyncLink.TCP.connect("127.0.0.1", port, false);
              if (!wifi.get()) throw new IOException("Wi-Fi unavailable");
              SyncLink link = SyncLink.TCP.connect(host, p, false);
              wifiLink.set(link);
              return link;
            }
          };
      SyncInteropTest.MemHost phone = new SyncInteropTest.MemHost(null);
      manager =
          new SyncManager(
              phone,
              SyncState.generate("Phone"),
              new SyncManager.Listener() {
                public void changed() {}

                public void vaultUpdated() {}

                public void paired(String name) {}

                public void pairing(SyncClient c, String name, String code) {
                  confirmations.incrementAndGet();
                  c.answer(true);
                }

                public void pairFailed(String reason) {
                  throw new AssertionError(reason);
                }
              },
              connector);
      manager.start();
      manager.pair("127.0.0.1", port);
      SyncManager active = manager;
      eventually(
          () ->
              phone.titles().equals("Existing desk item")
                  && !active.status().isEmpty()
                  && active.status().get(0).lastSync > 0);
      SyncState before = manager.identity();
      byte[] publicKey = before.peers.get(0).key.clone();
      TreeMap<String, byte[]> base = before.peers.get(0).base;
      manager.setBluetooth(true);
      wifi.set(false);
      wifiLink.get().close();
      eventually(
          () ->
              !active.status().isEmpty()
                  && active.status().get(0).connected
                  && active.status().get(0).transport.equals("Bluetooth"));
      commands.write("add Arrived over fallback\n");
      commands.flush();
      eventually(() -> phone.titles().contains("Arrived over fallback"));
      SyncState after = manager.identity();
      assertEquals(1, confirmations.get());
      assertEquals(1, after.peers.size());
      assertArrayEquals(publicKey, after.peers.get(0).key);
      assertEquals("127.0.0.1", after.peers.get(0).host);
      assertEquals("AA:BB:CC:DD:EE:FF", after.peers.get(0).bluetooth);
      assertTrue(after.peers.get(0).base.keySet().containsAll(base.keySet()));
      before.wipe();
      after.wipe();
    } finally {
      if (manager != null) manager.stop();
      desktop.destroy();
    }
  }
}
