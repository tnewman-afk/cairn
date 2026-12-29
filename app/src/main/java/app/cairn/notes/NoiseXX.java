package app.cairn.notes;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.macs.HMac;
import org.bouncycastle.crypto.modes.ChaCha20Poly1305;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import org.bouncycastle.math.ec.rfc7748.X25519;

/**
 * Noise_XX_25519_ChaChaPoly_SHA256 (Noise rev. 34), initiator side, interoperable with the
 * desktop's {@code snow} implementation. Test vectors from the desktop live in {@code
 * desktop/testdata/noise_vectors.txt}.
 *
 * <p>Frames are a big-endian u16 length and that many bytes. After the three handshake frames,
 * application messages are a u32 length and payload, split across transport frames.
 */
final class NoiseXX {
  static final byte[] PROLOGUE = "cairn-sync/1".getBytes(StandardCharsets.US_ASCII);
  static final int MAX_MESSAGE = 16 * 1024 * 1024;
  private static final byte[] NAME =
      "Noise_XX_25519_ChaChaPoly_SHA256".getBytes(StandardCharsets.US_ASCII);
  private static final int MAX_FRAME = 65535, TAG = 16;
  private static final SecureRandom RANDOM = new SecureRandom();

  private byte[] h, ck, k;
  private long n;
  private final byte[] staticPrivate, staticPublic, ephemeralPrivate, ephemeralPublic;
  private byte[] remoteEphemeral, remoteStatic;

  /** Keys are owned by the caller. A null ephemeral is generated; tests pass fixed ones. */
  NoiseXX(byte[] staticPrivate, byte[] ephemeral) {
    this.staticPrivate = staticPrivate.clone();
    staticPublic = publicKey(this.staticPrivate);
    ephemeralPrivate = ephemeral != null ? ephemeral.clone() : generatePrivate();
    ephemeralPublic = publicKey(ephemeralPrivate);
    h = NAME.clone();
    ck = h.clone();
    mixHash(PROLOGUE);
  }

  static byte[] generatePrivate() {
    byte[] k = new byte[32];
    RANDOM.nextBytes(k);
    return k;
  }

  static byte[] publicKey(byte[] privateKey) {
    byte[] pub = new byte[32];
    X25519.scalarMultBase(privateKey, 0, pub, 0);
    return pub;
  }

  private static byte[] dh(byte[] privateKey, byte[] publicKey) throws IOException {
    byte[] out = new byte[32];
    if (!X25519.calculateAgreement(privateKey, 0, publicKey, 0, out, 0))
      throw new IOException("Invalid key");
    return out;
  }

  private static byte[] hmac(byte[] key, byte[]... data) {
    HMac mac = new HMac(new SHA256Digest());
    mac.init(new KeyParameter(key));
    for (byte[] d : data) mac.update(d, 0, d.length);
    byte[] out = new byte[32];
    mac.doFinal(out, 0);
    return out;
  }

  private static byte[][] hkdf(byte[] chainingKey, byte[] ikm) {
    byte[] temp = hmac(chainingKey, ikm);
    byte[] one = hmac(temp, new byte[] {1});
    byte[] two = hmac(temp, one, new byte[] {2});
    Arrays.fill(temp, (byte) 0);
    return new byte[][] {one, two};
  }

  private void mixHash(byte[] data) {
    h = SyncMerge.sha256(h, data);
  }

  private void mixKey(byte[] ikm) {
    byte[][] out = hkdf(ck, ikm);
    Arrays.fill(ikm, (byte) 0);
    ck = out[0];
    k = out[1];
    n = 0;
  }

  private static final boolean NATIVE = nativeCipher();

  private static boolean nativeCipher() {
    try {
      javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("ChaCha20-Poly1305");
      c.init(
          javax.crypto.Cipher.ENCRYPT_MODE,
          new javax.crypto.spec.SecretKeySpec(new byte[32], "ChaCha20"),
          new javax.crypto.spec.IvParameterSpec(new byte[12]));
      return c.doFinal(new byte[1]).length == 17;
    } catch (java.security.GeneralSecurityException | RuntimeException e) {
      return false;
    }
  }

