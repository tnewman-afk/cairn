package app.cairn.notes;

import java.io.*;
import java.security.*;
import java.util.*;

/** Optical transport for an already authenticated, password-encrypted vault. Contains no keys. */
public final class QrTransfer {
  private QrTransfer() {}

  public static final int CHUNK = 600, MAX_FRAMES = 128;

  private static String hash(byte[] bytes) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
      StringBuilder s = new StringBuilder();
      for (byte b : digest) s.append(String.format(Locale.ROOT, "%02x", b & 255));
      return s.toString();
    } catch (NoSuchAlgorithmException impossible) {
      throw new AssertionError(impossible);
    }
  }

  public static List<String> split(byte[] encrypted) throws IOException {
    VaultCrypto.validate(encrypted);
    int count = (encrypted.length + CHUNK - 1) / CHUNK;
    if (count > MAX_FRAMES)
      throw new IOException("Use a file backup for this vault; it is too large for QR transfer.");
    List<String> frames = new ArrayList<>();
    String hash = hash(encrypted);
    for (int i = 0; i < count; i++) {
      byte[] chunk =
          Arrays.copyOfRange(encrypted, i * CHUNK, Math.min(encrypted.length, (i + 1) * CHUNK));
      frames.add(
          "CAIRNQR1:"
              + hash
              + ":"
              + count
              + ":"
              + i
              + ":"
              + Base64.getEncoder().encodeToString(chunk));
    }
    return frames;
  }

  public static final class Collector {
    private String digest;
    private byte[][] chunks;
    private int received;

    public int received() {
      return received;
    }

    public int total() {
      return chunks == null ? 0 : chunks.length;
    }

    public void reset() {
      digest = null;
      chunks = null;
      received = 0;
    }

    public byte[] accept(String frame) throws IOException {
      if (frame.length() > 1000) throw new IOException("QR frame is too large");
      String[] fields = frame.split(":", -1);
      if (fields.length != 5 || !fields[0].equals("CAIRNQR1") || !fields[1].matches("[0-9a-f]{64}"))
        throw new IOException("This is not a Cairn transfer code");
      int total, index;
      byte[] data;
      try {
        total = Integer.parseInt(fields[2]);
        index = Integer.parseInt(fields[3]);
        data = Base64.getDecoder().decode(fields[4]);
      } catch (IllegalArgumentException e) {
        throw new IOException("Invalid QR frame", e);
      }
      if (total < 1
          || total > MAX_FRAMES
          || index < 0
          || index >= total
          || data.length < 1
          || data.length > CHUNK
          || (index < total - 1 && data.length != CHUNK))
        throw new IOException("Invalid QR bounds");
      if (chunks == null) {
        digest = fields[1];
        chunks = new byte[total][];
      }
      if (!digest.equals(fields[1]) || chunks.length != total)
        throw new IOException("Different transfer. Finish this one or restart the scanner.");
      if (chunks[index] != null && !Arrays.equals(chunks[index], data))
        throw new IOException("Conflicting QR frame");
      if (chunks[index] == null) {
        chunks[index] = data;
        received++;
      }
      if (received != total) return null;
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      for (byte[] chunk : chunks) out.write(chunk);
      byte[] encrypted = out.toByteArray();
      if (!hash(encrypted).equals(digest)) {
        reset();
        throw new IOException("Transfer checksum failed. Restart the scanner.");
      }
      VaultCrypto.validate(encrypted);
      return encrypted;
    }
  }
}
