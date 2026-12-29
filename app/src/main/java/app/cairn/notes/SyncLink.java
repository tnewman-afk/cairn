package app.cairn.notes;

import java.io.*;
import java.net.*;
import java.util.*;

/** Stream transport; both Wi-Fi and RFCOMM carry the same authenticated Noise protocol. */
interface SyncLink extends AutoCloseable {
  InputStream input() throws IOException;

  OutputStream output() throws IOException;

  void timeout(int ms) throws IOException;

  String remoteHost();

  default String remoteBluetooth() {
    return "";
  }

  void close() throws IOException;

  interface Connector {
    SyncLink connect(String address, int port, boolean setup) throws IOException;

    default List<String> bluetoothDevices() {
      return Collections.emptyList();
    }
  }

  Connector TCP =
      (host, port, setup) -> {
        InetAddress address = InetAddress.getByName(host);
        if (!SyncClient.allowed(address))
          throw new IOException("Only local network addresses can be used");
        // The computer listens on the first of these ports its system allows. When nothing answers
        // on the saved one, it may have had to move to another.
        List<Integer> ports = new ArrayList<>(Collections.singletonList(port));
        if (!setup) for (int p : SyncClient.PORTS) if (p != port) ports.add(p);
        IOException failure = null;
        for (int p : ports) {
          Socket socket = new Socket();
          try {
            socket.connect(new InetSocketAddress(address, p), 4000);
            socket.setTcpNoDelay(true);
            return tcp(socket);
          } catch (ConnectException refused) {
            socket.close();
            if (failure == null) failure = refused;
          } catch (IOException e) {
            socket.close();
            throw failure == null ? e : failure;
          }
        }
        throw failure;
      };

  static SyncLink tcp(Socket socket) {
    return new SyncLink() {
      public InputStream input() throws IOException {
        return socket.getInputStream();
      }

      public OutputStream output() throws IOException {
        return socket.getOutputStream();
      }

      public void timeout(int ms) throws IOException {
        socket.setSoTimeout(ms);
      }

      public String remoteHost() {
        return socket.getInetAddress().getHostAddress();
      }

      public void close() throws IOException {
        socket.close();
      }
    };
  }
}