  static byte[] aead(
      boolean encrypt, byte[] key, long nonce, byte[] ad, byte[] in, int off, int len)
      throws IOException {
    byte[] iv = new byte[12];
    for (int i = 0; i < 8; i++) iv[4 + i] = (byte) (nonce >>> (8 * i));
    if (NATIVE) {
      try {
        // Android 9 and later have a native version that is many times faster for large files.
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("ChaCha20-Poly1305");
        c.init(
            encrypt ? javax.crypto.Cipher.ENCRYPT_MODE : javax.crypto.Cipher.DECRYPT_MODE,
            new javax.crypto.spec.SecretKeySpec(key, "ChaCha20"),
            new javax.crypto.spec.IvParameterSpec(iv));
        if (ad.length > 0) c.updateAAD(ad);
        return c.doFinal(in, off, len);
      } catch (java.security.GeneralSecurityException e) {
        throw new IOException("Authentication failed");
      }
    }
    ChaCha20Poly1305 c = new ChaCha20Poly1305();
    c.init(encrypt, new AEADParameters(new KeyParameter(key), 128, iv, ad));
    byte[] out = new byte[c.getOutputSize(len)];
    int w = c.processBytes(in, off, len, out, 0);
    try {
      c.doFinal(out, w);
    } catch (InvalidCipherTextException e) {
      throw new IOException("Authentication failed");
    }
    return out;
  }

  private byte[] encryptAndHash(byte[] plain) throws IOException {
    byte[] out = k == null ? plain.clone() : aead(true, k, n++, h, plain, 0, plain.length);
    mixHash(out);
    return out;
  }

  private byte[] decryptAndHash(byte[] in, int off, int len) throws IOException {
    byte[] ct = Arrays.copyOfRange(in, off, off + len);
    byte[] out = k == null ? ct.clone() : aead(false, k, n++, h, ct, 0, ct.length);
    mixHash(ct);
    return out;
  }

  /** -> e */
  byte[] message1() throws IOException {
    mixHash(ephemeralPublic);
    byte[] payload = encryptAndHash(new byte[0]);
    byte[] out = Arrays.copyOf(ephemeralPublic, 32 + payload.length);
    System.arraycopy(payload, 0, out, 32, payload.length);
    return out;
  }

  /** <- e, ee, s, es. Returns the responder's static key so the caller can decide to continue. */
  byte[] readMessage2(byte[] m) throws IOException {
    if (m.length != 32 + 48 + TAG) throw new IOException("Unexpected handshake");
    remoteEphemeral = Arrays.copyOf(m, 32);
    mixHash(remoteEphemeral);
    mixKey(dh(ephemeralPrivate, remoteEphemeral));
    remoteStatic = decryptAndHash(m, 32, 48);
    mixKey(dh(ephemeralPrivate, remoteStatic));
    decryptAndHash(m, 80, TAG);
    return remoteStatic.clone();
  }

  /** -> s, se */
  byte[] message3() throws IOException {
    byte[] s = encryptAndHash(staticPublic);
    mixKey(dh(staticPrivate, remoteEphemeral));
    byte[] payload = encryptAndHash(new byte[0]);
    byte[] out = Arrays.copyOf(s, s.length + payload.length);
    System.arraycopy(payload, 0, out, s.length, payload.length);
    return out;
  }

  /** Responder half, used only while an unlocked user explicitly offers a vault transfer. */
  byte[] respondMessage1(byte[] m) throws IOException {
    if (m.length != 32) throw new IOException("Unexpected handshake");
    remoteEphemeral = m.clone();
    mixHash(remoteEphemeral);
    decryptAndHash(m, 32, 0);
    mixHash(ephemeralPublic);
    mixKey(dh(ephemeralPrivate, remoteEphemeral));
    byte[] s = encryptAndHash(staticPublic);
    mixKey(dh(staticPrivate, remoteEphemeral));
    byte[] payload = encryptAndHash(new byte[0]);
    byte[] out = Arrays.copyOf(ephemeralPublic, 32 + s.length + payload.length);
    System.arraycopy(s, 0, out, 32, s.length);
    System.arraycopy(payload, 0, out, 32 + s.length, payload.length);
    return out;
  }

  byte[] readMessage3(byte[] m) throws IOException {
    if (m.length != 48 + TAG) throw new IOException("Unexpected handshake");
    remoteStatic = decryptAndHash(m, 0, 48);
    mixKey(dh(ephemeralPrivate, remoteStatic));
    decryptAndHash(m, 48, TAG);
    return remoteStatic.clone();
  }

