package app.cairn.notes;

import android.Manifest;
import android.app.AlertDialog;
import android.bluetooth.*;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** First-run joining and explicit offers from an already unlocked device. */
final class DeviceSetup implements SetupTransfer.Listener {
  private final MainActivity h;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final BluetoothSync bluetooth;
  private SetupTransfer transfer;
  private volatile long epoch;
  private SyncState offering;
  private BluetoothServerSocket btServer;
  private Runnable permission;
  private Runnable expiry;
  static final int REQUEST_BLUETOOTH = 81;

  DeviceSetup(MainActivity h) {
    this.h = h;
    bluetooth = new BluetoothSync(h);
  }

  private void permission(Runnable next) {
    if (bluetooth.permitted()) {
      next.run();
      return;
    }
    permission = next;
    h.requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, REQUEST_BLUETOOTH);
  }

  void permissionResult() {
    Runnable next = permission;
    permission = null;
    if (next != null && bluetooth.permitted()) main.postDelayed(next, 300);
    else
      h.notice(
          "Bluetooth permission needed",
          "Allow Nearby devices to use optional Bluetooth transfer. Wi-Fi still works without it.");
  }

  void enableBluetooth() {
    permission(
        () -> {
          if (!h.isUnlocked()) {
            h.notice("Unlock Cairn", "Unlock again, then turn on Bluetooth fallback.");
            return;
          }
          SyncManager m = h.phoneSync.manager();
          m.setBluetooth(!m.bluetoothEnabled());
          h.notice(
              "Bluetooth fallback",
              m.bluetoothEnabled()
                  ? "Pair the devices in system Bluetooth settings and enable fallback on the"
                      + " computer too. Cairn will try Wi-Fi first, then Bluetooth, using the"
                      + " same paired device key."
                  : "Bluetooth fallback is off. Wi-Fi pairing is kept.");
        });
  }

  void receive() {
    if (h.isUnlocked() || new VaultStore(h).exists()) return;
    LinearLayout panel = h.column();
    panel.setPadding(h.dp(24), 0, h.dp(24), 0);
    panel.addView(
        h.text(
            "On your existing device, unlock Cairn and choose Devices and sync > Set up another"
                + " device. Enter its transfer address below, or use Bluetooth. You will keep the"
                + " existing vault password.",
            15,
            MainActivity.INK));
    EditText address = h.input("192.168.1.20:47813", false, 80);
    address.setSingleLine(true);
    panel.addView(address);
    h.fullButton(
        panel, "Connect over Wi-Fi", true, () -> connect(address.getText().toString().trim()));
    h.fullButton(panel, "Connect over Bluetooth", false, () -> permission(this::chooseBluetooth));
    ScrollView scroll = new ScrollView(h);
    scroll.addView(panel);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Use an existing vault")
            .setView(scroll)
            .setNegativeButton("Cancel", (d, w) -> stop())
            .create());
  }

  void pairBluetooth() {
    permission(
        () -> {
          if (!h.isUnlocked()) return;
          List<BluetoothDevice> devices = bluetooth.devices();
          if (devices.isEmpty()) {
            h.notice(
                "Pair in system settings",
                "Pair your computer in Android Bluetooth settings first. Enable Bluetooth fallback"
                    + " and open pairing in Cairn on the computer.");
            return;
          }
          String[] labels = new String[devices.size()];
          for (int i = 0; i < labels.length; i++) labels[i] = bluetooth.name(devices.get(i));
          h.secureDialog(
              new AlertDialog.Builder(h)
                  .setTitle("Pair a computer over Bluetooth")
                  .setItems(
                      labels,
                      (d, w) -> {
                        SyncManager m = h.phoneSync.manager();
                        m.setBluetooth(true);
                        m.pair("bt:" + devices.get(w).getAddress(), 0);
                      })
                  .setNegativeButton("Cancel", null)
                  .create());
        });
  }

  private void chooseBluetooth() {
    List<BluetoothDevice> devices = bluetooth.devices();
    if (devices.isEmpty()) {
      h.secureDialog(
          new AlertDialog.Builder(h)
              .setTitle("Pair in Bluetooth settings")
              .setMessage(
                  "Turn on Bluetooth and pair this phone with the other device in system settings,"
                      + " then return to Cairn and try again.")
              .setNegativeButton("Close", null)
              .setPositiveButton(
                  "Bluetooth settings",
                  (d, w) -> h.startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
              .create());
      return;
    }
    String[] labels = new String[devices.size()];
    for (int i = 0; i < labels.length; i++) labels[i] = bluetooth.name(devices.get(i));
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Choose your existing device")
            .setItems(labels, (d, w) -> connect("bt:" + devices.get(w).getAddress()))
            .setNegativeButton("Cancel", null)
            .create());
  }

  private SetupTransfer.Listener listener() {
    long ticket = epoch;
    return new SetupTransfer.Listener() {
      public void code(String n, String c, Consumer<Boolean> a) {
        if (ticket == epoch) DeviceSetup.this.code(n, c, a);
        else a.accept(false);
      }

      public void received(byte[] b, SyncState s) {
        if (ticket == epoch) DeviceSetup.this.received(b, s);
        else s.wipe();
      }

      public void done() {
        if (ticket == epoch) DeviceSetup.this.done();
      }

      public void error(String e) {
        if (ticket == epoch) DeviceSetup.this.error(e);
      }
    };
  }

  private void connect(String address) {
    stop();
    transfer = new SetupTransfer(listener());
    transfer.receive(address, Build.MODEL == null ? "Android phone" : Build.MODEL, bluetooth);
    h.secureDialog(
        new AlertDialog.Builder(h)
            .setTitle("Connecting to your device")
            .setMessage(
                "Keep Cairn unlocked on the existing device. Compare the code on both screens when"
                    + " it appears.")
            .setNegativeButton("Cancel", (d, w) -> stop())
            .create());
  }

  void offer(boolean withBluetooth) {
    if (withBluetooth && !bluetooth.permitted()) {
      permission(() -> offer(true));
      return;
    }
    if (!h.isUnlocked()) return;
    stop();
    try {
      SyncManager m = h.phoneSync.manager();
      if (withBluetooth) m.setBluetooth(true);
      offering = m.identity();
      transfer = new SetupTransfer(listener());
      long ticket = epoch;
      expiry =
          () -> {
            if (ticket == epoch && transfer != null) {
              stop();
              h.notice(
                  "Transfer offer expired", "Choose Set up another device to open a new offer.");
            }
          };
      main.postDelayed(expiry, 120000);
      SetupTransfer.Source source =
          new SetupTransfer.Source() {
            public SetupTransfer.Snapshot backup() throws Exception {
              return onMain(
                  () -> {
                    if (!h.isUnlocked() || ticket != epoch)
                      throw new IOException("Transfer cancelled or vault locked");
                    byte[] plain = NoteCodec.encode(h.notes);
                    try {
                      return new SetupTransfer.Snapshot(
                          VaultCrypto.encrypt(plain, h.vaultKey(), h.vaultSalt()),
                          SyncMerge.manifest(h.notes));
                    } finally {
                      Arrays.fill(plain, (byte) 0);
                    }
                  });
            }

            public void paired(SyncState.Peer p) throws Exception {
              onMain(
                  () -> {
                    if (!h.isUnlocked() || ticket != epoch)
                      throw new IOException("Transfer cancelled or vault locked");
                    if (!p.bluetooth.isEmpty()) m.setBluetooth(true);
                    m.registerPeer(p);
                    return null;
                  });
            }
          };
      transfer.offer(offering, source);
      if (withBluetooth) {
        btServer = bluetooth.server(BluetoothSync.SETUP);
        BluetoothServerSocket server = btServer;
        SetupTransfer active = transfer;
        SyncState identity = offering;
        SetupTransfer.Listener callbacks = listener();
        Thread t =
            new Thread(
                () -> {
                  try {
                    active.serve(BluetoothSync.link(server.accept()), identity, source);
                  } catch (IOException e) {
                    callbacks.error("Bluetooth connection closed");
                  }
                },
                "cairn-setup-bt");
        t.setDaemon(true);
        t.start();
      }
      StringBuilder addresses = new StringBuilder();
      for (Enumeration<NetworkInterface> all = NetworkInterface.getNetworkInterfaces();
          all != null && all.hasMoreElements(); ) {
        for (Enumeration<InetAddress> ips = all.nextElement().getInetAddresses();
            ips.hasMoreElements(); ) {
          InetAddress ip = ips.nextElement();
          if (ip instanceof Inet4Address && !ip.isLoopbackAddress() && SyncClient.allowed(ip))
            addresses.append(ip.getHostAddress()).append(':').append(transfer.port).append('\n');
        }
      }
      LinearLayout panel = h.column();
      panel.setPadding(h.dp(24), 0, h.dp(24), 0);
      panel.addView(
          h.text(
              "On the new device, choose Use an existing vault. Enter this address, compare the"
                  + " code on both screens, then use this vault's existing password. The offer"
                  + " expires after two minutes.\n\n"
                  + addresses,
              15,
              MainActivity.INK));
      if (!withBluetooth) h.fullButton(panel, "Also allow Bluetooth", false, () -> offer(true));
      else
        panel.addView(
            h.text(
                "Bluetooth is ready. Pair both devices in system settings first.",
                14,
                MainActivity.MUTED));
      h.secureDialog(
          new AlertDialog.Builder(h)
              .setTitle("Set up another device")
              .setView(panel)
              .setNegativeButton("Stop transfer", (d, w) -> stop())
              .create());
    } catch (Exception e) {
      stop();
      h.notice(
          "Could not offer transfer",
          e.getMessage() == null ? "Check your connection and try again" : e.getMessage());
    }
  }

  private <T> T onMain(Callable<T> c) throws Exception {
    FutureTask<T> f = new FutureTask<>(c);
    main.post(f);
    return f.get(30, TimeUnit.SECONDS);
  }

  public void code(String name, String digits, Consumer<Boolean> answer) {
    long ticket = epoch;
    main.post(
        () -> {
          if (transfer == null || ticket != epoch) {
            answer.accept(false);
            return;
          }
          h.secureDialog(
              new AlertDialog.Builder(h)
                  .setTitle("Transfer with " + name + "?")
                  .setMessage("Confirm only if both screens show this code:\n\n" + digits)
                  .setCancelable(false)
                  .setNegativeButton(
                      "Codes don't match",
                      (d, w) -> {
                        answer.accept(false);
                        stop();
                      })
                  .setPositiveButton(
                      "Codes match",
                      (d, w) -> {
                        answer.accept(true);
                        h.notice(
                            "Transferring vault",
                            "Keep both apps open. Your existing password will be used on the new"
                                + " device.");
                      })
                  .create());
        });
  }

  public void received(byte[] sealed, SyncState identity) {
    long ticket = epoch;
    main.post(
        () -> {
          if (transfer == null || ticket != epoch || new VaultStore(h).exists()) {
            identity.wipe();
            return;
          }
          stop();
          h.acceptDeviceSetup(sealed, identity);
        });
  }

  public void done() {
    long ticket = epoch;
    main.post(
        () -> {
          if (ticket != epoch) return;
          stop();
          h.notice(
              "Device added",
              "The new device can unlock the transferred vault with the same password. Its pairing"
                  + " is saved for automatic sync.");
        });
  }

  public void error(String message) {
    long ticket = epoch;
    main.post(
        () -> {
          if (transfer != null && ticket == epoch) h.notice("Device transfer", message);
        });
  }

  void stop() {
    epoch++;
    if (expiry != null) main.removeCallbacks(expiry);
    expiry = null;
    if (transfer != null) transfer.close();
    transfer = null;
    if (btServer != null)
      try {
        btServer.close();
      } catch (IOException ignored) {
      }
    btServer = null;
    if (offering != null) offering.wipe();
    offering = null;
  }
}
