package app.cairn.notes;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Classic Bluetooth is optional. System pairing plus the Cairn Noise key authenticate each peer.
 */
@SuppressLint("MissingPermission")
final class BluetoothSync implements SyncLink.Connector {
  static final UUID SYNC = UUID.fromString("1976f4e9-6f7b-489a-9a9d-63bdac5a0001");
  static final UUID SETUP = UUID.fromString("1976f4e9-6f7b-489a-9a9d-63bdac5a0002");
  private final Context context;

  BluetoothSync(Context c) {
    context = c.getApplicationContext();
  }

  boolean permitted() {
    return Build.VERSION.SDK_INT < 31
        || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
            == PackageManager.PERMISSION_GRANTED;
  }

  BluetoothAdapter adapter() {
    BluetoothManager m = context.getSystemService(BluetoothManager.class);
    return m == null ? null : m.getAdapter();
  }

  List<BluetoothDevice> devices() {
    if (!permitted()) return Collections.emptyList();
    try {
      BluetoothAdapter a = adapter();
      return a == null || !a.isEnabled()
          ? Collections.emptyList()
          : new ArrayList<>(a.getBondedDevices());
    } catch (SecurityException e) {
      return Collections.emptyList();
    }
  }

  String name(BluetoothDevice d) {
    String n = d.getName();
    return n == null ? d.getAddress() : n;
  }

  public List<String> bluetoothDevices() {
    List<String> out = new ArrayList<>();
    for (BluetoothDevice d : devices()) out.add("bt:" + d.getAddress());
    return out;
  }

  public SyncLink connect(String address, int port, boolean setup) throws IOException {
    if (!address.startsWith("bt:")) return SyncLink.TCP.connect(address, port, setup);
    if (!permitted()) throw new IOException("Allow Nearby devices to use Bluetooth");
    BluetoothAdapter a = adapter();
    if (a == null || !a.isEnabled()) throw new IOException("Turn on Bluetooth in system settings");
    BluetoothSocket s =
        a.getRemoteDevice(address.substring(3))
            .createRfcommSocketToServiceRecord(setup ? SETUP : SYNC);
    SyncLink link = link(s);
    ScheduledExecutorService timeout =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              Thread t = new Thread(r);
              t.setDaemon(true);
              return t;
            });
    ScheduledFuture<?> cancel =
        timeout.schedule(
            () -> {
              try {
                s.close();
              } catch (IOException ignored) {
              }
            },
            12,
            TimeUnit.SECONDS);
    try {
      s.connect();
      return link;
    } catch (IOException e) {
      link.close();
      throw e;
    } finally {
      cancel.cancel(false);
      timeout.shutdownNow();
    }
  }

  BluetoothServerSocket server(UUID uuid) throws IOException {
    if (!permitted()) throw new IOException("Allow Nearby devices to use Bluetooth");
    BluetoothAdapter a = adapter();
    if (a == null || !a.isEnabled()) throw new IOException("Turn on Bluetooth in system settings");
    return a.listenUsingRfcommWithServiceRecord("Cairn encrypted transfer", uuid);
  }

  static SyncLink link(BluetoothSocket s) {
    return new SyncLink() {
      private volatile int wait = 45000;
      private final ScheduledExecutorService timer =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread t = new Thread(r, "cairn-bt-timeout");
                t.setDaemon(true);
                return t;
              });

      public InputStream input() throws IOException {
        InputStream raw = s.getInputStream();
        return new FilterInputStream(raw) {
          private ScheduledFuture<?> arm() {
            return timer.schedule(
                () -> {
                  try {
                    s.close();
                  } catch (IOException ignored) {
                  }
                },
                wait,
                TimeUnit.MILLISECONDS);
          }

          public int read() throws IOException {
            ScheduledFuture<?> f = arm();
            try {
              return raw.read();
            } finally {
              f.cancel(false);
            }
          }

          public int read(byte[] b, int off, int len) throws IOException {
            ScheduledFuture<?> f = arm();
            try {
              return raw.read(b, off, len);
            } finally {
              f.cancel(false);
            }
          }
        };
      }

      public OutputStream output() throws IOException {
        return s.getOutputStream();
      }

      public String remoteHost() {
        return "";
      }

      public String remoteBluetooth() {
        return s.getRemoteDevice().getAddress();
      }

      public void timeout(int ms) {
        wait = ms;
      }

      public void close() throws IOException {
        timer.shutdownNow();
        s.close();
      }
    };
  }
}
