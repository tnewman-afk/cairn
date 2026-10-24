package app.cairn.notes;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.*;
import org.junit.Test;

public class QrTransferTest {
  private byte[] encrypted(int n) throws Exception {
    byte[] plain = new byte[n];
    new Random(1234).nextBytes(plain);
    return VaultCrypto.encrypt(plain, new byte[32], new byte[16]);
  }

  @Test
  public void multiFrameOutOfOrderAndDuplicates() throws Exception {
    byte[] file = encrypted(4500);
    List<String> frames = QrTransfer.split(file);
    Collections.shuffle(frames, new Random(5));
    QrTransfer.Collector c = new QrTransfer.Collector();
    assertNull(c.accept(frames.get(0)));
    assertNull(c.accept(frames.get(0)));
    assertEquals(1, c.received());
    byte[] result = null;
    for (int i = 1; i < frames.size(); i++) result = c.accept(frames.get(i));
    assertArrayEquals(file, result);
  }

  @Test
  public void incompleteTransferDoesNotProduceVault() throws Exception {
    QrTransfer.Collector c = new QrTransfer.Collector();
    assertNull(c.accept(QrTransfer.split(encrypted(1000)).get(0)));
  }

  @Test(expected = IOException.class)
  public void hugeVaultUsesBackupInstead() throws Exception {
    QrTransfer.split(encrypted(80_000));
  }

  @Test(expected = IOException.class)
  public void arbitraryQrRejected() throws Exception {
    new QrTransfer.Collector().accept("https://example.com");
  }

  @Test(expected = IOException.class)
  public void attackerFrameCountRejected() throws Exception {
    new QrTransfer.Collector().accept("CAIRNQR1:" + "a".repeat(64) + ":999999999:0:AA==");
  }

  @Test(expected = IOException.class)
  public void mixedTransfersRejected() throws Exception {
    QrTransfer.Collector c = new QrTransfer.Collector();
    c.accept(QrTransfer.split(encrypted(1500)).get(0));
    c.accept(QrTransfer.split(encrypted(1600)).get(1));
  }

  @Test(expected = IOException.class)
  public void modifiedChunkFailsChecksum() throws Exception {
    List<String> frames = QrTransfer.split(encrypted(50));
    String[] parts = frames.get(0).split(":");
    byte[] data = Base64.getDecoder().decode(parts[4]);
    data[data.length - 1] ^= 1;
    parts[4] = Base64.getEncoder().encodeToString(data);
    new QrTransfer.Collector().accept(String.join(":", parts));
  }

  @Test
  public void transportHashNeverReplacesAuthentication() throws Exception {
    byte[] tampered = encrypted(100);
    tampered[tampered.length - 1] ^= 1;
    QrTransfer.Collector c = new QrTransfer.Collector();
    byte[] delivered = c.accept(QrTransfer.split(tampered).get(0));
    assertNotNull(delivered);
    try {
      VaultCrypto.decrypt(delivered, new byte[32]);
      fail("Accepted forged vault");
    } catch (javax.crypto.AEADBadTagException expected) {
    }
  }

  @Test
  public void pureQrEncoderDecoderRoundTrip() throws Exception {
    String frame = QrTransfer.split(encrypted(800)).get(0);
    Map<com.google.zxing.EncodeHintType, Object> encodeHints =
        new EnumMap<>(com.google.zxing.EncodeHintType.class);
    encodeHints.put(
        com.google.zxing.EncodeHintType.ERROR_CORRECTION,
        com.google.zxing.qrcode.decoder.ErrorCorrectionLevel.M);
    encodeHints.put(com.google.zxing.EncodeHintType.MARGIN, 4);
    com.google.zxing.common.BitMatrix matrix =
        new com.google.zxing.MultiFormatWriter()
            .encode(frame, com.google.zxing.BarcodeFormat.QR_CODE, 900, 900, encodeHints);
    int[] pixels = new int[900 * 900];
    for (int y = 0; y < 900; y++)
      for (int x = 0; x < 900; x++)
        pixels[y * 900 + x] = matrix.get(x, y) ? 0xff000000 : 0xffffffff;
    com.google.zxing.RGBLuminanceSource source =
        new com.google.zxing.RGBLuminanceSource(900, 900, pixels);
    // This is a pixel-perfect generated image: test the QR data path using ZXing's pure mode.
    // Camera finder/perspective behaviour is separate and needs physical transfer checks.
    Map<com.google.zxing.DecodeHintType, Object> decodeHints =
        new EnumMap<>(com.google.zxing.DecodeHintType.class);
    decodeHints.put(
        com.google.zxing.DecodeHintType.POSSIBLE_FORMATS,
        Collections.singletonList(com.google.zxing.BarcodeFormat.QR_CODE));
    decodeHints.put(com.google.zxing.DecodeHintType.TRY_HARDER, Boolean.TRUE);
    decodeHints.put(com.google.zxing.DecodeHintType.PURE_BARCODE, Boolean.TRUE);
    assertEquals(
        frame,
        new com.google.zxing.MultiFormatReader()
            .decode(
                new com.google.zxing.BinaryBitmap(
                    new com.google.zxing.common.HybridBinarizer(source)),
                decodeHints)
            .getText());
  }
}
