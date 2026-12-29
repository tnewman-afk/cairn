package app.cairn.notes;

import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.function.Predicate;

/**
 * Sync over a USB cable. When USB tethering is on, the phone and computer share a private network
 * that exists only on the cable. The phone listens on that one address, never on Wi-Fi or mobile
 * data, and the computer opens the connection, so a firewall on the computer does not block it.
 * The usual encrypted handshake then decides whether the computer is trusted.
 */
final class UsbLink {
  static final int PORT = 47813;
  private static final long LOOK_MS = 3000;

  interface Listener {
    /** A cable network appeared or went away. */
    void cable(boolean connected);

    void incoming(SyncLink link);
  }

  private final Predicate<NetworkInterface> cable;
  private final Listener listener;
  private final int port;
  private volatile boolean stopped;
  private volatile ServerSocket server;
  private volatile InetAddress address;
  private Thread watcher;

  UsbLink(Listener listener) {
    this(listener, UsbLink::tethering, PORT);
  }

  UsbLink(Listener listener, Predicate<NetworkInterface> cable, int port) {
    this.listener = listener;
    this.cable = cable;
    this.port = port;
  }

  /** Android names its USB tethering networks rndis0, usb0 or ncm0. */
  static boolean tethering(NetworkInterface n) {
    return n.getName().matches("(rndis|usb|ncm)\\d+");
  }

  boolean connected() {
    return address != null;
  }

  void start() {
    watcher = new Thread(this::watch, "cairn-usb");
    watcher.setDaemon(true);
    watcher.start();
  }

  void stop() {
    stopped = true;
    closeServer();
    if (watcher != null) watcher.interrupt();
  }

  private void closeServer() {
    ServerSocket s = server;
    server = null;
    address = null;
    if (s != null)
      try {
        s.close();
      } catch (IOException ignored) {
        // Already closed.
      }
  }

  private InetAddress find() {
    try {
      for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!cable.test(n) || !n.isUp()) continue;
        for (InetAddress a : Collections.list(n.getInetAddresses()))
          if (a instanceof Inet4Address && SyncClient.allowed(a)) return a;
      }
    } catch (SocketException | NullPointerException ignored) {
      // No networks at all.
    }
    return null;
  }

  private void watch() {
    while (!stopped) {
      InetAddress now = find();
      InetAddress before = address;
      if (!Objects.equals(now, before)) {
        closeServer();
        if (now != null) listen(now);
        if ((address != null) != (before != null)) listener.cable(address != null);
      }
      try {
        Thread.sleep(LOOK_MS);
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  private void listen(InetAddress at) {
    try {
      ServerSocket s = new ServerSocket();
      s.setReuseAddress(true);
      s.bind(new InetSocketAddress(at, port), 2);
      server = s;
      address = at;
      if (stopped) {
        closeServer();
        return;
      }
      Thread t = new Thread(() -> accept(s), "cairn-usb-accept");
      t.setDaemon(true);
      t.start();
    } catch (IOException e) {
      closeServer();
    }
  }

  private void accept(ServerSocket s) {
    while (!stopped && server == s)
      try {
        Socket socket = s.accept();
        if (!SyncClient.allowed(socket.getInetAddress())) {
          socket.close();
          continue;
        }
        socket.setTcpNoDelay(true);
        listener.incoming(SyncLink.tcp(socket));
      } catch (IOException e) {
        if (s.isClosed()) return;
      }
  }
}