  byte[] handshakeHash() {
    return h.clone();
  }

  /** Splits into transport keys: index 0 sends (initiator to responder), 1 receives. */
  byte[][] split() {
    byte[][] keys = hkdf(ck, new byte[0]);
    Arrays.fill(ck, (byte) 0);
    if (k != null) Arrays.fill(k, (byte) 0);
    Arrays.fill(ephemeralPrivate, (byte) 0);
    Arrays.fill(staticPrivate, (byte) 0);
    return keys;
  }

  static void writeFrame(OutputStream out, byte[] b) throws IOException {
    byte[] frame = new byte[b.length + 2];
    frame[0] = (byte) (b.length >>> 8);
    frame[1] = (byte) b.length;
    System.arraycopy(b, 0, frame, 2, b.length);
    out.write(frame);
    out.flush();
  }

  static byte[] readFrame(DataInputStream in) throws IOException {
    byte[] b = new byte[in.readUnsignedShort()];
    in.readFully(b);
    return b;
  }

  /** Encrypted transport after the handshake. Sending and receiving can run on separate threads. */
  static final class Channel {
    private final byte[] sendKey, receiveKey;
    private long sendNonce, receiveNonce;
    private final OutputStream out;
    private final DataInputStream in;
    private byte[] pending = new byte[65536];
    private int size;

    Channel(byte[][] keys, InputStream in, OutputStream out) {
      sendKey = keys[0];
      receiveKey = keys[1];
      this.in = new DataInputStream(new BufferedInputStream(in));
      this.out = out;
    }

    synchronized void send(byte[] msg) throws IOException {
      if (msg.length > MAX_MESSAGE) throw new IOException("Message too large");
      byte[] plain = new byte[msg.length + 4];
      plain[0] = (byte) (msg.length >>> 24);
      plain[1] = (byte) (msg.length >>> 16);
      plain[2] = (byte) (msg.length >>> 8);
      plain[3] = (byte) msg.length;
      System.arraycopy(msg, 0, plain, 4, msg.length);
      ByteArrayOutputStream frames =
          new ByteArrayOutputStream(plain.length + plain.length / 4000 + 64);
      try {
        for (int off = 0; off < plain.length; off += MAX_FRAME - TAG) {
          int len = Math.min(MAX_FRAME - TAG, plain.length - off);
          byte[] ct = aead(true, sendKey, sendNonce++, new byte[0], plain, off, len);
          frames.write(ct.length >>> 8);
          frames.write(ct.length);
          frames.write(ct);
        }
        out.write(frames.toByteArray());
        out.flush();
      } finally {
        Arrays.fill(plain, (byte) 0);
      }
    }

    byte[] receive() throws IOException {
      while (true) {
        if (size >= 4) {
          int len =
              ((pending[0] & 255) << 24)
                  | ((pending[1] & 255) << 16)
                  | ((pending[2] & 255) << 8)
                  | (pending[3] & 255);
          if (len < 0 || len > MAX_MESSAGE) throw new IOException("Message too large");
          if (size >= 4 + len) {
            byte[] msg = Arrays.copyOfRange(pending, 4, 4 + len);
            System.arraycopy(pending, 4 + len, pending, 0, size - 4 - len);
            Arrays.fill(pending, size - 4 - len, size, (byte) 0);
            size -= 4 + len;
            return msg;
          }
        }
        byte[] frame = readFrame(in);
        byte[] plain = aead(false, receiveKey, receiveNonce++, new byte[0], frame, 0, frame.length);
        if (size + plain.length > pending.length) {
          byte[] grown = Arrays.copyOf(pending, Math.max(size + plain.length, pending.length * 2));
          Arrays.fill(pending, (byte) 0);
          pending = grown;
        }
        System.arraycopy(plain, 0, pending, size, plain.length);
        size += plain.length;
        Arrays.fill(plain, (byte) 0);
      }
    }

    void wipe() {
      Arrays.fill(sendKey, (byte) 0);
      Arrays.fill(receiveKey, (byte) 0);
      Arrays.fill(pending, (byte) 0);
    }
  }
}
