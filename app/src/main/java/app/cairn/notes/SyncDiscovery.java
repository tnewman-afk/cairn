package app.cairn.notes;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.*;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Finds Cairn computers on the Wi-Fi with Android's DNS-SD support. Advertisements carry only a
 * display name and device ID; the encrypted handshake decides whether a computer is trusted.
 */
final class SyncDiscovery {
  static final String SERVICE = "_cairn-sync._tcp";

  static final class Found {
    final String name, id, host;
    final int port;

    Found(String name, String id, String host, int port) {
      this.name = name;
      this.id = id;
      this.host = host;
      this.port = port;
    }
  }

  interface Listener {
    void found(Found computer);
  }

  private final NsdManager nsd;
  private final Handler main = new Handler(Looper.getMainLooper());
  private final Listener listener;
  private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
  private final Map<String, Found> found = new LinkedHashMap<>();
  private boolean resolving, running;
  private NsdManager.DiscoveryListener discovery;

  SyncDiscovery(Context c, Listener listener) {
    nsd = c.getSystemService(NsdManager.class);
    this.listener = listener;
  }

  List<Found> computers() {
    return new ArrayList<>(found.values());
  }

  void start() {
    if (running || nsd == null) return;
    running = true;
    discovery =
        new NsdManager.DiscoveryListener() {
          public void onStartDiscoveryFailed(String type, int error) {
            main.post(() -> running = false);
          }

          public void onStopDiscoveryFailed(String type, int error) {}

          public void onDiscoveryStarted(String type) {}

          public void onDiscoveryStopped(String type) {}

          public void onServiceFound(NsdServiceInfo info) {
            main.post(
                () -> {
                  if (!running) return;
                  queue.add(info);
                  resolveNext();
                });
          }

          public void onServiceLost(NsdServiceInfo info) {
            main.post(() -> found.remove(info.getServiceName()));
          }
        };
    try {
      nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, discovery);
    } catch (RuntimeException e) {
      running = false;
    }
  }

  void stop() {
    if (!running) return;
    running = false;
    queue.clear();
    found.clear();
    try {
      nsd.stopServiceDiscovery(discovery);
    } catch (RuntimeException ignored) {
    }
  }

  /** Older Android versions resolve one service at a time. */
  @SuppressWarnings("deprecation")
  private void resolveNext() {
    if (resolving || queue.isEmpty() || !running) return;
    resolving = true;
    NsdServiceInfo next = queue.poll();
    try {
      nsd.resolveService(
          next,
          new NsdManager.ResolveListener() {
            public void onResolveFailed(NsdServiceInfo info, int error) {
              main.post(
                  () -> {
                    resolving = false;
                    resolveNext();
                  });
            }

            public void onServiceResolved(NsdServiceInfo info) {
              main.post(
                  () -> {
                    resolving = false;
                    InetAddress host = info.getHost();
                    if (running && host != null && SyncClient.allowed(host)) {
                      Map<String, byte[]> txt = info.getAttributes();
                      Found f =
                          new Found(
                              text(txt, "n", info.getServiceName()),
                              text(txt, "id", ""),
                              host.getHostAddress(),
                              info.getPort());
                      found.put(info.getServiceName(), f);
                      listener.found(f);
                    }
                    resolveNext();
                  });
            }
          });
    } catch (RuntimeException e) {
      resolving = false;
    }
  }

  private static String text(Map<String, byte[]> txt, String key, String fallback) {
    byte[] v = txt == null ? null : txt.get(key);
    return v == null ? fallback : new String(v, StandardCharsets.UTF_8);
  }
}
